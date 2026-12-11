import {
  downsampleTo16k,
  estimateIsFemale,
  float32ToBase64Wav,
  VadSegmenter,
} from "./audioUtils";
import { langByCode, langName } from "./langs";
import { SubStore } from "./subStore";

export function formatMmSs(ms: number): string {
  const t = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(t / 3600);
  const m = Math.floor((t / 60) % 60);
  const s = t % 60;
  if (h > 0) {
    return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  }
  return `${m}:${String(s).padStart(2, "0")}`;
}

/**
 * Port of FileTranscriber.kt + AudioDecode.kt using Web Audio API decodeAudioData.
 * Decodes local video/audio file into 16kHz mono PCM, segments speech with VAD,
 * and translates segments in sequence starting from `startMs`, caching into SubStore.
 */
export class FileTranscriber {
  private file: File;
  private store: SubStore;
  public readonly startMs: number;
  private forcedLang: string;
  private onStatus: (msg: string) => void;
  private onUpdate: () => void;

  public cancelled = false;
  public finished = false;
  public frontierMs: number;

  private votes = new Map<string, number>();
  private segCount = 0;

  constructor(
    file: File,
    store: SubStore,
    startMs: number,
    forcedLang: string,
    onStatus: (msg: string) => void,
    onUpdate: () => void
  ) {
    this.file = file;
    this.store = store;
    this.startMs = startMs;
    this.frontierMs = startMs;
    this.forcedLang = forcedLang;
    this.onStatus = onStatus;
    this.onUpdate = onUpdate;
  }

  cancel(): void {
    this.cancelled = true;
  }

  async run(): Promise<void> {
    try {
      this.onStatus("Audio dekod qilinmoqda…");
      const arrayBuf = await this.file.arrayBuffer();
      if (this.cancelled) return;

      const AudioCtx =
        window.AudioContext ||
        (window as unknown as { webkitAudioContext: typeof AudioContext })
          .webkitAudioContext;
      const ctx = new AudioCtx();
      let audioBuf: AudioBuffer;
      try {
        audioBuf = await ctx.decodeAudioData(arrayBuf.slice(0));
      } finally {
        await ctx.close().catch(() => {});
      }
      if (this.cancelled) return;

      const durationMs = Math.round(audioBuf.duration * 1000);
      if (durationMs > 0 && this.store.durationMs <= 0) {
        this.store.durationMs = durationMs;
      }

      // Mix to mono and downsample to 16kHz
      const numCh = audioBuf.numberOfChannels;
      const len = audioBuf.length;
      const mono = new Float32Array(len);
      for (let c = 0; c < numCh; c++) {
        const chData = audioBuf.getChannelData(c);
        for (let i = 0; i < len; i++) {
          mono[i] += chData[i] / numCh;
        }
      }
      const pcm16k = downsampleTo16k(mono, audioBuf.sampleRate);

      let from = this.startMs;
      while (!this.cancelled) {
        while (true) {
          const e = this.store.coveredEnd(from);
          if (e < 0 || e <= from) break;
          from = e;
        }
        if (this.store.durationMs > 0 && from >= this.store.durationMs - 1000) {
          break;
        }
        const reachedEnd = await this.runFrom(pcm16k, from);
        if (this.cancelled) break;
        if (reachedEnd) {
          const gap = this.firstGap();
          if (gap < 0) break;
          from = gap;
        } else {
          from = this.frontierMs;
        }
      }

      this.store.save();
      if (!this.cancelled) {
        this.onStatus(
          this.store.complete()
            ? `Tarjima to'liq tayyor (${this.store.count()} ta gap)`
            : "Tarjima to'xtadi"
        );
      }
    } catch (err) {
      if (!this.cancelled) {
        const msg = err instanceof Error ? err.message : "dekod xatosi";
        this.onStatus(`Xato: ${msg}`);
      }
    } finally {
      this.finished = true;
      this.store.save();
      this.onUpdate();
    }
  }

  private firstGap(): number {
    let t = 0;
    const d = this.store.durationMs;
    if (d <= 0) return -1;
    while (t < d - 1500) {
      const e = this.store.coveredEnd(t);
      if (e < 0 || e <= t) return t;
      t = e + 1;
    }
    return -1;
  }

  private async runFrom(pcm16k: Float32Array, from: number): Promise<boolean> {
    const startSample = Math.max(0, Math.floor((from * 16000) / 1000));
    const segments: Array<{ samples: Float32Array; startMs: number; endMs: number }> = [];
    let currentCursorSample = startSample;

    const vad = new VadSegmenter({
      sampleRate: 16000,
      rmsThreshold: 0.011,
      minSilenceMs: 360,
      minSpeechMs: 300,
      maxSpeechMs: 9500,
      onSegment: (samples) => {
        const endSample = currentCursorSample;
        const sMs = Math.max(from, Math.round((endSample - samples.length) / 16));
        const eMs = Math.round(endSample / 16);
        segments.push({ samples, startMs: sMs, endMs: eMs });
      },
    });

    this.onStatus(`Tarjima qilinmoqda… ${formatMmSs(from)} dan`);
    const STEP = 512;
    let hitCovered = false;
    let lastCheckedMs = from;

    for (let idx = startSample; idx < pcm16k.length; idx += STEP) {
      if (this.cancelled) return false;
      const slice = pcm16k.subarray(idx, Math.min(pcm16k.length, idx + STEP));
      currentCursorSample = idx + slice.length;
      vad.push(slice);

      const nowMs = Math.round(currentCursorSample / 16);
      if (nowMs - lastCheckedMs >= 3000) {
        lastCheckedMs = nowMs;
        if (
          nowMs > from + 2000 &&
          this.store.coveredEnd(nowMs) > nowMs + 2000
        ) {
          hitCovered = true;
          break;
        }
      }
    }

    if (!hitCovered) {
      vad.flush();
    }

    // Process detected speech segments sequentially so playback unpauses progressively
    for (const seg of segments) {
      if (this.cancelled) return false;
      await this.handleSegment(seg.samples, seg.startMs, seg.endMs);
      this.store.addRange(from, seg.endMs);
      this.frontierMs = Math.max(this.frontierMs, seg.endMs);
      this.onUpdate();
    }

    if (this.cancelled) return false;
    const endMs = hitCovered
      ? Math.round(currentCursorSample / 16)
      : this.store.durationMs > 0
      ? this.store.durationMs
      : Math.round(pcm16k.length / 16);

    this.store.addRange(from, endMs);
    this.frontierMs = Math.max(this.frontierMs, endMs);
    this.onUpdate();
    return !hitCovered;
  }

  private async handleSegment(
    samples: Float32Array,
    startMs: number,
    endMs: number
  ): Promise<void> {
    if (samples.length < 16000 * 0.35) return;
    const locked = this.forcedLang || this.store.lang;
    const audioBase64 = float32ToBase64Wav(samples, 16000);

    try {
      const res = await fetch("/api/stt-translate", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          audioBase64,
          mimeType: "audio/wav",
          mode: "file",
          forcedLang: locked || undefined,
          targetLang: "uz",
        }),
      });
      if (!res.ok) return;
      const data = (await res.json()) as {
        empty?: boolean;
        srcLang?: string;
        original?: string;
        translated?: string;
      };
      if (data.empty || !data.original) return;

      const detected = data.srcLang || "en";
      if (!this.store.lang) {
        if (this.forcedLang) {
          this.store.lang = this.forcedLang;
        } else if (langByCode(detected)) {
          this.segCount++;
          const v = (this.votes.get(detected) ?? 0) + 1;
          this.votes.set(detected, v);
          if (v >= 3 || this.segCount >= 6) {
            let best = detected;
            let bestVotes = 0;
            for (const [k, cnt] of this.votes.entries()) {
              if (cnt > bestVotes) {
                best = k;
                bestVotes = cnt;
              }
            }
            this.store.lang = best;
            this.onStatus(`Kino tili: ${langName(best)}`);
          }
        }
      }

      const uz =
        detected === "uz"
          ? data.original
          : data.translated || data.original;

      this.store.add({
        startMs,
        endMs,
        lang: this.store.lang || detected,
        original: data.original,
        uz,
        female: estimateIsFemale(samples, 16000),
      });
    } catch {
      // skip failed segment without stopping entire file
    }
  }
}
