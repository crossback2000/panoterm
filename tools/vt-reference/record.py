#!/usr/bin/env python3
"""Records what real programs send to a terminal, for the differential test.

Runs a program in a pseudo terminal of the given size, types scripted keys with pauses,
optionally resizes the terminal mid-way (SIGWINCH, as the phone does on rotation or when the
keyboard opens), and stores every byte the program wrote:
    app/src/test/resources/vt/rec/<name>.bin   the output
    app/src/test/resources/vt/rec/<name>.json  { cols, rows, steps: [{file, start, end}, {resize}, …] }

Usage: python3 record.py NAME [NAME ...]   (see SCRIPTS below)
The terminal answers queries the way the reference does, so programs that ask
(cursor position, device attributes, background color) behave as they would in PanoTerm.
"""
import fcntl, json, os, pty, re, select, signal, struct, subprocess, sys, termios, time

HERE = os.path.dirname(os.path.abspath(__file__))
REC = os.path.normpath(os.path.join(HERE, '../../app/src/test/resources/vt/rec'))
WORK = os.environ.get('VT_REC_WORK', '/tmp/vtrec')

KO_TEXT = '\n'.join(
    '%3d  한글 텍스트 줄입니다. 표와 정렬이 맞아야 합니다 — line %d with ASCII │ 漢字 😀' % (i, i) for i in range(1, 120))

# Each script: (cols, rows, command, [actions]). Actions: ('keys', bytes), ('sleep', s), ('resize', cols, rows).
SCRIPTS = {
    'bash-colors': (80, 24, ['bash', '--norc', '-i'], [
        ('sleep', 0.5),
        ('keys', b"PS1='\\[\\e[1;32m\\]user@host\\[\\e[0m\\]:\\[\\e[1;34m\\]~\\[\\e[0m\\]$ '\r"),
        ('keys', b'ls --color=always -la files\r'), ('sleep', 0.5),
        ('keys', b'cat ko.txt | head -40\r'), ('sleep', 0.5),
        ('keys', b"printf '\\e[1mbold\\e[0m \\e[3mitalic\\e[0m \\e[4munder\\e[0m \\e[7minverse\\e[0m \\e[38;5;208m256\\e[0m \\e[38;2;10;200;90mrgb\\e[0m\\n'\r"),
        ('keys', b"printf '\\u250c\\u2500\\u2500\\u252c\\u2500\\u2500\\u2510\\n\\u2502\\uac00\\u2502ab\\u2502\\n\\u2514\\u2500\\u2500\\u2534\\u2500\\u2500\\u2518\\n'\r"),
        ('resize', 50, 20), ('sleep', 0.3),
        ('keys', b'seq 1 60 | paste -sd, -\r'), ('sleep', 0.3),
        ('resize', 80, 24), ('sleep', 0.3),
        ('keys', b'exit\r'), ('sleep', 0.3),
    ]),
    'vim': (80, 24, ['vim', '-u', 'NONE', '-N', '-c', 'syntax on', '-c', 'set number', 'ko.txt'], [
        ('sleep', 1.0),
        ('keys', b'20j'), ('sleep', 0.2), ('keys', b'\x06'), ('sleep', 0.2), ('keys', b'\x02'), ('sleep', 0.2),
        ('keys', 'Oinserted 새 줄 한글\x1b'.encode()), ('sleep', 0.2),
        ('keys', b'/ASCII\r'), ('sleep', 0.2), ('keys', b'n'), ('sleep', 0.2),
        ('keys', b':vsplit\r'), ('sleep', 0.3),
        ('resize', 60, 18), ('sleep', 0.5),
        ('keys', b'\x17l'), ('keys', b'G'), ('sleep', 0.2),
        ('resize', 80, 24), ('sleep', 0.5),
        ('keys', b':qa!\r'), ('sleep', 0.5),
    ]),
    'less': (80, 24, ['less', '-R', 'ko.txt'], [
        ('sleep', 0.5),
        ('keys', b' '), ('sleep', 0.2), ('keys', b' '), ('sleep', 0.2), ('keys', b'b'), ('sleep', 0.2),
        ('keys', b'/line 50\r'), ('sleep', 0.3), ('keys', b'k' * 5), ('sleep', 0.2),
        ('resize', 70, 15), ('sleep', 0.3), ('keys', b'G'), ('sleep', 0.2),
        ('keys', b'q'), ('sleep', 0.3),
    ]),
    'git-log': (80, 24, ['git', '-C', 'repo', '-c', 'color.ui=always', 'log', '--graph', '--decorate', '--all'], [
        ('sleep', 0.8), ('keys', b' '), ('sleep', 0.3), ('keys', b' '), ('sleep', 0.3), ('keys', b'q'), ('sleep', 0.3),
    ]),
    'python': (80, 24, ['python3', '-q'], [
        ('sleep', 0.5),
        ('keys', 'print("안녕하세요 " * 3)\r'.encode()), ('sleep', 0.2),
        ('keys', b'[i * i for i in range(40)]\r'), ('sleep', 0.2),
        ('keys', b'import sys; sys.version\r'), ('sleep', 0.2),
        ('keys', b'x = 1\x01\x05 + 2\r'), ('sleep', 0.2),
        ('keys', b'exit()\r'), ('sleep', 0.3),
    ]),
    'tmux': (80, 24, ['tmux', '-L', 'panoterm-rec', '-f', '/dev/null', 'new-session', '-s', 'rec', 'env', 'PS1=$ ', 'bash', '--norc'], [
        ('sleep', 1.0),
        ('keys', b"tmux set -g mouse on; tmux set -g status-style bg=blue,fg=white; tmux set -g status-right ' host 12:00'; tmux set -g default-command 'env PS1=\"$ \" bash --norc'; clear\r"), ('sleep', 0.5),
        ('keys', b'ls --color=always -la files\r'), ('sleep', 0.5),
        ('keys', b'\x02%'), ('sleep', 0.5),
        ('keys', b'cat ko.txt | head -30\r'), ('sleep', 0.5),
        ('keys', b'\x02"'), ('sleep', 0.5),
        ('keys', b'seq 1 200 | column -c 38\r'), ('sleep', 0.5),
        ('resize', 60, 20), ('sleep', 0.8),
        ('keys', b'\x02c'), ('sleep', 0.5), ('keys', b'echo window two\r'), ('sleep', 0.3),
        ('keys', b'\x02['), ('sleep', 0.3), ('keys', b'\x1b[5~'), ('sleep', 0.3), ('keys', b'q'), ('sleep', 0.3),
        ('resize', 80, 24), ('sleep', 0.8),
        ('keys', b'\x02&'), ('sleep', 0.3), ('keys', b'y'), ('sleep', 0.3),
        ('keys', b'\x02:kill-session\r'), ('sleep', 0.8),
    ]),
    'claude': (80, 30, ['claude'], [
        ('sleep', 6.0),
        ('keys', b'\x1b[B'), ('sleep', 1.0), ('keys', b'\r'), ('sleep', 5.0),  # trust dialog: "Yes, I trust this folder" (second)
        ('keys', '한국어로 짧게 인사하고, 3행 2열 마크다운 표를 하나 보여줘. 도구는 쓰지 마.'.encode()), ('sleep', 1.0),
        ('keys', b'\r'), ('sleep', 25.0),
        ('resize', 60, 24), ('sleep', 2.0),
        ('keys', b'/'), ('sleep', 1.5), ('keys', b'\x7f'), ('sleep', 0.5),
        ('resize', 80, 30), ('sleep', 2.0),
        ('keys', b'/exit\r'), ('sleep', 3.0),
    ]),
}


class Responder:
    """Answers terminal queries like PanoTerm (xterm.js) does, so programs don't wait for them."""
    def __init__(self, fd):
        self.fd = fd
        self.buf = b''
        self.cols = 80
        self.rows = 24

    def feed(self, data):
        self.buf = (self.buf + data)[-64:]
        replies = []
        for m in re.finditer(rb'\x1b\[(\??)(\d*)(;?\d*)([cn])|\x1b\](1[01]);\?(\x07|\x1b\\)|\x1b\[\?(\d+)\$p', data):
            g = m.groups()
            if g[3] == b'c':
                replies.append(b'\x1b[?1;2c' if g[0] == b'' and g[1] in (b'', b'0') else b'')
            elif g[3] == b'n' and g[1] == b'6':
                replies.append(b'\x1b[%d;%dR' % (self.rows, 1))  # approximate
            elif g[3] == b'n' and g[1] == b'5':
                replies.append(b'\x1b[0n')
            elif g[4]:
                replies.append(b'\x1b]' + g[4] + (b';rgb:ffff/ffff/ffff' if g[4] == b'10' else b';rgb:0000/0000/0000') + b'\x1b\\')
            elif g[6]:
                replies.append(b'\x1b[?' + g[6] + b';2$y')
        for r in replies:
            if r:
                os.write(self.fd, r)


def prepare_fixtures():
    """A neutral directory listing and git history (nothing from the machine recording)."""
    files = os.path.join(WORK, 'files')
    if not os.path.isdir(files):
        os.makedirs(os.path.join(files, 'src'))
        os.makedirs(os.path.join(files, '문서'))
        for n in ['README.md', 'build.sh', '한글파일.txt', 'archive.tar.gz', 'image.png']:
            with open(os.path.join(files, n), 'w') as f:
                f.write('x\n')
        os.chmod(os.path.join(files, 'build.sh'), 0o755)
        os.symlink('README.md', os.path.join(files, 'link'))
    repo = os.path.join(WORK, 'repo')
    if not os.path.isdir(repo):
        env = dict(os.environ, GIT_AUTHOR_NAME='Test User', GIT_AUTHOR_EMAIL='test@example.com',
                   GIT_COMMITTER_NAME='Test User', GIT_COMMITTER_EMAIL='test@example.com',
                   GIT_AUTHOR_DATE='2026-01-01T12:00:00Z', GIT_COMMITTER_DATE='2026-01-01T12:00:00Z')
        g = lambda *a: subprocess.run(['git', '-C', repo] + list(a), env=env, check=True, capture_output=True)
        os.makedirs(repo)
        g('init', '-q', '-b', 'main')
        for i in range(12):
            with open(os.path.join(repo, 'f%d.txt' % i), 'w') as f:
                f.write('%d\n' % i)
            g('add', '.')
            g('commit', '-q', '-m', '커밋 %d: 기능 추가 및 버그 수정 feature %d' % (i, i))
            if i == 5:
                g('checkout', '-q', '-b', 'topic')
            if i == 8:
                g('checkout', '-q', 'main')
        g('merge', '-q', '--no-ff', '-m', 'Merge branch topic', 'topic')
        g('tag', 'v1.0.0')


SENSITIVE = [rb'[A-Za-z0-9._%+-]+@(?!example\.com)[A-Za-z0-9.-]+\.[a-z]{2,}', rb'/home/\w+', rb'/Users/\w+']


def sanitize(out):
    """Masks what must not end up in a public repository, keeping every byte count the same."""
    host = os.uname().nodename.encode()
    user = os.environ.get('USER', 'nobody').encode()
    for word in [host, user] + [w.encode() for w in os.environ.get('VT_REC_MASK', '').split(',') if w]:
        if len(word) >= 3:
            out = out.replace(word, b'x' * len(word))
    out = re.sub(rb'Claude (Pro|Max|Team|Enterprise)', lambda m: b'Claude ' + b'*' * (len(m.group(0)) - 7), out)
    out = re.sub(rb'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}', lambda m: b'0' * len(m.group(0)), out)
    for pat in SENSITIVE:
        m = re.search(pat, out)
        if m:
            raise SystemExit('refusing to save: %r found in the recording' % m.group(0))
    return bytes(out)


def set_size(fd, cols, rows):
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack('HHHH', rows, cols, 0, 0))


def record(name):
    cols, rows, cmd, actions = SCRIPTS[name]
    os.makedirs(WORK, exist_ok=True)
    with open(os.path.join(WORK, 'ko.txt'), 'w') as f:
        f.write(KO_TEXT + '\n')
    prepare_fixtures()
    if cmd[0] == 'tmux':
        subprocess.run(['tmux', '-L', 'panoterm-rec', 'kill-server'], capture_output=True)
    pid, fd = pty.fork()
    if pid == 0:
        os.chdir(WORK)
        env = dict(os.environ, TERM='xterm-256color', COLORTERM='truecolor', LANG='C.UTF-8', LC_ALL='C.UTF-8',
                   COLUMNS=str(cols), LINES=str(rows), HISTFILE='/dev/null')
        env.pop('TMUX', None)
        for k in list(env):
            if k.startswith('CLAUDE_CODE') or k.startswith('CLAUDECODE'):
                env.pop(k)
        os.execvpe(cmd[0], cmd, env)
    set_size(fd, cols, rows)
    os.kill(pid, signal.SIGWINCH)
    resp = Responder(fd)
    resp.cols, resp.rows = cols, rows
    out = bytearray()
    steps = []
    seg_start = 0

    def pump(seconds):
        end = time.time() + seconds
        while True:
            t = end - time.time()
            if t <= 0:
                return True
            r, _, _ = select.select([fd], [], [], t)
            if fd in r:
                try:
                    data = os.read(fd, 65536)
                except OSError:
                    return False
                if not data:
                    return False
                out.extend(data)
                resp.feed(data)

    alive = pump(0.3)
    for a in actions:
        if not alive:
            break
        if a[0] == 'keys':
            os.write(fd, a[1])
            alive = pump(0.15)
        elif a[0] == 'sleep':
            alive = pump(a[1])
        elif a[0] == 'resize':
            steps.append({'file': 'rec/%s.bin' % name, 'start': seg_start, 'end': len(out)})
            seg_start = len(out)
            steps.append({'resize': [a[1], a[2]]})
            resp.cols, resp.rows = a[1], a[2]
            set_size(fd, a[1], a[2])
            os.kill(pid, signal.SIGWINCH)
            alive = pump(0.2)
    pump(0.5)
    if cmd[0] == 'tmux':
        subprocess.run(['tmux', '-L', 'panoterm-rec', 'kill-server'], capture_output=True)
    try:
        os.kill(pid, signal.SIGKILL)
    except ProcessLookupError:
        pass
    try:
        os.waitpid(pid, 0)
    except ChildProcessError:
        pass
    steps.append({'file': 'rec/%s.bin' % name, 'start': seg_start, 'end': len(out)})
    steps.append({'check': True})
    os.makedirs(REC, exist_ok=True)
    out = sanitize(bytes(out))
    with open(os.path.join(REC, name + '.bin'), 'wb') as f:
        f.write(out)
    with open(os.path.join(REC, name + '.json'), 'w') as f:
        json.dump({'cols': cols, 'rows': rows, 'scrollback': 10000, 'steps': steps}, f, indent=1)
    print('%s: %d bytes, %d resizes' % (name, len(out), sum(1 for s in steps if 'resize' in s)))


if __name__ == '__main__':
    for n in sys.argv[1:] or [k for k in SCRIPTS if k != 'claude']:
        record(n)
