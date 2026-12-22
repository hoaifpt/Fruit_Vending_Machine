#!/bin/sh
# Line and branch coverage of the pure firmware logic (src/utils/*.h) with gcov. Fails below 95 % lines.
set -e
cd "$(dirname "$0")"
rm -rf /tmp/fv_cov && mkdir /tmp/fv_cov
g++ -std=c++17 -Wall -Wextra -O0 --coverage -o /tmp/fv_cov/tests test_logic.cpp
(cd /tmp/fv_cov && ./tests && gcov -b -r -o . tests-test_logic.gcno > gcov.txt 2>&1 || gcov -b /tmp/fv_cov/tests-test_logic.gcno > gcov.txt 2>&1)
python3 - <<'PY'
import re,sys
text=open('/tmp/fv_cov/gcov.txt').read()
blocks=re.findall(r"File '([^']*src/utils/[^']*)'\s+Lines executed:([\d.]+)% of (\d+)(?:\s+Branches executed:([\d.]+)% of (\d+))?",text)
if not blocks: print(text); sys.exit("no coverage data")
low=False
for f,l,n,b,bn in blocks:
    print(f"{f.split('src/')[-1]:32s} lines {l:>6}% of {n:>3}   branches {b or '-':>6}% of {bn or '-'}")
    if float(l)<95: low=True
sys.exit(1 if low else 0)
PY
