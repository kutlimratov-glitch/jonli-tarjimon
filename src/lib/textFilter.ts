const JUNK_MARKERS = [
  "субтитр",
  "subtitles by",
  "amara.org",
  "thank you for watching",
  "thanks for watching",
  "продолжение следует",
  "подписывайтесь",
  "редактор субтитров",
  "please subscribe",
];

export function isJunkText(t: string): boolean {
  const s = t.trim().toLowerCase();
  if (s.length < 2) return true;
  if (!/\p{L}/u.test(s)) return true;
  return JUNK_MARKERS.some((m) => s.includes(m));
}
