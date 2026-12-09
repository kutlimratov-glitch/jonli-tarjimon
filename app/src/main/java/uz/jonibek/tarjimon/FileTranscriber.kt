package uz.jonibek.tarjimon

import android.content.Context
import android.net.Uri
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Fayl ovozini ketma-ket tarjima qiladi: dekod -> VAD -> Whisper -> NLLB -> SubStore.
 * startMs dan boshlaydi; oldin ishlangan qismga yetganda uning oxiriga sakraydi.
 * forcedLang bo'sh bo'lsa kino tili birinchi gaplardan aniqlanadi va qotiriladi.
 */
class FileTranscriber(
    private val ctx: Context,
    private val uri: Uri,
    private val store: SubStore,
    val startMs: Long,
    private val forcedLang: String,
    private val onStatus: (String) -> Unit,
) : Thread("fayl-tarjima") {

    @Volatile var cancelled = false
        private set
    /** Hozir qayergacha ishlandi (ms). */
    @Volatile var frontierMs: Long = startMs
        private set
    @Volatile var finished = false
        private set

    private val votes = HashMap<String, Int>()
    private var segCount = 0

    fun cancel() {
        cancelled = true
    }

    override fun run() {
        try {
            onStatus("Modellar ochilmoqda…")
            Models.copyAssets(ctx)
            Engines.ensure(ctx)
            val lang0 = forcedLang.ifEmpty { store.lang }
            if (lang0.isNotEmpty()) Engines.lockLanguage(ctx, lang0)

            var from = startMs
            while (!cancelled) {
                // Boshlanish nuqtasi allaqachon ishlangan bo'lsa — oxiriga sakraymiz
                while (true) {
                    val e = store.coveredEnd(from)
                    if (e < 0 || e <= from) break
                    from = e
                }
                if (store.durationMs > 0 && from >= store.durationMs - 1000) break
                val reachedEnd = runFrom(from)
                if (cancelled) break
                if (reachedEnd) {
                    // Fayl oxiriga yetdik. Boshida ishlanmagan joy qolgan bo'lsa — o'sha yerdan.
                    val gap = firstGap()
                    if (gap < 0) break
                    from = gap
                } else {
                    from = frontierMs
                }
            }
            store.save()
            if (!cancelled) onStatus(if (store.complete()) "Tarjima to'liq tayyor (${store.count()} ta gap)" else "Tarjima to'xtadi")
        } catch (e: OutOfMemoryError) {
            onStatus("Xotira yetmadi. Bosh sahifada kichikroq modelni (base/tiny) tanlang.")
        } catch (e: Throwable) {
            if (!cancelled) onStatus("Xato: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            finished = true
            store.save()
        }
    }

    private fun firstGap(): Long {
        var t = 0L
        val d = store.durationMs
        if (d <= 0) return -1
        while (t < d - 1500) {
            val e = store.coveredEnd(t)
            if (e < 0) return t
            if (e <= t) return t
            t = e + 1
        }
        return -1
    }

    /** true = fayl oxiriga yetildi; false = oldin ishlangan qismga yetib to'xtadi. */
    private fun runFrom(from: Long): Boolean {
        val vad = Vad(
            assetManager = null,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = Models.vadFile(ctx).absolutePath,
                    threshold = 0.5f,
                    minSilenceDuration = 0.35f,
                    minSpeechDuration = 0.25f,
                    windowSize = 512,
                    maxSpeechDuration = 10f,
                ),
                sampleRate = 16000,
                numThreads = 1,
                provider = "cpu",
                debug = false,
            ),
        )
        var fed = 0L // VAD ga berilgan namunalar soni
        var hitCovered = false
        val pending = FloatArray(512)
        var pn = 0
        try {
            onStatus("Tarjima qilinmoqda… ${fmt(from)} dan")
            AudioDecode.run(ctx, uri, from, { cancelled || hitCovered }) { chunk ->
                var i = 0
                while (i < chunk.size) {
                    val take = minOf(512 - pn, chunk.size - i)
                    System.arraycopy(chunk, i, pending, pn, take)
                    pn += take; i += take
                    if (pn == 512) {
                        vad.acceptWaveform(pending.copyOf())
                        fed += 512
                        pn = 0
                        drain(vad, from)
                    }
                }
                val nowMs = from + fed / 16
                // Gap ichida bo'lsa uning boshini hali bilmaymiz — ehtiyot uchun 10 s orqaga
                val safe = if (vad.isSpeechDetected()) nowMs - 10_000 else nowMs
                if (safe > from) {
                    store.addRange(from, safe)
                    frontierMs = safe
                }
                // Keyingi qism oldin ishlangan bo'lsa — to'xtaymiz
                if (nowMs > from + 2000 && store.coveredEnd(nowMs) > nowMs + 2000 &&
                    !vad.isSpeechDetected()
                ) hitCovered = true
            }
            if (cancelled) return false
            if (hitCovered) {
                val end = from + fed / 16
                store.addRange(from, end)
                frontierMs = end
                return false
            }
            vad.flush()
            drain(vad, from)
            val end = if (store.durationMs > 0) store.durationMs else from + fed / 16
            store.addRange(from, end)
            frontierMs = end
            return true
        } finally {
            vad.release()
        }
    }

    private fun drain(vad: Vad, from: Long) {
        while (!vad.empty()) {
            val seg = vad.front()
            vad.pop()
            if (cancelled) return
            val s = from + seg.start / 16L
            val e = s + seg.samples.size / 16L
            handle(seg.samples, s, e)
        }
    }

    private fun handle(samples: FloatArray, s: Long, e: Long) {
        if (samples.size < 16000 * 4 / 10) return
        val mt = Engines.mt ?: return
        val stt = Engines.stt ?: return
        val r = stt.recognize(samples)
        var text = r.first
        var lang = store.lang.ifEmpty { forcedLang.ifEmpty { r.second } }
        if (isJunk(text)) return

        // Til hali qotirilmagan bo'lsa — ovoz beramiz; 3 ta bir xil natijadan keyin qotiramiz
        if (store.lang.isEmpty()) {
            if (forcedLang.isNotEmpty()) {
                store.lang = forcedLang
            } else if (Langs.byCode(r.second) != null) {
                segCount++
                val v = (votes[r.second] ?: 0) + 1
                votes[r.second] = v
                if (v >= 3 || segCount >= 6) {
                    val best = votes.maxByOrNull { it.value }!!.key
                    store.lang = best
                    lang = best
                    Engines.lockLanguage(ctx, best)
                    onStatus("Kino tili: ${Langs.name(best)}")
                }
            }
        }
        val src = Langs.byCode(lang) ?: return
        if (lang == "uz" && Translit.hasCyrillic(text)) text = Translit.cyrillicToLatin(text)
        val uz = if (lang == "uz") text else mt.translate(text, src.nllb, "uzn_Latn")
        store.add(Cue(s, e, lang, text, uz, VoicePitch.isFemale(samples)))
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

    companion object {
        fun fmt(ms: Long): String {
            val t = ms / 1000
            return if (t >= 3600) String.format(java.util.Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
            else String.format(java.util.Locale.US, "%d:%02d", t / 60, t % 60)
        }
    }
}
