#!/bin/bash
# Publishes the version built with ./build.sh to GitHub Releases.
# Usage: ./release.sh "Short description of what changed"
# Needs: gh signed in, and the changes committed and pushed.
set -e
cd "$(dirname "$0")"
VERSION=$(sed -n 's/^val appVersion = "\(.*\)"/\1/p' app/composeApp/build.gradle.kts)
APK="Mirilla-$VERSION.apk"
[ -f "$APK" ] && [ -d Mirilla.app ] || { echo "Missing $APK or Mirilla.app: run ./build.sh"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "There are uncommitted changes"; exit 1; }
git fetch -q
[ "$(git rev-parse HEAD)" = "$(git rev-parse '@{u}')" ] || { echo "Run git push first"; exit 1; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
ZIP="$TMP/Mirilla-$VERSION-mac-intel.zip"
ditto -c -k --keepParent Mirilla.app "$ZIP"
gh release create "v$VERSION" "$APK" "$ZIP" --target "$(git rev-parse HEAD)" --title "Mirilla $VERSION" --notes "${1:+$1

}- Android: install the APK (debug-signed; allow installing apps from unknown sources).
- Mac (Intel): unzip and open Mirilla.app. Needs VLC (Intel build). Apple Silicon would need Rosetta and an Intel VLC (untested). The app is not notarized: if macOS blocks it, System Settings → Privacy & Security → Open Anyway.
- Windows (64-bit): install the .msi, or unzip the portable build and open Mirilla.exe. Needs 64-bit VLC. Not signed: if SmartScreen warns, More info → Run anyway. It is attached a few minutes after the release is published."
