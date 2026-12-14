#!/usr/bin/env python3
"""Prueba rutas RTSP de la cámara. Uso: python3 probar_rtsp.py IP [puerto]

La contraseña se pide por teclado y no se guarda.
"""
import base64
import getpass
import hashlib
import re
import socket
import sys

RUTAS = [
    "/Streaming/Channels/101", "/main", "/", "/stream0", "/stream1",
    "/live/ch0", "/live/main", "/h264", "/11", "/onvif1",
    "/cam/realmonitor?channel=1&subtype=0",
]


def md5(texto):
    return hashlib.md5(texto.encode()).hexdigest()


def describe(conexion, url, cseq, autorizacion=""):
    conexion.sendall(
        f"DESCRIBE {url} RTSP/1.0\r\nCSeq: {cseq}\r\nAccept: application/sdp\r\n"
        f"{autorizacion}\r\n".encode()
    )
    datos = b""
    while b"\r\n\r\n" not in datos:
        trozo = conexion.recv(4096)
        if not trozo:
            break
        datos += trozo
    return datos.decode(errors="replace")


def cabecera_auth(respuesta, url, usuario, clave):
    digest = re.search(r"(?im)^WWW-Authenticate:\s*Digest (.*?)\r?$", respuesta)
    if not digest:
        token = base64.b64encode(f"{usuario}:{clave}".encode()).decode()
        return f"Authorization: Basic {token}\r\n"
    campos = dict(re.findall(r'(\w+)="?([^",]+)"?', digest.group(1)))
    realm, nonce = campos.get("realm", ""), campos.get("nonce", "")
    base = md5(f"{usuario}:{realm}:{clave}")
    metodo = md5(f"DESCRIBE:{url}")
    extra = ""
    if "auth" in campos.get("qop", ""):
        resumen = md5(f"{base}:{nonce}:00000001:abcdef01:auth:{metodo}")
        extra = ', qop=auth, nc=00000001, cnonce="abcdef01"'
    else:
        resumen = md5(f"{base}:{nonce}:{metodo}")
    return (f'Authorization: Digest username="{usuario}", realm="{realm}", '
            f'nonce="{nonce}", uri="{url}", response="{resumen}"{extra}\r\n')


def probar(ip, puerto, ruta, usuario, clave):
    url = f"rtsp://{ip}:{puerto}{ruta}"
    with socket.create_connection((ip, puerto), timeout=5) as s:
        respuesta = describe(s, url, 1)
        if " 401 " in respuesta.split("\n")[0]:
            respuesta = describe(s, url, 2, cabecera_auth(respuesta, url, usuario, clave))
    return url, (respuesta.splitlines() or ["(sin respuesta)"])[0]


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ip = sys.argv[1]
    puerto = int(sys.argv[2]) if len(sys.argv) > 2 else 8554
    usuario = input("Usuario [admin]: ").strip() or "admin"
    clave = getpass.getpass("Contraseña ONVIF (no se ve al escribir): ")
    for ruta in RUTAS:
        try:
            url, estado = probar(ip, puerto, ruta, usuario, clave)
        except OSError as error:
            url, estado = ruta, f"error de conexión: {error}"
        print(f"{estado:40} {url}")
        if " 200 " in estado:
            print(f"\nFunciona. Abre en VLC: {url}")
            return
    print("\nNinguna ha dado 200 OK. Pégame esta salida.")


if __name__ == "__main__":
    main()
