#!/usr/bin/env bash
# Build Glass and install it on a Fire TV or Android TV over ADB.
#
#   TV_HOST=<tv ip> scripts/install-glass.sh                       your own key (recommended)
#   TV_HOST=<tv ip> scripts/install-glass.sh --keystore <file.jks> [--alias <alias>]
#   TV_HOST=<tv ip> scripts/install-glass.sh --no-key              quick test build, no key
#
# Signing key, your choice:
# - default: a private key of your own in ~/.config/glass-signing (owner-only, never committed),
#   created on the first run and reused after. The build is "release": not debuggable, so nothing
#   over ADB can read Glass's private files. Keep the key: an update signed with another key
#   needs an uninstall, which loses the dock and your settings.
# - --keystore: sign with a keystore you already have; the passwords are asked here, never saved.
# - --no-key: Android's shared debug key. Fine to try Glass out, but the build is debuggable
#   (anyone with ADB access to the TV can read its files) and moving to a real key later needs
#   an uninstall.
# Fire TV: Glass takes over the Home button through an accessibility service (the Amazon
# launcher can't be disabled). Android TV: Glass also becomes the default Home.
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

MODE=own KEYSTORE="" ALIAS=""
while [ $# -gt 0 ]; do
  case "$1" in
    --no-key) MODE=debug ;;
    --keystore) MODE=keystore; KEYSTORE="${2:?--keystore needs a file}"; shift ;;
    --alias) ALIAS="${2:?--alias needs a name}"; shift ;;
    *) echo "unknown option $1"; exit 1 ;;
  esac
  shift
done

# 1. The signing key
case "$MODE" in
  own)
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
    unset GLASS_SIGNING ;;
  keystore)
    [ -f "$KEYSTORE" ] || { echo "No keystore at $KEYSTORE"; exit 1; }
    KEYSTORE="$(cd "$(dirname "$KEYSTORE")" && pwd)/$(basename "$KEYSTORE")"
    [ -n "$ALIAS" ] || read -r -p "Key alias in $KEYSTORE: " ALIAS
    read -r -s -p "Keystore password: " SPW; echo
    read -r -s -p "Key password (Enter = same): " KPW; echo
    [ -n "$KPW" ] || KPW="$SPW"
    # The passwords live only in a temporary owner-only file for the length of the build
    TMPDIR_SIGN=$(mktemp -d); chmod 700 "$TMPDIR_SIGN"
    trap 'rm -rf "$TMPDIR_SIGN"' EXIT
    (umask 077; printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=%s\nkeyPassword=%s\n' \
       "$KEYSTORE" "$SPW" "$ALIAS" "$KPW" > "$TMPDIR_SIGN/signing.properties")
    unset SPW KPW
    export GLASS_SIGNING="$TMPDIR_SIGN/signing.properties" ;;
  debug)
    echo "No key: debug build. Anyone with ADB access to the TV can read Glass's files."
    echo "To switch to your own key later you'll need to uninstall Glass first (the dock is lost)." ;;
esac

# 2. Build
if [ "$MODE" = debug ]; then
  (cd launcher && ./gradlew -q assembleDebug --console=plain)
  APK=launcher/app/build/outputs/apk/debug/app-debug.apk
else
  (cd launcher && ./gradlew -q assembleRelease --console=plain)
  APK=launcher/app/build/outputs/apk/release/app-release.apk
fi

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
