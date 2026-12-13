#!/usr/bin/env bash
# Speed and privacy settings for a Fire TV or Android TV, over ADB. Everything is reversible
# (see the "Undo" lines). Run it after tools/disable.sh.
#
#   TV_HOST=<tv ip> scripts/tune.sh [--adblock-dns] [--no-system-updates] [--background-limit pkg ...]
#
#   always:               animations at 0.5x, no always-on Wi-Fi / Bluetooth scanning,
#                         fewer apps kept in memory after you close them (16 instead of 32)
#   --adblock-dns         private DNS AdGuard (blocks ads and trackers for the whole device).
#                         Glass's DnsGuard switches it off by itself if it ever leaves the TV
#                         without internet (e.g. after a power cut) and back on when it's fixed.
#   --no-system-updates   Android TV: no automatic system update install (apps still update)
#   --background-limit    the listed apps run only while open (e.g. streaming apps that keep
#                         working in the background); they still update normally
#
# Undo:  settings put global private_dns_mode off; settings delete global activity_manager_constants;
#        settings put global ota_disable_automatic_update 0;
#        cmd appops set <pkg> RUN_ANY_IN_BACKGROUND allow
set -euo pipefail
cd "$(dirname "$0")/.."
: "${TV_HOST:?set TV_HOST to the TV IP address}"
export TV_HOST
t() { tools/venv/bin/python -I tools/tv.py "$@"; }

CMDS="settings put global window_animation_scale 0.5
settings put global transition_animation_scale 0.5
settings put global animator_duration_scale 0.5
settings put global wifi_scan_always_enabled 0
settings put global ble_scan_always_enabled 0
settings put global activity_manager_constants max_cached_processes=16"

while [ $# -gt 0 ]; do
  case "$1" in
    --adblock-dns) CMDS="$CMDS
settings put global private_dns_specifier dns.adguard-dns.com
settings put global private_dns_mode hostname" ;;
    --no-system-updates) CMDS="$CMDS
settings put global ota_disable_automatic_update 1" ;;
    --background-limit) shift
      while [ $# -gt 0 ] && [ "${1#--}" = "$1" ]; do
        CMDS="$CMDS
cmd appops set $1 RUN_ANY_IN_BACKGROUND ignore
am force-stop $1"; shift
      done; continue ;;
    *) echo "unknown option $1"; exit 1 ;;
  esac
  shift
done
echo "$CMDS" | t --batch
