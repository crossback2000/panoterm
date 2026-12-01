// Tests for the Claude Code selection helpers in app/src/main/assets/term/tables.js.
// Run: node --test app/src/test/js/
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const T = require(path.join(__dirname, '../../main/assets/term/tables.js'));

const lines = (s) => s.replace(/^\n/, '').split('\n');
const RULE = '─'.repeat(60);

// Captured from Claude Code 2.1 in a 60-column tmux pane ("❯" is followed by a no-break space).
const box = [
  '                                     ctrl+g to edit in Vim',
  RULE,
  '❯ 이것은 긴 프롬프트 테스트입니다. 한 줄을 넘어가도록',
  '  충분히 길게 써서 클로드가 어떻게 줄을 나누는지',
  '  확인합니다',
  '  두번째 줄 short',
  RULE,
  '  ⏵⏵ auto mode on (shift+tab to cycle)',
];

test('strWidth counts Hangul as two columns', () => {
  assert.equal(T.strWidth('abc'), 3);
  assert.equal(T.strWidth('한글a'), 5);
});

test('input box: joins Claude’s wraps, keeps real line breaks', () => {
  for (const i of [2, 3, 4, 5]) {
    const r = T.claudeInput(box, i, 60);
    assert.equal(r.start, 2);
    assert.equal(r.end, 5);
    assert.equal(r.text, '이것은 긴 프롬프트 테스트입니다. 한 줄을 넘어가도록 충분히 길게 써서 클로드가 어떻게 줄을 나누는지 확인합니다\n두번째 줄 short');
  }
});

test('input box: not on the rules or outside', () => {
  assert.equal(T.claudeInput(box, 1, 60), null);
  assert.equal(T.claudeInput(box, 6, 60), null);
  assert.equal(T.claudeInput(box, 7, 60), null);
  assert.equal(T.claudeInput(box, 0, 60), null);
});

test('input box: empty prompt is null', () => {
  assert.equal(T.claudeInput([RULE, '❯ ', RULE], 1, 60), null);
});

test('input box: a word longer than the row joins without a space', () => {
  const url = 'https://example.com/' + 'a'.repeat(60);
  const rows = [RULE, '❯ ' + url.slice(0, 56), '  ' + url.slice(56), RULE];
  assert.equal(T.claudeInput(rows, 2, 60).text, url);
});

test('input box: older boxed style', () => {
  const rows = lines(`
╭──────────────────────────────╮
│ > hello there                │
│   second                     │
╰──────────────────────────────╯`);
  assert.deepEqual(T.claudeInput(rows, 1, 32), { start: 1, end: 2, text: 'hello there\nsecond' });
});

test('input box: a permission dialog between rules is not the input box', () => {
  const rows = [RULE, ' Bash command', '   ls', ' ❯ 1. Yes', '   2. No', RULE];
  assert.equal(T.claudeInput(rows, 3, 60), null);
});

const chat = lines(`
❯ 도구 쓰지 말고, 짧은 답을 보여줘
● 주제를 따로 정하지 않으셔서, 짧은 예시로 답할게요.
  OS에서는 약 11Gi로 보이는 게 정상이에요.

  아래 명령으로 볼 수 있어요.

    free -h

● Bash(ls -1)
  ⎿  a.txt
     b.txt
✻ Brewed for 3s
`);

test('block: a reply, marks and indent dropped, code indent kept', () => {
  for (const i of [1, 2, 3, 4, 6]) {
    const r = T.claudeBlock(chat, i);
    assert.equal(r.start, 1);
    assert.equal(r.end, 6);
    assert.equal(r.text, '주제를 따로 정하지 않으셔서, 짧은 예시로 답할게요.\nOS에서는 약 11Gi로 보이는 게 정상이에요.\n\n아래 명령으로 볼 수 있어요.\n\n  free -h');
  }
});

test('block: tool call with ⎿ output', () => {
  const r = T.claudeBlock(chat, 10);
  assert.deepEqual(r, { start: 8, end: 10, text: 'Bash(ls -1)\na.txt\nb.txt' });
});

test('block: earlier prompt', () => {
  assert.deepEqual(T.claudeBlock(chat, 0), { start: 0, end: 0, text: '도구 쓰지 말고, 짧은 답을 보여줘' });
});

test('block: none on a status row or plain shell output', () => {
  assert.equal(T.claudeBlock(chat, 11), null);
  assert.equal(T.claudeBlock(lines('$ ls\nfoo\n  bar'), 2), null);
});
