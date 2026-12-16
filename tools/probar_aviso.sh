#!/bin/bash
# Forces a test alert on a home watcher (photo + notification to the phones), as if the camera had detected motion.
# Usage: ./tools/probar_aviso.sh [pc|rp|IP ...]     (no arguments: asks both the PC and the Raspberry)
PC="${MIRILLA_PC:-192.168.1.11}"
RP="${MIRILLA_RP:-192.168.1.7}"
[ $# -eq 0 ] && set -- pc rp
for destino in "$@"; do
  case "$destino" in pc) ip="$PC" ;; rp) ip="$RP" ;; *) ip="$destino" ;; esac
  printf "%s (%s): " "$destino" "$ip"
  if curl -s -m 20 -X POST -o /dev/null -w "%{http_code}" "http://$ip:8771/test" | grep -q 200; then
    echo "test alert sent"
  else
    echo "no answer"
  fi
done
