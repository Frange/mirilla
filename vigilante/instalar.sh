#!/bin/bash
# Installs the watcher on a Raspberry Pi (or any Linux with systemd) as a STANDBY: it only listens to the camera
# while the main computer does not answer. Run it from your computer:
#   bash vigilante/instalar.sh user@ip config.json firebase-service-account.json
# config.json is your own file (see config.example.json); for the Pi, set "standby_for" to the main computer's URL.
set -e
DESTINO="${1:?Usage: bash vigilante/instalar.sh user@ip config.json service-account.json}"
CONFIG="${2:?Missing config.json}"
CUENTA="${3:?Missing the Firebase service account .json}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
SSH=(ssh -o ControlMaster=auto -o "ControlPath=/tmp/vigilante-%C" -o ControlPersist=120)

"${SSH[@]}" "$DESTINO" 'mkdir -p ~/mirilla-vigilante && cd ~/mirilla-vigilante && sudo apt-get install -y -q python3-venv ffmpeg >/dev/null && python3 -m venv venv'
for f in vigilante.py requirements.txt admin.html; do
  "${SSH[@]}" "$DESTINO" "cat > ~/mirilla-vigilante/$f" < "$AQUI/$f"
done
"${SSH[@]}" "$DESTINO" 'cat > ~/mirilla-vigilante/config.json && chmod 600 ~/mirilla-vigilante/config.json' < "$CONFIG"
if [ -f "$(dirname "$CONFIG")/immich.json" ]; then
  "${SSH[@]}" "$DESTINO" 'cat > ~/mirilla-vigilante/immich.json && chmod 600 ~/mirilla-vigilante/immich.json' < "$(dirname "$CONFIG")/immich.json"
fi
"${SSH[@]}" "$DESTINO" 'cat > ~/mirilla-vigilante/firebase-service-account.json && chmod 600 ~/mirilla-vigilante/firebase-service-account.json' < "$CUENTA"
"${SSH[@]}" -t "$DESTINO" '~/mirilla-vigilante/venv/bin/pip install -q -r ~/mirilla-vigilante/requirements.txt &&
sudo tee /etc/systemd/system/mirilla-vigilante.service >/dev/null <<UNIDAD
[Unit]
Description=Mirilla watcher
After=network-online.target
Wants=network-online.target

[Service]
User=$(whoami)
WorkingDirectory=$HOME/mirilla-vigilante
ExecStart=$HOME/mirilla-vigilante/venv/bin/python $HOME/mirilla-vigilante/vigilante.py --config $HOME/mirilla-vigilante/config.json
Restart=always
RestartSec=10
Nice=10

[Install]
WantedBy=multi-user.target
UNIDAD
sudo systemctl daemon-reload && sudo systemctl enable --now mirilla-vigilante && sudo systemctl restart mirilla-vigilante && sleep 3 && systemctl is-active mirilla-vigilante'
echo "Done. Check it with: curl http://IP:8771/health"
