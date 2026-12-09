package uz.jonibek.tarjimon

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Bitta subtitr: vaqt (ms), asl matn, o'zbekcha tarjima. */
data class Cue(
    val startMs: Long, val endMs: Long, val lang: String, val original: String, val uz: String,
    /** true = ayol, false = erkak, null = noma'lum */
    val female: Boolean? = null,
)

/**
 * Fayl uchun tayyorlangan subtitrlar va qaysi qismlari ishlanganini saqlaydi.
 * Telefon xotirasida saqlanadi — kinoni qayta ochsangiz tarjima qaytadan qilinmaydi.
 */
class SubStore(ctx: Context, key: String, var durationMs: Long) {
    private val file = File(File(ctx.filesDir, "subs").apply { mkdirs() }, sha1(key) + ".json")
    private val cues = ArrayList<Cue>()
    /** Ishlangan oraliqlar [start, end] (ms), tartiblangan va birlashtirilgan. */
    private val ranges = ArrayList<LongArray>()
    @Volatile var lang: String = ""
    private var dirty = 0

    init {
        load()
    }

    @Synchronized
    fun add(c: Cue) {
        if (cues.any { kotlin.math.abs(it.startMs - c.startMs) < 400 }) return
        var i = cues.size
        while (i > 0 && cues[i - 1].startMs > c.startMs) i--
        cues.add(i, c)
        if (++dirty >= 5) save()
    }

    @Synchronized
    fun addRange(start: Long, end: Long) {
        if (end <= start) return
        ranges.add(longArrayOf(start, end))
        ranges.sortBy { it[0] }
        val merged = ArrayList<LongArray>()
        for (r in ranges) {
            val last = merged.lastOrNull()
            if (last != null && r[0] <= last[1] + 1500) last[1] = maxOf(last[1], r[1])
            else merged.add(longArrayOf(r[0], r[1]))
        }
        ranges.clear(); ranges.addAll(merged)
    }

    /** t vaqt ishlanganmi. */
    @Synchronized
    fun covered(t: Long): Boolean {
        val tt = if (durationMs > 0) minOf(t, durationMs - 500) else t
        return ranges.any { tt >= it[0] && tt <= it[1] }
    }

    /** t dan boshlab ketma-ket ishlangan qism qayerda tugaydi (t ishlanmagan bo'lsa -1). */
    @Synchronized
    fun coveredEnd(t: Long): Long = ranges.firstOrNull { t >= it[0] && t <= it[1] }?.get(1) ?: -1

    @Synchronized
    fun complete(): Boolean =
        durationMs > 0 && ranges.size == 1 && ranges[0][0] <= 1500 && ranges[0][1] >= durationMs - 1500

    /** Ishlangan ulush 0..1. */
    @Synchronized
    fun progress(): Float {
        if (durationMs <= 0) return 0f
        val sum = ranges.sumOf { minOf(it[1], durationMs) - it[0] }
        return (sum.toFloat() / durationMs).coerceIn(0f, 1f)
    }

    /** t vaqtdagi subtitr (tugagach 800 ms yana ko'rinib turadi). */
    @Synchronized
    fun at(t: Long): Cue? {
        var lo = 0
        var hi = cues.size - 1
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (cues[mid].startMs <= t) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (best < 0) return null
        val c = cues[best]
        return if (t <= c.endMs + 800) c else null
    }

    @Synchronized
    fun count() = cues.size

    @Synchronized
    fun clear() {
        cues.clear(); ranges.clear(); lang = ""
        file.delete()
    }

    @Synchronized
    fun save() {
        dirty = 0
        try {
            val o = JSONObject()
            o.put("duration", durationMs)
            o.put("lang", lang)
            val rs = JSONArray()
            ranges.forEach { rs.put(JSONArray().put(it[0]).put(it[1])) }
            o.put("ranges", rs)
            val cs = JSONArray()
            cues.forEach {
                val jo = JSONObject().put("s", it.startMs).put("e", it.endMs).put("l", it.lang)
                    .put("o", it.original).put("u", it.uz)
                if (it.female != null) jo.put("g", if (it.female) "f" else "m")
                cs.put(jo)
            }
            o.put("cues", cs)
            val tmp = File(file.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val o = JSONObject(file.readText())
            if (durationMs <= 0) durationMs = o.optLong("duration", 0)
            lang = o.optString("lang", "")
            val rs = o.optJSONArray("ranges") ?: JSONArray()
            for (i in 0 until rs.length()) {
                val r = rs.getJSONArray(i)
                ranges.add(longArrayOf(r.getLong(0), r.getLong(1)))
            }
            val cs = o.optJSONArray("cues") ?: JSONArray()
            for (i in 0 until cs.length()) {
                val c = cs.getJSONObject(i)
                val g = when (c.optString("g")) { "f" -> true; "m" -> false; else -> null }
                cues.add(Cue(c.getLong("s"), c.getLong("e"), c.optString("l"), c.optString("o"), c.optString("u"), g))
            }
            cues.sortBy { it.startMs }
        } catch (_: Exception) {
            cues.clear(); ranges.clear()
        }
    }

    /** SRT ko'rinishida (o'zbekcha; xohlasa asl matn ham). */
    @Synchronized
    fun toSrt(withOriginal: Boolean): String = buildString {
        cues.forEachIndexed { i, c ->
            append(i + 1).append('\n')
            append(ts(c.startMs)).append(" --> ").append(ts(c.endMs)).append('\n')
            append(c.uz).append('\n')
            if (withOriginal && c.original != c.uz) append(c.original).append('\n')
            append('\n')
        }
    }

    private fun ts(ms: Long): String {
        val h = ms / 3_600_000
        val m = ms / 60_000 % 60
        val s = ms / 1000 % 60
        val r = ms % 1000
        return String.format(java.util.Locale.US, "%02d:%02d:%02d,%03d", h, m, s, r)
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
