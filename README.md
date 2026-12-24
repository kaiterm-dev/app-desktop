# KaiTerm for JVM desktop

**[Download KaiTerm](https://github.com/kaiterm-dev/KaiTerm/releases/latest)** for Linux, macOS, and Windows from the release repository.

KaiTerm is a desktop connection manager for local shells, SSH, SFTP, FTP, and MySQL/MariaDB. The JVM app uses Compose Desktop for its interface, JediTerm for terminal rendering, Pty4j for local shells, and a built-in libssh2 SSH client. It runs on Linux, macOS, and Windows.

SFTP and FTP open in a terminal tab with an sftp-style command line (`ls`, `cd`, `get`, `put`, `mkdir`, `rm`, `rename`, `chmod`). FTP uses TLS when the server offers it.

## Install

Download the package for your system from [kaiterm.dev](https://kaiterm.dev/#download) or the [GitHub releases](https://github.com/kaiterm-dev/KaiTerm/releases).

- Linux: AppImage, DEB, Flatpak, RPM, Snap (classic confinement), or tar.gz.
- macOS: a universal DMG or ZIP. The app is signed ad hoc and not notarized, so macOS may warn on first launch. Open it with right-click, Open, or allow it in System Settings, Privacy & Security.
- Windows: a setup EXE or a portable ZIP.

On first launch KaiTerm opens a workspace with a local shell. Add a connection from the sidebar. Settings and data live in the config directory: `~/Library/Application Support/KaiTerm` on macOS, `%APPDATA%\KaiTerm` on Windows, and `$XDG_CONFIG_HOME/kaiterm` (default `~/.config/kaiterm`) on Linux. `--config-dir <path>` overrides it. It holds `known_hosts.json` (trusted host keys), `sync-state.json` (the sync session), and `automation.sock` (automation only).

## Build

[BUILD.md](https://github.com/kaiterm-dev/app-desktop/blob/master/BUILD.md) explains how to run, package, and test the app from source.

## Automation

Start KaiTerm with `--automation` to let local scripts drive it. The running app listens on `automation.sock` in its config directory, which only the owner of that directory can use. Send one command from the command line with `--automate`, using the same config directory as the running app:

```sh
KaiTerm --config-dir ~/.config/kaiterm --automate state
KaiTerm --config-dir ~/.config/kaiterm --automate open '{"target": "settings", "category": "ssh"}'
```

Scripts can also write one JSON line per request to the socket, such as `{"command": "connect", "args": {"connection": "<uuid>"}}`, and read one JSON line back: `{"ok": true, "result": ...}` or `{"ok": false, "error": "..."}`.

| Command | Arguments | Effect |
| --- | --- | --- |
| `state` | | Returns connections, clusters, selection, open dialogs, terminal tabs, open Compare workspace tabs, and sidebar state. |
| `locate` | `element` (optional) | Returns window-relative bounds for `connection:<uuid>`, `folder:<path>`, `cluster:<uuid>`, or `terminal`, or every visible element. |
| `select` | `connections` | Selects connections in the tree by uuid. |
| `sidebar` | `visible` | Shows or hides the connection sidebar. |
| `open` / `close` | `target`, plus `category` or `uuid` | Opens or closes `settings`, `connection`, `cluster`, `tunnels`, or `runbooks`. |
| `connect` | `connection` or `cluster` | Opens a saved connection or cluster. |
| `shortcut` | `id` | Runs a keyboard shortcut command, such as `split_vertical` or `open_local_terminal`. |
| `terminal-search` | `text` | Searches the active terminal's output. |
| `compare-screen-buffer` | | Opens a numbered Compare workspace tab for the two to four terminals in the active split, using their current screen buffers. |
| `close-tab` | `tab` (optional) | Closes a terminal tab, the active one by default, without asking for confirmation. |

## MCP server

KaiTerm can act as a Model Context Protocol server, so AI apps such as Claude Code and Codex can list your connections, open them, and run commands in KaiTerm's terminals. KaiTerm hosts the server itself over MCP Streamable HTTP: the AI app connects to the KaiTerm that is already running and never starts it.

![MCP server settings](https://kaiterm.dev/resources/screenshots/jvm-34-settings-mcp.png)

To enable it, open Settings > MCP Server and turn on Enable MCP server. It is off by default, starts and stops immediately, and listens on `127.0.0.1` only, on port 47600 unless you change the port in the same panel. If the port is busy, the panel shows the error and retains the enabled setting. The settings and the access token are stored in `cache.json`, so they are local to the device.

In the same panel, the Add buttons for Claude Code and Codex run the setup on this machine through your login shell (so the `claude` and `codex` commands are found) and show the commands and their output, with the token hidden. Add can be pressed again to repair a changed token or port; Claude Code gets the server for your user, so it works from any directory. The equivalent manual commands, with the current port and token:

```sh
claude mcp remove kaiterm; claude mcp add --scope user --transport http kaiterm http://127.0.0.1:47600/mcp --header "Authorization: Bearer <token>"

codex mcp remove kaiterm; codex mcp add kaiterm --url http://127.0.0.1:47600/mcp && echo 'http_headers = { Authorization = "Bearer <token>" }' >> "${CODEX_HOME:-$HOME/.codex}/config.toml"
```

The displayed JSON masks the token; Copy includes the actual token. Other clients take the equivalent JSON: `{"mcpServers": {"kaiterm": {"url": "http://127.0.0.1:47600/mcp", "headers": {"Authorization": "Bearer <token>"}}}}`. Regenerate token in the panel replaces the token; the old one stops working immediately.

| Tool | Arguments | Effect |
| --- | --- | --- |
| `list_connections` | | Lists saved connections (uuid, name, folder, type, host) and clusters. |
| `search_connections` | `query` | Searches saved connections by UUID, name, folder, type, or host. |
| `list_sessions` | | Lists open terminal sessions with session id, tab title, connection name, and connected state. |
| `open_connection` | `connection` (uuid or exact name), `split` (optional), `timeout_seconds` (default 30) | Opens a connection, waits until it connects, and returns the session id and approved AI memories. Poll `get_connection_status` until it is open before sending commands. |
| `get_connection_status` | `session` | Returns `opening` while connecting or running post-connection actions, `open` when they finish, or `closed`. Reports `startup_actions_failure` if those actions failed. |
| `run_command` | `session`, `command`, `timeout_seconds` (default 60), `background` (default false) | Runs a command in the terminal and returns whether it succeeded, its exit code, its output, and its duration. On timeout it sends Ctrl-C and returns the partial output. With `background` it returns a job id at once and never times out. A session runs one command at a time, and each command runs in its own subshell with no input, so `cd`, `export`, `su`, and `sudo -i` do not carry over to the next call. |
| `get_job` | `job` | Reports whether a background command is still running and, when finished, whether it succeeded, its output, and its duration. |
| `run_on_cluster` | `cluster` (uuid or exact name), `command`, `timeout_seconds` (default 60) | Opens every connection of a cluster in new tabs, runs the command on each in parallel, and returns each host's result. |
| `get_session_info` | `session` | Returns the working directory, user, host, OS, and shell of an idle session, whether it is busy or showing a full-screen program, and whether its post-connection actions finished or failed. |
| `wait_for_output` | `session`, `pattern`, `timeout_seconds` (default 60) | Waits until a regular expression appears on screen or in scrollback, and returns the screen tail. |
| `search_output` | `session`, `pattern`, `context_lines` (default 2, maximum 20) | Searches the whole scrollback and returns matching lines with line numbers and context. |
| `send_input` | `session`, `text`, `press_enter` (default false) | Types raw text, for interactive programs, prompts, and control characters. |
| `interrupt_session` | `session`, `eof` (default false) | Sends Ctrl-C, or Ctrl-D with `eof`, and stops tracking a background command in that session. |
| `read_output` | `session`, `lines` (default 200, maximum 2000), `since` | Returns the screen and scrollback tail as plain text. With `since` (a cursor from an earlier call, 0 for everything) it returns JSON with only the newer lines and the next cursor. |
| `list_remote_files` | `connection`, `path` | Lists a remote directory over SFTP without opening a tab. |
| `read_remote_file` | `connection`, `path`, `max_bytes` (default 100000, maximum 1000000) | Reads a remote text file over SFTP, marking it truncated when cut. |
| `write_remote_file` | `connection`, `path`, `content` (up to 1 MB) | Replaces a remote file with the given text over SFTP. |
| `upload_file` | `connection`, `local_path`, `remote_path` | Starts an SFTP upload, replacing the remote file. |
| `download_file` | `connection`, `remote_path`, `local_path` | Starts an SFTP download to a new local file, never replacing an existing one. |
| `transfer_session_file` | `session`, `direction`, `local_path`, `remote_path` | Starts a transfer through an idle SSH shell using its current privileges; refuses to replace an existing destination. |
| `get_transfer_progress` | `transfer` | Reports a transfer’s progress and final result. |
| `rename_session` | `session`, `title` | Renames the session's tab. |
| `save_connection_memory` | `connection`, `text` | Saves one short fact for a connection, marked as saved through MCP. Your AI app's tool approval is the confirmation. |
| `get_connection_details` | `connection` (uuid or exact name) | Returns a connection's non-secret settings (user, identity name, jump host, persistence, post-connection action names, database route) and what is tied to it (clusters, tunnels, open sessions, approved memories). Never passwords or keys. |
| `get_connection_memories` | `connection` (uuid or exact name) | Returns the AI memories you approved for a connection. They can be stale. |
| `close_session` | `session` | Closes a session and its tab without asking for confirmation. |

File-transfer tools return a transfer ID immediately; poll `get_transfer_progress` for the result. The Read-only switch blocks commands, input, interrupts, closing sessions, file writes and transfers, and memory writes. It still permits opening and renaming sessions; opening a connection can run its configured startup actions.

Security: the server only listens on the loopback interface, never on the network, and rejects every request without the bearer token, with a `Host` other than `127.0.0.1` or `localhost` on its port, or with a non-loopback `Origin`, which blocks other websites and DNS rebinding. Request bodies are limited to 1 MB. The tools can run commands on every connection you have saved, so enable it only for AI apps you trust, keep the token private, and keep your AI app's tool approval prompts on. Commands run in the visible terminal, so you can watch what the AI app does.

## Security and privacy

- SSH, SFTP, FTP (FTPS), and MySQL over SSH check the server's host key or certificate. The host key checking setting is `ask`, `accept-new`, `strict`, or `off`, and trusted fingerprints are kept in `known_hosts.json`.
- Secrets and the sync session are encrypted with a key stored in the local settings. Cloud sync is encrypted on your device before upload.
- The MCP server is off by default, listens on loopback only, and requires a bearer token. The automation socket, started only by `--automation`, can only be used by the owner of the config directory.

## Features

### Connections and workspace

- Organize SSH, SFTP, FTP, and MySQL/MariaDB connections in searchable folders. Drag entries onto a folder or connection, or use the root drop target. Create saved clusters or launch a folder as split panes or separate tabs.
- Browse a selected SSH terminal's remote directories, download files to a new local destination, upload files, and monitor or interrupt active transfers without losing the terminal session. A failed download preserves an existing local file.
- Open local shells and remote sessions in the same workspace. Reorder tabs, split a terminal, swap split panels, change split direction, and pop out or reattach a complete tab.
- Compare the current buffers of two to four terminals in a split, or read the same small remote text file through each shell. Every comparison opens in its own protected workspace tab, where you can select and copy the diff.
- Keep SSH tabs individually resumable with tmux or screen. Use proxy jumps, reusable secrets, custom command paths, and connection-specific settings.
- Connect to MySQL/MariaDB directly or through SSH. Configure TLS and run multi-statement queries in the database terminal.
- Search terminal output, copy and paste through the system clipboard, and adjust themes, fonts, cursor, scrollback, desktop keyboard shortcuts, and tree colors.

### Actions and automation

- Save local, SSH, and SQL Actions in searchable folders. Use template variables and run actions manually from the sidebar or a connection context menu.
- Run Fleet Runbooks against selected connections or folders. Review per-host output and status, stop a run, and retain output captured up to that point.
- Create managed local, remote, and dynamic SSH tunnels and monitor their status. Start eligible tunnels automatically.
- Run Actions before and after connecting, check that a host's port is open first, and fall back to other hosts in a comma-separated list.
- Ask the AI assistant about the connection you are working on.
- Stagger cluster connections, Runbook hosts, and action commands using the connection and command stagger setting.
- Hide commands typed by KaiTerm for Actions, AI, and MCP from bash and zsh history by default. Change this in Terminal settings; the first command in a zsh session may still be recorded.

### Account and data

Sign in under Account & Data to sync your settings between devices, encrypted on your device before upload. To finish a passkey sign-in, enter the confirmation code shown in the browser into KaiTerm. Local backup, restore, and CSV import work without an account.

## Screenshots

![Connection tree and workspace](https://kaiterm.dev/resources/screenshots/jvm-01-main-window.png)

![Split cluster workspace](https://kaiterm.dev/resources/screenshots/jvm-03-first-cluster.png)

![Terminal output search](https://kaiterm.dev/resources/screenshots/jvm-32-terminal-search.png)

![Split-terminal comparison](https://kaiterm.dev/resources/screenshots/jvm-35-compare-screen-buffer.png)

![Connection profile editor](https://kaiterm.dev/resources/screenshots/jvm-04-connection-new.png)

All 35 views are in the [kaiterm.dev gallery](https://kaiterm.dev/#screenshots).

## License

KaiTerm for JVM desktop is free software under the [GNU General Public License version 3](https://github.com/kaiterm-dev/app-desktop/blob/master/LICENSE), with an [additional permission](https://github.com/kaiterm-dev/app-desktop/blob/master/LICENSE-EXCEPTION.md) for pty4j and the bundled Java runtime. The [Android](https://github.com/kaiterm-dev/app-android) and [iPhone and iPad](https://github.com/kaiterm-dev/app-ios) apps are open source too. The account server is not.

The [KaiTerm name and logo](https://github.com/kaiterm-dev/app-desktop/blob/master/TRADEMARKS.md) are reserved. Included libraries, fonts, icons, and themes keep their own licenses, listed in the [third-party notices](https://github.com/kaiterm-dev/app-desktop/blob/master/THIRD-PARTY-NOTICES.md).

Bug reports are welcome. See [Contributing](https://github.com/kaiterm-dev/app-desktop/blob/master/CONTRIBUTING.md) before opening an issue or reporting a vulnerability.

## Support

Questions and bug reports: [support@kaiterm.dev](mailto:support@kaiterm.dev).
