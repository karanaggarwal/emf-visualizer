package local.emfvisualizer.probe

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

fun gnssBand(mhz: Double): String = when {
    mhz in 1574.0..1577.0 -> "L1/E1"
    mhz in 1559.0..1563.0 -> "B1I"
    mhz in 1597.0..1607.0 -> "G1"
    mhz in 1175.0..1178.0 -> "L5/E5a"
    mhz in 1206.0..1209.0 -> "E5b/B2I"
    mhz in 1226.0..1229.0 -> "L2"
    mhz in 1277.0..1280.0 -> "E6"
    mhz in 1267.0..1270.0 -> "B3I"
    mhz in 1240.0..1250.0 -> "G2"
    else -> "%.0f MHz".format(mhz)
}

fun constellation(t: Int) = when (t) {
    GnssStatus.CONSTELLATION_GPS -> "GPS"; GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
    GnssStatus.CONSTELLATION_GALILEO -> "Galileo"; GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
    GnssStatus.CONSTELLATION_QZSS -> "QZSS"; GnssStatus.CONSTELLATION_IRNSS -> "NavIC"
    GnssStatus.CONSTELLATION_SBAS -> "SBAS"; else -> "GNSS"
}

/**
 * Satellite signals (C/N0 per satellite and band) and, on Android 13+, per-band AGC: the
 * receiver's gain setting, which drops when there is more in-band RF energy (including jamming).
 * The GPS engine has to run for this, so the app requests location updates and ignores the fixes.
 */
@SuppressLint("MissingPermission")
class GnssCollector(private val ctx: Context) {
    private val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val thread = HandlerThread("gnss").also { it.start() }
    private val handler = Handler(thread.looper)
    private val lastEmit = ConcurrentHashMap<String, Long>()
    private val listener = LocationListener { /* fixes are not stored */ }

    private val status = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            Hub.setStatus("gnss", "ok")
            val now = System.currentTimeMillis()
            val gap = (Hub.rates().gnssGap * 1000).toLong()
            for (i in 0 until s.satelliteCount) {
                val cn0 = s.getCn0DbHz(i).toDouble()
                if (cn0 <= 0) continue
                val f = if (s.hasCarrierFrequencyHz(i)) s.getCarrierFrequencyHz(i) / 1e6 else 1575.42
                val con = constellation(s.getConstellationType(i)); val b = gnssBand(f)
                val id = "$con-${s.getSvid(i)}-$b"
                if (now - (lastEmit[id] ?: 0) < gap) continue
                lastEmit[id] = now
                Hub.emit(obj("kind" to "gnss", "id" to id, "label" to "$con ${s.getSvid(i)} · $b",
                    "band" to "GNSS $b", "freq_mhz" to Math.round(f * 100) / 100.0, "width_mhz" to if (b == "L5/E5a") 20.46 else 2.046,
                    "dbm" to Math.round((cn0 - 174) * 10) / 10.0, "dbm_method" to "C/N0 − 174 dBm/Hz (thermal noise floor)",
                    "cn0_dbhz" to Math.round(cn0 * 10) / 10.0,
                    "baseband_cn0_dbhz" to if (Build.VERSION.SDK_INT >= 30 && s.hasBasebandCn0DbHz(i)) Math.round(s.getBasebandCn0DbHz(i) * 10) / 10.0 else null,
                    "elevation_deg" to s.getElevationDegrees(i).toDouble(), "azimuth_deg" to s.getAzimuthDegrees(i).toDouble(),
                    "used_in_fix" to s.usedInFix(i), "constellation" to con))
            }
        }
        override fun onStopped() { Hub.setStatus("gnss", "stopped") }
    }

    private val meas = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(e: GnssMeasurementsEvent) {
            val now = System.currentTimeMillis()
            val gap = maxOf(1000L, (Hub.rates().gnssGap * 1000).toLong())
            val seen = mutableMapOf<String, Pair<Double, Double>>()   // band label -> (agc dB, MHz)
            if (Build.VERSION.SDK_INT >= 33) {
                for (a in e.gnssAutomaticGainControls) {
                    val f = a.carrierFrequencyHz / 1e6
                    seen["${constellation(a.constellationType)} ${gnssBand(f)}"] = a.levelDb to f
                }
            } else {
                @Suppress("DEPRECATION")
                for (m in e.measurements) if (m.hasAutomaticGainControlLevelDb()) {
                    val f = if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz / 1e6 else 1575.42
                    seen["${constellation(m.constellationType)} ${gnssBand(f)}"] = m.automaticGainControlLevelDb to f
                }
            }
            for ((k, v) in seen) {
                val id = "agc:$k"
                if (now - (lastEmit[id] ?: 0) < gap) continue
                lastEmit[id] = now
                Hub.emit(obj("kind" to "gnss_agc", "id" to id, "label" to "GNSS AGC · $k", "value" to Math.round(v.first * 100) / 100.0,
                    "unit" to "dB", "freq_mhz" to Math.round(v.second * 100) / 100.0,
                    "note" to "Receiver gain. Lower = more RF energy in this GNSS band (interference/jamming)."))
            }
        }
    }

    @Volatile private var registered = false

    /** Safe to call repeatedly: ProbeService calls it again whenever the Location setting changes. */
    @Synchronized fun start() {
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { Hub.setStatus("gnss", "location off"); return }
        if (registered) return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, thread.looper)
            if (Build.VERSION.SDK_INT >= 30) lm.registerGnssStatusCallback({ handler.post(it) }, status)
            else @Suppress("DEPRECATION") lm.registerGnssStatusCallback(status, handler)
            if (Build.VERSION.SDK_INT >= 30) lm.registerGnssMeasurementsCallback({ handler.post(it) }, meas)
            else @Suppress("DEPRECATION") lm.registerGnssMeasurementsCallback(meas, handler)
            registered = true
            Hub.setStatus("gnss", "starting")
        } catch (e: SecurityException) { Hub.setStatus("gnss", "denied") }
    }

    fun stop() {
        runCatching { lm.removeUpdates(listener) }
        runCatching { lm.unregisterGnssStatusCallback(status) }
        runCatching { lm.unregisterGnssMeasurementsCallback(meas) }
        thread.quitSafely()
    }
}

/**
 * Magnetometer (µT). Each window logs the mean field strength and how much it varied.
 * Steady fields (steel, magnets, DC wiring) shift the mean. Strong 50/60 Hz sources (panels,
 * transformers, motors) raise the variation, but the sensor samples too slowly (~100–500 Hz)
 * to measure mains AC properly, so treat the variation as a pointer, not a gaussmeter reading.
 */
class MagCollector(private val ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val thread = HandlerThread("mag").also { it.start() }
    private var n = 0; private var sum = 0.0; private var sumsq = 0.0; private var mx = 0.0; private var mn = Double.MAX_VALUE
    private var sx = 0.0; private var sy = 0.0; private var sz = 0.0
    private var winStart = 0L
    private var lastMeta = 0L

    fun start() {
        val s = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        if (s == null) { Hub.setStatus("mag", "no sensor"); return }
        sm.registerListener(this, s, 0, Handler(thread.looper))   // 0 µs = as fast as allowed
        Hub.setStatus("mag", "ok")
        Hub.emit(obj("kind" to "meta", "for" to "mag", "id" to "magnetometer", "data" to obj(
            "sensor" to s.name, "vendor" to s.vendor, "max_range_ut" to s.maximumRange.toDouble(),
            "resolution_ut" to s.resolution.toDouble(), "min_delay_us" to s.minDelay,
            "max_rate_hz" to if (s.minDelay > 0) 1e6 / s.minDelay else null)))
    }

    fun stop() { sm.unregisterListener(this); thread.quitSafely() }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val x = e.values[0].toDouble(); val y = e.values[1].toDouble(); val z = e.values[2].toDouble()
        val m = sqrt(x * x + y * y + z * z)
        val now = System.currentTimeMillis()
        if (winStart == 0L) winStart = now
        n++; sum += m; sumsq += m * m; sx += x; sy += y; sz += z
        if (m > mx) mx = m; if (m < mn) mn = m
        val win = (Hub.rates().magWindow * 1000).toLong()
        if (now - winStart >= win && n > 1) {
            val mean = sum / n
            val sd = sqrt(maxOf(0.0, sumsq / n - mean * mean))
            val r2 = { v: Double -> Math.round(v * 100) / 100.0 }
            Hub.emit(obj("kind" to "mag", "id" to "magnetometer", "label" to "Magnetic field", "value" to r2(mean), "unit" to "µT",
                "variation_ut" to r2(sd), "max_ut" to r2(mx), "min_ut" to r2(mn),
                "x_ut" to r2(sx / n), "y_ut" to r2(sy / n), "z_ut" to r2(sz / n),
                "rate_hz" to Math.round(n * 1000.0 / (now - winStart)), "n" to n))
            n = 0; sum = 0.0; sumsq = 0.0; mx = 0.0; mn = Double.MAX_VALUE; sx = 0.0; sy = 0.0; sz = 0.0; winStart = now
        }
    }
}
