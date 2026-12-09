package uz.jonibek.tarjimon

import android.content.Context
import android.media.AudioRecord
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Ovoz -> gap bo'laklari (VAD) -> matn (Whisper) -> tarjima (NLLB) -> ovoz (TTS).
 * Ikki oqim: biri ovozni o'qiydi, ikkinchisi tarjima qiladi.
 */
class Pipeline(
    private val ctx: Context,
    val mode: Mode,
    private val record: AudioRecord,
) {
    private class Segment(val samples: FloatArray, val self: Boolean)

    private val queue = LinkedBlockingDeque<Segment>()
    @Volatile private var running = true
    @Volatile private var speaking = false
    private var reader: Thread? = null
    private var worker: Thread? = null

    fun start() {
        worker = thread(name = "tarjima") { workLoop() }
        reader = thread(name = "ovoz-oqish") { readLoop() }
    }

    fun stop() {
        running = false
        try { record.stop() } catch (_: Exception) {}
        worker?.interrupt()
    }

    private fun readLoop() {
        var vad: Vad? = null
        try {
            Models.copyAssets(ctx)
            vad = Vad(
                assetManager = null,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = Models.vadFile(ctx).absolutePath,
                        threshold = 0.5f,
                        minSilenceDuration = if (mode == Mode.MEDIA) 0.35f else 0.6f,
                        minSpeechDuration = 0.25f,
                        windowSize = 512,
                        maxSpeechDuration = if (mode == Mode.MEDIA) 8f else 15f,
                    ),
                    sampleRate = 16000,
                    numThreads = 1,
                    provider = "cpu",
                    debug = false,
                ),
            )
            val buf = ShortArray(512)
            val fbuf = FloatArray(512)
            var wasSpeaking = false
            record.startRecording()
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) {
                    if (!running) break
                    Thread.sleep(10)
                    continue
                }
                // Suhbat rejimida tarjima ovozi mikrofonga qaytib tushmasin
                if (mode == Mode.CONVERSATION && speaking) {
                    wasSpeaking = true
                    continue
                }
                if (wasSpeaking) {
                    vad.reset()
                    wasSpeaking = false
                }
                val f = if (n == fbuf.size) fbuf else FloatArray(n)
                for (i in 0 until n) f[i] = buf[i] / 32768f
                vad.acceptWaveform(f)
                while (!vad.empty()) {
                    val seg = vad.front()
                    vad.pop()
                    enqueue(Segment(seg.samples, mode == Mode.CONVERSATION && Bus.isSelfNow()))
                }
            }
        } catch (e: Throwable) {
            if (running) Bus.status("Ovoz xatosi: ${e.message}")
        } finally {
            try { record.stop() } catch (_: Exception) {}
            record.release()
            vad?.release()
        }
    }

    private fun enqueue(seg: Segment) {
        // Media rejimida real vaqtdan orqada qolmaslik uchun eski bo'laklar tashlanadi
        val limit = if (mode == Mode.MEDIA) 2 else 4
        while (queue.size >= limit) queue.pollFirst()
        queue.offerLast(seg)
    }

    private fun workLoop() {
        try {
            Bus.status("Modellar ochilmoqda…")
            Engines.ensure(ctx)
        } catch (e: Throwable) {
            Bus.status("Xato: ${e.message ?: e.javaClass.simpleName}")
            running = false
            try { record.stop() } catch (_: Exception) {}
            return
        }
        Bus.status(listeningText())
        while (running) {
            val seg = try {
                queue.poll(500, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                break
            } ?: continue
            try {
                process(seg)
            } catch (e: OutOfMemoryError) {
                Bus.status("Xotira yetmadi. Sozlamada kichikroq modelni tanlang.")
            } catch (e: Throwable) {
                Bus.status("Xato: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun listeningText() = when (mode) {
        Mode.MEDIA -> "Media tinglanmoqda…"
        Mode.CONVERSATION -> "Tinglanmoqda… gapiring"
    }

    private fun process(seg: Segment) {
        val stt = Engines.stt ?: return
        val mt = Engines.mt ?: return
        val speaker = Engines.speaker ?: return
        if (seg.samples.size < 16000 * 4 / 10) return // 0.4 soniyadan qisqa

        Bus.status("Aniqlanmoqda…")
        var text: String
        var lang: String
        if (seg.self) {
            text = Engines.uzRecognizer(ctx).recognize(seg.samples).first
            lang = "uz"
        } else {
            val r = stt.recognize(seg.samples)
            text = r.first
            lang = r.second
            // Suhbatdosh tili qo'lda tanlangan bo'lsa: boshqa til aniqlansa, bu ehtimol mening o'zbekcha gapim
            val partner = Bus.partnerLang
            if (mode == Mode.CONVERSATION && !Bus.partnerAuto && partner != null &&
                lang != partner && lang != "uz"
            ) {
                text = Engines.uzRecognizer(ctx).recognize(seg.samples).first
                lang = "uz"
            }
        }
        if (isJunk(text)) {
            Bus.status(listeningText())
            return
        }
        if (lang == "uz" && Translit.hasCyrillic(text)) text = Translit.cyrillicToLatin(text)

        val target: String = when (mode) {
            Mode.MEDIA -> {
                if (lang == "uz") {
                    Bus.entry(Entry(text, "uz", "", "uz"))
                    Bus.status(listeningText())
                    return
                }
                "uz"
            }
            Mode.CONVERSATION -> {
                if (lang == "uz") {
                    val p = Bus.partnerLang
                    if (p == null) {
                        Bus.entry(Entry(text, "uz", "", "?"))
                        Bus.status("Suhbatdosh tilini tanlang yoki avval u gapirsin")
                        return
                    }
                    p
                } else {
                    if (Bus.partnerAuto && Bus.partnerLang != lang) Bus.partner(lang)
                    "uz"
                }
            }
        }

        val src = Langs.byCode(lang)
        if (src == null) {
            Bus.status("Bu til hozircha qo'llab-quvvatlanmaydi: $lang")
            return
        }
        val tgt = Langs.byCode(target) ?: return

        Bus.status("Tarjima qilinmoqda…")
        val translated = mt.translate(text, src.nllb, tgt.nllb)
        Bus.entry(Entry(text, lang, translated, target))

        speaking = true
        try {
            val ok = speaker.speak(translated, target, VoicePitch.isFemale(seg.samples))
            Bus.status(if (ok) listeningText() else "Telefonda ${tgt.name} ovozi yo'q — faqat matn ko'rsatildi")
        } finally {
            speaking = false
        }
    }

    private val junkMarkers = listOf(
        "субтитр", "subtitles by", "amara.org", "thank you for watching", "thanks for watching",
        "продолжение следует", "подписывайтесь", "редактор субтитров", "please subscribe"
    )

    private fun isJunk(t: String): Boolean {
        val s = t.trim().lowercase()
        if (s.length < 2) return true
        if (s.none { it.isLetter() }) return true
        return junkMarkers.any { s.contains(it) }
    }
}
