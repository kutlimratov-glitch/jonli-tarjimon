package uz.jonibek.tarjimon

import java.util.Locale

/** code = Whisper til kodi, nllb = NLLB-200 til kodi. */
data class Lang(val code: String, val nllb: String, val name: String)

object Langs {
    val all: List<Lang> = listOf(
        Lang("uz", "uzn_Latn", "O'zbekcha"),
        Lang("ru", "rus_Cyrl", "Ruscha"),
        Lang("en", "eng_Latn", "Inglizcha"),
        Lang("tr", "tur_Latn", "Turkcha"),
        Lang("kk", "kaz_Cyrl", "Qozoqcha"),
        Lang("ky", "kir_Cyrl", "Qirg'izcha"),
        Lang("tg", "tgk_Cyrl", "Tojikcha"),
        Lang("tk", "tuk_Latn", "Turkmancha"),
        Lang("az", "azj_Latn", "Ozarbayjoncha"),
        Lang("tt", "tat_Cyrl", "Tatarcha"),
        Lang("zh", "zho_Hans", "Xitoycha"),
        Lang("ko", "kor_Hang", "Koreyscha"),
        Lang("ja", "jpn_Jpan", "Yaponcha"),
        Lang("ar", "arb_Arab", "Arabcha"),
        Lang("fa", "pes_Arab", "Forscha"),
        Lang("hi", "hin_Deva", "Hindcha"),
        Lang("ur", "urd_Arab", "Urducha"),
        Lang("ps", "pbt_Arab", "Pushtucha"),
        Lang("de", "deu_Latn", "Nemischa"),
        Lang("fr", "fra_Latn", "Fransuzcha"),
        Lang("es", "spa_Latn", "Ispancha"),
        Lang("it", "ita_Latn", "Italyancha"),
        Lang("pt", "por_Latn", "Portugalcha"),
        Lang("uk", "ukr_Cyrl", "Ukraincha"),
        Lang("pl", "pol_Latn", "Polyakcha"),
        Lang("nl", "nld_Latn", "Gollandcha"),
        Lang("sv", "swe_Latn", "Shvedcha"),
        Lang("cs", "ces_Latn", "Chexcha"),
        Lang("ro", "ron_Latn", "Ruminiyacha"),
        Lang("hu", "hun_Latn", "Vengercha"),
        Lang("fi", "fin_Latn", "Fincha"),
        Lang("el", "ell_Grek", "Grekcha"),
        Lang("he", "heb_Hebr", "Ivritcha"),
        Lang("ka", "kat_Geor", "Gruzincha"),
        Lang("hy", "hye_Armn", "Armancha"),
        Lang("id", "ind_Latn", "Indonezcha"),
        Lang("ms", "zsm_Latn", "Malaycha"),
        Lang("vi", "vie_Latn", "Vyetnamcha"),
        Lang("th", "tha_Thai", "Taycha"),
        Lang("bn", "ben_Beng", "Bengalcha"),
    )

    fun byCode(code: String?): Lang? = all.firstOrNull { it.code == code }

    fun name(code: String?): String = byCode(code)?.name ?: (code ?: "?")

    fun locale(code: String): Locale = when (code) {
        "zh" -> Locale.SIMPLIFIED_CHINESE
        else -> Locale.forLanguageTag(code)
    }

    /** sherpa-onnx tilni "<|ru|>" yoki "ru" ko'rinishida qaytarishi mumkin. */
    fun normalizeWhisper(raw: String?): String =
        (raw ?: "").trim().removePrefix("<|").removeSuffix("|>").lowercase()
}
