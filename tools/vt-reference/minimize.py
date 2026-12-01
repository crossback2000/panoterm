#!/usr/bin/env python3
"""Shrinks a case where the native emulator and xterm.js disagree to a minimal input.

Usage: python3 minimize.py CASE.json [CASE2.json ...]
Needs the app's compiled main + unit test classes (./gradlew compileDebugUnitTestKotlin).
Prints the minimal steps (bytes shown as Python literals) and the first differing field.
Candidates are evaluated in batches: one JVM and one node process per round.
"""
import base64, glob, json, os, shutil, subprocess, sys, tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '../..'))
GRADLE = os.path.expanduser('~/.gradle/caches/modules-2/files-2.1')


def classpath():
    cp = [os.path.join(ROOT, 'app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'),
          os.path.join(ROOT, 'app/build/intermediates/built_in_kotlinc/debugUnitTest/compileDebugUnitTestKotlin/classes')]
    stdlib = sorted(glob.glob(GRADLE + '/org.jetbrains.kotlin/kotlin-stdlib/2.*/*/kotlin-stdlib-2.*[0-9].jar'))
    cp.append(stdlib[-1])
    cp += glob.glob(GRADLE + '/org.json/json/20250517/*/json-20250517.jar')
    return ':'.join(cp)


CP = classpath()


def evaluate(cases):
    """cases: list of case dicts → list of (xterm_dump, native_dump) strings."""
    d = tempfile.mkdtemp()
    try:
        for i, c in enumerate(cases):
            with open(os.path.join(d, '%05d.json' % i), 'w') as f:
                json.dump(c, f)
        nat = subprocess.run(['java', '-cp', CP, 'dev.panoterm.term.vt.VtTraceKt', '--dir', d], capture_output=True, text=True).stdout
        ref = subprocess.run(['node', os.path.join(HERE, 'trace.mjs'), '--dir', d], capture_output=True, text=True).stdout
        parse = lambda s: dict(l.split('\t', 1) for l in s.splitlines() if '\t' in l)
        n, r = parse(nat), parse(ref)
        return [(r.get('%05d.json' % i), n.get('%05d.json' % i)) for i in range(len(cases))]
    finally:
        shutil.rmtree(d)


def differs(pair):
    ref, nat = pair
    if ref is None or nat is None or '"crash"' in ref[:12]:
        return False  # xterm.js itself crashed: not a usable reference
    r = json.loads(ref)
    if r.pop('invalid', False):
        return False  # xterm.js broke its own buffer: not a usable reference
    return r != json.loads(nat)


def first_diff(a, b, path=''):
    if type(a) != type(b):
        return path, a, b
    if isinstance(a, dict):
        for k in a:
            if k not in b:
                return path + '.' + k, a[k], None
            r = first_diff(a[k], b[k], path + '.' + k)
            if r:
                return r
        return None
    if isinstance(a, list):
        if len(a) != len(b):
            return path + '.length', len(a), len(b)
        for i, (x, y) in enumerate(zip(a, b)):
            r = first_diff(x, y, '%s[%d]' % (path, i))
            if r:
                return r
        return None
    return None if a == b else (path, a, b)


def merge(steps):
    out = []
    for s in steps:
        if 'check' in s:
            continue
        if 'b' in s and out and 'b' in out[-1]:
            out[-1] = {'b': base64.b64encode(base64.b64decode(out[-1]['b']) + base64.b64decode(s['b'])).decode()}
        else:
            out.append(dict(s))
    return out


def minimize(case):
    case = dict(case)
    case.pop('checks', None)
    # Cut at the first check point (or the end) where the two differ.
    cuts = [i for i, s in enumerate(case['steps']) if 'check' in s] + [len(case['steps'])]
    prefixes = []
    for cut in cuts:
        c = dict(case); c['steps'] = merge(case['steps'][:cut]); prefixes.append(c)
    hit = None
    for c, res in zip(prefixes, evaluate(prefixes)):
        if differs(res):
            hit = c
            break
    if hit is None:
        return None
    case = hit
    # 1) drop whole steps
    changed = True
    while changed:
        changed = False
        cands = []
        for i in range(len(case['steps'])):
            c = dict(case); c['steps'] = case['steps'][:i] + case['steps'][i + 1:]
            cands.append(c)
        if not cands:
            break
        for c, res in zip(cands, evaluate(cands)):
            if differs(res):
                case = c; changed = True
                break
    # 2) shrink byte steps (chunk removal, halving chunk size)
    for si in range(len(case['steps'])):
        if 'b' not in case['steps'][si]:
            continue
        data = base64.b64decode(case['steps'][si]['b'])
        size = max(1, len(data) // 2)
        while size >= 1:
            progress = False
            cands = []
            for st in range(0, len(data), size):
                nd = data[:st] + data[st + size:]
                c = json.loads(json.dumps(case)); c['steps'][si] = {'b': base64.b64encode(nd).decode()}
                cands.append((nd, c))
            for (nd, c), res in zip(cands, evaluate([c for _, c in cands])):
                if differs(res):
                    data = nd; case = c; progress = True
                    break
            if not progress:
                size //= 2
    # 3) shrink resize / scroll numbers towards small values
    return case


def show(case):
    lines = ['cols=%d rows=%d scrollback=%s' % (case['cols'], case['rows'], case.get('scrollback'))]
    for s in case['steps']:
        if 'b' in s:
            lines.append('  write %r' % base64.b64decode(s['b']).decode('utf8', 'backslashreplace'))
        else:
            lines.append('  %s' % json.dumps(s))
    ref, nat = evaluate([case])[0]
    r = json.loads(ref); r.pop('invalid', None)
    d = first_diff(r, json.loads(nat))
    if d:
        p, a, b = d
        lines.append('  first difference at %s:\n    xterm:  %s\n    native: %s' % (p, str(a)[:300], str(b)[:300]))
    return '\n'.join(lines)


if __name__ == '__main__':
    for f in sys.argv[1:]:
        with open(f) as fh:
            case = json.load(fh)
        m = minimize(case)
        print('=== %s' % os.path.basename(f))
        print(show(m) if m else 'no difference')
