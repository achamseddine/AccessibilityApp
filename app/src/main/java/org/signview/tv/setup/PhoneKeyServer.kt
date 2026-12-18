package org.signview.tv.setup

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom

/**
 * Lets a phone on the same Wi-Fi send the Azure key to the TV, so nobody has to
 * type an 84-character key with a remote. A tiny web page is served on the local
 * network only while the TV shows the QR code, and a save needs the 4-digit code
 * shown on the TV. Nothing goes through the internet.
 */
class PhoneKeyServer(
    private val currentRegion: String,
    private val address: () -> String? = { localAddress() },
    private val onSaved: (key: String, region: String) -> Unit,
) {
    val code: String = (1000 + SecureRandom().nextInt(9000)).toString()
    private var server: ServerSocket? = null
    @Volatile private var running = false

    /** Starts serving; returns the address to open on the phone, or null without a network. */
    fun start(): String? {
        val ip = address() ?: return null
        val socket = runCatching { ServerSocket(8080) }.getOrElse { ServerSocket(0) }
        server = socket
        running = true
        Thread({
            val deadline = System.currentTimeMillis() + 15 * 60_000L
            socket.soTimeout = 1000
            while (running && System.currentTimeMillis() < deadline) {
                val client = try { socket.accept() } catch (_: Exception) { continue }
                runCatching { client.use { handle(it) } }
            }
            runCatching { socket.close() }
        }, "signview-phone-key").apply { isDaemon = true }.start()
        return "http://$ip:${socket.localPort}/?code=$code"
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 5000
        val input = BufferedInputStream(client.getInputStream())
        val head = readHead(input) ?: return
        val lines = head.split("\r\n")
        val (method, target) = lines.first().split(" ").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "/") }
        val length = lines.firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        val out = client.getOutputStream()
        fun reply(status: String, html: String) {
            val body = html.toByteArray()
            out.write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
            out.write(body)
            out.flush()
        }
        if (method == "POST" && length in 1..4096) {
            val buf = ByteArray(length)
            var read = 0
            while (read < length) { val n = input.read(buf, read, length - read); if (n < 0) break; read += n }
            val form = parse(String(buf, 0, read))
            val key = form["key"].orEmpty().trim()
            val region = form["region"].orEmpty().trim().lowercase().replace(" ", "")
            when {
                form["code"] != code -> reply("403 Forbidden", page("The code does not match the one on the TV.", key = "", ok = false))
                !key.matches(Regex("[A-Za-z0-9]{20,200}")) -> reply("400 Bad Request", page("That does not look like an Azure key: copy Key 1 from the Azure portal.", key = "", ok = false))
                !region.matches(Regex("[a-z0-9]{2,40}")) -> reply("400 Bad Request", page("Please enter the region, for example westeurope.", key = "", ok = false))
                else -> {
                    reply("200 OK", done())
                    running = false
                    onSaved(key, region)
                }
            }
        } else {
            val query = parse(target.substringAfter('?', ""))
            reply("200 OK", page(null, key = "", ok = true, prefilledCode = query["code"].orEmpty()))
        }
    }

    private fun readHead(input: BufferedInputStream): String? {
        val bytes = ByteArrayOutputStream()
        var last4 = 0
        while (bytes.size() < 8192) {
            val b = input.read()
            if (b < 0) return null
            bytes.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) return bytes.toString("ISO-8859-1")
        }
        return null
    }

    private fun parse(s: String): Map<String, String> = s.split('&').filter { '=' in it }.associate {
        val (k, v) = it.split('=', limit = 2)
        URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")

    private val style = """<meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font-family:system-ui,sans-serif;background:#0f1b2d;color:#fff;margin:0;padding:24px;max-width:520px}
h1{font-size:22px}label{display:block;margin:18px 0 6px;color:#c9d6e8}input{width:100%;box-sizing:border-box;font-size:17px;
padding:12px;border-radius:10px;border:1px solid #4a6285;background:#16253b;color:#fff}button{margin-top:22px;width:100%;
padding:14px;font-size:18px;border:0;border-radius:10px;background:#3d8bfd;color:#fff}.err{background:#5a1f24;padding:12px;
border-radius:10px}.ok{background:#1f5a34;padding:16px;border-radius:10px;font-size:18px}small{color:#9fb0c8}</style>"""

    private fun page(error: String?, key: String, ok: Boolean, prefilledCode: String = ""): String = """<!doctype html>
<html><head><title>SignView: Azure key</title>$style</head><body>
<h1>SignView: Azure Speech key</h1>
${if (error != null) "<p class=\"err\">${esc(error)}</p>" else ""}
<form method="post" action="/save">
<label>Key 1 (Azure portal → your Speech resource → Keys and Endpoint)</label>
<input name="key" value="${esc(key)}" autocomplete="off" autocapitalize="off" spellcheck="false" required>
<label>Region</label>
<input name="region" value="${esc(currentRegion.ifEmpty { "westeurope" })}" autocapitalize="off" required>
<label>Code shown on the TV</label>
<input name="code" value="${esc(prefilledCode)}" inputmode="numeric" maxlength="4" required>
<button type="submit">Save on the TV</button>
</form>
<p><small>The key goes straight to the TV over your Wi-Fi and is kept only there.</small></p>
</body></html>"""

    private fun done() = """<!doctype html><html><head><title>Saved</title>$style</head><body>
<p class="ok">✓ Saved on the TV. SignView now uses Azure Speech. You can close this page.</p></body></html>"""

    companion object {
        /** The TV's address on the local network (Wi-Fi or Ethernet). */
        fun localAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()

        fun qr(text: String, size: Int): Bitmap {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
            val px = IntArray(size * size) { if (m[it % size, it / size]) Color.BLACK else Color.WHITE }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
        }
    }
}
