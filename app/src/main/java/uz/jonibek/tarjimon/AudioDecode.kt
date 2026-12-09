package uz.jonibek.tarjimon

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * Video yoki audio fayldagi ovozni 16 kHz mono float ko'rinishida bo'lak-bo'lak beradi.
 * Telefonning o'z dekoderlari ishlatiladi (mp3, aac, m4a, mp4, mkv, webm, ogg, wav, 3gp ...).
 */
object AudioDecode {

    /** Fayl davomiyligi (ms) yoki noma'lum bo'lsa 0. */
    fun durationMs(ctx: Context, uri: Uri): Long {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true &&
                    f.containsKey(MediaFormat.KEY_DURATION)
                ) return f.getLong(MediaFormat.KEY_DURATION) / 1000
            }
        } catch (_: Exception) {
        } finally {
            ex.release()
        }
        return 0
    }

    /**
     * startMs dan boshlab dekodlaydi. sink har safar 16 kHz mono bo'lak oladi.
     * cancelled() true bo'lsa to'xtaydi.
     */
    fun run(
        ctx: Context,
        uri: Uri,
        startMs: Long,
        cancelled: () -> Boolean,
        sink: (FloatArray) -> Unit,
    ) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i; fmt = f; break
                }
            }
            if (track < 0 || fmt == null) throw IllegalStateException("Faylda ovoz yo'lagi topilmadi")
            ex.selectTrack(track)
            val startUs = startMs * 1000
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()

            var inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var floatPcm = false
            val rs = Resampler()
            val info = MediaCodec.BufferInfo()
            var inEos = false
            var outEos = false

            while (!outEos && !cancelled()) {
                if (!inEos) {
                    val ii = c.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = c.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inEos = true
                        } else {
                            c.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = c.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = c.outputFormat
                    inRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    floatPcm = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi >= 0) {
                    if (info.size > 0 && info.presentationTimeUs >= startUs - 30_000) {
                        val ob = c.getOutputBuffer(oi)!!
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        ob.order(ByteOrder.nativeOrder())
                        val mono: FloatArray
                        if (floatPcm) {
                            val fb = ob.asFloatBuffer()
                            val frames = fb.remaining() / channels
                            mono = FloatArray(frames)
                            for (i in 0 until frames) {
                                var s = 0f
                                for (ch in 0 until channels) s += fb.get(i * channels + ch)
                                mono[i] = s / channels
                            }
                        } else {
                            val sb = ob.asShortBuffer()
                            val frames = sb.remaining() / channels
                            mono = FloatArray(frames)
                            for (i in 0 until frames) {
                                var s = 0f
                                for (ch in 0 until channels) s += sb.get(i * channels + ch)
                                mono[i] = s / (channels * 32768f)
                            }
                        }
                        val out = rs.process(mono, inRate)
                        if (out.isNotEmpty()) sink(out)
                    }
                    c.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                }
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            ex.release()
        }
    }

    /** Oddiy chiziqli resempler (oqimli): istalgan chastota -> 16 kHz. */
    private class Resampler(private val outRate: Int = 16000) {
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
}
