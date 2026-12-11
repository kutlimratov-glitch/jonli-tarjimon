/**
 * Audio resampling, WAV encoding, pitch estimation, and energy-based Voice Activity Detection (VAD).
 */

export function downsampleTo16k(input: Float32Array, inputRate: number): Float32Array {
  if (inputRate === 16000) return input;
  const ratio = inputRate / 16000;
  const outLen = Math.floor(input.length / ratio);
  const out = new Float32Array(outLen);
  for (let i = 0; i < outLen; i++) {
    const pos = i * ratio;
    const idx = Math.floor(pos);
    const frac = pos - idx;
    const a = input[idx] ?? 0;
    const b = input[Math.min(idx + 1, input.length - 1)] ?? a;
    out[i] = a + (b - a) * frac;
  }
  return out;
}

export function encodeWavBuffer(samples: Float32Array, sampleRate = 16000): ArrayBuffer {
  const numSamples = samples.length;
  const buffer = new ArrayBuffer(44 + numSamples * 2);
  const view = new DataView(buffer);

  const writeStr = (offset: number, str: string) => {
    for (let i = 0; i < str.length; i++) {
      view.setUint8(offset + i, str.charCodeAt(i));
    }
  };

  writeStr(0, "RIFF");
  view.setUint32(4, 36 + numSamples * 2, true);
  writeStr(8, "WAVE");
  writeStr(12, "fmt ");
  view.setUint32(16, 16, true); // PCM
  view.setUint16(20, 1, true); // Linear PCM
  writeStr(22, "");
  view.setUint16(22, 1, true); // Mono
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeStr(36, "data");
  view.setUint32(40, numSamples * 2, true);

  let offset = 44;
  for (let i = 0; i < numSamples; i++) {
    const s = Math.max(-1, Math.min(1, samples[i]));
    view.setInt16(offset, s < 0 ? s * 0x8000 : s * 0x7fff, true);
    offset += 2;
  }
  return buffer;
}

export function float32ToBase64Wav(samples: Float32Array, sampleRate = 16000): string {
  const buf = encodeWavBuffer(samples, sampleRate);
  const bytes = new Uint8Array(buf);
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

/**
 * Simple autocorrelation F0 estimator to approximate speaker gender for TTS voice selection
 * (matching VoicePitch.isFemale from the Android app).
 */
export function estimateIsFemale(samples: Float32Array, sampleRate = 16000): boolean | null {
  if (samples.length < sampleRate * 0.3) return null;
  const start = Math.floor(samples.length * 0.25);
  const win = Math.min(2048, samples.length - start);
  if (win < 512) return null;

  let energy = 0;
  for (let i = 0; i < win; i++) {
    const v = samples[start + i];
    energy += v * v;
  }
  if (Math.sqrt(energy / win) < 0.01) return null;

  const minLag = Math.floor(sampleRate / 320); // ~320 Hz
  const maxLag = Math.floor(sampleRate / 75);  // ~75 Hz
  let bestLag = -1;
  let bestCorr = 0;

  for (let lag = minLag; lag <= maxLag; lag++) {
    let corr = 0;
    let normA = 0;
    let normB = 0;
    for (let i = 0; i < win - lag; i++) {
      const a = samples[start + i];
      const b = samples[start + i + lag];
      corr += a * b;
      normA += a * a;
      normB += b * b;
    }
    const denom = Math.sqrt(normA * normB);
    const r = denom > 0 ? corr / denom : 0;
    if (r > bestCorr) {
      bestCorr = r;
      bestLag = lag;
    }
  }

  if (bestCorr < 0.35 || bestLag <= 0) return null;
  const f0 = sampleRate / bestLag;
  return f0 >= 165;
}

export interface VadOptions {
  sampleRate?: number;
  rmsThreshold?: number;
  minSpeechMs?: number;
  minSilenceMs?: number;
  maxSpeechMs?: number;
  preRollMs?: number;
  onSegment: (samples: Float32Array) => void;
}

export class VadSegmenter {
  private sampleRate: number;
  private rmsThreshold: number;
  private minSpeechSamples: number;
  private minSilenceSamples: number;
  private maxSpeechSamples: number;
  private preRollSamples: number;
  private onSegment: (samples: Float32Array) => void;

  private preRoll: number[] = [];
  private active: number[] = [];
  private speaking = false;
  private silenceCount = 0;

  constructor(opts: VadOptions) {
    this.sampleRate = opts.sampleRate ?? 16000;
    this.rmsThreshold = opts.rmsThreshold ?? 0.014;
    this.minSpeechSamples = Math.floor((this.sampleRate * (opts.minSpeechMs ?? 350)) / 1000);
    this.minSilenceSamples = Math.floor((this.sampleRate * (opts.minSilenceMs ?? 600)) / 1000);
    this.maxSpeechSamples = Math.floor((this.sampleRate * (opts.maxSpeechMs ?? 12000)) / 1000);
    this.preRollSamples = Math.floor((this.sampleRate * (opts.preRollMs ?? 200)) / 1000);
    this.onSegment = opts.onSegment;
  }

  reset(): void {
    this.preRoll = [];
    this.active = [];
    this.speaking = false;
    this.silenceCount = 0;
  }

  push(chunk: Float32Array): void {
    let sumSq = 0;
    for (let i = 0; i < chunk.length; i++) {
      sumSq += chunk[i] * chunk[i];
    }
    const rms = Math.sqrt(sumSq / Math.max(1, chunk.length));
    const hasVoice = rms >= this.rmsThreshold;

    if (!this.speaking) {
      for (let i = 0; i < chunk.length; i++) {
        this.preRoll.push(chunk[i]);
      }
      if (this.preRoll.length > this.preRollSamples) {
        this.preRoll.splice(0, this.preRoll.length - this.preRollSamples);
      }
      if (hasVoice) {
        this.speaking = true;
        this.silenceCount = 0;
        this.active = [...this.preRoll];
        this.preRoll = [];
      }
      return;
    }

    for (let i = 0; i < chunk.length; i++) {
      this.active.push(chunk[i]);
    }

    if (hasVoice) {
      this.silenceCount = 0;
    } else {
      this.silenceCount += chunk.length;
    }

    if (
      this.silenceCount >= this.minSilenceSamples ||
      this.active.length >= this.maxSpeechSamples
    ) {
      this.emitIfValid();
    }
  }

  flush(): void {
    if (this.speaking) {
      this.emitIfValid();
    }
  }

  private emitIfValid(): void {
    const out = new Float32Array(this.active);
    this.speaking = false;
    this.silenceCount = 0;
    this.active = [];
    this.preRoll = [];
    if (out.length >= this.minSpeechSamples) {
      this.onSegment(out);
    }
  }
}
