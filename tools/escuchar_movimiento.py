#!/usr/bin/env python3
"""Escucha qué avisa la cámara cuando detecta movimiento. No cambia ningún ajuste.

Uso (desde la raíz del proyecto):  bash tools/escuchar_movimiento.sh IP_DE_LA_CAMARA

Prueba dos caminos a la vez: los avisos del protocolo Tuya y los eventos ONVIF.
La clave local se lee de tuya_local.json y la contraseña ONVIF se pide; no se muestran.
"""
import base64
import datetime
import getpass
import hashlib
import json
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.request

import tinytuya

SEGUNDOS = 120
PUERTOS_ONVIF = (80, 8000, 8080, 8899, 2020, 5000, 6688, 8999)


def decir(origen, texto):
    print(f"{time.strftime('%H:%M:%S')}  [{origen}] {texto}", flush=True)


def recortar(valor):
    """Los valores largos (fotos, mensajes en base64) se resumen."""
    texto = str(valor)
    return texto if len(texto) <= 100 else f"{texto[:100]}… ({len(texto)} caracteres)"


def tuya(ip, fin):
    raiz = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    with open(os.path.join(raiz, "tuya_local.json")) as f:
        claves = json.load(f)
    for version in (3.5, 3.4, 3.3):
        camara = tinytuya.Device(claves["device_id"], ip, claves["local_key"], version=version,
                                 connection_timeout=4, connection_retry_limit=1)
        camara.set_socketPersistent(True)
        estado = camara.status()
        if estado and estado.get("dps"):
            break
        camara.close()
    else:
        return decir("tuya", f"no responde: {estado}")
    decir("tuya", f"conectado (versión {version}); detección de movimiento (dp 134) = {estado['dps'].get('134')}")
    camara.set_socketTimeout(5)
    latido = time.time()
    while time.time() < fin:
        aviso = camara.receive()
        if aviso and aviso.get("dps"):
            decir("tuya", "aviso: " + ", ".join(f"dp {k} = {recortar(v)}" for k, v in aviso["dps"].items()))
        elif aviso and aviso.get("Error") and "Timeout" not in aviso["Error"]:
            decir("tuya", aviso["Error"])
            time.sleep(2)
        if time.time() - latido > 9:
            camara.heartbeat(nowait=True)
            latido = time.time()
    camara.close()


def soap(url, cuerpo, usuario, clave):
    nonce = os.urandom(16)
    creado = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    resumen = base64.b64encode(hashlib.sha1(nonce + creado.encode() + clave.encode()).digest()).decode()
    oasis = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-"
    sobre = f"""<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Header>
<wsse:Security xmlns:wsse="{oasis}wssecurity-secext-1.0.xsd" xmlns:wsu="{oasis}wssecurity-utility-1.0.xsd">
<wsse:UsernameToken><wsse:Username>{usuario}</wsse:Username>
<wsse:Password Type="{oasis}username-token-profile-1.0#PasswordDigest">{resumen}</wsse:Password>
<wsse:Nonce>{base64.b64encode(nonce).decode()}</wsse:Nonce><wsu:Created>{creado}</wsu:Created>
</wsse:UsernameToken></wsse:Security></s:Header><s:Body>{cuerpo}</s:Body></s:Envelope>"""
    peticion = urllib.request.Request(url, sobre.encode(),
                                      {"Content-Type": "application/soap+xml; charset=utf-8"})
    with urllib.request.urlopen(peticion, timeout=15) as r:
        return r.read().decode(errors="replace")


def onvif(ip, usuario, clave, fin):
    pedir = ('<CreatePullPointSubscription xmlns="http://www.onvif.org/ver10/events/wsdl">'
             "<InitialTerminationTime>PT5M</InitialTerminationTime></CreatePullPointSubscription>")
    for puerto in PUERTOS_ONVIF:
        url = f"http://{ip}:{puerto}/onvif/device_service"
        try:
            servicios = soap(url, '<GetCapabilities xmlns="http://www.onvif.org/ver10/device/wsdl">'
                                  "<Category>All</Category></GetCapabilities>", usuario, clave)
            break
        except urllib.error.HTTPError as e:
            return decir("onvif", f"el puerto {puerto} rechaza la petición ({e.code}); revisa la contraseña ONVIF")
        except OSError:
            continue
    else:
        return decir("onvif", "no encuentro el servicio ONVIF en los puertos habituales")
    eventos = re.search(r"Events>.*?XAddr>(http[^<]+)<", servicios, re.S)
    if not eventos:
        return decir("onvif", f"hay ONVIF en el puerto {puerto}, pero sin servicio de eventos")
    try:
        respuesta = soap(eventos.group(1).strip(), pedir, usuario, clave)
        direccion = re.search(r"Address>(http[^<]+)<", respuesta).group(1).strip()
    except (OSError, AttributeError) as e:
        return decir("onvif", f"no deja suscribirse a los eventos: {e}")
    decir("onvif", f"suscrito a eventos (puerto {puerto})")
    while time.time() < fin:
        try:
            respuesta = soap(direccion, '<PullMessages xmlns="http://www.onvif.org/ver10/events/wsdl">'
                                        "<Timeout>PT5S</Timeout><MessageLimit>10</MessageLimit></PullMessages>",
                             usuario, clave)
        except OSError as e:
            decir("onvif", f"error al pedir eventos: {e}")
            time.sleep(3)
            continue
        for mensaje in re.findall(r"<[\w-]*:?NotificationMessage>.*?</[\w-]*:?NotificationMessage>", respuesta, re.S):
            tema = re.search(r"Topic[^>]*>([^<]+)<", mensaje)
            datos = re.findall(r'SimpleItem Name="([^"]+)" Value="([^"]*)"', mensaje)
            decir("onvif", f"{tema.group(1) if tema else 'evento'}  {datos}")


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ip = sys.argv[1]
    usuario = sys.argv[2] if len(sys.argv) > 2 else "admin"
    clave = getpass.getpass("Contraseña ONVIF (no se ve; Intro para saltar ONVIF): ")
    fin = time.time() + SEGUNDOS
    hilos = [threading.Thread(target=tuya, args=(ip, fin), daemon=True)]
    if clave:
        hilos.append(threading.Thread(target=onvif, args=(ip, usuario, clave, fin), daemon=True))
    print(f"\nEscuchando {SEGUNDOS} segundos. Sal del encuadre, espera 20 s y pasa por delante varias veces.\n")
    for hilo in hilos:
        hilo.start()
    for hilo in hilos:
        hilo.join(SEGUNDOS + 30)
    print("\nFin. Copia y pega todas las líneas en el chat.")


if __name__ == "__main__":
    main()
