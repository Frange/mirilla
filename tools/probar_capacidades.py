#!/usr/bin/env python3
"""Mira qué permite la cámara por ONVIF y RTSP: foto instantánea y hablar con ella. No cambia nada.

Uso:  python3 tools/probar_capacidades.py IP [usuario]

Pide la contraseña ONVIF (no se ve ni se guarda). Si la cámara da una foto, la deja en
instantanea.jpg en la carpeta desde la que ejecutas el programa.
"""
import base64
import datetime
import getpass
import hashlib
import os
import re
import socket
import sys
import urllib.error
import urllib.request

PUERTOS_ONVIF = (80, 8000, 8080, 8899, 2020, 5000, 6688, 8999)
OASIS = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-"


def soap(url, cuerpo, usuario, clave):
    nonce = os.urandom(16)
    creado = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    resumen = base64.b64encode(hashlib.sha1(nonce + creado.encode() + clave.encode()).digest()).decode()
    sobre = f"""<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Header>
<wsse:Security xmlns:wsse="{OASIS}wssecurity-secext-1.0.xsd" xmlns:wsu="{OASIS}wssecurity-utility-1.0.xsd">
<wsse:UsernameToken><wsse:Username>{usuario}</wsse:Username>
<wsse:Password Type="{OASIS}username-token-profile-1.0#PasswordDigest">{resumen}</wsse:Password>
<wsse:Nonce>{base64.b64encode(nonce).decode()}</wsse:Nonce><wsu:Created>{creado}</wsu:Created>
</wsse:UsernameToken></wsse:Security></s:Header><s:Body>{cuerpo}</s:Body></s:Envelope>"""
    peticion = urllib.request.Request(url, sobre.encode(), {"Content-Type": "application/soap+xml; charset=utf-8"})
    with urllib.request.urlopen(peticion, timeout=10) as r:
        return r.read().decode(errors="replace")


def pedir(url, cuerpo, usuario, clave):
    """Devuelve la respuesta, o un texto 'ERROR ...' si la cámara no lo admite."""
    try:
        return soap(url, cuerpo, usuario, clave)
    except urllib.error.HTTPError as e:
        return "ERROR " + e.read().decode(errors="replace")[:300]
    except OSError as e:
        return f"ERROR {e}"


def onvif(ip, usuario, clave):
    for puerto in PUERTOS_ONVIF:
        r = pedir(f"http://{ip}:{puerto}/onvif/device_service",
                  '<GetCapabilities xmlns="http://www.onvif.org/ver10/device/wsdl"><Category>All</Category></GetCapabilities>',
                  usuario, clave)
        if not r.startswith("ERROR"):
            break
    else:
        print("ONVIF: no encuentro el servicio en los puertos habituales")
        return None
    print(f"ONVIF: servicio en el puerto {puerto}")
    media = re.search(r"Media>.*?XAddr>(http[^<]+)<", r, re.S)
    if not media:
        print("ONVIF: sin servicio de medios")
        return None
    media = media.group(1).strip()
    perfiles = pedir(media, '<GetProfiles xmlns="http://www.onvif.org/ver10/media/wsdl"/>', usuario, clave)
    fichas = re.findall(r'<[\w:]*Profiles [^>]*token="([^"]+)".*?</[\w:]*Profiles>', perfiles, re.S)
    bloques = re.findall(r"<[\w:]*Profiles .*?</[\w:]*Profiles>", perfiles, re.S)
    print(f"Perfiles de vídeo: {len(fichas)}")
    for token, bloque in zip(fichas, bloques):
        tam = re.search(r"Width>(\d+)<.*?Height>(\d+)<", bloque, re.S)
        extras = [n for n in ("AudioEncoderConfiguration", "AudioDecoderConfiguration", "AudioOutputConfiguration")
                  if n in bloque]
        print(f"  {token}: {tam.group(1)}x{tam.group(2) if tam else '?'}  {', '.join(extras) or 'sin audio configurado'}")
    if not fichas:
        print("  ", perfiles[:200])
        return media
    uri = pedir(media, f'<GetSnapshotUri xmlns="http://www.onvif.org/ver10/media/wsdl"><ProfileToken>{fichas[0]}</ProfileToken></GetSnapshotUri>',
                usuario, clave)
    direccion = re.search(r"Uri>(http[^<]+)<", uri)
    if not direccion:
        print("Foto instantánea: la cámara no da dirección de foto.", uri[:150] if uri.startswith("ERROR") else "")
    else:
        foto(direccion.group(1).strip().replace("&amp;", "&"), usuario, clave)
    for servicio, url, ns in (("dispositivo", f"http://{ip}:{puerto}/onvif/device_service", "device"), ("medios", media, "media")):
        s = pedir(url, f'<GetAudioOutputs xmlns="http://www.onvif.org/ver10/{ns}/wsdl"/>', usuario, clave)
        salidas = re.findall(r"AudioOutputs[^>]*token=\"([^\"]+)\"|<[\w:]*AudioOutputs>([^<]+)<", s)
        print(f"Salidas de audio ({servicio}): {'no las declara' if s.startswith('ERROR') else (salidas or 'ninguna')}")
    return media


def foto(url, usuario, clave):
    print("Foto instantánea: dirección dada por la cámara (sin credenciales)")
    gestor = urllib.request.HTTPPasswordMgrWithDefaultRealm()
    gestor.add_password(None, url, usuario, clave)
    abre = urllib.request.build_opener(urllib.request.HTTPDigestAuthHandler(gestor), urllib.request.HTTPBasicAuthHandler(gestor))
    try:
        with abre.open(url, timeout=10) as r:
            datos = r.read()
            tipo = r.headers.get("Content-Type")
    except (OSError, urllib.error.HTTPError) as e:
        print(f"  no se pudo descargar: {e}")
        return
    print(f"  recibido: {len(datos)} bytes, {tipo}")
    if datos[:2] == b"\xff\xd8":
        with open("instantanea.jpg", "wb") as f:
            f.write(datos)
        print("  guardada en instantanea.jpg (mírala: es una foto de tu casa)")


def rtsp(ip, usuario, clave, puerto=8554, ruta="/stream0"):
    """DESCRIBE pidiendo canal de vuelta (ONVIF backchannel): si lo hay, aparece un audio 'sendonly'."""
    url = f"rtsp://{ip}:{puerto}{ruta}"

    def enviar(extra=""):
        s = socket.create_connection((ip, puerto), timeout=6)
        s.sendall((f"DESCRIBE {url} RTSP/1.0\r\nCSeq: 1\r\nAccept: application/sdp\r\n"
                   f"Require: www.onvif.org/ver20/backchannel\r\nUser-Agent: sonda\r\n{extra}\r\n").encode())
        datos = b""
        try:
            while b"\r\n\r\n" not in datos or (b"Content-Length" in datos and len(datos.split(b"\r\n\r\n", 1)[1]) < int(
                    re.search(rb"Content-Length: *(\d+)", datos).group(1))):
                trozo = s.recv(4096)
                if not trozo:
                    break
                datos += trozo
        except OSError:
            pass
        s.close()
        return datos.decode(errors="replace")

    try:
        r = enviar()
        if " 401 " in r.split("\r\n", 1)[0]:
            cab = re.search(r"WWW-Authenticate: *(.+)", r)
            cab = cab.group(1) if cab else ""
            if cab.lower().startswith("digest"):
                campos = dict(re.findall(r'(\w+)="([^"]*)"', cab))
                h1 = hashlib.md5(f"{usuario}:{campos['realm']}:{clave}".encode()).hexdigest()
                h2 = hashlib.md5(f"DESCRIBE:{url}".encode()).hexdigest()
                resp = hashlib.md5(f"{h1}:{campos['nonce']}:{h2}".encode()).hexdigest()
                auth = (f'Authorization: Digest username="{usuario}", realm="{campos["realm"]}", nonce="{campos["nonce"]}", '
                        f'uri="{url}", response="{resp}"\r\n')
            else:
                auth = "Authorization: Basic " + base64.b64encode(f"{usuario}:{clave}".encode()).decode() + "\r\n"
            r = enviar(auth)
    except OSError as e:
        print(f"RTSP: no conecta ({e})")
        return
    print("RTSP:", r.split("\r\n", 1)[0])
    medios = re.findall(r"^(m=.*|a=(?:sendonly|recvonly|sendrecv|rtpmap:.*|control:.*))\r?$", r, re.M)
    for linea in medios:
        print("  ", linea)
    audio_vuelta = re.search(r"m=audio[^\n]*\n(?:[^m\n][^\n]*\n)*?a=sendonly", r)
    print("Hablar con la cámara por RTSP (canal de vuelta):", "SÍ, la cámara lo ofrece" if audio_vuelta else "no lo ofrece")


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ip = sys.argv[1]
    usuario = sys.argv[2] if len(sys.argv) > 2 else "admin"
    clave = getpass.getpass("Contraseña ONVIF (no se ve): ")
    onvif(ip, usuario, clave)
    print()
    rtsp(ip, usuario, clave)
    print("\nCopia y pega todo lo anterior en el chat.")


if __name__ == "__main__":
    main()
