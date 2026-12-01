// Random terminal streams for the differential test: mostly well-formed sequences (so they
// reach deep into the emulator), mixed with garbage bytes, split at random points and
// interleaved with resizes and view scrolls. Deterministic per seed.
function rng(seed) {
  let s = (seed >>> 0) || 1;
  return () => { s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0; return s / 4294967296; };
}

const FINALS = '@ABCDEFGHIJKLMPSTXZ`abcdefghlmnqrstu';
const PRIVATE_MODES = [1, 3, 6, 7, 9, 12, 25, 45, 47, 66, 1000, 1002, 1003, 1004, 1006, 1016, 1047, 1048, 1049, 2004, 2026];
const TEXTS = ['hello', 'world ', '한글', '가나다라마바사', '漢字', '😀', '👍🏽', 'é', '́', '┌─┐│└┘', '|a|b|', ' ', '    ', 'x'.repeat(30), '●', '⎿', '❯', '‍', '️', 'Ａ', ' '];

export function fuzzCase(seed) {
  const r = rng(seed);
  const pick = (a) => a[Math.floor(r() * a.length)];
  const int = (n) => Math.floor(r() * n);
  let cols = 5 + int(76), rows = 2 + int(30);
  const cols0 = cols, rows0 = rows;
  const scrollback = pick([0, 5, 50, 1000]);
  const steps = [];
  let buf = [];
  const flush = () => {
    if (!buf.length) return;
    const bytes = Buffer.concat(buf);
    buf = [];
    // split the write at random points (also inside UTF-8 sequences and escapes)
    let i = 0;
    while (i < bytes.length) {
      const n = r() < 0.3 ? 1 + int(4) : 1 + int(200);
      steps.push({ b: bytes.subarray(i, i + n).toString('base64') });
      i += n;
    }
  };
  const w = (s) => buf.push(Buffer.from(s, 'utf8'));
  const n = 20 + int(150);
  for (let k = 0; k < n; k++) {
    const t = r();
    if (t < 0.25) w(pick(TEXTS).repeat(1 + int(4)));
    else if (t < 0.32) w(pick(['\r', '\n', '\r\n', '\t', '\b', '\x07', '\x0b', '\x0c', '\x0e', '\x0f', '\x00', '\x7f']));
    else if (t < 0.55) {
      const prefix = r() < 0.15 ? pick(['?', '>', '=', '<']) : '';
      const np = int(4);
      const ps = [];
      for (let i = 0; i < np; i++) ps.push(r() < 0.2 ? '' : String(r() < 0.8 ? int(12) : int(300)));
      const inter = r() < 0.08 ? pick([' ', '$', '!', '"', "'"]) : '';
      w('\x1b[' + prefix + ps.join(r() < 0.1 ? ':' : ';') + inter + pick(FINALS));
    } else if (t < 0.63) {
      const m = pick(PRIVATE_MODES);
      w('\x1b[?' + m + (r() < 0.5 ? 'h' : 'l'));
    } else if (t < 0.7) {
      const sg = [];
      for (let i = 0; i < 1 + int(4); i++) {
        const x = r();
        if (x < 0.2) sg.push('38;5;' + int(256));
        else if (x < 0.3) sg.push('48;2;' + int(256) + ';' + int(256) + ';' + int(256));
        else if (x < 0.35) sg.push('4:' + int(6));
        else if (x < 0.4) sg.push('58:2::' + int(256) + ':1:2');
        else sg.push(String(pick([0, 1, 2, 3, 4, 5, 7, 8, 9, 21, 22, 23, 24, 27, 30, 31, 37, 39, 41, 49, 53, 55, 59, 90, 97, 100, 107])));
      }
      w('\x1b[' + sg.join(';') + 'm');
    } else if (t < 0.76) {
      w('\x1b' + pick(['7', '8', 'D', 'E', 'H', 'M', '=', '>', 'c', 'n', 'o', '(0', '(B', ')0', '(A', '#8', '%G', '*0', '+B', '\\']));
    } else if (t < 0.8) {
      const id = pick([0, 2, 4, 8, 10, 11, 12, 104, 110, 111, 777]);
      const body = pick(['title', '?', '1;?', 'id=x;https://x.y', ';https://e.com', ';', 'rgb:1/2/3', '#abcdef', '3;#123']);
      w('\x1b]' + id + ';' + body + pick(['\x07', '\x1b\\']));
    } else if (t < 0.82) {
      w('\x1bP' + pick(['$q m', '$qr', '$q q', 'q#0', '1$r']) + '\x1b\\');
    } else if (t < 0.86) {
      const bytes = [];
      for (let i = 0; i < 1 + int(6); i++) bytes.push(int(256));
      buf.push(Buffer.from(bytes));
    } else if (t < 0.9) {
      w('\x1b[' + (1 + int(rows + 2)) + ';' + (1 + int(cols + 2)) + 'H');
    } else if (t < 0.93) {
      w('\x1b[' + (1 + int(rows)) + ';' + (1 + int(rows + 1)) + 'r');
    } else if (t < 0.96) {
      flush();
      cols = 2 + int(90); rows = 1 + int(35);
      steps.push({ resize: [cols, rows] });
    } else if (t < 0.98) {
      flush();
      steps.push({ scroll: int(30) - 15 });
    } else {
      flush();
      steps.push({ check: true });
    }
  }
  flush();
  return { name: 'fuzz-' + seed, cols: cols0, rows: rows0, scrollback, steps };
}
