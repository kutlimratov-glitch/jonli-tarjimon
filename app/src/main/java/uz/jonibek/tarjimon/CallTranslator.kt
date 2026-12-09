package uz.jonibek.tarjimon

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Qo'ng'iroq paytidagi tarjima:
 *  - o'z gapimni (mening tilimda) matnga o'giraman va suhbatdoshga yuboraman;
 *  - suhbatdoshdan kelgan matnni O'Z tilimga tarjima qilib, ekranda ko'rsataman va ovozda aytaman.
 * Shunday qilib har bir telefon o'z egasining tiliga tarjima qiladi.
 */
class CallTranslator(
    private val ctx: Context,
    private val myLang: String,
    private val send: (text: String, lang: String, female: Boolean?) -> Unit,
    /** Ovozli tarjima aytilayotganda true — mikrofon va asl ovoz vaqtincha o'chiriladi. */
    private val onSpeaking: (Boolean) -> Unit,
) {
    private val micQueue = LinkedBlockingDeque<FloatArray>()
    private class Incoming(val text: String, val lang: String, val female: Boolean?)
    private val inQueue = LinkedBlockingDeque<Incoming>()
    @Volatile private var running = true
    @Volatile private var ready = false
    @Volatile var speaking = false
        private set
    private var micThread: Thread? = null
    private var inThread: Thread? = null

    fun start() {
        micThread = thread(name = "qongiroq-mikrofon") { micLoop() }
        inThread = thread(name = "qongiroq-tarjima") { inLoop() }
    }

    fun stop() {
        running = false
        micThread?.interrupt()
        inThread?.interrupt()
    }

    /** 16 kHz mono bo'lak (WebRTC mikrofonidan). */
    fun feedMic(samples: FloatArray) {
        if (!ready || speaking || CallBus.muted) return
        if (micQueue.size > 400) micQueue.pollFirst() // orqada qolib ketmaslik uchun
        micQueue.offerLast(samples)
    }

    /** Suhbatdoshdan kelgan matn. */
    fun receive(text: String, lang: String, female: Boolean?) {
        inQueue.offerLast(Incoming(text, lang, female))
    }

    private fun micLoop() {
        var vad: Vad? = null
        try {
            CallBus.status("Tarjima modellari ochilmoqda…")
            Models.copyAssets(ctx)
            Engines.ensure(ctx)
            Engines.lockLanguage(ctx, myLang)
            ready = true
            CallBus.status("Gaplashing — tarjima ishlayapti")
            vad = Vad(
                assetManager = null,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = Models.vadFile(ctx).absolutePath,
                        threshold = 0.5f,
                        minSilenceDuration = 0.6f,
                        minSpeechDuration = 0.25f,
                        windowSize = 512,
                        maxSpeechDuration = 15f,
                    ),
                    sampleRate = 16000,
                    numThreads = 1,
                    provider = "cpu",
                    debug = false,
                ),
            )
            val buf = FloatArray(512)
            var n = 0
            var wasPaused = false
            while (running) {
                val chunk = micQueue.poll(300, TimeUnit.MILLISECONDS) ?: continue
                if (speaking || CallBus.muted) {
                    wasPaused = true
                    continue
                }
                if (wasPaused) {
                    vad.reset(); n = 0; wasPaused = false
                }
                var i = 0
                while (i < chunk.size) {
                    val take = minOf(512 - n, chunk.size - i)
                    System.arraycopy(chunk, i, buf, n, take)
                    n += take; i += take
                    if (n == 512) {
                        vad.acceptWaveform(buf.copyOf())
                        n = 0
                        while (!vad.empty()) {
                            val seg = vad.front()
                            vad.pop()
                            recognizeMine(seg.samples)
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: OutOfMemoryError) {
            CallBus.status("Xotira yetmadi — bosh sahifada kichikroq modelni tanlang")
        } catch (e: Throwable) {
            if (running) CallBus.status("Tarjima xatosi: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            vad?.release()
        }
    }

    private fun recognizeMine(samples: FloatArray) {
        if (samples.size < 16000 * 4 / 10) return
        val stt = Engines.stt ?: return
        var text = stt.recognize(samples).first
        if (TextFilter.isJunk(text)) return
        if (myLang == "uz" && Translit.hasCyrillic(text)) text = Translit.cyrillicToLatin(text)
        send(text, myLang, VoicePitch.isFemale(samples))
        CallBus.line(CallLine(true, text, myLang, ""))
    }

    private fun inLoop() {
        try {
            while (running) {
                val msg = inQueue.poll(300, TimeUnit.MILLISECONDS) ?: continue
                val text = msg.text
                val lang = msg.lang
                // Modellar hali ochilmagan bo'lsa kutamiz
                while (running && !ready) Thread.sleep(200)
                if (!running) break
                val mt = Engines.mt ?: continue
                val src = Langs.byCode(lang)
                val tgt = Langs.byCode(myLang)
                val translated = if (lang == myLang || src == null || tgt == null) "" else
                    try { mt.translate(text, src.nllb, tgt.nllb) } catch (e: Throwable) { "" }
                CallBus.line(CallLine(false, text, lang, translated))
                if (translated.isNotBlank()) speak(translated, msg.female)
            }
        } catch (_: InterruptedException) {
        }
    }

    private fun speak(text: String, female: Boolean?) {
        val sp = Engines.speaker ?: return
        speaking = true
        onSpeaking(true)
        try {
            sp.speak(text, myLang, female)
        } catch (_: Throwable) {
        } finally {
            // Aks-sado mikrofonga tushmasligi uchun biroz kutamiz
            try { Thread.sleep(250) } catch (_: InterruptedException) {}
            speaking = false
            onSpeaking(false)
        }
    }
}

/** Whisper ba'zan sukutda "subtitr" kabi soxta matn chiqaradi — ularni tashlaymiz. */
object TextFilter {
    private val junkMarkers = listOf(
        "субтитр", "subtitles by", "amara.org", "thank you for watching", "thanks for watching",
        "продолжение следует", "подписывайтесь", "редактор субтитров", "please subscribe"
    )

    fun isJunk(t: String): Boolean {
        val s = t.trim().lowercase()
        if (s.length < 2) return true
        if (s.none { it.isLetter() }) return true
        return junkMarkers.any { s.contains(it) }
    }
}
