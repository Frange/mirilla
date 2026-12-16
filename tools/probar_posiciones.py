#!/usr/bin/env python3
"""Tests the camera's saved positions (ONVIF presets).

Usage (from the project root):
  python3 tools/probar_posiciones.py CAMERA_IP            list the saved positions (read-only)
  python3 tools/probar_posiciones.py CAMERA_IP guardar NAME   save the current position (CHANGES the camera: adds a position)
  python3 tools/probar_posiciones.py CAMERA_IP ir TOKEN       move the camera to a saved position
The ONVIF password (the same one used for the RTSP video) is asked for and never shown.
"""
import getpass
import re
import sys
import urllib.error

from leer_video import PORTS, soap

PTZ = "http://www.onvif.org/ver20/ptz/wsdl"


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ip = sys.argv[1]
    action = sys.argv[2] if len(sys.argv) > 2 else "listar"
    argument = sys.argv[3] if len(sys.argv) > 3 else ""
    user = "admin"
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
    ptz = re.search(r"PTZ>.*?XAddr>(http[^<]+)<", capabilities, re.S)
    if not ptz:
        sys.exit("The camera does not announce an ONVIF PTZ service: saved positions are not available this way")
    ptz = ptz.group(1).strip()
    profiles = soap(media, '<GetProfiles xmlns="http://www.onvif.org/ver10/media/wsdl"/>', user, password)
    tokens = re.findall(r'Profiles[^>]*token="([^"]+)"', profiles)
    print(f"PTZ service: {ptz}  (profiles: {', '.join(tokens)})")
    nodes = None
    try:
        nodes = soap(ptz, f'<GetNodes xmlns="{PTZ}"/>', user, password)
        print("Presets supported (max):", (re.search(r"MaximumNumberOfPresets>([^<]*)<", nodes) or [None, "?"])[1])
    except Exception as e:
        print("GetNodes failed:", e)
    token = tokens[0]

    def call(body):
        try:
            return soap(ptz, body, user, password)
        except urllib.error.HTTPError as e:
            text = e.read().decode(errors="replace")
            reason = re.search(r"Text[^>]*>([^<]+)<", text)
            sys.exit(f"The camera answered {e.code}: {reason.group(1) if reason else text[:200]}")

    if action == "listar":
        xml = None
        for candidate in tokens:
            try:
                xml = soap(ptz, f'<GetPresets xmlns="{PTZ}"><ProfileToken>{candidate}</ProfileToken></GetPresets>', user, password)
                token = candidate
                print(f"Profile {candidate}: answers")
                break
            except urllib.error.HTTPError as e:
                reason = re.search(r"Text[^>]*>([^<]+)<", e.read().decode(errors="replace"))
                print(f"Profile {candidate}: {e.code} {reason.group(1) if reason else ''}")
        if xml is None:
            sys.exit("No profile accepts PTZ presets")
        presets = re.findall(r'<[\w-]*:?Preset [^>]*token="([^"]+)"[^>]*>(.*?)</[\w-]*:?Preset>', xml, re.S)
        if not presets:
            print("The camera answers but has no saved positions (or does not report them).")
        for token_, body in presets:
            name = re.search(r"Name>([^<]*)<", body)
            print(f"- token {token_}: {name.group(1) if name else '(no name)'}")
    elif action == "guardar":
        token = argument.split(":")[0] if ":" in argument else token
        argument = argument.split(":")[-1]
        xml = call(f'<SetPreset xmlns="{PTZ}"><ProfileToken>{token}</ProfileToken><PresetName>{argument or "Mirilla"}</PresetName></SetPreset>')
        print("Saved:", re.search(r"PresetToken>([^<]*)<", xml).group(1) if "PresetToken" in xml else xml[:200])
    elif action == "ir":
        call(f'<GotoPreset xmlns="{PTZ}"><ProfileToken>{token}</ProfileToken><PresetToken>{argument}</PresetToken></GotoPreset>')
        print("The camera is moving to the position.")
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
