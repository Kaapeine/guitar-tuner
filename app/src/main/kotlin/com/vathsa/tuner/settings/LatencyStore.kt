package com.vathsa.tuner.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Measured round-trip latencies, kept per [Route].
 *
 * A loopback measurement gives only L_out + L_in, and both depend on the devices in use and on
 * how the streams were opened, so a result is only valid for the same devices *and* the same
 * engine settings. The last [KEEP] measurements per route are kept, so it's visible whether
 * the value is stable across engine restarts (needed to decide whether a recording session
 * has to re-measure).
 */
class LatencyStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("latency", Context.MODE_PRIVATE)

    /**
     * Everything a measurement depends on. Device names are included because, e.g., two USB
     * DACs share a device type but not a latency.
     */
    data class Route(
        val outType: Int,
        val outName: String,
        val inType: Int,
        val inName: String,
        val sampleRate: Int,
        val inputPreset: Int,
        val bufferBursts: Int,
    ) {
        val key get() = "out=$outType:$outName|in=$inType:$inName|sr=$sampleRate|preset=$inputPreset|bursts=$bufferBursts"
    }

    data class Entry(val frames: Int, val sampleRate: Int, val atMillis: Long) {
        val ms get() = frames * 1000.0 / sampleRate
    }

    /** Oldest first. */
    @Synchronized
    fun history(route: Route): List<Entry> {
        val raw = prefs.getString(route.key, null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            List(a.length()) { i ->
                val o = a.getJSONObject(i)
                Entry(o.getInt("frames"), o.getInt("sr"), o.getLong("at"))
            }
        }.getOrDefault(emptyList())
    }

    /** The most recent measurement for [route], or null if it was never measured. */
    fun latest(route: Route): Entry? = history(route).lastOrNull()

    @Synchronized
    fun add(route: Route, entry: Entry) {
        val all = (history(route) + entry).takeLast(KEEP)
        val a = JSONArray()
        for (e in all) a.put(JSONObject().put("frames", e.frames).put("sr", e.sampleRate).put("at", e.atMillis))
        prefs.edit().putString(route.key, a.toString()).apply()
    }

    companion object {
        const val KEEP = 5

        @Volatile private var instance: LatencyStore? = null

        fun get(context: Context): LatencyStore =
            instance ?: synchronized(this) {
                instance ?: LatencyStore(context.applicationContext).also { instance = it }
            }
    }
}
