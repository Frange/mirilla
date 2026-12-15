#!/bin/bash
# Busca la cámara por su MAC y, cuando aparece, escanea sus puertos TCP.
# Solo lee: no cambia nada.
# Uso: bash diagnostico.sh MAC   (la MAC de tu cámara, por ejemplo la que muestra el router)

# macOS muestra las MAC sin ceros a la izquierda (0c -> c)
MAC=$(echo "${1:?Uso: bash diagnostico.sh MAC}" | tr 'A-F' 'a-f' | sed -E 's/(^|:)0([0-9a-f])/\1\2/g')

ROUTER=$(route -n get default | awk '/gateway/{print $2}')
if ! ping -c 1 -W 1000 "$ROUTER" >/dev/null 2>&1; then
  echo "No llego ni al router ($ROUTER): revisa el permiso de Red local de esta app."
  exit 1
fi
NET="${ROUTER%.*}"

echo "Buscando la cámara ($MAC). Emparéjala ahora. Ctrl+C para salir."
while true; do
  for i in $(seq 1 254); do ping -c 1 -W 700 "$NET.$i" >/dev/null 2>&1 & done
  wait
  IP=$(arp -an | awk -v m="$MAC" '$4 == m {gsub(/[()]/, "", $2); print $2; exit}')
  # La tabla ARP guarda entradas antiguas: exigir que responda ahora
  [ -n "$IP" ] && ping -c 1 -W 1000 "$IP" >/dev/null 2>&1 && break
  printf '.'
  sleep 2
done

echo
echo "Cámara encontrada en $IP  ($(date +%H:%M:%S))"
echo "--- Puertos habituales en cámaras"
for p in 23 80 443 554 6668 8000 8080 8554 8899 34567; do
  nc -z -G 1 "$IP" "$p" >/dev/null 2>&1 && echo "abierto: $p"
done

echo "--- Escaneo completo (puede tardar; Ctrl+C si se eterniza)"
nc -z -v -G 1 "$IP" 1-65535 2>&1 | grep succeeded
echo "--- Fin"
