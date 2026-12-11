package com.claudedev.app.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaWebFetchTool20260318
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/** What a tool hands back: text, plus an optional JPEG (e.g. a screenshot) that Claude can see. */
data class ToolOutput(val text: String, val jpegBase64: String? = null)

/** Runs a tool call. Throw to report an error to Claude. */
fun interface ToolExecutor {
    suspend fun execute(name: String, input: Map<String, Any?>): ToolOutput
}

/** Callbacks that let the UI show what the agent is doing. */
interface AgentListener {
    fun onAssistantText(text: String)
    fun onToolCall(name: String, input: Map<String, Any?>)
    fun onToolResult(name: String, result: String, isError: Boolean)
    fun onStatus(status: String)
    /** Return true to allow the tool call. Called only for sensitive tools in Ask mode. */
    suspend fun requestApproval(name: String, input: Map<String, Any?>): Boolean
    /** A note from the app itself (not Claude), e.g. that a double-check pass started. */
    fun onNotice(text: String) {}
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
    var maxIterations: Int = 60,
    /** Anthropic-hosted web search and web fetch tools. */
    var webTools: Boolean = true,
    /**
     * Double-check: when Claude is about to finish a turn in which it changed files, this
     * returns a message asking it to review and test its changes for bugs first (null = nothing
     * to check). It runs once per turn.
     */
    var reviewPrompt: (() -> String?)? = null,
) {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(connectCode.trim())
        .build()

    private val history = mutableListOf<BetaMessageParam>()
    private val apiTools: List<BetaTool> = tools.map { it.toBetaTool() }
    private val toolsByName = tools.associateBy { it.name }

    @Volatile private var cancelled = false
    /** One turn at a time: a stopped turn may still be finishing its HTTP call when the next message is sent. */
    private val turnLock = Mutex()

    /** Tool-result messages that carry an image, oldest first, with a text-only copy of their results. */
    private data class ImageMsg(val index: Int, val plain: List<Triple<String, String, Boolean>>)
    private val imageMsgs = ArrayDeque<ImageMsg>()

    fun clear() { history.clear(); imageMsgs.clear() }
    fun cancel() { cancelled = true }
    val turnCount: Int get() = history.size

    suspend fun send(userText: String, systemPrompt: String, listener: AgentListener) = turnLock.withLock {
        withContext(Dispatchers.IO) {
            cancelled = false
            val start = history.size
            history += BetaMessageParam.ofUser(userText)
            // tool_use ids from the last assistant message that still need a tool_result.
            var pending: List<String> = emptyList()
            try {

            var iterations = 0
            var reviewed = false
            while (!cancelled && iterations++ < maxIterations) {
                listener.onStatus("Thinking…")
                val builder = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(16000L)
                    .system(systemPrompt)
                    .outputConfig(BetaOutputConfig.builder().effort(effort.api).build())
                    .messages(history)
                    // Cache the tools, system prompt and conversation so each step only pays for what's new.
                    .cacheControl(BetaCacheControlEphemeral.builder().build())
                apiTools.forEach { builder.addTool(it) }
                if (webTools) {
                    builder.addTool(BetaWebSearchTool20260318.builder().maxUses(5L).build())
                    builder.addTool(BetaWebFetchTool20260318.builder().maxUses(5L).build())
                }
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
                    dropIfOnlyPrompt(start)
                    return@withContext
                } catch (e: RateLimitException) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ Rate limited. Wait a moment and try again.")
                    dropIfOnlyPrompt(start)
                    return@withContext
                } catch (e: AnthropicServiceException) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ API error ${e.statusCode()}: ${e.message}")
                    dropIfOnlyPrompt(start)
                    return@withContext
                } catch (e: Exception) {
                    listener.onStatus("")
                    listener.onAssistantText("⚠ Network error: ${e.message}")
                    dropIfOnlyPrompt(start)
                    return@withContext
                }

                // Stopped while the request was in flight: drop the reply so history stays valid.
                if (cancelled) { dropIfOnlyPrompt(start); break }
                ensureActive()
                // Keep the full assistant message (thinking blocks included) in history.
                history += response.toParam()
                val toolUses = response.content().mapNotNull { it.toolUse().orElse(null) }
                pending = toolUses.map { it.id() }

                response.content().forEach { block ->
                    block.text().ifPresent { if (it.text().isNotBlank()) listener.onAssistantText(it.text()) }
                    block.serverToolUse().ifPresent { st ->
                        @Suppress("UNCHECKED_CAST")
                        val inp = runCatching { st._input().convert(Map::class.java) as Map<String, Any?> }.getOrDefault(emptyMap())
                        listener.onToolCall(runCatching { st.name().asString() }.getOrDefault("server_tool"), inp)
                    }
                }

                val stop = response.stopReason().orElse(null)
                if (stop == BetaStopReason.REFUSAL) {
                    listener.onAssistantText("Claude declined this request.")
                    break
                }
                // A long server-tool turn can pause; send the history back to let it continue.
                if (stop == BetaStopReason.PAUSE_TURN) continue
                if (toolUses.isEmpty()) {
                    if (stop == BetaStopReason.MAX_TOKENS) {
                        listener.onAssistantText("⚠ The reply hit the length limit and was cut off. Send \"continue\" for the rest.")
                        break
                    }
                    // Before finishing, have Claude double-check what it changed for bugs (once per turn).
                    val review = if (!reviewed && iterations < maxIterations) reviewPrompt?.invoke() else null
                    if (review == null) break
                    reviewed = true
                    listener.onNotice("🔎 Double-checking the changes for bugs…")
                    history += BetaMessageParam.ofUser(review)
                    continue
                }

                val results = mutableListOf<BetaContentBlockParam>()
                val plain = mutableListOf<Triple<String, String, Boolean>>()
                var hasImage = false
                for (use in toolUses) {
                    @Suppress("UNCHECKED_CAST")
                    val input: Map<String, Any?> = try {
                        use._input().convert(Map::class.java) as? Map<String, Any?> ?: emptyMap()
                    } catch (e: Exception) { emptyMap() }
                    listener.onToolCall(use.name(), input)

                    val spec = toolsByName[use.name()]
                    var isError = false
                    val output: ToolOutput = if (spec == null) {
                        isError = true; ToolOutput("Unknown tool: ${use.name()}")
                    } else if (cancelled) {
                        isError = true; ToolOutput("Cancelled by user.")
                    } else if (spec.sensitive && askBeforeSensitive && !listener.requestApproval(use.name(), input)) {
                        isError = true; ToolOutput("The user denied this action.")
                    } else {
                        listener.onStatus("Running ${use.name()}…")
                        try {
                            executor.execute(use.name(), input)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            isError = true; ToolOutput("Error: ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                    val text = output.text
                    val clipped = if (text.length > MAX_RESULT_CHARS)
                        text.take(MAX_RESULT_CHARS) + "\n…[truncated ${text.length - MAX_RESULT_CHARS} chars]"
                    else text
                    listener.onToolResult(use.name(), clipped + if (output.jpegBase64 != null) "\n[image attached]" else "", isError)
                    results += toolResult(use.id(), clipped, isError, output.jpegBase64)
                    plain += Triple(use.id(), clipped, isError)
                    if (output.jpegBase64 != null) hasImage = true
                }
                // All tool results go back in one user message.
                history += BetaMessageParam.ofUserOfContentBlockParams(results)
                pending = emptyList()
                if (hasImage) pruneImages(history.size - 1, plain)
                if (iterations >= maxIterations)
                    listener.onAssistantText("⚠ Stopped after $maxIterations steps. Send \"continue\" to keep going.")
            }
            } finally {
                // If we were stopped mid-turn, answer the open tool calls so the
                // conversation stays valid for the next message.
                if (pending.isNotEmpty()) {
                    history += BetaMessageParam.ofUserOfContentBlockParams(
                        pending.map { toolResult(it, "Interrupted by the user.", true, null) })
                }
                listener.onStatus("")
            }
        }
    }

    /**
     * Screenshots are big: keep only the last [MAX_IMAGES] in the conversation and swap
     * older ones for their text, so long phone-control sessions don't overflow or get slow.
     */
    private fun pruneImages(index: Int, plain: List<Triple<String, String, Boolean>>) {
        imageMsgs.addLast(ImageMsg(index, plain))
        while (imageMsgs.size > MAX_IMAGES) {
            val old = imageMsgs.removeFirst()
            if (old.index < history.size) history[old.index] = BetaMessageParam.ofUserOfContentBlockParams(
                old.plain.map { (id, text, err) -> toolResult(id, "$text\n[older screenshot removed]", err, null) })
        }
    }

    private fun dropIfOnlyPrompt(start: Int) {
        if (history.size == start + 1) history.removeAt(start)
    }

    private fun toolResult(id: String, text: String, isError: Boolean, jpeg: String?): BetaContentBlockParam {
        val b = BetaToolResultBlockParam.builder().toolUseId(id).isError(isError)
        if (jpeg == null) b.content(text.ifEmpty { "(no output)" })
        else b.contentOfBlocks(listOf(
            BetaToolResultBlockParam.Content.Block.ofText(text.ifEmpty { "Screenshot:" }),
            BetaToolResultBlockParam.Content.Block.ofImage(
                BetaBase64ImageSource.builder().mediaType(BetaBase64ImageSource.MediaType.IMAGE_JPEG).data(jpeg).build()),
        ))
        return BetaContentBlockParam.ofToolResult(b.build())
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
        const val MAX_IMAGES = 3
        private val FALLBACK_MODELS = setOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-fable-5-2")
        val MODELS = listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5", "claude-fable-5-2")
    }
}
