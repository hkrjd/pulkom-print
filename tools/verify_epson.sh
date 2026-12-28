#!/bin/bash
# Checks the app's Epson output against Epson's own Linux driver (run inside WSL).
T="/mnt/e/Claude_2/Mobile Printer App/app/build/test-out"
W=/root/printref/v
mkdir -p "$W"; cd "$W" || exit 1
cp "$T"/epson_*.prn .
python3 - <<'PY'
W,H=2892,4125
def px(x,y):
    if 300<=y<900 and 200<=x<1200: return ((x-200)*255//1000,(y-300)*255//600,128)
    if 1200<=y<1210 and 100<=x<2700: return (0,0,0)
    if 2000<=y<2300 and 500<=x<800: return (255,0,0)
    if 2000<=y<2300 and 900<=x<1200: return (0,0,255)
    if 3000<=y<3100 and 1000<=x<2000: return ((x*7+y*13)&255,(x*3)&255,(y*5)&255)
    return (255,255,255)
white=bytes([255,255,255])*W
c=open("ref_in_color.raw","wb"); m=open("ref_in_mono.raw","wb")
c.write(bytes([1,0])); m.write(bytes([1,0]))
busy=lambda y: 300<=y<900 or 1200<=y<1210 or 2000<=y<2300 or 3000<=y<3100
for y in range(H):
    if not busy(y):
        c.write(white); m.write(b"\xff"*W); continue
    row=bytearray(); g=bytearray()
    for x in range(W):
        p=px(x,y); row+=bytes(p); g.append(sum(p)//3)
    c.write(row); m.write(g)
PY
F=/usr/lib/cups/filter/epson-escpr
$F "EPSON L3110 Series" 2892 4125 360 COLOR A4 PLAIN_NORMAL None Unknown 0 0 0 < ref_in_color.raw > ref_color.prn 2>/dev/null
$F "EPSON L3110 Series" 2892 4125 360 MONO  A4 PLAIN_NORMAL None Unknown 0 0 0 < ref_in_mono.raw  > ref_mono.prn 2>/dev/null
for k in color mono; do
  python3 - "$k" <<'PY'
import sys
k=sys.argv[1]
a=open(f"ref_{k}.prn","rb").read(); b=open(f"epson_{k}.prn","rb").read()
if a==b: print(k, "BYTE-IDENTICAL to Epson driver output", len(a))
else:
    n=next((i for i,(x,y) in enumerate(zip(a,b)) if x!=y), min(len(a),len(b)))
    print(k, "differ at byte", n, "sizes", len(a), len(b))
    print(" ref :", a[max(0,n-24):n+24].hex(" "))
    print(" mine:", b[max(0,n-24):n+24].hex(" "))
PY
done
