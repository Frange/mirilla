#!/bin/bash
# Pushes the latest watcher code (vigilante.py + admin.html) to the home servers and restarts them.
# Configs and keys are NOT touched. Addresses/users come from tools/probar_aviso.local (git-ignored).
#   bash tools/actualizar.sh          # both
#   bash tools/actualizar.sh rp       # only the Raspberry
#   bash tools/actualizar.sh pc       # only the PC (needs OpenSSH Server on Windows, see vigilante/README.md)
cd "$(dirname "$0")/.." || exit 1
source tools/probar_aviso.local
SRC=vigilante
# One SSH connection reused for every step, so the password is asked once at most
OPTS=(-o ControlMaster=auto -o ControlPath=/tmp/mirilla-%C -o ControlPersist=60)
WHAT="${1:-all}"
ok=0
if [ "$WHAT" = all ] || [ "$WHAT" = rp ]; then
  echo "== Raspberry"
  for f in vigilante.py admin.html; do
    ssh "${OPTS[@]}" "$MIRILLA_RP_USER@$MIRILLA_RP" "cat > ~/mirilla-vigilante/$f" < "$SRC/$f" || ok=1
  done
  ssh "${OPTS[@]}" "$MIRILLA_RP_USER@$MIRILLA_RP" 'sudo systemctl restart mirilla-vigilante && sleep 3 && systemctl is-active mirilla-vigilante' || ok=1
fi
if [ "$WHAT" = all ] || [ "$WHAT" = pc ]; then
  echo "== PC"
  for f in vigilante.py admin.html; do
    scp -q "${OPTS[@]}" "$SRC/$f" "$MIRILLA_PC_USER@$MIRILLA_PC:$MIRILLA_PC_DIR/$f" || ok=1
  done
  ssh "${OPTS[@]}" "$MIRILLA_PC_USER@$MIRILLA_PC" 'schtasks /end /tn "Mirilla watcher" & schtasks /run /tn "Mirilla watcher"' || ok=1
fi
echo "== Check (both should answer)"
for h in "$MIRILLA_PC" "$MIRILLA_RP"; do sleep 2; curl -s -m 5 "http://$h:8771/health"; echo; done
exit $ok
