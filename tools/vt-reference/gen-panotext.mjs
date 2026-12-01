// Expected outputs of the former WebView text analysis (legacy/tables.cjs, unchanged copy of
// app/src/main/assets/term/tables.js before the native renderer) for PanoTextDifferentialTest.
// Inputs: every screen the VT fixtures end in (real recordings included: Claude Code, tmux, vim…)
// as xterm.js reads it, plus random mixes of table / prompt / message / prose rows.
//   node gen-panotext.mjs  → app/src/test/resources/panotext/cases.json.gz
import { createRequire } from 'node:module';
import { readFileSync, readdirSync, writeFileSync, mkdirSync, statSync } from 'node:fs';
import path from 'node:path';
import { gzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { runCase } from './run-cases.mjs';
import { createReference } from './reference.mjs';

const require = createRequire(import.meta.url);
const T = require('./legacy/tables.cjs');
const here = path.dirname(fileURLToPath(import.meta.url));
const resDir = path.join(here, '../../app/src/test/resources');

function walk(d) { return readdirSync(d).flatMap((f) => { const p = path.join(d, f); return statSync(p).isDirectory() ? walk(p) : [p]; }); }

// Rows of a terminal buffer as term.js read them (translateToString(true)) and the wrap flags.
function screenOf(term) {
  const buf = term.buffer.active;
  const rows = [], wrapped = [];
  const from = Math.max(0, buf.length - 160);
  for (let y = from; y < buf.length; y++) { const l = buf.getLine(y); rows.push(l.translateToString(true)); wrapped.push(!!l.isWrapped); }
  return { rows, wrapped, cols: term.cols };
}

const items = [];
for (const f of walk(path.join(resDir, 'vt/cases')).filter((x) => x.endsWith('.json')).sort()) {
  const c = JSON.parse(readFileSync(f, 'utf8'));
  // Rebuild the final terminal state with the reference.
  const ref = createReference(c.cols, c.rows, c.scrollback ?? 1000);
  const steps = c.steps.filter((s) => !s.check);
  let ok = true;
  try {
    for (const s of steps) {
      if (s.b !== undefined) ref.term._core._writeBuffer.writeSync(Buffer.from(s.b, 'base64'));
      else if (s.file) { const all = readFileSync(path.join(resDir, 'vt', s.file)); ref.term._core._writeBuffer.writeSync(all.subarray(s.start ?? 0, s.end ?? all.length)); }
      else if (s.resize) ref.term.resize(s.resize[0], s.resize[1]);
    }
  } catch (e) { ok = false; }
  if (ok) items.push({ name: path.basename(f), ...screenOf(ref.term) });
}

// Random mixes.
function rng(seed) { let s = seed >>> 0 || 1; return () => { s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0; return s / 4294967296; }; }
const FRAG = [
  '┌────┬──────┐', '│ 앱 │ 장점 │', '├────┼──────┤', '│ a  │ 깔끔 │', '└────┴──────┘', '╭──────╮', '╰──────╯',
  '| 이름 | 값 |', '|------|----|', '| a | 1 |', '|:--|--:|', '+----+----+', '| x  | y  |', '║ 굵게 ║ 선 ║', '┃ h ┃ i ┃',
  '● 안녕하세요. 무엇을 도와드릴까요?', '⏺ Bash(ls -la)', '  ⎿  total 8', '     drwxr-xr-x 2 user', '❯ 질문입니다', '❯ 입력 중인 텍스트',
  '─'.repeat(40), '━'.repeat(30), '  ? for shortcuts', ' Do you want to proceed?', ' ❯ 1. Yes', '   2. Yes, and don\'t ask again', '   3. No, and tell Claude',
  '│ Do you want to make this edit? │', '│ ❯ 1. Yes │', '│   2. No  │', '진행하시겠습니까?', '1. 예', '2. 아니오',
  'The quick brown fox. It jumps! Over? Yes.', '문장 하나. 두 번째 문장! 세 번째?', '  - list item one', '  * star item', '  1. numbered', '  2) paren',
  'version 3.5 is out; see a.b.c for details', '"quoted sentence." next', '(parenthetical.) after', '', '   ', '\t', 'x'.repeat(70), '가'.repeat(30),
  '  indented continuation of a paragraph', 'https://example.com/path?q=1', '😀 emoji line 👍🏽', 'İstanbul ΣΑΣ', 'mixed 漢字 and ＡＢＣ',
];
for (let k = 0; k < 120; k++) {
  const r = rng(k + 1);
  const n = 5 + Math.floor(r() * 60);
  const rows = [], wrapped = [];
  for (let i = 0; i < n; i++) { rows.push(FRAG[Math.floor(r() * FRAG.length)]); wrapped.push(r() < 0.1); }
  items.push({ name: 'random-' + k, rows, wrapped, cols: [20, 40, 60, 80][Math.floor(r() * 4)] });
}

const QUERIES = ['a', 'the', 'The', '한글', 'x', '│', 'line', 'İ', 'σ', 'ab'];
const out = items.map((it) => {
  const { rows, wrapped, cols } = it;
  const logical = [];
  rows.forEach((s, i) => { if (wrapped[i] && logical.length) logical[logical.length - 1] += s; else logical.push(s); });
  const per = rows.map((row, i) => {
    const w = T.strWidth(row);
    const colsToTry = [0, Math.floor(w / 2), Math.max(0, w - 1), w + 3];
    return {
      input: T.claudeInput(rows, i, cols),
      block: T.claudeBlock(rows, i, cols),
      para: T.paragraphAt(rows, i, cols, wrapped),
      sent: colsToTry.map((c) => T.sentenceAt(rows, i, c, cols, wrapped)),
      width: w,
    };
  });
  const text = logical.join('\n');
  return {
    name: it.name, rows, wrapped, cols,
    tables: T.findTables(logical),
    readerLast: T.readerText(logical, 'last'),
    readerRecent: T.readerText(logical, 'recent'),
    prompt: T.findPrompt(rows.slice(-40)),
    find: QUERIES.map((q) => T.findAll(text, q)),
    per,
  };
});
mkdirSync(path.join(resDir, 'panotext'), { recursive: true });
writeFileSync(path.join(resDir, 'panotext/cases.json.gz'), gzipSync(JSON.stringify(out), { level: 9 }));
console.log(`${out.length} screens, ${out.reduce((a, o) => a + o.rows.length, 0)} rows`);
