#!/bin/bash
# Installs the keyring as a service on a Raspberry Pi (or any Linux with systemd).
# Run it from your computer:  bash llavero/instalar.sh user@ip
set -e
DESTINO="${1:?Usage: bash llavero/instalar.sh user@ip}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
# One password for both connections
SSH=(ssh -o ControlMaster=auto -o "ControlPath=/tmp/llavero-%C" -o ControlPersist=60)

"${SSH[@]}" "$DESTINO" 'mkdir -p ~/mirilla-llavero && cat > ~/mirilla-llavero/llavero.py' < "$AQUI/llavero.py"
"${SSH[@]}" -t "$DESTINO" 'sudo tee /etc/systemd/system/mirilla-llavero.service >/dev/null <<UNIDAD
[Unit]
Description=Mirilla keyring
After=network.target

[Service]
User=$(whoami)
ExecStart=/usr/bin/python3 $HOME/mirilla-llavero/llavero.py
Restart=on-failure
Nice=10
MemoryMax=40M

[Install]
WantedBy=multi-user.target
UNIDAD
sudo systemctl daemon-reload && sudo systemctl enable --now mirilla-llavero && sudo systemctl restart mirilla-llavero && systemctl is-active mirilla-llavero'
echo "Done. In Mirilla, enter that machine's IP in the 'Servidor de casa' field."
