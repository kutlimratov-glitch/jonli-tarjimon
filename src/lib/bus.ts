export type Mode = "CONVERSATION" | "MEDIA" | null;
export type WhisperSize = "tiny" | "base" | "small";

export interface Entry {
  id: string;
  original: string;
  srcLang: string;
  translated: string;
  tgtLang: string;
  createdAt: number;
}

const PREF_WHISPER = "tarjimon_whisper_size";
const PREF_PARTNER = "tarjimon_partner_lang";
const PREF_OVERLAY = "tarjimon_overlay";
const PREF_MODELS_READY = "tarjimon_models_ready";

export const WHISPER_SIZES: Array<{ value: WhisperSize; label: string }> = [
  { value: "tiny", label: "Tez (tiny) — sifat past" },
  { value: "base", label: "O'rtacha (base)" },
  { value: "small", label: "Aniq (small) — tavsiya, ~1.3 GB jami" },
];

export function loadPref(key: string, fallback = ""): string {
  try {
    return localStorage.getItem(key) ?? fallback;
  } catch {
    return fallback;
  }
}

export function savePref(key: string, value: string): void {
  try {
    localStorage.setItem(key, value);
  } catch {
    // ignore
  }
}

export function removePref(key: string): void {
  try {
    localStorage.removeItem(key);
  } catch {
    // ignore
  }
}

export function getSavedWhisperSize(): WhisperSize {
  const v = loadPref(PREF_WHISPER, "small");
  return v === "tiny" || v === "base" || v === "small" ? v : "small";
}

export function setSavedWhisperSize(size: WhisperSize): void {
  savePref(PREF_WHISPER, size);
}

export function getSavedPartnerLang(): string | null {
  const v = loadPref(PREF_PARTNER, "");
  return v || null;
}

export function setSavedPartnerLang(code: string | null): void {
  if (code) savePref(PREF_PARTNER, code);
  else removePref(PREF_PARTNER);
}

export function getSavedOverlay(): boolean {
  return loadPref(PREF_OVERLAY, "false") === "true";
}

export function setSavedOverlay(on: boolean): void {
  savePref(PREF_OVERLAY, on ? "true" : "false");
}

export function getSavedModelsReady(size: WhisperSize): boolean {
  return loadPref(`${PREF_MODELS_READY}_${size}`, "false") === "true";
}

export function setSavedModelsReady(size: WhisperSize, ready: boolean): void {
  savePref(`${PREF_MODELS_READY}_${size}`, ready ? "true" : "false");
}
