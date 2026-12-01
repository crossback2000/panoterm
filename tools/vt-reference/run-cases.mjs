// Runs terminal cases through the reference (xterm.js 6.0.0) and writes the expected states the
// Kotlin differential test (VtDifferentialTest) compares against.
//
//   node run-cases.mjs                 → all suites in cases.mjs + recordings → app/src/test/resources/vt/
//   node run-cases.mjs --fuzz N SEED   → N random cases → $VT_FUZZ_DIR (default: /tmp/panoterm-vt-fuzz)
//
// A case: { name, cols, rows, scrollback?, steps: [...] }. Steps:
//   { w: 'text' }            write a string (UTF-8)
//   { b: 'base64' }          write bytes
//   { file: 'rec/x.bin', start?, end?, chunk? }  write (part of) a recording (path relative to the vt resources dir)
//   { resize: [cols, rows] } resize
//   { scroll: n }            scroll the view by n lines (user scrolling)
//   { check: true }          record the state here (the final state is always recorded)
import { writeFileSync, mkdirSync, readFileSync, readdirSync, existsSync, rmSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createReference, writeSync, dump } from './reference.mjs';
import { SUITES } from './cases.mjs';
import { fuzzCase } from './fuzz.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const resDir = path.join(here, '../../app/src/test/resources/vt');

export function runCase(c, baseDir) {
  const ref = createReference(c.cols, c.rows, c.scrollback ?? 1000);
  const checks = [];
  // Once xterm.js has broken its own buffer (see reference.mjs) every later state is suspect.
  let broken = false;
  const mark = (d) => { broken = broken || d.invalid; d.invalid = broken; return d; };
  const brokenNow = () => { const core = ref.term._core; return [core.buffers.normal, core.buffers.alt].some((b) => b.lines.length > 0 && b.lines.length < b.ybase + ref.term.rows); };
  for (const s of c.steps) {
    if (s.check) { checks.push(mark(dump(ref))); continue; }
    if (s.w !== undefined) writeSync(ref.term, Buffer.from(s.w, 'utf8'));
    else if (s.b !== undefined) writeSync(ref.term, Buffer.from(s.b, 'base64'));
    else if (s.file !== undefined) {
      const all = readFileSync(path.join(baseDir, s.file));
      const data = all.subarray(s.start ?? 0, s.end ?? all.length);
      const chunk = s.chunk ?? 4096;
      for (let i = 0; i < data.length; i += chunk) writeSync(ref.term, data.subarray(i, i + chunk));
    } else if (s.resize) ref.term.resize(s.resize[0], s.resize[1]);
    else if (s.scroll !== undefined) ref.term.scrollLines(s.scroll);
    broken = broken || brokenNow();
  }
  checks.push(mark(dump(ref)));
  return checks;
}

function serializeSteps(steps) {
  // Strings are stored as base64 so the JSON is unambiguous byte-wise (lone surrogates etc.).
  return steps.map((s) => (s.w !== undefined ? { b: Buffer.from(s.w, 'utf8').toString('base64') } : s));
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
const args = process.argv.slice(2);
if (!isMain) {
  // imported (trace.mjs)
} else if (args[0] === '--fuzz') {
  const n = parseInt(args[1] || '200', 10);
  const seed = parseInt(args[2] || '1', 10);
  const dir = process.env.VT_FUZZ_DIR || '/tmp/panoterm-vt-fuzz';
  if (existsSync(dir)) rmSync(dir, { recursive: true });
  mkdirSync(dir, { recursive: true });
  let crashed = 0;
  for (let i = 0; i < n; i++) {
    const c = fuzzCase(seed * 100003 + i);
    let checks;
    try {
      checks = runCase(c, dir);
    } catch (e) {
      // xterm.js itself throws on some inputs (its own bugs): such a case can't be a reference.
      crashed++;
      if (process.env.VT_FUZZ_VERBOSE) console.log('reference crashed:', c.name, String(e).split('\n')[0]);
      writeFileSync(path.join(dir, `${c.name}.crash`), JSON.stringify({ ...c, steps: serializeSteps(c.steps), error: String(e) }));
      continue;
    }
    writeFileSync(path.join(dir, `${c.name}.json`), JSON.stringify({ ...c, steps: serializeSteps(c.steps), checks }));
  }
  console.log(`fuzz: ${n} cases → ${dir} (${crashed} crashed xterm.js itself: *.crash)`);
} else {
  let total = 0;
  for (const [suite, cases] of Object.entries(SUITES)) {
    const dir = path.join(resDir, 'cases', suite);
    if (existsSync(dir)) rmSync(dir, { recursive: true });
    mkdirSync(dir, { recursive: true });
    for (const c of cases) {
      const checks = runCase(c, resDir);
      writeFileSync(path.join(dir, `${c.name}.json`), JSON.stringify({ ...c, steps: serializeSteps(c.steps), checks }));
      total++;
    }
  }
  // A fixed set of random cases, committed so CI re-checks them (seed and count never change).
  {
    const dir = path.join(resDir, 'cases', 'fuzz');
    if (existsSync(dir)) rmSync(dir, { recursive: true });
    mkdirSync(dir, { recursive: true });
    for (let i = 0; i < 150; i++) {
      const c = fuzzCase(900007 * 100003 + i);
      let checks;
      try { checks = runCase(c, dir); } catch (e) { continue; }
      writeFileSync(path.join(dir, `${c.name}.json`), JSON.stringify({ ...c, steps: serializeSteps(c.steps), checks }));
      total++;
    }
  }
  // Recordings: rec/<name>.bin with rec/<name>.json { cols, rows, steps? } (steps default: write the file).
  const recDir = path.join(resDir, 'rec');
  if (existsSync(recDir)) {
    const out = path.join(resDir, 'cases', 'recordings');
    if (existsSync(out)) rmSync(out, { recursive: true });
    mkdirSync(out, { recursive: true });
    for (const f of readdirSync(recDir).filter((x) => x.endsWith('.bin'))) {
      const name = f.replace(/\.bin$/, '');
      const metaPath = path.join(recDir, name + '.json');
      const meta = existsSync(metaPath) ? JSON.parse(readFileSync(metaPath, 'utf8')) : { cols: 80, rows: 24 };
      const steps = meta.steps ?? [{ file: 'rec/' + f, chunk: 4096 }, { resize: [Math.max(20, meta.cols - 23), meta.rows] }, { check: true }, { resize: [meta.cols, meta.rows] }];
      const c = { name, cols: meta.cols, rows: meta.rows, scrollback: meta.scrollback ?? 10000, steps };
      const checks = runCase(c, resDir);
      writeFileSync(path.join(out, `${name}.json`), JSON.stringify({ ...c, checks }));
      total++;
    }
  }
  console.log(`${total} cases written to ${path.relative(process.cwd(), path.join(resDir, 'cases'))}`);
}
