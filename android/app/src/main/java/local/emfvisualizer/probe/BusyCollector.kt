package local.emfvisualizer.probe

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager

/**
 * How busy the connected Wi-Fi channel is, counting anything on the air: other Wi-Fi traffic,
 * microwave ovens, baby monitors, cameras. It comes from the Wi-Fi chip's clear-channel-assessment
 * (CCA) counter, which Android only exposes inside `dumpsys wifi` (WifiMetrics'
 * mWifiUsabilityStatsEntriesRingBuffer, one entry every ~3 s while connected). Reading that needs
 * the DUMP permission, which a normal install can't get but adb can grant to this app:
 *   adb shell pm grant local.emfvisualizer.probe android.permission.DUMP
 * Only the connected channel is covered; the chip doesn't report other channels.
 */
class BusyCollector(private val ctx: Context) {
    @Volatile private var running = false
    private var lastTs = -1L
    private val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val num = Regex("([a-z_0-9]+)=(-?[0-9]+)(?=[,\\s]|$)")

    fun start() { running = true; Thread({ loop() }, "wifi-busy").start() }
    fun stop() { running = false }

    private fun loop() {
        while (running) {
            if (ctx.checkSelfPermission("android.permission.DUMP") != PackageManager.PERMISSION_GRANTED) {
                Hub.setStatus("busy", "needs USB grant")
                Thread.sleep(10_000); continue
            }
            try { read() } catch (e: Exception) { Hub.setStatus("busy", "error: ${e.message?.take(60)}") }
            Thread.sleep(when (Hub.currentMode()) { "saver" -> 15_000L; "normal" -> 5_000L; else -> 3_000L })
        }
    }

    private fun read() {
        val p = ProcessBuilder("dumpsys", "wifi").redirectErrorStream(true).start()
        val entries = ArrayList<Map<String, Long>>()
        var denied = false
        try {
            p.inputStream.bufferedReader().use { r ->
                var inRing = false
                while (true) {
                    val l = r.readLine() ?: break
                    if (l.startsWith("Permission Denial")) { denied = true; break }
                    if (!inRing) { if (l.contains("mWifiUsabilityStatsEntriesRingBuffer")) inRing = true; continue }
                    if (!l.startsWith("timestamp_ms=")) break   // end of the section: stop reading the rest of the dump
                    entries += num.findAll(l).mapNotNull { m -> m.groupValues[2].toLongOrNull()?.let { m.groupValues[1] to it } }.toMap()
                }
            }
        } finally { p.destroy() }
        if (denied) { Hub.setStatus("busy", "denied"); return }
        // busy % = Δ busy time / Δ radio-on time on this channel, between the newest entry and an older one.
        // With the screen off the radio only listens ~35 ms per 5 s, so walk back (up to 60 s) until the
        // window holds at least 300 ms of listening; stop at a counter reset (reconnect).
        val valid = entries.filter { (it["total_radio_on_freq_time_ms"] ?: 0) > 0 }
        if (valid.size < 2) { Hub.setStatus("busy", if (entries.isEmpty()) "no data" else "not connected"); return }
        val b = valid.last()
        val ts = b["timestamp_ms"] ?: return
        if (ts == lastTs) return
        val on = { e: Map<String, Long> -> e["total_radio_on_freq_time_ms"] ?: 0 }
        val cca = { e: Map<String, Long> -> e["total_cca_busy_freq_time_ms"] ?: 0 }
        var a: Map<String, Long>? = null
        for (i in valid.size - 2 downTo 0) {
            val e = valid[i]; val next = valid[i + 1]
            if (on(e) > on(next) || cca(e) > cca(next)) break              // reset between e and next
            if (ts - (e["timestamp_ms"] ?: 0) > 60_000) break
            a = e
            if (on(b) - on(e) >= 300) break
        }
        if (a == null) return
        val dOn = on(b) - on(a)
        val dBusy = cca(b) - cca(a)
        if (dOn < 100) return   // not enough listening time yet; try again next round
        lastTs = ts
        val pct = (100.0 * dBusy / dOn).coerceIn(0.0, 100.0)
        @Suppress("DEPRECATION") val wi = wm.connectionInfo
        val f = wi?.frequency?.takeIf { it > 0 }
        val ch = f?.let { if (it == 2484) 14 else if (it < 2500) (it - 2407) / 5 else if (it < 5925) (it - 5000) / 5 else (it - 5950) / 5 }
        @Suppress("DEPRECATION") val ssid = wi?.ssid?.trim('"')?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
        Hub.setStatus("busy", "ok")
        Hub.emit(obj("kind" to "wifi_busy", "id" to "busy:${wi?.bssid ?: "link"}",
            "label" to "Wi-Fi channel busy" + (ch?.let { " · ch $it" } ?: "") + (ssid?.let { " ($it)" } ?: ""),
            "value" to Math.round(pct * 10) / 10.0, "unit" to "%", "freq_mhz" to f,
            "window_ms" to dOn, "busy_ms" to dBusy, "span_s" to Math.round((ts - (a["timestamp_ms"] ?: ts)) / 100.0) / 10.0,
            "note" to "Share of time the connected channel was occupied by anything (Wi-Fi or not), from the Wi-Fi chip's CCA counter."))
    }
}
