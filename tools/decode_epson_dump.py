#!/usr/bin/env python3
"""Turns an Epson ESC/P-R job captured from the app back into one PPM picture per page."""
import struct, sys
src, outbase = sys.argv[1], sys.argv[2]
d = open(src, 'rb').read()
i = d.index(b'\x1b(R\x06\x00\x00ESCPR') + 11
W = H = 0; page = 0; rows = None
while i < len(d) and d[i] == 0x1b and d[i+1:i+2] != b'@':
    cls = chr(d[i+1]); n = struct.unpack('<I', d[i+2:i+6])[0]; name = d[i+6:i+10].decode(); p = d[i+10:i+10+n]; i += 10 + n
    if name == 'setj':
        pw, ph, top, left, W, H = struct.unpack('>IIHHII', p[:20]); print('paper', pw, ph, 'margins', top, left, 'printable', W, H)
    elif name == 'setq': print('quality bytes', p.hex(' '))
    elif name == 'sttp': rows = {}
    elif name == 'setn': print('pages left:', p[0])
    elif name == 'dsnd':
        x, y, comp, size = struct.unpack('>HHBH', p[:7]); raw = p[7:7+size]
        if comp:
            out = bytearray(); k = 0
            while k < len(raw):
                c = raw[k]; k += 1
                if c >= 0x80: out += raw[k:k+3] * (257 - c); k += 3
                else: out += raw[k:k+3*(c+1)]; k += 3 * (c + 1)
            raw = bytes(out)
        assert len(raw) == W * 3, (y, len(raw))
        rows[y] = raw
    elif name == 'endp':
        page += 1; white = b'\xff' * (W * 3)
        with open(f'{outbase}_p{page}.ppm', 'wb') as f:
            f.write(b'P6\n%d %d\n255\n' % (W, H))
            for y in range(H): f.write(rows.get(y, white))
        print('page', page, 'rows sent', len(rows))
    elif name == 'endj': print('end of job')
