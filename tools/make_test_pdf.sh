#!/bin/bash
# Makes a small two-page test PDF (portrait text page + landscape colour page) inside WSL.
cd /root/printref/v || exit 1
cat > test.ps <<'PS'
%!PS
<< /PageSize [595 842] >> setpagedevice
/Helvetica-Bold findfont 28 scalefont setfont 60 770 moveto (OTG Print test page) show
/Helvetica findfont 11 scalefont setfont
0 1 40 { /i exch def 60 730 i 15 mul sub moveto
  (The quick brown fox jumps over the lazy dog 0123456789. Line ) show i 3 string cvs show } for
0.5 setlinewidth 40 40 515 762 rectstroke
/Helvetica findfont 6 scalefont setfont 60 100 moveto (Small 6 pt text: the quick brown fox jumps over the lazy dog.) show
0 1 9 { /i exch def i 9 div setgray 60 i 45 mul add 55 40 30 rectfill } for
showpage
<< /PageSize [842 595] >> setpagedevice
1 0 0 setrgbcolor 60 380 200 150 rectfill
0 0.6 0 setrgbcolor 320 380 200 150 rectfill
0 0 1 setrgbcolor 580 380 200 150 rectfill
0 1 255 { /i exch def i 255 div 1 i 255 div sub 0.5 setrgbcolor 60 i 2.8 mul add 200 2.8 120 rectfill } for
0 setgray /Helvetica-Bold findfont 36 scalefont setfont 60 100 moveto (Landscape colour page) show
showpage
PS
gs -q -dBATCH -dNOPAUSE -sDEVICE=pdfwrite -sOutputFile=test.pdf test.ps && cp test.pdf "/mnt/e/Claude_2/Mobile Printer App/build/test.pdf" && ls -l test.pdf
