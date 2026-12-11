"""Drives Claude Dev over MCP the way Claude Code does: builds a small app, checks
its code, runs it in the browser, uses it, then opens it in the Android Emulator.
Screenshots the tools return are printed as SHOT blocks for the job log.

Usage: python3 mcp_app_test.py URL TOKEN
"""
import base64
import json
import sys
import urllib.request

URL, TOKEN = sys.argv[1], sys.argv[2]
session = None
results = []
next_id = [10]


def rpc(method, params=None):
    global session
    next_id[0] += 1
    body = {"jsonrpc": "2.0", "id": next_id[0], "method": method}
    if params is not None:
        body["params"] = params
    req = urllib.request.Request(URL, json.dumps(body).encode(), method="POST")
    req.add_header("Authorization", "Bearer " + TOKEN)
    req.add_header("Content-Type", "application/json")
    req.add_header("Accept", "application/json, text/event-stream")
    if session:
        req.add_header("Mcp-Session-Id", session)
    with urllib.request.urlopen(req, timeout=120) as r:
        session = r.headers.get("Mcp-Session-Id") or session
        return json.loads(r.read())


def tool(tool_name, /, check=None, shot=None, **args):
    """Calls a tool, records pass/fail, and saves any image it returns."""
    try:
        res = rpc("tools/call", {"name": tool_name, "arguments": args})["result"]
    except Exception as e:  # noqa: BLE001 - report every failure the same way
        results.append((tool_name, False, f"request failed: {e}"))
        print(f"[FAIL] {tool_name}: request failed: {e}")
        return ""
    text = "\n".join(c.get("text", "") for c in res["content"] if c["type"] == "text")
    ok = not res.get("isError")
    if ok and check:
        ok = check(text)
    results.append((tool_name, ok, text))
    print(f"[{'PASS' if ok else 'FAIL'}] {tool_name}: {text[:300].replace(chr(10), ' | ')}")
    for c in res["content"]:
        if c["type"] == "image" and shot:
            print(f"=====SHOT {shot} {shot}.jpg=====")
            print(c["data"])
            print("=====END SHOT=====")
    return text


HTML = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Tip Splitter</title>
  <link rel="stylesheet" href="style.css">
</head>
<body>
  <main>
    <h1>Tip Splitter</h1>
    <label>Bill <input id="bill" type="number" value="84.50" step="0.01"></label>
    <label>Tip % <input id="tip" type="number" value="18"></label>
    <label>People <input id="people" type="number" value="3" min="1"></label>
    <button id="calc">Split it</button>
    <p id="result">Tap "Split it"</p>
    <ul id="history"></ul>
  </main>
  <script src="app.js"></script>
</body>
</html>
"""

CSS = """body { font-family: system-ui, sans-serif; background: #1f1e1d; color: #f5f4ef; margin: 0; }
main { max-width: 420px; margin: 0 auto; padding: 24px; }
h1 { color: #d97757; }
label { display: flex; justify-content: space-between; margin: 10px 0; }
input { width: 120px; padding: 6px; border-radius: 6px; border: 1px solid #555; background: #2b2a28; color: inherit; }
button { width: 100%; padding: 12px; border: 0; border-radius: 10px; background: #d97757; color: white; font-size: 18px; }
#result { font-size: 22px; margin-top: 16px; }
"""

JS = """const $ = (id) => document.getElementById(id);

function split(bill, tipPercent, people) {
  if (!(bill > 0) || !(people >= 1)) return null;
  const total = bill * (1 + tipPercent / 100);
  return { total, each: total / people };
}

$("calc").addEventListener("click", () => {
  const r = split(parseFloat($("bill").value), parseFloat($("tip").value) || 0, parseInt($("people").value, 10));
  if (!r) {
    $("result").textContent = "Enter a bill and at least 1 person";
    return;
  }
  $("result").textContent = `Each pays $${r.each.toFixed(2)} (total $${r.total.toFixed(2)})`;
  const li = document.createElement("li");
  li.textContent = $("result").textContent;
  $("history").prepend(li);
  console.log("split", r.each.toFixed(2));
});
"""

init = rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                          "clientInfo": {"name": "app-test", "version": "1"}})
print("server:", init["result"]["serverInfo"])

tool("project_create", lambda t: "tip-splitter" in t, name="tip-splitter", template="web",
     description="Splits a restaurant bill")
tool("file_write", lambda t: "Wrote" in t and "Auto-check: OK" in t, path="tip-splitter/index.html", content=HTML)
tool("file_write", lambda t: "Wrote" in t and "Auto-check: OK" in t, path="tip-splitter/style.css", content=CSS)
tool("file_write", lambda t: "Wrote" in t and "Auto-check: OK" in t, path="tip-splitter/app.js", content=JS)
tool("code_check", lambda t: "OK" in t or "no syntax errors" in t.lower(), path="tip-splitter/app.js")
tool("code_outline", lambda t: "split" in t, path="tip-splitter/app.js")
tool("project_run", None, name="tip-splitter")
tool("browser_read", lambda t: "Tip Splitter" in t)
tool("browser_click", None, target="#calc")
# 84.50 * 1.18 / 3 = 33.236... -> 33.24
tool("browser_js", lambda t: "33.24" in t, code="document.getElementById('result').textContent")
tool("browser_screenshot", None, shot="mcp-1-browser")
tool("emulator", lambda t: "Pixel 8" in t and "portrait" in t, action="start", device="pixel8")
tool("emulator", None, action="open", target="tip-splitter")
tool("emulator", None, action="tap", text="Split it")
tool("emulator", lambda t: "33.24" in t, action="js", code="document.getElementById('result').textContent")
tool("emulator", None, action="screenshot", shot="mcp-2-emulator")
tool("emulator", lambda t: "split" in t, action="logs")

# File packer: pack the project every way, then read the archives back.
for ext in ["7z", "iso", "exe", "tar.gz", "zip"]:
    tool("pack_files", lambda t: "Packed" in t and "Saved as dist/" in t, sources=["tip-splitter"], output=f"dist/tip-splitter.{ext}",
         title="Tip Splitter", **({"run_after": "tip-splitter/index.html"} if ext == "exe" else {}))
tool("archive_list", lambda t: "tip-splitter/app.js" in t, path="dist/tip-splitter.7z")
tool("archive_list", lambda t: "tip-splitter/index.html" in t, path="dist/tip-splitter.iso")
tool("archive_extract", lambda t: "Unpacked" in t, path="dist/tip-splitter.exe", dest="dist/from-exe")
tool("archive_extract", lambda t: "Unpacked" in t, path="dist/tip-splitter.7z", dest="dist/from-7z")
tool("file_info", lambda t: "Windows program" in t, path="dist/tip-splitter.exe")
h = tool("file_hash", lambda t: "sha256" in t, path="tip-splitter/app.js")
tool("file_hash", lambda t: "Matches" in t, path="dist/from-7z/tip-splitter/app.js", expected=(h or "").split()[1] if h and len(h.split()) > 1 else "")

passed = sum(1 for _, ok, _ in results if ok)
print(f"APP TEST: {passed}/{len(results)} steps passed")
print("APP TEST: PASS" if passed == len(results) else "APP TEST: FAIL")
