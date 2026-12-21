#!/usr/bin/env python3
"""Mirilla watcher: listens to the camera on the local network and, when it detects motion or a person,
takes a photo, stores it, uploads it to Immich (optional) and sends a push notification to the phones.

Runs on an always-on computer (primary) and, optionally, on a Raspberry Pi that only takes over while the
primary does not answer (standby). Only one of them listens to the camera at a time.

Usage: python vigilante.py [--config config.json]
"""
import argparse
import base64
import datetime
import ipaddress
import hashlib
import hmac
import json
import logging
import os
import re
import socket
import secrets
import shutil
import subprocess
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import requests
import tinytuya

log = logging.getLogger("vigilante")
HERE = Path(__file__).resolve().parent
EVENT_DP = "127"  # event_linkage: type of the last detection ("motion" or "human")
TITLES = {"motion": "Se ha detectado movimiento", "human": "Se ha detectado una persona"}


VERSION = "1.33.3"

# Settings the admin page may change; they are saved in options.json next to config.json (the copy of the last version is options.json.bak)
EDITABLE = {
    "name": ("text", None, None),
    "quiet_seconds": ("int", 0, 3600),
    "photo_delay_seconds": ("int", 0, 30),
    "clip_seconds": ("int", 0, 300),
    "keep_photo_days": ("int", 0, 3650),
    "keep_video_days": ("int", 0, 3650),
    "immich_keep_photo_days": ("int", 0, 3650),
    "immich_keep_video_days": ("int", 0, 3650),
    "takeover_after_seconds": ("int", 20, 3600),
    "snapshot_stream": ("choice", ("stream0", "stream1"), None),
    "clip_stream": ("choice", ("stream0", "stream1"), None),
    "home_mode": ("int", 0, 1),
    "corner_pan_s": ("int", 1, 60),
    "corner_tilt_s": ("int", 1, 30),
    "home_right_ms": ("int", 0, 30000),
    "home_down_ms": ("int", 0, 30000),
    "remote_view_minutes": ("int", 0, 120),
    "admin_view_minutes": ("int", 0, 120),
    "admin_autoplay": ("int", 0, 1),
    "loading_delay_seconds": ("int", 0, 60),
    "auto_home": ("int", 0, 1),
    "away_seconds": ("int", 60, 3600),
    "scan_seconds": ("int", 5, 300),
    "unsure_seconds": ("int", 5, 600),
    "recheck_after": ("int", 3, 120),
    "recheck_tries": ("int", 2, 30),
    "test_until": ("int", 0, 4102444800),
    "force_home_until": ("int", 0, 4102444800),
    "photo_burst": ("int", 1, 6),
    "immich_photos": ("int", 0, 1),
    "immich_videos": ("int", 0, 1),
}


KEEP_EVENTS = 6  # the admin page shows (and the server remembers) the last alerts

# Data points the desktop apps may write through the server (what the app's buttons and drag-to-move use)
WRITABLE_DPS = {101, 105, 106, 107, 108, 116, 119, 134, 139, 140, 150, 159, 160, 161, 170}

# Switches the admin page may flip on the camera: tile -> (data point, kind). Nothing else can be written.
CAMERA_TILES = {"privacy": (105, "bool"), "tracking": (161, "bool"), "sensitivity": (106, "cycle3"), "sound": (139, "bool"),
                "hearing": (140, "cycle2"), "siren": (159, "pulse"), "speaker": (160, "volume"), "homepos": (0, "home"), "homecorner": (0, "corner"),
                "night": (108, "cycle3"), "motion": (134, "bool"), "people": (170, "bool"), "record": (150, "bool"), "indicator": (101, "bool"), "wdr": (107, "bool")}

# Shared by all servers (kept the same everywhere); the rest (name, video length, days kept...) depends on each machine
SYNC_KEYS = ("unsure_seconds", "recheck_after", "recheck_tries", "admin_autoplay", "force_home_until", "quiet_seconds", "photo_delay_seconds", "snapshot_stream", "clip_stream", "home_mode", "corner_pan_s", "corner_tilt_s", "home_right_ms", "home_down_ms", "remote_view_minutes", "admin_view_minutes", "loading_delay_seconds", "auto_home", "away_seconds", "scan_seconds", "test_until", "photo_burst", "immich_photos", "immich_videos")


_SAVE_LOCK = threading.Lock()


def write_atomic(path, text):
    """Writes through a temporary file and renames it: two threads (or a crash) can never leave a half-written file."""
    path = Path(path)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(text, encoding="utf-8")
    os.replace(tmp, path)


def save_options(cfg):
    """Writes every option (shared and local) to options.json, keeping the previous version as options.json.bak."""
    path = Path(cfg["_settings_path"])
    data = {k: cfg[k] for k in EDITABLE if k in cfg}
    data["_updated"] = cfg.get("_updated", 0)
    with _SAVE_LOCK:
        if path.exists():
            shutil.copyfile(path, str(path) + ".bak")
        write_atomic(path, json.dumps(data, indent=2, ensure_ascii=False))


def validate_settings(data):
    """Returns (clean values, error text)."""
    clean = {}
    for key, value in data.items():
        if key not in EDITABLE:
            continue
        kind, low, high = EDITABLE[key]
        if kind == "int":
            try:
                value = int(value)
            except (TypeError, ValueError):
                return None, f"{key}: debe ser un número"
            if not (low <= value <= high):
                return None, f"{key}: entre {low} y {high}"
        elif kind == "choice":
            if value not in low:
                return None, f"{key}: valor no válido"
        else:
            value = str(value).strip()[:40]
            if not value:
                return None, f"{key}: no puede estar vacío"
        clean[key] = value
    return clean, None


def load_config(path):
    cfg = json.loads(Path(path).read_text(encoding="utf-8-sig"))
    ddns = Path(path).with_name("ddns.json")  # optional and private: remote access (WireGuard) settings, never in git
    if ddns.exists():
        cfg["ddns"] = json.loads(ddns.read_text(encoding="utf-8-sig"))
    extra = Path(path).with_name("immich.json")  # optional, kept apart from config.json: it holds the Immich API key
    if extra.exists():
        data = json.loads(extra.read_text(encoding="utf-8-sig"))
        cfg["immich"] = data.get("immich", data)
    cfg["_settings_path"] = str(Path(path).with_name("options.json"))
    overrides = Path(cfg["_settings_path"])
    old = Path(path).with_name("settings.json")   # the name used by earlier versions
    if old.exists() and not overrides.exists():
        old.rename(overrides)
    if overrides.exists():
        clean, _ = validate_settings(json.loads(overrides.read_text(encoding="utf-8-sig")))
        cfg.update(clean or {})
        cfg["_updated"] = float(json.loads(overrides.read_text(encoding="utf-8-sig")).get("_updated", 0))
    cfg.setdefault("_updated", 0.0)
    cfg.setdefault("peers", [])
    cfg.setdefault("port", 8771)
    cfg.setdefault("admin_port", 8081)       # a second port with the same server, easy to remember for the admin page (0 = off)
    cfg.setdefault("name", "casa")            # shown in the notification: which server sent it
    cfg.setdefault("photos_dir", str(HERE / "fotos"))
    old_keep = cfg.get("keep_days", 90)  # one setting used to cover photos and videos alike
    cfg.setdefault("keep_photo_days", old_keep)  # days photos stay on this server (0 = never delete)
    cfg.setdefault("keep_video_days", old_keep)  # days videos stay on this server (0 = never delete)
    cfg.setdefault("immich_keep_photo_days", 0)  # days photos Mirilla uploaded stay in Immich (0 = never; deleted ones go to Immich's trash)
    cfg.setdefault("immich_keep_video_days", 0)  # same for videos
    cfg.setdefault("photo_delay_seconds", 2)  # wait this long after the detection before taking the photo
    cfg.setdefault("quiet_seconds", 60)       # minimum time between alerts
    cfg.setdefault("snapshot_stream", "stream0")
    cfg.setdefault("clip_stream", "stream0")
    cfg.setdefault("home_mode", 0)
    cfg.setdefault("photo_burst", 3)  # photos taken one second apart; only the sharpest is kept, sent and uploaded (1 = just one)
    cfg.setdefault("auto_home", 1)  # alerts follow presence: any phone at home -> Home mode ON, nobody at home -> OFF
    cfg.setdefault("unsure_seconds", 30)  # silence before a phone shows "At home (?)"
    cfg.setdefault("recheck_after", 8)  # silence before the server insists asking a phone
    cfg.setdefault("recheck_tries", 12)  # how many questions that insistence makes
    cfg.setdefault("scan_seconds", 10)  # how often both servers check which phones are at home
    cfg.setdefault("away_seconds", 90)
    cfg["away_seconds"] = max(60, int(cfg["away_seconds"]))  # seconds without any sign of a phone (ping or app) before it counts as away
    cfg.setdefault("force_home_until", 0)  # "at home" forced (no alerts) until this epoch second
    cfg.setdefault("test_until", 0)  # test mode (alerts forced ON) until this epoch second
    cfg.setdefault("corner_pan_s", 13)      # seconds the app turns left / up to reach the top-left corner
    cfg.setdefault("corner_tilt_s", 5)
    cfg.setdefault("home_right_ms", 5900)   # base position: time to the right of the top-left corner...
    cfg.setdefault("home_down_ms", 6500)    # ...and downwards; the app reads these
    cfg.setdefault("admin_autoplay", 1)  # whether the admin pages start the live video when opened (the Stop / Play button sets it for both)
    cfg.setdefault("admin_view_minutes", 5)   # the admin page stops its live video after this many minutes (0 = no limit)
    cfg.setdefault("loading_delay_seconds", 5)  # the "Connecting…" message shows only after this many seconds without video
    cfg.setdefault("remote_view_minutes", 5)  # video limit when the app is away from home (0 = no limit)
    cfg.setdefault("immich_photos", 1)
    cfg.setdefault("immich_videos", 1)
    cfg.setdefault("takeover_after_seconds", 120)
    cfg["camera"].setdefault("rtsp_port", 8554)
    return cfg


class Tokens:
    """Phones registered to receive alerts: token -> {name, enabled, seen, changed, deleted}.

    Every change is stamped with `changed`; forgotten phones stay as `deleted` so the other server learns about it.
    """

    def __init__(self, path):
        self.path = Path(path)
        self.lock = threading.Lock()
        data = json.loads(self.path.read_text()) if self.path.exists() else {}
        if isinstance(data, list):  # older format: just a list of tokens
            data = {t: {"name": "Phone", "enabled": True, "seen": ""} for t in data}
        self.items = data

    def _save(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        write_atomic(self.path, json.dumps(self.items))

    @staticmethod
    def ident(token):
        return hashlib.sha1(token.encode()).hexdigest()[:12]

    def add(self, token, name="Phone", app="", kind=""):
        with self.lock:
            entry = self.items.get(token)
            if entry is None or entry.get("deleted"):
                entry = self.items[token] = {"name": name, "enabled": True, "seen": "", "changed": time.time()}
            entry["name"] = name or entry["name"]
            if app:
                entry["app"] = app
            if kind:
                entry["kind"] = kind  # "desktop" for the Mac / Windows apps: listed, but they get no pushes and do not count as someone at home
            entry["seen"] = datetime.datetime.now().astimezone().strftime("%Y-%m-%d %H:%M")
            self._save()

    def remove(self, token):
        with self.lock:
            if token in self.items:
                self.items[token].update(deleted=True, changed=time.time())
                self._save()

    def all(self):
        """Tokens of the phones that may receive alerts."""
        with self.lock:
            return [t for t, e in self.items.items() if e.get("enabled", True) and not e.get("deleted") and not e.get("blocked") and e.get("kind") != "desktop"]

    def listing(self):
        with self.lock:
            return [{"id": self.ident(t), "name": e.get("name", "Phone"), "alias": e.get("alias", ""), "enabled": e.get("enabled", True), "blocked": bool(e.get("blocked")),
                     "debug": bool(e.get("debug")), "watch": bool(e.get("watch", True)), "kind": e.get("kind", ""), "seen": e.get("seen", ""), "app": e.get("app", "")}
                    for t, e in self.items.items() if not e.get("deleted")]

    def set_field(self, ident, key, value, stamp=True):
        with self.lock:
            changed = False
            for t, e in self.items.items():
                if self.ident(t) == ident and e.get(key) != value:
                    e[key] = value
                    changed = True
                    if stamp:
                        e["changed"] = time.time()
            if changed:  # the apps ask every few seconds: no need to rewrite the file each time
                self._save()

    def get_field(self, ident, key, default=None):
        with self.lock:
            return next((e.get(key, default) for t, e in self.items.items() if self.ident(t) == ident), default)

    def debug_tokens(self):
        with self.lock:
            return [t for t, e in self.items.items() if e.get("debug") and e.get("enabled", True) and not e.get("deleted") and not e.get("blocked") and e.get("kind") != "desktop"]

    def blocked_names(self):
        with self.lock:
            return {e.get("name") for e in self.items.values() if e.get("blocked") and not e.get("deleted")}

    def set_enabled(self, ident, enabled):
        with self.lock:
            for t, e in self.items.items():
                if self.ident(t) == ident:
                    e.update(enabled=enabled, changed=time.time())
            self._save()

    def forget(self, ident):
        with self.lock:
            for t, e in self.items.items():
                if self.ident(t) == ident:
                    e.update(deleted=True, changed=time.time())
            self._save()

    def export(self):
        with self.lock:
            return [dict(e, token=t) for t, e in self.items.items()]

    def merge(self, entries):
        """Takes what the other server knows when it is newer than what this one knows."""
        with self.lock:
            changed = False
            for entry in entries:
                token = str(entry.get("token", ""))
                if not (20 < len(token) < 400):
                    continue
                mine = self.items.get(token)
                if mine is None or float(entry.get("changed", 0)) > float(mine.get("changed", 0)):
                    self.items[token] = {k: entry[k] for k in ("name", "enabled", "seen", "changed", "deleted", "app", "alias", "blocked", "debug", "kind", "watch") if k in entry}
                    changed = True
            if changed:
                self._save()
            return changed


class Fcm:
    """Firebase Cloud Messaging (HTTP v1) with a service account."""

    def __init__(self, service_account_path):
        from google.oauth2 import service_account
        scopes = ["https://www.googleapis.com/auth/firebase.messaging"]
        self.creds = service_account.Credentials.from_service_account_file(service_account_path, scopes=scopes)
        self.project = json.loads(Path(service_account_path).read_text())["project_id"]
        self.lock = threading.Lock()

    def _bearer(self):
        from google.auth.transport.requests import Request
        with self.lock:
            if not self.creds.valid:
                self.creds.refresh(Request())
            return self.creds.token

    def send(self, token, data):
        """True if sent; False if the token is no longer valid (the phone uninstalled the app)."""
        body = {"message": {"token": token, "android": {"priority": "HIGH"}, "data": data}}
        r = requests.post(
            f"https://fcm.googleapis.com/v1/projects/{self.project}/messages:send",
            headers={"Authorization": f"Bearer {self._bearer()}"}, json=body, timeout=15,
        )
        if r.status_code == 200:
            return True
        log.warning("FCM answered %s: %s", r.status_code, " ".join(r.text.split())[:400])
        # Only forget a phone when Google says its address no longer exists
        if r.status_code == 404 or "UNREGISTERED" in r.text:
            return False
        return True


class Immich:
    def __init__(self, url, api_key, album):
        self.url = url.rstrip("/")
        self.headers = {"x-api-key": api_key, "Accept": "application/json"}
        self.album = album
        self.album_id = None

    def _album(self):
        if self.album_id:
            return self.album_id
        albums = requests.get(f"{self.url}/api/albums", headers=self.headers, timeout=15).json()
        found = next((a for a in albums if a.get("albumName") == self.album), None)
        if not found:
            found = requests.post(f"{self.url}/api/albums", headers=self.headers, json={"albumName": self.album}, timeout=15).json()
        self.album_id = found["id"]
        return self.album_id

    def upload(self, path, taken, mime="image/jpeg"):
        stamp = taken.isoformat()
        with open(path, "rb") as f:
            r = requests.post(
                f"{self.url}/api/assets", headers=self.headers, timeout=60,
                data={"deviceAssetId": f"mirilla-{path.stem}", "deviceId": "mirilla", "fileCreatedAt": stamp, "fileModifiedAt": stamp},
                files={"assetData": (path.name, f, mime)},
            )
        r.raise_for_status()
        asset = r.json()["id"]
        requests.put(f"{self.url}/api/albums/{self._album()}/assets", headers=self.headers, json={"ids": [asset]}, timeout=15).raise_for_status()

    def purge(self, photo_days, video_days):
        """Sends to Immich's trash the photos / videos this program uploaded (its own album, its own device id) that are older than the given days (0 = keep)."""
        r = requests.get(f"{self.url}/api/albums/{self._album()}", headers=self.headers, timeout=30)
        r.raise_for_status()
        now = datetime.datetime.now(datetime.timezone.utc)
        old = []
        album = r.json()
        if "assets" not in album:
            raise RuntimeError("this Immich version does not list the album's assets")
        for a in album["assets"]:
            if a.get("deviceId") != "mirilla" or not str(a.get("deviceAssetId", "")).startswith("mirilla-"):
                continue  # never touch anything somebody else put in the album
            try:
                taken = datetime.datetime.fromisoformat(str(a.get("fileCreatedAt", "")).replace("Z", "+00:00"))
            except ValueError:
                continue
            if taken.tzinfo is None:
                taken = taken.replace(tzinfo=datetime.timezone.utc)
            days = video_days if str(a.get("type", "")).upper() == "VIDEO" else photo_days
            if days and taken < now - datetime.timedelta(days=days):
                old.append(a["id"])
        for i in range(0, len(old), 100):
            requests.delete(f"{self.url}/api/assets", headers=self.headers, json={"ids": old[i:i + 100], "force": False}, timeout=60).raise_for_status()
        return len(old)


class Wg:
    """Remote access for the apps: gives each app that registered at home its own peer in the WireGuard container.

    Only adds peers of its own (IPs from `first_host`); the peers that were already there are never touched.
    The list is kept in wg_peers.json and re-applied every minute, so it survives a restart of the container.
    """

    def __init__(self, settings, store):
        self.cfg = settings
        self.store = Path(store)
        self.lock = threading.Lock()
        self.peers = json.loads(self.store.read_text(encoding="utf-8")) if self.store.exists() else []
        self._pub = None

    def _save(self):
        write_atomic(self.store, json.dumps(self.peers, indent=2))

    def _wg(self, *args):
        c = self.cfg
        # "native": WireGuard installed on the machine itself (Linux, via sudo); otherwise it runs in a Docker container
        cmd = ["sudo", "-n", "wg", *args] if c.get("native") else [c.get("docker", "docker"), "exec", c.get("container", "wireguard"), "wg", *args]
        done = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
        if done.returncode != 0:
            raise RuntimeError(f"wg {args[0]}: {done.stderr.strip()[-200:]}")
        return done.stdout

    @property
    def interface(self):
        return self.cfg.get("interface", "wg0")

    def server_key(self):
        if self._pub is None:
            self._pub = self._wg("show", self.interface, "public-key").strip()
        return self._pub

    @staticmethod
    def ident(pub):
        return hashlib.sha1(pub.encode()).hexdigest()[:12]

    @staticmethod
    def valid_key(pub):
        try:
            return len(base64.b64decode(pub, validate=True)) == 32 and len(pub) == 44
        except Exception:
            return False

    def _apply(self, peer):
        self._wg("set", self.interface, "peer", peer["pub"], "allowed-ips", peer["ip"] + "/32")
        # Docker's wg0 has a /32 address, so replies need an explicit route to each phone (the native one has a /24)
        if not self.cfg.get("native"):
            c = self.cfg
            subprocess.run([c.get("docker", "docker"), "exec", c.get("container", "wireguard"), "ip", "route", "replace",
                            peer["ip"] + "/32", "dev", self.interface], capture_output=True, text=True, timeout=20)

    def register(self, name, pub, phone=""):
        """Adds (or finds) the peer of an app. Returns the configuration the app needs, or raises ValueError."""
        if not self.valid_key(pub):
            raise ValueError("bad key")
        with self.lock:
            peer = next((p for p in self.peers if p["pub"] == pub), None)
            if peer is None:
                active = [p for p in self.peers if not p.get("deleted")]
                if len(active) >= int(self.cfg.get("max_peers", 20)):
                    raise ValueError("too many devices")
                prefix = self.cfg["subnet"]  # from ddns.json (private)
                used = {p["ip"] for p in self.peers}
                host = next(h for h in range(int(self.cfg.get("first_host", 20)), 250) if f"{prefix}.{h}" not in used)
                peer = {"pub": pub, "ip": f"{prefix}.{host}", "created": time.time()}
                self.peers.append(peer)
            peer.update(name=str(name)[:40] or "Phone", deleted=False)
            if phone:
                peer["phone"] = str(phone)[:20]  # which phone this tunnel belongs to (two phones can share a model name)
            self._apply(peer)
            self._save()
        return {"endpoint": f"{self.cfg['endpoint']}:{self.cfg.get('port', 51820)}", "server_key": self.server_key(),
                "address": peer["ip"] + "/32", "allowed": self.cfg.get("allowed_ips", ["192.168.1.0/24"])}

    def revoke(self, ident):
        with self.lock:
            for p in self.peers:
                if self.ident(p["pub"]) == ident and not p.get("deleted"):
                    try:
                        self._wg("set", self.interface, "peer", p["pub"], "remove")
                    except RuntimeError as e:
                        log.warning("Could not remove a peer: %s", e)
                    p["deleted"] = True
            self._save()

    def revoke_phone(self, phone, name=""):
        """Removes the tunnel of a phone: by its id, or by model name for tunnels made before the id was sent."""
        with self.lock:
            for p in self.peers:
                mine = p.get("phone") == phone or (not p.get("phone") and name and p.get("name") == name)
                if mine and not p.get("deleted"):
                    try:
                        self._wg("set", self.interface, "peer", p["pub"], "remove")
                    except RuntimeError as e:
                        log.warning("Could not remove a peer: %s", e)
                    p["deleted"] = True
            self._save()

    def listing(self):
        """The tunnels and when each was last used. Asking WireGuard can take seconds (Docker), so the answer is kept
        for a while and refreshed in the background: the admin page never waits for it."""
        age = time.time() - getattr(self, "_listed_at", 0)
        if age > 15 and not getattr(self, "_listing_busy", False):
            self._listing_busy = True

            def refresh():
                try:
                    self._listed = self._listing()
                    self._listed_at = time.time()
                finally:
                    self._listing_busy = False
            worker = threading.Thread(target=refresh, daemon=True)
            worker.start()
            if not hasattr(self, "_listed"):
                worker.join(12)  # the very first time there is nothing to show yet
        fresh = time.time() - getattr(self, "_listed_at", time.time())
        return [dict(p, seen=None if p["seen"] is None else int(p["seen"] + fresh)) for p in getattr(self, "_listed", [])]

    def _listing(self):
        try:
            shakes = {}
            for line in self._wg("show", self.interface, "latest-handshakes").splitlines():
                key, _, when = line.partition("\t")
                shakes[key] = int(when or 0)
        except Exception:
            shakes = {}
        try:
            ends = {}
            for line in self._wg("show", self.interface, "endpoints").splitlines():
                key, _, where = line.partition("\t")
                ends[key] = where.rsplit(":", 1)[0].strip("[]") if where and where != "(none)" else ""
        except Exception:
            ends = {}
        now = time.time()
        return [{"id": self.ident(p["pub"]), "name": p.get("name", ""), "phone": p.get("phone", ""), "ip": p["ip"], "from": ends.get(p["pub"], ""),
                 "seen": int(now - shakes[p["pub"]]) if shakes.get(p["pub"]) else None}
                for p in self.peers if not p.get("deleted")]

    def reconcile(self):
        """Puts every active peer back (idempotent), e.g. after the container was recreated."""
        while True:
            try:
                with self.lock:
                    for p in self.peers:
                        if not p.get("deleted"):
                            self._apply(p)
            except Exception as e:
                log.warning("WireGuard not available: %s", e)
            time.sleep(60)


class Vigilante:
    def __init__(self, cfg):
        self.cfg = cfg
        self.photos = Path(cfg["photos_dir"])
        self.photos.mkdir(parents=True, exist_ok=True)
        self.tokens = Tokens(HERE / "data" / "tokens.json")
        self.fcm = Fcm(cfg["fcm"]["service_account"])
        self.tuya_version, self.camera_lock, self.camera_cache = 3.5, threading.Lock(), (0, {}, False)
        self.origins = {}
        self.phone_ips = {}   # phone id -> last LAN address it was seen at (kept in data/presence.json)
        self.last_home = {}   # phone id -> last time it showed a sign of life at home (app call or ping)
        self.phone_macs = {}  # phone id -> hardware address (so a phone is found again even if the router gives it another IP)
        self.link_t = {}      # phone id -> when its address / hardware address was last learnt (the newest link wins between servers)
        self.scan_lock = threading.Lock()      # one presence check at a time
        self.presence_lock = threading.Lock()
        self._sweep_at = 0
        self.gone = {}  # phone id -> when a thorough check found it missing
        self.peer_gone = {}   # the same, as found by the other server
        self.peer_seen = 0    # when the other server last answered a sync
        self.mac_first = {}  # hardware address -> when it was first seen on the network
        self.scan_done = 0    # when the last presence check finished
        self.conn = {}        # phone id -> {"t": last time it talked to a server, "how": "Wifi de casa" | "Túnel · server"}
        self.pstate = {}      # phone id -> "home" | "tunnel" | "away" (to notice changes)
        self._presence_saved = 0
        self.presence_file = HERE / "data" / "presence.json"
        try:
            saved = json.loads(self.presence_file.read_text(encoding="utf-8"))
            self.phone_ips, self.conn, self.last_home = saved.get("ips", {}), saved.get("conn", {}), saved.get("home", {})
            self.phone_macs = saved.get("macs", {})
            self.mac_first = saved.get("first", {})
            self.link_t = saved.get("link", {})
        except Exception:
            pass
        self.home_busy = 0
        self.ptz_pos = None   # [right ms, down ms] from the corner, while known
        self.live_lock = threading.Lock()  # one live view at a time (the camera allows few RTSP sessions)
        self.unlock_fails = {}
        self.wg = Wg(cfg["ddns"], Path(cfg["_settings_path"]).with_name("wg_peers.json")) if cfg.get("ddns") else None
        im = cfg.get("immich")
        self.immich = Immich(im["url"], im["api_key"], im.get("album", "Mirilla")) if im else None
        self.active = threading.Event()   # set while this machine is the one listening to the camera
        self.last_alert = 0.0
        self.clip_lock = threading.Lock()
        self.pause_until = 0.0  # the app moves the camera: its own movement is not an event
        self.events_file = Path(cfg["_settings_path"]).with_name("events.json")  # the last alerts survive a restart
        try:
            self.recent = json.loads(self.events_file.read_text(encoding="utf-8"))[-KEEP_EVENTS:]
        except Exception:
            self.recent = []

    # ---- events -------------------------------------------------------------------------------
    def on_event(self, kind):
        now = time.time()
        if now < self.pause_until:
            return
        if now - self.last_alert < self.cfg["quiet_seconds"]:
            return
        self.last_alert = now
        threading.Thread(target=self.handle, args=(kind,), daemon=True).start()

    def handle(self, kind):
        if self.cfg.get("home_mode"):
            log.info("Home mode on: no photo, no video, no upload, no push (%s)", kind)
            return
        taken = datetime.datetime.now().astimezone()
        folder = self.photos / taken.strftime("%Y-%m-%d")
        folder.mkdir(parents=True, exist_ok=True)
        # The video starts right now, in parallel: it must not wait for the photo delay, the photo, the push or the upload
        threading.Thread(target=self.clip, args=(folder, taken), daemon=True).start()
        time.sleep(float(self.cfg["photo_delay_seconds"]))  # the person is usually still entering the frame
        path = folder / f"{taken.strftime('%H-%M-%S')}_{secrets.token_hex(3)}.jpg"
        try:
            self.snapshot(path)
        except Exception as e:  # the alert goes out even without a photo
            log.warning("No photo: %s", e)
            path = None
        data = {"event": kind, "title": TITLES.get(kind, kind), "date": taken.strftime("%d/%m/%Y"), "time": taken.strftime("%H:%M:%S"), "server": self.cfg["public_url"], "origin": self.cfg["name"]}
        if path:
            data["photo"] = "/photo/" + path.relative_to(self.photos).as_posix()
            thumb = self.thumbnail(path)
            log.info("Photo %s, preview %s bytes", path.name, len(thumb) if thumb else 0)
            if thumb:
                data["thumb"] = thumb  # a tiny copy inside the push, so the phone shows something even away from home
        self.recent = (self.recent + [data])[-KEEP_EVENTS:]
        try:
            write_atomic(self.events_file, json.dumps([{k: x for k, x in e.items() if k != "thumb"} for e in self.recent], ensure_ascii=False))
        except Exception as e:
            log.warning("Could not save the alert list: %s", e)
        self.notify(data)
        if path and self.immich and self.cfg.get("immich_photos", 1):
            try:
                self.immich.upload(path, taken)
            except Exception as e:
                log.warning("Immich upload failed: %s", e)

    def thumbnail(self, path):
        """A very small JPEG as base64: a push message can carry at most ~4 KB in total."""
        for width, quality in ((192, 10), (160, 14), (144, 18), (128, 22), (112, 26), (96, 30)):
            try:
                cmd = [self.cfg.get("ffmpeg", "ffmpeg"), "-y", "-loglevel", "error", "-i", str(path), "-vf", f"scale={width}:-2",
                       "-frames:v", "1", "-q:v", str(quality), "-f", "mjpeg", "pipe:1"]
                jpeg = subprocess.run(cmd, timeout=20, check=True, capture_output=True).stdout
            except Exception as e:
                log.warning("No thumbnail: %s", e)
                return None
            encoded = base64.b64encode(jpeg).decode()
            if len(encoded) <= 2800:
                return encoded
        return None

    def rtsp_url(self, stream):
        c = self.cfg["camera"]
        auth = f"{urllib.parse.quote(c['rtsp_user'], safe='')}:{urllib.parse.quote(c['rtsp_password'], safe='')}"
        return f"rtsp://{auth}@{c['host']}:{c['rtsp_port']}/{stream}"

    def record_clip(self, out):
        """Records clip_seconds of video as a copy of the camera stream (no re-encoding, almost no CPU)."""
        seconds = int(self.cfg["clip_seconds"])
        source = self.cfg.get("clip_source") or self.rtsp_url(self.cfg.get("clip_stream", "stream0"))
        cmd = [self.cfg.get("ffmpeg", "ffmpeg"), "-y", "-loglevel", "error"]
        if source.startswith("rtsp"):
            cmd += ["-rtsp_transport", "tcp"]
        cmd += ["-i", source, "-t", str(seconds), "-c:v", "copy", "-c:a", "aac", "-movflags", "+faststart", str(out)]
        done = subprocess.run(cmd, timeout=seconds + 45, capture_output=True)
        if done.returncode != 0 or not out.exists() or out.stat().st_size == 0:
            raise RuntimeError(f"ffmpeg exit {done.returncode}: {done.stderr.decode(errors='replace').strip()[-400:]}")

    def clip(self, folder, taken):
        """After the photo alert: a short video, saved and sent to Immich. One at a time."""
        if not int(self.cfg.get("clip_seconds", 0)) or not self.clip_lock.acquire(blocking=False):
            return
        try:
            path = folder / f"{taken.strftime('%H-%M-%S')}_{secrets.token_hex(3)}.mp4"
            self.record_clip(path)
            log.info("Clip %s (%d KB)", path.name, path.stat().st_size // 1024)
            if self.immich and self.cfg.get("immich_videos", 1):
                self.immich.upload(path, taken, "video/mp4")
        except Exception as e:
            log.warning("No clip: %s", e)
        finally:
            self.clip_lock.release()

    def snapshot(self, out):
        """One photo, or a short burst of which the sharpest is kept (a blurred frame compresses smaller, so the biggest JPEG wins)."""
        n = int(self.cfg.get("photo_burst", 3))
        if n > 1:
            try:
                source = self.cfg.get("snapshot_source") or self.rtsp_url(self.cfg["snapshot_stream"])
                cmd = [self.cfg.get("ffmpeg", "ffmpeg"), "-y", "-loglevel", "error"]
                if source.startswith("rtsp"):
                    cmd += ["-rtsp_transport", "tcp"]
                cmd += ["-i", source, "-vf", "fps=1", "-frames:v", str(n), "-q:v", "3", str(out.with_name(f"{out.stem}.burst%d.jpg"))]
                subprocess.run(cmd, timeout=30 + n * 2, capture_output=True)
                # ffmpeg numbers the files from 1
                found = [out.with_name(f"{out.stem}.burst{i}.jpg") for i in range(1, n + 1)]
                found = [f for f in found if f.exists() and f.stat().st_size > 0]
                if found:
                    best = max(found, key=lambda f: f.stat().st_size)
                    best.replace(out)
                    log.info("Sharpest of %s photos kept", len(found))
                    return
            except Exception as e:
                log.warning("Photo burst failed, taking a single photo: %s", e)
            finally:
                for f in [out.with_name(f"{out.stem}.burst{i}.jpg") for i in range(0, n + 1)]:
                    f.unlink(missing_ok=True)
        self.snapshot_one(out)

    def snapshot_one(self, out):
        source = self.cfg.get("snapshot_source") or self.rtsp_url(self.cfg["snapshot_stream"])
        cmd = [self.cfg.get("ffmpeg", "ffmpeg"), "-y", "-loglevel", "error"]
        if source.startswith("rtsp"):
            cmd += ["-rtsp_transport", "tcp"]
        cmd += ["-i", source, "-frames:v", "1", "-q:v", "3", str(out)]
        done = subprocess.run(cmd, timeout=30, capture_output=True)
        if done.returncode != 0:
            raise RuntimeError(f"ffmpeg exit {done.returncode}: {done.stderr.decode(errors='replace').strip()[-400:]}")
        if not out.exists() or out.stat().st_size == 0:
            raise RuntimeError("ffmpeg produced no image")

    def notify(self, data):
        if self.cfg.get("home_mode"):
            log.info("Home mode on: no push sent (%s)", data["title"])
            return
        for token in self.tokens.all():
            try:
                if not self.fcm.send(token, data):
                    self.tokens.remove(token)
            except Exception as e:
                log.warning("Could not notify a phone: %s", e)
        log.info("Alert sent: %s (%d phones)", data["title"], len(self.tokens.all()))

    # ---- camera listener ----------------------------------------------------------------------
    def listen(self):
        c = self.cfg["camera"]
        while True:
            if not self.active.is_set():
                time.sleep(2)
                continue
            camera = None
            try:
                for version in (3.5, 3.4, 3.3):
                    candidate = tinytuya.Device(c["device_id"], c["host"], c["local_key"], version=version,
                                                connection_timeout=4, connection_retry_limit=1)
                    status = candidate.status()
                    if status and status.get("dps"):
                        camera = candidate
                        break
                if camera is None:
                    raise ConnectionError("the camera does not answer")
                camera.set_socketPersistent(True)
                camera.set_socketTimeout(5)
                log.info("Listening to the camera (protocol %s)", version)
                beat = time.time()
                while self.active.is_set():
                    message = camera.receive()
                    dps = (message or {}).get("dps") or {}
                    kind = dps.get(EVENT_DP)
                    if kind in TITLES:
                        self.on_event(kind)
                    if time.time() - beat > 9:
                        camera.heartbeat(nowait=True)
                        beat = time.time()
            except Exception as e:
                log.warning("Camera connection lost: %s", e)
            finally:
                if camera is not None:
                    try:
                        camera.close()
                    except Exception:
                        pass
            time.sleep(5)

    # ---- presence: alerts follow who is at home ------------------------------------------------
    def _save_presence(self):
        try:
            self.presence_file.parent.mkdir(parents=True, exist_ok=True)
            with _SAVE_LOCK:
                write_atomic(self.presence_file, json.dumps({"ips": self.phone_ips, "conn": self.conn, "home": self.last_home, "macs": self.phone_macs, "first": self.mac_first, "link": self.link_t}))
            self._presence_saved = time.time()
        except Exception as e:
            log.warning("Could not save the presence data: %s", e)

    def set_link(self, who, ip=None, mac=None, t=None):
        """Records where a phone is (address and / or hardware address) and when that was learnt."""
        if ip:
            self.phone_ips[who] = ip
        if mac:
            for other, m in list(self.phone_macs.items()):
                if m == mac and other != who:
                    self.phone_macs.pop(other, None)  # a hardware address belongs to one phone only
            self.phone_macs[who] = mac
        self.link_t[who] = t or time.time()
        self._save_presence()

    def remember_ip(self, who, ip):
        changed = self.phone_ips.get(who) != ip
        mac = None
        if changed or who not in self.phone_macs:
            mac = self.arp_probe(ip) or next((m for i, m, _ in self.neighbour_list() if i == ip), "")
        if changed or (mac and mac != self.phone_macs.get(who)):
            self.set_link(who, ip, mac or None)

    def is_lan(self, ip):
        """True if the address is a device of the home Wi-Fi itself (not a server: a phone on a tunnel reaches us from the machine that hosts it)."""
        me = self.cfg.get("public_url", "").split("//")[-1].split(":")[0]
        hosts = {me, "127.0.0.1"}
        for peer in self.cfg.get("peers", []):
            hosts.add(str(peer.get("url", peer) if isinstance(peer, dict) else peer).split("//")[-1].split(":")[0])
        return ip.startswith(me.rsplit(".", 1)[0] + ".") and ip not in hosts

    @staticmethod
    def arp_probe(ip, tries=4):
        """Asks the network "who has this address?" and returns the hardware address that answers: '' if nobody does,
        None if this machine cannot do it. An ARP answer comes from the phone's Wi-Fi chip even when it ignores pings."""
        try:
            ipaddress.ip_address(ip)
        except ValueError:
            return None
        if os.name == "nt":
            try:
                import ctypes
                mac, size = ctypes.create_string_buffer(6), ctypes.c_ulong(6)
                for _ in range(max(2, tries // 3)):  # a sleeping phone often misses the first question
                    size = ctypes.c_ulong(6)
                    if ctypes.windll.iphlpapi.SendARP(ctypes.windll.ws2_32.inet_addr(ip.encode()), 0, mac, ctypes.byref(size)) == 0:
                        return mac.raw[:6].hex(":")
                return ""
            except Exception:
                return None
        for cmd in (["arping", "-f", "-c", str(tries), "-w", str(tries), ip], ["sudo", "-n", "arping", "-f", "-c", str(tries), "-w", str(tries), ip]):
            try:
                done = subprocess.run(cmd, capture_output=True, text=True, timeout=tries + 6)
            except Exception:
                return None
            text = done.stdout + done.stderr
            if "not permitted" in text or "password" in text:
                continue
            found = re.search(r"\[((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2})\]", done.stdout)
            return found.group(1).lower() if found else ""
        return None

    def answers(self, i, ip, tries=4):
        """True if the phone is at this address: its own hardware address answers (not another device that took the address)."""
        mac = self.arp_probe(ip, tries)
        if mac is None:
            return self.ping(ip)  # no ARP possible here: a ping will do
        if not mac:
            return False
        known = self.phone_macs.get(i)
        if known and mac != known:
            return False
        if not known:
            self.set_link(i, mac=mac)
        return True

    @staticmethod
    def neighbour_list():
        """(ip, mac, state) of the hosts this machine knows on the network (the ARP / neighbour table)."""
        windows = os.name == "nt"
        try:
            out = subprocess.run(["arp", "-a"] if windows else ["ip", "neigh"], capture_output=True, text=True, timeout=8,
                                 creationflags=0x08000000 if windows else 0).stdout
        except Exception:
            return []
        found = []
        for line in out.splitlines():
            m = re.search(r"(\d+\.\d+\.\d+\.\d+)\D.*?((?:[0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2})", line)
            if m:
                found.append((m.group(1), m.group(2).lower().replace("-", ":"), line.split()[-1].upper() if not windows else ""))
        return found

    def devices(self):
        """Hosts seen on the home network (after poking every address), with a best-effort name, for assigning them to phones."""
        self.sweep()
        prefix = self.cfg.get("public_url", "").split("//")[-1].split(":")[0].rsplit(".", 1)[0] + "."
        seen = {}
        for ip, mac, state in self.neighbour_list():
            if ip.startswith(prefix) and not ip.endswith(".255") and state not in ("FAILED", "INCOMPLETE") and mac != "ff:ff:ff:ff:ff:ff":
                seen[mac] = ip
        def name(ip):
            try:
                return socket.gethostbyaddr(ip)[0].split(".")[0]
            except Exception:
                return ""
        from concurrent.futures import ThreadPoolExecutor
        with ThreadPoolExecutor(16) as pool:
            names = dict(zip(seen.values(), pool.map(name, seen.values(), timeout=6)))
        owners = {m: i for i, m in self.phone_macs.items()}
        return sorted(({"ip": ip, "mac": mac, "name": names.get(ip, ""), "phone": owners.get(mac, "")} for mac, ip in seen.items()), key=lambda d: [int(x) for x in d["ip"].split(".")])

    def sweep(self):
        """Pokes every address of the home network with an empty UDP packet: the ones that exist answer ARP, and show up in the table."""
        prefix = self.cfg.get("public_url", "").split("//")[-1].split(":")[0].rsplit(".", 1)[0] + "."
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            for host in range(1, 255):
                try:
                    sock.sendto(b"", (prefix + str(host), 9))
                except OSError:
                    pass
        finally:
            sock.close()
        time.sleep(1.5)

    def note_conn(self, who, how, t=None):
        """Remembers how and when a phone was last seen (by an app call or a ping)."""
        t = t or time.time()
        old = self.conn.get(who)
        self.conn[who] = {"t": t, "how": how}
        if old is None or old.get("how") != how or t - self._presence_saved > 60:
            self._save_presence()

    @staticmethod
    def ping(ip):
        """True if the address answers a ping (two tries: a sleeping phone may miss the first one)."""
        try:
            ipaddress.ip_address(ip)
        except ValueError:
            return False
        windows = os.name == "nt"
        cmd = ["ping", "-n", "1", "-w", "1500", ip] if windows else ["ping", "-c", "1", "-W", "2", ip]
        for _ in range(2):
            try:
                done = subprocess.run(cmd, capture_output=True, timeout=6, creationflags=0x08000000 if windows else 0)
                if done.returncode == 0 and (not windows or b"ttl=" in done.stdout.lower()):
                    return True
            except Exception:
                pass
        return False

    def force_left(self):
        return max(0, int(float(self.cfg.get("force_home_until", 0)) - time.time()))

    def test_left(self):
        return max(0, int(float(self.cfg.get("test_until", 0)) - time.time()))

    def is_home(self, i, now=None):
        """A phone is at home while it showed a sign of life at home lately and was not seen outside more recently."""
        now = now or time.time()
        t = self.last_home.get(i, 0)
        if now - t >= float(self.cfg.get("away_seconds", 90)):
            return False
        # Left before that time is up: only when both servers asked insistently and got nothing (one alone may just not reach the phone)
        alone = not self.cfg.get("peers") or now - self.peer_seen > 120
        if self.gone.get(i, 0) > t and (alone or self.peer_gone.get(i, 0) > t):
            return False
        c = self.conn.get(i)
        return not (c and not str(c.get("how", "")).startswith("Wifi") and float(c.get("t", 0)) > t)

    def phone_rows(self):
        now = time.time()
        rows = []
        for p in self.tokens.listing():
            i = p["id"]
            c = self.conn.get(i) or {}
            seen = self.origins.get(i)
            home = i in self.phone_ips and self.is_home(i, now)
            t = float(c.get("t", 0))
            when = "" if not t else (datetime.datetime.fromtimestamp(t).strftime("hoy %H:%M") if datetime.date.fromtimestamp(t) == datetime.date.today() else datetime.datetime.fromtimestamp(t).strftime("%d/%m %H:%M"))
            silent = int(now - self.last_home.get(i, 0)) if home else 0
            rows.append(dict(p, checked=int(now - self.scan_done) if self.scan_done else -1, home=home, silent=silent, left=max(0, int(float(self.cfg.get("away_seconds", 90)) - silent)) if home else 0, how=c.get("how", ""), t=int(t), when=when, ip=self.phone_ips.get(i, ""),
                             mac=self.phone_macs.get(i, ""), now=bool(home and now - self.last_home.get(i, 0) < 30)))
        return rows

    def push_debug(self, title, body):
        """A short notice for the phones with debug on: who connected, how and when."""
        now = datetime.datetime.now().astimezone()
        data = {"event": "presence", "title": title, "date": now.strftime("%d/%m/%Y"), "time": body, "server": self.cfg["public_url"], "origin": self.cfg["name"]}
        for token in self.tokens.debug_tokens():
            try:
                self.fcm.send(token, data)
            except Exception as e:
                log.warning("Could not notify a debug phone: %s", e)

    def scan_once(self, fresh=0):
        """One presence check at a time; a request that arrives while one runs waits for it and, if `fresh`, takes its result."""
        with self.scan_lock:
            if fresh and time.time() - self.scan_done < fresh:
                return
            self._scan()

    def _scan(self):
        """Both servers ping every known phone address and keep the freshest sign of life (they share it)."""
        now = time.time()
        failing = []
        todo = []
        for i, ip in dict(self.phone_ips).items():
            seen = self.origins.get(i)
            if seen and seen[0] == ip and now - seen[1] < 20:
                self.last_home[i] = now
            else:
                todo.append((i, ip))
        from concurrent.futures import ThreadPoolExecutor
        with ThreadPoolExecutor(8) as pool:  # each probe may wait a few seconds: all phones at once
            results = list(pool.map(lambda t: self.answers(*t), todo))
        for (i, ip), alive in zip(todo, results):
            if alive:
                self.last_home[i] = time.time()
                self.note_conn(i, "Wifi de casa", self.last_home[i])
            else:
                failing.append(i)
        # A phone that does not answer a ping may still be there (it ignores pings while asleep, or the router gave it another address):
        # its hardware address in the neighbour table says so
        if failing and now - self._sweep_at > 20:
            self._sweep_at = now
            self.sweep()
            table = self.neighbour_list()
            for i in failing:
                mac = self.phone_macs.get(i)
                for ip, m, state in table:
                    if m != mac:
                        continue
                    alive = self.answers(i, ip)  # only a real answer counts: an entry "being checked" in the table proves nothing
                    if alive:
                        if ip != self.phone_ips.get(i):
                            self.remember_ip(i, ip)
                            log.info("Phone %s found again at %s", i, ip)
                        self.last_home[i] = time.time()
                        self.note_conn(i, "Wifi de casa")
                    break
        # Still silent: ask insistently for a few seconds. A phone on the Wi-Fi answers some of those, even asleep; one that left does not
        doubt = [(i, self.phone_ips[i]) for i in failing if i in self.phone_ips and self.is_home(i) and time.time() - self.last_home.get(i, 0) > int(self.cfg.get("recheck_after", 8))]
        if doubt:
            with ThreadPoolExecutor(8) as pool:
                again = list(pool.map(lambda t: self.answers(t[0], t[1], int(self.cfg.get("recheck_tries", 12))), doubt))
            for (i, ip), alive in zip(doubt, again):
                if alive:
                    self.last_home[i] = time.time()
                    self.note_conn(i, "Wifi de casa", self.last_home[i])
                else:
                    self.gone[i] = time.time()
                    log.info("Phone %s does not answer here", i)
            if any(not alive for alive in again):
                threading.Thread(target=self.sync_once, daemon=True).start()  # the other server's verdict is needed too
        self._auto_pair(failing)
        self.scan_done = time.time()

    def _auto_pair(self, failing):
        """Links a phone to its hardware address on its own: a phone that is not found (it never had an address, or it came
        back with a new random one) takes the only unclaimed phone-like address that showed up after it was last seen."""
        now = time.time()
        table = self.neighbour_list()
        seeding = not self.mac_first
        news = False
        for ip, m, state in table:
            if m not in self.mac_first:
                self.mac_first[m] = 0 if seeding else now
                news = True
        if news:
            self._save_presence()
        lost = [i for i in failing if not self.is_home(i, now)]
        if not lost:
            return
        owned = set(self.phone_macs.values())
        cands = []
        for ip, m, state in table:
            try:
                phone_like = bool(int(m[:2], 16) & 2)  # phones use a random (locally administered) address
            except ValueError:
                phone_like = False
            if phone_like and m not in owned:
                cands.append((ip, m))
        from concurrent.futures import ThreadPoolExecutor
        with ThreadPoolExecutor(8) as pool:
            alive = list(pool.map(lambda c: self.arp_probe(c[0]) == c[1], cands))
        cands = [c for c, ok in zip(cands, alive) if ok]
        for i in lost:
            since = self.last_home.get(i, 0) - 120 if i in self.phone_macs else -1
            mine = [c for c in cands if self.mac_first.get(c[1], 0) > since]
            others = [o for o in lost if o != i and any(self.mac_first.get(c[1], 0) > (self.last_home.get(o, 0) - 120 if o in self.phone_macs else -1) for c in mine)]
            if len(mine) == 1 and not others:
                ip, m = mine[0]
                self.set_link(i, ip, m)
                self.last_home[i] = time.time()
                self.note_conn(i, "Wifi de casa")
                log.info("Phone %s paired with %s (%s)", i, m, ip)
                threading.Thread(target=self.sync_once, daemon=True).start()  # the other server takes the same link
                return

    def presence_once(self, first=False):
        """Home mode (no alerts) while any phone is at home; alerts on when nobody is. Test mode forces alerts on."""
        if not self.cfg.get("auto_home") or not self.active.is_set():
            return
        with self.presence_lock:
            self._presence(first)

    def _presence(self, first):
        now = time.time()
        rows = [p for p in self.tokens.listing() if p["id"] in self.phone_ips]
        counted = [p["id"] for p in rows if p["enabled"] and not p["blocked"] and p["kind"] != "desktop"]  # computers do not count as someone at home
        if first and self.cfg.get("home_mode"):
            for i in counted:
                self.last_home.setdefault(i, now)  # after a restart, trust the current state for a while
        # who is where: notices for the phones with debug on
        for p in rows:
            i = p["id"]
            c = self.conn.get(i) or {}
            state = "home" if self.is_home(i, now) else ("tunnel" if str(c.get("how", "")).startswith("Túnel") and now - float(c.get("t", 0)) < 180 else "away")
            prev = self.pstate.get(i)
            self.pstate[i] = state
            if prev is None or prev == state or (prev == "tunnel" and state == "away"):
                continue
            if not p["watch"]:
                continue
            what = "ha llegado a casa" if state == "home" else ("ha salido de casa" if prev == "home" else "se ha conectado por túnel")
            self.push_debug(f"{p['alias'] or p['name']} {what}", f"{datetime.datetime.now().strftime('%H:%M')} · {c.get('how', '')}")
            log.info("%s %s", p["alias"] or p["name"], what)
        present = [i for i in counted if self.is_home(i, now)]
        test = self.test_left() > 0
        forced = self.force_left() > 0
        if not counted and not test and not forced:
            return  # nothing to decide with
        want = 0 if test else int(bool(present) or forced)
        if want != int(self.cfg.get("home_mode", 0)):
            self.cfg["home_mode"] = want
            self.cfg["_updated"] = time.time()
            save_options(self.cfg)
            threading.Thread(target=self.sync_once, daemon=True).start()
            log.info("Home mode %s automatically (%s)", "ON" if want else "OFF", "test mode" if test else ("forced" if forced and not present else f"{len(present)} phone(s) at home"))

    def presence_loop(self):
        first = True
        while True:
            try:
                self.scan_once()
                self.presence_once(first)
            except Exception as e:
                log.warning("Presence check failed: %s", e)
            first = False
            time.sleep(max(5, int(self.cfg.get("scan_seconds", 10))))

    # ---- where each phone connects from (home Wi-Fi or one of the tunnels) ----------------------
    def net_view(self):
        """What this server sees: the phones that asked it something lately and its own tunnel devices."""
        now = time.time()
        origins = {k: {"ip": ip, "age": int(now - t), "lan": self.is_lan(ip)} for k, (ip, t) in list(self.origins.items()) if now - t < 3600}
        return {"server": self.cfg["name"], "origins": origins, "wg": self.wg.listing() if self.wg else []}

    def net_all(self):
        """Own view plus the other servers' views (asked by this server, not by the browser)."""
        views = [self.net_view()]
        for peer in self.cfg.get("peers", []):
            try:
                views.append(requests.get(peer.rstrip("/") + "/admin/net", timeout=2).json())
            except Exception:
                pass
        return views

    # ---- the camera's own switches, for the admin page (the same ones as in the app's basic mode) ----
    def camera_dev(self):
        c = self.cfg["camera"]
        order = [self.tuya_version] + [v for v in (3.5, 3.4, 3.3) if v != self.tuya_version]
        for version in order:
            dev = tinytuya.Device(c["device_id"], c["host"], c["local_key"], version=version, connection_timeout=3, connection_retry_limit=1)
            status = dev.status()
            if status and status.get("dps"):
                self.tuya_version = version
                return dev, status["dps"]
        raise ConnectionError("the camera does not answer")

    def camera_state(self):
        """DP values of the camera (cached 4 s so several open admin pages do not pile up connections)."""
        with self.camera_lock:
            if time.time() - self.camera_cache[0] > 4:
                try:
                    self.camera_cache = (time.time(), self.camera_dev()[1], True)
                except Exception as e:
                    log.warning("Camera state not available: %s", e)
                    self.camera_cache = (time.time(), self.camera_cache[1], False)
            return self.camera_cache[1], self.camera_cache[2]

    def camera_toggle(self, tile):
        """Changes one switch the way the app does. Only the tiles in CAMERA_TILES are allowed."""
        spec = CAMERA_TILES.get(tile)
        if spec is None:
            raise KeyError(tile)
        dp, kind = spec
        if kind == "home":
            return self.camera_home()
        if kind == "corner":
            return self.camera_home(corner_only=True)
        with self.camera_lock:
            dev, dps = self.camera_dev()
            cur = dps.get(str(dp))
            if kind == "bool":
                dev.set_value(dp, not bool(cur))
            elif kind in ("cycle3", "cycle2"):
                dev.set_value(dp, str((int(cur) + 1) % (3 if kind == "cycle3" else 2)))
            elif kind == "volume":
                dev.set_value(dp, 2 if int(cur) >= 10 else min(int(cur) + 2, 10))
            elif kind == "pulse":
                if cur:
                    dev.set_value(dp, False)
                else:
                    dev.set_value(dp, True)
                    threading.Timer(5, lambda: self.camera_set(dp, False)).start()
            self.camera_cache = (0, dps, True)

    def camera_home(self, corner_only=False):
        """To the top-left corner (the origin) and, unless corner_only, right and down for the saved times."""
        if self.home_busy:
            return
        self.home_busy = time.time()
        threading.Thread(target=self._home_run, args=(corner_only,), daemon=True).start()

    def _ptz_run(self, steps):
        """Runs [(direction, seconds)] on ONE open connection with exact timing: a new connection per command adds
        a variable delay, and the position is only repeatable when each move lasts exactly what was asked."""
        dev = self.camera_dev()[0]
        dev.set_socketPersistent(True)
        try:
            for direction, seconds in steps:
                if seconds <= 0:
                    continue
                start = time.perf_counter()
                dev.set_value(119, direction, nowait=True)
                time.sleep(max(0, seconds - (time.perf_counter() - start)))
                dev.set_value(116, True, nowait=True)
                time.sleep(0.6)
        finally:
            try:
                dev.close()
            except Exception:
                pass

    def _home_run(self, corner_only=False):
        try:
            pan, tilt = int(self.cfg["corner_pan_s"]), int(self.cfg["corner_tilt_s"])
            right, down = int(self.cfg["home_right_ms"]), int(self.cfg["home_down_ms"])
            # the camera's own movement must not be taken for an alarm
            self.pause_until = time.time() + pan + tilt + (right + down) / 1000 + 25
            self.ptz_pos = None
            steps = [("6", pan), ("0", tilt)]           # all the way left, all the way up
            if not corner_only:
                steps += [("2", right / 1000), ("4", down / 1000)]
            self._ptz_run(steps)
            self.ptz_pos = [0, 0] if corner_only else [right, down]
            log.info("Camera sent to the %s from the admin page", "top-left corner (origin)" if corner_only else "base position")
        except Exception as e:
            log.warning("Base position failed: %s", e)
        finally:
            self.home_busy = 0

    def camera_nudge(self, direction, ms):
        """A short move while defining the base position; keeps count of where the camera is since the corner."""
        if self.home_busy or direction not in ("0", "2", "4", "6"):
            return
        ms = max(50, min(int(ms), 3000))
        self.home_busy = time.time()

        def run():
            try:
                self.pause_until = max(self.pause_until, time.time() + ms / 1000 + 20)
                self._ptz_run([(direction, ms / 1000)])
                if self.ptz_pos is not None:
                    axis, sign = {"2": (0, 1), "6": (0, -1), "4": (1, 1), "0": (1, -1)}[direction]
                    self.ptz_pos[axis] = max(0, self.ptz_pos[axis] + sign * ms)
            except Exception as e:
                self.ptz_pos = None
                log.warning("Camera move failed: %s", e)
            finally:
                self.home_busy = 0
        threading.Thread(target=run, daemon=True).start()

    def camera_save_home(self):
        """The place where the camera is now becomes the base position (only known after a visit to the corner)."""
        if self.ptz_pos is None or self.home_busy:
            return False
        self.cfg.update(home_right_ms=min(int(self.ptz_pos[0]), 30000), home_down_ms=min(int(self.ptz_pos[1]), 30000))
        self.cfg["_updated"] = time.time()
        save_options(self.cfg)
        threading.Thread(target=self.sync_once, daemon=True).start()
        log.info("Base position saved: right %s ms, down %s ms", self.cfg["home_right_ms"], self.cfg["home_down_ms"])
        return True

    def camera_set(self, dp, value):
        try:
            with self.camera_lock:
                self.camera_dev()[0].set_value(dp, value)
                self.camera_cache = (0, self.camera_cache[1], True)
        except Exception as e:
            log.warning("Could not set DP %s: %s", dp, e)

    # ---- keeping both servers the same -----------------------------------------------------------
    def sync_payload(self):
        return {"updated": self.cfg["_updated"], "settings": {k: self.cfg[k] for k in SYNC_KEYS if self.cfg.get(k) is not None}, "phones": self.tokens.export(), "ips": self.phone_ips, "conn": self.conn, "home": self.last_home, "macs": self.phone_macs, "link": self.link_t, "gone": self.gone}

    def merge_from_peer(self, body):
        """Adopts the newer of the two versions of the shared settings, and the newest data of each phone."""
        try:
            if float(body.get("updated", 0)) > self.cfg["_updated"]:
                clean, error = validate_settings({k: v for k, v in body.get("settings", {}).items() if k in SYNC_KEYS})
                if not error and clean:
                    self.cfg.update(clean)
                    self.cfg["_updated"] = float(body["updated"])
                    save_options(self.cfg)
                    log.info("Shared settings updated from the other server: %s", ", ".join(sorted(clean)))
            self.peer_seen = time.time()
            self.peer_gone = {str(k): float(v) for k, v in (body.get("gone") or {}).items() if len(str(k)) <= 20}
            # Where each phone is: the link learnt last wins, so a phone that came back with another address is known by both servers
            ips, macs, links = body.get("ips") or {}, body.get("macs") or {}, body.get("link") or {}
            for who in set(ips) | set(macs):
                if len(str(who)) > 20:
                    continue
                theirs = float(links.get(who, 0))
                missing = who not in self.phone_ips or (who in macs and who not in self.phone_macs)
                if not missing and theirs <= float(self.link_t.get(who, 0)):
                    continue
                ip, mac = str(ips.get(who, "")), str(macs.get(who, "")).lower()
                try:
                    ipaddress.ip_address(ip)
                except ValueError:
                    ip = ""
                if not re.fullmatch(r"([0-9a-f]{2}:){5}[0-9a-f]{2}", mac):
                    mac = ""
                if not ip and not mac:
                    continue
                newer = theirs > float(self.link_t.get(who, 0))
                self.set_link(who, ip if (newer or who not in self.phone_ips) else None, mac if (newer or who not in self.phone_macs) else None,
                              max(theirs, float(self.link_t.get(who, 0))) or None)
            for who, c in (body.get("conn") or {}).items():
                if len(str(who)) <= 20 and isinstance(c, dict) and float(c.get("t", 0)) > float((self.conn.get(who) or {}).get("t", 0)):
                    self.conn[who] = {"t": float(c["t"]), "how": str(c.get("how", ""))[:40]}
            for who, t in (body.get("home") or {}).items():
                if len(str(who)) <= 20 and float(t) > self.last_home.get(who, 0):
                    self.last_home[who] = float(t)
            if self.tokens.merge(body.get("phones", [])):
                log.info("Phone list updated from the other server")
        except Exception as e:
            log.warning("Could not merge the other server's data: %s", e)

    def sync_once(self):
        for peer in self.cfg.get("peers", []):
            try:
                reply = requests.post(peer.rstrip("/") + "/sync", json=self.sync_payload(), timeout=8)
                if reply.status_code == 200:
                    self.merge_from_peer(reply.json())
            except Exception:
                pass  # the other server is off: it will catch up when it is back

    def sync_loop(self):
        while True:
            self.sync_once()
            time.sleep(30)

    def fingerprint(self):
        """Changes whenever an option, a phone or an alert changes; the admin page waits on it (never exposes the tokens)."""
        state = [{k: self.cfg[k] for k in EDITABLE if k in self.cfg}, self.tokens.export(), [(e.get("date"), e.get("time")) for e in self.recent]]
        return hashlib.sha1(json.dumps(state, sort_keys=True, default=str).encode()).hexdigest()[:12]

    # ---- standby / primary --------------------------------------------------------------------
    def supervise(self):
        peer = self.cfg.get("standby_for")
        if not peer:
            self.active.set()
            return
        last_ok = time.time()
        while True:
            try:
                ok = requests.get(peer.rstrip("/") + "/health", timeout=4).json().get("active") is True
            except Exception:
                ok = False
            if ok:
                last_ok = time.time()
            down = time.time() - last_ok > self.cfg["takeover_after_seconds"]
            if down and not self.active.is_set():
                log.warning("The primary does not answer: taking over")
            if not down and self.active.is_set():
                log.info("The primary is back: standing by")
            self.active.set() if down else self.active.clear()
            time.sleep(20)

    # ---- housekeeping -------------------------------------------------------------------------
    def cleanup(self):
        while True:
            try:
                self._cleanup_files()
            except Exception as e:
                log.warning("Cleanup failed: %s", e)
            ip, iv = int(self.cfg.get("immich_keep_photo_days", 0)), int(self.cfg.get("immich_keep_video_days", 0))
            if (ip or iv) and self.immich and self.active.is_set():
                try:
                    n = self.immich.purge(ip, iv)
                    if n:
                        log.info("Immich: %s old photo(s)/video(s) sent to the trash", n)
                except Exception as e:
                    log.warning("Immich cleanup failed: %s", e)
            time.sleep(6 * 3600)

    def _cleanup_files(self):
        photo_days, video_days = int(self.cfg["keep_photo_days"]), int(self.cfg["keep_video_days"])
        if not (photo_days or video_days):
            return
        today = datetime.date.today()
        for folder in self.photos.iterdir():
            if not folder.is_dir() or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", folder.name) or folder.name >= today.isoformat():
                continue  # only the day folders this program made, and never today's (an alert may be writing to it)
            for f in folder.glob("*"):
                days = video_days if f.suffix.lower() == ".mp4" else photo_days
                if days and folder.name < (today - datetime.timedelta(days=days)).isoformat():
                    f.unlink(missing_ok=True)
            if not any(folder.iterdir()):
                folder.rmdir()
                log.info("Deleted old day folder: %s", folder.name)


SCRAMBLE_KEY = b"mirilla-home-v1"


def scramble(data, nonce):
    """XOR with a SHA-256 key stream: keeps the connection data from being read at a glance (not real security)."""
    out = bytearray()
    for i in range(0, len(data), 32):
        block = hashlib.sha256(SCRAMBLE_KEY + nonce.encode() + str(i // 32).encode()).digest()
        out += bytes(x ^ y for x, y in zip(data[i:i + 32], block))
    return bytes(out)


def make_handler(app):
    class Handler(BaseHTTPRequestHandler):
        timeout = 10

        def log_message(self, *args):
            pass

        def allowed(self):
            address = ipaddress.ip_address(self.client_address[0])
            # home network, or Tailscale (100.64.0.0/10), which is a private VPN
            if not (address.is_private or address in ipaddress.ip_network("100.64.0.0/10")):
                self.send_error(403)
                return False
            return True

        def reply(self, code, body=b"", kind="application/json"):
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def json_body(self, limit=4096):
            return json.loads(self.rfile.read(min(int(self.headers.get("Content-Length", 0)), limit)) or b"{}")

        def stream_live(self):
            """Live video for the admin page: the camera's stream re-packed as fragmented MP4 (video copied, audio to AAC)."""
            if not app.live_lock.acquire(blocking=False):
                return self.send_error(503)
            proc = None
            try:
                source = app.cfg.get("live_source") or app.rtsp_url(app.cfg.get("live_stream", "stream1"))
                cmd = [app.cfg.get("ffmpeg", "ffmpeg"), "-loglevel", "error"]
                if source.startswith("rtsp"):
                    cmd += ["-rtsp_transport", "tcp"]
                cmd += ["-i", source, "-c:v", "copy", "-c:a", "aac", "-b:a", "48k", "-f", "mp4",
                        "-movflags", "frag_keyframe+empty_moov+default_base_moof", "-"]
                proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                self.send_response(200)
                self.send_header("Content-Type", "video/mp4")
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                minutes = int(app.cfg.get("admin_view_minutes", 5))
                end = time.time() + (minutes * 60 if minutes > 0 else 86400)  # stops by itself; the admin page offers to resume
                while time.time() < end:
                    chunk = proc.stdout.read1(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            except Exception as e:
                log.warning("Live view failed: %s", e)
            finally:
                if proc is not None:
                    proc.kill()
                    proc.wait()
                app.live_lock.release()

        def do_GET(self):
            if not self.allowed():
                return
            if self.path.split("?")[0] == "/admin/live.mp4":
                return self.stream_live()
            if self.path.split("?")[0] == "/health":
                who = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("id", [""])[0]
                if who and len(who) <= 20:
                    app.origins[who] = (self.client_address[0], time.time())  # where this phone is connecting from right now
                    if app.tokens.get_field(who, "blocked"):
                        return self.send_error(403)
                    if app.is_lan(self.client_address[0]):
                        app.remember_ip(who, self.client_address[0])
                        app.last_home[who] = time.time()
                        app.note_conn(who, "Wifi de casa")
                    else:
                        app.note_conn(who, "Túnel · " + app.cfg["name"])
                    debug = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("dbg", [""])[0] == "1"
                    app.tokens.set_field(who, "debug", debug, stamp=False)
                return self.reply(200, json.dumps({"ok": True, "active": app.active.is_set(), "phones": len(app.tokens.all()), "version": VERSION,
                                                                  "home_mode": int(app.cfg.get("home_mode", 0)), "test_left": app.test_left(), "force_left": app.force_left(), "immich": int(bool(app.immich)), "remote": int(bool(app.wg)), "corner_pan_s": int(app.cfg.get("corner_pan_s", 13)), "corner_tilt_s": int(app.cfg.get("corner_tilt_s", 5)), "home_right_ms": int(app.cfg.get("home_right_ms", 5900)), "home_down_ms": int(app.cfg.get("home_down_ms", 6500)), "remote_view_minutes": int(app.cfg.get("remote_view_minutes", 5)), "loading_delay_seconds": int(app.cfg.get("loading_delay_seconds", 5)),
                                                                  "immich_photos": int(app.cfg.get("immich_photos", 1)), "immich_videos": int(app.cfg.get("immich_videos", 1))}).encode())
            if self.path == "/phones":
                return self.reply(200, json.dumps(app.phone_rows()).encode())
            if self.path == "/":
                self.send_response(302)
                self.send_header("Location", "/admin")
                self.end_headers()
                return
            if self.path in ("/admin", "/admin/"):
                return self.reply(200, (HERE / "admin.html").read_bytes(), "text/html; charset=utf-8")
            if self.path == "/admin/net":
                return self.reply(200, json.dumps(app.net_view()).encode())
            if self.path == "/admin/devices":
                return self.reply(200, json.dumps(app.devices()).encode())
            if self.path == "/admin/wg":
                return self.reply(200, json.dumps({"enabled": bool(app.wg), "peers": app.wg.listing() if app.wg else []}).encode())
            if self.path == "/admin/camera":
                dps, ok = app.camera_state()
                return self.reply(200, json.dumps({"ok": ok, "dps": dps, "home_busy": bool(app.home_busy), "pos": app.ptz_pos}).encode())
            if self.path.startswith("/admin/wait"):
                # Long poll: answers as soon as something changed (or after ~25 s), so the admin page is always current
                known = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("v", [""])[0]
                for _ in range(25):
                    if app.fingerprint() != known:
                        break
                    time.sleep(1)
                return self.reply(200, json.dumps({"v": app.fingerprint()}).encode())
            if self.path == "/admin/data":
                settings = {k: app.cfg.get(k, "") for k in EDITABLE}
                status = {"name": app.cfg["name"], "active": app.active.is_set(), "standby": bool(app.cfg.get("standby_for")),
                          "phones": len(app.tokens.all()), "version": VERSION, "rev": app.fingerprint(),
                          "test_left": app.test_left(), "force_left": app.force_left(), "home_mode": int(app.cfg.get("home_mode", 0)),
                          "at_home": [p["alias"] or p["name"] for p in app.phone_rows() if p["home"] and p["kind"] != "desktop"]}
                events = [{k: v for k, v in e.items() if k != "thumb"} for e in app.recent[-KEEP_EVENTS:]]
                return self.reply(200, json.dumps({"settings": settings, "status": status, "events": events,
                                                   "phones": app.phone_rows(), "net": app.net_all()}).encode())
            if self.path == "/events":
                return self.reply(200, json.dumps(app.recent).encode())
            if self.path.startswith("/photo/"):
                target = (app.photos / urllib.parse.unquote(self.path[len("/photo/"):])).resolve()
                if app.photos.resolve() in target.parents and target.is_file():
                    return self.reply(200, target.read_bytes(), "image/jpeg")
            self.send_error(404)

        def do_POST(self):
            if not self.allowed():
                return
            try:
                self.post()
            except (ValueError, TypeError, AttributeError) as e:  # not JSON, or not the kind of value expected
                log.warning("Bad request to %s: %s", self.path.split("?")[0], e)
                try:
                    self.send_error(400)
                except Exception:
                    pass

        def post(self):
            if self.path in ("/register", "/unregister"):
                body = self.json_body()
                token = str(body.get("token", ""))
                if not (20 < len(token) < 400):
                    return self.send_error(400)
                if self.path == "/register":
                    app.tokens.add(token, str(body.get("name", "Phone"))[:60], str(body.get("app", ""))[:20], "desktop" if body.get("kind") == "desktop" else "")
                    threading.Thread(target=app.sync_once, daemon=True).start()
                else:
                    app.tokens.remove(token)
                return self.reply(200, b"{}")
            if self.path == "/config":
                # Camera connection for the apps: home network only, POST only, scrambled differently every time
                if not ipaddress.ip_address(self.client_address[0]).is_private:
                    return self.send_error(403)
                nonce = str(self.json_body().get("n", ""))
                if not (8 <= len(nonce) <= 64):
                    return self.send_error(404)
                c = app.cfg["camera"]
                plain = json.dumps({
                    "ip": c["host"], "port": c["rtsp_port"], "name": c["rtsp_user"], "alias": c["rtsp_password"],
                    "ref": c["device_id"], "code": c["local_key"],
                }).encode()
                return self.reply(200, base64.b64encode(scramble(plain, nonce)), "text/plain")
            if self.path == "/debug/unlock":
                # The app asks here whether a debug code is right: the code lives only in config.json ("debug_code")
                ip = self.client_address[0]
                now = time.time()
                app.unlock_fails[ip] = [t for t in app.unlock_fails.get(ip, []) if now - t < 60]
                if len(app.unlock_fails[ip]) >= 5:
                    return self.send_error(429)
                wanted = str(app.cfg.get("debug_code", ""))
                given = str(self.json_body().get("code", "")).strip()
                if wanted and hmac.compare_digest(wanted.encode(), given.encode()):
                    return self.reply(200, b"{}")
                app.unlock_fails[ip].append(now)
                log.warning("Wrong debug code from %s", ip)
                return self.send_error(403)
            if self.path in ("/wg/register", "/wg/revoke"):
                if app.wg is None:
                    return self.send_error(404)
                if self.path == "/wg/revoke":
                    app.wg.revoke(str(self.json_body().get("id", "")))
                    return self.reply(200, b"{}")
                # Creating access is only possible from the home network itself (never through a tunnel or Tailscale)
                lan = app.cfg.get("public_url", "").split("//")[-1].split(":")[0].rsplit(".", 1)[0] + "."
                if not self.client_address[0].startswith(lan):
                    return self.send_error(403)
                body = self.json_body()
                phone = str(body.get("id", ""))[:20]
                if (phone and app.tokens.get_field(phone, "blocked")) or (not phone and str(body.get("name", "")) in app.tokens.blocked_names()):
                    return self.send_error(403)  # a blocked phone cannot get (or renew) a tunnel
                try:
                    return self.reply(200, json.dumps(app.wg.register(str(body.get("name", "")), str(body.get("pub", "")), phone)).encode())
                except ValueError as e:
                    return self.reply(400, json.dumps({"error": str(e)}).encode())
                except Exception as e:
                    log.warning("WireGuard register failed: %s", e)
                    return self.reply(502, json.dumps({"error": "WireGuard no responde"}).encode())
            if self.path == "/admin/camera":
                try:
                    body = self.json_body()
                    if "dp" in body:  # the desktop apps write a data point directly (only the ones the app uses)
                        dp, value = int(body["dp"]), body.get("value")
                        if dp not in WRITABLE_DPS or not isinstance(value, (bool, int, str)):
                            return self.send_error(400)
                        with app.camera_lock:
                            app.camera_dev()[0].set_value(dp, value)
                            app.camera_cache = (0, app.camera_cache[1], True)
                    elif body.get("tile") == "nudge":
                        app.camera_nudge(str(body.get("dir", "")), int(body.get("ms", 0)))
                    elif body.get("tile") == "savehome":
                        if not app.camera_save_home():
                            return self.reply(409, json.dumps({"error": "Primero ve a la esquina"}).encode())
                    else:
                        app.camera_toggle(str(body.get("tile", "")))
                except KeyError:
                    return self.send_error(400)
                except Exception as e:
                    log.warning("Camera switch failed: %s", e)
                    return self.reply(502, json.dumps({"error": "La cámara no responde"}).encode())
                return self.reply(200, b"{}")
            if self.path == "/admin/assign":
                # Tells the servers which device of the network is which phone (so presence works without opening the app)
                body = self.json_body()
                who, mac, ip = str(body.get("id", ""))[:20], str(body.get("mac", "")).lower(), str(body.get("ip", ""))
                if not any(p["id"] == who for p in app.tokens.listing()):
                    return self.send_error(404)
                if mac and not re.fullmatch(r"([0-9a-f]{2}:){5}[0-9a-f]{2}", mac):
                    return self.send_error(400)
                if mac:
                    try:
                        ipaddress.ip_address(ip)
                    except ValueError:
                        ip = None
                    app.set_link(who, ip, mac)
                    app.last_home[who] = time.time()
                    app.note_conn(who, "Wifi de casa")
                else:
                    app.phone_macs.pop(who, None)
                    app.set_link(who)
                threading.Thread(target=app.sync_once, daemon=True).start()
                return self.reply(200, b"{}")
            if self.path.startswith("/admin/scan"):
                # "Update now": check the phones right away here and, unless asked locally, on the other server too
                if "local=1" not in self.path:
                    for peer in app.cfg.get("peers", []):
                        threading.Thread(target=lambda u=peer: requests.post(u.rstrip("/") + "/admin/scan?local=1", timeout=15), daemon=True).start()
                try:
                    app.scan_once(fresh=3)
                    app.presence_once()
                except Exception as e:
                    log.warning("Manual presence check failed: %s", e)
                return self.reply(200, b"{}")
            if self.path == "/admin/settings":
                body = self.json_body()
                if "test_mode" in body:  # test mode lasts 30 minutes, then presence decides again
                    body["test_until"] = int(time.time()) + 1800 if body.pop("test_mode") else 0
                    if body["test_until"]:
                        body["force_home_until"] = 0
                if "force_home" in body:  # "at home" for N minutes whatever the phones say (0 cancels)
                    minutes = max(0, min(int(body.pop("force_home") or 0), 1440))
                    body["force_home_until"] = int(time.time()) + minutes * 60 if minutes else 0
                    if minutes:
                        body["test_until"] = 0
                clean, error = validate_settings(body)
                if error:
                    return self.reply(400, json.dumps({"error": error}).encode())
                app.cfg.update(clean)
                if any(k in SYNC_KEYS for k in clean):
                    app.cfg["_updated"] = time.time()
                save_options(app.cfg)
                if any(k in SYNC_KEYS for k in clean):
                    threading.Thread(target=app.sync_once, daemon=True).start()
                if "test_until" in clean or "force_home_until" in clean or "auto_home" in clean or "away_seconds" in clean:
                    threading.Thread(target=app.presence_once, daemon=True).start()
                log.info("Settings changed from the admin page: %s", ", ".join(sorted(clean)))
                return self.reply(200, b"{}")
            if self.path == "/sync":
                # From the other server: only inside the home network, never over a VPN
                if not ipaddress.ip_address(self.client_address[0]).is_private:
                    return self.send_error(403)
                app.merge_from_peer(self.json_body(limit=262144))
                return self.reply(200, json.dumps(app.sync_payload()).encode())
            if self.path == "/pause":
                seconds = max(0, min(int(self.json_body().get("seconds", 0)), 180))
                app.pause_until = max(app.pause_until, time.time() + seconds)
                return self.reply(200, b"{}")
            if self.path == "/phones":
                body = self.json_body()
                ident = str(body.get("id", ""))
                if body.get("delete"):
                    app.tokens.forget(ident)
                else:
                    if "enabled" in body:
                        app.tokens.set_enabled(ident, bool(body["enabled"]))
                    if "watch" in body:  # whether the debug phones are told when this phone comes or goes
                        log.info("Notify-about-%s set to %s by %s", ident[-4:], bool(body["watch"]), self.client_address[0])
                        app.tokens.set_field(ident, "watch", bool(body["watch"]))
                    if "alias" in body:
                        app.tokens.set_field(ident, "alias", str(body["alias"]).strip()[:30])
                    if "blocked" in body:
                        blocked = bool(body["blocked"])
                        app.tokens.set_field(ident, "blocked", blocked)
                        if blocked:
                            app.tokens.set_enabled(ident, False)
                            name = app.tokens.get_field(ident, "name")
                            # a model name shared by several phones must not take the others down with this one
                            unique = sum(1 for p in app.tokens.listing() if p["name"] == name) == 1
                            if app.wg:
                                app.wg.revoke_phone(ident, name if unique else "")
                threading.Thread(target=app.sync_once, daemon=True).start()  # the other server learns it right away
                return self.reply(200, b"{}")
            if self.path == "/test":
                app.last_alert = 0
                app.on_event("motion")
                return self.reply(200, json.dumps({"sent": not app.cfg.get("home_mode")}).encode())  # with someone at home nothing is sent
            self.send_error(404)

    return Handler


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", default=str(HERE / "config.json"))
    args = parser.parse_args()
    from logging.handlers import RotatingFileHandler
    logging.basicConfig(
        level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s",
        handlers=[logging.StreamHandler(), RotatingFileHandler(HERE / "vigilante.log", maxBytes=500_000, backupCount=1, encoding="utf-8")],
    )
    app = Vigilante(load_config(args.config))
    save_options(app.cfg)  # options.json always exists and is complete
    for target in (app.supervise, app.listen, app.cleanup, app.sync_loop, app.presence_loop, *( (app.wg.reconcile,) if app.wg else () )):
        threading.Thread(target=target, daemon=True).start()
    extra = app.cfg["admin_port"]
    if extra and extra != app.cfg["port"]:
        try:
            second = ThreadingHTTPServer(("0.0.0.0", extra), make_handler(app))
            threading.Thread(target=second.serve_forever, daemon=True).start()
            log.info("Admin page also on port %s", extra)
        except OSError as e:
            log.warning("Port %s is not available for the admin page: %s", extra, e)
    server = ThreadingHTTPServer(("0.0.0.0", app.cfg["port"]), make_handler(app))
    log.info("Mirilla watcher %s on port %s (%s)", VERSION, app.cfg["port"], "standby" if app.cfg.get("standby_for") else "primary")
    server.serve_forever()


if __name__ == "__main__":
    main()
