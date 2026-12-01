// Expected results of the buffer-reading functions the former WebView terminal had (term.js:
// rowText, logicalLines, inputLine, getInputContext, searchMatches, isWordCell; xterm's own
// selection text; @xterm/addon-web-links' link finder), each run on xterm.js 6.0.0 with the
// final buffer of every VT fixture plus screens full of addresses. Compared by
// TermTextDifferentialTest with dev.panoterm.term.TermText.
//   node gen-termtext.mjs → app/src/test/resources/termtext/cases.json.gz
import { createRequire } from 'node:module';
import { readFileSync, readdirSync, writeFileSync, mkdirSync, statSync } from 'node:fs';
import path from 'node:path';
import { gzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { createReference, writeSync } from './reference.mjs';

const require = createRequire(import.meta.url);
const PanoText = require('./legacy/tables.cjs');
const here = path.dirname(fileURLToPath(import.meta.url));
const resDir = path.join(here, '../../app/src/test/resources');
function walk(d) { return readdirSync(d).flatMap((f) => { const p = path.join(d, f); return statSync(p).isDirectory() ? walk(p) : [p]; }); }

// ---- verbatim from app/src/main/assets/term/term.js (with `term` passed in) ----
function makeTermJs(term) {
  function rowText(y) { const l = term.buffer.active.getLine(y); return l ? l.translateToString(true) : ''; }
  function isRule(s) { return /^\s*[─━]{10,}\s*$/.test(s); }
  const MENU_ROW = /^\s*(?:[❯>›]\s*)?(\/[\w:.\-]+)(?:\s{2,}(.*))?$/;
  function logicalLines(from, to) {
    const buf = term.buffer.active;
    const out = [];
    for (let y = Math.max(0, from); y < Math.min(to, buf.length); y++) {
      const line = buf.getLine(y);
      if (!line) continue;
      const s = line.translateToString(true);
      if (line.isWrapped && out.length) out[out.length - 1] += s;
      else out.push(s);
    }
    return out;
  }
  function inputLine() {
    const buf = term.buffer.active;
    const y = buf.baseY + buf.cursorY;
    let start = y;
    while (start > 0 && buf.getLine(start) && buf.getLine(start).isWrapped) start--;
    let s = '';
    for (let i = start; i < y; i++) { const l = buf.getLine(i); if (l) s += l.translateToString(false); }
    const cur = buf.getLine(y);
    if (cur) s += cur.translateToString(false, 0, buf.cursorX);
    return { text: s, start: start, y: y };
  }
  function getInputContext() {
    const inp = inputLine();
    const buf = term.buffer.active;
    const claude = inp.start > 0 && isRule(rowText(inp.start - 1));
    const menu = [];
    if (claude && /^\s*[│┃|]?\s*[>❯]\s?\/\S*$/.test(inp.text)) {
      const take = function (y) {
        const m = MENU_ROW.exec(rowText(y));
        if (!m) return false;
        menu.push([m[1], (m[2] || '').trim()]);
        return true;
      };
      const above = [];
      for (let y = inp.start - 2; y >= Math.max(0, inp.start - 30); y--) {
        const m = MENU_ROW.exec(rowText(y));
        if (!m) break;
        above.unshift([m[1], (m[2] || '').trim()]);
      }
      menu.push.apply(menu, above);
      let y = inp.y + 1;
      while (y < buf.length && y <= inp.y + 4 && !isRule(rowText(y))) y++;
      if (y < buf.length && isRule(rowText(y))) {
        for (let k = y + 1; k < Math.min(buf.length, y + 30); k++) if (!take(k)) break;
      }
    }
    return { line: inp.text, claude: claude, menu: menu };
  }
  function searchMatches(q) {
    const buf = term.buffer.active;
    const out = [];
    let rows = [], text = '';
    function flush() {
      if (!rows.length) return;
      const idx = PanoText.findAll(text, q);
      if (idx.length) {
        const map = [];
        const cell = buf.getNullCell();
        for (const y of rows) {
          const line = buf.getLine(y);
          for (let x = 0; x < term.cols; x++) {
            line.getCell(x, cell);
            const w = cell.getWidth();
            if (w === 0) continue;
            const ch = cell.getChars() || ' ';
            for (let k = 0; k < ch.length; k++) map.push({ row: y, col: x, w: w });
          }
        }
        for (const i of idx) {
          const a = map[i], b = map[i + q.length - 1];
          if (!a || !b) continue;
          out.push({ row: a.row, col: a.col, w: b.row === a.row ? b.col + b.w - a.col : term.cols - a.col });
          if (out.length >= 5000) break;
        }
      }
      rows = []; text = '';
    }
    for (let y = 0; y < buf.length && out.length < 5000; y++) {
      const line = buf.getLine(y);
      if (!line) continue;
      if (!line.isWrapped) flush();
      rows.push(y);
      text += line.translateToString(false);
    }
    flush();
    return out;
  }
  function isWordCell(line, x) {
    const c = line.getCell(x);
    if (!c) return false;
    const ch = c.getChars();
    if (ch === '') return c.getWidth() === 0;
    return !/\s/.test(ch);
  }
  return { rowText, logicalLines, inputLine, getInputContext, searchMatches, isWordCell };
}

// ---- verbatim from @xterm/addon-web-links 0.12.0 src/WebLinkProvider.ts ----
const strictUrlRegex = /(https?|HTTPS?):[/]{2}[^\s"'!*(){}|\\\^<>`]*[^\s"':,.!?{}|\\\^~\[\]`()<>]/;
function isUrl(urlString) {
  try {
    const url = new URL(urlString);
    const parsedBase = url.password && url.username
      ? `${url.protocol}//${url.username}:${url.password}@${url.host}`
      : url.username ? `${url.protocol}//${url.username}@${url.host}` : `${url.protocol}//${url.host}`;
    return urlString.toLocaleLowerCase().startsWith(parsedBase.toLocaleLowerCase());
  } catch (e) { return false; }
}
function computeLink(y, terminal) {
  const rex = new RegExp(strictUrlRegex.source, 'g');
  const [lines, startLineIndex] = getWindowedLineStrings(y - 1, terminal);
  const line = lines.join('');
  let match;
  const result = [];
  while (match = rex.exec(line)) {
    const text = match[0];
    if (!isUrl(text)) continue;
    const [startY, startX] = mapStrIdx(terminal, startLineIndex, 0, match.index);
    const [endY, endX] = mapStrIdx(terminal, startY, startX, text.length);
    if (startY === -1 || startX === -1 || endY === -1 || endX === -1) continue;
    result.push({ uri: text, startRow: startY, startCol: startX, endRow: endY, endCol: endX - 1 });
  }
  return result;
}
function getWindowedLineStrings(lineIndex, terminal) {
  let line; let topIdx = lineIndex; let bottomIdx = lineIndex; let length = 0; let content = ''; const lines = [];
  if ((line = terminal.buffer.active.getLine(lineIndex))) {
    const currentContent = line.translateToString(true);
    if (line.isWrapped && currentContent[0] !== ' ') {
      length = 0;
      while ((line = terminal.buffer.active.getLine(--topIdx)) && length < 2048) {
        content = line.translateToString(true); length += content.length; lines.push(content);
        if (!line.isWrapped || content.indexOf(' ') !== -1) break;
      }
      lines.reverse();
    }
    lines.push(currentContent);
    length = 0;
    while ((line = terminal.buffer.active.getLine(++bottomIdx)) && line.isWrapped && length < 2048) {
      content = line.translateToString(true); length += content.length; lines.push(content);
      if (content.indexOf(' ') !== -1) break;
    }
  }
  return [lines, topIdx];
}
function mapStrIdx(terminal, lineIndex, rowIndex, stringIndex) {
  const buf = terminal.buffer.active; const cell = buf.getNullCell(); let start = rowIndex;
  while (stringIndex) {
    const line = buf.getLine(lineIndex);
    if (!line) return [-1, -1];
    for (let i = start; i < line.length; ++i) {
      line.getCell(i, cell);
      const chars = cell.getChars(); const width = cell.getWidth();
      if (width) {
        stringIndex -= chars.length || 1;
        if (i === line.length - 1 && chars === '') {
          const line = buf.getLine(lineIndex + 1);
          if (line && line.isWrapped) { line.getCell(0, cell); if (cell.getWidth() === 2) stringIndex += 1; }
        }
      }
      if (stringIndex < 0) return [lineIndex, i];
    }
    lineIndex++; start = 0;
  }
  return [lineIndex, start];
}

// ---- xterm 6.0.0 SelectionService.selectionText (normal selection) ----
function selectionText(term, s0, s1, e0, e1) {
  const buffer = term._core.buffer; const result = [];
  const startRowEndCol = s1 === e1 ? e0 : undefined;
  result.push(buffer.translateBufferLineToString(s1, true, s0, startRowEndCol));
  for (let i = s1 + 1; i <= e1 - 1; i++) {
    const bufferLine = buffer.lines.get(i); const lineText = buffer.translateBufferLineToString(i, true);
    if (bufferLine?.isWrapped) result[result.length - 1] += lineText; else result.push(lineText);
  }
  if (s1 !== e1) {
    const bufferLine = buffer.lines.get(e1); const lineText = buffer.translateBufferLineToString(e1, true, 0, e0);
    if (bufferLine && bufferLine.isWrapped) result[result.length - 1] += lineText; else result.push(lineText);
  }
  return result.map((line) => line.replace(/ /g, ' ')).join('\n');
}

function rng(seed) { let s = seed >>> 0 || 1; return () => { s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0; return s / 4294967296; }; }

const URLS = [
  'https://example.com', 'http://localhost:3000/path?q=1&r=2#frag', 'see https://github.com/user/repo/pull/42.', '(https://a.b/c)', '"https://x.y/z"',
  'https://user:pass@host.com/p', 'https://user@host.com', 'https://:pw@host.com/x', 'HTTPS://EXAMPLE.COM/UP', 'https://example.com:443/default-port',
  'http://example.com:80/x', 'http://127.0.0.1:8080/', 'http://1234/', 'http://0x7f.0.0.1/', 'https://한국.kr/경로', 'https://example.com/한글경로',
  'https://[::1]:8080/v6', 'https://ex ample.com', 'https://', 'http://a', 'ftp://not.http', 'xhttps://prefix.com', 'https://e.com/a_(b)', 'https://e.com/a,b;c',
  'https://e.com/%zz', 'https://e.com/~user/', 'https://e.com/path.', 'https://e.com/path!', 'https://e.com:99999/', 'https://e.com:abc/', 'http://e.com\\path',
  '한글 https://e.com/x 한글', 'https://a.example/' + 'x'.repeat(100), 'url:https://e.com', 'https://e.com/😀', 'https://xn--3e0b707e.kr/',
];

const items = [];
const files = walk(path.join(resDir, 'vt/cases')).filter((x) => x.endsWith('.json')).sort();
const caseRefs = [];
for (const f of files) {
  const c = JSON.parse(readFileSync(f, 'utf8'));
  caseRefs.push({ file: path.relative(path.join(resDir, 'vt'), f), c });
}
// Screens full of addresses, at several widths so they wrap across rows.
for (const [i, cols] of [40, 23, 80, 17].entries()) {
  const text = URLS.join('  ') + '\r\n' + URLS.map((u) => '가 ' + u).join(' ');
  caseRefs.push({ file: null, c: { name: 'urls-' + i, cols, rows: 30, scrollback: 1000, steps: [{ b: Buffer.from(text).toString('base64') }] } });
}

for (const { file, c } of caseRefs) {
  const ref = createReference(c.cols, c.rows, c.scrollback ?? 1000);
  const term = ref.term;
  try {
    for (const s of c.steps) {
      if (s.check) continue;
      if (s.b !== undefined) writeSync(term, Buffer.from(s.b, 'base64'));
      else if (s.file) { const all = readFileSync(path.join(resDir, 'vt', s.file)); writeSync(term, all.subarray(s.start ?? 0, s.end ?? all.length)); }
      else if (s.resize) term.resize(s.resize[0], s.resize[1]);
      else if (s.scroll !== undefined) term.scrollLines(s.scroll);
    }
  } catch (e) { continue; }
  const core = term._core;
  if ([core.buffers.normal, core.buffers.alt].some((b) => b.lines.length > 0 && b.lines.length < b.ybase + term.rows)) continue;
  const J = makeTermJs(term);
  const buf = term.buffer.active;
  const r = rng(items.length + 7);
  const n = buf.length;
  const sampleRows = [...new Set(Array.from({ length: Math.min(n, 60) }, () => Math.floor(r() * n)).concat([0, n - 1, buf.baseY + buf.cursorY]))].sort((a, b) => a - b);
  const sel = [];
  for (let k = 0; k < 12; k++) {
    let a = [Math.floor(r() * (term.cols + 1)), Math.floor(r() * n)], b = [Math.floor(r() * (term.cols + 1)), Math.floor(r() * n)];
    if (a[1] > b[1] || (a[1] === b[1] && a[0] > b[0])) [a, b] = [b, a];
    sel.push({ s: a, e: b, text: selectionText(term, a[0], a[1], b[0], b[1]) });
  }
  const words = [];
  for (let k = 0; k < 40; k++) {
    const y = Math.floor(r() * n), x = Math.floor(r() * (term.cols + 2)) - 1;
    words.push({ y, x, v: J.isWordCell(buf.getLine(y), x) });
  }
  const queries = ['a', 'e', 'the', '한글', '│', 'line', 'x', 'https', '😀', '가나'];
  items.push({
    name: c.name ?? path.basename(file), file, inline: file ? undefined : c,
    rows: sampleRows.map((y) => [y, J.rowText(y), !!buf.getLine(y)?.isWrapped]),
    logical: J.logicalLines(0, n),
    input: J.inputLine(),
    context: J.getInputContext(),
    search: queries.map((q) => J.searchMatches(q).slice(0, 300)),
    links: sampleRows.map((y) => computeLink(y + 1, term)),
    sel, words,
  });
}
mkdirSync(path.join(resDir, 'termtext'), { recursive: true });
writeFileSync(path.join(resDir, 'termtext/cases.json.gz'), gzipSync(JSON.stringify(items), { level: 9 }));
console.log(`${items.length} screens`);
