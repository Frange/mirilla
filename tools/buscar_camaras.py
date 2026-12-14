#!/usr/bin/env python3
"""Busca cámaras en la red local. Solo consulta: no cambia nada.

Uso: python3 buscar_camaras.py [red]     (ej: python3 buscar_camaras.py 192.168.1)
"""
import re
import select
import socket
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor

PUERTOS = {
    23: "telnet", 80: "web", 443: "web segura", 554: "RTSP (vídeo)",
    515: "impresión", 631: "impresión", 6668: "Tuya", 8000: "ONVIF/web",
    8080: "web", 8554: "RTSP (vídeo)", 8899: "ONVIF", 9100: "impresión",
    34567: "cámara XMEye",
}


def red_local():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.connect(("10.255.255.255", 1))  # no envía nada
        return s.getsockname()[0].rsplit(".", 1)[0]


def puerto_abierto(ip, puerto):
    try:
        with socket.create_connection((ip, puerto), timeout=1):
            return True
    except OSError:
        return False


def pedir(ip, puerto, mensaje):
    try:
        with socket.create_connection((ip, puerto), timeout=2) as s:
            s.sendall(mensaje.encode())
            return s.recv(2048).decode(errors="replace")
    except OSError:
        return ""


def buscar_onvif():
    """Pregunta por multicast qué cámaras ONVIF hay."""
    sonda = (
        '<?xml version="1.0" encoding="UTF-8"?>'
        '<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" '
        'xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" '
        'xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" '
        'xmlns:dn="http://www.onvif.org/ver10/network/wsdl">'
        "<e:Header><w:MessageID>uuid:6f1c2a90-0000-4000-8000-000000000001</w:MessageID>"
        "<w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>"
        "<w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>"
        "<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body>"
        "</e:Envelope>"
    ).encode()
    encontradas = set()
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.sendto(sonda, ("239.255.255.250", 3702))
            fin = time.time() + 4
            while time.time() < fin:
                s.settimeout(max(0.1, fin - time.time()))
                encontradas.add(s.recvfrom(65535)[1][0])
        except OSError:
            pass
    return encontradas


def escuchar_tuya(segundos=20):
    """Los dispositivos Tuya suelen anunciarse por UDP cada pocos segundos."""
    sockets = []
    for puerto in (6666, 6667):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
        try:
            s.bind(("", puerto))
            sockets.append(s)
        except OSError:
            print(f"  (no puedo escuchar en UDP {puerto})")
            s.close()
    ips = set()
    fin = time.time() + segundos
    while sockets and time.time() < fin:
        listos, _, _ = select.select(sockets, [], [], max(0, fin - time.time()))
        for s in listos:
            ips.add(s.recvfrom(4096)[1][0])
    for s in sockets:
        s.close()
    return ips


def analizar(ip):
    subprocess.run(["ping", "-c", "1", "-W", "700", ip], capture_output=True)
    with ThreadPoolExecutor(len(PUERTOS)) as hilos:
        estado = hilos.map(lambda p: puerto_abierto(ip, p), PUERTOS)
        return ip, [p for p, ok in zip(PUERTOS, estado) if ok]


def mac_de(ip):
    salida = subprocess.run(["arp", "-n", ip], capture_output=True, text=True).stdout
    m = re.search(r" at ([0-9a-f:]{11,17}) ", salida)
    return m.group(1) if m else None


def main():
    red = sys.argv[1] if len(sys.argv) > 1 else red_local()
    if subprocess.run(["ping", "-c", "1", "-W", "1000", f"{red}.1"], capture_output=True).returncode:
        print(f"Aviso: el router {red}.1 no responde. Si todo sale vacío, "
              "revisa el permiso de Red local de esta app.")

    print(f"Buscando en {red}.0/24 (unos 30 segundos)...")
    with ThreadPoolExecutor(2) as fondo:
        tuya_f = fondo.submit(escuchar_tuya)
        onvif_f = fondo.submit(buscar_onvif)
        with ThreadPoolExecutor(8) as hilos:  # macOS limita a 256 archivos abiertos
            puertos = dict(hilos.map(analizar, (f"{red}.{i}" for i in range(1, 255))))
        tuya, onvif = tuya_f.result(), onvif_f.result()

    for ip in sorted(puertos, key=lambda x: int(x.rsplit(".", 1)[1])):
        abiertos, mac = puertos[ip], mac_de(ip)
        if not (abiertos or mac or ip in tuya or ip in onvif):
            continue
        pistas = []
        if ip in onvif:
            pistas.append("responde a ONVIF: es una cámara")
        for p in (554, 8554):
            if p in abiertos and "RTSP/" in pedir(ip, p, f"OPTIONS rtsp://{ip}:{p}/ RTSP/1.0\r\nCSeq: 1\r\n\r\n"):
                pistas.append(f"vídeo RTSP en el puerto {p}: probable cámara")
        if ip in tuya or 6668 in abiertos:
            pistas.append("dispositivo Tuya (cámara, enchufe, bombilla...)")
        if {515, 631, 9100} & set(abiertos):
            pistas.append("impresora")
        print(f"\n{ip}  MAC {mac or '?'}")
        if abiertos:
            print("  puertos: " + ", ".join(f"{p} ({PUERTOS[p]})" for p in abiertos))
        for p in (80, 8080):
            if p in abiertos:
                servidor = re.search(r"(?im)^server:\s*(.+?)\r?$",
                                     pedir(ip, p, f"GET / HTTP/1.1\r\nHost: {ip}\r\nConnection: close\r\n\r\n"))
                if servidor:
                    print(f"  servidor web ({p}): {servidor.group(1)}")
        print("  => " + ("; ".join(pistas) or "sin indicios de cámara"))


if __name__ == "__main__":
    main()
