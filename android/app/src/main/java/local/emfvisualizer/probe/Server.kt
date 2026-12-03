package local.emfvisualizer.probe

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Same endpoints as the Mac app, so web/index.html works unchanged:
 * GET /events (SSE), /api/info, /api/sessions, /api/log?name=, POST /api/pos, /api/config, static files.
 * Bound to 127.0.0.1 only. From a Mac: `adb forward tcp:8766 tcp:8765` then open http://127.0.0.1:8766.
 */
class Server(private val ctx: Context, private val port: Int = 8765) {
    private var sock: ServerSocket? = null
    @Volatile private var running = false

    fun start() {
        running = true
        Thread({
            try {
                val s = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1")).also { it.reuseAddress = true }
                sock = s
                while (running) {
                    val c = s.accept()
                    Thread({ serve(c) }, "http").start()
                }
            } catch (e: Exception) {
                if (running) Hub.setStatus("server", "error: ${e.message}")
            }
        }, "http-accept").start()
        Thread({ while (running) { Thread.sleep(15000); Hub.heartbeat() } }, "sse-heartbeat").start()
    }

    fun stop() { running = false; runCatching { sock?.close() } }

    private class Req(val method: String, val path: String, val query: Map<String, String>, val body: ByteArray)

    private fun readLine(inp: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
            if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
            b.write(c)
            if (b.size() > 16384) return null
        }
    }

    private fun parse(inp: InputStream): Req? {
        val first = readLine(inp) ?: return null
        val parts = first.split(" ")
        if (parts.size < 2) return null
        var len = 0
        while (true) {
            val l = readLine(inp) ?: return null
            if (l.isEmpty()) break
            if (l.lowercase().startsWith("content-length:")) len = l.substringAfter(":").trim().toIntOrNull() ?: 0
        }
        val body = ByteArray(len.coerceIn(0, 1 shl 20))
        var got = 0
        while (got < body.size) { val n = inp.read(body, got, body.size - got); if (n < 0) break; got += n }
        val target = parts[1]
        val path = target.substringBefore("?")
        val query = if ("?" in target) target.substringAfter("?").split("&").filter { "=" in it }.associate {
            URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
        } else emptyMap()
        return Req(parts[0], path, query, body)
    }

    private fun respond(out: OutputStream, status: String, type: String, body: ByteArray) {
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray()); out.write(body); out.flush()
    }

    /**
     * Streams a log in 64 KB pieces (an all-night session reaches 150 MB+, which crashed the app when
     * read into memory). With `tail`, sends only the last that-many bytes, starting at a line boundary,
     * and reports what was skipped in X-Log-Skipped-Bytes.
     */
    private fun sendLog(out: OutputStream, f: File, tail: Long?) {
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            var start = 0L
            if (tail != null && tail in 1 until len) {
                start = len - tail
                raf.seek(start)
                while (start < len) { val c = raf.read(); start++; if (c < 0 || c == '\n'.code) break }
            }
            val n = len - start
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nContent-Length: $n\r\n" +
                "X-Log-Skipped-Bytes: $start\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
            raf.seek(start)
            val buf = ByteArray(65536); var left = n
            while (left > 0) {
                val k = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (k < 0) break
                out.write(buf, 0, k); left -= k
            }
            out.flush()
        }
    }

    private fun json(out: OutputStream, o: Any) = respond(out, "200 OK", "application/json", o.toString().toByteArray())

    private fun bodyJson(r: Req): JSONObject? = runCatching { JSONObject(String(r.body)) }.getOrNull()

    private fun serve(c: Socket) {
        var keep = false
        try {
            val inp = BufferedInputStream(c.getInputStream())
            val out = c.getOutputStream()
            val r = parse(inp) ?: return
            when {
                r.method == "GET" && r.path == "/events" -> {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: keep-alive\r\n\r\n".toByteArray())
                    out.flush()
                    Hub.addClient(out)
                    Hub.broadcast(obj("kind" to "hello", "info" to Hub.info()))
                    keep = true
                }
                r.method == "GET" && r.path == "/api/info" -> json(out, Hub.info())
                r.method == "POST" && r.path == "/api/config" -> {
                    bodyJson(r)?.optString("mode")?.takeIf { it.isNotEmpty() }?.let { Hub.setMode(it) }
                    json(out, obj("ok" to true, "mode" to Hub.currentMode()))
                }
                r.method == "POST" && r.path == "/api/pos" -> {
                    val o = bodyJson(r)
                    Hub.updatePos(if (o == null || o.length() == 0) null else o)
                    json(out, obj("ok" to true))
                }
                r.method == "GET" && r.path == "/api/sessions" -> {
                    val files = Hub.logsDir.listFiles { f -> f.name.endsWith(".ndjson") }?.sortedByDescending { it.name } ?: emptyList()
                    val arr = JSONArray()
                    for (f in files) arr.put(obj("name" to f.name, "bytes" to f.length(), "current" to (f.name == Hub.logFile.name)))
                    json(out, arr)
                }
                r.method == "GET" && r.path == "/api/log" -> {
                    val name = r.query["name"] ?: Hub.logFile.name
                    val f = File(Hub.logsDir, name)
                    if ("/" in name || !name.endsWith(".ndjson") || !f.exists()) respond(out, "404 Not Found", "text/plain", "not found".toByteArray())
                    else sendLog(out, f, r.query["tail"]?.toLongOrNull())
                }
                r.method == "GET" -> {
                    val rel = if (r.path == "/") "index.html" else r.path.removePrefix("/")
                    val data = if (".." in rel) null else runCatching { ctx.assets.open("web/$rel").use { it.readBytes() } }.getOrNull()
                    if (data == null) respond(out, "404 Not Found", "text/plain", "not found".toByteArray())
                    else {
                        val type = mapOf("html" to "text/html; charset=utf-8", "js" to "text/javascript", "css" to "text/css",
                            "svg" to "image/svg+xml", "json" to "application/json")[rel.substringAfterLast(".")] ?: "application/octet-stream"
                        respond(out, "200 OK", type, data)
                    }
                }
                else -> respond(out, "405 Method Not Allowed", "text/plain", ByteArray(0))
            }
        } catch (_: Exception) {
        } finally {
            if (!keep) runCatching { c.close() }
        }
    }
}
