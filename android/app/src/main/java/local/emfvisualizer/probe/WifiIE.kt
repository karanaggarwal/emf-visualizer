package local.emfvisualizer.probe

/**
 * Port of mac/EMFProbe/WiFiIE.swift: decodes the raw 802.11 information elements an AP broadcasts
 * (channel layout, security suites, load, transmit power, WPS maker/model). Output keys match the Mac.
 */
object WifiIE {
    val names = mapOf(
        0 to "SSID", 1 to "Supported Rates", 3 to "DS Parameter Set", 5 to "Traffic Indication Map", 7 to "Country",
        11 to "BSS Load", 32 to "Power Constraint", 35 to "TPC Report", 42 to "ERP Information", 45 to "HT Capabilities",
        48 to "RSN (security)", 50 to "Extended Supported Rates", 54 to "Mobility Domain (802.11r)",
        59 to "Supported Operating Classes", 61 to "HT Operation", 70 to "RM Enabled Capabilities (802.11k)",
        74 to "Overlapping BSS Scan Parameters", 107 to "Interworking (Hotspot 2.0)", 108 to "Advertisement Protocol",
        111 to "Roaming Consortium", 127 to "Extended Capabilities", 191 to "VHT Capabilities", 192 to "VHT Operation",
        195 to "Transmit Power Envelope", 199 to "Operating Mode Notification", 201 to "Reduced Neighbor Report",
        221 to "Vendor Specific", 255 to "Extension")
    val extNames = mapOf(
        35 to "HE Capabilities (Wi-Fi 6)", 36 to "HE Operation (Wi-Fi 6)", 38 to "MU EDCA Parameter Set",
        39 to "Spatial Reuse Parameter Set", 59 to "HE 6 GHz Band Capabilities", 106 to "EHT Operation (Wi-Fi 7)",
        107 to "Multi-Link (Wi-Fi 7 MLO)", 108 to "EHT Capabilities (Wi-Fi 7)")
    val ouis = mapOf(
        "00:50:f2" to "Microsoft / WFA (WPA, WMM, WPS)", "50:6f:9a" to "Wi-Fi Alliance", "00:10:18" to "Broadcom",
        "00:90:4c" to "Broadcom (Epigram)", "00:03:7f" to "Qualcomm Atheros", "8c:fd:f0" to "Qualcomm",
        "00:0c:43" to "MediaTek (Ralink)", "00:0c:e7" to "MediaTek", "00:e0:4c" to "Realtek", "00:17:f2" to "Apple",
        "00:13:92" to "Ruckus", "00:0b:86" to "Aruba", "00:40:96" to "Cisco", "00:1a:11" to "Google", "f4:f5:e8" to "Google",
        "00:26:86" to "Quantenna", "00:a0:f8" to "Zebra/Symbol", "00:15:6d" to "Ubiquiti", "00:27:22" to "Ubiquiti",
        "00:14:6c" to "Netgear", "00:1d:0f" to "TP-Link", "48:5d:36" to "Verizon", "00:00:f0" to "Samsung",
        "00:12:fb" to "Samsung", "00:1e:42" to "Teltonika", "00:22:6c" to "Linksys", "40:a5:ef" to "Huawei",
        "00:e0:fc" to "Huawei", "00:a0:40" to "Apple", "88:d7:f6" to "ASUS", "00:00:0c" to "Cisco")
    val ciphers = mapOf(1 to "WEP-40", 2 to "TKIP", 4 to "CCMP-128 (AES)", 5 to "WEP-104", 6 to "BIP-CMAC-128",
        8 to "GCMP-128", 9 to "GCMP-256", 10 to "CCMP-256", 11 to "BIP-GMAC-128", 12 to "BIP-GMAC-256", 13 to "BIP-CMAC-256")
    val akms = mapOf(1 to "802.1X (Enterprise)", 2 to "PSK (WPA2-Personal)", 3 to "FT-802.1X", 4 to "FT-PSK",
        5 to "802.1X-SHA256", 6 to "PSK-SHA256", 8 to "SAE (WPA3-Personal)", 9 to "FT-SAE",
        11 to "802.1X Suite-B", 12 to "802.1X Suite-B-192", 18 to "OWE (Enhanced Open)",
        24 to "SAE-EXT-KEY (WPA3)", 25 to "FT-SAE-EXT-KEY")

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xff
    private fun oui(b: ByteArray, at: Int) = "%02x:%02x:%02x".format(u(b, at), u(b, at + 1), u(b, at + 2))
    private fun hexOf(b: ByteArray, s: Int, e: Int) = (s until e).joinToString("") { "%02x".format(u(b, it)) }

    /** `b` is the raw TLV stream (id, len, body)… */
    fun parse(b: ByteArray): MutableMap<String, Any?> {
        val out = mutableMapOf<String, Any?>()
        val elements = mutableListOf<Map<String, Any?>>()
        val vendors = mutableListOf<String>()
        val flags = mutableListOf<String>()
        val rates = mutableListOf<Double>()
        var i = 0
        while (i + 2 <= b.size) {
            val id = u(b, i); val len = u(b, i + 1); val s = i + 2; val e = s + len
            if (e > b.size) break
            val body = b.copyOfRange(s, e)
            var name = names[id] ?: "Element $id"
            val entry = mutableMapOf<String, Any?>("id" to id, "len" to len)
            when (id) {
                1, 50 -> for (k in body.indices) rates.add((u(body, k) and 0x7f) / 2.0)
                3 -> if (len >= 1) out["ds_channel"] = u(body, 0)
                7 -> if (len >= 3) {
                    out["country_ie"] = String(body, 0, 2, Charsets.US_ASCII)
                    val limits = mutableListOf<Map<String, Int>>()
                    var k = 3
                    while (k + 3 <= len) {
                        if (u(body, k) <= 200) limits.add(mapOf("first_channel" to u(body, k), "channels" to u(body, k + 1), "max_tx_dbm" to body[k + 2].toInt()))
                        k += 3
                    }
                    if (limits.isNotEmpty()) out["country_power_limits"] = limits
                }
                11 -> if (len >= 5) {
                    out["bss_stations"] = u(body, 0) or (u(body, 1) shl 8)
                    out["bss_utilization_pct"] = Math.round(u(body, 2) / 255.0 * 1000) / 10.0
                    out["bss_admission_capacity"] = u(body, 3) or (u(body, 4) shl 8)
                }
                32 -> if (len >= 1) out["power_constraint_db"] = u(body, 0)
                35 -> if (len >= 2) { out["tpc_tx_power_dbm"] = body[0].toInt(); out["tpc_link_margin_db"] = body[1].toInt() }
                45 -> {
                    flags.add("HT")
                    if (len >= 2) { out["ht_40mhz_capable"] = (u(body, 0) and 0x02) != 0; out["ht_short_gi_20"] = (u(body, 0) and 0x20) != 0 }
                    if (len >= 7) out["ht_spatial_streams"] = (3 until 7).count { body[it].toInt() != 0 }
                }
                48 -> parseRSN(body, out)
                54 -> flags.add("802.11r fast roaming")
                61 -> if (len >= 2) {
                    out["ht_primary_channel"] = u(body, 0)
                    val off = u(body, 1) and 0x03
                    out["ht_secondary_offset"] = if (off == 1) "above" else if (off == 3) "below" else "none"
                }
                70 -> flags.add("802.11k neighbor reports")
                107 -> flags.add("Hotspot 2.0 / Passpoint")
                127 -> if (len >= 3 && (u(body, 2) and 0x08) != 0) flags.add("802.11v BSS transition")
                191 -> {
                    flags.add("VHT")
                    if (len >= 6) {
                        val map = u(body, 4) or (u(body, 5) shl 8)
                        out["vht_spatial_streams"] = (0 until 8).count { (map shr (it * 2)) and 3 != 3 }
                    }
                }
                192 -> if (len >= 3) {
                    out["vht_width_code"] = u(body, 0); out["vht_center_seg0"] = u(body, 1); out["vht_center_seg1"] = u(body, 2)
                }
                195 -> if (len >= 2) {
                    val count = u(body, 0) and 0x07
                    out["tpe_max_eirp_dbm"] = (0..count).mapNotNull { k -> if (k + 1 < len) body[k + 1].toInt() / 2.0 else null }
                }
                221 -> if (len >= 3) {
                    val o = oui(body, 0)
                    var v = "$o ${ouis[o] ?: "unknown"}"
                    if (o == "00:50:f2" && len >= 4) when (u(body, 3)) {
                        1 -> v += " · WPA (legacy)"
                        2 -> v += " · WMM (QoS)"
                        4 -> { v += " · WPS"; parseWPS(body.copyOfRange(4, len), out) }
                    }
                    if (o == "50:6f:9a" && len >= 4) v += " · type 0x%02x".format(u(body, 3))
                    vendors.add(v)
                    name = "Vendor: " + (ouis[o] ?: o)
                }
                255 -> if (len >= 1) {
                    val ext = u(body, 0)
                    entry["ext"] = ext
                    name = extNames[ext] ?: "Extension $ext"
                    when (ext) {
                        35 -> flags.add("HE")
                        36 -> parseHEOperation(body.copyOfRange(1, len), out)
                        106, 108 -> if ("EHT" !in flags) flags.add("EHT")
                        107 -> flags.add("Multi-Link (MLO)")
                    }
                }
            }
            entry["name"] = name
            entry["hex"] = hexOf(b, s, e)
            elements.add(entry)
            i = e
        }
        if (rates.isNotEmpty()) out["legacy_rates_mbps"] = rates
        if (vendors.isNotEmpty()) out["vendor_elements"] = vendors
        out["features"] = flags
        out["elements"] = elements
        return out
    }

    private fun parseRSN(b: ByteArray, out: MutableMap<String, Any?>) {
        if (b.size < 8) return
        var k = 2
        fun suite(): Int? { if (k + 4 > b.size) return null; val v = u(b, k + 3); k += 4; return v }
        fun count(): Int { if (k + 2 > b.size) return 0; val v = u(b, k) or (u(b, k + 1) shl 8); k += 2; return v }
        suite()?.let { out["rsn_group_cipher"] = ciphers[it] ?: "suite $it" }
        val pw = mutableListOf<String>()
        repeat(count()) { suite()?.let { s -> pw.add(ciphers[s] ?: "suite $s") } }
        out["rsn_pairwise_ciphers"] = pw
        val ak = mutableListOf<String>()
        repeat(count()) { suite()?.let { s -> ak.add(akms[s] ?: "AKM $s") } }
        out["rsn_akms"] = ak
        if (k + 2 <= b.size) {
            val cap = u(b, k) or (u(b, k + 1) shl 8)
            out["rsn_mfp"] = if (cap and 0x40 != 0) "required" else if (cap and 0x80 != 0) "capable" else "off"
        }
    }

    private fun parseWPS(b: ByteArray, out: MutableMap<String, Any?>) {
        var k = 0
        val wps = mutableMapOf<String, String>()
        val keys = mapOf(0x1021 to "manufacturer", 0x1023 to "model_name", 0x1024 to "model_number", 0x1011 to "device_name")
        while (k + 4 <= b.size) {
            val t = (u(b, k) shl 8) or u(b, k + 1); val l = (u(b, k + 2) shl 8) or u(b, k + 3)
            if (k + 4 + l > b.size) break
            keys[t]?.let { key ->
                val s = String(b, k + 4, l, Charsets.UTF_8).trim { it.isWhitespace() || it.isISOControl() }
                if (s.isNotEmpty()) wps[key] = s
            }
            if (t == 0x1044 && l >= 1) wps["state"] = if (u(b, k + 4) == 2) "configured" else "not configured"
            k += 4 + l
        }
        if (wps.isNotEmpty()) out["wps"] = wps
    }

    private fun parseHEOperation(b: ByteArray, out: MutableMap<String, Any?>) {
        if (b.size < 6) return
        out["he_bss_color"] = u(b, 3) and 0x3f
        var k = 6
        if (u(b, 1) and 0x40 != 0) k += 3
        if (u(b, 1) and 0x80 != 0) k += 1
        if (u(b, 2) and 0x02 != 0 && k + 5 <= b.size) {
            out["he6_primary_channel"] = u(b, k)
            out["he6_width_code"] = u(b, k + 1) and 0x03
            out["he6_center_seg0"] = u(b, k + 2)
            out["he6_center_seg1"] = u(b, k + 3)
        }
    }

    fun generation(standard: Int?, features: List<*>, band: String): String = when {
        "EHT" in features || standard == 8 -> "Wi-Fi 7 (802.11be)"
        "HE" in features || standard == 6 -> if (band == "6 GHz") "Wi-Fi 6E (802.11ax)" else "Wi-Fi 6 (802.11ax)"
        "VHT" in features || standard == 5 -> "Wi-Fi 5 (802.11ac)"
        "HT" in features || standard == 4 -> "Wi-Fi 4 (802.11n)"
        standard == 1 -> "802.11a/b/g (legacy)"
        else -> "unknown"
    }

    /** Android's ScanResult.capabilities looks like "[WPA2-PSK-CCMP][RSN-SAE-CCMP][ESS][WPS]". */
    fun security(caps: String): List<String> {
        val out = mutableListOf<String>()
        if ("SAE" in caps && "PSK" in caps) out.add("WPA2/WPA3 transition")
        else if ("SAE" in caps) out.add("WPA3-Personal")
        else if ("PSK" in caps) out.add(if ("WPA-" in caps && "WPA2" !in caps && "RSN" !in caps) "WPA-Personal" else "WPA2-Personal")
        if ("EAP" in caps) out.add(if ("SUITE_B_192" in caps || "EAP_SUITE_B" in caps) "WPA3-Enterprise 192-bit" else "WPA2/WPA3-Enterprise")
        if ("OWE" in caps) out.add("OWE")
        if ("WEP" in caps) out.add("WEP")
        if (out.isEmpty()) out.add("Open")
        return out
    }
}
