// PanoTerm renderer.
// xterm.js is used for rendering only. Keyboard input is handled natively in
// Kotlin; onData here only carries terminal query replies and mouse reports.
//
// Features implemented here:
//  - wide viewport (fixed column count + horizontal pan)
//  - pinch zoom (font size; in wide mode the column count stays fixed)
//  - table extraction for the native "table lens"
//  - reader text (soft-wrapped lines joined, for native reflow)
//  - Claude Code approval prompt detection
//  - clickable URLs

// The bundled D2Coding font must be loaded before xterm measures cell size.
Promise.all([
  document.fonts.load('400 14px "D2Coding"', '가A'),
  document.fonts.load('700 14px "D2Coding"', '가A')
]).catch(function () { }).then(start);

function start() {
  const params = new URLSearchParams(location.hash.slice(1));
  let fontSize = parseInt(params.get('fs') || '14', 10);
  let fixedCols = parseInt(params.get('cols') || '0', 10);

  const term = new Terminal({
    fontFamily: '"D2Coding", monospace',
    fontWeight: 'normal',
    fontWeightBold: 'bold',
    lineHeight: 1.0,
    fontSize: fontSize,
    scrollback: 10000,
    cursorBlink: true,
    allowProposedApi: true,
    theme: { background: '#000000' },
    // OSC 8 hyperlinks: hand them to the app (http/https only; it shows the real address
    // first, since the text on screen is chosen by the program) instead of xterm's default
    // confirm() + window.open(), which would navigate this WebView away from the terminal.
    linkHandler: {
      allowNonHttpProtocols: false,
      activate: function (e, uri) { Bridge.openLink(uri); }
    }
  });
  window.term = term;

  const fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  const uni = new Unicode11Addon.Unicode11Addon();
  term.loadAddon(uni);
  term.unicode.activeVersion = '11'; // correct width for Korean / emoji
  if (window.WebLinksAddon) {
    term.loadAddon(new WebLinksAddon.WebLinksAddon(function (e, uri) { Bridge.openUrl(uri); }));
  }

  const wrap = document.getElementById('wrap');
  const el = document.getElementById('t');
  const hStart = document.getElementById('hs'), hEnd = document.getElementById('he');
  const caret = document.getElementById('caret');
  term.open(el);

  // Renderer (settings → 화면 그리기 방식):
  //   webgl  — fastest on a real GPU, but some drivers clip glyphs in the texture atlas
  //   dom    — xterm's built-in renderer: slower, works everywhere
  //   auto   — WebGL on a hardware GPU, DOM on software GL (SwiftShader etc. clip glyphs)
  // xterm.js 6 removed the canvas renderer; a saved "canvas" setting is treated as auto.
  // Measured on xterm 5 (scroll step frame time, real GPU): DOM 24-30ms, WebGL 17-22ms.
  let renderer = 'dom', rendererAddon = null;
  // Diagnostic log (DiagLog on the app side): renderer choices and errors only, never content.
  function diag(level, msg) { try { Bridge.diag(level, String(msg)); } catch (e) { /* no bridge */ } }
  window.addEventListener('error', function (e) {
    diag('w', 'js error: ' + e.message + ' (' + String(e.filename).split('/').pop() + ':' + e.lineno + ')');
  });
  window.addEventListener('unhandledrejection', function (e) {
    diag('w', 'js unhandled rejection: ' + (e.reason && e.reason.message || e.reason));
  });
  // index.html loads only the addon the startup renderer needs (each is ~100 KB of JS per
  // terminal). Another one (settings change, WebGL fallback) is loaded here on demand; a
  // generation counter drops a late load when the renderer was changed again meanwhile.
  let rendererGen = 0;
  const addonTried = {};
  function loadAddonScript(name, done) {
    addonTried[name] = true;
    const s = document.createElement('script');
    s.src = 'addon-' + name + '.js';
    s.onload = s.onerror = function () { done(); };
    document.head.appendChild(s);
  }
  // Returns true when the addon is there; otherwise starts loading it (unless that already
  // failed), calls retry() once it has loaded, and returns null (pending) or false (unavailable).
  function needAddon(name, global, retry) {
    if (window[global]) return true;
    if (addonTried[name]) return false;
    const gen = rendererGen;
    loadAddonScript(name, function () {
      if (gen !== rendererGen) return;
      retry();
      term.refresh(0, term.rows - 1);
    });
    return null;
  }
  function softwareGL() {
    try {
      const c = document.createElement('canvas');
      const g = c.getContext('webgl2') || c.getContext('webgl');
      if (!g) return true;
      const ext = g.getExtension('WEBGL_debug_renderer_info');
      const name = ext ? g.getParameter(ext.UNMASKED_RENDERER_WEBGL) : g.getParameter(g.RENDERER);
      return /swiftshader|llvmpipe|software|softpipe/i.test(String(name));
    } catch (e) { return true; }
  }
  function useWebgl() {
    const have = needAddon('webgl', 'WebglAddon', useWebgl);
    if (have !== true) return have === null;
    try {
      const gl = new WebglAddon.WebglAddon();
      // GPU reset / context lost: continue with the DOM renderer.
      gl.onContextLoss(function () { diag('w', 'webgl context lost: now dom'); gl.dispose(); renderer = 'dom'; rendererAddon = null; rendererGen++; });
      term.loadAddon(gl);
      renderer = 'webgl'; rendererAddon = gl;
      diag('i', 'renderer webgl');
      return true;
    } catch (e) { diag('w', 'webgl failed: ' + e.message + ' (dom)'); return false; }
  }
  // Anything but webgl/auto (dom, or no addon available) leaves xterm's DOM renderer.
  function useRenderer(want) {
    if (want === 'canvas') want = 'auto';
    if (want === 'webgl' || (want === 'auto' && !softwareGL())) useWebgl();
    else diag('i', 'renderer dom (wanted ' + want + ')');
  }
  useRenderer(params.get('r') || 'auto');
  window.rendererName = function () { return renderer; };
  // Settings change: swap the renderer in place (the terminal and its contents stay).
  window.setRenderer = function (want) {
    rendererGen++;
    if (rendererAddon) { rendererAddon.dispose(); rendererAddon = null; renderer = 'dom'; }
    useRenderer(want);
    term.refresh(0, term.rows - 1);
  };

  // ---------- sizing / wide viewport ----------

  function screenWidth() {
    const sc = el.querySelector('.xterm-screen');
    return sc ? sc.offsetWidth : 0;
  }

  function doFit() {
    if (fixedCols <= 0) el.style.width = '';
    let dims;
    try { dims = fit.proposeDimensions(); } catch (e) { dims = null; }
    if (!dims || !isFinite(dims.rows) || dims.rows <= 0) return;
    const cols = fixedCols > 0 ? fixedCols : Math.max(10, dims.cols);
    const rows = Math.max(4, dims.rows);
    if (cols !== term.cols || rows !== term.rows) term.resize(cols, rows);
    if (fixedCols > 0) el.style.width = (screenWidth() + 10) + 'px';
    placeScreen();
  }

  // The view only changes size when something really changed (soft keyboard animation
  // finished, rotation, banner shown). During the keyboard animation the native side moves
  // the whole terminal with the keyboard instead, so the size changes once per animation.

  // Native bars drawn over the bottom of the terminal (Hangul composing text, autocomplete,
  // approval buttons). They don't change the terminal size (no repaint per keystroke); the
  // screen is shifted up instead so the bottom rows stay visible above them.
  let bottomInset = 0;
  window.setBottomInset = function (px) {
    px = Math.max(0, Math.round(px) || 0);
    if (px !== bottomInset) { bottomInset = px; placeScreen(); }
  };
  function placeScreen() {
    const sc = screenNode();
    if (!sc) return;
    const visible = wrap.clientHeight - bottomInset;
    const used = sc.offsetTop + sc.offsetHeight + 2; // #t padding below the rows
    const shift = Math.max(0, used - visible);
    const top = shift ? (-shift) + 'px' : '';
    if (el.style.top !== top) el.style.top = top;
  }

  window.setFontSize = function (n) { fontSize = n; term.options.fontSize = n; invalidateMetrics(); doFit(); };
  window.setFixedCols = function (n) { fixedCols = n; if (n <= 0) wrap.scrollLeft = 0; doFit(); };
  window.panBy = function (dx) { wrap.scrollLeft += dx * wrap.clientWidth; };
  window.followCursor = function () {
    if (fixedCols <= 0) return;
    const cw = screenWidth() / term.cols;
    const x = term.buffer.active.cursorX * cw;
    if (x < wrap.scrollLeft + cw * 2 || x > wrap.scrollLeft + wrap.clientWidth - cw * 4) {
      wrap.scrollLeft = Math.max(0, x - wrap.clientWidth * 0.6);
    }
  };

  // ---------- touch: vertical kinetic scroll, horizontal pan, pinch zoom ----------
  // Capture-phase listeners on #wrap run before xterm's own handlers, so xterm's
  // line-jumpy touch scrolling never runs; we do our own with momentum.

  // Cached metrics: reading offsetHeight on every touchmove forced a layout per event.
  let chCache = 0, screenEl = null;
  function screenNode() { return screenEl && screenEl.isConnected ? screenEl : (screenEl = el.querySelector('.xterm-screen')); }
  function cellHeight() {
    if (!chCache) {
      const sc = screenNode();
      chCache = sc && term.rows ? sc.offsetHeight / term.rows : 16;
    }
    return chCache || 16;
  }
  function invalidateMetrics() { chCache = 0; }
  term.onResize(invalidateMetrics);
  term.onResize(function () { requestAnimationFrame(placeScreen); });
  term.onRender(function () { if (!chCache) cellHeight(); });

  // Sub-line offset: between whole-line scroll steps the screen is shifted by the leftover
  // pixels with a compositor-only transform, so the text follows the finger smoothly.
  let offsetPx = 0;
  function setOffset(px) {
    const buf = term.buffer.active;
    if (buf.type !== 'normal') px = 0;
    else if ((px < 0 && buf.viewportY <= 0) || (px > 0 && buf.viewportY >= buf.baseY)) px = 0; // at the ends
    if (px === offsetPx) return;
    offsetPx = px;
    const sc = screenNode();
    if (sc) {
      sc.style.willChange = 'transform';
      sc.style.transform = px ? 'translate3d(0,' + (-px).toFixed(1) + 'px,0)' : '';
    }
    if (term.hasSelection()) placeHandles();
  }

  // Scroll by n lines (n > 0 = towards newer output / down).
  //  - normal buffer (shell, Claude Code): scroll xterm's scrollback
  //  - alternate buffer with mouse reporting (tmux "mouse on", vim, less): send wheel events
  //    at the touch position so the program scrolls its own history
  let wheelPos = { col: 1, row: 1 };
  function scrollBy(n) {
    if (!n) return;
    const buf = term.buffer.active;
    if (buf.type === 'normal') { term.scrollLines(n); return; }
    if (term.modes.mouseTrackingMode !== 'none') {
      const code = n > 0 ? 65 : 64; // SGR wheel down / up
      let s = '';
      for (let i = 0; i < Math.min(Math.abs(n), 10); i++) s += '\x1b[<' + code + ';' + wheelPos.col + ';' + wheelPos.row + 'M';
      Bridge.onTermData(s);
    }
  }
  function touchToCell(t) {
    const sc = el.querySelector('.xterm-screen');
    if (!sc) return { col: 1, row: 1 };
    const r = sc.getBoundingClientRect();
    return {
      col: Math.max(1, Math.min(term.cols, Math.floor((t.clientX - r.left) / (r.width / term.cols)) + 1)),
      row: Math.max(1, Math.min(term.rows, Math.floor((t.clientY - r.top) / (r.height / term.rows)) + 1)),
    };
  }

  let fling = 0; // requestAnimationFrame id
  function stopFling() { if (fling) cancelAnimationFrame(fling); fling = 0; }
  function startFling(v /* px per ms, + = finger moved up = scroll down */, acc0) {
    stopFling();
    let acc = acc0 || 0, last = performance.now();
    const ch = cellHeight();
    function step(now) {
      const dt = Math.min(32, now - last); last = now;
      acc += v * dt;
      const lines = Math.trunc(acc / ch);
      if (lines) { scrollBy(lines); acc -= lines * ch; }
      v *= Math.pow(0.95, dt / 16); // friction
      if (Math.abs(v) > 0.03) { setOffset(acc); fling = requestAnimationFrame(step); }
      else { setOffset(0); fling = 0; }
    }
    fling = requestAnimationFrame(step);
  }

  // ---------- long-press text selection ----------
  // xterm.js has no touch selection. Long-press selects the word under the finger (in Claude
  // Code's input box: everything typed there), dragging (without lifting) selects from that
  // word instead, and the edges auto-scroll. The toolbar's next step grows the selection:
  // word → sentence → paragraph → Claude message → everything.
  const LONG_PRESS_MS = 380; // a bit under Android's 400 ms long-press, so hold-then-drag selects
  let sel = null, pressTimer = 0, pressPoint = null;
  // A selection handle being dragged: { fixed: the other end (inclusive cell), dx, dy: finger
  // offset from the middle of the moved end's cell, x, y: finger, x0: finger x when grabbed,
  // timer: edge auto-scroll }.
  let handleDrag = null;
  // What the selection means: { p: pressed cell, kind: 'input' | 'block' | '', level: 'word' |
  // 'sentence' | 'paragraph' | 'block' | 'all' | 'input' | 'custom', text: clean text to copy instead of the raw
  // cells, or null }. Null when there is no selection.
  let smart = null;

  function cellAt(t) {
    const sc = screenNode();
    const r = sc.getBoundingClientRect();
    const col = Math.max(0, Math.min(term.cols - 1, Math.floor((t.clientX - r.left) / (r.width / term.cols))));
    const vr = Math.max(0, Math.min(term.rows - 1, Math.floor((t.clientY - r.top) / (r.height / term.rows))));
    return { col: col, row: term.buffer.active.viewportY + vr, vr: vr };
  }
  function isWordCell(line, x) {
    const c = line.getCell(x);
    if (!c) return false;
    const ch = c.getChars();
    if (ch === '') return c.getWidth() === 0; // right half of a wide (Korean) char
    return !/\s/.test(ch);
  }
  function wordAt(p) {
    const line = term.buffer.active.getLine(p.row);
    if (!line || !isWordCell(line, p.col)) return { s: p, e: p };
    let s = p.col, e = p.col;
    while (s > 0 && isWordCell(line, s - 1)) s--;
    while (e < term.cols - 1 && isWordCell(line, e + 1)) e++;
    return { s: { col: s, row: p.row }, e: { col: e, row: p.row } };
  }
  function before(a, b) { return a.row < b.row || (a.row === b.row && a.col < b.col); }
  function selectRange(s, e) {
    term.select(s.col, s.row, (e.row - s.row) * term.cols + (e.col - s.col) + 1);
  }
  // Rows [from, to) as text, for the PanoText helpers.
  function rowsText(from, to) {
    const out = [];
    for (let y = from; y < to; y++) out.push(rowText(y));
    return out;
  }
  function rowsWindow(row, above, below) {
    const from = Math.max(0, row - above), to = Math.min(term.buffer.active.length, row + below + 1);
    return { from: from, rows: rowsText(from, to) };
  }
  // Claude Code's input box around [row] with something typed in it (the dim "Try …" hint
  // shown when it is empty doesn't count): { start, end, text } in buffer rows, or null.
  function inputBoxAt(row) {
    const w = rowsWindow(row, 64, 64);
    const r = PanoText.claudeInput(w.rows, row - w.from, term.cols);
    if (!r) return null;
    const line = term.buffer.active.getLine(w.from + r.start);
    if (line) {
      let x = 0, seenMark = false;
      for (; x < term.cols; x++) {
        const c = line.getCell(x);
        const ch = c ? c.getChars() : '';
        if (!seenMark) { if (ch === '❯' || ch === '>') seenMark = true; continue; }
        if (ch && ch.trim()) { if (c.isDim()) return null; break; }
      }
    }
    return { start: w.from + r.start, end: w.from + r.end, text: r.text };
  }
  function blockAt(row) {
    const w = rowsWindow(row, 1500, 500);
    const r = PanoText.claudeBlock(w.rows, row - w.from, term.cols);
    return r && { start: w.from + r.start, end: w.from + r.end, text: r.text };
  }
  // Sentence / paragraph around cell [p]: { s, e, text } in buffer cells, or null.
  function flowAt(fn, p) {
    const w = rowsWindow(p.row, 400, 400);
    const wrapped = w.rows.map(function (_, j) { const l = term.buffer.active.getLine(w.from + j); return !!(l && l.isWrapped); });
    const r = fn === PanoText.paragraphAt ? fn(w.rows, p.row - w.from, term.cols, wrapped)
      : fn(w.rows, p.row - w.from, p.col, term.cols, wrapped);
    return r && { s: { col: r.s.col, row: r.s.row + w.from }, e: { col: r.e.col, row: r.e.row + w.from }, text: r.text };
  }

  function beginSelect() {
    pressTimer = 0;
    if (!pressPoint || (pan && pan.dir)) return;
    stopFling(); setOffset(0);
    const p = cellAt(pressPoint);
    const box = inputBoxAt(p.row);
    if (box) {
      sel = { a: p, b: p, p: p, input: true };
      smart = { p: p, kind: 'input', level: 'input', text: box.text };
      term.selectLines(box.start, box.end);
      pan = null;
      Bridge.onSelectStart();
      return;
    }
    const line = term.buffer.active.getLine(p.row);
    if (!line || !isWordCell(line, p.col)) {
      // Long-press on blank space: offer paste there instead of selecting a blank.
      pan = null;
      Bridge.onPasteMenu(pressPoint.clientX, pressPoint.clientY);
      return;
    }
    const w = wordAt(p);
    sel = { a: w.s, b: w.e };
    smart = { p: p, kind: '', level: 'word', text: null };
    selectRange(w.s, w.e);
    pan = null;
    Bridge.onSelectStart();
  }
  function extendSelect(t) {
    const p = cellAt(t);
    if (sel.input) {
      // Held in the input box and now dragging: select a part of it, from the pressed word.
      if (p.row === sel.p.row && p.col === sel.p.col) return;
      const w = wordAt(sel.p);
      sel = { a: w.s, b: w.e };
    }
    smart = { p: smart ? smart.p : p, kind: '', level: 'custom', text: null };
    if (p.vr === 0) term.scrollLines(-1);
    else if (p.vr === term.rows - 1) term.scrollLines(1);
    if (before(p, sel.a)) selectRange(p, sel.b);
    else if (before(sel.b, p)) selectRange(sel.a, p);
    else selectRange(sel.a, sel.b);
    magnifyAt(p, !before(p, sel.a));
  }
  window.selectAllText = function () {
    smart = { p: smart ? smart.p : null, kind: '', level: 'all', text: null };
    term.selectAll();
  };
  window.clearSelectionText = function () { smart = null; term.clearSelection(); };

  // The next, larger selection the toolbar offers: word → sentence → paragraph → Claude
  // message → everything. { level, s, e, text } (cells, clean text) or null. A step only
  // counts when it holds more than what is selected now.
  function squash(s) { return s.replace(/\s+/g, ''); }
  let nextCache = { key: '', val: null };
  function nextSelection() {
    if (!term.hasSelection() || !smart || smart.kind === 'input' || smart.level === 'all') return null;
    const pos = term.getSelectionPosition();
    if (!pos) return null;
    // Scrolling re-reports the selection: don't re-read the rows each time.
    const key = [pos.start.x, pos.start.y, pos.end.x, pos.end.y, smart.level, term.buffer.active.length].join();
    if (nextCache.key !== key) nextCache = { key: key, val: computeNext(pos) };
    return nextCache.val;
  }
  const LEVELS = ['word', 'sentence', 'paragraph', 'block', 'all'];
  function computeNext(pos) {
    const ends = selEnds();
    const cur = squash(smart.text != null ? smart.text : term.getSelection());
    const from = LEVELS.indexOf(smart.level); // 'custom' → -1: every step is a candidate
    const cands = [];
    if (smart.p && ends) {
      const p = smart.p;
      if (from < 1) cands.push(['sentence', function () { return flowAt(PanoText.sentenceAt, p); }]);
      if (from < 2) cands.push(['paragraph', function () { return flowAt(PanoText.paragraphAt, p); }]);
      if (from < 3) cands.push(['block', function () {
        const b = blockAt(p.row);
        return b && { s: { col: 0, row: b.start }, e: { col: term.cols - 1, row: b.end }, text: b.text };
      }]);
      for (const c of cands) {
        const r = c[1]();
        if (r && !before(ends.s, r.s) && !before(r.e, ends.e) && squash(r.text) !== cur) {
          return { level: c[0], s: r.s, e: r.e, text: r.text };
        }
      }
    }
    return { level: 'all' };
  }
  window.expandSelection = function () {
    const n = nextSelection();
    if (!n) return;
    if (n.level === 'all') { window.selectAllText(); return; }
    smart = { p: smart.p, kind: n.level === 'block' ? 'block' : '', level: n.level, text: n.text };
    if (n.level === 'block') term.selectLines(n.s.row, n.e.row);
    else selectRange(n.s, n.e);
  };

  // Selection state for the native copy/paste toolbar: the selected area in CSS px (clamped to
  // the visible rows) and whether the finger is still dragging it (toolbar hidden meanwhile).
  function reportSelection() {
    const pos = term.hasSelection() && term.getSelectionPosition();
    const sc = screenNode();
    if (!pos || !sc) { smart = null; placeHandles(); Bridge.onSelection(false, false, 0, 0, 0, 0, '', ''); return; }
    const r = sc.getBoundingClientRect();
    const cw = r.width / term.cols, ch = r.height / term.rows, vy = term.buffer.active.viewportY;
    const clamp = function (y) { return Math.max(0, Math.min(term.rows - 1, y - vy)); };
    const top = clamp(pos.start.y), bottom = clamp(pos.end.y);
    const oneLine = pos.start.y === pos.end.y;
    const dragging = !!sel || !!handleDrag;
    const next = dragging ? null : nextSelection();
    placeHandles();
    // The area includes the handles below the last row, so the toolbar doesn't cover them.
    Bridge.onSelection(true, dragging,
      r.left + (oneLine ? pos.start.x : 0) * cw, r.top + top * ch,
      r.left + (oneLine ? pos.end.x : term.cols) * cw, r.top + (bottom + 1) * ch + 22,
      smart ? smart.kind : '', next ? next.level : '');
  }
  term.onSelectionChange(reportSelection);
  term.onScroll(function () { if (term.hasSelection()) reportSelection(); });

  // ---------- selection handles ----------
  // After the finger lifts, a handle under each end of the selection moves that end. The
  // finger keeps its offset from the cell it grabbed, so the text stays visible above it;
  // near the top / bottom edge the view scrolls on its own.

  // The end being moved is cell [p]'s left edge (it starts the selection) or its right edge
  // ([right]): a caret marks that edge and Android's loupe, drawn above, is centred on it.
  function magnifyAt(p, right) {
    const sc = screenNode();
    if (!sc) return;
    const r = sc.getBoundingClientRect();
    const cw = r.width / term.cols, ch = r.height / term.rows;
    const x = r.left + (p.col + (right ? 1 : 0)) * cw, y = r.top + (p.row - term.buffer.active.viewportY) * ch;
    caret.style.height = ch.toFixed(1) + 'px';
    caret.style.transform = 'translate(' + (x - 1).toFixed(1) + 'px,' + y.toFixed(1) + 'px)';
    caret.style.display = 'block';
    Bridge.magnify(x, y + ch / 2);
  }
  function endMagnify() {
    caret.style.display = 'none';
    Bridge.magnifyEnd();
  }

  // The selection's first and last cell (inclusive), or null.
  function selEnds() {
    const pos = term.hasSelection() && term.getSelectionPosition();
    if (!pos) return null;
    let ex = pos.end.x - 1, ey = pos.end.y; // xterm's end is exclusive
    if (ex < 0) { ey--; ex = term.cols - 1; }
    if (ey < pos.start.y) return null;
    return { s: { col: pos.start.x, row: pos.start.y }, e: { col: Math.min(ex, term.cols - 1), row: ey } };
  }
  // Places handle [h] with its point at ([x], bottom of visible row [vr]); returns its touch
  // area as "l,t,r,b" (CSS px), or '' when hidden. [flip]: teardrop would leave the screen.
  function putHandle(h, vr, x, r, ch, w, flip) {
    if (vr < 0 || vr >= term.rows || x < w.left - 1 || x > w.right + 1) { h.style.display = 'none'; return ''; }
    const y = r.top + (vr + 1) * ch;
    h.style.display = 'block';
    h.classList.toggle('flip', flip);
    h.style.transform = 'translate(' + (x - 22).toFixed(1) + 'px,' + y.toFixed(1) + 'px)';
    return [x - 26, y - 4, x + 26, y + 48].map(Math.round).join(',');
  }
  let gestureRects = '';
  function placeHandles() {
    const ends = sel || pinch ? null : selEnds();
    const sc = screenNode();
    let rects = '';
    if (!ends || !sc) { hStart.style.display = 'none'; hEnd.style.display = 'none'; }
    else {
      const r = sc.getBoundingClientRect(), w = wrap.getBoundingClientRect();
      const cw = r.width / term.cols, ch = r.height / term.rows, vy = term.buffer.active.viewportY;
      const xs = r.left + ends.s.col * cw, xe = r.left + (ends.e.col + 1) * cw;
      rects = [putHandle(hStart, ends.s.row - vy, xs, r, ch, w, xs - 24 < w.left),
               putHandle(hEnd, ends.e.row - vy, xe, r, ch, w, xe + 24 > w.right)].filter(Boolean).join(';');
    }
    // Keep Android's edge back gesture off the handles (a handle at column 0 sits in its zone).
    if (rects !== gestureRects) { gestureRects = rects; Bridge.setHandleRects(rects); }
  }
  wrap.addEventListener('scroll', function () { if (term.hasSelection()) placeHandles(); }, { passive: true });
  term.onResize(function () { requestAnimationFrame(placeHandles); });

  // A finger this close (CSS px) to the left / right screen edge means the first / last
  // visible column: with the grab offset, the edge cells were otherwise out of reach. Only
  // once the finger has moved that way, so a handle grabbed near the edge doesn't jump.
  const EDGE_PX = 28;
  function nearEdge(d) {
    return d.x < EDGE_PX && d.x < d.x0 ? -1 : d.x > wrap.clientWidth - EDGE_PX && d.x > d.x0 ? 1 : 0;
  }
  function dragHandle() {
    const d = handleDrag;
    const edge = nearEdge(d);
    let x = d.x - d.dx;
    if (edge < 0) x = Math.min(x, 0);
    else if (edge > 0) x = Math.max(x, wrap.clientWidth - 1);
    const p = cellAt({ clientX: x, clientY: d.y - d.dy });
    if (before(p, d.fixed)) { selectRange(p, d.fixed); magnifyAt(p, false); }
    else { selectRange(d.fixed, p); magnifyAt(p, true); }
  }
  // Edge auto-scroll: { v: rows, h: columns } direction (-1, 0, 1). The handle hangs below its
  // row, so the bottom zone is judged by the finger itself (it can't reach below the view),
  // the top one by the row it points at. Sideways only when the terminal is wider than the view.
  function edgeDirs(d, r, ch) {
    const bottom = Math.min(r.bottom, wrap.clientHeight - bottomInset);
    const v = term.buffer.active.type !== 'normal' ? 0
      : d.y - d.dy < r.top + ch / 2 ? -1 : d.y > bottom - Math.max(ch, 28) ? 1 : 0;
    const edge = nearEdge(d);
    const h = edge < 0 && wrap.scrollLeft > 0 ? -1
      : edge > 0 && wrap.scrollLeft < wrap.scrollWidth - wrap.clientWidth - 1 ? 1 : 0;
    return { v: v, h: h };
  }
  function handleEdgeScroll() {
    const d = handleDrag;
    const sc = screenNode();
    if (!d || !sc) return;
    const geo = function () { const r = sc.getBoundingClientRect(); return { r: r, cw: r.width / term.cols, ch: r.height / term.rows }; };
    let g = geo(), e = edgeDirs(d, g.r, g.ch);
    if (!e.v && !e.h) { clearInterval(d.timer); d.timer = 0; return; }
    if (d.timer) return;
    const t0 = performance.now();
    d.timer = setInterval(function () {
      if (handleDrag !== d) { clearInterval(d.timer); return; }
      g = geo(); e = edgeDirs(d, g.r, g.ch);
      if (!e.v && !e.h) { clearInterval(d.timer); d.timer = 0; return; }
      const n = performance.now() - t0 > 1500 ? 3 : 1; // speeds up when held
      if (e.v) term.scrollLines(e.v * n);
      if (e.h) wrap.scrollLeft += e.h * n * g.cw;
      dragHandle();
    }, 60);
  }
  function onHandleDown(which) {
    return function (e) {
      if (e.touches.length !== 1) return;
      const ends = selEnds();
      const sc = screenNode();
      if (!ends || !sc) return;
      e.preventDefault(); e.stopPropagation();
      stopFling(); setOffset(0);
      clearTimeout(pressTimer); pressTimer = 0; pan = null;
      const t = e.touches[0];
      const r = sc.getBoundingClientRect();
      const cw = r.width / term.cols, ch = r.height / term.rows, vy = term.buffer.active.viewportY;
      const m = which === 's' ? ends.s : ends.e;
      handleDrag = {
        fixed: which === 's' ? ends.e : ends.s,
        dx: t.clientX - (r.left + (m.col + 0.5) * cw), dy: t.clientY - (r.top + (m.row - vy + 0.5) * ch),
        x: t.clientX, y: t.clientY, x0: t.clientX, timer: 0
      };
      // Raw cells from here on: the clean input / message text no longer matches.
      smart = { p: smart ? smart.p : m, kind: '', level: 'custom', text: null };
      reportSelection(); // hides the toolbar while dragging
      magnifyAt(m, which === 'e');
    };
  }
  function onHandleMove(e) {
    if (!handleDrag || e.touches.length !== 1) return;
    e.preventDefault(); e.stopPropagation();
    handleDrag.x = e.touches[0].clientX; handleDrag.y = e.touches[0].clientY;
    dragHandle();
    handleEdgeScroll();
  }
  function onHandleUp(e) {
    if (!handleDrag) return;
    e.preventDefault(); e.stopPropagation();
    clearInterval(handleDrag.timer);
    handleDrag = null;
    endMagnify();
    reportSelection(); // show the toolbar again
  }
  [[hStart, 's'], [hEnd, 'e']].forEach(function (h) {
    h[0].addEventListener('touchstart', onHandleDown(h[1]), { passive: false });
    h[0].addEventListener('touchmove', onHandleMove, { passive: false });
    h[0].addEventListener('touchend', onHandleUp, { passive: false });
    h[0].addEventListener('touchcancel', onHandleUp, { passive: false });
  });

  let pinch = null, pan = null;
  function dist(e) {
    const a = e.touches[0], b = e.touches[1];
    return Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY);
  }
  function centerX(e) { return (e.touches[0].clientX + e.touches[1].clientX) / 2; }
  wrap.addEventListener('touchstart', function (e) {
    if (e.touches.length === 2) {
      pinch = { d: dist(e), fs: fontSize, s: 1, cx0: centerX(e), cx: centerX(e) };
      pan = null;
      e.preventDefault(); e.stopPropagation();
    } else if (e.touches.length === 1) {
      stopFling();
      const t = e.touches[0];
      // Continue from the current sub-line offset so catching a fling doesn't jump.
      pan = { x: t.clientX, y: t.clientY, sl: wrap.scrollLeft, dir: null, lastY: t.clientY, acc: offsetPx, samples: [] };
      wheelPos = touchToCell(t);
      pressPoint = { clientX: t.clientX, clientY: t.clientY };
      clearTimeout(pressTimer);
      pressTimer = setTimeout(beginSelect, LONG_PRESS_MS);
    }
    if (e.touches.length !== 1) { clearTimeout(pressTimer); pressTimer = 0; }
  }, { capture: true, passive: false });

  wrap.addEventListener('touchmove', function (e) {
    if (pinch && e.touches.length === 2) {
      pinch.s = Math.max(0.4, Math.min(3, dist(e) / pinch.d));
      pinch.cx = centerX(e);
      // Only scale visibly when it is really a pinch (not a two-finger swipe).
      el.style.transformOrigin = '0 0';
      el.style.transform = Math.abs(pinch.s - 1) > 0.08 ? 'scale(' + pinch.s + ')' : '';
      e.preventDefault(); e.stopPropagation();
      return;
    }
    if (sel && e.touches.length === 1) {
      extendSelect(e.touches[0]);
      e.preventDefault(); e.stopPropagation();
      return;
    }
    if (pan && e.touches.length === 1) {
      const dx = e.touches[0].clientX - pan.x, dy = e.touches[0].clientY - pan.y;
      if (!pan.dir && (Math.abs(dx) > 10 || Math.abs(dy) > 10)) {
        pan.dir = Math.abs(dx) > Math.abs(dy) ? 'h' : 'v';
        clearTimeout(pressTimer); pressTimer = 0; // it's a scroll, not a long-press
      }
      if (pan.dir === 'h' && fixedCols > 0) {
        wrap.scrollLeft = pan.sl - dx;
        e.preventDefault(); e.stopPropagation();
      } else if (pan.dir === 'v') {
        const y = e.touches[0].clientY;
        const d = pan.lastY - y; // finger up => positive => scroll down (newer)
        pan.lastY = y;
        pan.acc += d;
        const ch = cellHeight();
        const lines = Math.trunc(pan.acc / ch);
        if (lines) { scrollBy(lines); pan.acc -= lines * ch; }
        setOffset(pan.acc);
        if (offsetPx === 0 && pan.acc !== 0 && term.buffer.active.type === 'normal') pan.acc = 0; // hit an end
        const now = performance.now();
        pan.samples.push({ t: now, y: y });
        while (pan.samples.length > 2 && now - pan.samples[0].t > 100) pan.samples.shift();
        e.preventDefault(); e.stopPropagation();
      }
    }
  }, { capture: true, passive: false });

  wrap.addEventListener('touchend', function (e) {
    clearTimeout(pressTimer); pressTimer = 0;
    if (sel && e.touches.length === 0) {
      sel = null; pan = null;
      endMagnify();
      reportSelection(); // drag finished: show the toolbar
      e.preventDefault(); e.stopPropagation();
      return;
    }
    // A plain tap dismisses the selection (and its toolbar).
    if (e.touches.length === 0 && pan && !pan.dir && term.hasSelection()) { smart = null; term.clearSelection(); }
    if (pinch && e.touches.length < 2) {
      el.style.transform = '';
      const p = pinch;
      pinch = null;
      const dx = p.cx - p.cx0;
      if (Math.abs(p.s - 1) <= 0.08 && Math.abs(dx) > 70) {
        // Two-finger horizontal swipe (no pinch): gesture.
        Bridge.onGesture(dx < 0 ? 'swipe-left' : 'swipe-right');
      } else {
        const n = Math.max(8, Math.min(32, Math.round(p.fs * p.s)));
        if (n !== fontSize) { window.setFontSize(n); Bridge.onFontSize(n); }
      }
      e.stopPropagation();
    }
    if (e.touches.length === 0 && pan) {
      // Momentum: velocity over the last ~100 ms of the drag.
      if (pan.dir === 'v') {
        let flung = false;
        if (pan.samples.length >= 2) {
          const a = pan.samples[0], b = pan.samples[pan.samples.length - 1];
          const dt = b.t - a.t;
          if (dt > 0 && performance.now() - b.t < 80) {
            const v = (a.y - b.y) / dt;
            if (Math.abs(v) > 0.3) { startFling(v, pan.acc); flung = true; }
          }
        }
        if (!flung) setOffset(0); // released without a fling: settle on the line grid
        e.stopPropagation();
      }
      pan = null;
    }
  }, { capture: true, passive: false });

  // ---------- output / modes ----------

  let lastModes = '';
  function checkModes() {
    const m = term.modes;
    const k = (m.applicationCursorKeysMode ? '1' : '0') + (m.bracketedPasteMode ? '1' : '0');
    if (k !== lastModes) {
      lastModes = k;
      Bridge.onModes(m.applicationCursorKeysMode, m.bracketedPasteMode);
    }
  }

  let analyzeTimer = 0;
  function afterWrite() {
    checkModes();
    clearTimeout(analyzeTimer);
    analyzeTimer = setTimeout(analyze, 300);
  }

  window.termWrite = function (b64) {
    const bin = atob(b64);
    const u8 = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
    term.write(u8, afterWrite);
  };
  window.getSelectionText = function () {
    if (smart && smart.text != null && term.hasSelection()) return smart.text;
    const t = term.getSelection();
    return smart && smart.level === 'all' ? t.replace(/\s+$/, '') : t;
  };

  // Text of the current input line up to the cursor (soft-wrapped rows joined): used by
  // the autocomplete to see what is being typed.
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
  window.getInputLine = function () { return inputLine().text; };

  // Cursor cell in page (CSS) pixels, or null when the cursor row is scrolled out of view.
  function cursorBox() {
    const sc = screenNode();
    if (!sc || !term.rows) return null;
    const buf = term.buffer.active;
    const row = buf.baseY + buf.cursorY - buf.viewportY;
    if (row < 0 || row >= term.rows) return null;
    const r = sc.getBoundingClientRect();
    const ch = r.height / term.rows, cw = r.width / term.cols;
    const top = r.top + row * ch;
    return { left: r.left + buf.cursorX * cw, top: top, bottom: top + ch, ch: ch };
  }

  function rowText(y) { const l = term.buffer.active.getLine(y); return l ? l.translateToString(true) : ''; }
  function isRule(s) { return /^\s*[─━]{10,}\s*$/.test(s); }
  // Claude Code's slash menu row: "  ❯ /copy      Copy the last…" or "    /config   Open settings".
  const MENU_ROW = /^\s*(?:[❯>›]\s*)?(\/[\w:.\-]+)(?:\s{2,}(.*))?$/;

  // What the autocomplete needs in one call: the input line, whether it sits in Claude Code's
  // input box (a ─── rule right above it), the commands Claude's own "/" menu shows next to the
  // box (newer versions above it, older below), and where the cursor is on screen.
  window.getInputContext = function () {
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
      // Below: skip to the rule closing the box, then read the rows after it.
      let y = inp.y + 1;
      while (y < buf.length && y <= inp.y + 4 && !isRule(rowText(y))) y++;
      if (y < buf.length && isRule(rowText(y))) {
        for (let k = y + 1; k < Math.min(buf.length, y + 30); k++) if (!take(k)) break;
      }
    }
    return JSON.stringify({ line: inp.text, claude: claude, menu: menu, cursor: cursorBox() });
  };

  // ---------- IME composition shown at the cursor ----------
  // The syllable being typed (soft keyboard or the hardware Hangul mode) is drawn over the
  // cursor cell like a native text field does, instead of in a bar that pushed the screen up.
  let imeText = '', imeEl = null;
  function placeIme() {
    if (!imeText) { if (imeEl) imeEl.style.display = 'none'; return; }
    const b = cursorBox();
    if (!imeEl) {
      imeEl = document.createElement('div');
      imeEl.style.cssText = 'position:fixed;z-index:20;pointer-events:none;white-space:pre;' +
        'background:#000;color:#fff;font-family:"D2Coding",monospace;text-decoration:underline;' +
        'text-decoration-color:#80cbc4;text-underline-offset:2px;';
      document.body.appendChild(imeEl);
    }
    if (!b) { imeEl.style.display = 'none'; return; }
    imeEl.textContent = imeText;
    imeEl.style.fontSize = term.options.fontSize + 'px';
    imeEl.style.lineHeight = b.ch + 'px';
    imeEl.style.height = b.ch + 'px';
    imeEl.style.left = b.left + 'px';
    imeEl.style.top = b.top + 'px';
    imeEl.style.display = 'block';
  }
  window.setComposition = function (t) { imeText = t || ''; placeIme(); };
  term.onRender(function () { if (imeText) placeIme(); });
  term.onCursorMove(function () { if (imeText) placeIme(); });
  wrap.addEventListener('scroll', function () { if (imeText) placeIme(); }, { passive: true });

  // ---------- buffer helpers ----------

  // Logical lines (soft-wrapped rows joined) in [from, to) buffer rows.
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

  // ---------- tables / reader / prompt (pure logic in tables.js) ----------

  const findTables = PanoText.findTables;

  /** All tables in the last ~3000 rows, oldest first. */
  window.getTables = function () {
    const buf = term.buffer.active;
    return JSON.stringify(findTables(logicalLines(buf.length - 3000, buf.length)));
  };

  // ---------- reader ----------

  /** mode 'last': from Claude's last response marker (⏺/●) to the end; 'recent': last 400 lines. */
  window.getReaderText = function (mode) {
    const buf = term.buffer.active;
    return PanoText.readerText(logicalLines(buf.length - 3000, buf.length), mode);
  };

  // ---------- scrollback search (without tmux; tmux sessions use tmux's own copy-mode search) ----------
  // Matches are found per logical line (soft-wrapped rows joined) and mapped back to cells,
  // so Korean (two cells per character) lands on the right column. The current match is
  // tracked with a marker, which follows the line when new output trims old scrollback.

  let search = null; // { q, marker, col, deco }

  // Every match in the buffer, oldest first: { row, col, w (cells on the first row) }.
  function searchMatches(q) {
    const buf = term.buffer.active;
    const out = [];
    let rows = [], text = '';
    function flush() {
      if (!rows.length) return;
      const idx = PanoText.findAll(text, q);
      if (idx.length) {
        // String index → cell, one entry per UTF-16 unit (translateToString(false) gives one
        // character per cell and skips the right half of wide characters).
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

  function searchShow(m) {
    if (search.deco) search.deco.dispose();
    if (search.marker) search.marker.dispose();
    const buf = term.buffer.active;
    search.col = m.col;
    search.marker = term.registerMarker(m.row - (buf.baseY + buf.cursorY));
    search.deco = search.marker && term.registerDecoration({
      marker: search.marker, x: m.col, width: Math.max(1, m.w), layer: 'top',
      backgroundColor: '#FFB300', foregroundColor: '#000000'
    });
    stopFling(); setOffset(0);
    // A third of the screen above the match: the lines that led to it stay visible.
    term.scrollToLine(Math.max(0, m.row - Math.floor(term.rows / 3)));
    if (fixedCols > 0) {
      const cw = screenWidth() / term.cols;
      const x = m.col * cw;
      if (x < wrap.scrollLeft || x + m.w * cw > wrap.scrollLeft + wrap.clientWidth) {
        wrap.scrollLeft = Math.max(0, x - wrap.clientWidth * 0.3);
      }
    }
  }

  // dir: 0 = newest match, -1 = older than the current one, +1 = newer. Wraps around.
  function searchGo(dir) {
    const ms = searchMatches(search.q);
    if (!ms.length) {
      if (search.deco) search.deco.dispose();
      if (search.marker) search.marker.dispose();
      search.deco = search.marker = null;
      return JSON.stringify({ n: 0, i: -1 });
    }
    const cur = search.marker && !search.marker.isDisposed && search.marker.line >= 0
      ? { row: search.marker.line, col: search.col } : null;
    let i = ms.length - 1;
    if (cur && dir !== 0) {
      const at = ms.findIndex(function (m) { return m.row === cur.row && m.col === cur.col; });
      if (at >= 0) i = (at + dir + ms.length) % ms.length;
      else if (dir < 0) {
        i = -1;
        for (let k = ms.length - 1; k >= 0; k--) if (before(ms[k], cur)) { i = k; break; }
        if (i < 0) i = ms.length - 1;
      } else {
        i = ms.findIndex(function (m) { return before(cur, m); });
        if (i < 0) i = 0;
      }
    }
    searchShow(ms[i]);
    return JSON.stringify({ n: ms.length, i: i });
  }

  window.searchFind = function (q) {
    window.searchClear(true);
    if (!q) return JSON.stringify({ n: 0, i: -1 });
    search = { q: q, marker: null, col: 0, deco: null };
    return searchGo(0);
  };
  window.searchStep = function (dir) {
    if (!search) return JSON.stringify({ n: 0, i: -1 });
    return searchGo(dir < 0 ? -1 : 1);
  };
  window.searchClear = function (keepPosition) {
    if (search) {
      if (search.deco) search.deco.dispose();
      if (search.marker) search.marker.dispose();
      search = null;
      if (!keepPosition) term.scrollToBottom();
    }
  };

  // ---------- analysis after output: approval prompt + table count ----------

  let lastPrompt = '', lastTables = -1;

  function analyze() {
    const buf = term.buffer.active;
    const bottom = buf.baseY + term.rows;
    const view = logicalLines(bottom - term.rows, bottom);

    // Approval prompt: a question line followed by numbered options.
    const p = PanoText.findPrompt(view);
    const prompt = p ? JSON.stringify(p) : '';
    if (prompt !== lastPrompt) { lastPrompt = prompt; Bridge.onPrompt(prompt); }

    // Tables near the current viewport.
    const top = buf.viewportY;
    const n = findTables(logicalLines(top - 60, top + term.rows)).length;
    if (n !== lastTables) { lastTables = n; Bridge.onTables(n); }
  }

  term.onScroll(function () { clearTimeout(analyzeTimer); analyzeTimer = setTimeout(analyze, 300); });
  term.onResize(function (s) { Bridge.onResize(s.cols, s.rows); });
  term.onData(function (d) { Bridge.onTermData(d); });
  term.onBinary(function (d) { Bridge.onTermBinary(d); });

  new ResizeObserver(function () { doFit(); }).observe(wrap); // runs after layout, before paint
  doFit();
  Bridge.onReady(term.cols, term.rows);

  if (params.get('debug') === '1') {
    window.diag = function () {
      const sc = el.querySelector('.xterm-screen');
      const rowsEl = el.querySelector('.xterm-rows');
      return JSON.stringify({
        renderer: renderer, viewportY: term.buffer.active.viewportY, baseY: term.buffer.active.baseY,
        cols: term.cols, rows: term.rows, win: [innerWidth, innerHeight],
        wrap: [wrap.clientWidth, wrap.clientHeight], screen: sc ? [sc.offsetWidth, sc.offsetHeight] : null,
        canvas: el.querySelectorAll('canvas').length, bufLen: term.buffer.active.length,
        rowsText: rowsEl ? [...rowsEl.children].slice(0, 4).map(function (d) { return d.textContent; }) : null,
        color: rowsEl ? getComputedStyle(rowsEl).color : null, font: document.fonts.check('14px "D2Coding"'),
        css: [getComputedStyle(wrap).position, getComputedStyle(wrap).height, document.body.clientHeight, document.documentElement.clientHeight, el.clientHeight]
      });
    };
    setInterval(function () { console.log('diag ' + window.diag()); }, 500);

    // Scroll benchmark: 120 one-line scroll steps, one per animation frame, through the
    // same scrollBy() the touch handler uses. Reports frame intervals (ms).
    window.benchScroll = function (dir) {
      return new Promise(function (resolve) {
        const times = []; let last = performance.now(); let i = 0;
        function step(now) {
          times.push(now - last); last = now;
          scrollBy(dir);
          if (++i < 120) requestAnimationFrame(step);
          else {
            times.shift();
            times.sort(function (a, b) { return a - b; });
            const avg = times.reduce(function (s, x) { return s + x; }, 0) / times.length;
            resolve({ renderer: renderer, avg: +avg.toFixed(1), p95: +times[Math.floor(times.length * 0.95)].toFixed(1), max: +times[times.length - 1].toFixed(1), janky: times.filter(function (x) { return x > 20; }).length });
          }
        }
        requestAnimationFrame(step);
      });
    };
    const benchTimer = setInterval(function () {
      if (params.get('bench') !== '1') { clearInterval(benchTimer); return; }
      if (term.buffer.active.length < 200) return;
      clearInterval(benchTimer);
      setTimeout(function () {
        window.benchScroll(-1).then(function (a) {
          return window.benchScroll(1).then(function (b) { console.log('bench ' + JSON.stringify({ up: a, down: b })); });
        });
      }, 1500);
    }, 1000);
  }
}
