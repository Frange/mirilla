#!/bin/bash
# Publica en GitHub Releases la versión ya generada con ./build.sh
# Necesita: gh con sesión iniciada, y los cambios guardados y subidos.
set -e
cd "$(dirname "$0")"
VERSION=$(sed -n 's/^val appVersion = "\(.*\)"/\1/p' app/composeApp/build.gradle.kts)
APK="Mirilla-$VERSION.apk"
[ -f "$APK" ] && [ -d Mirilla.app ] || { echo "Falta $APK o Mirilla.app: ejecuta ./build.sh"; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "Hay cambios sin guardar en git"; exit 1; }
git fetch -q
[ "$(git rev-parse HEAD)" = "$(git rev-parse '@{u}')" ] || { echo "Falta hacer git push"; exit 1; }
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
ZIP="$TMP/Mirilla-$VERSION-mac-intel.zip"
ditto -c -k --keepParent Mirilla.app "$ZIP"
gh release create "v$VERSION" "$APK" "$ZIP" --target "$(git rev-parse HEAD)" --title "Mirilla $VERSION" --notes "- Android: instala el APK (versión de pruebas; hay que permitir apps de origen desconocido).
- Mac Intel: descomprime y abre Mirilla.app. Necesita VLC (versión Intel) instalado. En Apple Silicon harían falta Rosetta y VLC Intel (sin probar). La app no está firmada por Apple: si macOS la bloquea, Ajustes del Sistema → Privacidad y seguridad → Abrir igualmente.
- Windows (64 bits): instala el .msi, o descomprime el portable y abre Mirilla.exe. Necesita VLC de 64 bits. No está firmada: si SmartScreen avisa, Más información → Ejecutar de todas formas. Se añade a la release unos minutos después de publicarla."
