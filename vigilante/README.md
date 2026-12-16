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

## Updating from your computer

`bash tools/actualizar.sh` pushes the latest `vigilante.py` and `admin.html` to both servers over SSH and restarts them
(configs and keys are left alone). Addresses and users go in `tools/probar_aviso.local` (git-ignored):
`MIRILLA_PC`, `MIRILLA_RP`, `MIRILLA_PC_USER`, `MIRILLA_RP_USER`, `MIRILLA_PC_DIR`.
For the Windows PC, enable OpenSSH Server once (admin PowerShell):
`Add-WindowsCapability -Online -Name OpenSSH.Server~~~~0.0.1.0; Start-Service sshd; Set-Service sshd -StartupType Automatic`
