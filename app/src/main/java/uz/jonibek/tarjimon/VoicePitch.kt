package uz.jonibek.tarjimon

import kotlin.math.sqrt

/**
 * Gapiruvchi ovozining asosiy tonini (F0) o'lchaydi va ayol/erkak ekanini taxmin qiladi.
 * Erkaklar odatda 85–155 Hz, ayollar 165–255 Hz atrofida gapiradi.
 */
object VoicePitch {
    private const val SR = 16000
    private const val WIN = 640          // 40 ms
    private const val HOP = 480          // 30 ms
    private const val MIN_LAG = SR / 400 // 400 Hz
    private const val MAX_LAG = SR / 70  // 70 Hz
    private const val THRESHOLD_HZ = 165f

    /** true = ayol, false = erkak, null = aniqlab bo'lmadi (ovoz juda qisqa yoki shovqinli). */
    fun isFemale(x: FloatArray): Boolean? {
        val f0 = medianF0(x)
        if (f0 <= 0f) return null
        return f0 >= THRESHOLD_HZ
    }

    fun medianF0(x: FloatArray): Float {
        if (x.size < WIN + MAX_LAG + 1) return 0f
        var total = 0.0
        for (v in x) total += v * v
        val rms = sqrt(total / x.size)
        val f0s = ArrayList<Float>()
        val r = DoubleArray(MAX_LAG + 1)
        var start = 0
        var analysed = 0
        while (start + WIN + MAX_LAG < x.size && analysed < 150) {
            var fe = 0.0
            for (i in start until start + WIN) fe += x[i] * x[i]
            val frms = sqrt(fe / WIN)
            if (frms > rms * 0.7 && frms > 0.004) {
                analysed++
                var best = 0.0
                for (lag in MIN_LAG..MAX_LAG) {
                    var s = 0.0
                    var e2 = 0.0
                    for (i in 0 until WIN) {
                        val b = x[start + i + lag]
                        s += x[start + i] * b
                        e2 += b * b
                    }
                    val v = s / sqrt(fe * e2 + 1e-12)
                    r[lag] = v
                    if (v > best) best = v
                }
                if (best > 0.55) {
                    // Eng qisqa kuchli cho'qqini olamiz — "oktava pastga" xatosidan saqlanish uchun
                    var chosen = -1
                    for (lag in MIN_LAG + 1 until MAX_LAG) {
                        if (r[lag] >= best * 0.88 && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) {
                            chosen = lag; break
                        }
                    }
                    if (chosen > 0) f0s.add(SR.toFloat() / chosen)
                }
            }
            start += HOP
        }
        if (f0s.size < 4) return 0f
        f0s.sort()
        return f0s[f0s.size / 2]
    }
}
