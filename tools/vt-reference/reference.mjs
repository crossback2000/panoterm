// The reference terminal: xterm.js 6.0.0 configured exactly like PanoTerm's former WebView
// terminal (app/src/main/assets/term/term.js), plus the two things only the browser build did:
// answering OSC 4/10/11/12 color queries (CoreBrowserTerminal._handleColorEvent with the
// theme term.js set) and DECSET 1004 focus reports (never focused here).
//
// dump() writes the complete emulator state in the format the Kotlin side produces
// (app/src/test/java/dev/panoterm/term/vt/VtDump.kt), so the two can be compared cell for cell.
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { Terminal } = require('@xterm/headless');
const { Unicode11Addon } = require('@xterm/addon-unicode11');

const DEFAULT_ANSI = (() => {
  const c = [0x2e3436, 0xcc0000, 0x4e9a06, 0xc4a000, 0x3465a4, 0x75507b, 0x06989a, 0xd3d7cf,
    0x555753, 0xef2929, 0x8ae234, 0xfce94f, 0x729fcf, 0xad7fa8, 0x34e2e2, 0xeeeeec];
  const v = [0x00, 0x5f, 0x87, 0xaf, 0xd7, 0xff];
  for (let i = 0; i < 216; i++) c.push((v[(i / 36) % 6 | 0] << 16) | (v[(i / 6) % 6 | 0] << 8) | v[i % 6]);
  for (let i = 0; i < 24; i++) { const g = 8 + i * 10; c.push((g << 16) | (g << 8) | g); }
  return c;
})();

function pad(n) { const s = n.toString(16); const s2 = s.length < 2 ? '0' + s : s; return s2 + s2; }
function toRgbString(rgb) { return `rgb:${pad(rgb >> 16 & 255)}/${pad(rgb >> 8 & 255)}/${pad(rgb & 255)}`; }

export function createReference(cols, rows, scrollback) {
  const term = new Terminal({
    cols, rows, scrollback,
    cursorBlink: true, allowProposedApi: true, fontSize: 14, lineHeight: 1.0, logLevel: 'off',
  });
  term.loadAddon(new Unicode11Addon());
  term.unicode.activeVersion = '11';
  const replies = [];
  term.onData((d) => replies.push(d));
  term.onBinary((d) => replies.push(d));
  let title = '';
  term.onTitleChange((t) => { title = t; });
  const core = term._core;
  // Browser-only behavior, as CoreBrowserTerminal does it.
  const theme = { foreground: 0xffffff, background: 0x000000, cursor: 0xffffff, ansi: DEFAULT_ANSI.slice() };
  core._inputHandler.onColor((event) => {
    for (const req of event) {
      let acc, ident;
      switch (req.index) {
        case 256: acc = 'foreground'; ident = '10'; break;
        case 257: acc = 'background'; ident = '11'; break;
        case 258: acc = 'cursor'; ident = '12'; break;
        default: acc = 'ansi'; ident = '4;' + req.index;
      }
      if (req.type === 0) { // REPORT
        const c = acc === 'ansi' ? theme.ansi[req.index] : theme[acc];
        core.coreService.triggerDataEvent(`\x1b]${ident};${toRgbString(c)}\x1b\\`);
      } else if (req.type === 1) { // SET
        const [r, g, b] = req.color;
        const c = (r << 16) | (g << 8) | b;
        if (acc === 'ansi') theme.ansi[req.index] = c; else theme[acc] = c;
      } else { // RESTORE
        if (req.index === undefined) theme.ansi = DEFAULT_ANSI.slice();
        else if (acc === 'ansi') theme.ansi[req.index] = DEFAULT_ANSI[req.index];
        else theme[acc] = { foreground: 0xffffff, background: 0x000000, cursor: 0xffffff }[acc];
      }
    }
  });
  core._inputHandler.onRequestSendFocus(() => core.coreService.triggerDataEvent('\x1b[O'));
  return { term, replies, getTitle: () => title, theme };
}

/** Writes synchronously (headless write is async; the private writeSync is exact for our use). */
export function writeSync(term, bytes) {
  term._core._writeBuffer.writeSync(bytes);
}

function cellToken(line, i) {
  const d = line._data;
  const content = d[i * 3] | 0, fg = d[i * 3 + 1] | 0, bg = d[i * 3 + 2] | 0;
  let s = content + '|' + fg + '|' + bg;
  if (content & 0x200000) s += '|c' + JSON.stringify(line._combined[i] ?? '');
  if (bg & 0x10000000) {
    const e = line._extendedAttrs[i];
    s += '|e' + (e ? ((e.ext | 0) + ',' + e.urlId) : 'none');
  }
  return s;
}

function dumpLine(line) {
  const runs = [];
  for (let i = 0; i < line.length; i++) {
    const t = cellToken(line, i);
    if (runs.length && runs[runs.length - 1][0] === t) runs[runs.length - 1][1]++;
    else runs.push([t, 1]);
  }
  return { w: line.isWrapped ? 1 : 0, n: line.length, cells: runs.map(([t, n]) => (n > 1 ? n + '*' : '') + t).join(' ') };
}

function dumpBuffer(b) {
  const lines = [];
  for (let i = 0; i < b.lines.length; i++) lines.push(dumpLine(b.lines.get(i)));
  return {
    x: b.x, y: b.y, ybase: b.ybase, ydisp: b.ydisp, scrollTop: b.scrollTop, scrollBottom: b.scrollBottom,
    savedX: b.savedX, savedY: b.savedY, maxLength: b.lines.maxLength,
    tabs: Object.keys(b.tabs).filter((k) => b.tabs[k]).map(Number).sort((a, c) => a - c).join(','),
    lines,
  };
}

export function dump(ref) {
  const { term, replies, getTitle, theme } = ref;
  const core = term._core;
  const m = core.coreService.decPrivateModes;
  // xterm.js bug: a buffer with fewer lines than ybase + rows (shrinking and growing with little
  // scrollback). It throws on the next character printed at the bottom; the native emulator
  // repairs such a buffer instead, so states from here on aren't a reference.
  const invalid = [core.buffers.normal, core.buffers.alt].some((b) => b.lines.length > 0 && b.lines.length < b.ybase + term.rows);
  return {
    invalid,
    cols: term.cols, rows: term.rows,
    alt: core.buffers.active === core.buffers.alt,
    modes: [
      'insert=' + core.coreService.modes.insertMode,
      'convertEol=' + core.optionsService.rawOptions.convertEol,
      'appCursor=' + m.applicationCursorKeys,
      'appKeypad=' + m.applicationKeypad,
      'bracketedPaste=' + m.bracketedPasteMode,
      'cursorStyle=' + (m.cursorStyle ?? 'null'),
      'cursorBlink=' + (m.cursorBlink ?? 'null'),
      'cursorBlinkOption=' + core.optionsService.rawOptions.cursorBlink,
      'origin=' + m.origin,
      'reverseWrap=' + m.reverseWraparound,
      'sendFocus=' + m.sendFocus,
      'sync=' + m.synchronizedOutput,
      'wrap=' + m.wraparound,
      'cursorHidden=' + core.coreService.isCursorHidden,
      'mouse=' + core.coreMouseService.activeProtocol,
      'mouseEnc=' + core.coreMouseService.activeEncoding,
      'userScrolling=' + core._bufferService.isUserScrolling,
    ].join(' '),
    title: getTitle(),
    theme: [theme.foreground, theme.background, theme.cursor, ...theme.ansi].join(','),
    replies: replies.join(''),
    normal: dumpBuffer(core.buffers.normal),
    altBuffer: dumpBuffer(core.buffers.alt),
  };
}
