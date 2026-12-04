package local.emfvisualizer.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.content.Context
import android.content.BroadcastReceiver
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder

/** Foreground service: runs the collectors and the local server so logging continues with the screen off. */
class ProbeService : Service() {
    private var server: Server? = null
    private var wifi: WifiCollector? = null
    private var ble: BleCollector? = null
    private var cell: CellCollector? = null
    private var gnss: GnssCollector? = null
    private var mag: MagCollector? = null
    private var busy: BusyCollector? = null

    companion object { @Volatile var running = false; const val STOP = "stop" }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        if (running) return START_STICKY
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("probe", "Recording", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ProbeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "probe")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("EMF Probe is recording")
            .setContentText("Wi-Fi, Bluetooth, cell, GNSS and magnetometer → logs")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(1, n)

        Hub.start(this)
        val lm = getSystemService(LocationManager::class.java)
        Hub.setStatus("location", if (lm.isLocationEnabled) "ok" else "location off")
        // Location can be toggled from quick settings mid-session: re-arm GNSS and BLE when it changes.
        val f = IntentFilter().apply { addAction(LocationManager.MODE_CHANGED_ACTION); addAction(LocationManager.PROVIDERS_CHANGED_ACTION) }
        registerReceiver(locReceiver, f)
        server = Server(this).also { it.start() }
        wifi = WifiCollector(this).also { it.start() }
        ble = BleCollector(this).also { it.start() }
        cell = CellCollector(this).also { it.start() }
        gnss = GnssCollector(this).also { it.start() }
        mag = MagCollector(this).also { it.start() }
        busy = BusyCollector(this).also { it.start() }
        // Home-screen widget: refresh every 5 s, but only while the screen is on and a widget is placed.
        Thread({
            val pm = getSystemService(android.os.PowerManager::class.java)
            while (running) {
                if (pm.isInteractive) runCatching { TopWidget.render(this) }
                Thread.sleep(5000)
            }
        }, "widget").start()
        return START_STICKY
    }

    private val locReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val on = getSystemService(LocationManager::class.java).isLocationEnabled
            if (Hub.status["location"] == (if (on) "ok" else "location off")) return
            Hub.setStatus("location", if (on) "ok" else "location off")
            gnss?.start()
            ble?.restart()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(locReceiver) }
        running = false
        listOf({ wifi?.stop() }, { ble?.stop() }, { cell?.stop() }, { gnss?.stop() }, { mag?.stop() }, { busy?.stop() }, { server?.stop() })
            .forEach { runCatching(it) }
        Hub.stop()
        runCatching { TopWidget.render(this) }   // shows "Not recording"
        super.onDestroy()
    }
}
