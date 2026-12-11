# Claude Dev

**A developer app for Android, powered by Claude.** Connect Claude Code (with your Claude account, no API key) or an API key, and let Claude build, run and test projects, browse the web, and use the apps on your phone.

## Download

**[⬇ Download ClaudeDev.apk](https://github.com/noahnoahg1234/Claude-Developer-/releases/latest/download/ClaudeDev.apk)** (latest version, Android 8.0 or newer)

1. Open the link on your phone.
2. Open the downloaded file. If Android asks, allow installs from your browser.
3. Open Claude Dev and tap **Connect Claude Code** (no API key) or enter an API key. See [Connecting Claude](#connecting-claude).

New versions install over old ones and keep your projects. Older versions are on the [Releases](https://github.com/noahnoahg1234/Claude-Developer-/releases) page.

## Features

| Tab | What it does |
|---|---|
| **Claude** | Terminal-style chat with Claude and slash commands (`/help`, `/projects`, `/new`, `/run`, `/model`, `/effort`, `/mode`, `/vm`, `/os`, `/browse`, `/shell`, `/http`, `/apps`, `/screen`…). Claude runs a tool loop with 88 tools plus web search and web fetch, and **double-checks its work**: every code edit is syntax-checked automatically, and before Claude finishes a turn in which it changed files, it re-reads and tests its changes and fixes what it finds (Settings › Double-check for bugs, or `/check on|off`). Code changes Claude makes show up in the chat as coloured diffs. |
| **Projects** | Your projects, kept in **Documents/Claude Projects** on the phone. Create them from templates (web, JavaScript, shell, blank), run them, export them as .zip, or tap **Ask Claude**. |
| **Files** | A file manager with a **code view and code editor** for Claude Projects and the Mini OS. The editor has syntax colours (JS/TS, Kotlin, Java, Python, shell, HTML, CSS, JSON, Markdown), line numbers, view and edit modes, undo/redo, find and replace, go to line, an outline, a syntax check, auto-indent, a row of code symbols above the keyboard, text size and line wrap, and **Versions**: every save and every change Claude makes keeps a copy you can compare (diff) and restore. It also shows images and runs .html/.js/.sh files. |
| **Browser** | Tabbed web browser with a JS console. Claude can open pages (including your project pages), read them, click, fill forms and run JavaScript. |
| **More › VMs** | VM Manager: create isolated sandbox VMs from images (`dev-sandbox`, `web-server`, `toybox-shell`, `blank`). You get a console, start/stop, snapshots, restore and clone. |
| **More › Mini OS** | A small OS with its own file system, a shell (pipes, `>`/`>>`, `&&`, env vars, history, ps/kill), a JavaScript engine, a package manager with starter apps (`pkg install calculator`, `pkg install sheets`) and an app window that runs your HTML/JS apps. The **OS Creator** builds whole operating systems that run on top of it: a desktop with draggable windows, a taskbar, start menu, notifications and a boot splash (or a phone-style launcher), a built-in terminal, custom apps and commands, themes, a shell prompt, a message of the day and a boot script. Switch between them with the **OS ▾** menu or `osctl boot NAME`. |
| **More › Dev Tools** | HTTP client, JSON formatter, Base64, URL encoding, hashes, a regex tester, timestamps, a sandbox shell, device info and logcat. |
| **More › Settings** | The Claude Code connection, your API key, model and effort, the phone control switch, Ask/Auto mode and where the projects folder is. |

### Claude Projects folder
On first launch Claude Dev creates **Documents/Claude Projects** on your phone with a `welcome` project. Every project is a normal folder, so you can open it with any file manager or copy it to a computer over USB. Android 9 and older ask for storage permission first. On Android 11 and newer you can also allow **All files access** (Projects tab) so Claude can read files you copy into the folder with other apps. Exports go to `Claude Projects/Exports`.

Claude's project tools: `project_list`, `project_create`, `project_open`, `project_run` (web pages open in the browser so Claude can test them), `project_export`, plus `file_read/write/edit/edit_lines/search/find/move/copy/delete`, `file_history/diff/restore` (undo any change), `code_outline`, `code_check` (syntax check), `file_download`, `file_unzip`, `file_info`, `file_hash`, `browser_screenshot` (Claude sees the page it built), `dev_convert`, `show_user` (opens a screen, or a file at a line in the code editor) and `notify`.

### Internet Archive

Claude can search **archive.org** and download from it: `ia_search` (keywords or the Archive's search syntax, filtered by type such as texts, movies, audio or software, sorted by relevance, downloads or date), `ia_item` (an item's details and file list; takes an identifier or an archive.org link) and `ia_download` (a file, a pattern like `*.pdf`, or everything; saved to `Claude Projects/Internet Archive/<item>` unless you say where). Every download is checked against the Archive's MD5, damaged files are deleted and reported, and lending-library files are skipped. Limit: 2 GB and 50 files per download.

### File packer

`pack_files` packs files and folders into **.zip**, **.7z** (LZMA2), **.tar**, **.tar.gz**, **.iso** (an ISO 9660 disc image with Joliet long names, which Windows, macOS and Linux open directly) or **.exe**: a Windows self-extractor that unpacks itself into a folder next to it when opened and can open a file afterwards (`run_after`). `archive_list` and `archive_extract` read all of those, plus `.gz` (and `file_unzip` now handles them too). Paths that would land outside the destination folder are refused.

### Android Emulator

**More › Emulator** is a virtual Android device for testing apps at real device sizes: Pixel 8, Pixel 8 Pro, Galaxy S24, a small phone, a foldable and a tablet, with rotation, font scale, offline mode, a status bar, back/home buttons, a launcher (your web projects, Mini OS apps and OS Creator systems) and a Logcat panel. Apps run in an Android WebView with an `Android` JavaScript interface, the way hybrid Android apps work: `Android.toast()`, `vibrate()`, `notify()`, `share()`, `getItem()/setItem()`, `getDeviceInfo()`, `log()`. Claude drives it with the `emulator` tool (open, tap, type, run JS, rotate, screenshots, logs), or use `/emu` in chat.

It emulates devices for web and hybrid apps; it doesn't boot a full Android system image, because that needs hardware virtualization a phone app can't use. For real APKs, Claude has `apk_info` (package, version, SDKs, permissions) and `apk_install` (opens Android's installer; you confirm).

### Humanize coding

Turn on **Settings › Humanize coding** (or `/humanize on`) and Claude writes code that reads like a person on your team wrote it: it matches the project's existing style, keeps comments few and useful, uses plain names, and leaves out emoji, banners, "Step 1" narration and buzzwords. After each edit a style check points out anything that still reads as machine-written so Claude can clean it up. It only changes style: the code is still tested and double-checked, and Claude never adds fake mistakes.

### App configs

Every project can have an **app config** (`app.json`): name, version, icon, description, the entry file to run, the runner (auto, browser, js, shell), arguments, environment variables, free-form settings, a "check code before each run" switch, and a window size for when it's installed as an app. Edit it from **Projects › Config**, with `/config NAME key=value`, or let Claude use `app_config`. Running a project applies it: web pages read `window.APP_CONFIG` from the generated `app.config.js`, JavaScript gets `APP_CONFIG` and `args`, and shell scripts get the env vars plus `APP_NAME`, `APP_VERSION` and `APP_CONFIG`. `project_install` puts a web project into the Mini OS or onto an OS Creator desktop with its icon, name and window size.

### OS Creator

Claude's OS tools: `os_create`, `os_configure` (theme, wallpaper, logo, layout, prompt, motd, boot script, autostart apps), `os_add_app`, `os_add_command` (JavaScript or Mini OS shell), `os_remove`, `os_boot`, `os_test` (checks every app and command, loads the desktop and sends Claude a screenshot) and `os_export` (turns an OS into a web project in Claude Projects and a .zip). Each OS lives in `/os/NAME` in the Mini OS file system. Apps talk to their OS with `parent.postMessage({os: "notify", text: "Hi"}, "*")`.

### Phone control
Claude can use **any app** on your phone through an Android Accessibility Service. It can open apps, read the screen, tap, type, swipe, scroll, press Back/Home/Recents and send intents.
Turn it on in **Settings → Phone control → Open Accessibility settings → Claude Dev**.
In **Ask mode** (the default), Claude asks before each action that changes something. Switch with `/mode auto` or `/mode ask`.

### Connecting Claude
There are two ways, and you can use both:

- **Claude Code (no API key).** Claude Dev runs an MCP server, and Claude Code connects to it. Claude Code logs in with your Claude account (it shows a link, you sign in and paste its code back), so there's no API key or billing setup; it needs a Claude plan that includes Claude Code. Claude Code then gets every Claude Dev tool: phone apps, projects and files, Browser, VMs, Mini OS, OS Creator and the Emulator.
  Everything is set up on the phone:
  1. In Claude Dev, tap **Connect Claude Code** (or open **Settings › Claude Code connection** and turn it on). It keeps running in the background, with a notification.
  2. Install [Termux](https://f-droid.org/packages/com.termux/), a free terminal app. Expect a few hundred MB of downloads.
  3. Tap **Copy setup command**, open Termux, long-press, tap **Paste** and press Enter. Claude Code has no Android build, so that one command installs a small Debian inside Termux (`proot-distro`), installs Claude Code there with Anthropic's installer, adds Claude Dev to it (`claude mcp add --scope user --transport http claude-dev http://127.0.0.1:8765/mcp --header "Authorization: Bearer <connection code>"`) and starts Claude Code.
  4. Claude Code shows a link to log in: sign in with your Claude account and paste the code back into Termux. Then ask away. Next time, run `proot-distro login debian -- bash -c '$HOME/.local/bin/claude'` in Termux.

  If Claude Code won't run on the phone, turn on **Allow Claude Code on my computer (Wi-Fi)** and run the command Settings shows on your computer instead. Every request needs the connection code, and Claude Code asks before each action unless you allow it. `/mcp` in the chat shows the status and command.
- **Install on a computer (like Roblox Studio MCP).** In **Settings › Claude Code connection**, tap **Make installer**. Claude Dev writes a `Claude Dev Installer` folder to **Documents** on the phone with installer programs for Windows, Mac and Linux and a `claude-dev.json` holding the phone's Wi-Fi address and connection code. Copy the folder to your computer and run the installer: like the Roblox Studio MCP installer, it copies itself to the computer, adds Claude Dev to Claude Desktop (a `claude-dev` entry in `claude_desktop_config.json`, keeping your other servers and saving a `.backup`) and to Claude Code if it's installed, and checks that it can reach the phone. Restart Claude Desktop afterwards. `--uninstall` removes it.

  > 📁 **File transfer recommended:** plug the phone into the computer with a USB cable, tap the USB notification and choose **File transfer**, then open the phone › **Internal storage › Documents › Claude Dev Installer** and copy the whole folder onto the computer. Run the installer from the copy. Don't drop files at the top level of the phone in File Explorer; open Internal storage first.

  The phone and computer must be on the same Wi-Fi, with **Allow Claude Code on my computer (Wi-Fi)** on (Make installer turns it on). The installer's source is in [`installer/`](installer/).
- **API key (in-app chat).** Paste a Claude API key from the Claude Console (`sk-ant-…`) to chat with Claude inside the app. It's billed by usage and stored only in the app's private storage. The default model is `claude-opus-5-5`; change it in Settings or with `/model`.

## Build
- **GitHub Actions:** every push builds the APK and tests it on an emulator. If both pass, it's published on [Releases](https://github.com/noahnoahg1234/Claude-Developer-/releases) as `ClaudeDev.apk`. Each run's **Artifacts** also has it (`ClaudeDev-debug-apk`).
- **Locally:** install Android Studio or the Android SDK (API 35, JDK 17), then run `./gradlew assembleDebug`.

Requires Android 8.0 (API 26) or newer.
