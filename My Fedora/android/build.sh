#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
bt="${BT:-$ANDROID_HOME/build-tools/35.0.0}"
api="${API:-$ANDROID_HOME/platforms/android-35/android.jar}"
mkdir -p build
cd build
rm -rf classes dex
mkdir classes dex
"$bt/aapt2" compile --dir ../res -o res.zip
"$bt/aapt2" link -o raw.apk -I "$api" --manifest ../AndroidManifest.xml -A ../assets res.zip
if [ -n "${ECJ:-}" ]; then
 java -jar "$ECJ" -8 -nowarn -proc:none -classpath "$api" -d classes ../src/*.java
else
 javac -source 8 -target 8 -classpath "$api" -d classes ../src/*.java
fi
"$bt/d8" --min-api 28 --lib "$api" --output dex classes/dev/myfedora/*.class
zip -qj raw.apk dex/classes.dex
"$bt/zipalign" -f 4 raw.apk aligned.apk
if [ ! -f debug.jks ]; then
 keytool -genkeypair -alias androiddebugkey -keystore debug.jks -storepass android -keypass android -keyalg RSA -validity 10000 -dname 'CN=My Fedora Debug'
fi
"$bt/apksigner" sign --ks debug.jks --ks-pass pass:android --out MyFedora.apk aligned.apk
"$bt/apksigner" verify --verbose MyFedora.apk
