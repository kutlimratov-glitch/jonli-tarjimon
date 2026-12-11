export interface Cue {
  startMs: number;
  endMs: number;
  lang: string;
  original: string;
  uz: string;
  female: boolean | null;
}

interface StoredSubData {
  duration: number;
  lang: string;
  ranges: [number, number][];
  cues: Array<{
    s: number;
    e: number;
    l: string;
    o: string;
    u: string;
    g?: "f" | "m";
  }>;
}

const STORAGE_PREFIX = "tarjimon_sub_";

function simpleHash(str: string): string {
  let h1 = 0xdeadbeef;
  let h2 = 0x41c6ce57;
  for (let i = 0; i < str.length; i++) {
    const ch = str.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 2654435761);
    h2 = Math.imul(h2 ^ ch, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return (4294967296 * (2097151 & h2) + (h1 >>> 0)).toString(16);
}

/**
 * Port of SubStore.kt backed by localStorage.
 * Stores translated cues and processed ranges for video/audio files so reopening restores progress.
 */
export class SubStore {
  private storageKey: string;
  public durationMs: number;
  public lang = "";
  private cues: Cue[] = [];
  private ranges: [number, number][] = [];
  private dirty = 0;

  constructor(key: string, durationMs = 0) {
    this.storageKey = STORAGE_PREFIX + simpleHash(key);
    this.durationMs = durationMs;
    this.load();
  }

  add(c: Cue): void {
    if (this.cues.some((x) => Math.abs(x.startMs - c.startMs) < 400)) return;
    let i = this.cues.length;
    while (i > 0 && this.cues[i - 1].startMs > c.startMs) i--;
    this.cues.splice(i, 0, c);
    if (++this.dirty >= 3) this.save();
  }

  addRange(start: number, end: number): void {
    if (end <= start) return;
    this.ranges.push([start, end]);
    this.ranges.sort((a, b) => a[0] - b[0]);
    const merged: [number, number][] = [];
    for (const r of this.ranges) {
      const last = merged[merged.length - 1];
      if (last && r[0] <= last[1] + 1500) {
        last[1] = Math.max(last[1], r[1]);
      } else {
        merged.push([r[0], r[1]]);
      }
    }
    this.ranges = merged;
  }

  covered(t: number): boolean {
    const tt = this.durationMs > 0 ? Math.min(t, this.durationMs - 500) : t;
    return this.ranges.some((r) => tt >= r[0] && tt <= r[1]);
  }

  coveredEnd(t: number): number {
    const found = this.ranges.find((r) => t >= r[0] && t <= r[1]);
    return found ? found[1] : -1;
  }

  complete(): boolean {
    return (
      this.durationMs > 0 &&
      this.ranges.length === 1 &&
      this.ranges[0][0] <= 1500 &&
      this.ranges[0][1] >= this.durationMs - 1500
    );
  }

  progress(): number {
    if (this.durationMs <= 0) return 0;
    const sum = this.ranges.reduce((acc, r) => acc + Math.max(0, Math.min(r[1], this.durationMs) - r[0]), 0);
    return Math.max(0, Math.min(1, sum / this.durationMs));
  }

  at(t: number): Cue | null {
    let lo = 0;
    let hi = this.cues.length - 1;
    let best = -1;
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      if (this.cues[mid].startMs <= t) {
        best = mid;
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    if (best < 0) return null;
    const c = this.cues[best];
    return t <= c.endMs + 800 ? c : null;
  }

  count(): number {
    return this.cues.length;
  }

  allCues(): Cue[] {
    return [...this.cues];
  }

  clear(): void {
    this.cues = [];
    this.ranges = [];
    this.lang = "";
    try {
      localStorage.removeItem(this.storageKey);
    } catch {
      // ignore storage errors
    }
  }

  save(): void {
    this.dirty = 0;
    try {
      const data: StoredSubData = {
        duration: this.durationMs,
        lang: this.lang,
        ranges: this.ranges,
        cues: this.cues.map((c) => ({
          s: Math.round(c.startMs),
          e: Math.round(c.endMs),
          l: c.lang,
          o: c.original,
          u: c.uz,
          ...(c.female !== null ? { g: c.female ? "f" : "m" } : {}),
        })),
      };
      localStorage.setItem(this.storageKey, JSON.stringify(data));
    } catch {
      // ignore quota errors
    }
  }

  private load(): void {
    try {
      const raw = localStorage.getItem(this.storageKey);
      if (!raw) return;
      const o = JSON.parse(raw) as StoredSubData;
      if (this.durationMs <= 0 && o.duration) this.durationMs = o.duration;
      this.lang = o.lang || "";
      this.ranges = Array.isArray(o.ranges) ? o.ranges : [];
      this.cues = Array.isArray(o.cues)
        ? o.cues
            .map((c) => ({
              startMs: c.s,
              endMs: c.e,
              lang: c.l || "",
              original: c.o || "",
              uz: c.u || "",
              female: c.g === "f" ? true : c.g === "m" ? false : null,
            }))
            .sort((a, b) => a.startMs - b.startMs)
        : [];
    } catch {
      this.cues = [];
      this.ranges = [];
    }
  }

  toSrt(withOriginal: boolean): string {
    return this.cues
      .map((c, i) => {
        const lines = [`${i + 1}`, `${formatSrtTime(c.startMs)} --> ${formatSrtTime(c.endMs)}`, c.uz];
        if (withOriginal && c.original && c.original !== c.uz) {
          lines.push(c.original);
        }
        return lines.join("\n") + "\n";
      })
      .join("\n");
  }
}

function formatSrtTime(ms: number): string {
  const safe = Math.max(0, Math.floor(ms));
  const h = Math.floor(safe / 3_600_000);
  const m = Math.floor((safe / 60_000) % 60);
  const s = Math.floor((safe / 1000) % 60);
  const r = safe % 1000;
  return `${String(h).padStart(2, "0")}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")},${String(r).padStart(3, "0")}`;
}
