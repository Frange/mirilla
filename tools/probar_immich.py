#!/usr/bin/env python3
"""Tests the Immich settings of a watcher: server reachable, API key accepted, permissions, and creates the album.
It never prints the API key.

Usage (from the project root):  python3 tools/probar_immich.py [path/to/immich.json]
"""
import json
import sys
import urllib.error
import urllib.request

path = sys.argv[1] if len(sys.argv) > 1 else "instalacion-casa/Mirilla-Windows/immich.json"
data = json.load(open(path, encoding="utf-8-sig"))
data = data.get("immich", data)
url, key, album = data["url"].rstrip("/"), data["api_key"], data.get("album", "Mirilla")
print(f"Immich: {url}   album: {album}   key: {len(key)} characters")
if "AQUÍ" in key or "IMMICH_API_KEY" in key or len(key) < 20:
    sys.exit("The API key still looks like the placeholder: put the real one in immich.json")


def call(method, endpoint, body=None):
    request = urllib.request.Request(url + endpoint, json.dumps(body).encode() if body is not None else None, method=method,
                                     headers={"x-api-key": key, "Accept": "application/json", "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=15) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode(errors="replace")[:300]
    except OSError as e:
        return None, str(e)


status, info = call("GET", "/api/server/ping")
print("1. Server:", "OK" if status == 200 else f"does not answer ({status}: {info})")
if status != 200:
    sys.exit("Check the URL and port (the Immich web address, usually :2283)")
status, info = call("GET", "/api/users/me")
print("2. API key:", f"accepted (user {info.get('name', '?')})" if status == 200 else f"REJECTED ({status}: {info})")
if status != 200:
    sys.exit("Create a new key in Immich: profile > Account settings > API keys")
status, albums = call("GET", "/api/albums")
print("3. List albums:", f"OK, {len(albums)} albums" if status == 200 else f"NOT ALLOWED ({status}: {albums}) -> the key needs album read permission")
if status == 200:
    found = next((a for a in albums if a.get("albumName") == album), None)
    if found:
        print(f"4. Album '{album}': already exists")
    else:
        status, info = call("POST", "/api/albums", {"albumName": album})
        print(f"4. Create album '{album}':", "created, look for it in Immich" if status in (200, 201) else f"NOT ALLOWED ({status}: {info}) -> the key needs album create permission")
