// Debugging aid for differential failures.
//   node trace.mjs case.json        → the xterm.js dump after the first n steps, for every n
//   node trace.mjs --dir DIR        → "name<TAB>final dump" for every DIR/*.json (for minimizing)
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { runCase } from './run-cases.mjs';

const run = (c, dir) => {
  try { const k = runCase(c, dir); return JSON.stringify(k[k.length - 1]); } catch (e) { return JSON.stringify({ crash: String(e) }); }
};
if (process.argv[2] === '--dir') {
  const dir = process.argv[3];
  const out = [];
  for (const f of readdirSync(dir).filter((x) => x.endsWith('.json')).sort()) {
    const c = JSON.parse(readFileSync(path.join(dir, f), 'utf8'));
    out.push(f + '\t' + run({ ...c, steps: c.steps.filter((s) => !s.check) }, dir));
  }
  process.stdout.write(out.join('\n') + '\n');
} else {
  const file = process.argv[2];
  const c = JSON.parse(readFileSync(file, 'utf8'));
  const lines = [];
  for (let n = 0; n <= c.steps.length; n++) lines.push(run({ ...c, steps: c.steps.slice(0, n).filter((s) => !s.check) }, path.dirname(file)));
  process.stdout.write(lines.join('\n') + '\n');
}
