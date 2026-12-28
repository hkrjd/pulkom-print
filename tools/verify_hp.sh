#!/bin/bash
# Checks the app's HP output against the reference Linux tools (run inside WSL).
T="/mnt/e/Claude_2/Mobile Printer App/app/build/test-out"
W=/root/printref/v
mkdir -p "$W"; cd "$W" || exit 1
cp "$T"/* .
body() { python3 -c "
import sys
d=open(sys.argv[1],'rb').read()
# skip the three header tokens of a P4 file
i=0
for _ in range(3):
    while d[i:i+1].isspace(): i+=1
    while not d[i:i+1].isspace(): i+=1
sys.stdout.buffer.write(d[i+1:])" "$1"; }
echo "== JBIG decode check (reference decoder must give back the same picture)"
for f in small_1 small_2 small_3 small_4 small_5 hp_page; do
  src=$f.pbm; [ $f = hp_page ] && src=hp_padded.pbm
  jbgtopbm $f.jbg $f.dec.pbm 2>&1 | head -2
  if cmp -s <(body $src) <(body $f.dec.pbm); then echo "$f: identical"; else echo "$f: DIFFERENT"; fi
done
echo "== reference foo2xqx on the same picture"
foo2xqx -r600x600 -g4960x7016 -p9 < hp_page.pbm > ref.xqx 2>ref.err
ls -l ref.xqx hp_page.xqx | awk '{print $5, $9}'
xqxdecode < ref.xqx > ref.txt 2>&1
xqxdecode < hp_page.xqx > mine.txt 2>&1
echo "-- structure diff (date masked):"
diff <(sed "s/JobAttr4=[0-9]*/JobAttr4=X/" ref.txt) <(sed "s/JobAttr4=[0-9]*/JobAttr4=X/" mine.txt) | head -20
echo "-- byte diff (date masked):"
python3 - <<'PY'
import re
a=open('ref.xqx','rb').read(); b=open('hp_page.xqx','rb').read()
m=lambda d: re.sub(rb'JobAttr4=\d+', b'JobAttr4=X', d)
a,b=m(a),m(b)
if a==b: print("BYTE-IDENTICAL to foo2xqx output", len(a))
else:
    n=next((i for i,(x,y) in enumerate(zip(a,b)) if x!=y), min(len(a),len(b)))
    print("differ at byte", n, "sizes", len(a), len(b))
PY
echo "== toner save + darkest: reference foo2xqx with the same options"
foo2xqx -r600x600 -g4960x7016 -p9 -T5 -t < hp_page.pbm > ref_eco.xqx 2>ref_eco.err
python3 - <<'PY'
import re
a=open('ref_eco.xqx','rb').read(); b=open('hp_page_eco.xqx','rb').read()
m=lambda d: re.sub(rb'JobAttr4=\d+', b'JobAttr4=X', d)
a,b=m(a),m(b)
print(re.findall(rb'@PJL SET (?:DENSITY|ECONOMODE)=\w+', a))
if a==b: print("ECO BYTE-IDENTICAL to foo2xqx output", len(a))
else:
    n=next((i for i,(x,y) in enumerate(zip(a,b)) if x!=y), min(len(a),len(b)))
    print("ECO differ at byte", n, "sizes", len(a), len(b))
PY
