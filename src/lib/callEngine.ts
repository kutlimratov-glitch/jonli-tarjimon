import {
  downsampleTo16k,
  estimateIsFemale,
  float32ToBase64Wav,
  VadSegmenter,
} from "./audioUtils";
import {
  CallLine,
  CallPhase,
  getMyCallLang,
  getMyCallNumber,
  numberFromPeerId,
  peerIdFromNumber,
  prettyNumber,
} from "./callHelpers";
import { langName } from "./langs";
import { Signaling } from "./signaling";
import { speakText, stopSpeaking } from "./speaker";

const ICE_SERVERS: RTCIceServer[] = [
  { urls: "stun:stun.l.google.com:19302" },
  { urls: "stun:stun1.l.google.com:19302" },
  {
    urls: [
      "turn:openrelay.metered.ca:80",
      "turn:openrelay.metered.ca:443",
      "turn:openrelay.metered.ca:443?transport=tcp",
    ],
    username: "openrelayproject",
    credential: "openrelayproject",
  },
];

export interface CallEngineListener {
  onState: (phase: CallPhase, peer: string | null, status: string) => void;
  onLine: (line: CallLine) => void;
  onClearLines: () => void;
}

export class CallEngine {
  private listener: CallEngineListener;
  private signaling: Signaling | null = null;
  private pc: RTCPeerConnection | null = null;
  private dc: RTCDataChannel | null = null;
  private localStream: MediaStream | null = null;
  private remoteAudioEl: HTMLAudioElement | null = null;
  private micAudioCtx: AudioContext | null = null;
  private micProcessor: ScriptProcessorNode | null = null;
  private micSource: MediaStreamAudioSourceNode | null = null;
  private vad: VadSegmenter | null = null;

  public phase: CallPhase = "OFFLINE";
  public peerId: string | null = null;
  public status = "Qo'ng'iroqlar o'chirilgan";
  public muted = false;
  public speaker = true;
  public hearOriginal = true;

  private pendingOffer: Record<string, unknown> | null = null;
  private pendingCandidates: RTCIceCandidateInit[] = [];
  private remoteSet = false;
  private pendingDial: string | null = null;
  private ringTimeoutTimer: number | null = null;
  private ringOscTimer: number | null = null;
  private ringAudioCtx: AudioContext | null = null;
  private speaking = false;
  private outQueue: Float32Array[] = [];
  private processingOut = false;
  private inQueue: Array<{ text: string; lang: string; female: boolean | null }> = [];
  private processingIn = false;

  constructor(listener: CallEngineListener) {
    this.listener = listener;
  }

  private setState(phase: CallPhase, peer: string | null, status: string): void {
    this.phase = phase;
    this.peerId = peer;
    this.status = status;
    this.listener.onState(phase, peer, status);
  }

  private setStatus(status: string): void {
    this.status = status;
    this.listener.onState(this.phase, this.peerId, status);
  }

  goOnline(): void {
    if (this.signaling) {
      if (this.phase === "OFFLINE" && this.signaling.online) {
        this.setState("IDLE", null, "Tayyor. Qo'ng'iroqlarni qabul qiladi");
      }
      return;
    }
    this.setState("OFFLINE", null, "Serverga ulanmoqda…");
    const myId = peerIdFromNumber(getMyCallNumber());
    this.signaling = new Signaling(myId, {
      onOnline: (online) => {
        if (this.pc || this.phase === "INCOMING") return;
        const dial = this.pendingDial;
        if (online && dial) {
          this.pendingDial = null;
          void this.startCall(dial);
          return;
        }
        if (online) {
          this.setState("IDLE", null, "Tayyor. Qo'ng'iroqlarni qabul qiladi");
        } else {
          this.setState(
            "OFFLINE",
            null,
            "Internet yo'q yoki server javob bermayapti — qayta ulanmoqda…"
          );
        }
      },
      onMessage: (type, src, payload) => {
        this.handleSignal(type, src, payload);
      },
    });
    this.signaling.connect();
  }

  goOffline(): void {
    this.pendingDial = null;
    this.endCall("Qo'ng'iroqlar o'chirilgan");
    this.signaling?.close();
    this.signaling = null;
    this.setState("OFFLINE", null, "Qo'ng'iroqlar o'chirilgan");
  }

  async startCall(number: string): Promise<void> {
    const digits = number.replace(/\D/g, "");
    if (!this.signaling || !this.signaling.online) {
      this.pendingDial = digits;
      this.goOnline();
      this.setStatus("Serverga ulanmoqda… ulangach chaqiriladi");
      window.setTimeout(() => {
        if (this.pendingDial === digits) {
          this.pendingDial = null;
          this.setStatus("Serverga ulanib bo'lmadi — internetni tekshiring");
        }
      }, 20000);
      return;
    }
    if (this.peerId) return;
    const dst = peerIdFromNumber(digits);
    if (dst === peerIdFromNumber(getMyCallNumber())) {
      this.setStatus("O'z raqamingizga qo'ng'iroq qilib bo'lmaydi");
      return;
    }

    this.listener.onClearLines();
    this.setState("OUTGOING", dst, `Chaqirilmoqda: ${prettyNumber(digits)}…`);

    try {
      await this.createPeer();
      const offer = await this.pc!.createOffer();
      await this.pc!.setLocalDescription(offer);
      this.signaling.send("OFFER", dst, {
        sdp: offer.sdp,
        lang: getMyCallLang(),
      });
      this.startRingTimeout();
    } catch (err) {
      this.endCall(
        `Ulanish xatosi: ${err instanceof Error ? err.message : "mikrofon yoki WebRTC xatosi"}`
      );
    }
  }

  async accept(): Promise<void> {
    const offer = this.pendingOffer;
    const dst = this.peerId;
    if (!offer || !dst) return;
    this.stopRinging();
    this.clearRingTimeout();
    this.listener.onClearLines();
    this.setState("CONNECTING", dst, "Ulanmoqda…");

    try {
      await this.createPeer();
      await this.setRemote({
        type: "offer",
        sdp: String(offer.sdp || ""),
      });
      const answer = await this.pc!.createAnswer();
      await this.pc!.setLocalDescription(answer);
      this.signaling?.send("ANSWER", dst, {
        sdp: answer.sdp,
        lang: getMyCallLang(),
      });
      this.pendingOffer = null;
    } catch (err) {
      this.endCall(
        `Ulanish xatosi: ${err instanceof Error ? err.message : "xato"}`
      );
    }
  }

  decline(): void {
    if (this.peerId) {
      this.signaling?.send("LEAVE", this.peerId, { reason: "declined" });
    }
    this.endCall("Rad etildi");
  }

  hangup(): void {
    if (this.peerId) {
      this.signaling?.send("LEAVE", this.peerId, { reason: "hangup" });
    }
    this.endCall("Qo'ng'iroq tugadi");
  }

  applySettings(): void {
    const active = !this.speaking && !this.muted;
    this.localStream?.getAudioTracks().forEach((t) => {
      t.enabled = active;
    });
    if (this.remoteAudioEl) {
      this.remoteAudioEl.volume =
        this.speaking || !this.hearOriginal ? 0 : this.speaker ? 1 : 0.45;
    }
  }

  private handleSignal(
    type: string,
    src: string,
    payload: Record<string, unknown>
  ): void {
    switch (type) {
      case "OFFER":
        this.onOffer(src, payload);
        break;
      case "ANSWER":
        if (src === this.peerId && this.pc) {
          this.clearRingTimeout();
          this.setState("CONNECTING", src, "Ulanmoqda…");
          void this.setRemote({
            type: "answer",
            sdp: String(payload.sdp || ""),
          });
        }
        break;
      case "CANDIDATE":
        if (src === this.peerId) {
          const cand: RTCIceCandidateInit = {
            candidate: String(payload.c || ""),
            sdpMid: payload.mid ? String(payload.mid) : undefined,
            sdpMLineIndex:
              typeof payload.idx === "number" ? payload.idx : undefined,
          };
          if (this.remoteSet && this.pc) {
            void this.pc.addIceCandidate(cand).catch(() => {});
          } else {
            this.pendingCandidates.push(cand);
          }
        }
        break;
      case "LEAVE":
        if (src === this.peerId) {
          const reason = String(payload.reason || "");
          const msg =
            reason === "busy"
              ? "Abonent band"
              : reason === "declined"
              ? "Abonent rad etdi"
              : reason === "noanswer"
              ? "Javob berilmadi"
              : "Suhbatdosh qo'ng'iroqni tugatdi";
          this.endCall(msg);
        }
        break;
      case "EXPIRE":
        if (src === this.peerId || this.phase === "OUTGOING") {
          this.endCall(
            "Abonent hozir tarmoqda emas (ilovasi yopiq yoki qo'ng'iroqlar o'chirilgan)"
          );
        }
        break;
    }
  }

  private onOffer(src: string, payload: Record<string, unknown>): void {
    if (this.peerId && src !== this.peerId) {
      this.signaling?.send("LEAVE", src, { reason: "busy" });
      return;
    }
    this.pendingOffer = payload;
    this.setState(
      "INCOMING",
      src,
      `Kiruvchi qo'ng'iroq: ${prettyNumber(numberFromPeerId(src))}`
    );
    this.startRinging();
    this.startRingTimeout();
  }

  private async setRemote(desc: RTCSessionDescriptionInit): Promise<void> {
    if (!this.pc) return;
    await this.pc.setRemoteDescription(desc);
    this.remoteSet = true;
    for (const c of this.pendingCandidates) {
      await this.pc.addIceCandidate(c).catch(() => {});
    }
    this.pendingCandidates = [];
  }

  private async createPeer(): Promise<void> {
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: true,
        noiseSuppression: true,
        autoGainControl: true,
      },
      video: false,
    });
    this.localStream = stream;
    stream.getAudioTracks().forEach((t) => {
      t.enabled = !this.muted;
    });

    const pc = new RTCPeerConnection({ iceServers: ICE_SERVERS });
    this.pc = pc;
    this.remoteSet = false;
    this.pendingCandidates = [];

    stream.getTracks().forEach((track) => pc.addTrack(track, stream));

    // Negotiated DataChannel id=0 matching Android CallService.kt
    const dc = pc.createDataChannel("tarjima", {
      negotiated: true,
      id: 0,
      ordered: true,
    });
    dc.onmessage = (ev) => {
      try {
        const text =
          typeof ev.data === "string"
            ? ev.data
            : new TextDecoder().decode(ev.data as ArrayBuffer);
        const o = JSON.parse(text) as {
          t?: string;
          o?: string;
          l?: string;
          g?: string;
        };
        if (o.t === "say" && o.o) {
          const female = o.g === "f" ? true : o.g === "m" ? false : null;
          this.inQueue.push({
            text: o.o,
            lang: o.l || "en",
            female,
          });
          void this.drainIncoming();
        }
      } catch {
        // ignore malformed packets
      }
    };
    this.dc = dc;

    pc.onicecandidate = (ev) => {
      if (ev.candidate && this.peerId) {
        this.signaling?.send("CANDIDATE", this.peerId, {
          c: ev.candidate.candidate,
          mid: ev.candidate.sdpMid ?? "",
          idx: ev.candidate.sdpMLineIndex ?? 0,
        });
      }
    };

    pc.ontrack = (ev) => {
      const remoteStream = ev.streams[0] || new MediaStream([ev.track]);
      if (!this.remoteAudioEl) {
        this.remoteAudioEl = new Audio();
        this.remoteAudioEl.autoplay = true;
      }
      this.remoteAudioEl.srcObject = remoteStream;
      this.applySettings();
      this.remoteAudioEl.play().catch(() => {});
    };

    pc.oniceconnectionstatechange = () => {
      const s = pc.iceConnectionState;
      if (s === "connected" || s === "completed") {
        if (this.phase !== "ACTIVE") {
          this.setState(
            "ACTIVE",
            this.peerId,
            "Gaplashing — tarjima ishlayapti"
          );
        }
      } else if (s === "failed") {
        this.endCall("Ulanib bo'lmadi (internet yoki tarmoq cheklovi)");
      } else if (s === "disconnected") {
        this.setStatus("Aloqa uzilib qoldi — tiklanmoqda…");
      }
    };

    // Start local VAD capture for outgoing speech translation
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext: typeof AudioContext })
        .webkitAudioContext;
    const ctx = new AudioCtx();
    this.micAudioCtx = ctx;
    const src = ctx.createMediaStreamSource(stream);
    this.micSource = src;
    const proc = ctx.createScriptProcessor(4096, 1, 1);
    this.micProcessor = proc;

    this.vad = new VadSegmenter({
      sampleRate: 16000,
      rmsThreshold: 0.014,
      minSilenceMs: 600,
      minSpeechMs: 350,
      maxSpeechMs: 14000,
      onSegment: (samples) => {
        if (this.outQueue.length > 4) this.outQueue.shift();
        this.outQueue.push(samples);
        void this.drainOutgoing();
      },
    });

    let wasPaused = false;
    proc.onaudioprocess = (ev) => {
      if (!this.pc) return;
      if (this.speaking || this.muted) {
        wasPaused = true;
        return;
      }
      if (wasPaused) {
        this.vad?.reset();
        wasPaused = false;
      }
      const raw = ev.inputBuffer.getChannelData(0);
      this.vad?.push(downsampleTo16k(raw, ctx.sampleRate));
    };

    const muteGain = ctx.createGain();
    muteGain.gain.value = 0;
    src.connect(proc);
    proc.connect(muteGain);
    muteGain.connect(ctx.destination);
  }

  private async drainOutgoing(): Promise<void> {
    if (this.processingOut) return;
    this.processingOut = true;
    try {
      while (this.pc && this.outQueue.length > 0) {
        const samples = this.outQueue.shift()!;
        const myLang = getMyCallLang();
        const audioBase64 = float32ToBase64Wav(samples, 16000);
        try {
          const res = await fetch("/api/stt-translate", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              audioBase64,
              mimeType: "audio/wav",
              forcedLang: myLang,
              targetLang: myLang,
              mode: "call",
            }),
          });
          if (!res.ok) continue;
          const data = (await res.json()) as {
            empty?: boolean;
            original?: string;
          };
          if (data.empty || !data.original) continue;
          const female = estimateIsFemale(samples, 16000);
          if (this.dc && this.dc.readyState === "open") {
            const msg: Record<string, string> = {
              t: "say",
              o: data.original,
              l: myLang,
            };
            if (female !== null) msg.g = female ? "f" : "m";
            this.dc.send(JSON.stringify(msg));
          }
          this.listener.onLine({
            id: `${Date.now()}-${Math.random()}`,
            mine: true,
            original: data.original,
            lang: myLang,
            translated: "",
          });
        } catch {
          // ignore transient network error during call
        }
      }
    } finally {
      this.processingOut = false;
    }
  }

  private async drainIncoming(): Promise<void> {
    if (this.processingIn) return;
    this.processingIn = true;
    try {
      while (this.pc && this.inQueue.length > 0) {
        const msg = this.inQueue.shift()!;
        const myLang = getMyCallLang();
        let translated = "";
        if (msg.lang !== myLang) {
          try {
            const res = await fetch("/api/translate", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({
                text: msg.text,
                srcLang: msg.lang,
                tgtLang: myLang,
              }),
            });
            if (res.ok) {
              const data = (await res.json()) as { translated?: string };
              translated = data.translated || "";
            }
          } catch {
            // fallback: show original
          }
        }
        this.listener.onLine({
          id: `${Date.now()}-${Math.random()}`,
          mine: false,
          original: msg.text,
          lang: msg.lang,
          translated,
        });
        if (translated) {
          this.speaking = true;
          this.applySettings();
          try {
            const ok = await speakText(translated, myLang, msg.female);
            if (!ok && this.pc) {
              this.setStatus(
                `${langName(myLang)} ovozi yo'q — matn ko'rsatildi`
              );
            }
          } finally {
            await new Promise((r) => setTimeout(r, 250));
            this.speaking = false;
            this.applySettings();
          }
        }
      }
    } finally {
      this.processingIn = false;
    }
  }

  private startRingTimeout(): void {
    this.clearRingTimeout();
    this.ringTimeoutTimer = window.setTimeout(() => {
      if (this.phase === "OUTGOING") {
        if (this.peerId) {
          this.signaling?.send("LEAVE", this.peerId, { reason: "noanswer" });
        }
        this.endCall("Javob berilmadi");
      } else if (this.phase === "INCOMING") {
        this.endCall("Javobsiz qo'ng'iroq");
      }
    }, 45000);
  }

  private clearRingTimeout(): void {
    if (this.ringTimeoutTimer !== null) {
      clearTimeout(this.ringTimeoutTimer);
      this.ringTimeoutTimer = null;
    }
  }

  private startRinging(): void {
    this.stopRinging();
    try {
      const AudioCtx =
        window.AudioContext ||
        (window as unknown as { webkitAudioContext: typeof AudioContext })
          .webkitAudioContext;
      const ctx = new AudioCtx();
      this.ringAudioCtx = ctx;
      const playTone = () => {
        if (!this.ringAudioCtx) return;
        const osc = ctx.createOscillator();
        const gain = ctx.createGain();
        osc.type = "sine";
        osc.frequency.setValueAtTime(440, ctx.currentTime);
        osc.frequency.setValueAtTime(523.25, ctx.currentTime + 0.25);
        gain.gain.setValueAtTime(0.08, ctx.currentTime);
        gain.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.7);
        osc.connect(gain);
        gain.connect(ctx.destination);
        osc.start();
        osc.stop(ctx.currentTime + 0.72);
      };
      playTone();
      this.ringOscTimer = window.setInterval(playTone, 1800);
    } catch {
      // ignore autoplay block
    }
  }

  private stopRinging(): void {
    if (this.ringOscTimer !== null) {
      clearInterval(this.ringOscTimer);
      this.ringOscTimer = null;
    }
    if (this.ringAudioCtx) {
      try {
        this.ringAudioCtx.close();
      } catch {
        // ignore
      }
      this.ringAudioCtx = null;
    }
  }

  private endCall(message: string): void {
    this.clearRingTimeout();
    this.stopRinging();
    stopSpeaking();
    this.speaking = false;
    this.outQueue = [];
    this.inQueue = [];

    try {
      this.micProcessor?.disconnect();
    } catch {
      // ignore
    }
    this.micProcessor = null;

    try {
      this.micSource?.disconnect();
    } catch {
      // ignore
    }
    this.micSource = null;

    try {
      this.micAudioCtx?.close();
    } catch {
      // ignore
    }
    this.micAudioCtx = null;

    if (this.localStream) {
      this.localStream.getTracks().forEach((t) => {
        try {
          t.stop();
        } catch {
          // ignore
        }
      });
      this.localStream = null;
    }

    if (this.remoteAudioEl) {
      try {
        this.remoteAudioEl.pause();
        this.remoteAudioEl.srcObject = null;
      } catch {
        // ignore
      }
      this.remoteAudioEl = null;
    }

    try {
      this.dc?.close();
    } catch {
      // ignore
    }
    this.dc = null;

    try {
      this.pc?.close();
    } catch {
      // ignore
    }
    this.pc = null;

    this.vad = null;
    this.pendingOffer = null;
    this.pendingCandidates = [];
    this.remoteSet = false;

    const online = this.signaling?.online === true;
    this.setState(online ? "IDLE" : "OFFLINE", null, message);
  }
}
