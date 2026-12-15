#!/bin/bash
set -euo pipefail
umask 077
bt="${BT:-$ANDROID_HOME/build-tools/35.0.0}"
src=${1:?Укажи путь к проверенному APK}
base="${XDG_CONFIG_HOME:-$HOME/.config}/my-fedora/signing"
mkdir -p "$base"
dst="${2:-MyFedora-local.apk}"
"$bt/apksigner" verify "$src"
if [[ ! -f "$base/release.jks" ]]; then
  openssl rand -hex 32 > "$base/pass"
  keytool -genkeypair -keystore "$base/release.jks" -storepass:file "$base/pass" -keypass:file "$base/pass" -alias myfedora -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=My Fedora Local'
fi
"$bt/apksigner" sign --ks "$base/release.jks" --ks-pass "file:$base/pass" --out "$dst" "$src"
"$bt/apksigner" verify --verbose "$dst"
