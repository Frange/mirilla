#!/bin/bash
# Forces a test alert on a home watcher (photo + notification to the phones), as if the camera had detected motion.
# Usage: ./tools/probar_aviso.sh [pc|rp|IP ...]     (no arguments: asks both the PC and the Raspberry)
# Your servers' addresses: set them once in your shell (e.g. in ~/.zshrc) or in a git-ignored file next to this script.
[ -f "$(dirname "$0")/probar_aviso.local" ] && . "$(dirname "$0")/probar_aviso.local"   # defines MIRILLA_PC / MIRILLA_RP
PC="${MIRILLA_PC:-}"
RP="${MIRILLA_RP:-}"
[ $# -eq 0 ] && set -- pc rp
for destino in "$@"; do
  case "$destino" in pc) ip="$PC" ;; rp) ip="$RP" ;; *) ip="$destino" ;; esac
  [ -n "$ip" ] || { echo "$destino: address not set (MIRILLA_PC / MIRILLA_RP, or tools/probar_aviso.local)"; continue; }
  printf "%s (%s): " "$destino" "$ip"
  if curl -s -m 20 -X POST -o /dev/null -w "%{http_code}" "http://$ip:8771/test" | grep -q 200; then
    echo "test alert sent"
  else
    echo "no answer"
  fi
done
