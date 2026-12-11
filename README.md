# Claude Dev

**A developer app for Android, powered by Claude.** Connect Claude with your connect code and let it build, run and test projects, browse the web, and use the apps on your phone.

## Features

| Tab | What it does |
|---|---|
| **Claude** | Terminal-style chat with Claude and slash commands (`/help`, `/projects`, `/new`, `/run`, `/model`, `/effort`, `/mode`, `/vm`, `/os`, `/browse`, `/shell`, `/http`, `/apps`, `/screen`…). Claude runs a tool loop with 66 tools plus web search and web fetch. Code changes Claude makes show up in the chat as coloured diffs. |
| **Projects** | Your projects, kept in **Documents/Claude Projects** on the phone. Create them from templates (web, JavaScript, shell, blank), run them, export them as .zip, or tap **Ask Claude**. |
| **Files** | A file manager with a **code view and code editor** for Claude Projects and the Mini OS. The editor has syntax colours (JS/TS, Kotlin, Java, Python, shell, HTML, CSS, JSON, Markdown), line numbers, view and edit modes, undo/redo, find and replace, go to line, an outline, a syntax check, auto-indent, a row of code symbols above the keyboard, text size and line wrap, and **Versions**: every save and every change Claude makes keeps a copy you can compare (diff) and restore. It also shows images and runs .html/.js/.sh files. |
| **Browser** | Tabbed web browser with a JS console. Claude can open pages (including your project pages), read them, click, fill forms and run JavaScript. |
| **More › VMs** | VM Manager: create isolated sandbox VMs from images (`dev-sandbox`, `web-server`, `toybox-shell`, `blank`). You get a console, start/stop, snapshots, restore and clone. |
| **More › Mini OS** | A small OS with its own file system, a shell (pipes, `>`/`>>`, `&&`, env vars, history, ps/kill), a JavaScript engine, a package manager with starter apps (`pkg install calculator`, `pkg install sheets`) and an app window that runs your HTML/JS apps. |
| **More › Dev Tools** | HTTP client, JSON formatter, Base64, URL encoding, hashes, a regex tester, timestamps, a sandbox shell, device info and logcat. |
| **More › Settings** | Your connect code, model and effort, the phone control switch, Ask/Auto mode and where the projects folder is. |

### Claude Projects folder
On first launch Claude Dev creates **Documents/Claude Projects** on your phone with a `welcome` project. Every project is a normal folder, so you can open it with any file manager or copy it to a computer over USB. Android 9 and older ask for storage permission first. On Android 11 and newer you can also allow **All files access** (Projects tab) so Claude can read files you copy into the folder with other apps. Exports go to `Claude Projects/Exports`.

Claude's project tools: `project_list`, `project_create`, `project_open`, `project_run` (web pages open in the browser so Claude can test them), `project_export`, plus `file_read/write/edit/edit_lines/search/find/move/copy/delete`, `file_history/diff/restore` (undo any change), `code_outline`, `code_check` (syntax check), `file_download`, `file_unzip`, `browser_screenshot` (Claude sees the page it built), `dev_convert`, `show_user` (opens a screen, or a file at a line in the code editor) and `notify`.

### Phone control
Claude can use **any app** on your phone through an Android Accessibility Service. It can open apps, read the screen, tap, type, swipe, scroll, press Back/Home/Recents and send intents.
Turn it on in **Settings → Phone control → Open Accessibility settings → Claude Dev**.
In **Ask mode** (the default), Claude asks before each action that changes something. Switch with `/mode auto` or `/mode ask`.

### Connect code
The connect code is a Claude API key from the Claude Console (`sk-ant-…`). It is stored only in the app's private storage. The default model is `claude-opus-5-5`; you can change it in Settings or with `/model`.

## Build
- **GitHub Actions:** every push builds a debug APK. Download it from the run's **Artifacts** (`ClaudeDev-debug-apk`).
- **Locally:** install Android Studio or the Android SDK (API 35, JDK 17), then run `./gradlew assembleDebug`.

Requires Android 8.0 (API 26) or newer.
