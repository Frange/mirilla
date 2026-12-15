#!/usr/bin/env python3
"""Lee de la nube de Tuya las funciones de la cámara y su clave local. Solo consulta.

Uso: python3 leer_tuya.py DEVICE_ID

Pide el Access ID y el Access Secret del proyecto Cloud (no se guardan).
La clave local se escribe en tuya_local.json (raíz del proyecto) y no se muestra en pantalla.
"""
import getpass
import hashlib
import hmac
import json
import os
import subprocess
import sys
import time

SERVIDOR = "https://openapi.tuyaeu.com"  # Europa Central


def pedir(ruta, access_id, secreto, token=""):
    t = str(int(time.time() * 1000))
    a_firmar = "\n".join(["GET", hashlib.sha256(b"").hexdigest(), "", ruta])
    firma = hmac.new(secreto.encode(), (access_id + token + t + a_firmar).encode(),
                     hashlib.sha256).hexdigest().upper()
    cabeceras = {"client_id": access_id, "sign": firma, "t": t, "sign_method": "HMAC-SHA256"}
    if token:
        cabeceras["access_token"] = token
    # curl usa los certificados del llavero de macOS. Las cabeceras van por la
    # entrada estándar para que no se vean en la lista de procesos.
    config = "".join(f'header = "{k}: {v}"\n' for k, v in cabeceras.items())
    r = subprocess.run(["curl", "-sS", "-m", "15", "-K", "-", SERVIDOR + ruta],
                       input=config, capture_output=True, text=True)
    if r.returncode:
        sys.exit(f"No puedo conectar con Tuya: {r.stderr.strip()}")
    return json.loads(r.stdout)


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    device_id = sys.argv[1]
    access_id = input("Access ID del proyecto: ").strip()
    secreto = getpass.getpass("Access Secret (no se ve al escribir): ").strip()

    respuesta = pedir("/v1.0/token?grant_type=1", access_id, secreto)
    if not respuesta.get("success"):
        sys.exit(f"Tuya rechaza las credenciales: {respuesta.get('code')} {respuesta.get('msg')}")
    token = respuesta["result"]["access_token"]

    ficha = pedir(f"/v1.0/devices/{device_id}", access_id, secreto, token)
    if not ficha.get("success"):
        sys.exit(f"No puedo leer el dispositivo: {ficha.get('code')} {ficha.get('msg')}")
    ficha = ficha["result"]

    fichero = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "tuya_local.json")
    descriptor = os.open(fichero, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "w") as f:
        json.dump({"device_id": device_id, "local_key": ficha.get("local_key", "")}, f)

    print(f"\nNombre: {ficha.get('name')}  |  categoría: {ficha.get('category')}  |  "
          f"producto: {ficha.get('product_name')}")
    print(f"Clave local guardada en tuya_local.json: {'sí' if ficha.get('local_key') else 'NO ha venido'}")

    for titulo, ruta in (
        ("Funciones (especificación)", f"/v1.0/devices/{device_id}/specifications"),
        ("Valores actuales", f"/v2.0/cloud/thing/{device_id}/shadow/properties"),
    ):
        r = pedir(ruta, access_id, secreto, token)
        print(f"\n=== {titulo}")
        if not r.get("success"):
            print(f"error: {r.get('code')} {r.get('msg')}")
            continue
        resultado = r["result"]
        if "properties" in resultado:
            for p in resultado["properties"]:
                print(f"  dp {p.get('dp_id')}  {p.get('code')} = {str(p.get('value'))[:120]}")
        else:
            for grupo in ("functions", "status"):
                print(f"  [{grupo}]")
                for d in resultado.get(grupo, []):
                    print(f"    {d.get('code')}  {d.get('type')}  {d.get('values')}")


if __name__ == "__main__":
    main()
