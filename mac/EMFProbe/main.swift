// EMFProbe — macOS radio signal collector.
// Reads Wi-Fi (connected link + scan of all nearby networks), BLE advertisers and
// connected Classic Bluetooth devices, tags each sample with the user's current
// position, logs NDJSON, and serves a live dashboard on http://127.0.0.1:8765.

import Cocoa
import CoreWLAN
import CoreBluetooth
import CoreLocation
import IOBluetooth
import Network

let PORT: UInt16 = 8765

// MARK: - Hub: shared state, logging, fan-out to dashboard clients

final class Hub {
    static let shared = Hub()

    private let lock = NSLock()
    private var clients: [ObjectIdentifier: NWConnection] = [:]
    private var fh: FileHandle?
    private(set) var pos: [String: Any]?
    var status: [String: String] = ["location": "unknown", "bluetooth": "unknown", "wifi": "unknown"]
    let home: URL      // folder that holds logs/
    let webDir: URL    // where the dashboard is served from
    var logsDir: URL { home.appendingPathComponent("logs") }
    let logURL: URL
    let started = Date()

    private init() {
        // Developer build (mac/build.sh): EMFHome points at the project folder, so logs/ and web/ live
        // there and dashboard edits show up on reload. Shared build (mac/build.sh --dist), or a project
        // folder that doesn't exist on this Mac: the dashboard comes from inside the app and logs go to
        // ~/Library/Application Support/EMF Probe/logs (no Documents-folder permission prompt).
        let fm = FileManager.default
        var dev: URL?
        if let env = ProcessInfo.processInfo.environment["EMF_HOME"] { dev = URL(fileURLWithPath: env) }
        else if let h = Bundle.main.object(forInfoDictionaryKey: "EMFHome") as? String, !h.isEmpty { dev = URL(fileURLWithPath: h) }
        if let d = dev, fm.fileExists(atPath: d.appendingPathComponent("web/index.html").path) {
            home = d
            webDir = d.appendingPathComponent("web")
        } else {
            home = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("EMF Probe")
            webDir = (Bundle.main.resourceURL ?? Bundle.main.bundleURL).appendingPathComponent("web")
        }
        let dir = home.appendingPathComponent("logs")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let f = DateFormatter()
        f.dateFormat = "yyyyMMdd-HHmmss"
        logURL = dir.appendingPathComponent("session-\(f.string(from: started)).ndjson")
        FileManager.default.createFile(atPath: logURL.path, contents: nil)
        fh = try? FileHandle(forWritingTo: logURL)
    }

    func setPos(_ p: [String: Any]?) {
        lock.lock(); pos = p; lock.unlock()
        broadcast(["kind": "pos", "pos": p ?? NSNull(), "t": now()])
    }

    func now() -> Double { (Date().timeIntervalSince1970 * 1000).rounded() / 1000 }

    // Latest reading per source, so the side widget can rank sources without going through HTTP.
    struct Latest { let kind: String; let label: String; let band: String?; let dbm: Double; let freq: Double; let t: Double }
    private var latest: [String: Latest] = [:]
    /// Seconds before a source stops counting as "now" (same values as the dashboard).
    static let stale: [String: Double] = ["wifi": 30, "ble": 8, "bt_classic": 4, "wifi_link": 3, "cell": 25, "gnss": 10]

    /// Fresh sources, strongest first by estimated power density. Same rule as the dashboard's
    /// "Strongest source": the connected link is skipped because the scan already lists that network.
    func ranked() -> [Latest] {
        let t = now()
        lock.lock()
        latest = latest.filter { t - $0.value.t < 900 }   // forget sources quiet for 15 min (BLE addresses rotate)
        let all = Array(latest.values)
        lock.unlock()
        let fresh = all.filter { $0.kind != "wifi_link" && t - $0.t <= (Hub.stale[$0.kind] ?? 10) }
            .sorted { a, b in
                let ua = uwm2(a.dbm, a.freq), ub = uwm2(b.dbm, b.freq)
                return ua != ub ? ua > ub : (a.label == "(hidden)" ? 1 : 0) < (b.label == "(hidden)" ? 1 : 0)
            }
        // One router radio often advertises several networks (main, guest, mesh backhaul): same channel, same
        // scan, readings within 1 dB. That is one signal, so count it once and show a named network if there is one.
        var out: [Latest] = [], groups: [String: [Int]] = [:]
        for l in fresh {
            guard l.kind == "wifi" else { out.append(l); continue }
            let k = "\(l.band ?? "")|\(l.freq)|\(Int(l.t * 2))"
            if let i = groups[k]?.first(where: { abs(out[$0].dbm - l.dbm) <= 1 }) {
                if out[i].label == "(hidden)" && l.label != "(hidden)" {
                    out[i] = Latest(kind: l.kind, label: l.label, band: l.band, dbm: out[i].dbm, freq: l.freq, t: l.t)
                }
                continue
            }
            groups[k, default: []].append(out.count); out.append(l)
        }
        return out
    }

    /// Record one sample: tag with time/device/position, append to log, push to clients.
    func emit(_ sample: [String: Any]) {
        var s = sample
        s["t"] = now()
        s["device"] = "mac"
        if let k = s["kind"] as? String, k != "meta", let id = s["id"] as? String, let d = (s["dbm"] as? NSNumber)?.doubleValue {
            let f = (s["freq_mhz"] as? NSNumber)?.doubleValue ?? 0
            let l = Latest(kind: k, label: (s["label"] as? String) ?? id, band: s["band"] as? String,
                           dbm: d, freq: f > 0 ? f : 2440, t: s["t"] as? Double ?? now())
            lock.lock(); latest[k + "|" + id] = l; lock.unlock()
        }
        lock.lock()
        if let p = pos, s["kind"] as? String != "meta" { s["pos"] = p }
        lock.unlock()
        guard let data = try? JSONSerialization.data(withJSONObject: s) else { return }
        lock.lock()
        fh?.write(data)
        fh?.write("\n".data(using: .utf8)!)
        lock.unlock()
        send(data)
    }

    /// Push a non-logged message (status, position changes) to clients.
    func broadcast(_ msg: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: msg) else { return }
        send(data)
    }

    private func send(_ json: Data) {
        var frame = "data: ".data(using: .utf8)!
        frame.append(json)
        frame.append("\n\n".data(using: .utf8)!)
        lock.lock()
        let cs = Array(clients.values)
        lock.unlock()
        for c in cs {
            c.send(content: frame, completion: .contentProcessed { err in
                if err != nil { self.removeClient(c) }
            })
        }
    }

    func addClient(_ c: NWConnection) {
        lock.lock(); clients[ObjectIdentifier(c)] = c; lock.unlock()
    }

    func removeClient(_ c: NWConnection) {
        lock.lock(); let had = clients.removeValue(forKey: ObjectIdentifier(c)) != nil; lock.unlock()
        if had { c.cancel() }
    }

    // Scan speed. "max" polls as fast as each radio actually produces new data.
    private var mode: String = UserDefaults.standard.string(forKey: "scanMode") ?? "max"
    struct Rates { let linkMinGap: Double; let linkHeartbeat: Double; let bleGap: Double; let wifiPace: Double }
    func currentMode() -> String { lock.lock(); defer { lock.unlock() }; return mode }
    func setMode(_ m: String) {
        guard ["max", "normal", "saver"].contains(m) else { return }
        lock.lock(); mode = m; lock.unlock()
        UserDefaults.standard.set(m, forKey: "scanMode")
        broadcast(["kind": "status", "status": ["mode": m]])
    }
    func rates() -> Rates {
        switch currentMode() {
        case "normal": return Rates(linkMinGap: 0.5, linkHeartbeat: 0.5, bleGap: 1.0, wifiPace: 2.0)
        case "saver":  return Rates(linkMinGap: 1.0, linkHeartbeat: 1.0, bleGap: 5.0, wifiPace: 10.0)
        default:       return Rates(linkMinGap: 0.1, linkHeartbeat: 1.0, bleGap: 0.1, wifiPace: 1.0)
        }
    }

    func statusValue(_ key: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        return status[key]
    }

    func setStatus(_ key: String, _ value: String) {
        lock.lock(); status[key] = value; lock.unlock()
        broadcast(["kind": "status", "status": [key: value]])
    }

    func info() -> [String: Any] {
        lock.lock(); defer { lock.unlock() }
        return ["logFile": logURL.lastPathComponent, "startedAt": started.timeIntervalSince1970, "mode": mode,
                "status": status, "pos": pos ?? NSNull(), "device": "mac",
                "host": Host.current().localizedName ?? "Mac"]
    }
}

// MARK: - Wi-Fi (CoreWLAN)

func channelFreqMHz(_ ch: CWChannel?) -> Int {
    guard let ch = ch else { return 0 }
    let n = ch.channelNumber
    switch ch.channelBand {
    case .band2GHz: return n == 14 ? 2484 : 2407 + 5 * n
    case .band5GHz: return 5000 + 5 * n
    case .band6GHz: return 5950 + 5 * n
    default: return 0
    }
}

func bandName(_ ch: CWChannel?) -> String {
    switch ch?.channelBand {
    case .band2GHz?: return "2.4 GHz"
    case .band5GHz?: return "5 GHz"
    case .band6GHz?: return "6 GHz"
    default: return "?"
    }
}

func widthMHz(_ ch: CWChannel?) -> Int {
    switch ch?.channelWidth {
    case .width20MHz?: return 20
    case .width40MHz?: return 40
    case .width80MHz?: return 80
    case .width160MHz?: return 160
    default: return 0
    }
}

final class WiFiCollector {
    private let iface = CWWiFiClient.shared().interface()
    private var lastMeta: [String: (Date, Int)] = [:]
    private var lastLinkMeta = Date.distantPast
    private var lastLinkEmit = Date.distantPast
    private var lastLinkSig = ""
    private var lastScanSig = ""
    private let q = DispatchQueue(label: "wifi.link")
    private var timer: DispatchSourceTimer?

    func start() {
        guard iface != nil else { Hub.shared.setStatus("wifi", "no interface"); return }
        Hub.shared.setStatus("wifi", "ok")
        let t = DispatchSource.makeTimerSource(queue: q)
        t.schedule(deadline: .now(), repeating: .milliseconds(100))   // driver RSSI changes ~2–3×/s
        t.setEventHandler { [weak self] in self?.readLink() }
        t.resume()
        timer = t
        Thread { [weak self] in self?.scanLoop() }.start()
    }

    /// For ~10 s after launch macOS withholds SSID/BSSID even when Location is granted.
    /// During the first 20 s, skip readings without IDs unless Location was actually refused,
    /// so the log doesn't fill with fallback IDs that never match later ones.
    static func inGracePeriod() -> Bool {
        let loc = Hub.shared.statusValue("location")
        if loc == "denied" || loc == "restricted" { return false }
        return Date().timeIntervalSince(Hub.shared.started) < 20
    }

    private func readLink() {
        guard let i = iface else { return }
        let rssi = i.rssiValue()
        guard rssi != 0 else { return } // not associated
        if i.bssid() == nil, WiFiCollector.inGracePeriod() { return }
        // Log every real change (at most every linkMinGap), plus a heartbeat so steady signals still show.
        let r = Hub.shared.rates(), now = Date()
        let sig = "\(rssi)|\(i.noiseMeasurement())|\(i.transmitRate())"
        let since = now.timeIntervalSince(lastLinkEmit)
        guard (sig != lastLinkSig && since >= r.linkMinGap) || since >= r.linkHeartbeat else { return }
        lastLinkEmit = now; lastLinkSig = sig
        let ch = i.wlanChannel()
        let ssid = i.ssid()
        let id = "link:" + (i.bssid() ?? "connected")
        Hub.shared.emit([
            "kind": "wifi_link",
            "id": id,
            "label": ssid.map { "\($0) (connected)" } ?? "Connected network",
            "band": bandName(ch),
            "channel": ch?.channelNumber ?? 0,
            "width_mhz": widthMHz(ch),
            "freq_mhz": channelFreqMHz(ch),
            "primary_freq_mhz": channelFreqMHz(ch),
            "dbm": rssi,
            "noise_dbm": i.noiseMeasurement(),
            "tx_rate_mbps": i.transmitRate(),
            "tx_power_raw": i.transmitPower(),
        ])
        if Date().timeIntervalSince(lastLinkMeta) > 15 {
            lastLinkMeta = Date()
            let phy: [CWPHYMode: String] = [.mode11a: "802.11a", .mode11b: "802.11b", .mode11g: "802.11g",
                                            .mode11n: "802.11n (Wi-Fi 4)", .mode11ac: "802.11ac (Wi-Fi 5)", .mode11ax: "802.11ax (Wi-Fi 6)"]
            let sec: [CWSecurity: String] = [.none: "Open", .WEP: "WEP", .wpaPersonal: "WPA-Personal", .wpaPersonalMixed: "WPA/WPA2-Personal",
                                             .wpa2Personal: "WPA2-Personal", .wpa3Personal: "WPA3-Personal", .wpa3Transition: "WPA2/WPA3 transition",
                                             .wpa2Enterprise: "WPA2-Enterprise", .wpa3Enterprise: "WPA3-Enterprise", .OWE: "OWE"]
            Hub.shared.emit(["kind": "meta", "for": "wifi_link", "id": id, "data": [
                "ssid": ssid ?? NSNull(), "bssid": i.bssid() ?? NSNull(),
                "interface": i.interfaceName ?? "", "phy_mode": phy[i.activePHYMode()] ?? "unknown",
                "security": sec[i.security()] ?? "other (\(i.security().rawValue))",
                "country": i.countryCode() ?? NSNull(), "tx_rate_mbps": i.transmitRate(),
                "tx_power_raw": i.transmitPower(),
                "tx_power_note": "Driver-reported value; Apple documents it as mW, but this driver's number does not match a plausible mW figure",
                "supported_channels": i.supportedWLANChannels()?.count ?? 0,
            ] as [String: Any]])
        }
    }

    private func scanLoop() {
        var healthy = true
        while true {
            let started = Date()
            autoreleasepool {
                guard let i = iface else { return }
                do {
                    let nets = try i.scanForNetworks(withName: nil, includeHidden: true)
                    if !healthy { healthy = true; Hub.shared.setStatus("wifi", "ok") }
                    if !nets.isEmpty, nets.allSatisfy({ $0.bssid == nil }), WiFiCollector.inGracePeriod() { return }
                    // macOS only runs a real scan about every 14 s and returns its cache in between.
                    // Log a scan only when its contents changed, so cached repeats don't pose as new readings.
                    let scanSig = nets.map { "\($0.bssid ?? "")/\($0.wlanChannel?.channelNumber ?? 0)/\($0.rssiValue)/\($0.noiseMeasurement)" }.sorted().joined(separator: ",")
                    if scanSig == lastScanSig { return }
                    lastScanSig = scanSig
                    // Without Location permission SSID/BSSID are nil; fall back to a
                    // band+channel id, disambiguated by strength rank on that channel.
                    var rankOnChannel: [String: Int] = [:]
                    for n in nets.sorted(by: { $0.rssiValue > $1.rssiValue }) {
                        let ch = n.wlanChannel
                        var id: String
                        if let b = n.bssid {
                            id = b
                        } else {
                            let key = "\(bandName(ch)) ch\(ch?.channelNumber ?? 0)"
                            let k = rankOnChannel[key, default: 0]
                            rankOnChannel[key] = k + 1
                            id = k == 0 ? key : "\(key) #\(k + 1)"
                        }
                        let label = (n.ssid?.isEmpty == false ? n.ssid! : (n.bssid == nil ? id : "(hidden)"))
                        let band = ch?.channelBand ?? .bandUnknown
                        let primary = ch?.channelNumber ?? 0
                        let width = widthMHz(ch)
                        let ieData = n.informationElementData
                        let ie = ieData.map { WiFiIE.parse($0) } ?? [:]
                        let (centerCh, centerSrc) = WiFiIE.centerChannel(primary: primary, band: band, width: width, ie: ie)
                        let center = WiFiIE.channelToMHz(centerCh, band)
                        var s: [String: Any] = [
                            "kind": "wifi",
                            "id": id,
                            "label": label,
                            "band": bandName(ch),
                            "channel": primary,
                            "width_mhz": width,
                            "freq_mhz": center,                               // centre of the whole channel
                            "primary_freq_mhz": WiFiIE.channelToMHz(primary, band),
                            "dbm": n.rssiValue,
                            "noise_dbm": n.noiseMeasurement,
                            "identified": n.bssid != nil,
                        ]
                        if let st = ie["bss_stations"] { s["bss_stations"] = st }
                        if let u = ie["bss_utilization_pct"] { s["bss_util_pct"] = u }
                        Hub.shared.emit(s)

                        // Full decoded beacon: on first sight, then at most once a minute if it changed,
                        // and every 5 minutes regardless.
                        let sig = (ieData?.hashValue ?? 0) ^ n.beaconInterval
                        let now = Date()
                        let prev = lastMeta[id]
                        let due = prev == nil || now.timeIntervalSince(prev!.0) > 300 ||
                                  (prev!.1 != sig && now.timeIntervalSince(prev!.0) > 60)
                        if due {
                            lastMeta[id] = (now, sig)
                            var m = ie
                            m["ssid"] = n.ssid ?? NSNull()
                            m["bssid"] = n.bssid ?? NSNull()
                            m["beacon_interval_tu"] = n.beaconInterval
                            m["country"] = n.countryCode ?? NSNull()
                            m["ibss"] = n.ibss
                            m["phy_modes"] = WiFiIE.phyModes(n)
                            m["security"] = WiFiIE.security(n)
                            m["generation"] = WiFiIE.generation(n, ie, band: band)
                            m["center_channel"] = centerCh
                            m["center_source"] = centerSrc
                            m["ie_bytes"] = ieData?.count ?? 0
                            Hub.shared.emit(["kind": "meta", "for": "wifi", "id": id, "data": m])
                        }
                    }
                } catch {
                    // "Resource busy" happens when macOS itself is scanning; it clears on the next try.
                    healthy = false
                    Hub.shared.setStatus("wifi", "scan retrying")
                    Thread.sleep(forTimeInterval: 2)
                }
            }
            // Asking often costs nothing (cached answers return in ~20 ms) and catches each fresh scan quickly.
            let wait = Hub.shared.rates().wifiPace - Date().timeIntervalSince(started)
            Thread.sleep(forTimeInterval: max(0.3, wait))
        }
    }
}

// MARK: - Bluetooth LE (CoreBluetooth) + connected Classic devices (IOBluetooth)

let companyNames: [UInt16: String] = [
    0x004C: "Apple", 0x0006: "Microsoft", 0x0075: "Samsung", 0x00E0: "Google",
    0x0087: "Garmin", 0x0157: "Huami/Zepp", 0x038F: "Xiaomi", 0x027D: "Huawei",
    0x0059: "Nordic", 0x000D: "Texas Instruments", 0x02E5: "Espressif", 0x0171: "Amazon",
    0x0310: "SGL/Tile", 0x00D2: "Dialog", 0x0499: "Ruuvi", 0x0822: "Adaptive Sound/Bose",
    0x009E: "Bose", 0x012D: "Sony", 0x0002: "Intel", 0x001D: "Qualcomm",
]

func appleSubtype(_ b: UInt8) -> String? {
    switch b {
    case 0x02: return "iBeacon"
    case 0x05: return "AirDrop"
    case 0x07: return "AirPods/Beats"
    case 0x09: return "AirPlay"
    case 0x0C: return "Handoff"
    case 0x0F: return "Nearby Action"
    case 0x10: return "Nearby"
    case 0x12: return "Find My"
    default: return nil
    }
}

final class BLECollector: NSObject, CBCentralManagerDelegate {
    private var cm: CBCentralManager!
    private var lastEmit: [UUID: TimeInterval] = [:]
    private var lastMeta: [UUID: (TimeInterval, Int)] = [:]
    private var lastClassicMeta: [String: Date] = [:]
    private let q = DispatchQueue(label: "ble")

    func start() {
        cm = CBCentralManager(delegate: self, queue: q)
        Thread { self.classicLoop() }.start()
    }

    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        let s: String
        switch c.state {
        case .poweredOn: s = "ok"
        case .unauthorized: s = "denied"
        case .poweredOff: s = "off"
        case .unsupported: s = "unsupported"
        default: s = "waiting"
        }
        Hub.shared.setStatus("bluetooth", s)
        if c.state == .poweredOn {
            c.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
        }
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral,
                        advertisementData ad: [String: Any], rssi RSSI: NSNumber) {
        let r = RSSI.intValue
        if r >= 0 || r == 127 { return }
        let now = Date().timeIntervalSince1970
        if let last = lastEmit[p.identifier], now - last < Hub.shared.rates().bleGap { return }
        lastEmit[p.identifier] = now

        var vendor: String?
        var sub: String?
        var company: Int?
        if let m = ad[CBAdvertisementDataManufacturerDataKey] as? Data, m.count >= 2 {
            let cid = UInt16(m[m.startIndex]) | (UInt16(m[m.startIndex + 1]) << 8)
            company = Int(cid)
            vendor = companyNames[cid] ?? String(format: "0x%04X", cid)
            if cid == 0x004C, m.count >= 3 { sub = appleSubtype(m[m.startIndex + 2]) }
        }
        let name = (ad[CBAdvertisementDataLocalNameKey] as? String) ?? p.name
        let label = name ?? [vendor, sub].compactMap { $0 }.joined(separator: " ").nonEmpty ?? "BLE device"
        var s: [String: Any] = [
            "kind": "ble", "id": p.identifier.uuidString, "label": label,
            "band": "2.4 GHz", "freq_mhz": 2440, "dbm": r,
            "connectable": (ad[CBAdvertisementDataIsConnectable] as? NSNumber)?.boolValue ?? false,
        ]
        if let v = vendor { s["vendor"] = v }
        if let c = company { s["company_id"] = c }
        if let t = ad[CBAdvertisementDataTxPowerLevelKey] as? NSNumber { s["tx_power_dbm"] = t.intValue }
        Hub.shared.emit(s)

        // Raw advertisement payload: on first sight, then when it changes (at most every 15 s).
        let hexs = { (d: Data) in d.map { String(format: "%02x", $0) }.joined() }
        var m: [String: Any] = ["peripheral_uuid": p.identifier.uuidString,
                                "connectable": s["connectable"] ?? false]
        if let n = name { m["local_name"] = n }
        if let md = ad[CBAdvertisementDataManufacturerDataKey] as? Data {
            m["manufacturer_data_hex"] = hexs(md)
            m["manufacturer_data_bytes"] = md.count
        }
        if let v = vendor { m["company"] = v }
        if let c = company { m["company_id"] = String(format: "0x%04X", c) }
        if let st = sub { m["apple_message_type"] = st }
        if let t = ad[CBAdvertisementDataTxPowerLevelKey] as? NSNumber { m["tx_power_level_dbm"] = t.intValue }
        if let u = ad[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] { m["service_uuids"] = u.map { "\($0.uuidString) \($0)" } }
        if let u = ad[CBAdvertisementDataOverflowServiceUUIDsKey] as? [CBUUID] { m["overflow_service_uuids"] = u.map { $0.uuidString } }
        if let u = ad[CBAdvertisementDataSolicitedServiceUUIDsKey] as? [CBUUID] { m["solicited_service_uuids"] = u.map { $0.uuidString } }
        if let sd = ad[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data] {
            m["service_data"] = Dictionary(uniqueKeysWithValues: sd.map { ("\($0.key.uuidString) \($0.key)", hexs($0.value)) })
        }
        let sig = (m.description).hashValue
        if let prev = lastMeta[p.identifier], prev.1 == sig || now - prev.0 < 15 { return }
        lastMeta[p.identifier] = (now, sig)
        Hub.shared.emit(["kind": "meta", "for": "ble", "id": p.identifier.uuidString, "data": m])
    }

    /// RSSI of connected Classic Bluetooth devices (headphones, keyboards, mice).
    private func classicLoop() {
        while true {
            autoreleasepool {
                for d in (IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice]) ?? [] where d.isConnected() {
                    let r = Int(d.rawRSSI())
                    if r == 127 || r == 0 { continue }
                    let id = d.addressString ?? d.name ?? "bt"
                    Hub.shared.emit([
                        "kind": "bt_classic", "id": id,
                        "label": d.name ?? "Bluetooth device",
                        "band": "2.4 GHz", "freq_mhz": 2441, "dbm": r,
                        "rssi_vs_golden_range_db": Int(d.rssi()),   // 0 = inside the controller's "golden" receive range
                    ])
                    if Date().timeIntervalSince(lastClassicMeta[id] ?? .distantPast) > 60 {
                        lastClassicMeta[id] = Date()
                        let major = Int(d.deviceClassMajor), minor = Int(d.deviceClassMinor)
                        let majors = [0: "Miscellaneous", 1: "Computer", 2: "Phone", 3: "Network access point", 4: "Audio/Video",
                                      5: "Peripheral (keyboard/mouse)", 6: "Imaging", 7: "Wearable", 8: "Toy", 9: "Health", 31: "Uncategorized"]
                        Hub.shared.emit(["kind": "meta", "for": "bt_classic", "id": id, "data": [
                            "address": d.addressString ?? "", "name": d.name ?? "",
                            "class_of_device_hex": String(format: "0x%06X", d.classOfDevice),
                            "major_class": majors[major] ?? "class \(major)", "minor_class_code": minor,
                            "paired": d.isPaired(), "connected": d.isConnected(),
                            "raw_rssi_dbm": r, "rssi_vs_golden_range_db": Int(d.rssi()),
                        ] as [String: Any]])
                    }
                }
            }
            Thread.sleep(forTimeInterval: 1.0)
        }
    }
}

extension String { var nonEmpty: String? { isEmpty ? nil : self } }

// MARK: - Location permission (needed only to unlock Wi-Fi SSID/BSSID)

final class LocationGate: NSObject, CLLocationManagerDelegate {
    let lm = CLLocationManager()
    func start() {
        lm.delegate = self
        lm.requestWhenInUseAuthorization()
        report(lm.authorizationStatus)
    }
    func locationManagerDidChangeAuthorization(_ m: CLLocationManager) { report(m.authorizationStatus) }
    private func report(_ s: CLAuthorizationStatus) {
        let v: String
        switch s {
        case .authorizedAlways: v = "ok"
        case .denied: v = "denied"
        case .restricted: v = "restricted"
        case .notDetermined: v = "asking"
        default: v = "ok"
        }
        Hub.shared.setStatus("location", v)
    }
}

// MARK: - Minimal HTTP server (Network.framework)

final class Server {
    private var listener: NWListener!
    private let q = DispatchQueue(label: "http", attributes: .concurrent)

    func start() throws {
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        params.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: PORT)!)
        listener = try NWListener(using: params)
        listener.newConnectionHandler = { [weak self] c in self?.accept(c) }
        listener.stateUpdateHandler = { st in
            if case .failed(let e) = st { NSLog("EMFProbe listener failed: \(e)"); exit(2) }
        }
        listener.start(queue: q)
    }

    private func accept(_ c: NWConnection) {
        c.stateUpdateHandler = { st in
            switch st {
            case .failed, .cancelled: Hub.shared.removeClient(c)
            default: break
            }
        }
        c.start(queue: q)
        read(c, buffer: Data())
    }

    private func read(_ c: NWConnection, buffer: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, done, err in
            guard let self = self else { return }
            var buf = buffer
            if let d = data { buf.append(d) }
            if let req = Request.parse(buf) {
                self.handle(req, c)
            } else if done || err != nil || buf.count > 1_000_000 {
                c.cancel()
            } else {
                self.read(c, buffer: buf)
            }
        }
    }

    private func respond(_ c: NWConnection, _ status: String, _ type: String, _ body: Data, extra: String = "") {
        var head = "HTTP/1.1 \(status)\r\nContent-Type: \(type)\r\nContent-Length: \(body.count)\r\n"
        head += "Cache-Control: no-store\r\nConnection: close\r\n\(extra)\r\n"
        var out = head.data(using: .utf8)!
        out.append(body)
        c.send(content: out, completion: .contentProcessed { _ in c.cancel() })
    }

    private func json(_ c: NWConnection, _ obj: Any) {
        let d = (try? JSONSerialization.data(withJSONObject: obj)) ?? Data("{}".utf8)
        respond(c, "200 OK", "application/json", d)
    }

    private func handle(_ r: Request, _ c: NWConnection) {
        let hub = Hub.shared
        switch (r.method, r.path) {
        case ("GET", "/events"):
            let head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: keep-alive\r\n\r\n"
            c.send(content: head.data(using: .utf8)!, completion: .contentProcessed { _ in })
            hub.addClient(c)
            hub.broadcast(["kind": "hello", "info": hub.info()])
        case ("GET", "/api/info"):
            json(c, hub.info())
        case ("POST", "/api/config"):
            let obj = (try? JSONSerialization.jsonObject(with: r.body)) as? [String: Any]
            if let m = obj?["mode"] as? String { hub.setMode(m) }
            json(c, ["ok": true, "mode": hub.currentMode()])
        case ("POST", "/api/pos"):
            let obj = (try? JSONSerialization.jsonObject(with: r.body)) as? [String: Any]
            hub.setPos((obj?.isEmpty ?? true) ? nil : obj)
            json(c, ["ok": true])
        case ("GET", "/api/sessions"):
            let dir = hub.logsDir
            let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey])) ?? []
            let list = files.filter { $0.pathExtension == "ndjson" }.sorted { $0.lastPathComponent > $1.lastPathComponent }.map {
                ["name": $0.lastPathComponent,
                 "bytes": (try? $0.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0,
                 "current": $0.lastPathComponent == hub.logURL.lastPathComponent] as [String: Any]
            }
            json(c, list)
        case ("GET", "/api/log"):
            let name = (r.query["name"] ?? hub.logURL.lastPathComponent)
            guard !name.contains("/"), name.hasSuffix(".ndjson"),
                  let d = try? Data(contentsOf: hub.logsDir.appendingPathComponent(name)) else {
                return respond(c, "404 Not Found", "text/plain", Data("not found".utf8))
            }
            respond(c, "200 OK", "application/x-ndjson", d)
        case ("GET", _):
            let rel = r.path == "/" ? "index.html" : String(r.path.dropFirst())
            guard !rel.contains(".."), let d = try? Data(contentsOf: hub.webDir.appendingPathComponent(rel)) else {
                return respond(c, "404 Not Found", "text/plain", Data("not found".utf8))
            }
            let ext = (rel as NSString).pathExtension
            let type = ["html": "text/html; charset=utf-8", "js": "text/javascript", "css": "text/css",
                        "svg": "image/svg+xml", "json": "application/json"][ext] ?? "application/octet-stream"
            respond(c, "200 OK", type, d)
        default:
            respond(c, "405 Method Not Allowed", "text/plain", Data())
        }
    }
}

struct Request {
    let method: String
    let path: String
    let query: [String: String]
    let body: Data

    /// Returns nil until the full header block and declared body have arrived.
    static func parse(_ buf: Data) -> Request? {
        guard let sep = buf.range(of: Data("\r\n\r\n".utf8)) else { return nil }
        guard let head = String(data: buf[buf.startIndex..<sep.lowerBound], encoding: .utf8) else { return nil }
        let lines = head.components(separatedBy: "\r\n")
        let parts = lines.first?.split(separator: " ") ?? []
        guard parts.count >= 2 else { return nil }
        var length = 0
        for l in lines.dropFirst() where l.lowercased().hasPrefix("content-length:") {
            length = Int(l.split(separator: ":")[1].trimmingCharacters(in: .whitespaces)) ?? 0
        }
        let bodyStart = sep.upperBound
        guard buf.count - (bodyStart - buf.startIndex) >= length else { return nil }
        let body = buf[bodyStart..<(bodyStart + length)]
        let comps = URLComponents(string: String(parts[1]))
        var q: [String: String] = [:]
        for item in comps?.queryItems ?? [] { q[item.name] = item.value ?? "" }
        return Request(method: String(parts[0]), path: comps?.path ?? "/", query: q, body: Data(body))
    }
}

// MARK: - App shell (menu-bar item, no Dock icon)

final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    let widget = SideWidget()
    let dash = DashboardWindow()
    let server = Server()
    let wifi = WiFiCollector()
    let ble = BLECollector()
    let loc = LocationGate()
    var item: NSStatusItem!

    func applicationDidFinishLaunching(_ n: Notification) {
        do { try server.start() } catch { NSLog("EMFProbe: cannot start server: \(error)"); exit(1) }
        loc.start()
        wifi.start()
        ble.start()

        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        item.button?.title = "📡"
        let menu = NSMenu()
        menu.addItem(withTitle: "Open EMF Visualizer", action: #selector(openDash), keyEquivalent: "d").target = self
        menu.addItem(withTitle: "Open in Browser", action: #selector(openInBrowser), keyEquivalent: "b").target = self
        menu.addItem(withTitle: "Show Logs Folder", action: #selector(openLogs), keyEquivalent: "l").target = self
        menu.addItem(withTitle: "Show Side Widget", action: #selector(toggleWidget), keyEquivalent: "").target = self
        menu.addItem(.separator())
        menu.addItem(withTitle: "Quit EMFProbe", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        menu.delegate = self
        item.menu = menu
        if UserDefaults.standard.object(forKey: "sideWidget") as? Bool ?? true { widget.show() }

        NSApp.mainMenu = buildMainMenu(target: self)
        if !CommandLine.arguments.contains("--no-browser") { openDash() }
    }

    @objc func openDash() { dash.show() }
    @objc func openInBrowser() { NSWorkspace.shared.open(dash.url) }
    @objc func reloadDash() { dash.reload() }
    // Clicking the Dock icon (or opening the app again from Finder) brings the window back.
    func applicationShouldHandleReopen(_ s: NSApplication, hasVisibleWindows: Bool) -> Bool { openDash(); return false }
    @objc func openLogs() { NSWorkspace.shared.open(Hub.shared.logsDir) }
    @objc func toggleWidget() { widget.toggle() }
    func menuNeedsUpdate(_ m: NSMenu) { m.item(withTitle: "Show Side Widget")?.state = widget.isShown ? .on : .off }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.accessory)
app.run()
