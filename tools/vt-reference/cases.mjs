// Hand-written terminal cases: every sequence family the emulator implements, the edge cases of
// wide characters / wrapping / reflow, and what PanoTerm's users actually run (Claude Code, tmux,
// vim, less, htop-like full-screen apps). Expected states come from xterm.js (run-cases.mjs).
const E = '\x1b';
const CSI = E + '[';
const OSC = E + ']';
const ST = E + '\\';
const BEL = '\x07';
const lorem = 'The quick brown fox jumps over the lazy dog. ';
const ko = '한글은 두 칸을 차지합니다. 표가 맞아야 합니다. ';
const rep = (s, n) => s.repeat(n);
const lines = (n, f) => Array.from({ length: n }, (_, i) => f(i)).join('\r\n');

const c = (name, steps, cols = 40, rows = 10, scrollback = 1000) => ({ name, cols, rows, scrollback, steps: steps.map((s) => (typeof s === 'string' ? { w: s } : s)) });

const basic = [
  c('plain-text', ['hello world', '\r\nsecond line']),
  c('lf-only', ['a\nb\nc']),
  c('cr-overwrite', ['abcdef\rXY']),
  c('wrap-exact', [rep('x', 40), 'y']),
  c('wrap-long', [rep(lorem, 6)]),
  c('wrap-pending-then-cr', [rep('x', 40), '\r', 'Z']),
  c('wrap-pending-then-lf', [rep('x', 40), '\n', 'Z']),
  c('scroll-many', [lines(50, (i) => 'line ' + i)]),
  c('scrollback-overflow', [lines(80, (i) => 'row ' + i)], 30, 8, 20),
  c('tabs', ['a\tb\tc\td\te\tf', '\r\n\t\t\t\t\t\t\tX']),
  c('tab-stops-set-clear', [CSI + '3g', 'xx', E + 'H', '\r\tA', CSI + '0g', '\r\tB', '\r\n', CSI + '3g', '\tC']),
  c('cht-cbt', ['\r', CSI + '3I', 'A', CSI + '2Z', 'B']),
  c('backspace', ['abcdef\b\b\bX', '\r\n\b\bstart']),
  c('bell-and-controls', ['a\x07b\x00c\x7fd\x05e']),
  c('so-si-graphics', [E + ')0', 'lqk\x0elqk\x0flqk']),
  c('dec-graphics', [E + '(0', 'lqqqqk\r\nx    x\r\nmqqqqj', E + '(B', ' done']),
  c('charset-uk-and-reset', [E + '(A', '#price', E + '%G', '#x', E + '(0', 'q', E + '(B', 'q']),
  c('charset-save-restore', [E + '(0', E + '7', E + '(B', 'q', E + '8', 'q']),
  c('cursor-moves', ['0123456789', CSI + '5D', 'A', CSI + '2C', 'B', CSI + '3A', 'C', CSI + '2B', 'D', CSI + '10G', 'E', CSI + '3;5H', 'F', CSI + '7d', 'G', CSI + '4`', 'H', CSI + '2a', 'I', CSI + '1e', 'J', CSI + 'H', 'K']),
  c('cursor-clamp', [CSI + '999;999H', 'X', CSI + '999A', 'Y', CSI + '999D', 'Z', CSI + '0;0H', 'W']),
  c('cnl-cpl', ['abc', CSI + '2E', 'next', CSI + '1F', 'prev']),
  c('ed-variants', [lines(10, (i) => rep(String(i), 40)), CSI + '5;20H', CSI + '0J', CSI + '3;10H', CSI + '1J', CSI + '1;1H', 'z']),
  c('ed2-ed3', [lines(30, (i) => 'line ' + i), CSI + '2J', 'after', CSI + '3J']),
  c('el-variants', [lines(3, () => rep('#', 40)), CSI + '1;10H', CSI + '0K', CSI + '2;10H', CSI + '1K', CSI + '3;10H', CSI + '2K']),
  c('il-dl', [lines(10, (i) => 'L' + i), CSI + '3;1H', CSI + '2L', CSI + '7;1H', CSI + '3M']),
  c('ich-dch-ech', ['abcdefghijklmnop', CSI + '1;5H', CSI + '3@', CSI + '1;10H', CSI + '2P', CSI + '1;2H', CSI + '4X']),
  c('su-sd', [lines(10, (i) => 'S' + i), CSI + '3S', CSI + '2T']),
  c('scroll-region', [lines(10, (i) => 'R' + i), CSI + '3;7r', CSI + '7;1H', '\n\n\nnew', CSI + '3;1H', E + 'M', E + 'M', 'rev', CSI + 'r', CSI + '10;1H', '\nend']),
  c('scroll-region-su-sd', [lines(10, (i) => 'Q' + i), CSI + '2;8r', CSI + '2S', CSI + '1T', CSI + '5;1H', CSI + '2L', CSI + '2M']),
  c('origin-mode', [CSI + '3;8r', CSI + '?6h', CSI + '1;1H', 'O', CSI + '99;1H', 'B', CSI + '?6l', CSI + '1;1H', 'T']),
  c('autowrap-off', [CSI + '?7l', rep('a', 50), CSI + '?7h', '\r\n', rep('b', 50)]),
  c('insert-mode', ['abcdef', CSI + '1;3H', CSI + '4h', 'XYZ', CSI + '4l', 'w']),
  c('lnm-convert-eol', [CSI + '20h', 'abc\ndef', CSI + '20l', '\nghi']),
  c('rep', ['ab', CSI + '5b', '\r\n한', CSI + '3b', '\r\n', CSI + '4b']),
  c('decaln', [E + '#8']),
  c('save-restore-cursor', ['ab', E + '7', CSI + '5;5H', 'x', E + '8', 'c', CSI + 's', CSI + '9;9H', CSI + 'u', 'd']),
  c('decstr', [CSI + '1;31m', CSI + '3;5r', CSI + '?6h', CSI + '!p', 'after', CSI + '10;1H', '\n\nend']),
  c('ris', [lines(15, (i) => 'x' + i), CSI + '1;32m', E + 'c', 'fresh']),
  c('reverse-wrap', [CSI + '?45h', rep('w', 45), '\b\b\b\b\b\b\b', 'R']),
  c('protected', ['aaaaaaaaaa', CSI + '1"q', 'PPP', CSI + '0"q', 'bbb', CSI + '1;1H', CSI + '?2K', CSI + '2;1H', 'cc', CSI + '?0J']),
  c('scroll-left-right-cols', [lines(10, (i) => '0123456789abcdef' + i), CSI + '2;5r', CSI + '3;1H', CSI + '2 @', CSI + '1 A', CSI + "3;4H", CSI + "2'}", CSI + "1'~"]),
  c('c1-controls', ['a\u0084b\u0085c\u0088\td']),
  c('esc-d-e', ['a', E + 'D', 'b', E + 'E', 'c']),
];

const widechars = [
  c('korean', [ko, '\r\n', rep('가', 25)]),
  c('korean-wrap-boundary', [rep('x', 39), '가나', '\r\n', rep('y', 38), '다라']),
  c('korean-overwrite-half', ['가나다', CSI + '1;2H', 'X', CSI + '1;5H', 'Y']),
  c('korean-erase-half', ['가나다라', CSI + '1;2H', CSI + 'K', '\r\n가나다라', CSI + '2;3H', CSI + '1K']),
  c('korean-ich-dch', ['가나다라마', CSI + '1;2H', CSI + '1@', '\r\n가나다라마', CSI + '2;3H', CSI + '1P']),
  c('emoji', ['😀 smile 🎉 party 👍🏽 thumbs 🇰🇷 flag', '\r\n', rep('😀', 22)]),
  c('combining', ['é ä ñ x⃝', '\r\n가́ ', '́ lone']),
  c('zwj', ['👨‍👩‍👧 family 🏳️‍🌈']),
  c('variation-selectors', ['❤️ ❤ ☺️ ✔︎']),
  c('cjk-mixed', ['漢字かなカナ全角ＡＢＣ半角ｱｲｳ']),
  c('wide-at-last-col-nowrap', [CSI + '?7l', rep('a', 39), '가', 'b']),
  c('wide-insert-mode', ['abcdef가나', CSI + '1;2H', CSI + '4h', '다', CSI + '4l']),
  c('box-drawing', ['┌──┬──┐\r\n│가│ab│\r\n├──┼──┤\r\n╭─╮ ╔═╗ ┏━┓\r\n╰─╯ ╚═╝ ┗━┛ ░▒▓█▀▄']),
  c('invalid-utf8', [{ b: Buffer.from([0x61, 0xff, 0x62, 0xc3, 0x28, 0x63, 0xe2, 0x82, 0x64, 0xf0, 0x9f, 0x98, 0x65, 0xed, 0xa0, 0x80, 0x66, 0xef, 0xbb, 0xbf, 0x67, 0xc0, 0xaf, 0x68]).toString('base64') }]),
  c('utf8-split-writes', [{ b: Buffer.from([0xea]).toString('base64') }, { b: Buffer.from([0xb0, 0x80, 0xf0, 0x9f]).toString('base64') }, { b: Buffer.from([0x98]).toString('base64') }, { b: Buffer.from([0x80, 0x41]).toString('base64') }]),
  c('utf8-split-quirk', [{ b: Buffer.from([0xe2, 0x80]).toString('base64') }, { b: Buffer.from([0x94, 0x42]).toString('base64') }]),
];

const sgr = [
  c('sgr-basic', [CSI + '1mbold' + CSI + '0m ' + CSI + '2mdim' + CSI + '22m ' + CSI + '3mital' + CSI + '23m ' + CSI + '4mund' + CSI + '24m ' + CSI + '5mblink' + CSI + '25m ' + CSI + '7minv' + CSI + '27m ' + CSI + '8mhid' + CSI + '28m ' + CSI + '9mstrike' + CSI + '29m ' + CSI + '53mover' + CSI + '55m']),
  c('sgr-colors-16', [Array.from({ length: 8 }, (_, i) => `${CSI}${30 + i}m${i}${CSI}${40 + i}m${i}${CSI}${90 + i}m${i}${CSI}${100 + i}m${i}`).join('') + CSI + '39;49mdef']),
  c('sgr-256', [Array.from({ length: 16 }, (_, i) => `${CSI}38;5;${i * 16}m${CSI}48;5;${255 - i}mx`).join('') + CSI + 'm']),
  c('sgr-rgb-semicolon', [CSI + '38;2;255;128;0morange' + CSI + '48;2;0;0;128mnavy' + CSI + 'm']),
  c('sgr-rgb-colon', [CSI + '38:2::255:128:0ma' + CSI + '38:2:255:128:0mb' + CSI + '48:5:200mc' + CSI + '58:2::1:2:3m' + CSI + '4:3md' + CSI + 'm']),
  c('sgr-underline-styles', [[0, 1, 2, 3, 4, 5, 6].map((s) => `${CSI}4:${s}mU${s}`).join(' ') + CSI + '21mdbl' + CSI + '59mnocolor' + CSI + 'm']),
  c('sgr-malformed', [CSI + '38;5mx' + CSI + '38;2;1mY' + CSI + '48;2;1;2mZ' + CSI + ';;1;;mW' + CSI + '999;-1mV' + CSI + '38;5;300mU' + CSI + 'm']),
  c('sgr-many-params', [CSI + Array.from({ length: 40 }, (_, i) => (i % 2 ? 1 : 31)).join(';') + 'mmany' + CSI + 'm']),
  c('sgr-erase-colors', [CSI + '44m', CSI + '2J', CSI + 'K', 'x', CSI + '3;1H', CSI + 'L', CSI + '5S', CSI + 'm']),
  c('sgr-bce-scroll', [CSI + '41m', lines(15, (i) => 'r' + i), CSI + 'm']),
];

const modes = [
  c('alt-screen-1049', ['normal text', CSI + '?1049h', 'alt text', CSI + '5;5Halt2', CSI + '?1049l', ' back']),
  c('alt-screen-47-1047', ['n1', CSI + '?47h', 'a1', CSI + '?47l', CSI + '?1047h', 'a2', CSI + '?1047l', 'n2']),
  c('alt-screen-1048', ['ab', CSI + '?1048h', CSI + '5;5H', 'x', CSI + '?1048l', 'c']),
  c('alt-scroll-no-scrollback', [CSI + '?1049h', lines(30, (i) => 'alt' + i), CSI + '?1049l']),
  c('modes-set-reset', [CSI + '?1h' + CSI + '?2004h' + CSI + '?1000h' + CSI + '?1006h' + CSI + '?25l' + CSI + '?2026h' + CSI + '?1004h' + E + '=' + CSI + '?12l' + CSI + ' 5q']),
  c('modes-mouse-variants', [CSI + '?9h', { check: true }, CSI + '?1002h', { check: true }, CSI + '?1003h' + CSI + '?1016h', { check: true }, CSI + '?1003l' + CSI + '?1006l']),
  c('decscusr', [CSI + ' 0q', { check: true }, CSI + ' 3q', { check: true }, CSI + ' 6q', { check: true }, CSI + ' q']),
  c('replies-da-dsr', [CSI + 'c' + CSI + '0c' + CSI + '1c' + CSI + '>c' + CSI + '>0c' + CSI + '5n' + CSI + '6n' + CSI + '?6n' + CSI + '3;7H' + CSI + '6n' + CSI + '?15n']),
  c('replies-decrqm', [[1, 3, 6, 7, 8, 9, 12, 25, 45, 66, 67, 1000, 1002, 1003, 1004, 1005, 1006, 1015, 1016, 1048, 47, 1047, 1049, 2004, 2026, 9999].map((m) => `${CSI}?${m}$p`).join('') + [2, 4, 12, 20, 99].map((m) => `${CSI}${m}$p`).join('')]),
  c('replies-decrqss', [E + 'P$q"q' + ST + E + 'P$q"p' + ST + E + 'P$qr' + ST + E + 'P$qm' + ST + E + 'P$q q' + ST + E + 'P$qzz' + ST + CSI + '3;8r' + E + 'P$qr' + ST]),
  c('replies-osc-colors', [OSC + '10;?' + BEL + OSC + '11;?' + ST + OSC + '12;?' + BEL + OSC + '4;1;?;200;?' + BEL + OSC + '10;?;?;?' + BEL]),
  c('osc-color-set-restore', [OSC + '11;#123456' + BEL + OSC + '11;?' + BEL + OSC + '4;3;rgb:ff/80/00' + BEL + OSC + '4;3;?' + BEL + OSC + '104;3' + BEL + OSC + '4;3;?' + BEL + OSC + '111' + BEL + OSC + '11;?' + BEL + OSC + '10;rgb:f/0/0' + BEL + OSC + '10;?' + BEL + OSC + '4;5;#abc;6;rgb:1111/2222/3333' + BEL + OSC + '104' + BEL]),
  c('osc-title', [OSC + '0;first title' + BEL, OSC + '2;second' + ST, OSC + '1;icon' + BEL, 'text']),
  c('osc-8-links', [OSC + '8;;https://example.com' + BEL + 'link' + OSC + '8;;' + BEL + ' plain ' + OSC + '8;id=a;https://a.example' + ST + 'A1' + OSC + '8;;' + ST + ' ' + OSC + '8;id=a;https://a.example' + ST + 'A2' + OSC + '8;;' + ST]),
  c('osc-unknown-and-broken', [OSC + '777;notify;x' + BEL + 'a' + OSC + 'x1;bad' + BEL + 'b' + OSC + '52;c;aGVsbG8=' + BEL + 'c' + OSC + '0;title\x18after']),
  c('osc-split-writes', [OSC + '2;sp', 'lit ti', 'tle' + BEL + 'done']),
  c('dcs-and-apc-ignored', [E + 'Pq#0;2;0;0;0#1!10~' + ST + 'a' + E + '_apc stuff' + ST + 'b' + E + '^pm' + ST + 'c' + E + 'Xsos' + ST + 'd']),
  c('csi-garbage', [CSI + '?1;2;3x' + CSI + '>4;2m' + CSI + '=1c' + CSI + '1;2;3;4;5;6;7;8;9;10;11;12;13;14;15;16;17;18;19;20;21;22;23;24;25;26;27;28;29;30;31;32;33;34;35H' + 'x' + CSI + '99999999999999999C' + 'y' + CSI + '1:2:3H' + 'z' + CSI + '?<1h' + 'w']),
  c('esc-garbage', [E + 'Z' + E + '!x' + E + ' F' + E + '#3' + E + '(%5' + 'abc' + E]),
  c('cancel-sequences', [CSI + '1;3\x18H' + 'a' + CSI + '2\x1aJ' + 'b' + E + '[3' + E + '[Hc']),
  c('controls-inside-csi', [CSI + '2\rC' + 'x' + CSI + '1\n;5H' + 'y']),
  c('sync-output', [CSI + '?2026h', 'frame', CSI + '?2026l']),
];

const scrolling = [
  c('user-scroll-then-output', [lines(40, (i) => 'o' + i), { scroll: -10 }, { check: true }, '\r\nmore\r\nmore', { check: true }, { scroll: 100 }]),
  c('user-scroll-trimmed', [lines(40, (i) => 'o' + i), { scroll: -5 }, lines(40, (i) => '\r\nn' + i)], 30, 8, 20),
  c('scroll-up-at-top', [lines(5, (i) => 's' + i), { scroll: -3 }, { scroll: 2 }]),
];

const resize = [
  c('resize-narrower-reflow', [rep(lorem, 4), '\r\n', 'short line', '\r\n', rep('가나다라', 12), { resize: [25, 10] }]),
  c('resize-wider-reflow', [{ resize: [20, 10] }, rep(lorem, 3), '\r\n', rep('가나다', 10), '\r\nend', { resize: [50, 10] }]),
  c('resize-narrow-then-back', [rep(lorem, 3), '\r\n한글 ' + rep('가', 30), '\r\n$ ', { resize: [17, 10] }, { check: true }, { resize: [40, 10] }]),
  c('resize-wide-char-boundary', [rep('a', 19) + rep('가', 15), { resize: [20, 10] }, { check: true }, { resize: [21, 10] }, { check: true }, { resize: [40, 10] }]),
  c('resize-rows-shrink-grow', [lines(8, (i) => 'r' + i), { resize: [40, 5] }, { check: true }, { resize: [40, 12] }, { check: true }, { resize: [40, 10] }]),
  c('resize-with-scrollback', [lines(40, (i) => 'long line number ' + i + ' ' + rep('-', i)), { resize: [20, 6] }, { check: true }, { resize: [60, 15] }]),
  c('resize-cursor-in-wrapped', [rep('z', 100), { resize: [30, 10] }, 'X', { resize: [55, 10] }, 'Y']),
  c('resize-alt-screen', [CSI + '?1049h', lines(10, (i) => 'alt line ' + i), { resize: [20, 6] }, { check: true }, { resize: [60, 12] }, { check: true }, CSI + '?1049l']),
  c('resize-scroll-region-reset', [CSI + '2;5r', { resize: [40, 8] }, lines(10, (i) => 'q' + i)]),
  c('resize-tiny', [rep(lorem, 2), { resize: [2, 1] }, { check: true }, 'x', { resize: [40, 10] }]),
  c('resize-saved-cursor', [lines(9, (i) => 's' + i), E + '7', { resize: [40, 4] }, E + '8', 'R']),
  c('resize-scrollback-limit', [lines(60, (i) => rep('w', 35) + i)], 40, 10, 30),
  c('resize-scrollback-limit-2', [lines(60, (i) => rep('w', 35) + i), { resize: [15, 10] }, { check: true }, { resize: [80, 10] }], 40, 10, 30),
];

// What PanoTerm users run: approximations of the output shapes of these programs.
const claudeBox = (w, text) => '╭' + rep('─', w - 2) + '╮\r\n│ > ' + text + rep(' ', w - 5 - text.length) + '│\r\n╰' + rep('─', w - 2) + '╯';
const apps = [
  c('claude-like-ui', [
    CSI + '?2004h' + CSI + '?1004h' + CSI + '?2026h',
    '● 안녕하세요! 무엇을 도와드릴까요?\r\n\r\n',
    '● Bash(ls -la)\r\n  ⎿  total 8\r\n     drwxr-xr-x  2 user user 4096 .\r\n\r\n',
    CSI + '38;2;136;136;136m' + rep('─', 40) + CSI + 'm\r\n',
    CSI + '38;2;255;255;255m❯ ' + CSI + 'm' + CSI + '2mTry "edit <filepath> to..."' + CSI + 'm\r\n',
    rep('─', 40) + '\r\n  ? for shortcuts',
    CSI + '?2026l',
    CSI + '?2026h' + CSI + '3A' + CSI + '2K' + '❯ 새 질문' + CSI + '?2026l',
  ], 40, 14),
  c('claude-like-redraw', [
    lines(5, (i) => '● message ' + i + ' ' + rep('텍스트 ', i)),
    '\r\n' + claudeBox(40, 'hello'),
    CSI + '3A\r' + CSI + 'J' + claudeBox(40, 'hello world'),
    CSI + '3A\r' + CSI + 'J' + claudeBox(40, '한글 입력'),
  ], 40, 12),
  c('tmux-like', [
    CSI + '?1049h' + CSI + 'H' + CSI + '2J' + CSI + '1;23r' + CSI + '?1000h' + CSI + '?1006h',
    lines(23, (i) => 'pane ' + i),
    CSI + '24;1H' + CSI + '42m' + CSI + '30m[0] 0:bash* 1:vim-' + rep(' ', 30) + CSI + 'm',
    CSI + '23;1H\r\n' + 'scrolled within region',
    CSI + 'r' + CSI + '?1000l' + CSI + '?1006l' + CSI + '?1049l',
  ], 60, 24),
  c('vim-like', [
    CSI + '?1049h' + CSI + '?1h' + E + '=' + CSI + 'H' + CSI + '2J',
    lines(9, (i) => (i < 5 ? 'code line ' + i : '~')),
    CSI + '10;1H' + CSI + '7m"file.txt" 5L, 60B' + CSI + 'm',
    CSI + '2;1H' + CSI + 'L' + 'inserted',
    CSI + '5;1H' + CSI + 'M',
    CSI + '?1l' + E + '>' + CSI + '?1049l',
  ]),
  c('less-like', [CSI + '?1049h' + CSI + 'H' + lines(9, (i) => 'page ' + i) + CSI + '10;1H:' + CSI + 'K', CSI + 'H' + E + 'M' + 'top line', CSI + '?1049l']),
  c('htop-like', [CSI + '?1049h' + CSI + 'H' + CSI + '2J', CSI + '1;1H  CPU[' + CSI + '32m||||||' + CSI + '31m||' + CSI + 'm' + rep(' ', 20) + '30.0%]', CSI + '3;1H' + CSI + '30;42m  PID USER  CMD' + rep(' ', 26) + CSI + 'm', lines(6, (i) => `${CSI}${4 + i};1H ${1000 + i} root  proc${i}`), CSI + '1;1H' + CSI + '2K  CPU[|||]', CSI + '?1049l']),
  c('progress-bar', [Array.from({ length: 20 }, (_, i) => '\r[' + rep('#', i) + rep('.', 19 - i) + '] ' + i * 5 + '%').join(''), '\r\ndone']),
  c('git-log-graph', [lines(12, (i) => `${CSI}33m* ${(0xabc000 + i).toString(16)}${CSI}m ${CSI}1;32m(HEAD)${CSI}m commit message ${i} ${rep('설명', i % 4)}`)]),
  c('ls-color', [CSI + '0m' + CSI + '01;34mdir' + CSI + '0m  ' + CSI + '01;32mexec' + CSI + '0m  ' + CSI + '01;36mlink' + CSI + '0m  file.txt  ' + CSI + '30;42mstickydir' + CSI + '0m']),
  c('markdown-table', ['| 이름 | 값 |\r\n|------|----|\r\n| a    | 1  |\r\n| 가나 | 22 |']),
  c('python-repl', ['>>> print("hi")\r\nhi\r\n>>> ' + CSI + 'K', 'x = 1', '\b\b\b\b\b' + CSI + 'K' + 'y = 2']),
  c('shell-prompt-redraw', ['user@host:~$ ', 'ls -la', '\r' + CSI + 'K' + 'user@host:~$ ' + 'git status', '\r\n' + CSI + '32mOn branch main' + CSI + 'm']),
];

export const SUITES = { basic, widechars, sgr, modes, scrolling, resize, apps };
