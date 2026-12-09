package uz.jonibek.tarjimon

/** Oddiy chiziqli resempler (oqimli): istalgan chastota -> 16 kHz. */
class Resampler(private val outRate: Int = 16000) {
    private var last = 0f
    private var pos = 0.0

    fun process(x: FloatArray, inRate: Int): FloatArray {
        if (x.isEmpty()) return x
        if (inRate == outRate) return x
        val step = inRate.toDouble() / outRate
        val n = x.size
        val out = FloatArray(((n + 1) / step).toInt() + 2)
        var k = 0
        var p = pos
        while (p < n - 1 && k < out.size) {
            val i = Math.floor(p).toInt()
            val a = if (i < 0) last else x[i]
            val b = x[i + 1]
            out[k++] = a + (b - a) * (p - i).toFloat()
            p += step
        }
        pos = p - n
        last = x[n - 1]
        return if (k == out.size) out else out.copyOf(k)
    }
}
