# vt-reference

xterm.js 6.0.0 — the renderer PanoTerm used before its native terminal — as the reference the
native emulator (`app/src/main/java/dev/panoterm/term/vt/`) is checked against.

```sh
cd tools/vt-reference && npm ci
node run-cases.mjs            # expected states for app/src/test/resources/vt/cases (cases.mjs, recordings, fixed fuzz set)
node gen-panotext.mjs         # expected PanoText results: prompts, find, selection ranges (legacy/tables.cjs = the former tables.js)
node gen-termtext.mjs         # expected TermText results (the former term.js functions)
node gen-tables.mjs           # regenerates UnicodeTables.kt and Charsets.kt from xterm.js
python3 record.py NAME…       # records real programs (see SCRIPTS); refuses to save personal data

# Random streams (not committed): generate, then run the Kotlin test on them
VT_FUZZ_DIR=/tmp/vt-fuzz node run-cases.mjs --fuzz 5000 3
VT_FUZZ_DIR=/tmp/vt-fuzz ../../gradlew -p ../.. testDebugUnitTest --tests '*VtDifferentialTest'

# A case that differs: shrink it to a minimal input (needs compiled test classes)
python3 minimize.py /tmp/vt-fuzz/fuzz-123.json
```

States where xterm.js breaks its own buffer (little scrollback, shrink then grow) are marked
`invalid` and not compared from there on: the native emulator repairs such a buffer instead of
crashing on the next character.
