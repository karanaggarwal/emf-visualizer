package local.emfvisualizer.probe

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Every nearby network (scan results) plus the connected link.
 * Android throttles app-triggered scans to 4 per 2 minutes unless Developer options →
 * "Wi-Fi scan throttling" is off. Results from scans the OS or other apps run are picked up too.
 * Each ScanResult carries its own timestamp, so only genuinely new observations are logged.
 */
@SuppressLint("MissingPermission")
class WifiCollector(private val ctx: Context) {
    private val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    @Volatile private var running = false
    private val lastSeen = ConcurrentHashMap<String, Long>()          // bssid -> ScanResult.timestamp (µs)
    private val lastMeta = ConcurrentHashMap<String, Pair<Long, Int>>() // bssid -> (ms, signature)
    private val centre = ConcurrentHashMap<String, Int>()              // bssid -> centre MHz, for the link
    private var lastScanCall = 0L
    private var scansOk = 0; private var scansRefused = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { Thread { process() }.start() }
    }

    fun start() {
        running = true
        ctx.registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        Thread({ scanLoop() }, "wifi-scan").start()
        Thread({ linkLoop() }, "wifi-link").start()
    }

    fun stop() { running = false; runCatching { ctx.unregisterReceiver(receiver) } }

    private var invalidLevels = 0
    private fun locationOn() = runCatching { ctx.getSystemService(android.location.LocationManager::class.java).isLocationEnabled }.getOrDefault(true)

    private fun throttled() = Build.VERSION.SDK_INT >= 30 && runCatching { wm.isScanThrottleEnabled }.getOrDefault(true)

    private fun scanLoop() {
        while (running) {
            val r = Hub.rates()
            val th = throttled()
            // With throttling on, 4 scans per 2 min: spread them evenly instead of burning them at once.
            val pace = if (th) maxOf(r.wifiPace, 30.0) else r.wifiPace
            if (!wm.isWifiEnabled && !wm.isScanAlwaysAvailable) Hub.setStatus("wifi", "off")
            else if (!locationOn()) Hub.setStatus("wifi", "location off")   // Android hides scan results
            else {
                @Suppress("DEPRECATION") val ok = runCatching { wm.startScan() }.getOrDefault(false)
                if (ok) scansOk++ else scansRefused++
                Hub.setStatus("wifi", if (th) "throttled" else if (ok) "ok" else "scan retrying")
            }
            lastScanCall = System.currentTimeMillis()
            process() // also catches results from scans other apps or the OS ran
            Thread.sleep((pace * 1000).toLong())
        }
    }

    private fun band(f: Int) = when { f < 2500 -> "2.4 GHz"; f < 5925 -> "5 GHz"; else -> "6 GHz" }
    private fun channel(f: Int) = when {
        f == 2484 -> 14
        f < 2500 -> (f - 2407) / 5
        f < 5925 -> (f - 5000) / 5
        else -> (f - 5950) / 5
    }
    private fun width(cw: Int) = when (cw) { 0 -> 20; 1 -> 40; 2 -> 80; 3 -> 160; 4 -> 160; 5 -> 320; else -> 20 }

    /** Rebuild the raw TLV stream from Android's parsed InformationElement list (API 30+). */
    private fun ieBytes(r: ScanResult): ByteArray? {
        if (Build.VERSION.SDK_INT < 30) return null
        val out = ByteArrayOutputStream()
        for (e in r.informationElements) {
            val buf = e.bytes.duplicate()
            val body = ByteArray(buf.remaining()).also { buf.get(it) }
            if (e.id == 255) { out.write(255); out.write(body.size + 1); out.write(e.idExt) }
            else { out.write(e.id); out.write(body.size.coerceAtMost(255)) }
            out.write(body, 0, if (e.id == 255) body.size else body.size.coerceAtMost(255))
        }
        return out.toByteArray()
    }

    @Synchronized
    private fun process() {
        val results = runCatching { wm.scanResults }.getOrNull() ?: return
        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000
        val nowMs = System.currentTimeMillis()
        for (r in results) {
            val bssid = r.BSSID ?: continue
            if (bssid == "02:00:00:00:00:00") continue
            val ts = r.timestamp
            if ((lastSeen[bssid] ?: -1) >= ts) continue
            // Ignore cached entries older than 2 minutes when we first see them.
            if (lastSeen[bssid] == null && nowUs - ts > 120_000_000) continue
            lastSeen[bssid] = ts
            // Some drivers report level 0 (or -127) for entries carried over without a fresh measurement.
            if (r.level >= -5 || r.level <= -127) { invalidLevels++; continue }
            @Suppress("DEPRECATION") val ssid = r.SSID?.trim('"')?.takeIf { it.isNotEmpty() }
            val f = r.frequency
            val b = band(f)
            val w = width(r.channelWidth)
            val ie = ieBytes(r)?.let { WifiIE.parse(it) } ?: mutableMapOf()
            var cf = f; var src = "primary"
            if (w > 20 && r.centerFreq0 > 0) {
                cf = r.centerFreq0   // centre of the whole channel (first segment for 80+80)
                src = "android (centerFreq0)"
            } else if (w == 40 && ie["ht_secondary_offset"] == "above") { cf = f + 10; src = "beacon (HT)" }
            else if (w == 40 && ie["ht_secondary_offset"] == "below") { cf = f - 10; src = "beacon (HT)" }
            centre[bssid] = cf
            val std = if (Build.VERSION.SDK_INT >= 30) r.wifiStandard else null
            Hub.emit(obj(
                "kind" to "wifi", "id" to bssid, "label" to (ssid ?: "(hidden)"), "band" to b,
                "channel" to channel(f), "width_mhz" to w, "freq_mhz" to cf, "primary_freq_mhz" to f,
                "dbm" to r.level, "bss_stations" to ie["bss_stations"], "bss_util_pct" to ie["bss_utilization_pct"],
                "age_ms" to (nowUs - ts) / 1000, "identified" to true))

            val sig = listOf(ssid, r.capabilities, w, cf, ie["bss_stations"], ie["tpc_tx_power_dbm"]).hashCode()
            val prev = lastMeta[bssid]
            if (prev == null || nowMs - prev.first > 300_000 || (prev.second != sig && nowMs - prev.first > 60_000)) {
                lastMeta[bssid] = nowMs to sig
                val m = mutableMapOf<String, Any?>(
                    "ssid" to ssid, "bssid" to bssid, "capabilities" to r.capabilities,
                    "security" to WifiIE.security(r.capabilities ?: ""),
                    "generation" to WifiIE.generation(std, ie["features"] as? List<*> ?: emptyList<Any>(), b),
                    "wifi_standard_code" to std, "center_channel" to channel(cf), "center_source" to src,
                    "center_freq0_mhz" to r.centerFreq0.takeIf { it > 0 }, "center_freq1_mhz" to r.centerFreq1.takeIf { it > 0 },
                    "ftm_responder_80211mc" to r.is80211mcResponder, "passpoint" to r.isPasspointNetwork,
                    "ie_bytes" to ieBytes(r)?.size)
                if (Build.VERSION.SDK_INT >= 33) {
                    m["ap_mld_mac"] = r.apMldMacAddress?.toString()
                    m["mlo_link_id"] = r.apMloLinkId.takeIf { it >= 0 }
                }
                if (Build.VERSION.SDK_INT >= 35) m["ftm_responder_80211az"] = runCatching { r.is80211azNtbResponder }.getOrNull()
                m.putAll(ie)
                Hub.emit(obj("kind" to "meta", "for" to "wifi", "id" to bssid, "data" to m))
            }
        }
    }

    private fun linkLoop() {
        var lastSig = ""; var lastEmit = 0L; var lastMetaT = 0L
        while (running) {
            val r = Hub.rates()
            @Suppress("DEPRECATION") val wi = runCatching { wm.connectionInfo }.getOrNull()
            val now = System.currentTimeMillis()
            if (wi != null && wi.networkId != -1 && wi.rssi > -127 && wi.rssi < 0) {
                val bssid = wi.bssid?.takeIf { it != "02:00:00:00:00:00" }
                if (bssid != null) {
                    val ssid = wi.ssid?.trim('"')?.takeIf { it != "<unknown ssid>" }
                    val f = wi.frequency
                    val tx = wi.txLinkSpeedMbps; val rx = wi.rxLinkSpeedMbps
                    val sig = "${wi.rssi}|${wi.linkSpeed}|$tx|$rx"
                    val due = now - lastEmit >= r.linkHeartbeat * 1000
                    if ((sig != lastSig && now - lastEmit >= r.linkMinGap * 1000) || due) {
                        lastSig = sig; lastEmit = now
                        Hub.emit(obj(
                            "kind" to "wifi_link", "id" to "link:$bssid", "label" to (ssid ?: "connected"),
                            "band" to band(f), "channel" to channel(f), "freq_mhz" to (centre[bssid] ?: f),
                            "primary_freq_mhz" to f, "dbm" to wi.rssi,
                            "tx_rate_mbps" to tx.takeIf { it > 0 }, "rx_rate_mbps" to rx.takeIf { it > 0 },
                            "link_speed_mbps" to wi.linkSpeed.takeIf { it > 0 }))
                    }
                    if (now - lastMetaT > 15_000) {
                        lastMetaT = now
                        val m = mutableMapOf<String, Any?>("ssid" to ssid, "bssid" to bssid, "frequency_mhz" to f,
                            "link_speed_mbps" to wi.linkSpeed, "tx_link_speed_mbps" to tx, "rx_link_speed_mbps" to rx,
                            "hidden_ssid" to wi.hiddenSSID,
                            "scan_throttle" to if (throttled()) "on (4 scans / 2 min)" else "off",
                            "scans_accepted" to scansOk, "scans_refused" to scansRefused, "scan_entries_without_level" to invalidLevels)
                        if (Build.VERSION.SDK_INT >= 30) {
                            m["wifi_standard_code"] = wi.wifiStandard
                            m["max_supported_tx_mbps"] = wi.maxSupportedTxLinkSpeedMbps
                            m["max_supported_rx_mbps"] = wi.maxSupportedRxLinkSpeedMbps
                        }
                        if (Build.VERSION.SDK_INT >= 31) m["security_type_code"] = wi.currentSecurityType
                        Hub.emit(obj("kind" to "meta", "for" to "wifi_link", "id" to "link:$bssid", "data" to m))
                    }
                }
            }
            Thread.sleep(100)
        }
    }
}
