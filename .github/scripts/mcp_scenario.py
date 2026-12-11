"""Uses Claude Dev over MCP the way Claude Code does: builds a to-do app, checks it, runs it
in the browser, then tests it in the Android Emulator. Saves the images the tools return
(what Claude would see) to the shots folder.

usage: python3 mcp_scenario.py URL TOKEN SHOTS_DIR
"""
import base64
import json
import sys
import urllib.request

URL, TOKEN, SHOTS = sys.argv[1], sys.argv[2], sys.argv[3]
session = None
ok = True
n = 0


def rpc(method, params=None, notify=False):
    global session, n
    n += 1
    msg = {"jsonrpc": "2.0", "method": method}
    if not notify:
        msg["id"] = n
    if params is not None:
        msg["params"] = params
    req = urllib.request.Request(URL, json.dumps(msg).encode(), method="POST", headers={
        "Authorization": "Bearer " + TOKEN, "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream", **({"Mcp-Session-Id": session} if session else {})})
    with urllib.request.urlopen(req, timeout=120) as r:
        session = r.headers.get("Mcp-Session-Id") or session
        body = r.read()
    return json.loads(body) if body.strip() else None


def tool(name, save=None, expect=None, **args):
    """Calls a tool, prints its text, saves its image, checks the text contains `expect`."""
    global ok
    r = rpc("tools/call", {"name": name, "arguments": args})["result"]
    text = " ".join(c.get("text", "") for c in r["content"] if c["type"] == "text")
    images = [c for c in r["content"] if c["type"] == "image"]
    short = text.replace("\n", " | ")[:300]
    bad = r.get("isError") or (expect is not None and expect not in text)
    print(f"{'FAIL' if bad else 'ok  '} {name} {json.dumps(args)[:80]} -> {short}" + (f" [+{len(images)} image]" if images else ""))
    if bad:
        ok = False
    if save and images:
        with open(f"{SHOTS}/{save}.png", "wb") as f:  # JPEG bytes; the shot printer converts by content
            f.write(base64.b64decode(images[0]["data"]))
    elif save:
        print(f"FAIL {name}: no image returned")
        ok = False
    return text


INDEX = """<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Todo</title>
  <link rel="stylesheet" href="style.css">
</head>
<body>
  <h1>Todo</h1>
  <form id="f">
    <input id="new" placeholder="What needs doing?" autocomplete="off">
    <button>Add</button>
  </form>
  <ul id="list"></ul>
  <p id="count">Nothing to do</p>
  <script src="app.js"></script>
</body>
</html>
"""

STYLE = """body { font-family: sans-serif; margin: 0; padding: 20px; background: #faf7f2; color: #222; }
h1 { margin: 0 0 12px; color: #d97757; }
form { display: flex; gap: 8px; }
input { flex: 1; padding: 10px; font-size: 16px; border: 1px solid #ccc; border-radius: 8px; }
button { padding: 10px 16px; font-size: 16px; border: 0; border-radius: 8px; background: #d97757; color: white; }
ul { list-style: none; padding: 0; }
li { padding: 12px; margin: 6px 0; background: white; border-radius: 8px; box-shadow: 0 1px 2px #0002; }
li.done { text-decoration: line-through; color: #999; }
#count { color: #666; }
"""

APP = """const list = document.getElementById("list");
const input = document.getElementById("new");
const count = document.getElementById("count");
let todos = JSON.parse(localStorage.getItem("todos") || "[]");

function save() {
  localStorage.setItem("todos", JSON.stringify(todos));
}

function render() {
  list.innerHTML = "";
  for (const t of todos) {
    const li = document.createElement("li");
    li.textContent = t.text;
    if (t.done) li.className = "done";
    li.onclick = () => { t.done = !t.done; save(); render(); };
    list.appendChild(li);
  }
  const left = todos.filter(t => !t.done).length;
  count.textContent = todos.length ? left + " of " + todos.length + " left" : "Nothing to do";
}

document.getElementById("f").onsubmit = e => {
  e.preventDefault();
  const text = input.value.trim();
  if (!text) return;
  todos.push({ text, done: false });
  input.value = "";
  save();
  render();
};

render();
console.log("todo app ready");
"""

init = rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                          "clientInfo": {"name": "claude-code-scenario", "version": "1"}})["result"]
print("server:", init["serverInfo"])
rpc("notifications/initialized", notify=True)

tool("project_create", name="mcp-todo", template="web", description="To-do list built over MCP")
tool("file_write", path="mcp-todo/index.html", content=INDEX, expect="Wrote")
tool("file_write", path="mcp-todo/style.css", content=STYLE, expect="Wrote")
tool("file_write", path="mcp-todo/app.js", content=APP, expect="no syntax errors")
tool("code_check", path="mcp-todo/index.html")
tool("project_run", name="mcp-todo", expect="todo app ready")
tool("browser_screenshot", save="m1-mcp-browser")

tool("emulator", action="start", device="pixel8")
tool("emulator", action="open", target="mcp-todo")
tool("emulator", action="type", selector="#new", text="Buy milk", submit=True)
tool("emulator", action="type", selector="#new", text="Walk the dog", submit=True)
tool("emulator", action="type", selector="#new", text="Ship Claude Dev", submit=True)
tool("emulator", action="tap", text="Buy milk")
state = tool("emulator", action="js", code="document.querySelectorAll('li').length + ' items, ' + document.getElementById('count').textContent", expect="3 items, 2 of 3 left")
tool("emulator", action="screenshot", save="m2-mcp-emulator")
tool("emulator", action="logs", expect="todo app ready")

print("SCENARIO:", "PASS" if ok else "FAIL")
