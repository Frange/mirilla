#!/usr/bin/env python3
"""Guarda en casa la copia cifrada de las claves de Mirilla. Solo biblioteca estándar.

GET /mirilla devuelve la copia; PUT /mirilla la sustituye. Solo atiende a la red local.
El contenido llega ya cifrado: este servicio no conoce la frase ni las claves.

Uso: python3 llavero.py [puerto]
"""
import ipaddress
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

FICHERO = os.path.join(os.path.dirname(os.path.abspath(__file__)), "claves.mirilla")
MAXIMO = 64 * 1024


class Llavero(BaseHTTPRequestHandler):
    timeout = 10

    def permitido(self):
        ip = ipaddress.ip_address(self.client_address[0])
        if not ip.is_private:
            self.send_error(403)
        elif self.path != "/mirilla":
            self.send_error(404)
        else:
            return True
        return False

    def responder(self, codigo, cuerpo=b""):
        self.send_response(codigo)
        self.send_header("Content-Length", str(len(cuerpo)))
        self.end_headers()
        self.wfile.write(cuerpo)

    def do_GET(self):
        if not self.permitido():
            return
        try:
            with open(FICHERO, "rb") as f:
                self.responder(200, f.read())
        except FileNotFoundError:
            self.responder(404)

    def do_PUT(self):
        if not self.permitido():
            return
        largo = int(self.headers.get("Content-Length") or 0)
        if not 0 < largo <= MAXIMO:
            return self.responder(413)
        cuerpo = self.rfile.read(largo)
        try:
            if json.loads(cuerpo).get("app") != "mirilla":
                raise ValueError
        except (ValueError, AttributeError):
            return self.responder(400)
        temporal = FICHERO + ".tmp"
        with os.fdopen(os.open(temporal, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as f:
            f.write(cuerpo)
        os.replace(temporal, FICHERO)
        self.responder(204)


if __name__ == "__main__":
    HTTPServer(("0.0.0.0", int(sys.argv[1]) if len(sys.argv) > 1 else 8770), Llavero).serve_forever()
