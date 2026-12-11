import { loadPref, savePref } from "./bus";

export type CallPhase = "OFFLINE" | "IDLE" | "OUTGOING" | "INCOMING" | "CONNECTING" | "ACTIVE";

export interface CallLine {
  id: string;
  mine: boolean;
  original: string;
  lang: string;
  translated: string;
}

export function getMyCallNumber(): string {
  const existing = loadPref("tarjimon_call_number", "");
  if (/^\d{6}$/.test(existing)) return existing;
  const n = String(100000 + Math.floor(Math.random() * 900000));
  savePref("tarjimon_call_number", n);
  return n;
}

export function getMyCallLang(): string {
  return loadPref("tarjimon_my_lang", "uz") || "uz";
}

export function setMyCallLang(code: string): void {
  savePref("tarjimon_my_lang", code);
}

export function getLastDialed(): string {
  return loadPref("tarjimon_last_dialed", "");
}

export function setLastDialed(num: string): void {
  savePref("tarjimon_last_dialed", num);
}

export function getCallOnlinePref(): boolean {
  return loadPref("tarjimon_call_online", "false") === "true";
}

export function setCallOnlinePref(on: boolean): void {
  savePref("tarjimon_call_online", on ? "true" : "false");
}

export function peerIdFromNumber(num: string): string {
  return "jonlitarjimon-" + num.replace(/\D/g, "");
}

export function numberFromPeerId(id: string): string {
  return id.replace(/^jonlitarjimon-/, "");
}

export function prettyNumber(num: string): string {
  const digits = num.replace(/\D/g, "");
  return digits.length === 6 ? `${digits.slice(0, 3)} ${digits.slice(3)}` : digits;
}
