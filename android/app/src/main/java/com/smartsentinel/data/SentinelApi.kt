package com.smartsentinel.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

class HttpException(val code: Int, message: String) : IOException(message)

/**
 * Thin HTTP client for the hub's REST API (plain HttpURLConnection, no extra libraries).
 * [base] is like "http://192.168.1.50" at home or "https://myhome.ddns.net:8443" through the router's
 * port forward. Every call except info/pair sends the bearer token.
 *
 * HTTPS: the hub has a self-signed certificate, so instead of a certificate authority the app checks
 * that the server's certificate SHA-256 equals [pin], learnt when pairing on the home network.
 * Any other certificate (a man in the middle) is refused before the token is sent.
 */
class SentinelApi(
    private val base: String,
    private val token: String?,
    private val pin: String = "",
    /** Through the Cloudflare Worker: a normal public certificate, checked the usual way (no pin). */
    private val publicTls: Boolean = false,
) {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun open(path: String, timeoutMs: Int = 4000): HttpURLConnection =
        (URL(base + path).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection && !publicTls) {
                sslSocketFactory = pinnedFactory(pin)
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }  // identity comes from the pin
            }
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            useCaches = false
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }

    private suspend fun call(path: String, body: String? = null, timeoutMs: Int = 4000): String = withContext(Dispatchers.IO) {
        val c = open(path, timeoutMs)
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw HttpException(code, text)
            text
        } finally {
            c.disconnect()
        }
    }

    suspend fun info(timeoutMs: Int = 1500): HubInfo = json.decodeFromString(call("/api/info", timeoutMs = timeoutMs))

    suspend fun pair(code: String): PairResponse =
        json.decodeFromString(call("/api/pair", """{"code":"$code"}"""))

    suspend fun state(): HubState = json.decodeFromString(call("/api/state"))

    suspend fun history(hours: Int): HistoryResponse = json.decodeFromString(call("/api/history?hours=$hours", timeoutMs = 10_000))

    suspend fun events(since: Long): EventsResponse = json.decodeFromString(call("/api/events?since=$since"))

    suspend fun setOutput(id: String, on: Boolean? = null, color: String? = null): HubState {
        val parts = buildList {
            add("\"id\":\"$id\"")
            on?.let { add("\"on\":$it") }
            color?.let { add("\"color\":\"$it\"") }
        }
        return json.decodeFromString(call("/api/output", parts.joinToString(",", "{", "}")))
    }

    suspend fun setThresholds(t: Thresholds): HubState =
        json.decodeFromString(call("/api/thresholds", json.encodeToString(Thresholds.serializer(), t)))

    /** Changes OLED settings; see POST /api/display in the hub firmware for the fields. */
    suspend fun setDisplay(fields: JsonObject): HubState =
        json.decodeFromString(call("/api/display", fields.toString()))

    suspend fun cameraControl(query: String): JsonObject =
        json.decodeFromString(call("/api/camera/control?$query", timeoutMs = 6000))

    suspend fun pushGoogleHome(devices: List<HomeDevice>) {
        val items = devices.take(8).joinToString(",", "[", "]") { d ->
            val name = d.name.replace("\\", "").replace("\"", "'")
            """{"name":"$name","kind":"${d.kind.name.lowercase()}","on":${d.on == true},"online":${d.online}}"""
        }
        call("/api/ghome", """{"devices":$items}""")
    }

    suspend fun snapshot(): Bitmap? = withContext(Dispatchers.IO) {
        val c = open("/api/camera/snapshot", 8000)
        try {
            if (c.responseCode != 200) throw HttpException(c.responseCode, "snapshot")
            c.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            c.disconnect()
        }
    }

    /**
     * Live camera as a stream of decoded frames. The hub sends MJPEG:
     * "--sentinelframe\r\nContent-Type: image/jpeg\r\nContent-Length: N\r\n\r\n<N bytes>" per frame.
     */
    fun stream(): Flow<Bitmap> = flow {
        val c = open("/api/camera/stream", 10_000)
        try {
            if (c.responseCode != 200) throw HttpException(c.responseCode, "stream")
            val input = BufferedInputStream(c.inputStream, 64 * 1024)
            var buf = ByteArray(64 * 1024)
            // Decode into a ring of three reused bitmaps instead of allocating one per frame (fewer GC
            // pauses while the live view runs). Three, so the frame being shown and the one just
            // handed to the UI are never written while a new frame decodes.
            val ring = arrayOfNulls<Bitmap>(3)
            var slot = 0
            val opts = BitmapFactory.Options().apply { inMutable = true }
            while (true) {
                currentCoroutineContext().ensureActive()
                var length = -1
                while (true) {
                    val line = input.readLine() ?: throw IOException("stream closed")
                    if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                    else if (line.isEmpty() && length > 0) break
                }
                if (buf.size < length) buf = ByteArray(length)
                input.readFully(buf, length)
                opts.inBitmap = ring[slot]
                val bmp = try {
                    BitmapFactory.decodeByteArray(buf, 0, length, opts)
                } catch (_: IllegalArgumentException) {
                    opts.inBitmap = null  // resolution changed: the old bitmap can't be reused
                    BitmapFactory.decodeByteArray(buf, 0, length, opts)
                }
                if (bmp != null) {
                    ring[slot] = bmp
                    slot = (slot + 1) % ring.size
                    emit(bmp)
                }
            }
        } finally {
            c.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private val factories = mutableMapOf<String, SSLSocketFactory>()

        fun sha256(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

        @Synchronized
        fun pinnedFactory(pin: String): SSLSocketFactory = factories.getOrPut(pin) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = throw java.security.cert.CertificateException()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                    if (pin.isEmpty() || chain.isEmpty() || !sha256(chain[0]).equals(pin, ignoreCase = true))
                        throw java.security.cert.CertificateException("certificate does not match the paired hub")
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }.socketFactory
        }
    }

    private fun InputStream.readLine(): String? {
        val sb = StringBuilder()
        while (true) {
            val b = read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun InputStream.readFully(dst: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = read(dst, off, len - off)
            if (n < 0) throw IOException("stream closed")
            off += n
        }
    }
}
