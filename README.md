# Claude Dev

**Claude Code for your Android phone.** Connect Claude with your connect code and let it build, run and test code, browse the web, and use the apps on your phone.

## Features

| Tab | What it does |
|---|---|
| **Claude** | Terminal-style chat with Claude and Claude Code-style slash commands (`/help`, `/model`, `/effort`, `/mode`, `/vm`, `/os`, `/browse`, `/shell`, `/http`, `/apps`, `/screen`…). Claude runs a tool loop with 30 tools. |
| **Browser** | Tabbed web browser with a JS console. Claude can open pages, read them, click, fill forms and run JavaScript. |
| **VMs** | VM Manager: create isolated sandbox VMs from images (`dev-sandbox`, `web-server`, `toybox-shell`, `blank`). You get a console, start/stop, snapshots, restore and clone. |
| **Mini OS** | A small OS with its own file system, a shell (pipes, `>`/`>>`, `&&`, env vars, history, ps/kill), a JavaScript engine, a package manager with starter apps (`pkg install calculator`, `pkg install sheets`) and an app window that runs your HTML/JS apps. |
| **Dev** | Dev tools: HTTP client, JSON formatter, Base64, URL encoding, hashes, a regex tester, timestamps, a sandbox shell, device info and logcat. |
| **Settings** | Your connect code, model and effort, the phone control switch, and Ask/Auto mode. |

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
