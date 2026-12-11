export interface Lang {
  code: string;
  nllb: string;
  name: string;
  locale: string;
}

export const LANGS: Lang[] = [
  { code: "uz", nllb: "uzn_Latn", name: "O'zbekcha", locale: "uz-UZ" },
  { code: "ru", nllb: "rus_Cyrl", name: "Ruscha", locale: "ru-RU" },
  { code: "en", nllb: "eng_Latn", name: "Inglizcha", locale: "en-US" },
  { code: "tr", nllb: "tur_Latn", name: "Turkcha", locale: "tr-TR" },
  { code: "kk", nllb: "kaz_Cyrl", name: "Qozoqcha", locale: "kk-KZ" },
  { code: "ky", nllb: "kir_Cyrl", name: "Qirg'izcha", locale: "ky-KG" },
  { code: "tg", nllb: "tgk_Cyrl", name: "Tojikcha", locale: "tg-TJ" },
  { code: "tk", nllb: "tuk_Latn", name: "Turkmancha", locale: "tk-TM" },
  { code: "az", nllb: "azj_Latn", name: "Ozarbayjoncha", locale: "az-AZ" },
  { code: "tt", nllb: "tat_Cyrl", name: "Tatarcha", locale: "tt-RU" },
  { code: "zh", nllb: "zho_Hans", name: "Xitoycha", locale: "zh-CN" },
  { code: "ko", nllb: "kor_Hang", name: "Koreyscha", locale: "ko-KR" },
  { code: "ja", nllb: "jpn_Jpan", name: "Yaponcha", locale: "ja-JP" },
  { code: "ar", nllb: "arb_Arab", name: "Arabcha", locale: "ar-SA" },
  { code: "fa", nllb: "pes_Arab", name: "Forscha", locale: "fa-IR" },
  { code: "hi", nllb: "hin_Deva", name: "Hindcha", locale: "hi-IN" },
  { code: "ur", nllb: "urd_Arab", name: "Urducha", locale: "ur-PK" },
  { code: "ps", nllb: "pbt_Arab", name: "Pushtucha", locale: "ps-AF" },
  { code: "de", nllb: "deu_Latn", name: "Nemischa", locale: "de-DE" },
  { code: "fr", nllb: "fra_Latn", name: "Fransuzcha", locale: "fr-FR" },
  { code: "es", nllb: "spa_Latn", name: "Ispancha", locale: "es-ES" },
  { code: "it", nllb: "ita_Latn", name: "Italyancha", locale: "it-IT" },
  { code: "pt", nllb: "por_Latn", name: "Portugalcha", locale: "pt-PT" },
  { code: "uk", nllb: "ukr_Cyrl", name: "Ukraincha", locale: "uk-UA" },
  { code: "pl", nllb: "pol_Latn", name: "Polyakcha", locale: "pl-PL" },
  { code: "nl", nllb: "nld_Latn", name: "Gollandcha", locale: "nl-NL" },
  { code: "sv", nllb: "swe_Latn", name: "Shvedcha", locale: "sv-SE" },
  { code: "cs", nllb: "ces_Latn", name: "Chexcha", locale: "cs-CZ" },
  { code: "ro", nllb: "ron_Latn", name: "Ruminiyacha", locale: "ro-RO" },
  { code: "hu", nllb: "hun_Latn", name: "Vengercha", locale: "hu-HU" },
  { code: "fi", nllb: "fin_Latn", name: "Fincha", locale: "fi-FI" },
  { code: "el", nllb: "ell_Grek", name: "Grekcha", locale: "el-GR" },
  { code: "he", nllb: "heb_Hebr", name: "Ivritcha", locale: "he-IL" },
  { code: "ka", nllb: "kat_Geor", name: "Gruzincha", locale: "ka-GE" },
  { code: "hy", nllb: "hye_Armn", name: "Armancha", locale: "hy-AM" },
  { code: "id", nllb: "ind_Latn", name: "Indonezcha", locale: "id-ID" },
  { code: "ms", nllb: "zsm_Latn", name: "Malaycha", locale: "ms-MY" },
  { code: "vi", nllb: "vie_Latn", name: "Vyetnamcha", locale: "vi-VN" },
  { code: "th", nllb: "tha_Thai", name: "Taycha", locale: "th-TH" },
  { code: "bn", nllb: "ben_Beng", name: "Bengalcha", locale: "bn-BD" },
];

export const PARTNER_LANGS = LANGS.filter((l) => l.code !== "uz");

export function langByCode(code: string | null | undefined): Lang | undefined {
  if (!code) return undefined;
  const norm = normalizeLangCode(code);
  return LANGS.find((l) => l.code === norm);
}

export function langName(code: string | null | undefined): string {
  return langByCode(code)?.name ?? (code || "?");
}

export function langLocale(code: string): string {
  return langByCode(code)?.locale ?? code;
}

export function normalizeLangCode(raw: string | null | undefined): string {
  return (raw ?? "")
    .trim()
    .replace(/^<\|/, "")
    .replace(/\|>$/, "")
    .toLowerCase()
    .split("-")[0];
}
