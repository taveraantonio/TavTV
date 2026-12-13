# TavTV

A clean, fast home screen for **Fire TV** and **Android TV**, plus the scripts to take the junk off the
TV first. Everything runs from your computer over the network (ADB): no root, nothing to buy, every
step reversible.

Built and tested on a **Xiaomi F2 Fire TV** (Fire OS 8) and a **Xiaomi Mi Smart Projector 2**
(Android TV 9). The scripts work on other models too; only the lists in `devices/` are model-specific.

> 🇮🇹 Italiano più sotto: [Guida in italiano](#guida-in-italiano)

![Glass home screen on a Xiaomi F2 Fire TV](docs/screenshots/fire-tv-home.jpg)

| All your apps | Inputs open inside Glass |
|---|---|
| ![App grid](docs/screenshots/fire-tv-grid.jpg) | ![Inputs menu](docs/screenshots/fire-tv-inputs.jpg) |

<sub>Screenshots in Italian, from a Xiaomi F2 Fire TV with the sky background at midday.</sub>

## What you get

**Glass, the home screen**
- Apple TV style: a dock of your favourite apps and a grid of all the others, banners for every app.
- Italian and English. Sky background that follows the time of day, or plain black.
- Hold OK on an app: move it, put it in the dock, hide it.
- Top bar: Home (Amazon smart home, on Fire TV), TV (live TV), Inputs (HDMI 1, 2, 3, AV, USB),
  Wi-Fi, Settings. Pills that don't work on a device are hidden.
- Inputs open full screen inside Glass. (Fire OS 8.1.8.6 stopped opening HDMI for other apps.)
- Back to the home screen in ~0.5 s after a film, even on 2 GB devices (Glass stays in memory).
- A minute after the TV goes to standby, apps left open are closed, so it wakes up clean.
- **DNS guard**: if an ad-blocking private DNS leaves the TV "connected, no internet" (typically
  after a power cut, when the router comes back after the TV), Glass switches it off by itself
  and back on once internet is back.
- **Wi-Fi guard** (Android 9 devices, e.g. the projector): when Wi-Fi drops and Android doesn't
  reconnect within 20 s, or the router stops answering, Glass restarts Wi-Fi by itself.
- **Weather** next to the dock: now, today's max and min, and the city. The city comes from your
  internet address once a day ([GeoJS](https://www.geojs.io)), the forecast from
  [Open-Meteo](https://open-meteo.com): no account, no key. It refreshes at most every 30 minutes,
  only when the home screen is in front. That's the only thing Glass uses the internet for.

**The clean-up**
- `devices/<model>/debloat.txt`: telemetry, ads, promos and preloaded apps to disable, each with a
  reason. Updates, Appstore / Play Store, Alexa, casting and the TV's own features stay.
- `scripts/tune.sh`: faster animations, fewer apps kept in memory, no always-on scanning, optional
  ad-blocking DNS, optional "no automatic system updates", optional background limits per app.

## Quick start with Claude Code (easiest)

This repo is also a **Claude Code plugin**: Claude walks you through the whole setup, one step at a
time, and asks before changing anything.

```
/plugin marketplace add taveraantonio/TavTV
/plugin install tavtv@tavtv
```

Then just say *"set up my TV"* (or run `/tavtv:tv-setup`). In the Claude desktop app, add the
marketplace once from a terminal (`claude plugin marketplace add taveraantonio/TavTV`), then
install from **+ → Plugins** in the Code tab.

## Manual setup

You need: a computer on the same Wi-Fi as the TV, Python 3, JDK 17 and the Android SDK (only to
build Glass; on a Mac: `brew install openjdk@17 android-commandlinetools`).

1. **Turn on ADB on the TV.**
   Fire TV: Settings → My Fire TV → About → click the device name 7 times, then Developer options →
   ADB debugging. Android TV: Settings → Device preferences → About → click Build 7 times, then
   Developer options → USB debugging. Note the TV's IP address (Settings → Network).
2. **Set up the tools** (once):
   ```bash
   python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt
   ```
3. **Connect** (accept "Allow USB debugging?" on the TV, tick "Always allow"):
   ```bash
   TV_HOST=192.168.1.50 tools/venv/bin/python tools/tv.py --probe
   ```
4. **Install Glass:**
   ```bash
   TV_HOST=192.168.1.50 scripts/install-glass.sh
   ```
5. **Clean up** (pick your model's list, or copy one and edit it):
   ```bash
   TV_HOST=192.168.1.50 tools/disable.sh devices/xiaomi-f2-fire-tv/debloat.txt
   ```
6. **Tune** (optional):
   ```bash
   TV_HOST=192.168.1.50 scripts/tune.sh --adblock-dns
   ```
7. Turn ADB off again on the TV if you like: everything keeps working.

**Undo everything:** `tools/restore.sh <same list> [stock launcher package]`, and uninstall Glass
from Settings → Applications. On Fire TV, Glass's Settings menu also has *Disable Glass*.

## Good to know

- Disable, never uninstall: system apps are only switched off for your user and come back with
  `pm enable` (or a factory reset).
- After a big system update some apps may come back: run the clean-up line again.
- Glass's settings live in the app; a new install signed with a different key needs an uninstall
  and loses the dock order. Keep `~/.config/glass-signing`.
- Ad-blocking DNS can upset apps whose telemetry it blocks (Prime Video retried in a loop on Fire
  TV): limit them with `--background-limit com.amazon.firebat`.

## Credits

Glass started from [ivantrj/firetv-glass-launcher](https://github.com/ivantrj/firetv-glass-launcher);
the ADB tools come from [Gathin23/cleanyourtv](https://github.com/Gathin23/cleanyourtv). Both MIT.
The weather (code and icons) comes from the same project's December 2026 version; data by
[Open-Meteo](https://open-meteo.com) and [GeoJS](https://www.geojs.io).
Outfit font: SIL Open Font License (`launcher/app/src/main/assets/fonts/OFL.txt`).

---

## Guida in italiano

Una Home pulita e veloce per **Fire TV** e **Android TV**, più gli script per togliere dalla TV
pubblicità, telemetria e app inutili. Tutto dal computer via rete (ADB): niente root, tutto
reversibile.

**Il modo più semplice è con Claude Code:** installa il plugin (comandi qui sopra in *Quick start*)
e scrivi *"configura la mia TV"*. Claude ti guida un passo alla volta e chiede prima di cambiare
qualcosa.

**A mano**, in breve:
1. Sulla TV attiva il debug ADB (Impostazioni → La mia Fire TV → Info → premi 7 volte sul nome,
   poi Opzioni sviluppatore → Debug ADB; su Android TV: Preferenze del dispositivo → Info → 7 volte
   su Build, poi Debug USB) e annota l'indirizzo IP della TV.
2. `python3 -m venv tools/venv && tools/venv/bin/pip install -r tools/requirements.txt`
3. `TV_HOST=<ip> tools/venv/bin/python tools/tv.py --probe` e sulla TV premi **Consenti**.
4. `TV_HOST=<ip> scripts/install-glass.sh` installa Glass.
5. `TV_HOST=<ip> tools/disable.sh devices/<modello>/debloat.txt` disattiva le app inutili.
6. `TV_HOST=<ip> scripts/tune.sh --adblock-dns` velocizza e blocca la pubblicità.

Per tornare indietro: `tools/restore.sh <stesso elenco>`.
