// Claude Dev computer installer.
//
// Works the way the Roblox Studio MCP installer does: run it once and it adds
// Claude Dev to Claude Desktop and Claude Code on this computer. Claude Desktop
// then starts this same program with --stdio, and it passes messages between
// Claude and the Claude Dev app on the phone (over Wi-Fi).
//
// The phone writes claude-dev.json (address, port and connection code) next to
// this program when it makes the installer folder.
package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
)

const configName = "claude-dev.json"
const serverName = "claude-dev"

type config struct {
	Host  string `json:"host"`
	Port  int    `json:"port"`
	Token string `json:"token"`
}

func (c config) url() string { return fmt.Sprintf("http://%s:%d/mcp", c.Host, c.Port) }

func main() {
	args := os.Args[1:]
	switch {
	case len(args) > 0 && args[0] == "--stdio":
		if err := bridge(); err != nil {
			fmt.Fprintln(os.Stderr, "claude-dev:", err)
			os.Exit(1)
		}
	case len(args) > 0 && args[0] == "--uninstall":
		uninstall()
		pause()
	case len(args) > 0 && (args[0] == "--help" || args[0] == "-h"):
		fmt.Println("Claude Dev installer\n  (no options)  add Claude Dev to Claude Desktop and Claude Code\n  --uninstall   remove it\n  --stdio       used by Claude Desktop to talk to the phone")
	default:
		ok := install()
		pause()
		if !ok {
			os.Exit(1)
		}
	}
}

// ---- Paths ----

func exeDir() string {
	p, err := os.Executable()
	if err != nil {
		return "."
	}
	if r, err := filepath.EvalSymlinks(p); err == nil {
		p = r
	}
	return filepath.Dir(p)
}

// Where the installer copies itself, so it keeps working after the download folder is cleaned up.
func installDir() string {
	home, _ := os.UserHomeDir()
	switch runtime.GOOS {
	case "windows":
		if d := os.Getenv("LOCALAPPDATA"); d != "" {
			return filepath.Join(d, "ClaudeDev")
		}
		return filepath.Join(home, "AppData", "Local", "ClaudeDev")
	case "darwin":
		return filepath.Join(home, "Library", "Application Support", "ClaudeDev")
	default:
		return filepath.Join(home, ".local", "share", "claude-dev")
	}
}

// Claude Desktop's config files that exist (or the usual one, if Claude Desktop looks installed).
func desktopConfigs() []string {
	home, _ := os.UserHomeDir()
	var dirs []string
	switch runtime.GOOS {
	case "windows":
		if d := os.Getenv("APPDATA"); d != "" {
			dirs = append(dirs, filepath.Join(d, "Claude"))
		}
		// The Microsoft Store version keeps its settings in a package folder.
		if d := os.Getenv("LOCALAPPDATA"); d != "" {
			if m, _ := filepath.Glob(filepath.Join(d, "Packages", "Claude_*", "LocalCache", "Roaming", "Claude")); m != nil {
				dirs = append(dirs, m...)
			}
		}
	case "darwin":
		dirs = append(dirs, filepath.Join(home, "Library", "Application Support", "Claude"))
	default:
		if d := os.Getenv("XDG_CONFIG_HOME"); d != "" {
			dirs = append(dirs, filepath.Join(d, "Claude"))
		} else {
			dirs = append(dirs, filepath.Join(home, ".config", "Claude"))
		}
	}
	var out []string
	for _, d := range dirs {
		if st, err := os.Stat(d); err == nil && st.IsDir() {
			out = append(out, filepath.Join(d, "claude_desktop_config.json"))
		}
	}
	return out
}

func loadConfig(dir string) (config, error) {
	var c config
	b, err := os.ReadFile(filepath.Join(dir, configName))
	if err != nil {
		return c, fmt.Errorf("can't find %s next to the installer. Copy the whole \"Claude Dev Installer\" folder from the phone, not just the program", configName)
	}
	if err := json.Unmarshal(b, &c); err != nil {
		return c, fmt.Errorf("%s is damaged: %v. Make a new installer in Claude Dev", configName, err)
	}
	if c.Host == "" || c.Port == 0 || len(c.Token) < 16 {
		return c, fmt.Errorf("%s is incomplete. Make a new installer in Claude Dev", configName)
	}
	return c, nil
}

// ---- Install ----

func say(format string, a ...any) { fmt.Printf(format+"\n", a...) }

func install() bool {
	say("Claude Dev installer")
	say("====================")
	src := exeDir()
	cfg, err := loadConfig(src)
	if err != nil {
		say("[X] %v", err)
		return false
	}
	say("Phone: %s", cfg.url())

	// 1. Copy this program and its settings somewhere permanent.
	dest := installDir()
	exe, _ := os.Executable()
	target := filepath.Join(dest, filepath.Base(exe))
	if err := os.MkdirAll(dest, 0o755); err != nil {
		say("[X] Couldn't create %s: %v", dest, err)
		return false
	}
	if filepath.Clean(src) != filepath.Clean(dest) {
		if err := copyFile(exe, target, 0o755); err != nil {
			say("[X] Couldn't copy the program to %s: %v", dest, err)
			return false
		}
		if err := copyFile(filepath.Join(src, configName), filepath.Join(dest, configName), 0o600); err != nil {
			say("[X] Couldn't copy %s: %v", configName, err)
			return false
		}
	}
	say("[OK] Installed to %s", dest)

	// 2. Check the phone answers (it's fine if not: Claude connects later).
	if n, err := probe(cfg); err == nil {
		say("[OK] Reached Claude Dev on the phone: %d tools", n)
	} else {
		say("[!] Couldn't reach the phone right now (%v).", err)
		say("  That's OK; it's set up anyway. Before using it, make sure Claude Dev's Claude Code")
		say("  connection is on, \"Allow Claude Code on my computer (Wi-Fi)\" is on, and both are on the same Wi-Fi.")
	}

	// 3. Claude Desktop.
	added := 0
	for _, path := range desktopConfigs() {
		if err := addToDesktop(path, target); err != nil {
			say("[X] Claude Desktop (%s): %v", path, err)
		} else {
			say("[OK] Added to Claude Desktop (%s)", path)
			added++
		}
	}
	if added == 0 {
		say("- Claude Desktop isn't installed (no settings folder found). Install it, open it once, then run this again.")
	}

	// 4. Claude Code.
	if claude := findClaude(); claude != "" {
		_ = exec.Command(claude, "mcp", "remove", "--scope", "user", serverName).Run()
		out, err := exec.Command(claude, "mcp", "add", "--scope", "user", "--transport", "http", serverName, cfg.url(),
			"--header", "Authorization: Bearer "+cfg.Token).CombinedOutput()
		if err != nil {
			say("[X] Claude Code: %v %s", err, strings.TrimSpace(string(out)))
		} else {
			say("[OK] Added to Claude Code (all folders)")
			added++
		}
	} else if path := claudeCodeConfig(); path != "" {
		// The claude command isn't on this window's PATH, but Claude Code has been used here:
		// add the server to its user settings file directly.
		if err := addToClaudeCode(path, cfg); err != nil {
			say("[X] Claude Code (%s): %v", path, err)
		} else {
			say("[OK] Added to Claude Code (%s)", path)
			added++
		}
	} else {
		say("- Claude Code isn't installed on this computer (skipped).")
	}

	say("")
	if added == 0 {
		say("Nothing to add Claude Dev to yet. Install Claude Desktop or Claude Code, then run this again.")
		return false
	}
	say("Done. Restart Claude Desktop (quit it fully, then open it), then ask Claude to")
	say("\"use claude-dev to list my projects\". In Claude Code, close it and start it again; then /mcp shows claude-dev.")
	say("If the phone's Wi-Fi address changes, make a new installer in Claude Dev and run it again.")
	return true
}

func uninstall() {
	for _, path := range desktopConfigs() {
		if err := removeFromDesktop(path); err == nil {
			say("[OK] Removed from Claude Desktop (%s)", path)
		}
	}
	if claude := findClaude(); claude != "" {
		if exec.Command(claude, "mcp", "remove", "--scope", "user", serverName).Run() == nil {
			say("[OK] Removed from Claude Code")
		}
	} else if path := claudeCodeConfig(); path != "" && removeFromDesktop(path) == nil {
		say("[OK] Removed from Claude Code")
	}
	dir := installDir()
	_ = os.Remove(filepath.Join(dir, configName))
	say("Done. You can delete %s.", dir)
}

func copyFile(src, dst string, mode os.FileMode) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	tmp := dst + ".tmp"
	out, err := os.OpenFile(tmp, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, mode)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	if err := out.Close(); err != nil {
		return err
	}
	_ = os.Remove(dst) // Windows can't rename over an existing file.
	return os.Rename(tmp, dst)
}

// readDesktop reads Claude Desktop's config, keeping every setting it already has.
func readDesktop(path string) (map[string]any, error) {
	root := map[string]any{}
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return root, nil
	}
	if err != nil {
		return nil, err
	}
	if len(bytes.TrimSpace(b)) == 0 {
		return root, nil
	}
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.UseNumber() // keep big numbers exactly as they were
	if err := dec.Decode(&root); err != nil {
		return nil, fmt.Errorf("its settings file isn't valid JSON, so it was left alone (%v)", err)
	}
	return root, nil
}

func writeDesktop(path string, root map[string]any) error {
	if b, err := os.ReadFile(path); err == nil {
		_ = os.WriteFile(path+".backup", b, 0o600)
	}
	out, err := json.MarshalIndent(root, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(path, append(out, '\n'), 0o600)
}

func addToDesktop(path, exe string) error {
	root, err := readDesktop(path)
	if err != nil {
		return err
	}
	servers, _ := root["mcpServers"].(map[string]any)
	if servers == nil {
		servers = map[string]any{}
	}
	servers[serverName] = map[string]any{"command": exe, "args": []string{"--stdio"}}
	root["mcpServers"] = servers
	return writeDesktop(path, root)
}

func removeFromDesktop(path string) error {
	root, err := readDesktop(path)
	if err != nil {
		return err
	}
	servers, _ := root["mcpServers"].(map[string]any)
	if servers == nil || servers[serverName] == nil {
		return errors.New("not there")
	}
	delete(servers, serverName)
	return writeDesktop(path, root)
}

// findClaude finds the claude command, also in the places its installers use when
// they aren't on PATH (common when the installer is opened by double-clicking).
func findClaude() string {
	if p, err := exec.LookPath("claude"); err == nil {
		return p
	}
	home, _ := os.UserHomeDir()
	var spots []string
	if runtime.GOOS == "windows" {
		spots = []string{
			filepath.Join(home, ".local", "bin", "claude.exe"),
			filepath.Join(os.Getenv("APPDATA"), "npm", "claude.cmd"),
		}
	} else {
		spots = []string{
			filepath.Join(home, ".local", "bin", "claude"),
			filepath.Join(home, ".claude", "local", "claude"),
			filepath.Join(home, ".npm-global", "bin", "claude"),
			"/opt/homebrew/bin/claude",
			"/usr/local/bin/claude",
		}
	}
	for _, p := range spots {
		if fi, err := os.Stat(p); err == nil && !fi.IsDir() {
			return p
		}
	}
	return ""
}

// claudeCodeConfig is Claude Code's user settings file, if Claude Code has been used here.
func claudeCodeConfig() string {
	home, err := os.UserHomeDir()
	if err != nil {
		return ""
	}
	p := filepath.Join(home, ".claude.json")
	if _, err := os.Stat(p); err != nil {
		return ""
	}
	return p
}

// addToClaudeCode adds the phone to Claude Code's user-scope MCP servers.
func addToClaudeCode(path string, cfg config) error {
	root, err := readDesktop(path)
	if err != nil {
		return err
	}
	servers, _ := root["mcpServers"].(map[string]any)
	if servers == nil {
		servers = map[string]any{}
	}
	servers[serverName] = map[string]any{
		"type":    "http",
		"url":     cfg.url(),
		"headers": map[string]string{"Authorization": "Bearer " + cfg.Token},
	}
	root["mcpServers"] = servers
	return writeDesktop(path, root)
}

func pause() {
	// Keep the window open when the installer was opened by double-clicking.
	if fi, err := os.Stdin.Stat(); err == nil && fi.Mode()&os.ModeCharDevice != 0 {
		fmt.Print("\nPress Enter to close.")
		bufio.NewReader(os.Stdin).ReadString('\n')
	}
}

// ---- Talking to the phone ----

var client = &http.Client{Timeout: 10 * time.Minute}

type phone struct {
	cfg     config
	mu      sync.Mutex
	session string
}

func (p *phone) post(body []byte) (int, []byte, error) {
	req, err := http.NewRequest("POST", p.cfg.url(), bytes.NewReader(body))
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Authorization", "Bearer "+p.cfg.Token)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")
	p.mu.Lock()
	if p.session != "" {
		req.Header.Set("Mcp-Session-Id", p.session)
	}
	p.mu.Unlock()
	resp, err := client.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	if s := resp.Header.Get("Mcp-Session-Id"); s != "" {
		p.mu.Lock()
		p.session = s
		p.mu.Unlock()
	}
	b, err := io.ReadAll(resp.Body)
	return resp.StatusCode, b, err
}

// probe initializes a session and counts the tools, to check the phone answers.
func probe(cfg config) (int, error) {
	p := &phone{cfg: cfg}
	short := client
	client = &http.Client{Timeout: 5 * time.Second}
	defer func() { client = short }()
	init := `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"claude-dev-installer","version":"1"}}}`
	code, _, err := p.post([]byte(init))
	if err != nil {
		return 0, err
	}
	if code == 401 {
		return 0, errors.New("the phone refused the connection code; make a new installer in Claude Dev")
	}
	code, b, err := p.post([]byte(`{"jsonrpc":"2.0","id":2,"method":"tools/list"}`))
	if err != nil {
		return 0, err
	}
	if code != 200 {
		return 0, fmt.Errorf("HTTP %d", code)
	}
	var r struct {
		Result struct {
			Tools []any `json:"tools"`
		} `json:"result"`
	}
	if err := json.Unmarshal(b, &r); err != nil {
		return 0, err
	}
	return len(r.Result.Tools), nil
}

// bridge passes MCP messages between Claude Desktop (stdin/stdout) and the phone (HTTP).
func bridge() error {
	cfg, err := loadConfig(exeDir())
	if err != nil {
		return err
	}
	p := &phone{cfg: cfg}
	var outMu sync.Mutex
	write := func(b []byte) {
		outMu.Lock()
		defer outMu.Unlock()
		os.Stdout.Write(bytes.TrimSpace(b))
		os.Stdout.Write([]byte("\n"))
	}
	fail := func(id json.RawMessage, msg string) {
		e, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": id, "error": map[string]any{"code": -32000, "message": msg}})
		write(e)
	}
	in := bufio.NewReader(os.Stdin)
	var wg sync.WaitGroup
	for {
		line, err := in.ReadBytes('\n')
		if len(bytes.TrimSpace(line)) > 0 {
			msg := append([]byte(nil), line...)
			var head struct {
				ID     json.RawMessage `json:"id"`
				Method string          `json:"method"`
			}
			_ = json.Unmarshal(msg, &head)
			// initialize goes first and alone, so the session id is known before anything else.
			run := func() {
				code, body, err := p.post(msg)
				hasID := len(head.ID) > 0 && string(head.ID) != "null"
				switch {
				case err != nil:
					if hasID {
						fail(head.ID, fmt.Sprintf("Can't reach Claude Dev on the phone at %s. Check that its Claude Code connection and \"Allow Claude Code on my computer (Wi-Fi)\" are on, and that the phone and this computer are on the same Wi-Fi. (%v)", cfg.Host, err))
					}
				case code == 401:
					if hasID {
						fail(head.ID, "The phone refused the connection code. Make a new installer in Claude Dev and run it again.")
					}
				case code == 200 && len(bytes.TrimSpace(body)) > 0:
					write(body)
				case code >= 400 && hasID:
					fail(head.ID, fmt.Sprintf("Claude Dev answered HTTP %d", code))
				}
			}
			if head.Method == "initialize" {
				wg.Wait()
				run()
			} else {
				wg.Add(1)
				go func() { defer wg.Done(); run() }()
			}
		}
		if err != nil {
			wg.Wait()
			if err == io.EOF {
				return nil
			}
			return err
		}
	}
}
