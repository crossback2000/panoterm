// PanoTerm text analysis: table extraction, reader cards, approval prompt detection, search.
// Pure functions over arrays of logical lines (no xterm / DOM), so they run in the WebView
// (as the global `PanoText`, loaded before term.js) and under Node for tests
// (app/src/test/js/tables.test.js).
(function (root) {
  'use strict';

  // ---------- tables ----------

  const VBAR = /[│┃║]/;
  // Any box-drawing character (U+2500–U+257F: light, heavy, double, mixed junctions) or
  // ASCII + | : -, with a horizontal run of 3+; or a markdown separator like |:--|--:|.
  function isBorder(s) {
    const t = s.trim();
    if (t.length <= 2) return false;
    if (/^[─-╿+|:\- ]+$/.test(t) && /[─━═╌╍┄┅┈┉\-]{3,}/.test(t)) return true;
    return /^\|(\s*:?-+:?\s*\|)+$/.test(t);
  }
  function isBoxRow(s) { return VBAR.test(s) && !isBorder(s); }
  function isMdRow(s) { const t = s.trim(); return t.length > 2 && t[0] === '|' && t[t.length - 1] === '|' && !isBorder(s); }
  function isTableLine(s) { return isBorder(s) || isBoxRow(s) || isMdRow(s); }

  function cells(s) {
    let t = s.trim();
    if (VBAR.test(t)) {
      t = t.replace(/^[│┃║]/, '').replace(/[│┃║]$/, '');
      return t.split(VBAR).map(function (c) { return c.trim(); });
    }
    t = t.replace(/^\|/, '').replace(/\|$/, '');
    return t.split('|').map(function (c) { return c.trim(); });
  }

  function parseBlock(lines) {
    // lines: consecutive border / data lines
    const n = lines.length;
    let first = 0, last = n - 1;
    while (first <= last && isBorder(lines[first])) first++;
    while (last >= first && isBorder(lines[last])) last--;
    if (first > last) return null;
    let innerBorders = 0;
    for (let i = first; i <= last; i++) if (isBorder(lines[i])) innerBorders++;

    const rows = [];
    let header = false;
    if (innerBorders > 1) {
      // Multi-line cells: rows are separated by border lines.
      let group = null;
      for (let i = first; i <= last; i++) {
        if (isBorder(lines[i])) { if (group) rows.push(group); group = null; continue; }
        const c = cells(lines[i]);
        if (!group) group = c;
        else c.forEach(function (v, k) { if (v) group[k] = group[k] ? group[k] + ' ' + v : v; });
      }
      if (group) rows.push(group);
      header = true;
    } else {
      for (let i = first; i <= last; i++) {
        if (isBorder(lines[i])) { if (rows.length === 1) header = true; continue; }
        rows.push(cells(lines[i]));
      }
    }
    if (rows.length < 2) return null;
    const width = Math.max.apply(null, rows.map(function (r) { return r.length; }));
    if (width < 2) return null;
    rows.forEach(function (r) { while (r.length < width) r.push(''); });
    return { header: header, rows: rows };
  }

  function findTables(lines) {
    const tables = [];
    let block = [];
    function flush() {
      if (block.length >= 3) { const t = parseBlock(block); if (t) tables.push(t); }
      block = [];
    }
    for (const s of lines) {
      if (isTableLine(s)) block.push(s);
      else flush();
    }
    flush();
    return tables;
  }

  // Replace table blocks with one "card" per row (reads well on a narrow screen):
  //   ▸ 앱: Termius
  //      장점: 깔끔한 UI
  function tablesToCards(lines) {
    const out = [];
    let block = [];
    function flush() {
      const t = block.length >= 3 ? parseBlock(block) : null;
      if (!t) { out.push.apply(out, block); block = []; return; }
      const head = t.header ? t.rows[0] : null;
      const body = t.header ? t.rows.slice(1) : t.rows;
      body.forEach(function (r) {
        r.forEach(function (cell, i) {
          const label = head && head[i] ? head[i] + ': ' : '';
          out.push((i === 0 ? '▸ ' : '   ') + label + cell);
        });
        out.push('');
      });
      block = [];
    }
    for (const s of lines) {
      if (isTableLine(s)) block.push(s);
      else { if (block.length) flush(); out.push(s); }
    }
    if (block.length) flush();
    return out;
  }

  // ---------- reader ----------

  /** mode 'last': from Claude's last response marker (⏺/●) to the end; otherwise the last 400 lines. */
  function readerText(logical, mode) {
    const lines = logical.map(function (s) { return s.replace(/\s+$/, ''); });
    let start = Math.max(0, lines.length - 400);
    if (mode === 'last') {
      for (let i = lines.length - 1; i >= 0; i--) {
        if (/^\s*[⏺●]\s/.test(lines[i])) { start = i; break; }
      }
    }
    let end = lines.length;
    while (end > start && lines[end - 1].trim() === '') end--;
    return tablesToCards(lines.slice(start, end)).join('\n');
  }

  // ---------- approval prompt ----------

  const QUESTION = /(Do you want|Would you like|Allow |Proceed\?|진행하시겠|허용하시겠)/;
  const OPTION = /^\s*[│┃|]?\s*(?:❯|›|>|▶)?\s*(\d)\.\s+(.+?)\s*[│┃|]?\s*$/;

  /** The last question line in view followed by >= 2 numbered options, or null. */
  function findPrompt(view) {
    let qi = -1;
    for (let i = view.length - 1; i >= 0; i--) { if (QUESTION.test(view[i])) { qi = i; break; } }
    if (qi < 0) return null;
    const opts = [];
    for (let i = qi + 1; i < view.length; i++) {
      const m = OPTION.exec(view[i]);
      if (m) opts.push({ n: m[1], label: m[2].replace(/\s{2,}.*$/, '') });
    }
    if (opts.length < 2) return null;
    return { q: view[qi].replace(/[│┃|]/g, '').trim(), opts: opts };
  }

  // ---------- Claude Code selection ----------
  // Rows are screen rows as text (right-trimmed), [i] the pressed row. Claude Code draws its
  // input box as "❯ text" between two ─── rules (older versions: ╭───╮ │ > text │ ╰───╯),
  // and each message as "● text" / "⏺ text" with the rest of it indented.

  // Columns a string takes: wide (CJK, Hangul, fullwidth) characters take two.
  function strWidth(s) {
    let w = 0;
    for (const ch of s) {
      const c = ch.codePointAt(0);
      w += (c >= 0x1100 && c <= 0x115f) || (c >= 0x2e80 && c <= 0xa4cf) || (c >= 0xac00 && c <= 0xd7a3) ||
        (c >= 0xf900 && c <= 0xfaff) || (c >= 0xfe30 && c <= 0xfe4f) || (c >= 0xff00 && c <= 0xff60) ||
        (c >= 0xffe0 && c <= 0xffe6) || (c >= 0x1f300 && c <= 0x1faff) || (c >= 0x20000 && c <= 0x3fffd) ? 2 : 1;
    }
    return w;
  }
  function isRule(s) { return /^\s*[╭╰]?[─━]{10,}[╮╯]?\s*$/.test(s); }
  const BOX_FIRST = /^\s*(?:[│┃|]\s*)?[❯>][\s ]?/;

  /**
   * The Claude Code input box around row [i]: { start, end, text } (row indexes of the text
   * rows) or null. [text] is what was typed: without "❯ ", the border and the indent, and with
   * the rows Claude broke to fit the width joined again (a real line break stays).
   */
  function claudeInput(rows, i, cols) {
    if (i < 0 || i >= rows.length || isRule(rows[i])) return null;
    let k = i, m = i;
    while (k >= 0 && i - k <= 60 && !isRule(rows[k])) k--;
    while (m < rows.length && m - i <= 60 && !isRule(rows[m])) m++;
    if (k < 0 || m >= rows.length || !isRule(rows[k]) || !isRule(rows[m]) || m - k < 2) return null;
    if (!BOX_FIRST.test(rows[k + 1])) return null;
    const boxed = /^\s*[│┃|]/.test(rows[k + 1]);
    const lines = [];
    for (let y = k + 1; y < m; y++) {
      let s = rows[y].replace(/ /g, ' ');
      if (boxed) s = s.replace(/^\s*[│┃|] ?/, '').replace(/[│┃|]\s*$/, '');
      s = y === k + 1 ? s.replace(/^\s*[❯>] ?/, '') : s.replace(/^ {1,2}/, '');
      lines.push(s.replace(/\s+$/, ''));
    }
    // Text width inside the box: "❯ " / two spaces before it and two kept free after it
    // (measured: Claude Code 2.1 breaks a 60-column row at 56), plus the border when boxed.
    const width = cols - 4 - (boxed ? 4 : 0);
    let text = lines[0];
    for (let j = 1; j < lines.length; j++) {
      const prev = lines[j - 1], next = lines[j];
      const first = next.split(' ')[0];
      const wrapped = next !== '' && prev !== '' && strWidth(prev) + 1 + strWidth(first) > width;
      text += wrapped ? (strWidth(prev) >= width ? '' : ' ') + next : '\n' + next;
    }
    if (!text.trim()) return null;
    return { start: k + 1, end: m - 1, text: text };
  }

  const MSG_START = /^[●⏺❯](?:[\s ]|$)/;

  /**
   * The Claude Code message (reply, tool call or earlier prompt) row [i] belongs to:
   * { start, end, text } or null. It starts at a "● " row and runs over the indented and
   * blank rows after it. [text] drops the "● " / "⎿" marks and the shared indent; Claude's
   * own line breaks stay (the reply may be code).
   */
  function claudeBlock(rows, i, cols) {
    if (i < 0 || i >= rows.length) return null;
    let k = i;
    for (; k >= 0 && i - k <= 2000; k--) {
      const s = rows[k];
      if (MSG_START.test(s)) break;
      if (isRule(s) || (s.trim() !== '' && !/^\s/.test(s))) return null;
    }
    if (k < 0 || !MSG_START.test(rows[k])) return null;
    let m = k + 1;
    while (m < rows.length && (rows[m].trim() === '' || /^[\s ]/.test(rows[m])) && !isRule(rows[m])) m++;
    let e = m - 1;
    while (e > k && rows[e].trim() === '') e--;
    if (i > e) return null;
    const first = rows[k].replace(/ /g, ' ').replace(/^[●⏺❯] ?/, '').replace(/\s+$/, '');
    const rest = [];
    for (let y = k + 1; y <= e; y++) {
      rest.push(rows[y].replace(/ /g, ' ').replace(/^(\s*)⎿(\s)/, function (_, a, b) { return a + ' ' + b; }).replace(/\s+$/, ''));
    }
    let indent = Infinity;
    for (const s of rest) if (s !== '') indent = Math.min(indent, s.length - s.trimStart().length);
    if (indent === Infinity) indent = 0;
    const out = [first].concat(rest.map(function (s) { return s.slice(indent); }));
    // With [cols]: rows Claude broke to fit the width are joined again (as in flowText).
    let text = out[0];
    for (let j = 1; j < out.length; j++) {
      const prevWidth = strWidth(rows[k + j - 1].replace(/\s+$/, ''));
      const wrapped = cols && out[j] !== '' && out[j - 1] !== '' && !PARA_START.test(rows[k + j]) &&
        prevWidth + 1 + strWidth(out[j].split(' ')[0]) > cols - 4;
      text += (wrapped ? ' ' : '\n') + out[j];
    }
    return { start: k, end: e, text: text };
  }

  // ---------- paragraph / sentence selection ----------

  // A row that starts a paragraph of its own even without a blank row before it: a Claude
  // message ("● "), a tool result ("⎿ "), a list item, a table row.
  const PARA_START = /^\s*(?:[●⏺⎿](?:[\s ]|$)|[-*•·]\s|\d{1,3}[.)]\s|[│┃├┌└╭╰|])/;
  // Leading mark dropped from a paragraph's first row (the list marker stays: it's content).
  const LEAD_MARK = /^\s*(?:[●⏺⎿❯][\s ]?)?/;
  function blankRow(s) { return s == null || s.trim() === ''; }

  /**
   * The paragraph row [i] belongs to: { start, end } row indexes, or null on a blank row.
   * Paragraphs end at blank rows and rules; message, list and table rows start new ones.
   */
  function paragraphRows(rows, i) {
    if (i < 0 || i >= rows.length || blankRow(rows[i]) || isRule(rows[i])) return null;
    let k = i, m = i;
    while (k > 0 && i - k < 400 && !PARA_START.test(rows[k]) && !blankRow(rows[k - 1]) && !isRule(rows[k - 1])) k--;
    while (m + 1 < rows.length && m - i < 400 && !blankRow(rows[m + 1]) && !isRule(rows[m + 1]) && !PARA_START.test(rows[m + 1])) m++;
    return { start: k, end: m };
  }

  /**
   * Rows [start..end] as one text with each character's cell: { chars: [{ ch, row, col, w }],
   * text }. Leading indent and the first row's message mark are dropped. Rows joined: '' when
   * the terminal wrapped the row ([wrapped][y]: row y continues y-1), ' ' when the program
   * broke a full row to fit the width, '\n' otherwise (a real line break). Joins have row -1.
   */
  function flowText(rows, start, end, cols, wrapped) {
    const chars = [];
    let prevWidth = 0;
    for (let y = start; y <= end; y++) {
      const s = rows[y].replace(/ /g, ' ');
      const soft = wrapped && wrapped[y];
      const lead = soft ? 0 : (y === start ? s.match(LEAD_MARK)[0] : s.match(/^\s*/)[0]).length;
      const body = Array.from(s.slice(lead).replace(/\s+$/, ''));
      if (y > start && !soft) {
        const first = strWidth((s.slice(lead).split(' ')[0]) || '');
        chars.push({ ch: prevWidth + 1 + first > cols - 4 ? ' ' : '\n', row: -1, col: -1, w: 0 });
      }
      let col = strWidth(s.slice(0, lead));
      for (const ch of body) {
        const w = strWidth(ch);
        chars.push({ ch: ch, row: y, col: col, w: w });
        col += w;
      }
      prevWidth = col;
    }
    return { chars: chars, text: chars.map(function (c) { return c.ch; }).join('') };
  }
  function rangeOf(f, a, b) {
    while (a <= b && /\s/.test(f.chars[a].ch)) a++;
    while (b >= a && /\s/.test(f.chars[b].ch)) b--;
    if (a > b) return null;
    const s = f.chars[a], e = f.chars[b];
    return {
      s: { row: s.row, col: s.col }, e: { row: e.row, col: e.col + e.w - 1 },
      text: f.chars.slice(a, b + 1).map(function (c) { return c.ch; }).join('')
    };
  }
  // Index of the character at cell ([row], [col]) in [f], or the nearest one before it.
  function charIndexAt(f, row, col) {
    let best = -1;
    for (let j = 0; j < f.chars.length; j++) {
      const c = f.chars[j];
      if (c.row < 0) continue;
      if (c.row < row || (c.row === row && c.col <= col)) best = j;
      else break;
    }
    return best;
  }

  /** The paragraph around row [i]: { s, e, text } (first / last cell, clean text) or null. */
  function paragraphAt(rows, i, cols, wrapped) {
    const p = paragraphRows(rows, i);
    if (!p) return null;
    const f = flowText(rows, p.start, p.end, cols, wrapped);
    return f.chars.length ? rangeOf(f, 0, f.chars.length - 1) : null;
  }

  const SENT_END = /[.!?。！？…]/;
  const CLOSERS = /["'”’)\]」』]/;
  /**
   * The sentence around cell ([i], [col]): { s, e, text } or null. A sentence ends at . ! ? 。
   * (and closing quotes / brackets after it) followed by a space or the end, or at a real line
   * break; "3.5" or "a.b" don't end one.
   */
  function sentenceAt(rows, i, col, cols, wrapped) {
    const p = paragraphRows(rows, i);
    if (!p) return null;
    const f = flowText(rows, p.start, p.end, cols, wrapped);
    const at = charIndexAt(f, i, col);
    if (at < 0) return null;
    const n = f.chars.length, ch = function (j) { return j >= 0 && j < n ? f.chars[j].ch : ''; };
    // End of the sentence that the character at [j] finishes, or -1 if it finishes none.
    function endAt(j) {
      if (ch(j) === '\n') return j - 1;
      if (!SENT_END.test(ch(j))) return -1;
      let k = j;
      while (SENT_END.test(ch(k + 1)) || CLOSERS.test(ch(k + 1))) k++;
      return k + 1 >= n || /\s/.test(ch(k + 1)) ? k : -1;
    }
    let a = 0;
    for (let j = at - 1; j >= 0; j--) {
      const e = endAt(j);
      if (e >= 0 && e < at) { a = e + 1; break; }
    }
    let b = n - 1;
    for (let j = Math.max(at, a); j < n; j++) {
      const e = endAt(j);
      if (e >= 0 && e >= at) { b = e; break; }
      if (e >= 0 && ch(j) === '\n') { b = e; break; }
    }
    return rangeOf(f, a, b);
  }

  // ---------- scrollback search ----------

  /**
   * Start indexes of [q] in [text], left to right, not overlapping. Smart case like tmux and
   * less: a query without capitals ignores case, one with capitals matches it exactly.
   */
  function findAll(text, q) {
    const out = [];
    if (!q) return out;
    const fold = q === q.toLowerCase();
    const hay = fold ? text.toLowerCase() : text;
    const needle = fold ? q.toLowerCase() : q;
    // toLowerCase() can change the length of a few characters (İ): positions would be off.
    if (hay.length !== text.length) return out;
    let i = hay.indexOf(needle);
    while (i >= 0) { out.push(i); i = hay.indexOf(needle, i + needle.length); }
    return out;
  }

  const api = {
    isBorder: isBorder, cells: cells, parseBlock: parseBlock, findTables: findTables,
    tablesToCards: tablesToCards, readerText: readerText, findPrompt: findPrompt, findAll: findAll,
    strWidth: strWidth, claudeInput: claudeInput, claudeBlock: claudeBlock,
    paragraphAt: paragraphAt, sentenceAt: sentenceAt
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.PanoText = api;
})(this);
