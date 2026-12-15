#!/bin/bash
# Prepara (la primera vez) un entorno con tinytuya y lanza vigilar_valores.py
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
ENV="$DIR/.venv"
[ -x "$ENV/bin/python" ] || python3 -m venv "$ENV"
"$ENV/bin/python" -c "import tinytuya" 2>/dev/null || "$ENV/bin/pip" install -q tinytuya
exec "$ENV/bin/python" "$DIR/vigilar_valores.py" "$@"
