package uz.jonibek.tarjimon

import android.content.Context

/** Og'ir modellar bir marta yuklanadi va rejimlar o'rtasida qayta ishlatiladi. */
object Engines {
    @Volatile var stt: SpeechEngine? = null
        private set
    @Volatile var mt: NllbTranslator? = null
        private set
    @Volatile var speaker: Speaker? = null
        private set
    private var sttUz: SpeechEngine? = null
    private var loadedSize: String? = null
    /** Asosiy aniqlovchi qaysi tilga qotirilgan ("" = avtomatik). */
    private var sttLang: String = ""

    val threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

    @Synchronized
    fun ensure(ctx: Context) {
        val app = ctx.applicationContext
        val size = Models.whisperSize(app)
        if (!Models.ready(app, size)) throw IllegalStateException("Avval modellarni yuklab oling")
        Models.copyAssets(app)
        if (stt == null || loadedSize != size || sttLang != "") {
            stt?.release(); stt = null
            sttUz?.release(); sttUz = null
            Bus.status("Nutqni aniqlash modeli ochilmoqda…")
            stt = SpeechEngine(Models.whisperDir(app, size), "", threads)
            loadedSize = size
            sttLang = ""
        }
        if (mt == null) {
            Bus.status("Tarjima modeli ochilmoqda (biroz vaqt oladi)…")
            mt = NllbTranslator(Models.nllbDir(app), threads)
        }
        if (speaker == null) {
            Bus.status("Ovoz moduli tayyorlanmoqda…")
            speaker = Speaker(app)
        }
    }

    /**
     * Fayl tarjimasida: til aniqlangach, aniqlovchini shu tilga qotiramiz (kinoda til har gapda
     * "sakrab" ketmasligi uchun). Xotirani tejash uchun eski aniqlovchi o'rniga ochiladi.
     */
    @Synchronized
    fun lockLanguage(ctx: Context, lang: String): SpeechEngine {
        val cur = stt
        if (cur != null && sttLang == lang) return cur
        val app = ctx.applicationContext
        val size = loadedSize ?: Models.whisperSize(app)
        stt?.release(); stt = null
        Bus.status("Aniqlovchi ${Langs.name(lang)} tiliga sozlanmoqda…")
        return SpeechEngine(Models.whisperDir(app, size), lang, threads).also {
            stt = it; sttLang = lang; loadedSize = size
        }
    }

    /** Majburan o'zbekcha aniqlovchi (faqat kerak bo'lganda ochiladi — xotirani tejash uchun). */
    @Synchronized
    fun uzRecognizer(ctx: Context): SpeechEngine {
        sttUz?.let { return it }
        val app = ctx.applicationContext
        val size = loadedSize ?: Models.whisperSize(app)
        Bus.status("O'zbekcha aniqlash rejimi ochilmoqda…")
        return SpeechEngine(Models.whisperDir(app, size), "uz", threads).also { sttUz = it }
    }

    @Synchronized
    fun releaseAll() {
        stt?.release(); stt = null
        sttUz?.release(); sttUz = null
        mt?.close(); mt = null
        speaker?.release(); speaker = null
        loadedSize = null
        sttLang = ""
    }
}
