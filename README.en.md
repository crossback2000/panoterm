# PanoTerm

[한국어](README.md) | **English**

> An Android SSH client for running AI coding agents: built-in Tailscale, native terminal, local-only data

| Item | Details |
|---|---|
| Platform | Android 12 (API 31) or later, arm64-v8a |
| UI languages | English, Korean |
| License | [MIT](LICENSE) |
| Distribution | [GitHub Releases](../../releases) (signed APK, in-app auto-update) |
| Related documents | [Design](DESIGN.en.md) · [Security policy](SECURITY.md) · [Third-party notices](THIRD_PARTY_NOTICES.en.md) |

---

## Contents

1. [Overview](#1-overview)
2. [System requirements](#2-system-requirements)
3. [Features](#3-features)
4. [Architecture](#4-architecture)
5. [Security and privacy](#5-security-and-privacy)
6. [Installation and setup](#6-installation-and-setup)
7. [Recommended server configuration](#7-recommended-server-configuration)
8. [Keyboard and shortcuts](#8-keyboard-and-shortcuts)
9. [Update policy](#9-update-policy)
10. [Developer guide](#10-developer-guide)
11. [CI/CD and release management](#11-cicd-and-release-management)
12. [Project layout](#12-project-layout)
13. [Known limitations](#13-known-limitations)
14. [Support policy](#14-support-policy)
15. [License and trademarks](#15-license-and-trademarks)

---

## 1. Overview

PanoTerm is an Android SSH client for running AI coding agents such as Claude Code from a phone. It embeds a Tailscale node, so it reaches servers on your tailnet without a separate VPN, and it is designed to make wide terminal output, such as tables and long logs, readable on a phone screen.

### Key capabilities

| Area | What it provides |
|---|---|
| **Readability** | Pinch zoom sets the font size and column count; the bundled D2Coding font keeps tables with Korean text aligned |
| **Connectivity** | Built-in Tailscale (no VPN slot used), automatic tmux attach, keepalive and automatic reconnect |
| **Agent operations** | Choice buttons, activity tabs, work finished notifications, replies from notifications, prompt composer, autocomplete |
| **Security** | Keys kept in Android Keystore / StrongBox, host key verification (TOFU), signature- and hash-verified updates |
| **Privacy** | No account, ads, payments, cloud sync or usage analytics. All data stays on the device |

---

## 2. System requirements

| Category | Requirement |
|---|---|
| Client OS | Android 12 (API 31) or later |
| CPU architecture | arm64-v8a (32-bit devices are not supported) |
| Network | A Tailscale tailnet, or an SSH server reachable directly (public IP, same LAN) |
| Server | OpenSSH-compatible SSH server. tmux recommended (the app offers to install it) |
| Per-app language | Android 13 or later (Android 12 follows the device language) |
| Recommended peripheral | Bluetooth hardware keyboard (verified with Logitech K380) |

---

## 3. Features

### 3.1 Readability

| Feature | Description |
|---|---|
| **Font size** | Pinch to change the font size between 5 and 32; the number of columns that fit the screen changes with it. The size is saved per host. Wide tables and command output fit more columns in landscape. |
| **Find in output** (`🔍`) | Searches past output and jumps to each match (▲ previous, ▼ next). Inside tmux it searches tmux's whole history with tmux's copy-mode search. All-lowercase queries are case-insensitive. |
| **Built-in D2Coding font** | Korean characters are exactly two columns wide, so tables mixing Korean and Latin text stay aligned. |
| **Native terminal** | A terminal emulator written in Kotlin draws the screen directly with Canvas. Screens are interpreted as xterm.js 6.0.0 does, except that emoji clusters (skin tones, flags, ZWJ sequences, VS16) take the widths tmux gives them and wide characters tmux redraws are kept as tmux shows them, and the display keeps up with heavy output. Box-drawing characters are drawn as shapes rather than font glyphs, so lines join without gaps. Pixel-smooth inertial scrolling. |

### 3.2 AI agent workflow

- **Choice buttons**: when Claude Code asks for permission ("Do you want to proceed?") or asks any question with choices, a bar of numbered buttons (1 / 2 / 3 … / Esc) appears below the terminal, so one tap answers without the keyboard. In multiple-choice questions the numbers toggle the checkboxes and **Next →** moves on to submitting. Can be turned off in settings.
- **Activity tabs**: each session and tmux window shows working (blue), waiting for input or approval (orange) or idle (green); tap to switch.
- **Notifications**: while you are in another app, an Android notification tells you when the agent is waiting (Claude Code hook, terminal bell, choices on screen).
- **Work finished notifications**: when Claude finishes something that took more than 15 seconds, you get a notification. It is read from Claude's working indicator on screen (spinner, "esc to interrupt"), so no server-side hook is needed. Nothing is sent twice when an approval prompt or a hook notification has already told you.
- **Reply from notifications**: when choices are on screen, pick one with the notification's buttons (1 / 2 / 3 or Esc); otherwise send a prompt from the notification's reply field. Multiple-choice questions are answered in the app. Works only while the device is unlocked, and nothing is sent if the screen changed after the notification.
- **Focus reporting**: while the terminal is on screen and the app is in the foreground, the running program is told it has focus.
- **Prompt composer** (`✎`): write and edit a long prompt over several lines in a normal text field, then send it at once. Unsent text stays as a per-host draft, and sent prompts can be reused from the recent history (30 entries).
- **Autocomplete**: suggests `/` commands in Claude's input box, user commands (`~/.claude/commands`), skills, `@` files and `cd` paths in the shell. Server lookups run on a separate SSH channel and never mix with terminal input.
- **Smart selection**: a long press on Claude's input box selects everything typed and copies it without the `❯` and the line breaks added for the screen width. In output, select a word and widen it from the toolbar: **sentence → paragraph → answer → all**; answers are copied without the `●`/`⎿` markers and indentation. **Handles** at both ends move the start and end separately, with a magnifier showing the boundary while you drag. Dragging to the top or bottom edge scrolls; dragging to the left or right edge reaches the first or last cell of the line. Inside tmux a selection can also go past one screen: for output that stays in tmux's history (a shell, Claude Code's default mode), dragging to the top edge fetches that history and the selection carries on into it; a program that handles the mouse itself (such as Claude Code's full-screen mode) gets the drag as soon as it reaches the edge, scrolls and selects on its own, and on release the text it copied (a tmux buffer) goes to the phone clipboard.
- **Command palette** (`⚡`): sends commands such as `/compact`, `/clear` or `claude --continue` in one tap. Add, edit, delete and reorder them under Settings → Edit command palette.
- **Queue while working** (`^X`): while Claude is working, Enter sends at once and interrupts it. Type a message and press `^X` → Enter to queue it instead, so it is sent after the current step without interrupting. Add `^X` to the on-screen key row to use it.
- **File browser** (`📁`): an SFTP browser that opens in the terminal's current folder, with a syntax-highlighting viewer and a simple editor. It asks before overwriting a file that changed on the server, saves by atomic replacement and opens `.env` files with values masked. Long-press a file to **save it to the phone**.
- **Images and files** (`🖼`, `📎`): upload photos or any files (PDF, logs, zip, …), several at once, to `~/.cache/panoterm/` on the server and insert their paths into the prompt. No size limit (sent in chunks) and cancellable from the progress bar. Uploaded files are deleted after 7 days.
- **Share to PanoTerm**: choose "Share → PanoTerm" in the gallery, a file manager or a browser to upload into an open session and insert the path (text is pasted as is).
- **Port forwarding preview**: open a development server on the server (e.g. `localhost:3000`) in the phone's browser. Traffic goes through the open SSH connection, so it works for servers reached over Tailscale; it is unavailable if the server's `sshd_config` sets `AllowTcpForwarding no`. Closes automatically after 30 minutes without use.

### 3.3 Connections and sessions

- **Built-in Tailscale** (tsnet, userspace): does not use Android's VPN slot, so it works alongside other VPNs. After signing in you can add hosts straight from the tailnet device list.
- **Direct connections**: turn off "Connect via Tailscale (tailnet)" for a host to reach a server on a public IP or the same Wi-Fi without Tailscale. Host key checks and authentication work the same.
- **Automatic tmux attach**: connecting attaches to the configured tmux session. tmux is started detached from the login session, so work survives even when the server kills user processes on logout (`KillUserProcesses=yes`). If tmux is missing, the app finds the package manager (apt, dnf, yum, pacman, zypper, apk, brew, pkg) and helps install it.
- **Keepalive and reconnect**: the connection is checked every 15 seconds and treated as lost only after 3 missed replies in a row (as OpenSSH's `ServerAliveCountMax`). When the network changes or drops, it reconnects with exponential backoff; when login is refused it does not retry, to avoid account lockouts.
- **Background**: a foreground service and wake lock are held only while a session is open.
- **Home screen shortcuts** for frequently used hosts.

### 3.4 Input

- The phone keyboard composes text exactly as in a normal text field, and only committed text is sent to the server. Samsung Keyboard, Gboard, Cheonjiin and Japanese input follow the same rules.
- Bluetooth hardware keyboard shortcuts, CapsLock→Ctrl and volume key→Ctrl. The hardware Esc key always goes to the terminal and never leaves the session.
- Mouse and touchpad wheel scroll the scrollback (3 lines a notch). Programs with mouse mode on, such as tmux `mouse on` or vim, receive the wheel events directly; full-screen programs without scrollback, such as `less`, `man` or `git log`, receive ↑/↓ keys.
- Inside tmux, swiping up fetches the pane's tmux history, 1,000 lines at a time, and shows it as the app's own scrollback, colors and line breaks intact: long-press selection, handles, the magnifier and sentence/paragraph widening work across all of it. Scrolling back to the bottom or typing returns to the live screen; output that arrived meanwhile shows then. With split panes, the active pane's history is re-wrapped to the screen width.
- Programs that handle the mouse themselves (such as Claude Code's full-screen mode) and programs that draw their own screen (vim, less) scroll on their own. While tmux copy mode (search) is on, swiping scrolls copy mode, and typing leaves it on its own so the input goes through.

### 3.5 Theme

- Settings → Theme: follow system, dark (default) or light. The app and the terminal change together.
- The light terminal uses 16 colors tuned for a white background (based on GitHub Light). Programs that ask for the background color (OSC 11) get the current theme's.
- Claude Code has its own color setting: match it with `/theme` inside Claude.
- The status bar and navigation bar icons also follow the app theme, not the system's.

### 3.6 Customizing the screen

Three editors share one layout (grouped cards, reordering by dragging the ≡ handle).

| Editor | Opened from | Contents |
|---|---|---|
| On-screen key row | Settings → Edit on-screen key row | A live preview of the key row. Keys you can add are grouped as Claude Code, control, move & edit and symbols, each with a description. ⏎ Enter always stays at the right end. |
| Terminal top-bar icons | Settings → Edit terminal top-bar icons, the terminal's ⋮ menu | A live preview of the top bar. Checked icons go on the top bar, the rest into the ⋮ menu. On a narrow screen 4–5 fit well. |
| Command palette | Settings → Edit command palette | Tap a command to edit its name, text and whether Enter is sent, or to delete it. |

Resetting to the defaults asks first.

---

## 4. Architecture

```
┌──────────────────────────────────────────────────────────────┐
│ Android app (Kotlin, Jetpack Compose)                         │
│  ├─ UI · key input (ImeMirror) · notifications · fg service   │
│  ├─ Terminal: Kotlin emulator (xterm.js 6 port) + Canvas      │
│  └─ Key storage: Android Keystore (StrongBox / TEE)           │
│                    ↕ JNI (gomobile bind)                      │
│ Go core (core.aar)                                            │
│  ├─ tsnet           built-in Tailscale (userspace networking) │
│  ├─ x/crypto/ssh    SSH sessions, PTY, keepalive, forwarding  │
│  └─ pkg/sftp        file browser, upload/download, atomic save│
└──────────────────────────────────────────────────────────────┘
```

The UI and the terminal are native Kotlin code; networking and SSH are handled by the Go core. Design decisions and their rationale are in [DESIGN.en.md](DESIGN.en.md).

---

## 5. Security and privacy

| Area | Implementation |
|---|---|
| Authentication | SSH public key (recommended) and password authentication. Passwords are sent with `password` and `keyboard-interactive`; a rejected password is not sent again. |
| Private keys and passwords | Ed25519 keys and host passwords are encrypted with an Android Keystore AES-GCM key in app storage. |
| Hardware keys | Optionally an EC P-256 key generated in StrongBox (TEE if unavailable) that never leaves the chip. With "Confirm with fingerprint on each use", nothing is signed without biometric authentication. |
| Server verification | The host key fingerprint is confirmed on first connection (TOFU), and if it changes the old and new fingerprints are shown side by side and replacing it takes two taps. |
| App lock | Biometric authentication can be required when opening the app and when opening a new session. |
| Screen protection | When turned on in settings, blocks screenshots, screen recording and the recent-apps preview. |
| Algorithms | Key exchange prefers the post-quantum hybrid ML-KEM-768+X25519, with 256-bit ciphers (AES-256-GCM, ChaCha20-Poly1305) and SHA-2 MACs and signatures only. Old servers can be reached with the per-host "Legacy server compatibility" option. |
| Backups | Exported files are encrypted with Argon2id (256 MiB) + AES-256-GCM. Saved host passwords are included; hardware keys are not. |
| Update integrity | A downloaded APK is installed only if its signing certificate matches the installed app and its SHA-256 hash matches the release. |
| Clipboard and links | Server→phone clipboard (OSC 52) is off by default. OSC 8 links show the real address and ask for confirmation. Copied text is marked sensitive, and a multi-line paste that would run right away asks first. |
| Data collection | No analytics or telemetry. The only outbound request is the update check (GitHub API), which can be turned off in settings. |
| Supply chain | CI actions are pinned to commit SHAs, the Gradle wrapper is verified as an official release, and Dependabot proposes dependency updates. |

Please report security vulnerabilities privately as described in the [security policy](SECURITY.md), not in public issues.

---

## 6. Installation and setup

1. Download the latest `PanoTerm-x.y.z.apk` from [Releases](../../releases) and install it ("Install unknown apps" must be allowed).
2. Tap **Tailscale sign-in** and approve in the browser. Skip this if you only use direct connections.
3. Under **SSH keys**, create a key and add its public key to `~/.ssh/authorized_keys` on the server. Skip this to sign in with a password only.
4. Tap a device's **+** in the tailnet device list, or enter an address with the **Add host** button; set the user and sign-in method (SSH key or password) and save.
5. Confirm the server's host key fingerprint on the first connection.

**Language**: the app follows the device language (Korean if the device is in Korean, English otherwise). On Android 13 or later you can change it under **Settings → Language** or in the system's per-app language settings.

**Moving to a new device**: Settings → Backup → Export saves hosts, keys, server fingerprints and the command list in one encrypted file; import it on the new device.

---

## 7. Recommended server configuration

### 7.1 tmux

`~/.tmux.conf`:

```
set -g mouse on
set -g extended-keys on          # pass extended keys such as Shift+Enter
set -g set-clipboard on          # copy from the server to the phone clipboard (also enable it in the app)
set -g allow-passthrough on      # let notification sequences through tmux
set -g history-limit 50000
set -ga update-environment MOBILE_TERM
```

Besides the standard paths, tmux is looked up in Homebrew (`/opt/homebrew/bin`), linuxbrew, `~/.local/bin` and nix paths. If it is not found, the app opens a plain shell and offers an **Install tmux** button in the warning banner. On Windows servers, run tmux inside WSL.

### 7.2 Claude Code

Connections from the app set `MOBILE_TERM=1`. Add the following to `~/.claude/CLAUDE.md` to get narrow answers on mobile:

```
- If the environment variable MOBILE_TERM is set, I'm on a phone: avoid wide tables,
  prefer short bullet lists and keep lines under ~60 characters.
```

### 7.3 Notification hook

Waiting, choice and work finished notifications work without any server setup. To receive Claude Code's own notification messages as well, copy [`extras/claude-notify.sh`](extras/claude-notify.sh) to `~/.claude/` (`chmod +x`) and register it as a hook in `~/.claude/settings.json` as described in the file.

---

## 8. Keyboard and shortcuts

Based on the Logitech K380. On the K380, Fn+Esc locks Fn so F1–F12 work directly.

| Key | Action |
|---|---|
| Shift+Tab | Switch Claude Code mode (`ESC [ Z`) |
| Shift+Enter, Alt+Enter | New line without sending |
| Ctrl+Backspace | Delete word |
| Shift+Space | Switch input language (follows the phone keyboard's setting) |
| Ctrl+Shift+V / C | Paste / copy |
| Ctrl+Shift+P | Command palette |
| Ctrl+Shift+K | Prompt composer (Ctrl+Enter sends from the composer) |
| Ctrl+Shift+E | File browser (Ctrl+S saves while editing) |
| Ctrl+Shift+S | Find in output (Enter previous, Shift+Enter next, Esc close) |
| Ctrl+Alt+= / − | Font size |
| Ctrl+Alt+T | Show/hide tmux key bar |
| Ctrl+Tab | Next session |
| CapsLock | Use as Ctrl (enable in settings) |

Without a hardware keyboard, use the on-screen key row. The default set is Tab, Esc, cursor pad (`◀ ▶`), arrow keys, command palette (`⚡`), `/`, ⌫ and Enter. Under Settings → Edit on-screen key row you can add ⇧Tab, double Esc, ^X (queue while working), ^O, ^C, Ctrl/Alt, symbol keys and more, and reorder them ([3.6](#36-customizing-the-screen)).

---

## 9. Update policy

- The app checks GitHub releases when opened (at most once every 6 hours).
- With auto-update on, new versions are downloaded and installed. Downloads are Wi-Fi only by default.
- If sessions are open, installation waits until they are all closed (installing closes the app). Open the app again once it is done.
- The signing certificate and SHA-256 hash are verified before installation (see [section 5](#5-security-and-privacy)).
- The first time, "Allow from this source" must be granted.

---

## 10. Developer guide

### 10.1 Build environment

| Tool | Version |
|---|---|
| JDK | 17 |
| Gradle | 9.9.3 (wrapper included) |
| Android Gradle Plugin | 9.5.3 |
| Android SDK | platform `android-37.2`, build-tools 37.0.0 (compileSdk/targetSdk 37, minSdk 31) |
| Android NDK | 30.0.16248370 (requires an x86_64 host) |
| Go | as in `core/go.mod` (currently 1.27.4) |
| Node.js | only to regenerate emulator reference data (`tools/vt-reference`) |

### 10.2 Build

```bash
bash scripts/build-core.sh        # Go core → app/libs/core.aar (Windows: scripts/build-core.ps1)
./gradlew assembleDebug           # debug build
./gradlew assembleRelease         # release build (signing config required)
```

Release signing settings are read from `~/.panoterm/keystore.properties` outside the repository (or the file named by `PANOTERM_KEYSTORE_PROPS`).

```
storeFile=/path/to/release.jks
storePassword=...
keyAlias=panoterm
keyPassword=...
```

### 10.3 Testing and quality

```bash
cd core && go test ./...                  # Go core: connect, keepalive, SFTP, forwarding against a test SSH server
./gradlew testDebugUnitTest lintDebug     # Kotlin unit, differential and rendering tests + lint
```

| Kind | Scope |
|---|---|
| Unit tests | Input (IME), key encoding, output detection, agent status, choice and working detection (captured real Claude Code screens), autocomplete, backup encryption, tmux commands and more |
| Differential tests | The terminal emulator (`VtDifferentialTest`), approval prompt and selection detection (`PanoTextDifferentialTest`) and link detection (`TermTextDifferentialTest`) are compared cell by cell with a JavaScript reference built on xterm.js 6.0.0, on fixed cases, recordings of real programs and fuzzed input. The comparison runs with the tmux emoji widths and wide-character handling off; those are checked against values measured in tmux (`TmuxClusterTest`) |
| tmux tests | Against a real tmux server (its own socket, apart from the user's sessions): fetching history and joining pages, also while output keeps coming and old lines are trimmed (`TmuxHistoryTest`); selecting past one screen, the history view and handing a drag to a mouse program in a `TerminalView` drawn by a tmux client in a pty (`CopyBeyondScreenTest`). Skipped without tmux |
| Rendering tests | `TerminalView` and the main screens (host list and form, the three editors, the terminal's top bar, key row and approval bar) are drawn in dark and light with Android's graphics stack under Robolectric, checking colors and text contrast |
| Static analysis | Android lint. Any lint error fails CI (e.g. an API newer than minSdk) |

Reference data for the differential tests is generated with [`tools/vt-reference`](tools/vt-reference/README.md). When you change emulator behavior, regenerate it and review the differences.

### 10.4 Localization

UI strings live in `app/src/main/res/values/strings.xml` (English, default) and `values-ko/strings.xml` (Korean). Add a language with `values-<language code>/strings.xml`; the per-app language list for Android 13 or later is generated at build time.

### 10.5 Third-party assets

D2Coding and the license texts are checked in. To change them run `scripts/fetch-assets.ps1`; when Go dependencies change, run `scripts/gen-go-licenses.ps1`. Follow the rules in [THIRD_PARTY_NOTICES.en.md](THIRD_PARTY_NOTICES.en.md#5-rules-for-adding-dependencies) when adding a dependency.

---

## 11. CI/CD and release management

### 11.1 Pipelines

| Workflow | Trigger | Jobs |
|---|---|---|
| `CI` / test | push to `main`, every PR | Gradle wrapper validation, Go tests, Go core build, app unit tests, lint, debug build. Uses no secrets, so it is safe for PRs from forks. |
| `CI` / emails | push to `main`, every PR | Checks that every new commit's author and committer email is a GitHub noreply address |
| `Release` | `vX.Y.Z` tag | Signed APK build, signing certificate check, SHA-256, GitHub release |

### 11.2 Versioning

- Versions follow `MAJOR.MINOR.PATCH`. Structural changes and major features bump MINOR; fixes and small improvements bump PATCH.
- Only final releases are published, with no release candidates.
- Changes for each version are published with its GitHub release.

### 11.3 Release procedure

1. Open a PR from a feature branch and merge it into `main` once CI passes.
2. Write `release-notes/vX.Y.Z.md`, bump the version in `app/build.gradle.kts` and commit.
3. `git tag vX.Y.Z && git push origin vX.Y.Z` → the `Release` workflow publishes the APK, and installed apps pick it up through auto-update.

### 11.4 Signing key management

The signing key is not in the repository; it exists only in encrypted Actions secrets (`PANOTERM_KEYSTORE_B64`, `PANOTERM_STORE_PASSWORD`, `PANOTERM_KEY_ALIAS`, `PANOTERM_KEY_PASSWORD`). The release workflow fails if the APK's signing certificate differs from `EXPECTED_CERT_SHA256` (a changed signature would stop existing installs from updating). To distribute a fork, register your own key in secrets and change this value.

---

## 12. Project layout

```
core/                    Go core (gomobile → app/libs/core.aar)
  node.go                Tailscale (tsnet)
  ssh.go, extras.go      SSH sessions, keepalive, upload cleanup, port forwarding
  transfer.go            streaming upload/download (SFTP)
  files.go               file browser (SFTP listing, reading, atomic save)
  keys.go, hwkey.go      key generation/import, hardware key signing
  netenv*.go             Android network information
app/src/main/
  java/dev/panoterm/     Android app (Kotlin, Compose)
    term/                terminal session, view (TerminalView), input, autocomplete, output detection
    term/vt/             terminal emulator (Kotlin port of xterm.js 6.0.0)
    ui/                  screens (hosts, terminal, file browser, settings, …)
    data/                settings, hosts, key storage, backup
    net/                 Tailscale state, updates
  res/values*/           UI strings (English default, Korean)
  assets/fonts/          D2Coding
  assets/licenses/       open source license texts
app/src/test/            unit, differential and rendering tests with reference data
extras/                  server scripts (Claude notifications)
scripts/                 build, asset and license scripts
tools/vt-reference/      xterm.js reference tooling for the emulator (reference data, recording, fuzzing)
release-notes/           release notes (published by the Release workflow)
.github/                 CI and release workflows, issue templates, Dependabot
```

---

## 13. Known limitations

- Devices below Android 12 and 32-bit devices are not supported. Release APKs contain arm64 only.
- The Android NDK ships only for x86_64 hosts, so APKs cannot be built on ARM Linux (CI builds them).
- Mosh is not supported. tmux and automatic reconnect keep sessions alive.
- `keyboard-interactive` authentication that asks for anything other than a password (such as OTP) is not supported.
- Per-app language selection requires Android 13 or later. Android 12 follows the device language.

---

## 14. Support policy

| Item | Policy |
|---|---|
| Supported version | The latest release. Fixes ship only in new releases and are not backported. |
| Bug reports | [GitHub Issues](../../issues) |
| Security vulnerabilities | The private reporting process in [SECURITY.md](SECURITY.md) |
| Feature requests | [GitHub Issues](../../issues) |

PanoTerm is an open source project with no guarantee (SLA) of response time or availability.

---

## 15. License and trademarks

PanoTerm's source code is released under the [MIT License](LICENSE). Bundled third-party components and their licenses are listed in [THIRD_PARTY_NOTICES.en.md](THIRD_PARTY_NOTICES.en.md) and in the app under **Settings → Open source licenses**.

Tailscale is a trademark of Tailscale Inc., WireGuard of Jason A. Donenfeld, and Claude of Anthropic. PanoTerm is not affiliated with or endorsed by these companies.
