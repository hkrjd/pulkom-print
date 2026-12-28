#!/bin/bash
# Decodes an HP job captured from the app back into pictures, using the reference tools (WSL).
D="/mnt/e/Claude_2/Mobile Printer App/build"
cd /root/printref/v || exit 1
cp "$D/dump_hp.prn" .
xqxdecode < dump_hp.prn 2>&1 | grep -E "START_PAGE|RASTER|VIDEO|DMPAPER|COPIES|JBIG|stripes|END_DOC|Total" | head -40
python3 - <<'PY'
import struct
d=open('dump_hp.prn','rb').read()
i=d.index(b',XQX')+4
page=0; bih=None; data=b''
while i+8<=len(d):
    t,n=struct.unpack('>II',d[i:i+8]); i+=8
    if t==7: data+=d[i:i+n]; i+=n; continue
    if t==4:
        page+=1; open(f'dump_p{page}.jbg','wb').write(bih+data); bih=None; data=b''; continue
    if t==2: break
    for _ in range(n):
        it,sz=struct.unpack('>II',d[i:i+8]); i+=8
        if it==0x40000002 and bih is None: bih=d[i:i+sz]
        i+=sz
print("pages:",page)
PY
for p in 1 2; do
  jbgtopbm dump_p$p.jbg dump_p$p.pbm && pnmscale -xsize 1000 dump_p$p.pbm 2>/dev/null | pnmtopng > "$D/shots/hp_p$p.png" 2>/dev/null
  # a full-resolution crop, to judge the sharpness of text
  pamcut -left 400 -top 500 -width 1400 -height 700 dump_p$p.pbm | pnmtopng > "$D/shots/hp_p${p}_crop.png" 2>/dev/null
done
ls -l "$D/shots"
