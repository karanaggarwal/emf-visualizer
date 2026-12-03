# Android RF / EMF data sources: full inventory (December 2026)

Research for the Android side of **EMF Visualizer**: a phone app that logs, plots, stores and keeps the max of every radio and field measurement the phone can expose, tagged with indoor position, and writes the same NDJSON as `mac/EMFProbe`.

Scope: Android 9 to Android 17 (API 28 to 37), with the Android 15, 16, 16 QPR2 and 17 changes called out. Facts marked **[verified]** were checked this session against developer.android.com, AOSP source (googlesource.com), or the project's own repository. Facts marked **[unverified]** come from secondary sources or memory and should be tested on a device before you rely on them.

---

## 1. Executive summary

**What a stock, unrooted phone can measure well**
- **Wi-Fi**: per-BSSID RSSI (dBm), frequency, channel width, Wi-Fi standard (a/b/g/n/ac/ax/be), MLO links, and the raw beacon information elements. Also the connected link's RSSI and TX/RX link speed. Android throttles scans to **4 per 2 minutes in the foreground and 1 per 30 minutes in the background**. A developer-options toggle (Android 10+) turns the throttle off, and `WifiManager.isScanThrottleEnabled()` tells you whether it is on. [verified]
- **Cellular**: serving and neighbour cells for LTE (RSRP, RSRQ, RSSI, RSSNR, CQI, timing advance) and NR (SS-RSRP/RSRQ/SINR, CSI-RSRP/RSRQ/SINR, per-subband CQI, timing advance on API 34+), plus GSM and WCDMA. The ARFCN gives an exact downlink frequency. **The modem only refreshes CellInfo every 2 s when the screen is on and Wi-Fi is not connected (or the phone is charging). Otherwise the floor is 10 s.** [verified, AOSP `DeviceStateMonitor`]
- **Bluetooth**: BLE advertiser RSSI and advertised TX power, and Classic inquiry RSSI. AOSP limits an app to **5 BLE scan starts per 30 s**, with a 10-minute scan timeout. [verified, AOSP `AdapterService`]
- **GNSS**: per-satellite C/N0 per band (L1/E1/B1, L5/E5a, and so on). Since API 33 you also get **per-band Automatic Gain Control (AGC)**. AGC is a real in-band RF power and jamming indicator at roughly 1.2 GHz and 1.575 GHz, and it is the only way a phone can sense non-decodable RF energy in a band. [verified]
- **Magnetometer**: three axes in µT, up to 200 Hz without special permission, faster with the normal-level `HIGH_SAMPLING_RATE_SENSORS` permission. It sees DC field anomalies well. It cannot cleanly resolve 50/60 Hz mains, because most chips top out near 100 Hz and the mains signal aliases. It only detects strong AC sources, roughly ≥0.5 to 1 µT, such as panels, transformers and motors.
- **Ranging for positioning**: Wi-Fi RTT (802.11mc, and 802.11az NTB on Android 15+) gives 1–2 m accuracy to FTM-capable APs. Android 16 added the unified `android.ranging` module (UWB, BLE Channel Sounding, BLE RSSI, Wi-Fi NAN RTT). Android 17 adds UWB DL-TDoA and Wi-Fi Proximity Detection. ARCore motion tracking is the most practical sub-metre indoor pose source.

**Surprising findings**
1. **NFC field strength is exposed (Android 15+).** `PollingFrame.getVendorSpecificGain()` is documented as "the gain representing the field strength of the NFC field". It reaches a `HostApduService` in observe mode, so the phone can log 13.56 MHz reader fields such as payment terminals and access readers. It depends on hardware support (Pixel-class NFC controllers). [verified API; device support unverified]
2. **Wi-Fi APs announce their own transmit power.** `ScanResult.getInformationElements()` (API 30) returns raw beacon IEs. Parsing the 802.11h TPC Report, the Country/Power Constraint elements and the 6 GHz Transmit Power Envelope gives the AP's EIRP. Then path loss = TX − RSSI, a much better quantity to map than RSSI alone. [IE access verified; per-AP availability varies]
3. **`WifiManager.getChannelData()` is a public API** (NEARBY_WIFI_DEVICES) that returns the AP count per channel. **Channel busy time (CCA) and channel utilisation exist only in `WifiUsabilityStatsEntry`, which is a @SystemApi.** The shell UID holds the needed permission, so the busy time can be read through **Shizuku without root**. [verified, AOSP API files and Shell manifest]
4. **Shizuku (ADB-level, no root) unlocks a lot.** The AOSP shell UID holds `MODIFY_PHONE_STATE`, `READ_PRECISE_PHONE_STATE`, `READ_PRIVILEGED_PHONE_STATE`, `NETWORK_SETTINGS`, `LOCATION_HARDWARE`, `DUMP`, `BATTERY_STATS` and `WIFI_UPDATE_USABILITY_STATS_SCORE`. That covers PhysicalChannelConfig (band, bandwidth, uplink and downlink frequency of every carrier), `requestModemActivityInfo()` (modem **TX time per power bin**), `setSignalStrengthUpdateRequest()`, Wi-Fi usability stats and `dumpsys`. [verified, Shell `AndroidManifest.xml`]
5. **Uplink TX power has no public API and no Shizuku API.** The closest you get without root is the five-bin TX-time histogram in `ModemActivityInfo` (bins <0, 0–8, 8–15, 15–20, >20 dBm; exact edges unverified). It is a cumulative duration, not a live dBm value. **Exact per-subframe PUSCH and PUCCH TX power (dBm) is available on rooted Qualcomm phones** through `/dev/diag` log codes 0xB139 and 0xB13C. MobileInsight's parser has a field literally named `"PUSCH Tx Power (dBm)"`. [verified in mobileinsight-core source]
6. **Current Pixels are poor research phones for cellular.** Pixel 6–10 use Samsung Exynos/Shannon modems (Pixel 10 kept the Exynos 5400 per pre-launch reporting; no teardown checked), and Network Survey+ calls its Shannon support "unreliable". For root-level cellular work, buy a Qualcomm Snapdragon phone. For root-level Wi-Fi monitor mode, no current flagship has working public support: Nexmon only lists flash patching on Pixel 7/8/9 and S22+, **not monitor mode**. [verified, Nexmon README]
7. **Android 17 (API 37) affects the Mac link.** Apps targeting API 37 need `ACCESS_LOCAL_NETWORK` (NEARBY_DEVICES group) to talk to devices on the LAN, including the Mac dashboard. `adb reverse` over USB avoids the issue. A Google Play policy starting January 2027 also requires a declaration justifying `ACCESS_FINE_LOCATION` for API 37 targets. [verified for the permission; Play dates from press reports]

**What is not possible on any phone without external hardware**
- Calibrated field strength (V/m, mW/m², µT RMS at ELF).
- Broadband or out-of-band spectrum.
- Energy from radios the phone cannot decode: 5G mmWave you are not attached to, DECT, 433/868 MHz ISM, radar, microwave-oven leakage. The one exception is coarse GNSS-band AGC.

For those, attach an RTL-SDR, HackRF or Airspy (via RF Analyzer or the SDR driver), a tinySA spectrum analyser (USB serial), or a USB EMF meter such as the GQ EMF-390.

---

## 2. Caveats that apply to everything

- **Phone RSSI is not field strength.** It is the power the chip estimates at its own antenna port: antenna gain, hand and body loss, orientation and chip calibration are all folded in. Across devices, expect ±5–10 dB spread on the same signal, and different scales between chip vendors. Store `device_model` with every session and allow a per-device, per-band offset table.
- **Only decodable signals.** Wi-Fi RSSI comes from beacons and probe responses, cellular RSRP from reference signals, BLE RSSI from advertisements. Busy data traffic does not raise those numbers, even though it raises actual exposure.
- **Your own phone's uplink is usually the largest RF exposure near the body**, and it is the hardest thing to measure (section 4.3).
- Timestamps: sensor events use `elapsedRealtimeNanos`, and `ScanResult.timestamp` is µs since boot. Convert them all to one monotonic clock, then to Unix epoch seconds for export.

---

## 3. Master table

Priority: **M** = must-have, **N** = nice-to-have, **X** = exotic or research.

| # | Source | Measures (units, band) | Main API | Permissions | Rate / throttle | Root? | Android | Pri |
|---|---|---|---|---|---|---|---|---|
| W1 | Wi-Fi scan | RSSI dBm per BSSID; freq MHz; width; standard; MLO; IEs (2.4/5/6 GHz) | `WifiManager.startScan/getScanResults`, `registerScanResultsCallback` | FINE_LOCATION, ACCESS/CHANGE_WIFI_STATE, location on | 4 scans / 2 min foreground, 1 / 30 min background; dev toggle removes it; one scan takes ~2–4 s | No | 9+ (getWifiStandard 30+, MLO 33+, az flag 35+) | M |
| W2 | Passive scan listening | Same as W1, from scans other apps or the OS run | `SCAN_RESULTS_AVAILABLE_ACTION` | as W1 | free | No | 10+ | M |
| W3 | Connected link | RSSI, TX/RX link Mbps, max supported speed, freq, standard | `WifiInfo` via `ConnectivityManager.NetworkCallback` (FLAG_INCLUDE_LOCATION_INFO) | ACCESS_WIFI_STATE (+FINE_LOCATION for BSSID/SSID) | ~1–3 s updates (driver RSSI poll) | No | 10+ (tx/rx speed 29+) | M |
| W4 | AP TX power from IEs | AP EIRP dBm (TPC Report / TPE / Power Constraint) | `ScanResult.getInformationElements()` | as W1 | per scan | No | 11+ | N |
| W5 | AP count per channel | APs per frequency | `WifiManager.getChannelData()` | NEARBY_WIFI_DEVICES | on demand | No | 14+ [API level unverified] | N |
| W6 | Usable channels | channel list per band/mode | `WifiManager.getUsableChannels()` | NEARBY_WIFI_DEVICES | on demand | No | 12+ | X |
| W7 | Wi-Fi RTT (STA→AP) | distance mm ± stddev, RSSI of FTM frames | `WifiRttManager.startRanging` | NEARBY_WIFI_DEVICES (target 33+) or FINE_LOCATION; location + Wi-Fi scanning on | Unlimited in foreground, throttled in background; 11az min/max interval per result | No | 9+ (11az NTB 15+) | N (positioning) |
| W8 | Wi-Fi Aware (NAN) RTT | distance to a peer phone | `WifiAwareManager` + RTT, or `RangingManager` (`WIFI_NAN_RTT`) | NEARBY_WIFI_DEVICES / RANGING | session-based | No | 8+ / 16+ | X |
| W9 | Channel busy / CCA / utilisation | ms busy per freq, utilisation 0–255, duty cycle | `WifiManager.addOnWifiUsabilityStatsListener` (@SystemApi) | WIFI_UPDATE_USABILITY_STATS_SCORE (shell has it) | ~3 s while connected [unverified] | Shizuku/ADB | 10+ | N |
| W10 | `dumpsys wifi` | link-layer stats, per-channel on/CCA time, scan history | shell | DUMP (Shizuku or `pm grant`) | on demand | Shizuku/ADB | all | X |
| W11 | nl80211 survey / `/proc/net/wireless` | noise floor dBm, channel active/busy time | `iw dev wlan0 survey dump` | root (+ an `iw` binary) | on demand | Root | driver-dependent | X |
| W12 | Monitor mode (Nexmon) | every frame's RSSI, CSI | patched Broadcom firmware | root, Magisk | continuous | Root | old devices only | X |
| C1 | Cell info (serving + neighbours) | LTE RSRP/RSRQ/RSSI/RSSNR/CQI/TA; NR SS & CSI RSRP/RSRQ/SINR, CQI list, TA; GSM RSSI/BER/TA; WCDMA RSCP/EcNo; ARFCN→MHz | `TelephonyManager.requestCellInfoUpdate`, `getAllCellInfo` (cached) | FINE_LOCATION (+READ_PHONE_STATE for some) | Modem floor 2 s (screen on and (no Wi-Fi or charging)), else 10 s | No | 10+ (NR TA 34+, CQI list 31+) | M |
| C2 | SignalStrength events | serving-cell strengths for all RATs | `TelephonyCallback.SignalStrengthsListener` | none | Event-driven; threshold/hysteresis-based reporting since ~Android 11; suppressed with screen off | No | 12+ (PhoneStateListener earlier) | M |
| C3 | ServiceState / display info | RAT, NR NSA/SA state, channel number, cell bandwidths, roaming | `ServiceStateListener`, `DisplayInfoListener` | READ_PHONE_STATE (+location for cell IDs) | event | No | 9+ | M |
| C4 | Data activity / bytes | uplink activity flag; mobile TX bytes | `DataActivityListener`, `TrafficStats.getMobileTxBytes` | none | ~1 s | No | all | M (TX proxy) |
| C5 | PhysicalChannelConfig | per-carrier band, DL/UL freq (kHz), bandwidth, PCI, connection status (CA) | `TelephonyCallback.PhysicalChannelConfigListener` | READ_PRECISE_PHONE_STATE (privileged) | event | Shizuku | 12+ | N |
| C6 | Modem TX-time histogram | ms transmitting in 5 power bins, RX time, sleep/idle | `TelephonyManager.requestModemActivityInfo` (@SystemApi) | MODIFY_PHONE_STATE (shell has it) | on demand (diff successive calls) | Shizuku | 12+ form | N (TX proxy) |
| C7 | Faster signal reporting | sets reporting thresholds | `setSignalStrengthUpdateRequest` | MODIFY_PHONE_STATE or carrier privilege | — | Shizuku | 12+ | X |
| C8 | Qualcomm diag (QCDM) | **PUSCH/PUCCH TX power dBm per subframe**, power control, serving-cell PHY measurements, RRC/NAS | `/dev/diag` via MobileInsight / QCSuper / Network Survey+ | root | ms-level | Root | Qualcomm only | X (only real TX power) |
| C9 | Samsung ServiceMode `*#0011#` / MTK EngineerMode | engineering screens (sometimes TX power) | manual; AccessibilityService scraping | none / accessibility | manual | No | vendor | X |
| B1 | BLE scan | RSSI dBm per advertiser; advertised TX power; PHY; channel not exposed | `BluetoothLeScanner.startScan` | BLUETOOTH_SCAN (+FINE_LOCATION unless neverForLocation) | 5 starts / 30 s; 10-min scan timeout; filter required with screen off | No | 12+ perms (8+ API) | M |
| B2 | Classic inquiry | RSSI at discovery | `BluetoothAdapter.startDiscovery`, `EXTRA_RSSI` | BLUETOOTH_SCAN | ~12 s inquiry cycles | No | all | N |
| B3 | Connected-device RSSI | RSSI of a GATT link | `BluetoothGatt.readRemoteRssi` | BLUETOOTH_CONNECT | ~1–10 Hz | No | all | N |
| B4 | BLE Channel Sounding | distance m (±0.5 m at 90% at 1 m spec) | `RangingManager` (`BLE_CS`) | RANGING | 100 ms–5 s intervals | No | 16 QPR2+ on Pixel 9/10 class | N (positioning) |
| B5 | BLE RSSI ranging | distance estimate | `RangingManager` (`BLE_RSSI`) | RANGING | same | No | 16+ | X |
| U1 | UWB ranging | distance, AoA azimuth/elevation | `androidx.core.uwb`, `RangingManager` (`UWB`) | UWB_RANGING / RANGING | ~5–10 Hz typical | No | 12+ / 16+; UWB phones only | N (positioning) |
| U2 | UWB DL-TDoA | position from fixed anchors | `RangingManager`, `DEVICE_ROLE_DT_TAG` | FINE_LOCATION (+BACKGROUND) | anchor-set | No | 17+ | X |
| N1 | NFC field detection | 13.56 MHz field on/off, frame type, **vendor gain ≈ field strength** | `HostApduService.processPollingFrames`, observe mode | NFC, HCE service | per polling frame | No | 15+, hardware-dependent | N |
| G1 | GNSS status | C/N0 dB-Hz per SV per carrier freq, baseband C/N0, used-in-fix | `GnssStatus.Callback` | FINE_LOCATION | 1 Hz | No | 7+ (baseband C/N0 30+) | M |
| G2 | GNSS AGC | AGC level dB per constellation/band (more negative = more in-band power/jamming) | `GnssMeasurementsEvent.getGnssAutomaticGainControls()` | FINE_LOCATION | 1 Hz | No | 13+ (older: deprecated `GnssMeasurement.getAutomaticGainControlLevelDb`, 26+) | M |
| G3 | GNSS raw measurements | pseudorange, SNR, multipath indicator, ADR | `GnssMeasurementsEvent` (`GnssMeasurementRequest` full tracking) | FINE_LOCATION | 1 Hz (some 5–10 Hz) | No | 7+ | N |
| G4 | GNSS antenna info | phase-centre offsets per band | `GnssAntennaInfo` | FINE_LOCATION | static | No | 11+ | X |
| S1 | Magnetometer | µT x/y/z (calibrated + uncalibrated with bias) | `Sensor.TYPE_MAGNETIC_FIELD(_UNCALIBRATED)` | none; HIGH_SAMPLING_RATE_SENSORS (normal) for >200 Hz | ≤200 Hz default; hardware max typically 100 Hz, some chips more | No | all (cap 12+) | M |
| S2 | Barometer | hPa → floor changes | `TYPE_PRESSURE` | none | 1–25 Hz | No | all | N |
| S3 | IMU (accel/gyro/step) | dead reckoning; device orientation (antenna pattern) | `TYPE_ROTATION_VECTOR`, `TYPE_STEP_DETECTOR` | ACTIVITY_RECOGNITION for step | ≤200 Hz | No | all | M (for position) |
| S4 | Battery current | µA draw (radio TX spikes) | `BatteryManager.BATTERY_PROPERTY_CURRENT_NOW` | none | fuel-gauge rate, ~1 Hz (vendor) | No | 5+ | X (TX proxy) |
| S5 | Thermal | thermal status/headroom; PA thermistors with root | `PowerManager.getThermalHeadroom`; `/sys/class/thermal` | none / root | 1 Hz | Partly | 10+/11+ | X |
| A1 | Microphone | acoustic spectrum ≤24 kHz (transformer hum, GSM 217 Hz buzz, ultrasonic beacons) | `AudioRecord` with `AudioSource.UNPROCESSED` | RECORD_AUDIO | 48 kHz | No | 7+ | X |
| A2 | USB audio + pickup coil | ELF/VLF magnetic field 20 Hz–20 kHz (relative) | `AudioRecord` on a USB audio device | RECORD_AUDIO | 48–192 kHz | No | 6+ | N (cheap ELF) |
| P1 | ARCore pose | 6-DoF pose, metres, drift ~1% of distance [unverified figure] | ARCore `Frame.getCamera().getPose()` | CAMERA | 30 Hz | No | ARCore devices | M (position) |
| P2 | ARCore Geospatial | lat/lng/heading | `Earth` | CAMERA + FINE_LOCATION, internet | ~5 m indoors only where VPS has coverage | No | — | X |
| H1 | RTL-SDR / HackRF / Airspy | IQ samples → spectrum dBFS (24 MHz–1.7 GHz RTL; 1 MHz–6 GHz HackRF) | USB host via `marto.rtl_tcp_andro` intent `iqsrc://`, or a native libusb port | USB permission | ~2.4 MS/s RTL, 20 MS/s HackRF | No | 9+ | N |
| H2 | tinySA / tinySA Ultra | calibrated-ish dBm spectrum 100 kHz–960 MHz / up to 5.3–6 GHz | USB CDC serial (`scan`, `scanraw`, `data` commands) via usb-serial-for-android | USB permission | sweep ~0.2–2 s | No | all | N |
| H3 | USB/BT EMF meters | RF power density, E-field V/m, ELF mG/µT | GQ EMF-390 USB serial (protocol in user guide) | USB permission | 1 Hz | No | all | N |
| H4 | ESP32 / nRF sniffers | per-frame RSSI + noise floor, CSI, sub-GHz RSSI | serial/BLE link to your firmware (Network Survey "NS Scout" exists) | USB / BT | 10–1000 Hz | No | all | X |

---

## 4. Detailed sections

### 4.1 Wi-Fi

**Scan results (W1, W2)**
- `ScanResult` fields:
  - `BSSID`, `SSID` (`getWifiSsid()` on 33+), `level` (RSSI dBm), `frequency` (MHz)
  - `channelWidth` (20/40/80/160/80+80/320 MHz constants), `centerFreq0/1`
  - `getWifiStandard()` (30+: legacy/11n/11ac/11ax/11ad/11be)
  - `getApMldMacAddress()` and `getAffiliatedMloLinks()` (Wi-Fi 7 MLO, 33+)
  - `getSecurityTypes()` (33+), `is80211mcResponder()` (23+), `is80211azNtbResponder()` (35+)
  - `getInformationElements()` (30+), `timestamp` (µs since boot) [verified, AOSP Wi-Fi API]
- Permissions (target 29+): `ACCESS_FINE_LOCATION` plus `CHANGE_WIFI_STATE` for `startScan()`; `ACCESS_FINE_LOCATION` plus `ACCESS_WIFI_STATE` for `getScanResults()`; Location services must be on. `NEARBY_WIFI_DEVICES` (API 33) does **not** replace location for scan results. [verified]
- Throttling [verified]:
  - Android 9+: each foreground app gets 4 `startScan()` calls per 2 minutes.
  - All background apps combined get 1 scan per 30 minutes.
  - Android 10+: Developer options → Networking → **Wi-Fi scan throttling** turns it off.
  - `isScanThrottleEnabled()` reports the state.
  - With ADB/Shizuku, `settings put global wifi_scan_throttle_enabled 0` should flip the same setting (WRITE_SECURE_SETTINGS can be granted via `pm grant`; the setting key is from memory [unverified]).
- Passive trick: `SCAN_RESULTS_AVAILABLE_ACTION` fires for **any** full scan by the system or another app (Android 10+). Results never cost your own quota, and the system scans frequently while the Wi-Fi settings screen is open.
- Practical survey rate:
  - Throttle on: one fresh scan every 30 s.
  - Throttle off: one every ~3–5 s, limited by dwell time across 2.4, 5 and 6 GHz; 6 GHz is often passive or reduced-neighbour-report based, so 6 GHz APs may show up late.
  - Tell users to disable throttling and show `isScanThrottleEnabled()` in the UI.
- Caveats:
  - RSSI is quantised to 1 dB and comes from a single beacon or probe response, so expect ±3–5 dB jitter.
  - Results can be stale (cached up to ~30 s); filter on `timestamp`.

**Connected link (W3)**
- `WifiInfo`: `getRssi()`, `getTxLinkSpeedMbps()`, `getRxLinkSpeedMbps()` (29+), `getMaxSupportedTx/RxLinkSpeedMbps()` (30+), `getFrequency()`, `getWifiStandard()`, `getCurrentSecurityType()`, MLO links (33+).
- On 31+, get `WifiInfo` through `NetworkCapabilities.getTransportInfo()` in a `NetworkCallback` registered with `FLAG_INCLUDE_LOCATION_INFO`. Without it, BSSID and SSID are redacted.
- This maps to the Mac's `wifi_link` kind. There is **no public noise-floor or TX-power** getter (macOS has `noise_dbm` and `tx_power_raw`; Android does not).

**AP transmit power from information elements (W4), the strongest non-obvious trick**
- `ScanResult.getInformationElements()` returns `InformationElement(id, idExt, bytes)` for each beacon or probe-response IE. Parse these:
  - **TPC Report (ID 35)**: TX power (dBm, signed) and link margin. Sent by 802.11h/k-enabled APs, common on enterprise and many 5 GHz APs.
  - **Power Constraint (32)** combined with **Country (7)** sub-band max TX power. This gives a regulatory ceiling, not the actual value.
  - **Transmit Power Envelope (ID 195)**, required on 6 GHz. Gives maximum EIRP or PSD.
  - Vendor IEs, for example the Cisco Aironet CCX IE that carries AP TX power [unverified for current Cisco firmware].
- Mapping use: path loss = P_tx(AP) − RSSI. This separates "near a weak AP" from "far from a strong AP", and supports a log-distance model to localise APs on the floor plan.

**Channel occupancy (W5, W9, W10, W11)**
- Public: `getChannelData()` returns Bundles with `CHANNEL_DATA_KEY_FREQUENCY_MHZ` and `CHANNEL_DATA_KEY_NUM_AP`, requiring `NEARBY_WIFI_DEVICES` [verified in `framework/api/current.txt`; introduced around API 34, unverified].
- @SystemApi `WifiUsabilityStatsEntry` [verified in `system-current.txt`]:
  - `getTotalCcaBusyFreqTimeMillis()` and the per-link variant.
  - `getChannelUtilizationRatio()` (0–255).
  - `getTimeSliceDutyCycleInPercent()`.
  - `getRadioStats()`, `getContentionTimeStats()`, `getRateStats()`, `getTotalBeaconRx()`, `getRssi()`.
- Registering `addOnWifiUsabilityStatsListener` needs `WIFI_UPDATE_USABILITY_STATS_SCORE`, which the AOSP **shell UID holds**. So a Shizuku binder call works without root. It only reports while connected, and only for the connected channel.
- `dumpsys wifi` (DUMP permission is `signature|privileged|development`, so `adb shell pm grant <pkg> android.permission.DUMP` works) prints link-layer stats, including per-channel radio-on and CCA-busy times from the last scan, on most Qualcomm and Broadcom builds [output format unverified, varies by vendor].
- Root: `iw dev wlan0 survey dump` gives noise floor and channel active/busy/rx/tx time where the driver implements `NL80211_CMD_GET_SURVEY`. Many Qualcomm qcacld builds report a constant noise value [unverified]. Android ships no `iw` binary, so you must bundle a static one (libnl is LGPL-2.1). `/proc/net/wireless` gives link/level/noise on some drivers, but `/proc/net` is closed to apps targeting API 29+, so it needs root.

**Wi-Fi RTT (W7), positioning**
- `WifiRttManager.startRanging(RangingRequest, executor, callback)`. `RangingResult` gives:
  - `getDistanceMm()` and `getDistanceStdDevMm()`
  - `getRssi()` and `getRangingTimestampMillis()`
  - attempted/successful measurement counts
  - for 11az: `getMin/MaxTimeBetweenNtbMeasurementsMicros()`, LTF repetitions, and the number of spatial streams [verified]
- Accuracy: Google quotes **1–2 m** with three or more APs and multilateration. On Android 10+, APs that publish LCI/LCR return a `ResponderLocation` with their lat/lng/alt. [verified]
- Requirements: hardware FTM initiator (`FEATURE_WIFI_RTT`), and an **FTM responder AP**. Google's list includes Nest Wifi Pro, Google Wifi, Nest Wifi, Aruba AP-5xx/6xx/7xx and Cisco 9130/9136/9164/9166; Cisco CW917x and Aruba 73x/75x support 11az. Most consumer routers do not respond. Also needed: foreground app or foreground service, location on, `NEARBY_WIFI_DEVICES` (33+). Unlimited in foreground, throttled in background. [verified]
- Phones: Pixel 2 onward, many Samsung S/A models, Xiaomi; 11az NTB on Android 15+ devices that set `CHARACTERISTICS_KEY_BOOLEAN_NTB_INITIATOR`. [verified list, partial]
- Verdict: excellent if the venue has Google/Nest or enterprise Aruba/Cisco APs, useless in most homes. Detect `is80211mcResponder()` at runtime and enable it opportunistically. RTT also gives a second RSSI per AP at ranging rate (several Hz), **much faster than scans**: a loophole that yields high-rate RSSI for RTT-capable APs.

**Wi-Fi Aware (W8)**: phone-to-phone NAN discovery plus RTT. Useful only if you place a second phone as a beacon. Under Android 16+ it is wrapped by `RangingManager` (`WIFI_NAN_RTT`). Android 17 adds **Wi-Fi Proximity Detection** (`android.ranging.wifi.pd`) [verified that it exists; details unverified].

**Monitor mode (W12)**
- Nexmon's support table shows **monitor mode and radiotap** only for old phones: Nexus 5/6/6P, Galaxy S2/S4/S7/S10/S20 (S10/S20 need SELinux disabled), Huawei P9, Xperia Z5 Compact.
- Pixel 7/7 Pro (bcm4389c1), Pixel 8 (bcm4398d0), Pixel 9 (bcm4390b1) and Galaxy S22+ only list **flash patching and ucode compression**, i.e. framework support with **no monitor mode**. [verified, Nexmon README]
- Qualcomm and MediaTek phone Wi-Fi has no maintained public monitor mode.
- Verdict: not viable on modern phones. Use an external ESP32 (H4) or a USB Wi-Fi adapter with an Android monitor driver (Kali NetHunter kernels) instead.

### 4.2 Cellular (downlink)

**APIs**
- `TelephonyManager.requestCellInfoUpdate(executor, CellInfoCallback)` (29+) forces a modem query. `getAllCellInfo()` returns the **cached** list for apps targeting 29+ and never triggers a refresh. [verified]
- Rate limit, from AOSP `DeviceStateMonitor.computeCellInfoMinInterval()` [verified]:
  - **2,000 ms** if the screen is on and Wi-Fi is not connected, or the screen is on and the phone is charging.
  - **10,000 ms** otherwise.
  - Requests inside the interval get the cached result.
- **Design implication:** keep the screen on during a survey, and either stay off Wi-Fi association (scanning still works) or keep the phone on a power bank.
- `CellInfoLte` / `CellSignalStrengthLte` [verified]:

  | Field | API | Range / note |
  |---|---|---|
  | `getRsrp` | 26 | −140…−43 dBm |
  | `getRsrq` | 26 | |
  | `getRssi` | 29 | −113…−51 dBm |
  | `getRssnr` | 26 | −20…+30 dB |
  | `getCqi` | 26 | 0–15 |
  | `getCqiTableIndex` | 31 | |
  | `getTimingAdvance` | 17 | 0–1282, only with an active RRC connection |

  `CellIdentityLte` gives `getEarfcn()`, `getBands()` (30+), `getBandwidth()` (kHz), PCI, TAC and CI.
- `CellSignalStrengthNr` [verified]:

  | Field | API | Range / note |
  |---|---|---|
  | `getSsRsrp` | 29 | −156…−31 dBm |
  | `getSsRsrq` | 29 | −43…20 dB |
  | `getSsSinr` | 29 | −23…40 dB |
  | `getCsiRsrp` | 29 | |
  | `getCsiRsrq` | 29 | |
  | `getCsiSinr` | 29 | |
  | `getCsiCqiReport()` | 31 | list per subband |
  | `getCsiCqiTableIndex` | 31 | |
  | `getTimingAdvanceMicros()` | 34 | **actually a raw T_A index 0–3846, not µs**, despite the name |

  `CellIdentityNr` gives `getNrarfcn()`, `getBands()`, PCI and NCI.
- GSM: `getRssi()` (30+), `getBitErrorRate()`, `getTimingAdvance()`. WCDMA: RSCP through `getDbm()`, `getEcNo()` (30+).
- Neighbour cells appear as `CellInfo` entries with `isRegistered()==false`. They usually carry PCI, EARFCN and RSRP/RSRQ only, without global cell IDs.
- Frequency: convert EARFCN/NR-ARFCN to MHz with the 3GPP formulas. LTE: F_DL = F_DL_low + 0.1 (N_DL − N_Offs-DL) per band, TS 36.101 table 5.7.3-1. NR: F = F_REF-Offs + ΔF_Global (N − N_REF-Offs), TS 38.104 §5.4.2.1. NetMonster Core has tested converters (Apache-2.0).
- `TelephonyCallback` listeners (31+):
  - `SignalStrengthsListener`: no permission.
  - `CellInfoListener`: FINE_LOCATION.
  - `ServiceStateListener`, `DisplayInfoListener`: READ_PHONE_STATE. `TelephonyDisplayInfo` shows the 5G NSA "5G icon" override; `ServiceState.getCellBandwidths()`.
  - `DataActivityListener`: uplink/downlink activity.
  - `PhysicalChannelConfigListener`: **READ_PRECISE_PHONE_STATE (privileged)** [verified]. Gives per-carrier band, DL/UL frequency in kHz, bandwidth, PCI and PRIMARY/SECONDARY status, i.e. the true carrier-aggregation picture. Reachable with Shizuku.
- Signal-strength reporting criteria: since Android 11 the modem reports serving signal strength based on thresholds and hysteresis, so small changes are not delivered. `setSignalStrengthUpdateRequest` (31+) can tighten this, but needs `MODIFY_PHONE_STATE` or carrier privileges [verified]. Idle/screen-off reporting is limited to system callers. For mapping, rely on `requestCellInfoUpdate` polling instead.
- Dual SIM: `SubscriptionManager.getActiveSubscriptionInfoList()` (READ_PHONE_STATE), then `telephonyManager.createForSubscriptionId(subId)` for each. `getAllCellInfo` returns cells for all modems on some devices; tag each with `subId` / `slotIndex`.
- `*#*#4636#*#*` (Phone info) shows the same data as the public API plus a "Run ping" test. It has no TX power and nothing an app can't already read.

### 4.3 Cellular uplink TX power (the hard one)

**Bottom line**
| Path | Gives | Root? | Status |
|---|---|---|---|
| Public SDK | **Nothing** | — | No public getter for UE TX power, power headroom (PHR) or P_CMAX on any version up to 17. [verified by grepping the API files] |
| `ModemActivityInfo` via `requestModemActivityInfo()` | Cumulative **TX time in 5 power bins** (`getTransmitDurationMillisAtPowerLevel(0..4)`), plus RX, idle and sleep time | No root; needs `MODIFY_PHONE_STATE` → **Shizuku** (shell has it) or system app | @SystemApi [verified]. Poll every 1–5 s and diff to get "% of time in each bin". Bin edges commonly <0, 0–8, 8–15, 15–20, >20 dBm [unverified per vendor]. Some modems report zeros. |
| `BatteryStatsManager` / `dumpsys batterystats` | Same histogram, aggregated | BATTERY_STATS (`pm grant`-able) | Works over ADB |
| Qualcomm diag `/dev/diag` | **Exact PUSCH and PUCCH TX power (dBm) per subframe**, TPC accumulation, P0/α, serving-cell RSRP/RSRQ, SRS/PRACH | Root, Qualcomm | MobileInsight log codes [verified in source]: `LTE_PHY_PUSCH_Tx_Report` = 0xB139 (field "PUSCH Tx Power (dBm)"), `LTE_PHY_PUCCH_Tx_Report` = 0xB13C, `LTE_PHY_PUSCH_Power_Control` = 0xB16E, `LTE_PHY_PUCCH_Power_Control` = 0xB16F. NR5G uplink power logs (0xB8xx range) exist in Qualcomm tools but are not in MobileInsight's open parser [unverified]. |
| Tools on that path | MobileInsight (Apache-2.0, last release 6.0 in 2022, rooted Qualcomm/MediaTek), QCSuper (GPL-3.0, `--adb` on rooted phones, active 2026), Network Survey+ (Apache-2.0, release 0.6.0 Oct 2026, uses MobileInsight's Diag Revealer, logs to pcap/MQTT), SCAT (GPL-2.0, Qualcomm and Samsung via **USB diag from a PC**, not on-device) | Root | — |
| Network Signal Guru (Qtrun, closed, paid) | Widely reported to show UL TX power on rooted Qualcomm and MediaTek phones; Exynos needs a Samsung token | Root | [unverified for TX power; root and chipset requirements verified from release notes] |
| Samsung `*#0011#` ServiceMode, MediaTek EngineerMode | Some models show a TX power line (2G `Tx_Pwr_Lvl` confirmed; LTE line varies) | No | Manual only. An AccessibilityService could scrape the ServiceMode text: fragile and against Play policy [untested] |
| QXDM / QCAT (Qualcomm), PC + USB diag | Everything | Diag port enabled (often root or a `setprop`) | Commercial licence |

**Estimating TX power without root (an "uplink exposure index")**
LTE PUSCH open-loop power control (TS 36.213 §5.1.1.1):

`P_PUSCH = min( P_CMAX (≈23 dBm), 10·log10(M_RB) + P0_PUSCH + α·PL + Δ_TF + f(i) )`, where `PL = referenceSignalPower − RSRP_filtered`.

- `referenceSignalPower` (SIB2, typically +10…+20 dBm per RE), `P0_nominal` (typically −80…−106 dBm) and α (0.7–1.0) are broadcast but **not exposed** without diag. Use typical values with a ±8–10 dB error budget.
- Heuristic anchors: RSRP > −85 dBm puts the phone usually well below 10 dBm. RSRP < −115 dBm puts it at or near P_CMAX (23 dBm; HPUE band 41/n41 up to 26 dBm).
- **Is it transmitting at all?** Use three public signals:
  1. Timing advance ≠ `UNAVAILABLE` means RRC-connected.
  2. `DataActivityListener` reports OUT/INOUT.
  3. Δ`TrafficStats.getMobileTxBytes()` per second gives a duty-cycle proxy. VoLTE calls (`CallStateListener` / `getCallStateForSubscription`) mean continuous uplink.
- Index = estimated P_tx (dBm) × uplink duty proxy. With Shizuku, calibrate the estimate against the `ModemActivityInfo` bin histogram.
- Timing advance gives distance to the cell. LTE: 1 TA step = 16·Ts ≈ 0.521 µs round trip ≈ **78 m**. NR: the step scales as 78 m / 2^μ (μ = numerology). Distance correlates with path loss but is a weaker predictor than RSRP.
- `BatteryManager.BATTERY_PROPERTY_CURRENT_NOW` shows TX bursts as current spikes (hundreds of mA at high TX power). Update rate and sign convention vary by vendor. It is a fun confirmation channel, not a measurement.

### 4.4 Bluetooth

- **BLE scan (B1)**: `BluetoothLeScanner.startScan(filters, ScanSettings, callback)`.
  - `ScanResult`: `getRssi()`, `getTxPower()` (26+, extended advertising; `TX_POWER_NOT_PRESENT` otherwise), `getPrimaryPhy/SecondaryPhy`, `getAdvertisingSid`, `getPeriodicAdvertisingInterval`, `isConnectable`.
  - `ScanRecord.getTxPowerLevel()` gives the legacy AD type 0x0A. iBeacon and Eddystone frames carry a "measured power at 1 m", useful for path-loss maps.
  - The advertising channel (37/38/39) is **not** exposed.
- Permissions: Android 12+ needs `BLUETOOTH_SCAN`. Add `android:usesPermissionFlags="neverForLocation"` only if you never derive location; this app does derive location, so also request `ACCESS_FINE_LOCATION`. AOSP keeps a location deny-list that filters some beacon payloads from apps declaring neverForLocation [verified constant in `AdapterService`].
- Throttling [verified, AOSP `AdapterService`/`AppScanStats`]:
  - `DEFAULT_SCAN_QUOTA_COUNT = 5` per `DEFAULT_SCAN_QUOTA_WINDOW_MILLIS = 30 s`. Exceeding it silently fails or downgrades the scan.
  - `DEFAULT_SCAN_TIMEOUT_MILLIS = 10 min`: long scans are downgraded (to opportunistic) after 10 minutes.
  - These are DeviceConfig-tunable.
  - Unfiltered scans stop when the screen is off (Android 8.1+); use a non-empty `ScanFilter` in background.
  - **Pattern:** one long-running `SCAN_MODE_LOW_LATENCY` scan with `CALLBACK_TYPE_ALL_MATCHES`, `reportDelay=0`, legacy plus extended (`setLegacy(false)`), restarted no more than every 9 minutes.
- Rate: low-latency mode yields roughly 1–10 RSSI samples per second per advertiser, depending on its interval. BLE MAC randomisation means devices change IDs every ~15 min; group by payload where possible.
- **Classic (B2)**: `startDiscovery()` runs an ~12 s inquiry plus name resolution. `ACTION_FOUND` carries `EXTRA_RSSI` (short). It disrupts BLE and Wi-Fi coexistence; run it rarely, for example once a minute. Bonded and connected devices: `BluetoothGatt.readRemoteRssi()` (BLE). Classic connected RSSI is hidden on Android, unlike macOS `rawRSSI`.
- **Channel Sounding (B4)**:
  - Android 16 exposes BLE Channel Sounding through `RangingManager` (`BLE_CS`). It works **out of the box on Pixel 9 and Pixel 10 after the Android 16 QPR2 update**; Nordic demonstrates it with the nRF Toolbox app and an nRF54L15 reflector. [verified, Nordic blog Dec 2025]
  - Compatibility requirement: ±0.5 m at the 90th percentile at 1 m. [verified, AOSP presence requirements]
  - It needs a CS-capable peer (nRF54L15 / nRF54H20 tag, or another phone) and a foreground app; background ranging is UWB-only.
  - Use: cheap BLE anchors for positioning, not for measuring RF.

### 4.5 UWB and NFC

- **UWB (U1)**:
  - Jetpack `androidx.core.uwb` (Android 12+), or `RangingManager` on 16+ with `android.permission.RANGING`. [verified]
  - Gives distance (~10 cm class) and AoA azimuth/elevation, needs a UWB peer (FiRa tag or phone), and runs about 5–10 Hz.
  - Only UWB phones support it: Pixel Pro/Fold models, Galaxy S Ultra/Plus/Fold, and others.
  - Third-party apps may range in the background **only with UWB**.
  - Android 17 adds **DL-TDoA** (`DEVICE_ROLE_DT_TAG`, `DlTdoaMeasurement`): passive positioning from fixed UWB anchors, like indoor GPS, requiring FINE (+BACKGROUND) location. [verified]
  - UWB tells you nothing about ambient RF; it is a positioning tool.
- **NFC (N1)**:
  - Before Android 15, apps only learn "tag in field" through reader-mode callbacks, or HCE `onDeactivated`.
  - **Android 15 (API 35) observe mode:** a `HostApduService` registers polling-loop filters (`CardEmulation.registerPollingLoopFilterForService`, `setObserveModeEnabled`) and receives `PollingFrame`s:
    - `getType()`: ON/OFF/A/B/F/UNKNOWN
    - `getTimestamp()`: µs
    - `getData()`
    - `getVendorSpecificGain()`: "the gain representing the field strength of the NFC field", or −1 if not available [verified]
  - Range is a few centimetres, so this maps NFC readers when you sweep the phone over them.
  - Units are vendor-specific; normalise per device.
  - Support is hardware-gated: check `NfcAdapter.isObserveModeSupported()`.

### 4.6 GNSS

- `GnssStatus.Callback` (G1): per satellite, `getCn0DbHz`, `getBasebandCn0DbHz` (30+), `getCarrierFrequencyHz` (26+, distinguishes L1 1575.42 / L5 1176.45 / B1I / E5a, etc.), constellation, SVID, elevation, azimuth and `usedInFix`. 1 Hz while location updates run. FINE_LOCATION.
- **AGC (G2)** [verified]: `GnssAutomaticGainControl` (API 33) gives `getLevelDb()`, `getCarrierFrequencyHz()` and `getConstellationType()`, delivered in `GnssMeasurementsEvent.getGnssAutomaticGainControls()`.
  - Docs: "higher gain (and/or lower input power) shall be output as a positive number. Hence in cases of strong jamming, in the band of this signal, this value will go more negative."
  - Absolute values are hardware-specific. **Map the change relative to an open-sky baseline per device.**
  - Before 33, the deprecated per-measurement `GnssMeasurement.getAutomaticGainControlLevelDb()` (26+).
  - This is the only built-in sensor that responds to **non-decodable** RF power, here in the GNSS bands. Indoors, nearby 1.2–1.6 GHz emitters (L-band, some radar harmonics, faulty LNAs, USB 3.0 noise near 1.5 GHz) can show up.
- Raw measurements (G3): `registerGnssMeasurementsCallback(GnssMeasurementRequest.Builder().setFullTracking(true)…)` (31+; `setIntervalMillis` 33+). Developer option "Force full GNSS measurements". `getSnrInDb()` (optional), `getMultipathIndicator()`. Gives a C/N0 time series per signal even when the chip doesn't use the satellite.
- `GnssAntennaInfo` (30/31+): per-band phase-centre offsets. Not useful for EMF.
- Indoors, GNSS C/N0 mainly measures building attenuation; AGC is the EMF-relevant number.

### 4.7 Magnetometer and other sensors

- `TYPE_MAGNETIC_FIELD` (calibrated, hard-iron removed, µT) and `TYPE_MAGNETIC_FIELD_UNCALIBRATED` (raw values plus the bias estimate: 6 values).
- Rate limits [verified]: apps targeting Android 12+ are capped at **200 Hz** with `registerListener` and `RATE_NORMAL` (~50 Hz) with `SensorDirectChannel`, unless they declare `HIGH_SAMPLING_RATE_SENSORS`. That is a **normal** permission, so no prompt. If the user disables the microphone privacy toggle, sensors are rate-limited regardless.
- Hardware reality: check `Sensor.getMinDelay()`.
  - Common phone magnetometers (AKM AK09918/AK0991x, ST LIS2MDL, Bosch BMM150) run at **≤100 Hz** ODR.
  - Some MEMSIC parts (MMC56x3) can reach far higher in continuous mode [unverified on any shipping phone's HAL].
  - Typical noise: 0.1–0.5 µT RMS. Resolution ~0.15 µT.
- **50/60 Hz mains:**
  - At ≤100 Hz sampling, 50 Hz sits at or above Nyquist. It aliases (for example 60 Hz sampled at 100 Hz appears at 40 Hz), and on-chip averaging filters attenuate it.
  - Workable approach: sample uncalibrated at max rate, high-pass to remove DC and motion, compute the RMS of the AC residual and an FFT; look for the aliased line at |f_mains − k·f_s|.
  - Detects strong fields near panels, transformers, induction hobs and motors (≳0.5–1 µT AC). Building-biology guideline levels (0.02–0.2 µT) are **below** phone noise.
  - Label it "AC magnetic activity (relative)", never µT RMS.
- DC field mapping, however, is solid: steel and rebar anomalies and DC currents, and it doubles as a positioning fingerprint (IndoorAtlas-style magnetic positioning).
- Barometer: ±10 cm relative altitude over short periods; floor detection.
- Rotation vector: logs phone orientation with each reading. RSSI varies 5–10 dB with orientation and hand position, so storing orientation enables later filtering.
- Proximity and light sensors: not useful. **Hall-effect cover sensors are not exposed** to apps.

### 4.8 Microphone and camera

- Real:
  - **GSM/2G TDMA buzz (217 Hz and harmonics)** couples into audio circuits. It appears in your own phone's recording during 2G calls or in nearby speakers, but 2G is mostly switched off; LTE/NR DRX buzz is weaker and less regular.
  - **Transformer and ballast hum** is acoustic magnetostriction at 100/120 Hz and harmonics: a good proxy for nearby mains transformers.
  - **Ultrasonic beacons** (18–22 kHz) from retail/TV tracking.
  - Use `AudioRecord` with `MediaRecorder.AudioSource.UNPROCESSED` (24+; check `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`) at 48 kHz to avoid the high-pass and noise suppression.
- **USB audio + inductive pickup coil (A2)**: a telephone pickup coil, or a home-wound coil on a ferrite rod, plugged into a USB-C audio dongle or the 3.5 mm mic input makes a genuine **ELF/VLF magnetic field probe** (20 Hz–20 kHz, relative dB, and calibratable against a known coil current). Cost under $15, and it resolves 50/60 Hz plus harmonics properly. Recommended as an optional accessory.
- Analogue outputs of pro meters: several meters (for example Gigahertz Solutions models) have an AC/DC analogue output jack that can feed the same USB audio input [model specifics unverified].
- Camera: no reliable RF or EMF signal on modern CMOS sensors. The only use is ARCore pose. **Not real; skip.**

### 4.9 External hardware

| Device | Band | Android integration | Licence / notes |
|---|---|---|---|
| RTL-SDR (R820T/R828D, V4) | ~24 MHz–1.766 GHz, 2.4 MS/s, 8-bit | **SDR driver** `marto.rtl_tcp_andro` (F-Droid, GPL-2.0+, active 2026): launch intent `iqsrc://-a 127.0.0.1 -p 1234 -f <Hz> -s <rate>`, then read rtl_tcp IQ over TCP. No root. Extra commands also drive HackRF and SDRplay. [verified] Alternatively, port librtlsdr with libusb on the `UsbManager` file descriptor. | Your app does FFT → dBFS per bin. Add per-dongle calibration to get dBm. |
| HackRF One | 1 MHz–6 GHz, 20 MS/s | RF Analyzer's hackrf_android library (GPL), or the SDR driver | Covers 2.4/5 GHz Wi-Fi, LTE/NR FR1 and DECT. |
| Airspy R2/Mini/HF+, HydraSDR | VHF–1.8 GHz; HF | **RF Analyzer** (demantz, GPL-2.0+, v2.2.1 April 2026, Android 9+) supports HackRF, RTL-SDR, Airspy, Airspy HF+ and HydraSDR [verified] | GPL: reuse code only if your app is GPL, or use RF Analyzer as a separate app. |
| tinySA / tinySA Ultra | 100 kHz–350/960 MHz (basic); Ultra to 5.3 GHz (6 GHz on ZS-407) | USB CDC serial. Shell commands such as `scan <start> <stop> <points> <outmask>`, `scanraw`, `data`, `frequencies`, `sweep`, `rbw` (see the tinySA manual "USB Interface Protocol", TinySA_Python, nanovna-tools). Android: **usb-serial-for-android** (MIT). | Gives real dBm with ~±2 dB accuracy: the best low-cost true spectrum add-on. |
| RF Explorer | various, up to 6 GHz | USB serial, publicly documented protocol | [Android app availability unverified] |
| GQ EMF-390 (and 360V2/380V2) | RF 10 MHz–10 GHz power density, E-field V/m, ELF mG | USB serial; the user guide documents the "GQ EMF Communication Protocol" and serial settings (p. 32) and 1 s data logging [verified, TOC only]. The GQ-RFC1801 file is the **Geiger counter** protocol, not the EMF one. | Command set needs testing from the user guide [unverified]. |
| ESP32 family (C5 dual-band, C6, S3) | 2.4 (C5: +5 GHz) Wi-Fi, BLE | Promiscuous mode gives per-frame `rx_ctrl.rssi` and `noise_floor`; esp-csi (Apache-2.0) gives CSI. Stream over USB serial or BLE. **Network Survey supports an ESP32 "NS Scout"** for Wi-Fi client and raw-frame records. [verified] | Cheap monitor-mode substitute. |
| nRF52840 dongle / nRF54L15 | BLE (CS reflector) | nRF Sniffer; nRF Toolbox CS demo | Positioning anchors. |
| CC1101 / SX127x modules | 300–928 MHz | via ESP32 | Sub-GHz ISM (433/868/915) RSSI. |

USB host: `UsbManager` plus a device filter in `res/xml/device_filter.xml`, a `USB_DEVICE_ATTACHED` intent, and runtime `requestPermission`. Long sessions need foreground-service type `connectedDevice`.

### 4.10 Root, ADB and privileged paths

| Mechanism | What it unlocks | Cost |
|---|---|---|
| **`adb shell pm grant`** (development-protection permissions) [verified levels] | `DUMP` (dumpsys from the app), `READ_LOGS` (logcat `-b radio` RIL traces), `BATTERY_STATS` (modem TX histogram via BatteryStats), `WRITE_SECURE_SETTINGS` (disable Wi-Fi scan throttle), `PACKAGE_USAGE_STATS` | One-time USB/ADB step; survives reboot. **Cannot** grant `READ_PRECISE_PHONE_STATE` or `LOCATION_HARDWARE` (signature/privileged). |
| **Shizuku** (Apache-2.0; Shizuku-API MIT) | Runs binder calls as the **shell UID**: `MODIFY_PHONE_STATE`, `READ_PRECISE_PHONE_STATE`, `READ_PRIVILEGED_PHONE_STATE`, `NETWORK_SETTINGS`, `LOCATION_HARDWARE`, `WIFI_UPDATE_USABILITY_STATS_SCORE`, `UWB_PRIVILEGED`, `RANGING` [verified in the Shell manifest]. So: PhysicalChannelConfig, `requestModemActivityInfo`, usability stats (CCA busy), `WifiScanner` system API (`getCachedScanData`, needs FINE + LOCATION_HARDWARE), `setScreenOnScanSchedule` (NETWORK_SETTINGS) | Needs wireless debugging pairing after each reboot (Android 11+), or root via Sui. Hidden/System APIs need HiddenApiBypass and may break on each Android release. Main Shizuku repo last pushed June 2025; Shizuku-API active Nov 2026. Treat as an "advanced mode" plugin. |
| **Root (Magisk)** | `/dev/diag` (Qualcomm TX power, PHY logs), `iw` survey, `/proc/net/wireless`, `/sys/class/thermal/*` (modem PA thermistors such as `pa_therm`), vendor sysfs (`/sys/kernel/debug/...` wlan stats), Nexmon on supported Broadcom | Breaks Play Integrity/banking apps; voids warranty. Research phones only. |
| Qualcomm diag | See 4.3; QCSuper `--adb`, MobileInsight, Network Survey+ | Snapdragon only; **best target for a research phone**. |
| Samsung Shannon (Exynos, Pixel 6–10) | SCAT parses Samsung SDM logs over USB from a PC; Network Survey+ Shannon support is "experimental, unreliable" | Weak on-device story. |
| MediaTek | NSG (root); vendor ELT logger | Closed tooling. |

### 4.11 Indoor positioning for tagging readings

| Method | Accuracy | Infra needed | Verdict |
|---|---|---|---|
| **Manual floor-plan tap** (what the Mac does: grid cell `pos:{x,y}`) | the cell size | none | **M**: always available, the ground truth and fallback. |
| **ARCore motion tracking** (pose in metres, 30 Hz) | sub-metre over a room; drifts over long walks, corrected by loop closure | camera must see texture; app in foreground | **M**: best general solution. Anchor to the floor plan with two taps (origin and an axis point). Use Cloud Anchors/persistence to re-localise across sessions. |
| ARCore Geospatial / VPS | ~5 m indoors **only where VPS coverage exists**; coarse location not allowed | Google Street View coverage | X: mostly outdoor. |
| PDR (step detector + rotation vector + barometer) | 2–5% of distance travelled | none | N: fallback when the camera is covered or the phone is pocketed. |
| Wi-Fi RTT multilateration | 1–2 m | ≥3 FTM APs (Nest/Google Wifi, Aruba, Cisco) | N: opportunistic. |
| UWB (two-way ranging or DL-TDoA on 17+) | 10–30 cm | UWB anchors / FiRa tags | X: research-grade. |
| BLE Channel Sounding | ~0.5 m | CS reflectors (nRF54L15) | X. |
| Magnetic or Wi-Fi fingerprinting | 1–3 m | a survey pass (this app produces exactly that) | N: later, "where am I" from your own maps. |

Recommendation: ARCore pose as the primary source, snapped to the user's floor-plan grid, with manual tap correction (a tap resets drift by adding a constraint). PDR runs when ARCore loses tracking. Store both the raw metric pose and the grid cell.

### 4.12 Existing apps and libraries

| Project | What to reuse | Licence [verified via GitHub API unless noted] | Activity |
|---|---|---|---|
| **Network Survey** (christianrowlands) | Cellular/Wi-Fi/BT/GNSS collectors, protobuf schema (network-survey-messaging), gRPC and MQTT streaming, CSV logging, ESP32 NS Scout | Apache-2.0 | pushed Dec 2026 |
| Network Survey+ (rooted) | QCDM pipeline (Diag Revealer from MobileInsight), pcap/MQTT | Apache-2.0 | release 0.6.0, Oct 2026 |
| **NetMonster Core** (mroczis) | Cell-info normalisation, ARFCN→band/frequency, vendor quirks, NR NSA detection | Apache-2.0 | Nov 2026 |
| Tower Collector | cell logging and export | MPL-2.0 | Oct 2026 |
| WiGLE WiFi Wardriving | Wi-Fi/BT/cell scanning loops, KML/CSV export | BSD-3-Clause | Dec 2026 |
| **WiFiAnalyzer** (VREM) | channel graphs, scan scheduling, vendor OUI DB | GPL-3.0 (copyleft: study it, don't copy into a non-GPL app) | Nov 2026 |
| **GPSTest** (barbeau) | GnssStatus/measurement UI, per-signal C/N0 | Apache-2.0 | Nov 2026 |
| **GNSSLogger** (google/gps-measurement-tools) | raw measurement logging format, including AGC | Apache-2.0 | Dec 2026 |
| MobileInsight (core and mobile) | Qualcomm/MTK diag parsers including TX-power log codes | core Apache-2.0; mobile repo NOASSERTION | last release 2022 |
| QCSuper | Qualcomm diag → pcap over ADB | GPL-3.0 | Oct 2026 |
| SCAT | Qualcomm/Samsung diag → GSMTAP (PC side) | GPL-2.0 | Oct 2026 |
| RF Analyzer | SDR spectrum on Android | GPL-2.0(+) | Nov 2026 |
| SDR driver (rtl_tcp_andro) | RTL-SDR/HackRF USB driver via intent | GPL-2.0 | Nov 2026 |
| usb-serial-for-android | tinySA / EMF-390 / ESP32 serial | MIT | Nov 2026 |
| Shizuku / Shizuku-API | privileged binder calls | Apache-2.0 / MIT | 2025 / Nov 2026 |
| Nexmon | Broadcom firmware patching | GPL-3.0 | Nov 2026 |
| esp-csi | ESP32 CSI | Apache-2.0 | 2026 |
| SignalCheck Pro, Cellular-Z, Network Signal Guru, CellMapper, LTE Discovery | UX reference only | proprietary | — |

---

## 5. What is NOT possible without root (or ADB/Shizuku)

| Not possible on a stock phone | Workaround |
|---|---|
| Your own phone's live uplink TX power in dBm | Root + Qualcomm diag. Shizuku gives a 5-bin TX-time histogram. Otherwise, model estimation (4.3). |
| Power headroom, P_CMAX, P0/α, SIB2 `referenceSignalPower` | Root diag. |
| Carrier-aggregation per-carrier config (PhysicalChannelConfig) | Shizuku. |
| Wi-Fi noise floor, channel busy/CCA, per-channel utilisation | Shizuku for usability stats (connected channel only); root for `iw` survey. |
| Wi-Fi scans faster than 4 per 2 min | The user disables throttling in Developer options, or ADB `settings`. |
| Monitor mode / every Wi-Fi frame / CSI | Not on modern phones even with root. Use ESP32 or USB adapters. |
| Classic BT RSSI of connected devices | none (BLE `readRemoteRssi` only). |
| BLE advertising channel, Wi-Fi per-frame RSSI | External sniffer. |
| CellInfo faster than 2 s (or 10 s with Wi-Fi connected and not charging) | none. |
| Any non-decodable RF energy (DECT, ISM, radar, leakage) | GNSS AGC for 1.2–1.6 GHz only; otherwise external SDR or spectrum analyser. |
| Calibrated V/m, mW/m², µT RMS ELF | External meters. |
| Background Wi-Fi RTT, BLE CS, NAN ranging | Foreground or foreground service only; UWB is the background exception. |

---

## 6. Android version notes (15, 16, 17)

- **Android 15 (API 35)**: Wi-Fi RTT 802.11az NTB; NFC observe mode and `PollingFrame` (field gain). Foreground-service changes: `dataSync` and `mediaProcessing` time limits, so use the `location` and `connectedDevice` types for this app.
- **Android 16 (API 36)**: `android.ranging` (`RangingManager`) with a unified `RANGING` permission (UWB, BLE CS, BLE RSSI, Wi-Fi NAN RTT). Local network permission available as opt-in. **16 QPR2 (36.1)**: BLE Channel Sounding live on Pixel 9/10; `RangingData` distance standard deviation; OOB technology filter. 16 QPR3: OOB spec v2.
- **Android 17 (API 37)**:
  - `ACCESS_LOCAL_NETWORK` enforced for apps targeting 37. **Needed to stream to the Mac over Wi-Fi**; it sits in the NEARBY_DEVICES group, so granting BLUETOOTH_SCAN or NEARBY_WIFI_DEVICES means no extra prompt.
  - UWB DL-TDoA; Wi-Fi Proximity Detection ranging; `RangingDataExtras` (Ble/Uwb/WifiRtt specific data); `MotionState` for the peer.
  - Background audio hardening (the microphone path needs a WIU-capable foreground service).
  - Static-final reflection lockdown (affects hidden-API hacks).
  - ECH and Certificate Transparency by default.
  - Carriers can disable 2G by default, so GSM-buzz tricks become even less relevant.
  - Play policy (press reports): apps targeting 37 must justify FINE location from January 27, 2027. This app has a strong case (Wi-Fi/cell scanning needs it).

---

## 7. Recommended app architecture

### 7.1 Modules

```
app/
  survey/        SurveyActivity (ARCore view + floor plan + live heat map), MaxHold panel
  collect/       Collector interface + one impl per source
      WifiScanCollector      (W1, W2, W4)   WifiLinkCollector (W3)
      WifiRttCollector       (W7)           CellCollector     (C1–C4)
      BleCollector (B1)  BtClassicCollector (B2)  GnssCollector (G1, G2)
      MagCollector (S1)  NfcObserveService (N1)   AudioCoilCollector (A2)
      ext/ RtlSdrCollector (H1)  TinySaCollector (H2)  Emf390Collector (H3)
      priv/ ShizukuCollector (C5, C6, W9) [optional plugin]
  pose/          ArCorePoseSource, PdrPoseSource, ManualTapSource -> PoseFusion
  core/          Clock, Reading, ReadingBus (Kotlin SharedFlow), MaxHoldAggregator, Calibration
  store/         Room DB (sessions, readings, poses) + NdjsonWriter (append-only)
  export/        NDJSON / CSV export, share sheet, live stream (WebSocket or UDP to Mac; adb reverse)
  service/       SurveyForegroundService (types: location|connectedDevice[|microphone])
```

### 7.2 Data model

```kotlin
data class Session(id: UUID, startedAt: Double, device: String,   // "android:Pixel 9 Pro"
                   model: String, sdk: Int, socModem: String?, notes: String?, floorPlanId: String?)

data class Reading(
  t: Double,              // Unix epoch seconds, ms precision (matches Mac logs)
  tMono: Long,            // elapsedRealtimeNanos, for ordering and pose interpolation
  kind: String,           // see 7.4
  id: String,             // stable key: BSSID, "lte:<earfcn>:<pci>", BLE address, "gnss:G12:L5"...
  label: String?,         // SSID, operator + band, device name, "GPS L5 AGC"
  freqMhz: Double?,       // centre frequency
  dbm: Double?,           // primary value in dBm (or null if not dBm)
  value: Double?, unit: String?, // for non-dBm primaries (µT, dB-Hz, AGC dB, mm, gain)
  extra: JsonObject,      // everything else (rsrq, sinr, width_mhz, channel, tx_power...)
  pos: Pos?               // filled by PoseFusion at write time
)

data class Pos(x: Double, y: Double, z: Double? = null, floor: Int? = null,
               frame: String = "grid",     // "grid" (Mac-compatible cell units) | "arcore_m"
               acc: Double? = null, cell: GridCell? = null)
```

Max-hold: `MaxHoldAggregator` keeps `max(dbm)` per `(kind,id)` per session, per `(kind,id,gridCell)`, and per `(kind, gridCell)` (the "hottest signal here"). The UI shows a per-cell max heat map and the top-N signals table, as on the Mac.

### 7.3 Sampling loop (event-driven, one clock)

| Collector | Trigger | Target cadence |
|---|---|---|
| Wi-Fi scan | `startScan()` timer **plus** passive broadcast | every 30 s if throttled; every 4 s if `isScanThrottleEnabled()==false` |
| Wi-Fi link | `NetworkCallback.onCapabilitiesChanged` + 1 s poll | 1 Hz |
| Wi-Fi RTT | if ≥1 `is80211mcResponder/azNtb` AP | 2–5 Hz, round-robin up to the per-request AP limit |
| Cell | `requestCellInfoUpdate` timer + `SignalStrengthsListener` events | 2 s (UI hint: "keep screen on; for faster cell updates, unplug from Wi-Fi or charge") |
| Cell activity | `DataActivityListener` + TrafficStats 1 s | 1 Hz → `cell_tx_est` |
| BLE | one continuous low-latency scan, restarted every 9 min | per advertisement; downsample to ≤4/s per device (like the Mac) |
| BT Classic | `startDiscovery()` | once every 60 s (optional) |
| GNSS | location request (1 s) + status + measurements | 1 Hz |
| Magnetometer | uncalibrated at max rate | aggregate to 1 Hz: |B| mean, AC RMS, alias-peak |
| Pose | ARCore frame callback | 30 Hz in memory; written at 5 Hz |
| External | per device | SDR: 1 sweep/s in summarised bins (band max/mean); tinySA: per sweep; EMF-390: 1 Hz |
| Shizuku | timers | ModemActivity 2 s diff; usability stats as delivered |

Every reading is stamped with `tMono`. `PoseFusion.at(tMono)` interpolates the pose, so a Wi-Fi scan result is placed where the phone was at `ScanResult.timestamp`, not where it was when the callback arrived (up to ~4 s later).

### 7.4 Background and lifecycle

- **A survey is a foreground activity** (ARCore needs the camera and a visible activity). Use `FLAG_KEEP_SCREEN_ON`; it also unlocks the 2 s CellInfo interval and continuous sensors.
- `SurveyForegroundService` (types `location|connectedDevice`, plus `microphone` when the coil or mic is used) keeps collectors alive if the user switches apps briefly or locks the screen. Expect Wi-Fi scans to fall to the background quota, cell info to 10 s, unfiltered BLE scans to stop, and no RTT. Hold a partial WakeLock only while recording.
- Start the FGS from the visible activity (Android 12+ background-start limits; Android 14+ requires the FGS type and its runtime permissions to be granted first).
- Permissions:
  - `ACCESS_FINE_LOCATION`, `NEARBY_WIFI_DEVICES`, `BLUETOOTH_SCAN`/`CONNECT`, `READ_PHONE_STATE`
  - `HIGH_SAMPLING_RATE_SENSORS` (normal), `CAMERA`, `ACTIVITY_RECOGNITION`
  - optional `RECORD_AUDIO`, `RANGING`, `UWB_RANGING`, `NFC`
  - `ACCESS_LOCAL_NETWORK` (target 37) for LAN streaming
  - `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE_LOCATION`/`_CONNECTED_DEVICE`/`_MICROPHONE`
  - **not** `ACCESS_BACKGROUND_LOCATION` unless you truly need screen-off surveys

### 7.5 Export format (compatible with the Mac logger)

The Mac writes one JSON object per line, with keys `t` (Unix epoch seconds, float), `device`, `kind`, `id`, `label`, `freq_mhz`, `dbm`, flat extras (`band`, `channel`, `width_mhz`, `noise_dbm`, `tx_rate_mbps`, ...) and `pos:{x,y}` grid cells (see `README.md` and `logs/session-*.ndjson`). Android should:
- Use **flat extras** (not a nested `extra` object), snake_case, units in key names.
- Set `device` to `"android:<model>"` and include `sub`/`slot` for dual SIM.
- Keep `pos` in Mac grid units (`x`, `y`). Add optional `z`, `floor`, `frame`, `acc`, and keep the raw ARCore metres as `pos_m:{x,y,z}`.
- Use `dbm: null` plus `value`/`unit` for non-dBm kinds, so the dashboard can skip or branch on them.

Example lines:
```json
{"t":1796262322.437,"device":"android:Pixel 9","kind":"wifi","id":"02:00:00:aa:01:01","label":"ExampleNet","band":"5 GHz","channel":40,"width_mhz":80,"freq_mhz":5200,"dbm":-41,"standard":"11ax","ap_tx_dbm":17,"path_loss_db":58,"rtt_capable":false,"scan_age_ms":420,"pos":{"x":4,"y":3,"frame":"grid"},"pos_m":{"x":3.92,"y":2.71,"z":1.31}}
{"t":1796262322.900,"device":"android:Pixel 9","kind":"wifi_link","id":"link:connected","label":"ExampleNet","freq_mhz":5200,"dbm":-39,"tx_rate_mbps":1201,"rx_rate_mbps":864,"standard":"11ax","pos":{"x":4,"y":3}}
{"t":1796262323.010,"device":"android:Pixel 9","kind":"cell","id":"lte:1850:211","label":"T-Mobile B3","rat":"LTE","band":3,"earfcn":1850,"pci":211,"registered":true,"freq_mhz":1865.0,"dbm":-97,"rsrq_db":-11,"rssnr_db":8,"rssi_dbm":-67,"cqi":9,"ta":4,"sub":1,"pos":{"x":4,"y":3}}
{"t":1796262323.010,"device":"android:Pixel 9","kind":"cell","id":"nr:521310:388","label":"T-Mobile n41","rat":"NR","band":41,"nrarfcn":521310,"pci":388,"freq_mhz":2606.55,"dbm":-89,"ss_rsrq_db":-11,"ss_sinr_db":14,"csi_rsrp_dbm":null,"ta_index":12,"pos":{"x":4,"y":3}}
{"t":1796262323.500,"device":"android:Pixel 9","kind":"cell_tx_est","id":"ue:uplink","label":"Own uplink (estimated)","freq_mhz":1770.0,"dbm":14.5,"method":"openloop","uncertainty_db":9,"ul_active":true,"tx_bytes_s":18400,"pos":{"x":4,"y":3}}
{"t":1796262324.120,"device":"android:Pixel 9","kind":"ble","id":"5A:11:...","label":"Galaxy Buds","freq_mhz":2426,"dbm":-63,"adv_tx_dbm":-7,"phy":"1M","connectable":true,"pos":{"x":4,"y":3}}
{"t":1796262325.000,"device":"android:Pixel 9","kind":"gnss_agc","id":"agc:GPS:L1","label":"GPS L1 AGC","freq_mhz":1575.42,"dbm":null,"value":1.8,"unit":"dB","baseline_delta_db":-2.1,"pos":{"x":4,"y":3}}
{"t":1796262325.000,"device":"android:Pixel 9","kind":"gnss","id":"G12:L5","label":"GPS 12 L5","freq_mhz":1176.45,"dbm":null,"value":31.5,"unit":"dB-Hz","elev":42,"used":true,"pos":{"x":4,"y":3}}
{"t":1796262325.000,"device":"android:Pixel 9","kind":"mag","id":"mag:0","label":"Magnetometer","dbm":null,"value":48.7,"unit":"uT","ac_rms_ut":0.62,"alias_peak_hz":40.1,"fs_hz":100,"pos":{"x":4,"y":3}}
{"t":1796262326.300,"device":"android:Pixel 9","kind":"nfc_field","id":"nfc:A","label":"NFC reader (type A)","freq_mhz":13.56,"dbm":null,"value":143,"unit":"vendor_gain","pos":{"x":4,"y":3}}
{"t":1796262327.000,"device":"android:Pixel 9","kind":"sdr_band","id":"rtl:2400-2500","label":"2.4 GHz band max","freq_mhz":2437.0,"dbm":-48.3,"span_mhz":100,"rbw_khz":100,"source":"tinysa","pos":{"x":4,"y":3}}
{"t":1796262327.000,"device":"android:Pixel 9","kind":"wifi_rtt","id":"88:3d:..","label":"Nest Wifi","freq_mhz":5180,"dbm":-52,"value":3.41,"unit":"m","stddev_m":0.38,"pos":{"x":4,"y":3}}
```

Proposed new `kind`s: `cell`, `cell_tx_est`, `cell_tx_hist` (Shizuku bins), `wifi_rtt`, `wifi_busy` (CCA), `gnss`, `gnss_agc`, `mag`, `nfc_field`, `sdr_band`, `emf_meter`, `audio_elf`, `uwb`. Plus a `pose` stream, either as separate `kind:"pose"` lines or only inside `pos`.

**Getting data to the Mac:**
1. Share/export the `.ndjson` file; the dashboard's **Open file…** already loads it.
2. Live: run `adb reverse tcp:8765 tcp:8765` and POST or WebSocket lines to the Mac's local server. This needs no LAN permission and works on any network.
3. LAN WebSocket or UDP to the Mac, which needs `ACCESS_LOCAL_NETWORK` on target 37.
4. Optional MQTT, following Network Survey's pattern.

Clock alignment: at connect, do a 5-round ping exchange to estimate the phone→Mac offset and store it in a session header line (`{"kind":"session",...,"clock_offset_s":...}`).

### 7.6 Build order (suggested)

1. Wi-Fi scan, Wi-Fi link, BLE, cell, GNSS status/AGC, magnetometer, manual grid tap, NDJSON writer. Phase 1 already reaches parity with the Mac and adds cellular and GNSS.
2. ARCore pose plus floor-plan alignment; max-hold heat map; IE parsing (AP TX power).
3. Wi-Fi RTT; live stream to the Mac; per-device calibration offsets.
4. External: tinySA (USB serial) first, as the cheapest true spectrum; then RTL-SDR through the SDR driver intent; then EMF-390.
5. Advanced mode: Shizuku (modem TX histogram, PhysicalChannelConfig, CCA busy); NFC observe mode; coil ELF.
6. Research phone (rooted Snapdragon): Qualcomm diag PUSCH TX power, reusing Network Survey+ (Apache-2.0) Diag Revealer plumbing.

---

## 8. Items not verified (test on hardware)

- Exact `getChannelData()` API level, and whether OEMs implement it (returns empty on some).
- `ModemActivityInfo` bin edges and whether the Exynos/Shannon modems in Pixels populate TX bins.
- `WifiUsabilityStatsEntry` update period and availability through Shizuku on Android 16/17 (hidden-API enforcement).
- `wifi_scan_throttle_enabled` global setting key.
- NFC `getVendorSpecificGain()` support and scale on specific phones.
- Magnetometer max ODR on target phones (read `getMinDelay()`); MEMSIC high-ODR claims.
- Network Signal Guru TX-power display; Samsung `*#0011#` LTE TX power line.
- NR uplink TX-power diag log codes and their parsers.
- GQ EMF-390 serial command set (from the user guide p. 32); RF Explorer Android support.
- Pixel 10 modem (pre-launch reporting says Exynos 5400; no teardown checked).
- ARCore drift figure (~1% of distance) is a rule of thumb, not a published spec.

---

## 9. Sources

Official Android documentation
- Wi-Fi scanning overview (permissions, throttling): https://developer.android.com/develop/connectivity/wifi/wifi-scan
- Wi-Fi RTT (802.11mc/az, supported APs and phones): https://developer.android.com/develop/connectivity/wifi/wifi-rtt
- Ranging module (Android 16/17, UWB, BLE CS, DL-TDoA, permissions): https://developer.android.com/develop/connectivity/ranging
- RangingManager reference: https://developer.android.com/reference/android/ranging/RangingManager
- Android 17 behaviour changes (local network permission, etc.): https://developer.android.com/about/versions/17/behavior-changes-17
- Local network permission: https://developer.android.com/privacy-and-security/local-network-permission
- CellSignalStrengthNr: https://developer.android.com/reference/android/telephony/CellSignalStrengthNr
- CellSignalStrengthLte: https://developer.android.com/reference/android/telephony/CellSignalStrengthLte
- CellInfoCallback / requestCellInfoUpdate: https://developer.android.com/reference/android/telephony/TelephonyManager.CellInfoCallback
- SignalStrengthUpdateRequest: https://developer.android.com/reference/android/telephony/SignalStrengthUpdateRequest
- GnssAutomaticGainControl: https://developer.android.com/reference/android/location/GnssAutomaticGainControl
- NFC PollingFrame: https://developer.android.com/reference/android/nfc/cardemulation/PollingFrame
- Sensors overview (rate limiting, HIGH_SAMPLING_RATE_SENSORS): https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview
- ARCore Geospatial VPS availability: https://developers.google.com/ar/develop/java/geospatial/check-vps-availability
- AOSP presence/Channel Sounding requirements: https://source.android.com/docs/core/connect/presence-requirements
- AOSP Wi-Fi RTT: https://source.android.com/docs/core/connect/wifi-rtt

AOSP source (read directly this session)
- Shell UID permissions: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/packages/Shell/AndroidManifest.xml
- Core permission protection levels: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/res/AndroidManifest.xml
- Wi-Fi public API surface: https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/main/framework/api/current.txt
- Wi-Fi system API surface: https://android.googlesource.com/platform/packages/modules/Wifi/+/refs/heads/main/framework/api/system-current.txt
- Framework public/system API: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/api/current.txt and .../system-current.txt
- BLE scan quota/timeout: https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/android/app/src/com/android/bluetooth/btservice/AdapterService.java and .../le_scan/AppScanStats.java
- CellInfo rate policy: https://android.googlesource.com/platform/frameworks/opt/telephony/+/refs/heads/main/src/java/com/android/internal/telephony/DeviceStateMonitor.java and .../ServiceStateTracker.java

Root, diag, TX power
- MobileInsight log codes: https://github.com/mobile-insight/mobileinsight-core (dm_collector_c/consts.h, lte_phy_pusch_tx_report.h); site: http://www.mobileinsight.net/
- QCSuper: https://github.com/P1sec/QCSuper
- SCAT: https://github.com/fgsect/scat
- Network Survey+ (rooted): https://github.com/christianrowlands/android-network-survey-rooted
- Network Signal Guru release notes: https://www.apkmirror.com/apk/qtrun-technologies/network-signal-guru/ ; https://www.qtrun.com/
- Nexmon device table: https://github.com/seemoo-lab/nexmon
- Shizuku: https://github.com/RikkaApps/Shizuku ; https://github.com/RikkaApps/Shizuku-API

Apps and libraries
- Network Survey: https://github.com/christianrowlands/android-network-survey
- NetMonster Core: https://github.com/mroczis/netmonster-core
- Tower Collector: https://github.com/zamojski/TowerCollector
- WiGLE WiFi Wardriving: https://github.com/wiglenet/wigle-wifi-wardriving
- WiFiAnalyzer: https://github.com/VREMSoftwareDevelopment/WiFiAnalyzer
- GPSTest: https://github.com/barbeau/gpstest
- GNSSLogger / gps-measurement-tools: https://github.com/google/gps-measurement-tools
- RF Analyzer: https://github.com/demantz/RFAnalyzer ; https://f-droid.org/en/packages/com.mantz_it.rfanalyzer/
- SDR driver (rtl_tcp_andro): https://f-droid.org/en/packages/marto.rtl_tcp_andro/ ; https://github.com/signalwareltd/rtl_tcp_andro-
- HackRF: https://github.com/greatscottgadgets/hackrf
- usb-serial-for-android: https://github.com/mik3y/usb-serial-for-android
- TinySA_Python (command reference): https://github.com/LC-Linkous/TinySA_Python ; nanovna-tools: https://github.com/Ho-Ro/nanovna-tools
- tinySA manual: https://www.tonaru.net/download/tinySA-manual-march2021.pdf
- GQ EMF-360V2/380V2/390 user guide: https://cdn.shopify.com/s/files/1/0341/4284/7116/files/GQ-EMF-360V2-380V2-390_UserGuide.pdf
- esp-csi: https://github.com/espressif/esp-csi

Other
- Nordic, Channel Sounding on Pixel 9/10: https://devzone.nordicsemi.com/nordic/nordic-blog/b/blog/posts/evaluating-bluetooth-channel-sounding-with-our-open_2d00_source-android-app-on-google-pixel-10
- Magnetometer aliasing of mains (lab example): https://arxiv.org/pdf/2305.05223 ; patent on sub-Nyquist magnetometer mains sensing: https://patentimages.storage.googleapis.com/bf/f8/36/fe60d7b4ca30a0/US9869705.pdf
- Pixel 10 modem reporting: https://www.notebookcheck.net/Google-Pixel-10-Tensor-G5-will-stick-with-the-same-Exynos-modem-found-on-the-Tensor-G4.1030148.0.html
- Play location-declaration policy (press): https://www.heise.de/en/news/Google-will-require-Android-apps-to-justify-location-access-starting-in-January-11529128.html
- Android 17 Wi-Fi / local-network coverage: https://www.androidauthority.com/android-17-security-upgrades-3679016/
