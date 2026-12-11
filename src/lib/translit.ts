const LAT_TO_CYR: Record<string, string> = {
  a: "а", b: "б", c: "с", d: "д", f: "ф", g: "г", h: "ҳ",
  i: "и", j: "ж", k: "к", l: "л", m: "м", n: "н", o: "о",
  p: "п", q: "қ", r: "р", s: "с", t: "т", u: "у", v: "в",
  w: "в", x: "х", y: "й", z: "з",
};

const CYR_TO_LAT: Record<string, string> = {
  а: "a", б: "b", в: "v", г: "g", д: "d", ж: "j", з: "z",
  и: "i", й: "y", к: "k", л: "l", м: "m", н: "n", о: "o",
  п: "p", р: "r", с: "s", т: "t", у: "u", ф: "f", х: "x",
  ц: "ts", ч: "ch", ш: "sh", щ: "sh", ъ: "'", ь: "", ы: "i",
  э: "e", ю: "yu", я: "ya", ё: "yo", ў: "o'", қ: "q", ғ: "g'",
  ҳ: "h",
};

function normApostrophes(s: string): string {
  return s
    .replace(/ʻ/g, "'")
    .replace(/‘/g, "'")
    .replace(/’/g, "'")
    .replace(/`/g, "'")
    .replace(/ʼ/g, "'");
}

function isLetter(ch: string): boolean {
  return /\p{L}/u.test(ch);
}

export function hasCyrillic(s: string): boolean {
  return /[\u0400-\u04FF]/.test(s);
}

export function latinToCyrillic(input: string): string {
  const s = normApostrophes(input);
  let outStr = "";
  let i = 0;
  while (i < s.length) {
    const c = s[i];
    const lower = c.toLowerCase();
    const upper = c !== lower && c === c.toUpperCase();
    const next = i + 1 < s.length ? s[i + 1].toLowerCase() : "\0";
    const prev = i > 0 ? s[i - 1] : " ";
    const wordStart = !isLetter(prev) && prev !== "'";
    let adv = 1;
    let out: string;

    if (lower === "o" && next === "'") {
      adv = 2;
      out = "ў";
    } else if (lower === "g" && next === "'") {
      adv = 2;
      out = "ғ";
    } else if (lower === "s" && next === "h") {
      adv = 2;
      out = "ш";
    } else if (lower === "c" && next === "h") {
      adv = 2;
      out = "ч";
    } else if (lower === "y" && next === "o") {
      adv = 2;
      out = "ё";
    } else if (lower === "y" && next === "u") {
      adv = 2;
      out = "ю";
    } else if (lower === "y" && next === "a") {
      adv = 2;
      out = "я";
    } else if (lower === "y" && next === "e" && wordStart) {
      adv = 2;
      out = "е";
    } else if (lower === "e") {
      out = wordStart ? "э" : "е";
    } else if (c === "'") {
      out = isLetter(prev) ? "ъ" : "";
    } else {
      out = LAT_TO_CYR[lower] ?? c;
    }

    if (upper) out = out.toUpperCase();
    outStr += out;
    i += adv;
  }
  return outStr;
}

export function cyrillicToLatin(input: string): string {
  let sb = "";
  for (let i = 0; i < input.length; i++) {
    const c = input[i];
    const lower = c.toLowerCase();
    const prev = i > 0 ? input[i - 1] : " ";
    const isUpper = c !== lower && c === c.toUpperCase();
    let out: string;
    if (lower === "е") {
      out = !isLetter(prev) ? "ye" : "e";
    } else {
      out = CYR_TO_LAT[lower] ?? c;
    }
    if (isUpper && out.length > 0) {
      out = out[0].toUpperCase() + out.slice(1);
    }
    sb += out;
  }
  return sb;
}
