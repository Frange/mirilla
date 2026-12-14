#!/bin/bash
# Genera la app de Mac y el APK de Android y los deja en la raíz del proyecto.
# Necesita: JDK 21, el SDK de Android (app/local.properties o ANDROID_HOME) y VLC para ejecutar en Mac.
set -e
cd "$(dirname "$0")"
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
(cd app && ./gradlew :composeApp:createDistributable :composeApp:assembleDebug -q)
VERSION=$(sed -n 's/^val appVersion = "\(.*\)"/\1/p' app/composeApp/build.gradle.kts)
rm -rf Mirilla.app Mirilla-*.apk
cp -R app/composeApp/build/compose/binaries/main/app/Mirilla.app .
cp app/composeApp/build/outputs/apk/debug/composeApp-debug.apk "Mirilla-$VERSION.apk"
echo "Generados: Mirilla.app y Mirilla-$VERSION.apk (versión $VERSION)"
