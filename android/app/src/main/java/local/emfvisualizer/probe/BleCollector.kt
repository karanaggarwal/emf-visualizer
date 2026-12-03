package local.emfvisualizer.probe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

val companyNames = mapOf(
    0x004C to "Apple", 0x0006 to "Microsoft", 0x0075 to "Samsung", 0x00E0 to "Google",
    0x0087 to "Garmin", 0x0157 to "Huami/Zepp", 0x038F to "Xiaomi", 0x027D to "Huawei",
    0x0059 to "Nordic", 0x000D to "Texas Instruments", 0x02E5 to "Espressif", 0x0171 to "Amazon",
    0x0310 to "SGL/Tile", 0x00D2 to "Dialog", 0x0499 to "Ruuvi", 0x0822 to "Adaptive Sound/Bose",
    0x009E to "Bose", 0x012D to "Sony", 0x0002 to "Intel", 0x001D to "Qualcomm",
    0x0078 to "Nike", 0x0118 to "Radius", 0x01DA to "Logitech", 0x0131 to "Cypress", 0x0046 to "MediaTek",
    0x072F to "OnePlus", 0x0397 to "Realme/Oppo", 0x08A4 to "boAt/Imagine")

fun appleSubtype(b: Int): String? = when (b) {
    0x02 -> "iBeacon"; 0x05 -> "AirDrop"; 0x07 -> "AirPods/Beats"; 0x09 -> "AirPlay"; 0x0C -> "Handoff"
    0x0F -> "Nearby Action"; 0x10 -> "Nearby"; 0x12 -> "Find My"; else -> null
}

/**
 * BLE advertisers. One long low-latency scan, restarted every 25 min because Android
 * downgrades scans older than 30 min to opportunistic (and allows only 5 starts per 30 s).
 */
@SuppressLint("MissingPermission")
class BleCollector(private val ctx: Context) {
    private val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    @Volatile private var running = false
    private val lastEmit = ConcurrentHashMap<String, Long>()
    private val lastMeta = ConcurrentHashMap<String, Pair<Long, Int>>()

    private val cb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) = handle(r)
        override fun onBatchScanResults(list: MutableList<ScanResult>) { list.forEach { handle(it) } }
        override fun onScanFailed(code: Int) { Hub.setStatus("bluetooth", "scan failed ($code)") }
    }

    @Volatile private var kick = false
    fun start() { running = true; Thread({ loop() }, "ble").start() }
    /** Restart the scan, e.g. after Location is switched on (results are withheld while it's off). */
    fun restart() { kick = true }
    private fun locationOn() = runCatching { ctx.getSystemService(android.location.LocationManager::class.java).isLocationEnabled }.getOrDefault(true)
    fun stop() { running = false; runCatching { bm.adapter?.bluetoothLeScanner?.stopScan(cb) } }

    private fun loop() {
        while (running) {
            val a = bm.adapter
            if (a == null) { Hub.setStatus("bluetooth", "unsupported"); return }
            if (!a.isEnabled) { Hub.setStatus("bluetooth", "off"); Thread.sleep(3000); continue }
            val sc = a.bluetoothLeScanner
            if (sc == null) { Thread.sleep(3000); continue }
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
                .setReportDelay(0)
                .setLegacy(false)
                .build()
            try {
                sc.startScan(null, settings, cb)
                Hub.setStatus("bluetooth", if (locationOn()) "ok" else "location off")
            } catch (e: SecurityException) { Hub.setStatus("bluetooth", "denied"); Thread.sleep(5000); continue }
            // Restart before Android's 30-minute downgrade; check every 5 s that Bluetooth is still on.
            var waited = 0
            kick = false
            while (running && waited < 25 * 60 && a.isEnabled && !kick) { Thread.sleep(1000); waited += 1 }
            runCatching { sc.stopScan(cb) }
            Thread.sleep(2000)
        }
    }

    private fun handle(r: ScanResult) {
        val rssi = r.rssi
        if (rssi >= 0 || rssi == 127) return
        val id = r.device?.address ?: return
        val now = System.currentTimeMillis()
        val gap = (Hub.rates().bleGap * 1000).toLong()
        if (now - (lastEmit[id] ?: 0) < gap) return
        lastEmit[id] = now
        val rec = r.scanRecord
        val msd = rec?.manufacturerSpecificData
        var company: Int? = null; var vendor: String? = null; var sub: String? = null; var mdata: ByteArray? = null
        if (msd != null && msd.size() > 0) {
            company = msd.keyAt(0); mdata = msd.valueAt(0)
            vendor = companyNames[company] ?: "0x%04X".format(company)
            if (company == 0x004C && mdata != null && mdata.isNotEmpty()) sub = appleSubtype(mdata[0].toInt() and 0xff)
        }
        val name = rec?.deviceName
        val label = name ?: listOfNotNull(vendor, sub).joinToString(" ").ifEmpty { "BLE device" }
        val txRec = rec?.txPowerLevel?.takeIf { it != Int.MIN_VALUE }
        val txRes = r.txPower.takeIf { it != ScanResult.TX_POWER_NOT_PRESENT }
        Hub.emit(obj(
            "kind" to "ble", "id" to id, "label" to label, "band" to "2.4 GHz", "freq_mhz" to 2440, "dbm" to rssi,
            "connectable" to r.isConnectable, "vendor" to vendor, "company_id" to company,
            "tx_power_dbm" to (txRec ?: txRes), "primary_phy" to phy(r.primaryPhy),
            "secondary_phy" to phy(r.secondaryPhy).takeIf { r.secondaryPhy != ScanResult.PHY_UNUSED }))

        val m = mutableMapOf<String, Any?>(
            "address" to id, "address_type" to if (Build.VERSION.SDK_INT >= 35) runCatching { r.device.addressType }.getOrNull() else null,
            "connectable" to r.isConnectable, "local_name" to name, "company" to vendor,
            "company_id" to company?.let { "0x%04X".format(it) }, "apple_message_type" to sub,
            "manufacturer_data_hex" to mdata?.let { hex(it) }, "manufacturer_data_bytes" to mdata?.size,
            "tx_power_level_dbm" to txRec, "tx_power_dbm_scanresult" to txRes,
            "primary_phy" to phy(r.primaryPhy), "secondary_phy" to phy(r.secondaryPhy),
            "advertising_sid" to r.advertisingSid.takeIf { it != ScanResult.SID_NOT_PRESENT },
            "periodic_adv_interval" to r.periodicAdvertisingInterval.takeIf { it != ScanResult.PERIODIC_INTERVAL_NOT_PRESENT },
            "legacy_advertisement" to r.isLegacy,
            "service_uuids" to rec?.serviceUuids?.map { it.toString() },
            "service_data" to rec?.serviceData?.entries?.associate { it.key.toString() to hex(it.value) },
            "raw_advertisement_hex" to rec?.bytes?.let { hex(it.copyOf(adLength(it))) })
        val sig = m.toString().hashCode()
        val prev = lastMeta[id]
        if (prev != null && (prev.second == sig || now - prev.first < 15_000)) return
        lastMeta[id] = now to sig
        Hub.emit(obj("kind" to "meta", "for" to "ble", "id" to id, "data" to m))
    }

    /** Android pads the record with zeros; walk the AD structures (len, type, data…) to find the real end. */
    private fun adLength(b: ByteArray): Int {
        var i = 0
        while (i < b.size) { val l = b[i].toInt() and 0xff; if (l == 0 || i + 1 + l > b.size) break; i += 1 + l }
        return i
    }

    private fun phy(p: Int) = when (p) { 1 -> "LE 1M"; 2 -> "LE 2M"; 3 -> "LE Coded"; 0 -> "unused"; else -> "phy $p" }
}
