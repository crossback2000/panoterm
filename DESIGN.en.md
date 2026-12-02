# PanoTerm Design

[한국어](DESIGN.md) | **English**

| Item | Details |
|---|---|
| Purpose | Defines PanoTerm's structure, its main design decisions and their rationale, and how quality is assured |
| Audience | Contributors, code reviewers, security reviewers |
| Related documents | [README](README.en.md) (features, usage) · [Security policy](SECURITY.md) · [Third-party notices](THIRD_PARTY_NOTICES.en.md) |

---

## Contents

1. [Goals and scope](#1-goals-and-scope)
2. [System architecture](#2-system-architecture)
3. [Terminal engine](#3-terminal-engine)
4. [Handling wide output](#4-handling-wide-output)
5. [Input](#5-input)
6. [Connection lifecycle](#6-connection-lifecycle)
7. [Side channels and status detection](#7-side-channels-and-status-detection)
8. [Data protection and security controls](#8-data-protection-and-security-controls)
9. [Diagnostics](#9-diagnostics)
10. [Localization](#10-localization)
11. [Quality assurance](#11-quality-assurance)
12. [Licensing principles](#12-licensing-principles)
13. [Under consideration](#13-under-consideration)

---

## 1. Goals and scope

### 1.1 Goals

| # | Goal | Description |
|---|---|---|
| G1 | A mobile terminal built for running AI agents | Makes long-running tools with wide output, such as Claude Code, reliable to use and readable on a phone. |
| G2 | Private network access without a separate VPN | Embeds Tailscale so tailnet servers are reachable directly. |
| G3 | Local-only data | No account, cloud sync or analytics; all data is kept encrypted on the device. |
| G4 | Permissive licenses only | Uses only MIT, BSD, Apache-2.0 and OFL components so distribution and reuse are unrestricted. |

### 1.2 Out of scope

- Cloud sync, team-wide host sharing
- Mosh (tmux and automatic reconnect cover it)

### 1.3 Reference environment

Verified on a Galaxy S25 Ultra with a Logitech K380 Bluetooth keyboard. Supported devices are arm64 devices running Android 12 (API 31) or later.

---

## 2. System architecture

```
┌─ Kotlin + Jetpack Compose ──────────────────────────────────────┐
│  ui/      screens, key bar, overlays (table lens, reader,       │
│           choice buttons)                                       │
│  term/    TermSession, input (InputCore · ImeMirror),           │
│           autocomplete, output detection (OutputScanner ·       │
│           AgentStatus)                                          │
│  term/vt/ terminal emulator (Kotlin port of xterm.js 6.0.0)     │
│  term/TerminalView  Canvas rendering, touch, selection, wide    │
│  data/    hosts, settings, key storage (Keystore), backup       │
│  net/     Tailscale state, updates                              │
│  diag/    activity log, crash log, bug reports                  │
├─────────────────────── JNI (gomobile bind) ─────────────────────┤
│  Go core (core.aar)                                             │
│   node.go     tsnet: Tailscale userspace node                   │
│   ssh.go      SSH sessions, PTY, keepalive                      │
│   extras.go   upload cleanup, port forwarding (closes when idle)│
│   transfer.go streaming upload/download (SFTP, pipelined)       │
│   files.go    file listing, reading, atomic save                │
│   keys.go · hwkey.go  key generation/import, hardware signing   │
└─────────────────────────────────────────────────────────────────┘
```

### 2.1 Key design decisions

| Decision | Rationale |
|---|---|
| UI and terminal in native Kotlin | Rendering, input and selection run in one process and one language, with no latency or state drift between them. With no separate renderer process or bridge, heavy output never freezes the screen. |
| Networking and SSH in a Go core | tsnet (Tailscale), `x/crypto/ssh` and `pkg/sftp` are mature in Go, and gomobile packages them as one AAR. tsnet has no implementation outside Go. |
| tsnet in userspace mode | Does not use Android's VpnService, so it works alongside other VPNs and the official Tailscale app. |
| Keys handled by an input-only view | IME composition, hardware keys and the key bar are handled consistently in one place; the terminal view never takes focus and only draws and handles touch. |
| Sessions owned by `TermSession` | Terminal state and the connection survive screen re-creation and session switching. |

---

## 3. Terminal engine

| Component | Role |
|---|---|
| `term/vt/` (`Terminal`, `Parser`, `Buffer`, `BufferLine`) | Kotlin port (MIT) of the xterm.js 6.0.0 core: parser, buffers, reflow, character sets. Screens are interpreted exactly as xterm.js does. |
| `UnicodeTables.kt` | Generated from the Unicode 11 width tables of `@xterm/addon-unicode11` |
| `TerminalView` | Canvas rendering, inertial scrolling, pinch zoom, selection handles and magnifier, horizontal pan in wide view |
| `BoxDrawing.kt` | Draws box-drawing characters as shapes that fill the cell instead of font glyphs, so no gaps appear between cells |
| `TermText.kt` | Link detection (port of `@xterm/addon-web-links`), input context extraction |

**Verification**: `tools/vt-reference` produces reference states with xterm.js 6.0.0, and `VtDifferentialTest` compares the Kotlin emulator's result for the same input cell by cell. Inputs are fixed cases, recordings of real programs and fuzzed streams. States where xterm.js breaks its own buffer (shrinking then growing with very little scrollback, for example) are marked `invalid` and not compared from there on; the Kotlin side repairs such a buffer.

**Color themes**: terminal colors are grouped in a `ColorScheme` (default foreground, background, cursor, 256 colors, selection). Dark is xterm.js's defaults; light uses GitHub Light's 16 colors with the same 256-color cube. Switching theme returns colors a program changed over OSC to the new theme's defaults, and OSC 10/11 queries and OSC 110–112 resets follow the current theme. App surfaces take a `Palette` (dark or light) from a CompositionLocal; dialogs and settings use Material's color scheme. Tests check every text/surface pair for WCAG AA contrast (4.5:1 or more). When a terminal cell's text and background are both palette colors with contrast under 3:1 (for example tmux's default black-on-green status line in the light theme), the text is drawn in the theme foreground or background, whichever contrasts more. Colors a program set as RGB are left as they are.

**Library choice**: the Termux terminal library is not used because its license (part of a GPLv3 repository) is unclear.

---

## 4. Handling wide output

The key idea is **decoupling** the PTY column count from the on-screen font size.

1. **Wide view**: the server is told a fixed column count (120/160/200, per host), and the screen is drawn at a readable font size and panned sideways, following the cursor.
2. **Pinch zoom is visual only**: it never changes the PTY size, so the agent's screen is not redrawn.
3. **Table lens**: finds box-drawing tables (light, heavy, double, heavy header only) and Markdown tables (including short alignment rows) on screen and in scrollback. Tables broken by wrapping are restored and shown as native tables (frozen first column, horizontal scrolling). The logic lives in `term/PanoText.kt` as pure functions and is verified by a differential test against a JavaScript reference (`PanoTextDifferentialTest`) and unit tests.
4. **Reader mode**: strips ANSI from the last answer and reflows it to the screen width, unfolding each table row into a list.
5. **Find in output**: with tmux attached, the terminal buffer holds only the visible screen and the history is in tmux (alternate screen). Inside tmux, a side channel therefore runs tmux's copy-mode search (`search-backward-text`, `search-backward` before 3.2) so tmux scrolls and highlights itself. The query is sent as printf octal escapes so it cannot break shell quoting. Without tmux, the terminal buffer is searched by logical line, mapped to cell positions (including double-width characters), and the current match is shown with markers and decorations.
6. **Server-side hint**: `MOBILE_TERM=1` is set on connect so agents can be told to answer in a mobile-friendly format.
7. **Font**: D2Coding (OFL 1.1) is bundled, with exact CJK double width and box-drawing widths.

---

## 5. Input

### 5.1 Phone keyboard (IME)

- The keyboard is shown a real text buffer (`ImeMirror`) and edits it as it would a normal text field.
- After each edit, the **committed part** (outside the composing region) is compared with what was already sent, and only the difference goes out: DEL for removed characters, text for new ones.
- Characters being composed (한 → 하 → ㅎ) are never sent; they are only drawn at the cursor.
- When input arrives that bypasses the text field (key events, key bar, paste), the composing text is sent first and the buffer is cleared. The keyboard is told the field was cleared, as with a normal text field, and is **never restarted** (Samsung Keyboard falls back to English when restarted).
- When the keyboard delivers ⌫ as a key event, one character is removed from the buffer as a normal text field's key listener would, leaving the composition state with the keyboard.
- This logic lives in `InputCore` and `ImeMirror`, which have no Android dependencies, and unit tests replay keyboard behavior against it.

### 5.2 Hardware keyboard

- The IME sees hardware keys first; keys it passes on are handled in the Activity's `dispatchKeyEvent`, before Compose focus handling. Tab, arrows and Esc therefore reach the terminal instead of moving UI focus.
- If a hardware key arrives while the input view is not the IME's target (it lost focus), the input view takes focus back so the IME handles Hangul composition and language switching from the next key on (at most once a second, diagnostic log tag `ime`).
- xterm sequences: Shift+Tab → `ESC [ Z`, Alt → ESC prefix, F1–F12, Home/End/PgUp/PgDn, Shift/Alt+Enter → `ESC CR` (new line).
- CapsLock→Ctrl applies only while held and is released on focus loss, so Ctrl never sticks.
- Some keyboards and devices send Esc as BACK, or turn an unhandled Esc into BACK. A BACK from an external hardware keyboard is Esc in the terminal; only the on-screen back gesture closes a screen. With predictive back on, the system takes BACK before `dispatchKeyEvent`, so `MainActivity` sets `enableOnBackInvokedCallback="false"`.
- Korean/English switching is left to the phone keyboard. The in-app Hangul automaton is an optional fallback for keyboards that cannot type Korean from hardware keys (off by default).

### 5.3 Mouse

- Wheel and touchpad scroll arrive as `ACTION_SCROLL` in `onGenericMotionEvent`. The behavior matches desktop terminals (xterm `alternateScroll`, VTE, WezTerm).

| Screen | One notch |
|---|---|
| Normal screen | 3 lines of scrollback |
| Alternate screen, mouse mode on (tmux `mouse on`, vim) | 1 wheel event |
| Alternate screen, mouse mode off (`less`, `man`) | 3 ↑/↓ keys (`ESC [` or `ESC O` per cursor key mode) |

- Fractional scroll accumulates, and the leftover is dropped when the direction turns. The wheel has no momentum (touchpad momentum comes from the system).
- Horizontal scroll pans a fixed-column screen.
- Clicks and drags take the same path as touch.

### 5.4 On-screen key bar

- Order and contents are editable, with a description for each key in the editor.
- Ctrl/Alt are sticky modifiers that apply to the next character.
- Gestures: drag the cursor pad for repeated arrow keys, two-finger swipe left for Esc, (optionally) volume down as Ctrl.

---

## 6. Connection lifecycle

| Stage | Behavior |
|---|---|
| Connect | Wait for tsnet → SSH handshake → host key check (TOFU) → PTY request → tmux attach script |
| Authentication | Public key (software key or delegated hardware key signing) or password (`password`, `keyboard-interactive`). A rejected password is not sent again. |
| tmux | tmux is looked up in the standard paths plus Homebrew, linuxbrew, `~/.local/bin` and nix, and attached with `tmux new -A -s <session>`. The tmux server is started detached from the login session, so it survives servers that kill user processes on logout (`KillUserProcesses=yes`). Without tmux, a plain shell opens and installation is offered. |
| Keepalive | `keepalive@openssh.com` every 15 seconds, with at most one outstanding. The connection is dropped only after 3 consecutive intervals (about 45–60 seconds) without a reply, so short stalls on mobile networks (Wi-Fi↔LTE handover, Doze) do not end the session. |
| Reconnect | After a drop, retries at 1, 2, 4 … up to 30 second intervals, at most 30 times, and immediately when the network returns. No reconnect after a user disconnect or a refused login (to avoid account or IP lockouts by fail2ban and similar). |
| Background | A foreground service runs while a session is open, with a partial wake lock held with a 2-hour limit and renewed every hour. Both are released when all sessions close. |

---

## 7. Side channels and status detection

- **SSH side channels**: autocomplete (folder listings, user commands), current folder lookup, tmux window status and tmux search run on separate exec channels and never type anything into the terminal.
- **Output detection**: `OutputScanner` handles the terminal bell, OSC 9/777 notifications and OSC 52 clipboard on the raw output stream. It runs independently of the view, so it works while the app is in the background. `AgentStatus` decides from screen contents whether the agent is working, waiting for approval or idle.
- **Choice detection** (`PanoText.findPrompt`) applies two rules in order:
  1. **Selection menu**: starting from the last cursor line on screen (`❯ N.`), the numbered items above and below are collected. Lines indented deeper than the items (wrapping, descriptions) and rules between items belong to the menu. Numbers must run from 1 without gaps, at least two of them. The line just above the items is the question; a rule there means someone is typing a numbered list in Claude's input box, so it is not a menu. Checkbox items (`[ ]`, `[✔]`) mark a multiple-choice menu.
  2. **Question wording**: a question line ("Do you want", "Would you like", "Allow ", "Proceed?" and so on) followed by at least two numbered options. These are the rules of the JavaScript reference, checked by the differential test.
- **Choice buttons**: a number button sends that digit and Esc sends ESC. In a multiple-choice menu digits toggle checkboxes, so **Next →** (`ESC [ C`) moves on to Claude's submit step. Multiple-choice menus get no notification buttons. Regression tests use captured real Claude Code screens (permission, free-form question, multiple choice, submit review) as fixtures.
- **Working detection and work finished notifications**: `PanoText.agentBusy` decides from Claude's spinner line (`* Slithering… (7s · …)`) or "esc to interrupt" near the bottom of the screen whether it is working. Output volume is not used: while a long command runs or a background shell is awaited, Claude barely redraws the screen. `DoneDetector` notifies once when a session that was working for 15 seconds or more has not been working for 3 seconds, and cancels when it becomes WAITING (choices on screen, a bell or a hook notification). The session's terminal persists without a screen, so this works with the app in the background (with tmux, for the window on screen).
- **Focus reporting**: while the terminal is visible and the app is in the foreground, programs that enabled focus reporting (`?1004`) are told they have focus.

---

## 8. Data protection and security controls

### 8.1 Stored data

| Data | Storage |
|---|---|
| Hosts, settings, command list | JSON in app-private storage |
| Ed25519 private keys | Encrypted with an Android Keystore AES-GCM key (`SecretBox`) |
| Host passwords | `host_secrets/<host id>.pw`, encrypted with `SecretBox`; never in `hosts.json`. Deleted when the host switches to key login or is removed |
| Hardware keys | EC P-256 in StrongBox (TEE if unavailable), non-exportable. Optionally biometric authentication on each use |
| known_hosts | App-private storage. A changed key raises a warning and is replaced only on explicit user action |
| Backup files | `PANOBAK2` format: PBKDF2-HMAC-SHA256 (600,000 iterations) → AES-256-GCM, with the magic value as AAD. Includes saved host passwords, excludes hardware keys |
| Diagnostic log | Rotating log in app-private storage. Terminal screen contents and input are never recorded ([section 9](#9-diagnostics)) |

### 8.2 Security controls

| Control | Details |
|---|---|
| Update verification | An APK from GitHub releases is installed with `PackageInstaller` only after checking (1) a size limit, (2) its SHA-256 hash, (3) the package name and (4) that its signing certificate matches the installed app. |
| Clipboard and links | Server→phone clipboard (OSC 52) is off by default. OSC 8 links show the real host instead of the link text and ask for confirmation. |
| Notification replies | Handled only while the device is unlocked, and not sent if the choices on screen have changed. Multiple-choice menus get no notification buttons. |
| Release signing | The signing key exists only in encrypted Actions secrets, and the release workflow compares the certificate SHA-256 with a pinned value. |
| Supply chain | Actions pinned to commit SHAs, Gradle wrapper validation, Dependabot for dependency updates. CI runs without secrets. |
| Commit metadata | CI checks that every new commit's author and committer email is a GitHub noreply address, so no personal email enters the public history. |

---

## 9. Diagnostics

| Component | Role |
|---|---|
| `DiagLog` | Records connection, Tailscale, network, emulator error, notification and update events in a rotating log on the device (about 8 MB detailed, about 1 MB basic). |
| Crash log | Saves the stack trace of an uncaught exception and asks on the next launch whether to report it. |
| `Redact` | Masks server addresses, host and user names, tmux session names, tailnet names and IPs, email addresses, URLs, Tailscale keys and PEM blocks across the whole report. Saved hosts and tailnet device names become numbered aliases (`host1` and so on); everything else is found by pattern. What the preview shows is exactly what is sent. |
| `BugReport` | Builds a GitHub issue link from environment details, app state and recent log lines. The link is kept within the length GitHub accepts; the full report is saved as a file to attach. |

Terminal screen contents and typed commands are never recorded. The app never sends a report itself; the user reviews it and files it from their own account.

---

## 10. Localization

- UI strings are Android resources: `res/values` is English (default) and `res/values-ko` is Korean.
- Composables use `stringResource` / `LocalResources`; code outside composables (notifications, services, terminal messages) uses `str()`.
- On Android 13 or later, `generateLocaleConfig` produces the per-app language list, and the app's settings change the language through `LocaleManager`.
- Messages inside shell scripts sent to the server have quotes, `$`, backslashes and backticks removed so they cannot break `sh -c '…'` quoting.
- Errors from pure logic used in unit tests are expressed as `UiException(string id)`, so it can be tested without Android.

---

## 11. Quality assurance

### 11.1 Test layers

| Layer | Tool | Scope |
|---|---|---|
| Go core | `go test` (in-process SSH server) | Connect, PTY, environment, window size, SFTP, streaming transfer, port forwarding, host key rejection, hardware key signing, keepalive tolerance and timeout |
| Kotlin unit | JUnit (`testDebugUnitTest`) | IME buffer and input core, Hangul automaton, key encoding, output detection, agent status, selection menu and working detection (captured real screens), work finished decisions, autocomplete, paste sanitizing, syntax highlighting, backup encryption, redaction, bug report links, tmux script quoting, tmux search (run against real tmux when available) |
| Differential | JUnit + `tools/vt-reference` reference data | Terminal emulator (`VtDifferentialTest`), table detection, reader and approval prompts (`PanoTextDifferentialTest`), links and input context (`TermTextDifferentialTest`) |
| Rendering | Robolectric (`TerminalViewRenderTest`) | Draws `TerminalView` with Android's graphics stack and checks the result, including choice detection on captured real Claude Code permission and question screens (with colors) |
| Static analysis | Android lint (`lintDebug`) | Fails on any error. Known false positives are suppressed in code with the reason next to them |
| Manual | Real device | IME behavior (Samsung Keyboard, Gboard), K380, Tailscale sign-in, auto-update |

### 11.2 Reference data

Reference data for the differential tests (`app/src/test/resources/`) is generated in `tools/vt-reference` and checked in. The recorder refuses to save recordings that contain personal data. Fuzzed streams are not checked in but generated on demand; when one differs, `minimize.py` shrinks it to a minimal input.

### 11.3 Change management

- Every change goes through a PR and is merged into `main` only after CI passes (Go tests, unit, differential and rendering tests, lint, debug build, commit email check).
- Releases are created only from `vX.Y.Z` tags, and only APKs that pass signature and hash checks are published.

---

## 12. Licensing principles

- Only permissively licensed components (MIT, BSD, Apache-2.0, OFL) ship in the app. Licenses with source disclosure obligations such as the GPL are blocked by `scripts/gen-go-licenses.ps1`.
- When adding a dependency, update `THIRD_PARTY_NOTICES.md` (and the English version), `app/src/main/assets/licenses/` and `LicensesScreen.kt` **in the same commit**.

---

## 13. Under consideration

- Mosh (possible since tsnet supports UDP, but low priority)
- A profile for DeX and external monitors
- More UI languages (just add `values-xx/strings.xml`)
