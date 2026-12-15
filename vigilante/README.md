# Mirilla watcher

A small Python service that listens to the camera on the local network and, when it detects motion or a person,
takes a photo, stores it, uploads it to Immich (optional) and pushes a notification to the phones through
Firebase Cloud Messaging. It lets the phone receive alerts with the app closed and almost no battery use.

- **Primary** (an always-on PC) listens to the camera. 
- **Standby** (e.g. a Raspberry Pi) only takes over while the primary does not answer `/health` (set `standby_for`).
- Photos are kept in `photos_dir`; `keep_days` deletes older folders (`0` = keep forever).
- Only the Immich album, the Firebase service account and the camera's local key live in `config.json`
  (never commit it; it is git-ignored).

Setup: copy `config.example.json` to `config.json`, fill it in, put the Firebase service account `.json` next to it
and run `instalar.ps1` (Windows) or `bash instalar.sh user@ip config.json service-account.json` (Linux/Raspberry).
The phones register themselves from the Android app (Settings → alert servers).

Needs `ffmpeg` to take the photo. The server only answers to private (LAN) addresses.
