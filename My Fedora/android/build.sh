#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
bt="${BT:-$ANDROID_HOME/build-tools/35.0.0}"
api="${API:-$ANDROID_HOME/platforms/android-35/android.jar}"
mkdir -p build
cd build
rm -rf classes dex
mkdir classes dex
if [ ! -f jsch.jar ]; then
 artifact=com/github/mwiede/jsch/0.2.25/jsch-0.2.25.jar
 curl -fsSL --retry 2 --max-time 45 "https://maven-central.storage-download.googleapis.com/maven2/$artifact" -o jsch.jar ||
   curl -fsSL --retry 3 --max-time 45 "https://repo.maven.apache.org/maven2/$artifact" -o jsch.jar
fi
echo "069a4e86fe1e5dbfe7bb504a6e4f973659898933e560e6649ae40da8c7070d1c  jsch.jar" | sha256sum -c -
cp jsch.jar base.jar
zip -qd base.jar 'META-INF/versions/*' 'module-info.class' 
"$bt/aapt2" compile --dir ../res -o res.zip
"$bt/aapt2" link -o raw.apk -I "$api" --manifest ../AndroidManifest.xml -A ../assets res.zip
if [ -n "${ECJ:-}" ]; then
 java -jar "$ECJ" -8 -nowarn -proc:none -classpath "$api:base.jar" -d classes ../src/*.java
else
 javac -source 8 -target 8 -classpath "$api:base.jar" -d classes ../src/*.java
fi
"$bt/d8" --min-api 28 --lib "$api" --output dex base.jar classes/dev/myfedora/*.class
zip -qj raw.apk dex/classes.dex
"$bt/zipalign" -f 4 raw.apk aligned.apk
export BUILD_PASS="$(openssl rand -hex 24)"
trap 'rm -f ephemeral.jks' EXIT
keytool -genkeypair -alias androiddebugkey -keystore ephemeral.jks -storepass:env BUILD_PASS -keypass:env BUILD_PASS -keyalg RSA -validity 10000 -dname 'CN=My Fedora Debug'
"$bt/apksigner" sign --ks ephemeral.jks --ks-pass env:BUILD_PASS --out MyFedora.apk aligned.apk
"$bt/apksigner" verify --verbose MyFedora.apk
