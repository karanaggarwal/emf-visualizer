package local.emfvisualizer.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/** Asks for permissions, starts the recording service, and shows the same dashboard as the Mac in a WebView. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var root: android.view.View? = null

    /** Colours the strips behind the status and gesture bars like the page, with readable bar icons. */
    private fun applyTheme(dark: Boolean) {
        val bg = if (dark) 0xFF121211.toInt() else 0xFFF4F3F0.toInt()
        root?.setBackgroundColor(bg); web.setBackgroundColor(bg); window.decorView.setBackgroundColor(bg)
        if (Build.VERSION.SDK_INT >= 30) {
            val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
        }
    }
    private val ui = Handler(Looper.getMainLooper())

    private fun needed(): Array<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= 31) p += listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) p += listOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
        return p.toTypedArray()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            // Links to other sites (the safety-standard sources) open in the phone's browser, not over the dashboard.
            override fun shouldOverrideUrlLoading(v: WebView, req: android.webkit.WebResourceRequest): Boolean {
                if (req.url.host == "127.0.0.1") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, req.url)) } catch (_: Exception) {}
                return true
            }
            override fun onReceivedError(v: WebView, req: android.webkit.WebResourceRequest, err: android.webkit.WebResourceError) {
                if (req.isForMainFrame) ui.postDelayed({ v.reload() }, 700)   // server not up yet
            }
        }
        web.addJavascriptInterface(Bridge(), "EMFAndroid")
        web.setBackgroundColor(0xFF121211.toInt())
        window.decorView.setBackgroundColor(0xFF121211.toInt())
        // targetSdk 35 draws edge to edge on Android 15+: keep the page clear of the status bar, cutout and gesture bar.
        val root = android.widget.FrameLayout(this)
        this.root = root
        root.setBackgroundColor(0xFF121211.toInt())
        root.addView(web)
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        setContentView(root)
        val missing = needed().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) begin() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            Toast.makeText(this, "Without location, Android hides Wi-Fi/BLE scan results and cell info.", Toast.LENGTH_LONG).show()
        begin()
    }

    private fun begin() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            startForegroundService(Intent(this, ProbeService::class.java))
        ui.postDelayed({ web.loadUrl("http://127.0.0.1:8765/") }, 400)
    }

    @Deprecated("Activity API") override fun onBackPressed() { if (web.canGoBack()) web.goBack() else moveTaskToBack(true) }

    /** Lets the dashboard's "Export CSV" save into Downloads (blob downloads don't work in a WebView). */
    inner class Bridge {
        @JavascriptInterface fun save(name: String, text: String): String {
            return try {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name.replace("/", "_"))
                    put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".csv")) "text/csv" else "application/x-ndjson")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return "failed"
                contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                ui.post { Toast.makeText(this@MainActivity, "Saved to Downloads/$name", Toast.LENGTH_LONG).show() }
                "ok"
            } catch (e: Exception) { "failed: ${e.message}" }
        }
        @JavascriptInterface fun theme(dark: Boolean) { ui.post { applyTheme(dark) } }
        @JavascriptInterface fun stop() { startService(Intent(this@MainActivity, ProbeService::class.java).setAction(ProbeService.STOP)) }
    }
}
