package local.emfvisualizer.probe

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Builds a JSONObject from pairs, skipping nulls. Lists and maps become JSON arrays/objects. */
fun obj(vararg pairs: Pair<String, Any?>): JSONObject {
    val o = JSONObject()
    for ((k, v) in pairs) if (v != null) o.put(k, jsonify(v))
    return o
}

fun jsonify(v: Any?): Any? = when (v) {
    null -> null
    is JSONObject, is JSONArray -> v
    is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> if (x != null) o.put(k.toString(), jsonify(x)) } }
    is Collection<*> -> JSONArray().also { a -> v.forEach { a.put(jsonify(it)) } }
    is IntArray -> JSONArray().also { a -> v.forEach { a.put(it) } }
    is Double -> if (v.isFinite()) v else null
    is Float -> if (v.isFinite()) v.toDouble() else null
    else -> v
}

fun hex(b: ByteArray?): String = b?.joinToString("") { "%02x".format(it) } ?: ""

/**
 * Central log + broadcast point, same shape as the Mac app's Hub:
 * every record gets `t` (epoch seconds, ms resolution), `device`, and the current position tag.
 */
object Hub {
    data class Rates(val linkMinGap: Double, val linkHeartbeat: Double, val bleGap: Double,
                     val wifiPace: Double, val cellPace: Double, val gnssGap: Double, val magWindow: Double)

    lateinit var home: File
    lateinit var logFile: File
    private var writer: BufferedWriter? = null
    private val lock = Any()
    private val clients = CopyOnWriteArrayList<OutputStream>()
    private val sender = Executors.newSingleThreadExecutor()
    val status = ConcurrentHashMap<String, String>()
    @Volatile var pos: JSONObject? = null; private set
    @Volatile var started = 0.0
    @Volatile private var mode = "max"
    private lateinit var appCtx: Context
    var rows = 0L; private set

    val logsDir: File get() = File(home, "logs")

    fun start(ctx: Context) {
        synchronized(lock) {
            if (writer != null) return
            appCtx = ctx.applicationContext
            home = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            logsDir.mkdirs()
            mode = prefs().getString("scanMode", "max") ?: "max"
            started = System.currentTimeMillis() / 1000.0
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            logFile = File(logsDir, "session-$stamp.ndjson")
            writer = BufferedWriter(FileWriter(logFile, true))
        }
        emit(obj("kind" to "meta", "for" to "session", "id" to "android", "data" to obj(
            "manufacturer" to Build.MANUFACTURER, "model" to Build.MODEL, "device" to Build.DEVICE,
            "android" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT,
            "soc" to (if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else null),
            "note" to "Phone RSSI is power at the phone's own antenna port; expect ±5–10 dB between phone models.")))
    }

    fun stop() {
        synchronized(lock) { writer?.flush(); writer?.close(); writer = null }
        for (c in clients) runCatching { c.close() }
        clients.clear()
    }

    private fun prefs() = appCtx.getSharedPreferences("emf", Context.MODE_PRIVATE)

    /** Latest reading per source, so the home-screen widget can rank sources without HTTP. */
    data class Latest(val kind: String, val label: String, val band: String?, val dbm: Double, val freq: Double, val t: Long)
    private val latest = ConcurrentHashMap<String, Latest>()
    /** Milliseconds before a source stops counting as "now" (same values as the dashboard). */
    private val stale = mapOf("wifi" to 30_000L, "ble" to 8_000L, "bt_classic" to 4_000L, "wifi_link" to 3_000L, "cell" to 25_000L, "gnss" to 10_000L)
    val isRunning: Boolean get() = writer != null

    /** Estimated power density (µW/m²), far-field S = P·4π/λ² with a 0 dBi antenna, as on the dashboard. */
    fun uwm2(dbm: Double, freqMHz: Double): Double {
        val lambda = 299_792_458.0 / (freqMHz * 1e6)
        return Math.pow(10.0, dbm / 10) / 1000 * 4 * Math.PI / (lambda * lambda) * 1e6
    }

    /** Fresh sources, strongest first by estimated power density. Skips the connected link (the scan already lists it). */
    fun ranked(): List<Latest> {
        val now = System.currentTimeMillis()
        latest.entries.removeIf { now - it.value.t > 900_000 }   // forget sources quiet for 15 min
        // One router radio often advertises several networks (main, guest, mesh backhaul): same channel, same
        // scan, readings within 1 dB. That is one signal, so count it once and show a named network if there is one.
        val fresh = latest.values.filter { it.kind != "wifi_link" && now - it.t <= (stale[it.kind] ?: 10_000L) }
            .sortedByDescending { uwm2(it.dbm, it.freq) }
        val out = ArrayList<Latest>(); val groups = HashMap<String, MutableList<Int>>()
        for (l in fresh) {
            if (l.kind != "wifi") { out += l; continue }
            val k = "${l.band}|${l.freq}|${l.t / 500}"
            val i = groups[k]?.firstOrNull { Math.abs(out[it].dbm - l.dbm) <= 1 }
            if (i != null) { if (out[i].label == "(hidden)" && l.label != "(hidden)") out[i] = l.copy(dbm = out[i].dbm); continue }
            groups.getOrPut(k) { mutableListOf() } += out.size; out += l
        }
        return out
    }

    fun emit(o: JSONObject) {
        o.put("t", Math.round(System.currentTimeMillis().toDouble()) / 1000.0)
        o.put("device", "android")
        val kind = o.optString("kind")
        if (kind != "meta" && o.has("dbm")) {
            val d = o.optDouble("dbm")
            if (!d.isNaN()) {
                val id = o.optString("id")
                val f = o.optDouble("freq_mhz", 0.0).let { if (it > 0) it else 2440.0 }
                latest["$kind|$id"] = Latest(kind, o.optString("label", id), o.optString("band").ifEmpty { null }, d, f, System.currentTimeMillis())
            }
        }
        pos?.let { if (kind != "meta") o.put("pos", it) }
        val line = o.toString()
        synchronized(lock) {
            val w = writer ?: return
            w.write(line); w.write("\n"); w.flush()
            rows++
        }
        send(line)
    }

    fun broadcast(o: JSONObject) = send(o.toString())

    private fun send(line: String) {
        if (clients.isEmpty()) return
        sender.execute {
            val bytes = "data: $line\n\n".toByteArray()
            for (c in clients) {
                try { c.write(bytes); c.flush() } catch (_: Exception) { clients.remove(c); runCatching { c.close() } }
            }
        }
    }

    fun addClient(out: OutputStream) { clients.add(out) }
    fun heartbeat() = sender.execute {
        for (c in clients) try { c.write(":\n\n".toByteArray()); c.flush() } catch (_: Exception) { clients.remove(c) }
    }

    fun setStatus(key: String, value: String) {
        if (status[key] == value) return
        status[key] = value
        broadcast(obj("kind" to "status", "status" to obj(key to value)))
    }

    fun updatePos(p: JSONObject?) {
        pos = p
        broadcast(obj("kind" to "pos", "pos" to (p ?: JSONObject.NULL)))
    }

    fun currentMode() = mode
    fun setMode(m: String) {
        if (m !in listOf("max", "normal", "saver")) return
        mode = m
        prefs().edit().putString("scanMode", m).apply()
        broadcast(obj("kind" to "status", "status" to obj("mode" to m)))
    }

    fun rates(): Rates = when (mode) {
        "normal" -> Rates(0.5, 0.5, 1.0, 10.0, 2.0, 2.0, 1.0)
        "saver" -> Rates(1.0, 1.0, 5.0, 30.0, 10.0, 10.0, 5.0)
        else -> Rates(0.1, 1.0, 0.1, 2.0, 1.0, 1.0, 0.5)
    }

    fun info(): JSONObject = obj(
        "logFile" to logFile.name, "startedAt" to started, "mode" to mode,
        "status" to JSONObject(status as Map<*, *>), "pos" to (pos ?: JSONObject.NULL), "device" to "android",
        "host" to "${Build.MANUFACTURER} ${Build.MODEL}", "logDir" to logsDir.absolutePath)
}
