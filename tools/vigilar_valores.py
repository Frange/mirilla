#!/usr/bin/env python3
"""Polls the camera every 2 seconds and prints every data point (DP) whose value changes.

Usage (from the project root):  bash tools/vigilar_valores.sh CAMERA_IP

Purpose: find out whether the camera updates any value when it detects motion, even if it does not
push a message. The local key is read from tuya_local.json and is never shown.
"""
import json
import os
import sys
import time

import tinytuya

SECONDS = 120


def short(value):
    text = str(value)
    return text if len(text) <= 80 else f"{text[:80]}… ({len(text)} chars)"


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    ip = sys.argv[1]
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    with open(os.path.join(root, "tuya_local.json")) as f:
        keys = json.load(f)
    camera = None
    for version in (3.5, 3.4, 3.3):
        candidate = tinytuya.Device(keys["device_id"], ip, keys["local_key"], version=version,
                                    connection_timeout=4, connection_retry_limit=1)
        status = candidate.status()
        if status and status.get("dps"):
            camera = candidate
            break
    if camera is None:
        sys.exit(f"The camera does not answer: {status}")
    camera.set_socketPersistent(True)
    print(f"\nConnected (version {version}). Watching {SECONDS} s: leave the frame, wait 20 s, then walk in front of the camera several times.\n", flush=True)
    last = status["dps"]
    end = time.time() + SECONDS
    while time.time() < end:
        time.sleep(2)
        now = camera.status()
        dps = (now or {}).get("dps")
        if not dps:
            print(f"{time.strftime('%H:%M:%S')}  no data: {now}", flush=True)
            continue
        for key in sorted(set(dps) | set(last), key=lambda k: int(k)):
            if dps.get(key) != last.get(key):
                print(f"{time.strftime('%H:%M:%S')}  dp {key}: {short(last.get(key))} -> {short(dps.get(key))}", flush=True)
        last = dps
    camera.close()
    print("\nDone. Paste all the lines in the chat.")


if __name__ == "__main__":
    main()
