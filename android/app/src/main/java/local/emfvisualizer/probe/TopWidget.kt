package local.emfvisualizer.probe

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.text.NumberFormat

/**
 * Home-screen widget with the five strongest sources right now (same ranking as the dashboard's
 * "Strongest source"). ProbeService pushes updates every 5 s while the screen is on; tapping the
 * widget opens the app, which also starts recording if it isn't running.
 */
class TopWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = render(ctx)
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: android.os.Bundle) = render(ctx)

    companion object {
        private val names = intArrayOf(R.id.name1, R.id.name2, R.id.name3, R.id.name4, R.id.name5)
        private val details = intArrayOf(R.id.detail1, R.id.detail2, R.id.detail3, R.id.detail4, R.id.detail5)
        private val dbms = intArrayOf(R.id.dbm1, R.id.dbm2, R.id.dbm3, R.id.dbm4, R.id.dbm5)
        private val uws = intArrayOf(R.id.uw1, R.id.uw2, R.id.uw3, R.id.uw4, R.id.uw5)
        private val kinds = mapOf("wifi" to "Wi-Fi", "ble" to "Bluetooth LE", "bt_classic" to "Bluetooth", "cell" to "Cell", "gnss" to "GNSS")

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, TopWidget::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                // Five two-line rows need ~250 dp; shorter widgets get one line per source.
                val h = mgr.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
                mgr.updateAppWidget(id, build(ctx, if (h in 1 until 250) R.layout.widget_top_compact else R.layout.widget_top))
            }
        }

        private fun build(ctx: Context, layout: Int): RemoteViews {
            val v = RemoteViews(ctx.packageName, layout)
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.root, open)
            val running = Hub.isRunning
            val r = if (running) Hub.ranked() else emptyList()
            if (r.isEmpty()) v.setTextViewText(R.id.total, "")
            else {
                val mw = r.sumOf { Math.pow(10.0, it.dbm / 10) }
                v.setTextViewText(R.id.total, "total ${uw(r.sumOf { Hub.uwm2(it.dbm, it.freq) })} · ${dbm(10 * Math.log10(mw))}")
            }
            for (i in names.indices) {
                val s = r.getOrNull(i)
                v.setTextViewText(names[i], s?.label ?: if (i == 0) (if (running) "Listening…" else "Not recording · tap to start") else "")
                v.setTextViewText(details[i], s?.let { "${kinds[it.kind] ?: it.kind} · ${it.band ?: "${it.freq.toInt()} MHz"}" } ?: "")
                v.setTextViewText(dbms[i], s?.let { dbm(it.dbm) } ?: "")
                v.setTextViewText(uws[i], s?.let { uw(Hub.uwm2(it.dbm, it.freq)) } ?: "")
            }
            return v
        }

        private fun dbm(d: Double) = "%.0f dBm".format(d).replace("-", "−")
        private fun uw(x: Double): String = when {
            x < 0.01 -> "<0.01"
            x < 1 -> "%.2f".format(x)
            x < 10 -> "%.1f".format(x)
            else -> NumberFormat.getIntegerInstance().format(Math.round(x))
        } + " µW/m²"
    }
}
