#!/usr/bin/env python3
"""Reads (never changes) the video settings the camera reports over ONVIF: codec, resolution, frame rate,
bitrate and keyframe interval of each stream.

Usage (from the project root):  python3 tools/leer_video.py CAMERA_IP [USER]
The ONVIF password (the same one used for the RTSP video) is asked for and never shown.
"""
import base64
import datetime
import getpass
import hashlib
import os
import re
import sys
import urllib.error
import urllib.request

PORTS = (5000, 80, 8000, 8080, 8899, 2020, 6688, 8999)


def soap(url, body, user, password):
    nonce = os.urandom(16)
    created = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    digest = base64.b64encode(hashlib.sha1(nonce + created.encode() + password.encode()).digest()).decode()
    oasis = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-"
    envelope = f"""<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Header>
<wsse:Security xmlns:wsse="{oasis}wssecurity-secext-1.0.xsd" xmlns:wsu="{oasis}wssecurity-utility-1.0.xsd">
<wsse:UsernameToken><wsse:Username>{user}</wsse:Username>
<wsse:Password Type="{oasis}username-token-profile-1.0#PasswordDigest">{digest}</wsse:Password>
<wsse:Nonce>{base64.b64encode(nonce).decode()}</wsse:Nonce><wsu:Created>{created}</wsu:Created>
</wsse:UsernameToken></wsse:Security></s:Header><s:Body>{body}</s:Body></s:Envelope>"""
    request = urllib.request.Request(url, envelope.encode(), {"Content-Type": "application/soap+xml; charset=utf-8"})
    with urllib.request.urlopen(request, timeout=15) as r:
        return r.read().decode(errors="replace")


def field(xml, name):
    match = re.search(rf"<[\w-]*:?{name}>([^<]*)<", xml)
    return match.group(1) if match else "?"


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ip = sys.argv[1]
    user = sys.argv[2] if len(sys.argv) > 2 else "admin"
    password = getpass.getpass("ONVIF password (hidden): ")
    capabilities = None
    for port in PORTS:
        try:
            capabilities = soap(f"http://{ip}:{port}/onvif/device_service",
                                '<GetCapabilities xmlns="http://www.onvif.org/ver10/device/wsdl"><Category>All</Category></GetCapabilities>',
                                user, password)
            break
        except urllib.error.HTTPError as e:
            sys.exit(f"Port {port} rejects the request ({e.code}); check the password")
        except OSError:
            continue
    if capabilities is None:
        sys.exit("ONVIF service not found")
    media = re.search(r"Media>.*?XAddr>(http[^<]+)<", capabilities, re.S).group(1).strip()
    xml = soap(media, '<GetVideoEncoderConfigurations xmlns="http://www.onvif.org/ver10/media/wsdl"/>', user, password)
    for block in re.findall(r"<[\w-]*:?Configurations[ >].*?</[\w-]*:?Configurations>", xml, re.S):
        print(f"- {field(block, 'Name')}: {field(block, 'Encoding')}, {field(block, 'Width')}x{field(block, 'Height')}, "
              f"max {field(block, 'FrameRateLimit')} fps, bitrate limit {field(block, 'BitrateLimit')} kbps, "
              f"keyframe every {field(block, 'GovLength')} frames, quality {field(block, 'Quality')}")


if __name__ == "__main__":
    main()
