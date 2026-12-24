package com.vathsa.tuner.film

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** A Mac running film-helper/server.py. */
data class Mac(val name: String, val host: String, val port: Int)

/** The Mac answered, but refused. */
class MacError(val status: Int, message: String) : IOException(message)

/** Finds the Mac's helper over Bonjour and talks to it over HTTP. */
class MacLink(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val prefs = context.getSharedPreferences("film", Context.MODE_PRIVATE)

    /** Proof of pairing, sent with every request. */
    private var token: String?
        get() = prefs.getString("token", null)
        set(value) = prefs.edit().putString("token", value).apply()

    /** The Mac on this Wi-Fi, or null while there is none. */
    fun discover(): Flow<Mac?> = callbackFlow {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION") // its replacement needs Android 14
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val addresses = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
                        // The helper listens on IPv4 only.
                        val v4 = addresses.firstOrNull { it is Inet4Address }?.hostAddress ?: return
                        trySend(Mac(info.serviceName, v4, info.port))
                    }
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) {}
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) { trySend(null) }
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) { close(IOException("Bonjour error $error")) }
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
        }
        trySend(null)
        nsd.discoverServices("_guitartake._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    /** Trades the code shown on the Mac for a token, which is kept. */
    suspend fun pair(mac: Mac, code: String) {
        token = request(mac, "POST", "/pair", code.toByteArray()).getString("token")
    }

    /** Throws [MacError] 401 when not paired. */
    suspend fun check(mac: Mac) { request(mac, "GET", "/status") }

    /** The Mac starts recording; returns the take's id. It remembers how to treat the video when that arrives. */
    suspend fun startTake(mac: Mac, settings: FilmSettings): String {
        val body = JSONObject().put("quality", settings.compression.name.lowercase()).put("keep", settings.keepOriginals)
        return request(mac, "POST", "/takes", body.toString().toByteArray()).getString("take")
    }

    suspend fun stopTake(mac: Mac, take: String) { request(mac, "POST", "/takes/$take/stop", ByteArray(0)) }

    suspend fun result(mac: Mac, take: String): JSONObject = request(mac, "GET", "/takes/$take")

    /** Returns once the Mac has confirmed an identical copy. */
    suspend fun send(mac: Mac, take: String, video: File, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        video.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        val http = open(mac, "PUT", "/takes/$take/video")
        try {
            val size = video.length()
            http.doOutput = true
            http.setFixedLengthStreamingMode(size)
            http.setRequestProperty("X-SHA256", digest.digest().joinToString("") { "%02x".format(it) })
            http.outputStream.use { out ->
                video.inputStream().use { input ->
                    val buffer = ByteArray(1 shl 16)
                    var sent = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        sent += n
                        onProgress(sent.toFloat() / size)
                    }
                }
            }
            answer(http)
            Unit
        } finally {
            http.disconnect()
        }
    }

    private suspend fun request(mac: Mac, method: String, path: String, body: ByteArray? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val http = open(mac, method, path)
            try {
                if (body != null) {
                    http.doOutput = true
                    http.setFixedLengthStreamingMode(body.size)
                    http.outputStream.use { it.write(body) }
                }
                answer(http)
            } finally {
                http.disconnect()
            }
        }

    private fun open(mac: Mac, method: String, path: String) =
        (URL("http", mac.host, mac.port, path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 4_000
            readTimeout = 20_000
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }

    private fun answer(http: HttpURLConnection): JSONObject {
        val status = http.responseCode
        val text = (if (status < 400) http.inputStream else http.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        val json = try { JSONObject(text) } catch (_: JSONException) { JSONObject() }
        if (status >= 400) throw MacError(status, json.optString("message", "The computer refused ($status)"))
        return json
    }
}
