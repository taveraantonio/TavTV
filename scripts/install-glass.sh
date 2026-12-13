#!/usr/bin/env bash
# Build Glass (release, signed with YOUR key) and install it on a Fire TV or Android TV over ADB.
#
#   TV_HOST=<tv ip> scripts/install-glass.sh
#
# - The first run creates your own signing key in ~/.config/glass-signing (owner-only, never
#   committed). Keep it: an update signed with another key needs an uninstall, which loses the dock.
# - A release build is not debuggable: nothing over ADB can read Glass's private files.
# - Fire TV: Glass takes over the Home button through an accessibility service (the Amazon
#   launcher can't be disabled). Android TV: Glass also becomes the default Home.
# Needs: JDK 17 and the Android SDK (ANDROID_HOME, or sdk.dir in launcher/local.properties).
set -euo pipefail
cd "$(dirname "$0")/.."
: "${TV_HOST:?set TV_HOST to the TV IP address}"
export TV_HOST
PKG=com.ivantrj.glasslauncher
SVC=$PKG/$PKG.HomeButtonService
PY=tools/venv/bin/python
[ -x "$PY" ] || { echo "First run: python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt"; exit 1; }
t() { "$PY" -I tools/tv.py "$@"; }

# 1. Your signing key (once)
KEYDIR="$HOME/.config/glass-signing"
if [ ! -f "$KEYDIR/signing.properties" ]; then
  echo "Creating your release key in $KEYDIR"
  mkdir -p "$KEYDIR"; chmod 700 "$KEYDIR"
  PW=$(python3 -c "import secrets; print(secrets.token_urlsafe(24))")
  (umask 077
   keytool -genkeypair -keystore "$KEYDIR/glass-release.jks" -storetype PKCS12 -alias glass \
     -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Glass" -storepass "$PW" -keypass "$PW" >/dev/null 2>&1
   printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=glass\nkeyPassword=%s\n' "$KEYDIR/glass-release.jks" "$PW" "$PW" \
     > "$KEYDIR/signing.properties")
  unset PW
fi

# 2. Build
(cd launcher && ./gradlew -q assembleRelease --console=plain)
APK=launcher/app/build/outputs/apk/release/app-release.apk

# 3. Install
"$PY" -I tools/b64push.py "$APK" /data/local/tmp/glass.apk
OUT=$(t 'pm install -r -g /data/local/tmp/glass.apk; rm /data/local/tmp/glass.apk')
echo "$OUT"
case "$OUT" in
  *Success*) ;;
  *) echo "Install failed. If a Glass signed with another key is installed, uninstall it first:"
     echo "  TV_HOST=$TV_HOST tools/venv/bin/python tools/tv.py pm uninstall $PKG"; exit 1 ;;
esac

# 4. Permissions: switch the Home redirect back on after a force-stop, and turn Wi-Fi/DNS guards on
t "pm grant $PKG android.permission.WRITE_SECURE_SETTINGS"

# 5. Home button service (keeps any other accessibility service that is on)
CUR=$(t 'settings get secure enabled_accessibility_services' | tr -d '\r\n')
case "$CUR" in
  *"$SVC"*) NEW="$CUR" ;;
  null|"") NEW="$SVC" ;;
  *) NEW="$CUR:$SVC" ;;
esac
t "settings put secure enabled_accessibility_services '$NEW'; settings put secure accessibility_enabled 1"

# 6. Android TV (no Amazon launcher): Glass is also the default Home
if ! t 'pm list packages com.amazon.tv.launcher' | grep -q amazon; then
  t "cmd package set-home-activity $PKG/.HomeActivity" >/dev/null || true
fi

t "am start -n $PKG/.HomeActivity" >/dev/null
echo "Glass installed. Press Home on the remote."
