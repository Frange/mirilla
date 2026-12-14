#!/bin/bash
# Instala el llavero como servicio en una Raspberry (u otro Linux con systemd).
# Se ejecuta en el ordenador:  bash llavero/instalar.sh usuario@ip
set -e
DESTINO="${1:?Uso: bash llavero/instalar.sh usuario@ip}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
# Una sola contraseña para las dos conexiones
SSH=(ssh -o ControlMaster=auto -o "ControlPath=/tmp/llavero-%C" -o ControlPersist=60)

"${SSH[@]}" "$DESTINO" 'mkdir -p ~/mirilla-llavero && cat > ~/mirilla-llavero/llavero.py' < "$AQUI/llavero.py"
"${SSH[@]}" -t "$DESTINO" 'sudo tee /etc/systemd/system/mirilla-llavero.service >/dev/null <<UNIDAD
[Unit]
Description=Llavero de Mirilla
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
echo "Listo. En Mirilla, escribe la IP de ese equipo en 'Servidor de casa'."
