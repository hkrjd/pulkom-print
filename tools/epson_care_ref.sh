#!/bin/bash
# Prints the maintenance commands the reference Linux tool (escputil) sends, as hex. Run inside WSL.
cd /root/printref || exit 1
for m in escp2-l310 escp2-et2700 escp2-et2600; do
  for k in n c; do
    : > o.bin
    timeout 60 escputil -r o.bin -$k -u -m $m >/dev/null 2>&1 </dev/null
    echo "$m $k $(xxd -p o.bin | tr -d '\n')"
  done
done
