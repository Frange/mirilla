# Mirilla

Local viewer and remote control for Wi-Fi IP cameras built on the Tuya platform, for **Android**, **macOS** and **Windows**
(Kotlin Multiplatform + Compose). It talks to the camera inside your own network, without going through the cloud.

Personal project, **unofficial**. Tested with a single camera (4 MP indoor PTZ). The app itself is in Spanish.

## What it does

- Live video (RTSP), with mutable sound and automatic reconnection.
- Move the camera with the D-pad or by dragging on the video.
- Privacy mode, night vision, anti-flicker, motion detection and tracking, sensitivity, siren, volume, and more.
- Date and time at the bottom right.
- Export and import the encrypted keys, as a file or through a server at home.

It does not play back SD card recordings, and you cannot talk through the camera (see below).

## What you need

1. The camera set up in the manufacturer's app, with **ONVIF enabled** (that is where the video password is set).
2. On Mac and Windows, [VLC](https://www.videolan.org/) installed (the 64-bit build on Windows).
3. To move the camera and change its settings, its **Device ID** and **local key**:
   create a Cloud project at [platform.tuya.com](https://platform.tuya.com), link your app account and run
   `python3 tools/leer_tuya.py DEVICE_ID`. The key is saved to `tuya_local.json`, which is never committed.

The local key changes if you pair the camera again.

## Screen

When the device is in landscape (and on desktop) the panel goes on the right; in portrait, below the video.
Double tap or double click on the video for full screen. Do the same to leave it, or use Back on Android
or Escape on desktop.

## Motion alerts (Android only)

The **Avisos al móvil** button starts a service that listens to the camera and notifies you of motion (or noise),
at most once a minute, with a photo taken from the low-quality stream.

- It only works while the phone is on the camera's Wi-Fi: away from home it cannot alert you.
- Android requires a notification while listening in the background. It is set to the lowest priority
  (silent, no status bar icon, hidden on the lock screen) and has a button to turn the alerts off.
- Android Settings → Apps → Mirilla → Battery → **Unrestricted**, so the system does not put it to sleep.
- After rebooting the phone, open the app once.
- Each camera reports motion in its own way: Mirilla listens to both the local Tuya protocol and ONVIF events.
  `bash tools/escuchar_movimiento.sh IP` shows which one yours uses. `python3 tools/probar_capacidades.py IP`
  checks whether it gives a snapshot and whether it supports two-way audio.

## Talking through the camera

Not supported. The manufacturer's app does it over Tuya's own channel, negotiated through their cloud. The camera tested
offers no ONVIF audio back channel on the local network (checked with `tools/probar_capacidades.py`).

## Building

With JDK 21 and the Android SDK (create `app/local.properties` with `sdk.dir=/path/to/sdk`):

    ./build.sh

It leaves `Mirilla.app` and `Mirilla-<version>.apk` in the project root. The APK is signed with the debug key.
The Mac app is not notarized: if macOS blocks it, System Settings → Privacy & Security → Open Anyway.

To publish that version on GitHub Releases (with the changes already pushed):

    ./release.sh "Short description of what changed"

The Windows app cannot be built on a Mac: when the release is published, GitHub Actions
(`.github/workflows/windows.yml`) builds it and attaches the `.msi` and the portable version.
To download them to the project root: `gh release download v<version> -p "*windows*"`.

## Keyring at home (optional)

    bash llavero/instalar.sh user@your-raspberry-ip

A minimal service that stores the **already encrypted** copy of the keys. Anyone on your network can download or
replace it, so use a long passphrase. Do not expose it to the internet.

## If it will not activate or connect

- If the camera pairs using mobile data but not at home, check the **DNS your router hands out**.
- `tools/buscar_camaras.py`, `tools/diagnostico.sh` and `tools/probar_rtsp.py` help to locate the camera and find the video path.

## Legal notice

This is general information, not legal advice.

- **No affiliation.** Mirilla is not made, endorsed or reviewed by Tuya, Moes or any manufacturer.
  Their names and trademarks belong to their owners and are used only to indicate compatibility.
- **How it communicates.** Video uses RTSP, a standard. Control uses an own implementation of Tuya's local
  protocol, which Tuya does not publish as an open specification: it is based on what the community has
  documented, in particular [tinytuya](https://github.com/jasonacox/tinytuya). It is only used against your own
  devices with your own keys, for interoperability. It does not modify the firmware.
  Check the terms of your Tuya account and of the manufacturer; a firmware update may break control.
- **Video surveillance.** Purely domestic use is outside the GDPR, but not if the camera covers a public road,
  shared areas or other people's property. Tell anyone who may be recorded (guests, household staff) and do not
  record conversations you are not part of: in Spain that can be a crime.
- **No warranty.** Do not rely on it as your only security system.

## License and components

The code is **GPL-3.0** (see `LICENSE`), because the Mac and Windows versions use [vlcj](https://github.com/caprica/vlcj), which is GPL-3.0.

| Component | License |
|---|---|
| Kotlin, kotlinx, Compose Multiplatform, Material Icons | Apache 2.0 |
| AndroidX Media3 (video on Android) | Apache 2.0 |
| multiplatform-settings | Apache 2.0 |
| vlcj (video on Mac and Windows) | GPL 3.0 |
| VLC / libVLC (installed separately) | LGPL 2.1+ / GPL 2+ |
| Java bundled in the Mac and Windows apps | GPL 2.0 with Classpath Exception |
