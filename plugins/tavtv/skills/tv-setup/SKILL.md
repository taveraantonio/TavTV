---
name: tv-setup
description: Set up, clean up and speed up a Fire TV or Android TV (smart TV, stick, projector) over ADB from this computer, and install the Glass home screen. Use when the user wants to debloat their TV, remove ads or telemetry, make the TV faster, replace the home screen/launcher, fix HDMI inputs, or undo any of it. Also "configura la mia TV", "velocizza la TV", "togli la pubblicità dalla TV".
---

# TavTV setup

You guide the user through setting up their TV with the TavTV repo: github.com/taveraantonio/TavTV.
Work one step at a time, explain each step in plain words, in the user's language, and **ask before any change on the TV**. Everything is reversible; say so.

## 0. Get the repo and the tools

- If the current folder is not a clone of TavTV, clone it (ask where):
  `git clone https://github.com/taveraantonio/TavTV && cd TavTV`
- `python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt`
- To build Glass you need JDK 17 and the Android SDK. On a Mac: `brew install openjdk@17 android-commandlinetools`, then accept licences with `sdkmanager --licenses` (ask the user: licence acceptance is theirs). Set `JAVA_HOME` and `ANDROID_HOME` for the build.

## 1. Connect

1. Ask the user to turn on ADB on the TV:
   - Fire TV: Settings → My Fire TV → About → click the device name 7 times → Developer options → ADB debugging.
   - Android TV / Google TV: Settings → Device preferences → About → click Build 7 times → Developer options → USB debugging (some models also have "Network debugging").
2. Find the TV's IP (Settings → Network, or `arp -a`; scanning port 5555 on the LAN is fine).
3. `TV_HOST=<ip> tools/venv/bin/python tools/tv.py --probe`. The TV shows "Allow USB debugging?": the user presses **Allow** (tick "Always allow from this computer"). A 120 s timeout usually means the prompt is waiting on screen.
4. Report model, Android version, RAM (`grep MemTotal /proc/meminfo`) and current launcher.

## 2. Look before touching (read-only)

- What is on screen: `dumpsys activity activities | grep -m1 mResumedActivity`. **If the user is watching something, don't interrupt: ask first.** Check this before every install or test.
- Packages: `pm list packages -e`, `pm list packages -d`, `pm list packages -3`.
- Memory and CPU: `top -b -n 1 -m 12`, `MemAvailable` in `/proc/meminfo`.
- Network use per app: `/proc/net/xt_qtaguid/stats` (if present) or `dumpsys netstats detail`, mapped to apps with `cmd package list packages --uid <uid>`.
- **Save a backup** of `pm list packages -e`, `pm list packages -d` and the settings you will change (`settings get global ...`) into a local folder before changing anything, and tell the user where.

## 3. Install Glass (ask first)

Ask the user how to sign Glass (one question, recommend the first):
1. **Own key (recommended)**: `TV_HOST=<ip> scripts/install-glass.sh`. Creates a private key in `~/.config/glass-signing` the first time and reuses it. Release build: nothing over ADB can read Glass's files. Tell them to keep (back up) that folder.
2. **A keystore they already have**: `TV_HOST=<ip> scripts/install-glass.sh --keystore <file.jks> --alias <alias>`. The script asks the passwords in the terminal: never ask the user to type passwords in chat, and never pass them on the command line; let the user run this one themselves if it needs typing.
3. **No key, quick try**: `TV_HOST=<ip> scripts/install-glass.sh --no-key`. Debug build: its files are readable over ADB, and moving to a real key later needs `pm uninstall` (dock and settings are lost). Say so before using it.

An install that fails with a signature error means a Glass signed with another key is already there: ask before uninstalling it.
- Fire TV: the Amazon launcher can't be disabled; Glass redirects the Home button (accessibility service). Android TV: Glass also becomes the default Home.
- On Android TV the stock launcher (`com.google.android.tvlauncher`) has a higher Home priority than any app: Glass's service redirects it, and disabling it (it is in the projector list) makes Glass the only Home. Ask before disabling it.
- After installing, verify: press Home (`input keyevent HOME`) from another app and check `mResumedActivity` is Glass. An injected HOME from the shell is not filtered by accessibility on some devices, and Android may delay app switches for 5 s after Home: wait before concluding.

## 4. Clean up (ask first, show the list)

- Use `devices/<model>/debloat.txt` if there is one. Otherwise build a list with the user: start from the categories in the existing lists (telemetry, ads, promos, tutorials, preloaded apps they don't use), check each package exists, explain each one, and **keep** updates, app store, the TV's own hardware services (picture, tuner, HDMI, remote, Bluetooth), voice and casting unless the user says otherwise. Save the new list under `devices/<model>/`.
- `TV_HOST=<ip> tools/disable.sh <list>`; undo with `tools/restore.sh <list> [stock launcher]`.
- Only `pm disable-user`, never uninstall. Some Fire OS packages are protected and refuse: note them as comments.

## 5. Tune (ask which options)

`TV_HOST=<ip> scripts/tune.sh [--adblock-dns] [--no-system-updates] [--background-limit <pkg> ...]`
- Explain trade-offs: ad-blocking DNS can make some apps retry blocked telemetry (Prime Video on Fire TV looped at 85% CPU): limit those with `--background-limit`. Glass's DNS guard switches the DNS off by itself if it ever breaks internet.
- Re-measure memory and network after, and tell the user the real numbers. Never invent "seconds saved": only report what you measured before and after.

## Safety rules (learned the hard way)

- **Never turn Wi-Fi off over network ADB** (`svc wifi disable`): the connection dies with it and the "enable" never runs, leaving the TV offline until someone fixes it with the remote.
- **Remote keys one at a time**, each followed by a screenshot (`screencap -p /data/local/tmp/s.png`, then `tools/tv.py --pull`). Blind key sequences end up in random menus (once: the Wi-Fi settings).
- Never type passwords or accept terms on the TV for the user.
- Before leaving, return the TV to the home screen, and tell the user they can turn ADB off again; everything keeps working.

## Troubleshooting

- **"Connected, no internet" after a power cut** with private DNS on: names don't resolve (`ping 8.8.8.8` works, `ping google.com` doesn't). `settings put global private_dns_mode off` fixes it now; Glass's DnsGuard does it automatically.
- **HDMI input doesn't open on Fire OS 8.1.8.6+**: Live TV refuses other apps ("Redirecting to LiveTvSettings for CTS compliance"). Glass opens inputs itself with a TvView; make sure Glass is up to date.
- **Back to Home is slow after films**: Glass was killed for memory; this version keeps it alive. Check with `dumpsys activity exit-info com.ivantrj.glasslauncher`.
- **TV wakes up slowly**: an app looping in the background (check `top` right after wake). Glass closes apps a minute after standby; limit the culprit with `--background-limit`.
