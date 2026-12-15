#!/bin/bash
# Builds the Mac app and the Android APK and leaves them in the project root.
# Needs: JDK 21, the Android SDK (app/local.properties or ANDROID_HOME) and VLC to run on Mac.
set -e
cd "$(dirname "$0")"
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
(cd app && ./gradlew :composeApp:createDistributable :composeApp:assembleDebug -q)
VERSION=$(sed -n 's/^val appVersion = "\(.*\)"/\1/p' app/composeApp/build.gradle.kts)
rm -rf Mirilla.app Mirilla-*.apk
cp -R app/composeApp/build/compose/binaries/main/app/Mirilla.app .
cp app/composeApp/build/outputs/apk/debug/composeApp-debug.apk "Mirilla-$VERSION.apk"
echo "Built: Mirilla.app and Mirilla-$VERSION.apk (version $VERSION)"
