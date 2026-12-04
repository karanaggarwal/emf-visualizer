# EMF Visualizer

Maps the radio signals your devices can hear (Wi-Fi, Bluetooth LE, Bluetooth Classic), shows them live, keeps the max for each one, and tags every reading with where you are standing.

It measures **received signal strength (dBm) of signals the radios can decode**. It is not a calibrated broadband EMF meter. See the footer of the dashboard for how to read the numbers.

## Mac

**Just want the app?** Download `EMFProbe-mac-*.zip` from [Releases](https://github.com/karanaggarwal/emf-visualizer/releases/latest), unzip it and move **EMFProbe.app** to Applications. It runs on Intel and Apple Silicon Macs with macOS 13 or newer. The app isn't signed with a paid Apple developer certificate, so macOS blocks the first launch: on macOS 14, right-click the app → **Open** → **Open**; on macOS 15 or newer, double-click it, then go to **System Settings → Privacy & Security** and click **Open Anyway**. The downloaded app keeps its logs in `~/Library/Application Support/EMF Probe/logs` (📡 menu → Show Logs Folder).

To build it yourself:

```bash
mac/build.sh                 # developer build: mac/build/EMFProbe.app, uses ../web and ../logs
open mac/build/EMFProbe.app  # starts collecting and opens the EMF Visualizer window
mac/build.sh --dist          # shareable build: mac/dist/EMFProbe-mac-<version>.zip (universal, macOS 13+)
```

- Grant **Bluetooth** and **Location** when asked. Location is only used because macOS hides Wi-Fi names and IDs (BSSID) without it; the app never reads coordinates.
- The app opens its own window on the **Now** view: your total in µW/m², the five strongest sources with each one's share of the total (and whether it's getting stronger or weaker as you move), a plain-language tip, and how the total compares with the safety standards. **Details** has everything else: charts, the position map, the Wi-Fi spectrum and the full sources table. Closing the window keeps the app recording in the menu bar.
- A 📡 item appears in the menu bar: Open EMF Visualizer / Open in Browser / Show Logs Folder / Show Side Widget / Quit. The dashboard is also at http://127.0.0.1:8765 in any browser.
- **Side widget:** a small always-on-top panel (top-right by default) lists the **five strongest sources right now**, each in µW/m² (dBm below), plus the total. It uses the same ranking as the dashboard's "Strongest source" card and reads the app's memory once a second, only while it's visible. Drag it anywhere (the spot is remembered); right-click it for Open Dashboard / Hide; toggle it from the 📡 menu.
- Walk around with the laptop open; click the cell you're in on the **Position map** (or use arrow keys). Esc stops tagging.
- Every sample is appended to `logs/session-YYYYMMDD-HHMMSS.ndjson`. Old sessions can be reopened from the dropdown, and **Export CSV** gives a spreadsheet-friendly copy.
- Rebuilding re-signs the app ad hoc, so macOS may ask for the permissions again. The developer and shareable builds share one app ID, so running one after the other moves the permissions too.
- **Scan speed** (header): *Max* logs the connected network on every change (polled 10×/s; the driver updates ~1–3×/s) and Bluetooth LE up to 10×/s per device; *Normal* is 2/s and 1/s; *Battery saver* 1/s and one per 5 s. **Readings of all nearby Wi-Fi networks come from the macOS scan cache.** An app can trigger a full scan only about every 14 s (requests in between return the cache, and forcing a cache clear just gets "Resource busy"), but macOS also merges in results from its own background scans, so in practice the cache refreshes every ~2–9 s. The app checks every second, logs each refresh, and skips unchanged repeats. Bluetooth LE in practice arrives at up to ~1 reading/s per device, limited by how often devices advertise and how macOS delivers them.
- **Sources table:** each source shows **Current, Mean and Max**, each in µW/m² with dBm below, sorted by current power density (strongest first) until you click another column. Mean is a power average (µW/m² averaged, then also shown in dBm). Sources not heard for **15 minutes** drop out of the table and the Other sensors list. On a long live phone session the dashboard loads only the last 32 MB of the log (the header says so); open the file from the dropdown to see all of it.
- **Safety standards:** the Now view compares your total with official public limits (ICNIRP 2020, FCC, India's DoT rule, Switzerland's installation limit for homes and schools) and with precautionary guides (SBM-2015, BioInitiative 2012), all in µW/m², each linked to its source document. These are reference points only: the app reads lower than a calibrated meter.
- **Light and dark:** the header switch picks Auto (follows the system), Light or Dark; the choice is remembered.
- **One router, several networks:** a router or mesh unit often advertises several networks (main, guest, backhaul) from one radio. Networks on the same channel, from the same scan, within 1 dB of each other count once in totals and in the top-5 lists, shown as "+N more networks on this router".
- **Units:** the header toggles between received power (dBm) and **estimated power density (µW/m²)**, the unit RF meters like the Safe and Sound Pro2 use. The estimate uses the far-field formula S = P · 4π / (G · λ²) per signal frequency; set the antenna gain in dBi (default 0 = ideal antenna; real laptop antennas are lossy, so the true field is usually higher). Treat it as ±10 dB. The "Where this sits" strip places the total on a log scale against the SBM-2015 building-biology guide and the ICNIRP 2020 public limit. CSV exports include a `uw_m2_est` column.

What the Mac reads:

| Source | API | Rate |
|---|---|---|
| Connected Wi-Fi: RSSI, noise, link rate, channel | CoreWLAN `CWInterface` | 2/s |
| Every nearby Wi-Fi network: RSSI, channel, width, band | CoreWLAN `scanForNetworks` | one scan every ~4 s |
| BLE advertisers: RSSI, vendor, advertised tx power | CoreBluetooth | up to 4/s per device |
| Connected Classic Bluetooth (headphones, mice…) | IOBluetooth `rawRSSI` | 1/s |

## Android

**Just want the app?** Download the latest `EMFProbe-*.apk` from [Releases](https://github.com/karanaggarwal/emf-visualizer/releases/latest), open it on your phone and allow installing from that app. To build it yourself:

```bash
android/build.sh   # builds android/EMFProbe.apk; installs and starts it if a phone is plugged in
```

- Needs a phone on Android 10 or newer. Turn on **Developer options → USB debugging**, plug it in, accept the "Allow USB debugging" prompt on the phone, then run the script. Without a cable, copy `android/EMFProbe.apk` to the phone and open it (allow "install unknown apps").
- On first launch allow **Location** (Android hides Wi-Fi/BLE scan results and cell info without it; coordinates are never stored), **Nearby devices** (Bluetooth / Wi-Fi), **Phone** (cell bandwidth) and **Notifications** (the "recording" notification that keeps logging alive with the screen off; it has a Stop button).
- The app shows the same dashboard as the Mac, full screen, starting on the **Now** view. Tap position-map cells as you walk.
- **Home-screen widget:** long-press the home screen → **Widgets** → **EMF Probe** → **EMF: strongest now** (4×3). It shows the five strongest sources right now (µW/m², dBm below) and the total, refreshed every 5 s while the screen is on and the app is recording. Tap it to open the app.
- **Turn off Developer options → "Wi-Fi scan throttling"**. Otherwise Android allows only 4 Wi-Fi scans per 2 minutes, and the app spreads them out to one every 30 s; the Wi-Fi pill says so.
- Logs go to `/sdcard/Android/data/local.emfvisualizer.probe/files/logs/`. Copy them to the Mac with `adb pull /sdcard/Android/data/local.emfvisualizer.probe/files/logs/ logs/android/` and open them with **Open file…**. While the phone is plugged in, the script also forwards its live dashboard to http://127.0.0.1:8766 on the Mac. Export CSV saves into the phone's Downloads.

What the phone reads (no root):

| Source | API | `kind` | Rate (Max mode) |
|---|---|---|---|
| Every nearby Wi-Fi network: RSSI, centre frequency, width, standard, raw beacon IEs (decoded like the Mac) | `WifiManager` scan results | `wifi` | each new observation; scans every 2 s if throttling is off, else every 30 s |
| Connected Wi-Fi: RSSI, TX/RX link speed | `WifiInfo` | `wifi_link` | polled 10×/s, logged on change (driver updates ~every 1–3 s) |
| BLE advertisers: RSSI, TX power, PHY, raw advertisement | `BluetoothLeScanner` (low latency) | `ble` | up to 10/s per device |
| Serving + neighbour cells (LTE, 5G NR, GSM, WCDMA): RSRP/RSRQ/RSSI/SINR/CQI, timing advance, exact downlink/uplink MHz from the ARFCN | `TelephonyManager.requestCellInfoUpdate` | `cell` | asked every 1 s; the modem refreshes every ~2 s (screen on, Wi-Fi off or charging) or ~10 s |
| Satellites: C/N0 per satellite and band | `GnssStatus` | `gnss` | 1/s |
| GNSS receiver gain per band (drops when more RF energy is in the band) | `GnssMeasurementsEvent` AGC (Android 13+) | `gnss_agc` | 1/s |
| Magnetic field µT: mean, variation, x/y/z | magnetometer at max rate | `mag` | one summary per 0.5 s |
| Connected Wi-Fi channel **busy %**, counting anything on the air (other Wi-Fi, microwaves, baby monitors); optional | the Wi-Fi chip's CCA counter, read from `dumpsys wifi` | `wifi_busy` | every 3 s; needs a one-time USB grant (below) |

**Channel busy %** is the only "anything on the air" reading a stock Pixel gives without root, and only for the channel you're connected to. Android keeps it in a system report that apps can't read unless granted the `DUMP` permission over USB. `android/build.sh` does that after installing. To do it by hand: `adb shell pm grant local.emfvisualizer.probe android.permission.DUMP`. The grant survives app updates but not an uninstall. With the screen off the radio only listens ~35 ms every 5 s, so each reading pools up to 60 s.

Cell `dbm` is an estimate of the whole carrier's power so it can be summed with Wi-Fi and BLE: the modem's LTE RSSI when reported, otherwise RSRP + 10·log10(12 × resource blocks), which assumes a fully loaded carrier. The raw RSRP/RSRQ/SINR are logged next to it. GNSS `dbm` is C/N0 − 174 dBm/Hz. Magnetometer, AGC and channel-busy readings have `value` + `unit` instead of `dbm`, stay out of the totals, and appear under **Other sensors**. Not possible on a stock phone: your own phone's transmit power (no public API), and any signal the radios can't decode.

Rebuilding needs JDK 17 (installed at `~/Library/Java/JavaVirtualMachines/`) and the Android SDK at `~/Library/Android/sdk`; `build.sh` finds both.

## Log format (shared by the Mac and Android apps)

One JSON object per line:

```json
{"t":1796262322.437,"device":"mac","kind":"wifi","id":"02:00:00:aa:01:01","label":"ExampleNet",
 "band":"5 GHz","channel":40,"width_mhz":80,"freq_mhz":5200,"dbm":-35,"noise_dbm":-91,
 "pos":{"x":4,"y":3}}
```

`kind` is one of `wifi`, `wifi_link`, `ble`, `bt_classic` (Mac), plus `cell`, `gnss`, `gnss_agc`, `mag` (Android). `device` is `mac` or `android`.
For Wi-Fi, `freq_mhz` is the **centre of the whole channel** (bonded 40/80/160 MHz channels included, worked out from the AP's beacon), `primary_freq_mhz` the primary 20 MHz channel, and `bss_stations` / `bss_util_pct` the AP's own client count and airtime-busy figure when it announces them.

Decoded details go in separate `meta` lines, written on first sight and then when they change (Wi-Fi at most once a minute, BLE every 15 s):

```json
{"t":…,"device":"mac","kind":"meta","for":"wifi","id":"02:00:00:aa:01:02","data":{"ssid":"ExampleNet","generation":"Wi-Fi 4 (802.11n)",
 "center_channel":5,"center_source":"beacon (HT)","security":["WPA2-Personal"],"rsn_akms":["PSK (WPA2-Personal)"],
 "wps":{"manufacturer":"TP-Link","model_name":"Deco M4R"},"tpc_tx_power_dbm":19,"bss_utilization_pct":1.6,
 "elements":[{"id":0,"name":"SSID","len":5,"hex":"…"}, …]}}
```

Wi-Fi meta decodes every beacon information element (raw hex kept per element): HT/VHT/HE/EHT operation, RSN suites, BSS Load, TPC/Country/TPE power, WPS identity, vendor OUIs. BLE meta holds the raw advertisement (manufacturer data hex, service UUIDs and data, TX power level). Bluetooth Classic meta holds class of device and both RSSI readings. Click any row in the dashboard to see it all. The dashboard's **Open file…** loads any such file, so Android logs can be viewed here too.

## Layout

```
mac/EMFProbe/main.swift   collector + local HTTP/SSE server
mac/build.sh              build script
android/                  Android app (Kotlin): collectors + the same local server, dashboard in a WebView
android/build.sh          build + install script
web/index.html            dashboard (no dependencies, served by the app)
logs/                     recorded sessions
research/                 Android data-source research
```
