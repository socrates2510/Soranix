#!/bin/sh
# Builds Soranix.apk (debug-signed, for installing yourself): the web part (build.mjs), copied into
# the Android shell, then Gradle. `sh apk.sh install` also installs it on the connected phone (adb).
set -e
cd "$(dirname "$0")"
: "${JAVA_HOME:=$(/usr/libexec/java_home -v 21 2>/dev/null || echo /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home)}"
: "${ANDROID_HOME:=/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME ANDROID_HOME
node build.mjs
npx cap sync android > /dev/null
version=$(node -p "require('../package.json').version")
(cd android && ./gradlew --quiet -PversionCode=$(echo "$version" | awk -F. '{print $1*1000000+$2*1000+$3}') -PversionName="$version" assembleDebug)
cp android/app/build/outputs/apk/debug/app-debug.apk Soranix.apk
echo "Built mobile/Soranix.apk ($version)"
if [ "$1" = install ]; then "$ANDROID_HOME/platform-tools/adb" install -r Soranix.apk; fi
