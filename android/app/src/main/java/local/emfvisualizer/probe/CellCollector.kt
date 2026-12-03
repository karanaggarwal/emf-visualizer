package local.emfvisualizer.probe

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellIdentityNr
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.log10

/**
 * Serving and neighbour cells (LTE, NR, GSM, WCDMA).
 * `dbm` is an estimate of total downlink channel power so cells can be summed with Wi-Fi/BLE:
 * LTE uses the modem's wideband RSSI when it reports one; otherwise RSRP (power of one 15 kHz
 * resource element) + 10·log10(12 × resource blocks), which assumes a fully loaded carrier.
 * The raw RSRP/RSRQ/SINR are logged alongside. The modem refreshes about every 2 s with the
 * screen on and Wi-Fi off (or charging), otherwise about every 10 s.
 */
@SuppressLint("MissingPermission")
class CellCollector(private val ctx: Context) {
    private val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private val lastStamp = ConcurrentHashMap<String, Long>()
    private val lastMeta = ConcurrentHashMap<String, Pair<Long, Int>>()

    fun start() { running = true; Thread({ loop() }, "cell").start() }
    fun stop() { running = false }

    private fun loop() {
        while (running) {
            if (tm.simState != TelephonyManager.SIM_STATE_READY) Hub.setStatus("cell", "no SIM")
            try {
                tm.requestCellInfoUpdate(exec, object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(list: MutableList<CellInfo>) { handle(list) }
                    override fun onError(code: Int, detail: Throwable?) { Hub.setStatus("cell", "error $code") }
                })
            } catch (e: SecurityException) {
                Hub.setStatus("cell", "denied")
            } catch (e: Exception) {
                runCatching { tm.allCellInfo?.let { handle(it) } }
            }
            Thread.sleep((Hub.rates().cellPace * 1000).toLong())
        }
    }

    private val ok = Int.MAX_VALUE
    private fun v(x: Int) = x.takeIf { it != ok }
    private fun r1(x: Double) = Math.round(x * 10) / 10.0

    private fun bandwidthsKhz(): IntArray? = runCatching { tm.serviceState?.cellBandwidths }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun stamp(c: CellInfo): Long =
        if (Build.VERSION.SDK_INT >= 30) c.timestampMillis else @Suppress("DEPRECATION") (c.timeStamp / 1_000_000)

    private fun handle(list: List<CellInfo>) {
        if (list.isEmpty()) { if (Hub.status["cell"] == null || Hub.status["cell"] == "ok") Hub.setStatus("cell", "no cells"); return }
        Hub.setStatus("cell", "ok")
        val op = tm.networkOperatorName?.takeIf { it.isNotEmpty() }
        val bws = bandwidthsKhz()
        for (c in list) {
            val rec = when (c) {
                is CellInfoLte -> lte(c, op, bws)
                is CellInfoNr -> nr(c, op, bws)
                is CellInfoGsm -> gsm(c, op)
                is CellInfoWcdma -> wcdma(c, op)
                else -> null
            } ?: continue
            val (sample, meta) = rec
            val id = sample.getString("id")
            val ts = stamp(c)
            if (lastStamp[id] == ts) continue
            lastStamp[id] = ts
            sample.put("registered", c.isRegistered)
            sample.put("age_ms", (android.os.SystemClock.elapsedRealtime() - ts).coerceAtLeast(0))
            Hub.emit(sample)
            val sig = meta.toString().hashCode()
            val now = System.currentTimeMillis()
            val prev = lastMeta[id]
            if (prev == null || (prev.second != sig && now - prev.first > 60_000) || now - prev.first > 300_000) {
                lastMeta[id] = now to sig
                meta["registered"] = c.isRegistered
                if (Build.VERSION.SDK_INT >= 28) meta["connection_status"] = when (c.cellConnectionStatus) {
                    1 -> "primary serving"; 2 -> "secondary serving (carrier aggregation)"; 0 -> "none"; else -> "unknown" }
                Hub.emit(obj("kind" to "meta", "for" to "cell", "id" to id, "data" to meta))
            }
        }
    }

    private fun lte(c: CellInfoLte, op: String?, bws: IntArray?): Pair<org.json.JSONObject, MutableMap<String, Any?>>? {
        val idn = c.cellIdentity; val ss = c.cellSignalStrength
        val earfcn = v(idn.earfcn) ?: return null
        val pci = v(idn.pci)
        val rsrp = v(ss.rsrp) ?: return null
        val rssi = v(ss.rssi)
        val bandNo = (if (Build.VERSION.SDK_INT >= 30) idn.bands.firstOrNull() else null) ?: Arfcn.lteBand(earfcn)
        val bwKhz = v(idn.bandwidth) ?: if (c.isRegistered) bws?.firstOrNull() else null
        val nrb = when (bwKhz) { null -> 50; 1400 -> 6; 3000 -> 15; else -> bwKhz / 200 }
        val (dbm, method) = if (rssi != null && rssi in -120..-10) rssi.toDouble() to "LTE RSSI (wideband, from modem)"
            else r1(rsrp + 10 * log10(12.0 * nrb)) to "RSRP + 10·log10(12×$nrb RB)${if (bwKhz == null) " (bandwidth assumed 10 MHz)" else ""}"
        val f = Arfcn.lteDl(earfcn)
        val label = "LTE ${bandNo?.let { "B$it" } ?: ""} · PCI ${pci ?: "?"}" + if (c.isRegistered) " · ${op ?: "serving"}" else ""
        val s = obj("kind" to "cell", "id" to "lte:$earfcn:${pci ?: "x"}", "label" to label,
            "band" to "LTE ${bandNo?.let { "B$it" } ?: "?"}", "channel" to earfcn, "rat" to "LTE",
            "freq_mhz" to f, "width_mhz" to bwKhz?.let { it / 1000.0 }, "dbm" to dbm, "dbm_method" to method,
            "rsrp_dbm" to rsrp, "rsrq_db" to v(ss.rsrq), "rssi_dbm" to rssi, "sinr_db" to v(ss.rssnr)?.let { it / 10.0 },
            "cqi" to v(ss.cqi), "timing_advance" to v(ss.timingAdvance), "level" to ss.level)
        val m = mutableMapOf<String, Any?>("rat" to "LTE", "earfcn" to earfcn, "pci" to pci, "band" to bandNo,
            "bands" to if (Build.VERSION.SDK_INT >= 30) idn.bands.toList() else null,
            "dl_freq_mhz" to f, "ul_freq_mhz" to Arfcn.lteUl(earfcn), "bandwidth_khz" to bwKhz,
            "ci" to v(idn.ci), "tac" to v(idn.tac), "mcc" to idn.mccString, "mnc" to idn.mncString,
            "operator" to (idn.operatorAlphaLong?.toString() ?: if (c.isRegistered) op else null),
            "timing_advance_note" to v(ss.timingAdvance)?.let { "≈ ${Math.round(it * 78.12)} m to the tower (TA × 78 m)" },
            "dbm_method" to method)
        return s to m
    }

    private fun nr(c: CellInfoNr, op: String?, bws: IntArray?): Pair<org.json.JSONObject, MutableMap<String, Any?>>? {
        val idn = c.cellIdentity as CellIdentityNr; val ss = c.cellSignalStrength as CellSignalStrengthNr
        val arfcn = v(idn.nrarfcn) ?: return null
        val pci = v(idn.pci)
        val rsrp = v(ss.ssRsrp) ?: v(ss.csiRsrp) ?: return null
        val f = Arfcn.nrDl(arfcn)
        val bandNo = (if (Build.VERSION.SDK_INT >= 30) idn.bands.firstOrNull() else null)
        val bwKhz = if (c.isRegistered) bws?.lastOrNull() else null
        // RB count: 15 kHz SCS below 3 GHz, 30 kHz above (typical FR1 deployments).
        val scs = if (f < 3000) 15 else 30
        val nrb = if (bwKhz != null) (bwKhz * 0.9 / (12 * scs)).toInt().coerceAtLeast(11) else if (f < 3000) 106 else 273
        val dbm = r1(rsrp + 10 * log10(12.0 * nrb))
        val method = "SS-RSRP + 10·log10(12×$nrb RB)${if (bwKhz == null) " (bandwidth assumed ${if (f < 3000) 20 else 100} MHz)" else ""}"
        val label = "5G ${bandNo?.let { "n$it" } ?: ""} · PCI ${pci ?: "?"}" + if (c.isRegistered) " · ${op ?: "serving"}" else ""
        val s = obj("kind" to "cell", "id" to "nr:$arfcn:${pci ?: "x"}", "label" to label,
            "band" to "5G ${bandNo?.let { "n$it" } ?: "NR"}", "channel" to arfcn, "rat" to "NR",
            "freq_mhz" to r1(f), "width_mhz" to bwKhz?.let { it / 1000.0 }, "dbm" to dbm, "dbm_method" to method,
            "rsrp_dbm" to rsrp, "rsrq_db" to v(ss.ssRsrq), "sinr_db" to v(ss.ssSinr),
            "csi_rsrp_dbm" to v(ss.csiRsrp), "csi_sinr_db" to v(ss.csiSinr), "level" to ss.level,
            "timing_advance_us" to if (Build.VERSION.SDK_INT >= 34) v(ss.timingAdvanceMicros) else null)
        val m = mutableMapOf<String, Any?>("rat" to "NR (5G)", "nrarfcn" to arfcn, "pci" to pci, "band" to bandNo,
            "bands" to if (Build.VERSION.SDK_INT >= 30) idn.bands.toList() else null, "dl_freq_mhz" to r1(f),
            "nci" to idn.nci.takeIf { it != Long.MAX_VALUE }, "tac" to v(idn.tac), "mcc" to idn.mccString, "mnc" to idn.mncString,
            "operator" to (idn.operatorAlphaLong?.toString() ?: if (c.isRegistered) op else null),
            "ss_rsrq_db" to v(ss.ssRsrq), "csi_rsrq_db" to v(ss.csiRsrq),
            "csi_cqi" to if (Build.VERSION.SDK_INT >= 31) ss.csiCqiReport else null, "dbm_method" to method)
        return s to m
    }

    private fun gsm(c: CellInfoGsm, op: String?): Pair<org.json.JSONObject, MutableMap<String, Any?>>? {
        val idn = c.cellIdentity; val ss = c.cellSignalStrength
        val arfcn = v(idn.arfcn) ?: return null
        val dbm = (if (Build.VERSION.SDK_INT >= 30) v(ss.rssi) else null) ?: v(ss.dbm) ?: return null
        val f = Arfcn.gsmDl(arfcn)
        val s = obj("kind" to "cell", "id" to "gsm:$arfcn:${v(idn.bsic) ?: "x"}",
            "label" to "2G GSM · ARFCN $arfcn" + if (c.isRegistered) " · ${op ?: "serving"}" else "",
            "band" to if (f > 1700) "GSM 1800" else "GSM 900", "channel" to arfcn, "rat" to "GSM", "freq_mhz" to f,
            "width_mhz" to 0.2, "dbm" to dbm, "dbm_method" to "GSM RSSI", "ber" to v(ss.bitErrorRate),
            "timing_advance" to v(ss.timingAdvance), "level" to ss.level)
        val m = mutableMapOf<String, Any?>("rat" to "GSM", "arfcn" to arfcn, "bsic" to v(idn.bsic), "lac" to v(idn.lac),
            "cid" to v(idn.cid), "mcc" to idn.mccString, "mnc" to idn.mncString, "dl_freq_mhz" to f)
        return s to m
    }

    private fun wcdma(c: CellInfoWcdma, op: String?): Pair<org.json.JSONObject, MutableMap<String, Any?>>? {
        val idn = c.cellIdentity; val ss = c.cellSignalStrength
        val uarfcn = v(idn.uarfcn) ?: return null
        val rscp = v(ss.dbm) ?: return null
        val ecno = if (Build.VERSION.SDK_INT >= 30) v(ss.ecNo) else null
        val dbm = if (ecno != null && ecno in -30..0) rscp - ecno else rscp
        val f = uarfcn / 5.0
        val s = obj("kind" to "cell", "id" to "wcdma:$uarfcn:${v(idn.psc) ?: "x"}",
            "label" to "3G WCDMA · PSC ${v(idn.psc) ?: "?"}" + if (c.isRegistered) " · ${op ?: "serving"}" else "",
            "band" to "UMTS", "channel" to uarfcn, "rat" to "WCDMA", "freq_mhz" to f, "width_mhz" to 5,
            "dbm" to dbm, "dbm_method" to if (ecno != null) "RSCP − Ec/No (≈ carrier RSSI)" else "RSCP",
            "rscp_dbm" to rscp, "ecno_db" to ecno, "level" to ss.level)
        val m = mutableMapOf<String, Any?>("rat" to "WCDMA", "uarfcn" to uarfcn, "psc" to v(idn.psc), "lac" to v(idn.lac),
            "cid" to v(idn.cid), "mcc" to idn.mccString, "mnc" to idn.mncString, "dl_freq_mhz" to f)
        return s to m
    }
}

/** 3GPP channel number → frequency (TS 36.101 §5.7.3, TS 38.104 §5.4.2, TS 45.005). */
object Arfcn {
    // band, F_DL_low, N_Offs-DL, N_DL range end, F_UL_low (0 = TDD/SDL), N_Offs-UL
    private val lte = listOf(
        intArrayOf(1, 21100, 0, 599, 19200, 18000), intArrayOf(2, 19300, 600, 1199, 18500, 18600),
        intArrayOf(3, 18050, 1200, 1949, 17100, 19200), intArrayOf(4, 21100, 1950, 2399, 17100, 19950),
        intArrayOf(5, 8690, 2400, 2649, 8240, 20400), intArrayOf(7, 26200, 2750, 3449, 25000, 20750),
        intArrayOf(8, 9250, 3450, 3799, 8800, 21450), intArrayOf(12, 7290, 5010, 5179, 6990, 23010),
        intArrayOf(13, 7460, 5180, 5279, 7770, 23180), intArrayOf(14, 7580, 5280, 5379, 7880, 23280),
        intArrayOf(17, 7340, 5730, 5849, 7040, 23730), intArrayOf(18, 8600, 5850, 5999, 8150, 23850),
        intArrayOf(19, 8750, 6000, 6149, 8300, 24000), intArrayOf(20, 7910, 6150, 6449, 8320, 24150),
        intArrayOf(25, 19300, 8040, 8689, 18500, 26040), intArrayOf(26, 8590, 8690, 9039, 8140, 26690),
        intArrayOf(28, 7580, 9210, 9659, 7030, 27210), intArrayOf(29, 7170, 9660, 9769, 0, 0),
        intArrayOf(30, 23500, 9770, 9869, 23050, 27660), intArrayOf(32, 14520, 9920, 10359, 0, 0),
        intArrayOf(38, 25700, 37750, 38249, 0, 0), intArrayOf(39, 18800, 38250, 38649, 0, 0),
        intArrayOf(40, 23000, 38650, 39649, 0, 0), intArrayOf(41, 24960, 39650, 41589, 0, 0),
        intArrayOf(42, 34000, 41590, 43589, 0, 0), intArrayOf(43, 36000, 43590, 45589, 0, 0),
        intArrayOf(46, 51500, 46790, 54539, 0, 0), intArrayOf(48, 35500, 55240, 56739, 0, 0),
        intArrayOf(66, 21100, 66436, 67335, 17100, 131972), intArrayOf(71, 6170, 68586, 68935, 6630, 133122))

    private fun row(n: Int) = lte.firstOrNull { n >= it[2] && n <= it[3] }
    fun lteBand(n: Int): Int? = row(n)?.get(0)
    fun lteDl(n: Int): Double? = row(n)?.let { (it[1] + (n - it[2])) / 10.0 }
    fun lteUl(n: Int): Double? = row(n)?.takeIf { it[4] > 0 }?.let { (it[4] + (n - it[2])) / 10.0 }

    fun nrDl(n: Int): Double = when {
        n < 600000 -> n * 0.005
        n < 2016667 -> 3000 + 0.015 * (n - 600000)
        else -> 24250.08 + 0.06 * (n - 2016667)
    }

    fun gsmDl(n: Int): Double = when (n) {
        in 0..124 -> 935.0 + 0.2 * n
        in 128..251 -> 869.2 + 0.2 * (n - 128)
        in 512..885 -> 1805.2 + 0.2 * (n - 512)
        in 975..1023 -> 935.0 + 0.2 * (n - 1024)
        else -> 0.0
    }.let { Math.round(it * 10) / 10.0 }
}
