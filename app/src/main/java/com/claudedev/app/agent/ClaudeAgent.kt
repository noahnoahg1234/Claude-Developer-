package com.claudedev.app.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One tool Claude can call. [schema] maps property name -> JSON schema map. */
data class ToolSpec(
    val name: String,
    val description: String,
    val properties: Map<String, Map<String, Any>>,
    val required: List<String> = emptyList(),
    /** Tools that change something on the phone ask for approval in "Ask" mode. */
    val sensitive: Boolean = false,
)

/** Runs a tool call. Returns the text result; throw to report an error to Claude. */
fun interface ToolExecutor {
    suspend fun execute(name: String, input: Map<String, Any?>): String
}

/** Callbacks that let the UI show what the agent is doing. */
interface AgentListener {
    fun onAssistantText(text: String)
    fun onToolCall(name: String, input: Map<String, Any?>)
    fun onToolResult(name: String, result: String, isError: Boolean)
    fun onStatus(status: String)
    /** Return true to allow the tool call. Called only for sensitive tools in Ask mode. */
    suspend fun requestApproval(name: String, input: Map<String, Any?>): Boolean
}

enum class Effort(val api: BetaOutputConfig.Effort) {
    LOW(BetaOutputConfig.Effort.LOW),
    MEDIUM(BetaOutputConfig.Effort.MEDIUM),
    HIGH(BetaOutputConfig.Effort.HIGH),
    XHIGH(BetaOutputConfig.Effort.XHIGH),
    MAX(BetaOutputConfig.Effort.MAX),
}

/**
 * The Claude agent loop: send the conversation, run every tool Claude asks for,
 * send the results back, and repeat until Claude finishes its turn.
 */
class ClaudeAgent(
    connectCode: String,
    private val tools: List<ToolSpec>,
    private val executor: ToolExecutor,
    var model: String = DEFAULT_MODEL,
    var effort: Effort = Effort.HIGH,
    var askBeforeSensitive: Boolean = true,
    var maxIterations: Int = 40,
) {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(connectCode.trim())
        .build()

    private val history = mutableListOf<BetaMessageParam>()
    private val apiTools: List<BetaTool> = tools.map { it.toBetaTool() }
    private val toolsByName = tools.associateBy { it.name }

    @Volatile private var cancelled = false

    fun clear() = history.clear()
    fun cancel() { cancelled = true }
    val turnCount: Int get() = history.size

    suspend fun send(userText: String, systemPrompt: String, listener: AgentListener) =
        withContext(Dispatchers.IO) {
            cancelled = false
            history += BetaMessageParam.ofUser(userText)

            var iterations = 0
            while (!cancelled && iterations++ < maxIterations) {
                listener.onStatus("Thinking…")
                val builder = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(16000L)
                    .system(systemPrompt)
                    .outputConfig(BetaOutputConfig.builder().effort(effort.api).build())
                    .messages(history)
                apiTools.forEach { builder.addTool(it) }
                if (model in FALLBACK_MODELS) {
                    // Server-side refusal fallback: if a safety classifier declines,
                    // the API retries on a suitable model instead of stopping.
                    builder.fallbacksDefault()
                        .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                }
                val params = builder.build()

                val response = try {
                    client.beta().messages().create(params)
                } catch (e: UnauthorizedException) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ Connect code rejected. Check it in Settings.")
                    history.removeLastOrNull()
                    return@withContext
                } catch (e: RateLimitException) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ Rate limited. Wait a moment and try again.")
                    history.removeLastOrNull()
                    return@withContext
                } catch (e: AnthropicServiceException) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ API error ${e.statusCode()}: ${e.message}")
                    history.removeLastOrNull()
                    return@withContext
                } catch (e: Exception) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ Network error: ${e.message}")
                    history.removeLastOrNull()
                    return@withContext
                }

                // Keep the full assistant message (thinking blocks included) in history.
                history += response.toParam()

                val stop = response.stopReason().orElse(null)
                if (stop == BetaStopReason.REFUSAL) {
                    listener.onAssistantText("Claude declined this request.")
                    break
                }

                response.content().forEach { block ->
                    block.text().ifPresent { if (it.text().isNotBlank()) listener.onAssistantText(it.text()) }
                }

                val toolUses = response.content().mapNotNull { it.toolUse().orElse(null) }
                if (toolUses.isEmpty()) break

                val results = mutableListOf<BetaContentBlockParam>()
                for (use in toolUses) {
                    @Suppress("UNCHECKED_CAST")
                    val input: Map<String, Any?> = try {
                        use._input().convert(Map::class.java) as? Map<String, Any?> ?: emptyMap()
                    } catch (e: Exception) { emptyMap() }
                    listener.onToolCall(use.name(), input)

                    val spec = toolsByName[use.name()]
                    var isError = false
                    val output = if (spec == null) {
                        isError = true; "Unknown tool: ${use.name()}"
                    } else if (cancelled) {
                        isError = true; "Cancelled by user."
                    } else if (spec.sensitive && askBeforeSensitive && !listener.requestApproval(use.name(), input)) {
                        isError = true; "The user denied this action."
                    } else {
                        listener.onStatus("Running ${use.name()}…")
                        try {
                            executor.execute(use.name(), input)
                        } catch (e: Exception) {
                            isError = true; "Error: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                    val clipped = if (output.length > MAX_RESULT_CHARS)
                        output.take(MAX_RESULT_CHARS) + "\n…[truncated ${output.length - MAX_RESULT_CHARS} chars]"
                    else output
                    listener.onToolResult(use.name(), clipped, isError)
                    results += BetaContentBlockParam.ofToolResult(
                        BetaToolResultBlockParam.builder()
                            .toolUseId(use.id())
                            .content(clipped)
                            .isError(isError)
                            .build()
                    )
                }
                // All tool results go back in one user message.
                history += BetaMessageParam.ofUserOfContentBlockParams(results)
            }
            listener.onStatus("")
        }

    private fun ToolSpec.toBetaTool(): BetaTool {
        val props = BetaTool.InputSchema.Properties.builder()
        properties.forEach { (k, v) -> props.putAdditionalProperty(k, JsonValue.from(v)) }
        return BetaTool.builder()
            .name(name)
            .description(description)
            .inputSchema(
                BetaTool.InputSchema.builder()
                    .properties(props.build())
                    .required(required)
                    .build()
            )
            .build()
    }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        const val MAX_RESULT_CHARS = 30_000
        private val FALLBACK_MODELS = setOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-fable-5-2")
        val MODELS = listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5", "claude-fable-5-2")
    }
}
