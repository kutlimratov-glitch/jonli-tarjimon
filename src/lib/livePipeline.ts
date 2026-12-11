import {
  downsampleTo16k,
  estimateIsFemale,
  float32ToBase64Wav,
  VadSegmenter,
} from "./audioUtils";
import { Entry, Mode } from "./bus";
import { langByCode, langName } from "./langs";
import { speakText, stopSpeaking } from "./speaker";

export interface PipelineCallbacks {
  onStatus: (text: string) => void;
  onEntry: (entry: Entry) => void;
  onRunning: (mode: Mode) => void;
  onPartnerLang: (code: string) => void;
  onSubtitle: (text: string, durationMs: number) => void;
  getPartnerLang: () => string | null;
  isPartnerAuto: () => boolean;
  isSelfNow: () => boolean;
}

export class LivePipeline {
  private mode: Mode = null;
  private cb: PipelineCallbacks;
  private stream: MediaStream | null = null;
  private audioCtx: AudioContext | null = null;
  private processor: ScriptProcessorNode | null = null;
  private source: MediaStreamAudioSourceNode | null = null;
  private vad: VadSegmenter | null = null;
  private running = false;
  private speaking = false;
  private queue: Array<{ samples: Float32Array; self: boolean }> = [];
  private processing = false;

  constructor(cb: PipelineCallbacks) {
    this.cb = cb;
  }

  get currentMode(): Mode {
    return this.mode;
  }

  private listeningText(): string {
    return this.mode === "MEDIA"
      ? "Media tinglanmoqda…"
      : "Tinglanmoqda… gapiring";
  }

  async start(mode: "CONVERSATION" | "MEDIA"): Promise<void> {
    this.stop();
    this.mode = mode;
    this.running = true;
    this.queue = [];
    this.cb.onStatus("Ovozga ruxsat so'ralmoqda…");

    try {
      let stream: MediaStream;
      if (mode === "CONVERSATION") {
        stream = await navigator.mediaDevices.getUserMedia({
          audio: {
            echoCancellation: true,
            noiseSuppression: true,
            autoGainControl: true,
          },
          video: false,
        });
      } else {
        stream = await navigator.mediaDevices.getDisplayMedia({
          audio: true,
          video: true,
        });
        const audioTracks = stream.getAudioTracks();
        if (audioTracks.length === 0) {
          stream.getTracks().forEach((t) => t.stop());
          throw new Error(
            "Ovoz ulashilmadi. Oyna yoki brauzer varag'ini tanlashda 'Ovozni ulashish' (Share audio) ni belgilang."
          );
        }
        stream.getVideoTracks().forEach((t) => {
          t.onended = () => {
            if (this.running) this.stop();
          };
        });
      }

      if (!this.running) {
        stream.getTracks().forEach((t) => t.stop());
        return;
      }

      this.stream = stream;
      const AudioCtx =
        window.AudioContext ||
        (window as unknown as { webkitAudioContext: typeof AudioContext })
          .webkitAudioContext;
      const ctx = new AudioCtx();
      this.audioCtx = ctx;

      const audioOnlyStream = new MediaStream(stream.getAudioTracks());
      const source = ctx.createMediaStreamSource(audioOnlyStream);
      this.source = source;

      const processor = ctx.createScriptProcessor(4096, 1, 1);
      this.processor = processor;

      this.vad = new VadSegmenter({
        sampleRate: 16000,
        rmsThreshold: mode === "MEDIA" ? 0.01 : 0.014,
        minSilenceMs: mode === "MEDIA" ? 380 : 600,
        minSpeechMs: 320,
        maxSpeechMs: mode === "MEDIA" ? 8000 : 14000,
        onSegment: (samples) => {
          const isSelf = mode === "CONVERSATION" && this.cb.isSelfNow();
          const limit = mode === "MEDIA" ? 2 : 4;
          while (this.queue.length >= limit) this.queue.shift();
          this.queue.push({ samples, self: isSelf });
          void this.drainQueue();
        },
      });

      let wasSpeaking = false;
      processor.onaudioprocess = (ev) => {
        if (!this.running) return;
        if (this.mode === "CONVERSATION" && this.speaking) {
          wasSpeaking = true;
          return;
        }
        if (wasSpeaking) {
          this.vad?.reset();
          wasSpeaking = false;
        }
        const raw = ev.inputBuffer.getChannelData(0);
        const down = downsampleTo16k(raw, ctx.sampleRate);
        this.vad?.push(down);
      };

      // Connect through a zero-gain sink so ScriptProcessor fires without echoing mic to speakers
      const muteGain = ctx.createGain();
      muteGain.gain.value = 0;
      source.connect(processor);
      processor.connect(muteGain);
      muteGain.connect(ctx.destination);

      this.cb.onRunning(mode);
      this.cb.onStatus(this.listeningText());
    } catch (err) {
      const msg =
        err instanceof Error ? err.message : "Ovozni ochib bo'lmadi";
      this.stop(false);
      this.cb.onStatus(`Xato: ${msg}`);
    }
  }

  stop(updateStatus = true): void {
    const wasRunning = this.mode !== null;
    this.running = false;
    this.mode = null;
    this.queue = [];
    this.speaking = false;
    stopSpeaking();

    try {
      this.processor?.disconnect();
    } catch {
      // ignore
    }
    this.processor = null;

    try {
      this.source?.disconnect();
    } catch {
      // ignore
    }
    this.source = null;

    try {
      this.audioCtx?.close();
    } catch {
      // ignore
    }
    this.audioCtx = null;

    if (this.stream) {
      this.stream.getTracks().forEach((t) => {
        try {
          t.stop();
        } catch {
          // ignore
        }
      });
      this.stream = null;
    }

    this.vad = null;
    this.cb.onRunning(null);
    if (updateStatus && wasRunning) {
      this.cb.onStatus("To'xtatildi");
    }
  }

  private async drainQueue(): Promise<void> {
    if (this.processing) return;
    this.processing = true;
    try {
      while (this.running && this.queue.length > 0) {
        const seg = this.queue.shift()!;
        await this.processSegment(seg.samples, seg.self);
      }
    } finally {
      this.processing = false;
    }
  }

  private async processSegment(
    samples: Float32Array,
    isSelf: boolean
  ): Promise<void> {
    if (!this.running || samples.length < 16000 * 0.35) return;

    this.cb.onStatus("Aniqlanmoqda…");
    const audioBase64 = float32ToBase64Wav(samples, 16000);
    const partnerLang = this.cb.getPartnerLang();
    const partnerAuto = this.cb.isPartnerAuto();

    try {
      const res = await fetch("/api/stt-translate", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          audioBase64,
          mimeType: "audio/wav",
          mode: this.mode === "MEDIA" ? "media" : "conversation",
          targetLang: this.mode === "MEDIA" ? "uz" : undefined,
          partnerLang: partnerLang ?? undefined,
          forcedLang: isSelf ? "uz" : undefined,
          isSelf,
        }),
      });

      if (!res.ok) {
        const errData = (await res.json().catch(() => ({}))) as { error?: string };
        this.cb.onStatus(errData.error || "Tarjima xatosi");
        return;
      }

      const data = (await res.json()) as {
        empty?: boolean;
        srcLang?: string;
        tgtLang?: string;
        original?: string;
        translated?: string;
      };

      if (!this.running) return;

      if (data.empty || !data.original) {
        this.cb.onStatus(this.listeningText());
        return;
      }

      const srcLang = data.srcLang || "en";
      const tgtLang = data.tgtLang || "uz";
      const original = data.original;
      const translated = data.translated || "";

      if (this.mode === "CONVERSATION" && srcLang !== "uz") {
        if (partnerAuto && partnerLang !== srcLang && langByCode(srcLang)) {
          this.cb.onPartnerLang(srcLang);
        }
      }

      if (this.mode === "CONVERSATION" && srcLang === "uz" && !partnerLang) {
        this.cb.onEntry({
          id: `${Date.now()}-${Math.random()}`,
          original,
          srcLang: "uz",
          translated: "",
          tgtLang: "?",
          createdAt: Date.now(),
        });
        this.cb.onStatus("Suhbatdosh tilini tanlang yoki avval u gapirsin");
        return;
      }

      this.cb.onEntry({
        id: `${Date.now()}-${Math.random()}`,
        original,
        srcLang,
        translated,
        tgtLang,
        createdAt: Date.now(),
      });

      const subText = translated || original;
      if (this.mode === "MEDIA" && subText) {
        const dur = Math.min(12000, 4000 + subText.length * 70);
        this.cb.onSubtitle(subText, dur);
      }

      if (translated) {
        this.speaking = true;
        try {
          const isFemale = estimateIsFemale(samples, 16000);
          const ok = await speakText(translated, tgtLang, isFemale);
          if (this.running) {
            this.cb.onStatus(
              ok
                ? this.listeningText()
                : `${langName(tgtLang)} ovozi yo'q — faqat matn ko'rsatildi`
            );
          }
        } finally {
          this.speaking = false;
        }
      } else if (this.running) {
        this.cb.onStatus(this.listeningText());
      }
    } catch (err) {
      if (this.running) {
        this.cb.onStatus(
          `Xato: ${err instanceof Error ? err.message : "tarmoq xatosi"}`
        );
      }
    }
  }
}
