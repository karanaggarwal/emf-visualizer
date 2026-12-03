// Parses the raw 802.11 information elements (IEs) an access point broadcasts in its beacons.
// They carry the real channel layout (secondary channel, 80/160 MHz centre), security suites,
// load (clients, airtime), the AP's transmit power, and often its maker/model via WPS.

import Foundation
import CoreWLAN

enum WiFiIE {
    static func hex(_ b: ArraySlice<UInt8>) -> String { b.map { String(format: "%02x", $0) }.joined() }

    static let names: [Int: String] = [
        0: "SSID", 1: "Supported Rates", 3: "DS Parameter Set", 5: "Traffic Indication Map", 7: "Country",
        11: "BSS Load", 32: "Power Constraint", 35: "TPC Report", 42: "ERP Information", 45: "HT Capabilities",
        48: "RSN (security)", 50: "Extended Supported Rates", 54: "Mobility Domain (802.11r)",
        59: "Supported Operating Classes", 61: "HT Operation", 70: "RM Enabled Capabilities (802.11k)",
        74: "Overlapping BSS Scan Parameters", 107: "Interworking (Hotspot 2.0)", 108: "Advertisement Protocol",
        111: "Roaming Consortium", 127: "Extended Capabilities", 191: "VHT Capabilities", 192: "VHT Operation",
        195: "Transmit Power Envelope", 199: "Operating Mode Notification", 201: "Reduced Neighbor Report",
        221: "Vendor Specific", 255: "Extension",
    ]
    static let extNames: [Int: String] = [
        35: "HE Capabilities (Wi-Fi 6)", 36: "HE Operation (Wi-Fi 6)", 38: "MU EDCA Parameter Set",
        39: "Spatial Reuse Parameter Set", 59: "HE 6 GHz Band Capabilities", 106: "EHT Operation (Wi-Fi 7)",
        107: "Multi-Link (Wi-Fi 7 MLO)", 108: "EHT Capabilities (Wi-Fi 7)",
    ]
    // Vendor IE OUIs. They usually name the Wi-Fi chipset vendor, not the router brand.
    static let ouis: [String: String] = [
        "00:50:f2": "Microsoft / WFA (WPA, WMM, WPS)", "50:6f:9a": "Wi-Fi Alliance", "00:10:18": "Broadcom",
        "00:90:4c": "Broadcom (Epigram)", "00:03:7f": "Qualcomm Atheros", "8c:fd:f0": "Qualcomm",
        "00:0c:43": "MediaTek (Ralink)", "00:0c:e7": "MediaTek", "00:e0:4c": "Realtek", "00:17:f2": "Apple",
        "00:13:92": "Ruckus", "00:0b:86": "Aruba", "00:40:96": "Cisco", "00:1a:11": "Google", "f4:f5:e8": "Google",
        "00:26:86": "Quantenna", "00:a0:f8": "Zebra/Symbol", "00:15:6d": "Ubiquiti", "00:27:22": "Ubiquiti",
        "00:14:6c": "Netgear", "00:1d:0f": "TP-Link", "48:5d:36": "Verizon", "00:00:f0": "Samsung",
        "00:12:fb": "Samsung", "00:1e:42": "Teltonika", "00:22:6c": "Linksys", "40:a5:ef": "Huawei",
        "00:e0:fc": "Huawei", "00:a0:40": "Apple", "88:d7:f6": "ASUS", "00:00:0c": "Cisco",
    ]
    static let ciphers: [Int: String] = [1: "WEP-40", 2: "TKIP", 4: "CCMP-128 (AES)", 5: "WEP-104", 6: "BIP-CMAC-128",
                                         8: "GCMP-128", 9: "GCMP-256", 10: "CCMP-256", 11: "BIP-GMAC-128",
                                         12: "BIP-GMAC-256", 13: "BIP-CMAC-256"]
    static let akms: [Int: String] = [1: "802.1X (Enterprise)", 2: "PSK (WPA2-Personal)", 3: "FT-802.1X", 4: "FT-PSK",
                                      5: "802.1X-SHA256", 6: "PSK-SHA256", 8: "SAE (WPA3-Personal)", 9: "FT-SAE",
                                      11: "802.1X Suite-B", 12: "802.1X Suite-B-192", 18: "OWE (Enhanced Open)",
                                      24: "SAE-EXT-KEY (WPA3)", 25: "FT-SAE-EXT-KEY"]

    static func oui(_ b: [UInt8], _ at: Int) -> String {
        String(format: "%02x:%02x:%02x", b[at], b[at + 1], b[at + 2])
    }

    /// Returns a JSON-friendly dictionary of everything recognised, plus every element's raw hex.
    static func parse(_ data: Data) -> [String: Any] {
        let b = [UInt8](data)
        var out: [String: Any] = [:]
        var elements: [[String: Any]] = []
        var vendors: [String] = []
        var flags: [String] = []
        var rates: [Double] = []
        var i = 0
        while i + 2 <= b.count {
            let id = Int(b[i]), len = Int(b[i + 1]), s = i + 2, e = s + len
            guard e <= b.count else { break }
            let body = Array(b[s..<e])
            var name = names[id] ?? "Element \(id)"
            var entry: [String: Any] = ["id": id, "len": len]
            switch id {
            case 1, 50:
                for r in body { rates.append(Double(r & 0x7f) / 2) }
            case 3:
                if len >= 1 { out["ds_channel"] = Int(body[0]) }
            case 7:
                if len >= 3 {
                    let cc = String(bytes: body[0..<2], encoding: .ascii) ?? "??"
                    out["country_ie"] = cc
                    var limits: [[String: Int]] = []
                    var k = 3
                    while k + 3 <= len {
                        if body[k] <= 200 { limits.append(["first_channel": Int(body[k]), "channels": Int(body[k + 1]), "max_tx_dbm": Int(Int8(bitPattern: body[k + 2]))]) }
                        k += 3
                    }
                    if !limits.isEmpty { out["country_power_limits"] = limits }
                }
            case 11:
                if len >= 5 {
                    out["bss_stations"] = Int(body[0]) | Int(body[1]) << 8
                    out["bss_utilization_pct"] = (Double(body[2]) / 255 * 1000).rounded() / 10
                    out["bss_admission_capacity"] = Int(body[3]) | Int(body[4]) << 8
                }
            case 32:
                if len >= 1 { out["power_constraint_db"] = Int(body[0]) }
            case 35:
                if len >= 2 { out["tpc_tx_power_dbm"] = Int(Int8(bitPattern: body[0])); out["tpc_link_margin_db"] = Int(Int8(bitPattern: body[1])) }
            case 45:
                flags.append("HT")
                if len >= 2 { out["ht_40mhz_capable"] = (body[0] & 0x02) != 0; out["ht_short_gi_20"] = (body[0] & 0x20) != 0 }
                if len >= 7 { out["ht_spatial_streams"] = body[3..<7].filter { $0 != 0 }.count }
            case 48:
                parseRSN(body, &out)
            case 54:
                flags.append("802.11r fast roaming")
            case 61:
                if len >= 2 {
                    out["ht_primary_channel"] = Int(body[0])
                    let off = Int(body[1] & 0x03)
                    out["ht_secondary_offset"] = off == 1 ? "above" : off == 3 ? "below" : "none"
                }
            case 70:
                flags.append("802.11k neighbor reports")
            case 107:
                flags.append("Hotspot 2.0 / Passpoint")
            case 127:
                if len >= 3, body[2] & 0x08 != 0 { flags.append("802.11v BSS transition") }
            case 191:
                flags.append("VHT")
                if len >= 6 {
                    let map = Int(body[4]) | Int(body[5]) << 8
                    out["vht_spatial_streams"] = (0..<8).filter { (map >> ($0 * 2)) & 3 != 3 }.count
                }
            case 192:
                if len >= 3 {
                    out["vht_width_code"] = Int(body[0])
                    out["vht_center_seg0"] = Int(body[1])
                    out["vht_center_seg1"] = Int(body[2])
                }
            case 195:
                if len >= 2 {
                    let count = Int(body[0] & 0x07)
                    out["tpe_max_eirp_dbm"] = (0...count).compactMap { k -> Double? in
                        k + 1 < len ? Double(Int8(bitPattern: body[k + 1])) / 2 : nil
                    }
                }
            case 221:
                if len >= 3 {
                    let o = oui(body, 0)
                    var v = "\(o) \(ouis[o] ?? "unknown")"
                    if o == "00:50:f2", len >= 4 {
                        switch body[3] {
                        case 1: v += " · WPA (legacy)"
                        case 2: v += " · WMM (QoS)"
                        case 4: v += " · WPS"; parseWPS(Array(body[4...]), &out)
                        default: break
                        }
                    }
                    if o == "50:6f:9a", len >= 4 { v += String(format: " · type 0x%02x", body[3]) }
                    vendors.append(v)
                    name = "Vendor: " + (ouis[o] ?? o)
                }
            case 255:
                if len >= 1 {
                    let ext = Int(body[0])
                    entry["ext"] = ext
                    name = extNames[ext] ?? "Extension \(ext)"
                    switch ext {
                    case 35: flags.append("HE")
                    case 36: parseHEOperation(Array(body[1...]), &out)
                    case 106, 108: if !flags.contains("EHT") { flags.append("EHT") }
                    case 107: flags.append("Multi-Link (MLO)")
                    default: break
                    }
                }
            default: break
            }
            entry["name"] = name
            entry["hex"] = hex(b[s..<e])
            elements.append(entry)
            i = e
        }
        if !rates.isEmpty { out["legacy_rates_mbps"] = rates }
        if !vendors.isEmpty { out["vendor_elements"] = vendors }
        out["features"] = flags
        out["elements"] = elements
        return out
    }

    private static func parseRSN(_ b: [UInt8], _ out: inout [String: Any]) {
        guard b.count >= 8 else { return }
        var k = 2 // version
        func suite() -> Int? { guard k + 4 <= b.count else { return nil }; defer { k += 4 }; return Int(b[k + 3]) }
        func count() -> Int { guard k + 2 <= b.count else { return 0 }; defer { k += 2 }; return Int(b[k]) | Int(b[k + 1]) << 8 }
        if let g = suite() { out["rsn_group_cipher"] = ciphers[g] ?? "suite \(g)" }
        var pw: [String] = []
        for _ in 0..<count() { if let s = suite() { pw.append(ciphers[s] ?? "suite \(s)") } }
        out["rsn_pairwise_ciphers"] = pw
        var ak: [String] = []
        for _ in 0..<count() { if let s = suite() { ak.append(akms[s] ?? "AKM \(s)") } }
        out["rsn_akms"] = ak
        if k + 2 <= b.count {
            let cap = Int(b[k]) | Int(b[k + 1]) << 8
            out["rsn_mfp"] = (cap & 0x40) != 0 ? "required" : (cap & 0x80) != 0 ? "capable" : "off"
        }
    }

    private static func parseWPS(_ b: [UInt8], _ out: inout [String: Any]) {
        var k = 0
        var wps: [String: String] = [:]
        let keys: [Int: String] = [0x1021: "manufacturer", 0x1023: "model_name", 0x1024: "model_number",
                                   0x1011: "device_name"]
        while k + 4 <= b.count {
            let t = Int(b[k]) << 8 | Int(b[k + 1]), l = Int(b[k + 2]) << 8 | Int(b[k + 3])
            guard k + 4 + l <= b.count else { break }
            if let key = keys[t] {
                let s = String(bytes: b[(k + 4)..<(k + 4 + l)], encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines.union(.controlCharacters)) ?? ""
                if !s.isEmpty { wps[key] = s }
            }
            if t == 0x1044, l >= 1 { wps["state"] = b[k + 4] == 2 ? "configured" : "not configured" }
            k += 4 + l
        }
        if !wps.isEmpty { out["wps"] = wps }
    }

    /// HE Operation (after the extension id byte): 3 bytes params, 1 BSS colour, 2 basic MCS,
    /// then optional VHT op info (3), co-hosted BSSID (1), and 6 GHz op info (5).
    private static func parseHEOperation(_ b: [UInt8], _ out: inout [String: Any]) {
        guard b.count >= 6 else { return }
        out["he_bss_color"] = Int(b[3] & 0x3f)
        var k = 6
        let vhtPresent = b[1] & 0x40 != 0, cohosted = b[1] & 0x80 != 0, sixPresent = b[2] & 0x02 != 0
        if vhtPresent { k += 3 }
        if cohosted { k += 1 }
        if sixPresent, k + 5 <= b.count {
            out["he6_primary_channel"] = Int(b[k])
            out["he6_width_code"] = Int(b[k + 1] & 0x03)
            out["he6_center_seg0"] = Int(b[k + 2])
            out["he6_center_seg1"] = Int(b[k + 3])
        }
    }

    // MARK: - Frequency layout

    static func channelToMHz(_ ch: Int, _ band: CWChannelBand) -> Int {
        switch band {
        case .band2GHz: return ch == 14 ? 2484 : 2407 + 5 * ch
        case .band5GHz: return 5000 + 5 * ch
        case .band6GHz: return 5950 + 5 * ch
        default: return 0
        }
    }

    static let centers5: [Int: [Int]] = [
        40: [38, 46, 54, 62, 102, 110, 118, 126, 134, 142, 151, 159, 167, 175],
        80: [42, 58, 106, 122, 138, 155, 171],
        160: [50, 114, 163],
    ]

    /// Centre channel of the whole (possibly bonded) channel. Prefers what the AP itself
    /// announces in its beacon; falls back to the standard channel plan.
    static func centerChannel(primary: Int, band: CWChannelBand, width: Int, ie: [String: Any]) -> (Int, String) {
        if width <= 20 { return (primary, "primary") }
        if band == .band6GHz, let s0 = ie["he6_center_seg0"] as? Int, s0 > 0 {
            let s1 = ie["he6_center_seg1"] as? Int ?? 0
            return (width >= 160 && s1 > 0 ? s1 : s0, "beacon (HE 6 GHz)")
        }
        if width >= 80, let s0 = ie["vht_center_seg0"] as? Int, s0 > 0 {
            let s1 = ie["vht_center_seg1"] as? Int ?? 0
            if width >= 160, s1 > 0, abs(s1 - s0) == 8 { return (s1, "beacon (VHT)") }
            return (s0, "beacon (VHT)")
        }
        if width == 40, let off = ie["ht_secondary_offset"] as? String, off != "none" {
            return (primary + (off == "above" ? 2 : -2), "beacon (HT)")
        }
        switch band {
        case .band5GHz:
            let half = width / 10 - 2
            if let c = centers5[width]?.first(where: { abs($0 - primary) <= half }) { return (c, "channel plan") }
        case .band6GHz:
            let step = width / 5
            return (1 + step * ((primary - 1) / step) + (step - 4) / 2, "channel plan")
        case .band2GHz:
            return (primary <= 7 ? primary + 2 : primary - 2, "guess")
        default: break
        }
        return (primary, "unknown")
    }

    static func generation(_ n: CWNetwork, _ ie: [String: Any], band: CWChannelBand) -> String {
        let f = ie["features"] as? [String] ?? []
        if f.contains("EHT") { return "Wi-Fi 7 (802.11be)" }
        if f.contains("HE") || n.supportsPHYMode(.mode11ax) { return band == .band6GHz ? "Wi-Fi 6E (802.11ax)" : "Wi-Fi 6 (802.11ax)" }
        if f.contains("VHT") || n.supportsPHYMode(.mode11ac) { return "Wi-Fi 5 (802.11ac)" }
        if f.contains("HT") || n.supportsPHYMode(.mode11n) { return "Wi-Fi 4 (802.11n)" }
        if n.supportsPHYMode(.mode11g) || n.supportsPHYMode(.mode11a) { return "802.11a/g" }
        return "802.11b"
    }

    static func phyModes(_ n: CWNetwork) -> [String] {
        let all: [(CWPHYMode, String)] = [(.mode11a, "a"), (.mode11b, "b"), (.mode11g, "g"), (.mode11n, "n"), (.mode11ac, "ac"), (.mode11ax, "ax")]
        return all.filter { n.supportsPHYMode($0.0) }.map { "802.11" + $0.1 }
    }

    static func security(_ n: CWNetwork) -> [String] {
        let all: [(CWSecurity, String)] = [
            (.none, "Open"), (.WEP, "WEP"), (.wpaPersonal, "WPA-Personal"), (.wpaPersonalMixed, "WPA/WPA2-Personal"),
            (.wpa2Personal, "WPA2-Personal"), (.wpa3Personal, "WPA3-Personal"), (.wpa3Transition, "WPA2/WPA3 transition"),
            (.dynamicWEP, "Dynamic WEP"), (.wpaEnterprise, "WPA-Enterprise"), (.wpaEnterpriseMixed, "WPA/WPA2-Enterprise"),
            (.wpa2Enterprise, "WPA2-Enterprise"), (.wpa3Enterprise, "WPA3-Enterprise"), (.OWE, "OWE"), (.oweTransition, "OWE transition"),
        ]
        return all.filter { n.supportsSecurity($0.0) }.map { $0.1 }
    }
}
