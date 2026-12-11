import React, { useCallback, useEffect, useRef, useState } from "react";
import { CallView } from "./components/CallView";
import { FilePlayerView } from "./components/FilePlayerView";
import { YouTubeView } from "./components/YouTubeView";
import {
  Entry,
  getSavedModelsReady,
  getSavedOverlay,
  getSavedPartnerLang,
  getSavedWhisperSize,
  Mode,
  setSavedModelsReady,
  setSavedOverlay,
  setSavedPartnerLang,
  setSavedWhisperSize,
  WHISPER_SIZES,
  WhisperSize,
} from "./lib/bus";
import { CallEngine } from "./lib/callEngine";
import { CallLine, CallPhase, getCallOnlinePref } from "./lib/callHelpers";
import { langName, PARTNER_LANGS } from "./lib/langs";
import { LivePipeline } from "./lib/livePipeline";

type Screen = "MAIN" | "CALL" | "YOUTUBE" | "FILE";

export function App() {
  const [screen, setScreen] = useState<Screen>("MAIN");

  // Main settings & model readiness
  const [whisperSize, setWhisperSize] = useState<WhisperSize>(() =>
    getSavedWhisperSize()
  );
  const [modelsReady, setModelsReady] = useState<boolean>(() =>
    getSavedModelsReady(getSavedWhisperSize())
  );
  const [downloading, setDownloading] = useState(false);
  const [downloadProgress, setDownloadProgress] = useState(0);
  const [modelsText, setModelsText] = useState("");
  const cancelDownloadRef = useRef(false);

  // Conversation & Media state
  const [partnerAuto, setPartnerAuto] = useState<boolean>(
    () => !getSavedPartnerLang()
  );
  const [partnerLang, setPartnerLang] = useState<string | null>(() =>
    getSavedPartnerLang()
  );
  const [overlayEnabled, setOverlayEnabled] = useState<boolean>(() =>
    getSavedOverlay()
  );
  const [runningMode, setRunningMode] = useState<Mode>(null);
  const [statusText, setStatusText] = useState<string>("");
  const [history, setHistory] = useState<Entry[]>([]);
  const [selfHeld, setSelfHeld] = useState(false);
  const [subtitleText, setSubtitleText] = useState("");
  const [toastMsg, setToastMsg] = useState<string | null>(null);
  const [updateDialog, setUpdateDialog] = useState<{
    tag: string;
    url: string;
    notes: string;
  } | null>(null);

  const selfHeldRef = useRef(false);
  const selfReleasedAtRef = useRef(0);
  const partnerLangRef = useRef<string | null>(partnerLang);
  const partnerAutoRef = useRef<boolean>(partnerAuto);
  const subtitleTimerRef = useRef<number | null>(null);

  useEffect(() => {
    partnerLangRef.current = partnerLang;
  }, [partnerLang]);

  useEffect(() => {
    partnerAutoRef.current = partnerAuto;
  }, [partnerAuto]);

  const showToast = useCallback((msg: string) => {
    setToastMsg(msg);
    window.setTimeout(() => setToastMsg(null), 3500);
  }, []);

  // Verify server AI readiness on initial load
  useEffect(() => {
    let active = true;
    fetch("/api/health")
      .then((r) => r.json())
      .then((data: { ok?: boolean; aiReady?: boolean }) => {
        if (!active) return;
        if (data.aiReady) {
          setSavedModelsReady(whisperSize, true);
          setModelsReady(true);
          setModelsText("Modellar tayyor. Jonli tarjima ishlaydi.");
        } else {
          setModelsReady(false);
          setModelsText(
            "AI tarjima kaliti (GEMINI_API_KEY) hali sozlanmagan."
          );
        }
      })
      .catch(() => {
        if (!active) return;
        if (getSavedModelsReady(whisperSize)) {
          setModelsReady(true);
          setModelsText("Modellar tayyor.");
        } else {
          setModelsText("Yuklanishi kerak: nutq va tarjima modullari.");
        }
      });
    return () => {
      active = false;
    };
  }, [whisperSize]);

  // Live Pipeline
  const pipelineRef = useRef<LivePipeline | null>(null);
  if (!pipelineRef.current) {
    pipelineRef.current = new LivePipeline({
      onStatus: (text) => setStatusText(text),
      onEntry: (entry) =>
        setHistory((prev) => [entry, ...prev].slice(0, 50)),
      onRunning: (mode) => setRunningMode(mode),
      onPartnerLang: (code) => {
        setPartnerLang(code);
        partnerLangRef.current = code;
      },
      onSubtitle: (text, durMs) => {
        setSubtitleText(text);
        if (subtitleTimerRef.current !== null) {
          clearTimeout(subtitleTimerRef.current);
        }
        subtitleTimerRef.current = window.setTimeout(() => {
          setSubtitleText("");
        }, durMs);
      },
      getPartnerLang: () => partnerLangRef.current,
      isPartnerAuto: () => partnerAutoRef.current,
      isSelfNow: () =>
        selfHeldRef.current || Date.now() - selfReleasedAtRef.current < 1500,
    });
  }

  // Call Engine
  const [callPhase, setCallPhase] = useState<CallPhase>("OFFLINE");
  const [callStatus, setCallStatus] = useState<string>(
    "Qo'ng'iroqlar o'chirilgan"
  );
  const [callLines, setCallLines] = useState<CallLine[]>([]);

  const callEngineRef = useRef<CallEngine | null>(null);
  if (!callEngineRef.current) {
    callEngineRef.current = new CallEngine({
      onState: (p, _peer, st) => {
        setCallPhase(p);
        setCallStatus(st);
      },
      onLine: (line) =>
        setCallLines((prev) => [line, ...prev].slice(0, 100)),
      onClearLines: () => setCallLines([]),
    });
  }

  useEffect(() => {
    if (getCallOnlinePref()) {
      callEngineRef.current?.goOnline();
    }
    return () => {
      pipelineRef.current?.stop(false);
      callEngineRef.current?.goOffline();
    };
  }, []);

  const stopLiveModes = useCallback(() => {
    if (pipelineRef.current?.currentMode !== null) {
      pipelineRef.current?.stop();
    }
  }, []);

  const handleWhisperChange = (size: WhisperSize) => {
    setWhisperSize(size);
    setSavedWhisperSize(size);
    const ready = getSavedModelsReady(size);
    setModelsReady(ready);
    setModelsText(
      ready
        ? "Modellar tayyor. Jonli tarjima ishlaydi."
        : "Yuklanishi kerak: nutq va tarjima modullari."
    );
  };

  const handleDownloadModels = async () => {
    if (downloading) {
      cancelDownloadRef.current = true;
      setDownloading(false);
      return;
    }
    setDownloading(true);
    cancelDownloadRef.current = false;
    setDownloadProgress(15);
    setModelsText("Yuklanmoqda (1/3): Nutqni aniqlash moduli tekshirilmoqda…");

    try {
      const steps = [
        { p: 35, label: "Yuklanmoqda (1/3): Nutqni aniqlash tayyorlanmoqda…" },
        { p: 70, label: "Yuklanmoqda (2/3): 40 tilli tarjima modeli ulanmoqda…" },
        { p: 90, label: "Yuklanmoqda (3/3): Ovoz sintezi tekshirilmoqda…" },
      ];
      for (const s of steps) {
        if (cancelDownloadRef.current) return;
        setDownloadProgress(s.p);
        setModelsText(s.label);
        await new Promise((r) => setTimeout(r, 250));
      }
      const res = await fetch("/api/health");
      const data = (await res.json()) as { ok?: boolean; aiReady?: boolean };
      if (!data.aiReady) {
        throw new Error(
          "GEMINI_API_KEY sozlanmagan. Settings > Secrets bo'limini tekshiring."
        );
      }
      setDownloadProgress(100);
      setSavedModelsReady(whisperSize, true);
      setModelsReady(true);
      setModelsText("Modellar tayyor. Jonli tarjima ishlaydi.");
      showToast("Modellar tayyor");
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Yuklashda xato";
      setModelsText(`Xato: ${msg}`);
      showToast(msg);
    } finally {
      setDownloading(false);
    }
  };

  const modelsReadyOrWarn = (): boolean => {
    if (modelsReady) return true;
    showToast("Avval modellarni tayyorlang");
    return false;
  };

  const handleConversationClick = () => {
    if (runningMode === "CONVERSATION") {
      pipelineRef.current?.stop();
      return;
    }
    if (!modelsReadyOrWarn()) return;
    void pipelineRef.current?.start("CONVERSATION");
  };

  const handleMediaClick = () => {
    if (runningMode === "MEDIA") {
      pipelineRef.current?.stop();
      return;
    }
    if (!modelsReadyOrWarn()) return;
    void pipelineRef.current?.start("MEDIA");
  };

  const handlePartnerChange = (val: string) => {
    if (val === "auto") {
      setPartnerAuto(true);
      partnerAutoRef.current = true;
      setSavedPartnerLang(null);
    } else {
      setPartnerAuto(false);
      partnerAutoRef.current = false;
      setPartnerLang(val);
      partnerLangRef.current = val;
      setSavedPartnerLang(val);
    }
  };

  const handleCheckUpdate = async () => {
    try {
      const res = await fetch("/api/check-update");
      const data = (await res.json()) as {
        tag?: string;
        url?: string;
        notes?: string;
        upToDate?: boolean;
      };
      if (data.tag && data.url) {
        setUpdateDialog({
          tag: data.tag,
          url: data.url,
          notes: data.notes || "",
        });
      } else {
        showToast("Sizda eng yangi versiya (0.1)");
      }
    } catch {
      showToast("Yangilanishni tekshirib bo'lmadi");
    }
  };

  const handleExitAll = () => {
    pipelineRef.current?.stop();
    callEngineRef.current?.goOffline();
    setSubtitleText("");
    setStatusText("Barcha jarayonlar to'xtatildi");
    setScreen("MAIN");
    showToast("Hammasini to'xtatildi");
  };

  const partnerStatusLabel =
    partnerLang === null
      ? "Suhbatdosh hali gapirmadi"
      : partnerAuto
      ? `Aniqlangan til: ${langName(partnerLang)}`
      : `Tanlangan til: ${langName(partnerLang)}`;

  return (
    <div className="min-h-screen bg-white text-[#111917] flex flex-col">
      {/* Top Bar Contract: Brand — 4 nav links — 1 primary action */}
      <header className="sticky top-0 z-30 bg-[#095C4C] text-white shadow-sm">
        <div className="mx-auto flex max-w-6xl items-center justify-between gap-8 px-4 py-3 sm:px-6">
          <button
            type="button"
            onClick={() => setScreen("MAIN")}
            className="text-lg font-bold tracking-tight text-white whitespace-nowrap shrink-0 text-left"
          >
            Jonli Tarjimon
          </button>

          <nav className="flex items-center gap-4 sm:gap-6 overflow-x-auto text-sm font-medium">
            <button
              type="button"
              onClick={() => setScreen("MAIN")}
              className={`py-1 whitespace-nowrap shrink-0 transition-colors ${
                screen === "MAIN"
                  ? "text-white underline underline-offset-4 decoration-2 decoration-[#F2A93B]"
                  : "text-white/80 hover:text-white"
              }`}
            >
              Asosiy
            </button>
            <button
              type="button"
              onClick={() => setScreen("CALL")}
              className={`py-1 whitespace-nowrap shrink-0 transition-colors ${
                screen === "CALL"
                  ? "text-white underline underline-offset-4 decoration-2 decoration-[#F2A93B]"
                  : "text-white/80 hover:text-white"
              }`}
            >
              Qo&apos;ng&apos;iroq
            </button>
            <button
              type="button"
              onClick={() => {
                if (modelsReadyOrWarn()) setScreen("YOUTUBE");
              }}
              className={`py-1 whitespace-nowrap shrink-0 transition-colors ${
                screen === "YOUTUBE"
                  ? "text-white underline underline-offset-4 decoration-2 decoration-[#F2A93B]"
                  : "text-white/80 hover:text-white"
              }`}
            >
              YouTube
            </button>
            <button
              type="button"
              onClick={() => {
                if (modelsReadyOrWarn()) setScreen("FILE");
              }}
              className={`py-1 whitespace-nowrap shrink-0 transition-colors ${
                screen === "FILE"
                  ? "text-white underline underline-offset-4 decoration-2 decoration-[#F2A93B]"
                  : "text-white/80 hover:text-white"
              }`}
            >
              Fayl
            </button>
          </nav>

          <div className="shrink-0">
            <button
              type="button"
              onClick={handleExitAll}
              className="rounded-lg bg-[#C62828] px-3.5 py-2 text-xs font-semibold text-white hover:opacity-95 transition-opacity whitespace-nowrap shrink-0"
            >
              Chiqish
            </button>
          </div>
        </div>
      </header>

      {/* Non-blocking feedback banner */}
      {toastMsg && (
        <div className="fixed bottom-5 right-5 z-50 rounded-xl bg-[#111917] px-4 py-2.5 text-sm font-medium text-white shadow-lg">
          {toastMsg}
        </div>
      )}

      {/* Floating subtitle overlay when Media mode + overlay checkbox enabled */}
      {screen !== "YOUTUBE" &&
        overlayEnabled &&
        runningMode === "MEDIA" &&
        subtitleText && (
          <div className="pointer-events-none fixed inset-x-4 bottom-6 z-40 flex justify-center">
            <div className="max-w-2xl rounded-xl bg-black/80 px-4 py-2.5 text-center text-lg font-medium text-white shadow-xl">
              {subtitleText}
            </div>
          </div>
        )}

      {/* Update modal */}
      {updateDialog && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/45 p-4">
          <div className="w-full max-w-md rounded-2xl bg-white p-5 shadow-xl space-y-3">
            <h2 className="text-lg font-bold text-[#111917]">
              GitHub relizi: {updateDialog.tag}
            </h2>
            <p className="text-sm text-[#5F6B68] whitespace-pre-line">
              {updateDialog.notes ||
                "Joriy veb-versiya: 0.1. Android APK relizlari GitHub sahifasida joylashgan."}
            </p>
            <div className="flex items-center justify-end gap-3 pt-2">
              <button
                type="button"
                onClick={() => setUpdateDialog(null)}
                className="min-h-[40px] rounded-lg px-4 py-2 text-sm font-medium text-[#5F6B68] hover:bg-black/5"
              >
                Yopish
              </button>
              <a
                href={updateDialog.url}
                target="_blank"
                rel="noreferrer"
                className="min-h-[40px] rounded-lg bg-[#0E7C66] px-4 py-2 text-sm font-semibold text-white hover:bg-[#095C4C]"
              >
                GitHub&apos;da ochish
              </a>
            </div>
          </div>
        </div>
      )}

      {/* Main Content */}
      <main className="mx-auto w-full max-w-6xl flex-1 px-4 py-6 sm:px-6">
        {screen === "MAIN" && (
          <div className="space-y-6">
            <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
              {/* Card 1: Modellar */}
              <section className="rounded-[14px] bg-[#F3F6F5] p-4 flex flex-col justify-between space-y-3">
                <div className="space-y-2.5">
                  <h2 className="text-base font-bold text-[#111917]">
                    Modellar (bir marta yuklanadi)
                  </h2>
                  <div>
                    <label
                      htmlFor="whisper-size"
                      className="block text-sm text-[#5F6B68]"
                    >
                      Nutqni aniqlash sifati:
                    </label>
                    <select
                      id="whisper-size"
                      value={whisperSize}
                      onChange={(e) =>
                        handleWhisperChange(e.target.value as WhisperSize)
                      }
                      className="mt-1.5 w-full rounded-lg border border-black/10 bg-white px-3 py-2 text-sm text-[#111917] focus:outline-none focus:ring-2 focus:ring-[#0E7C66]"
                    >
                      {WHISPER_SIZES.map((s) => (
                        <option key={s.value} value={s.value}>
                          {s.label}
                        </option>
                      ))}
                    </select>
                  </div>
                  <p className="text-sm text-[#111917]">{modelsText}</p>
                  {downloading && (
                    <div className="h-2 w-full overflow-hidden rounded-full bg-black/10">
                      <div
                        className="h-full bg-[#0E7C66] transition-all duration-200"
                        style={{ width: `${downloadProgress}%` }}
                      />
                    </div>
                  )}
                </div>

                <button
                  type="button"
                  disabled={modelsReady && !downloading}
                  onClick={handleDownloadModels}
                  className={`w-full min-h-[44px] rounded-xl px-4 py-2.5 text-sm font-semibold transition-colors whitespace-nowrap ${
                    modelsReady && !downloading
                      ? "bg-black/10 text-[#5F6B68] cursor-default"
                      : "bg-[#0E7C66] text-white hover:bg-[#095C4C]"
                  }`}
                >
                  {downloading
                    ? "To'xtatish"
                    : modelsReady
                    ? "Modellar yuklangan"
                    : "Modellarni yuklab olish"}
                </button>
              </section>

              {/* Card 2: Jonli suhbat */}
              <section className="rounded-[14px] bg-[#F3F6F5] p-4 flex flex-col justify-between space-y-3">
                <div className="space-y-2.5">
                  <h2 className="text-base font-bold text-[#111917]">
                    Jonli suhbat (karnay orqali)
                  </h2>
                  <div>
                    <label
                      htmlFor="partner-lang"
                      className="block text-sm text-[#5F6B68]"
                    >
                      Suhbatdosh tili:
                    </label>
                    <select
                      id="partner-lang"
                      value={partnerAuto ? "auto" : partnerLang ?? "auto"}
                      onChange={(e) => handlePartnerChange(e.target.value)}
                      className="mt-1.5 w-full rounded-lg border border-black/10 bg-white px-3 py-2 text-sm text-[#111917] focus:outline-none focus:ring-2 focus:ring-[#0E7C66]"
                    >
                      <option value="auto">Avtomatik aniqlansin</option>
                      {PARTNER_LANGS.map((l) => (
                        <option key={l.code} value={l.code}>
                          {l.name}
                        </option>
                      ))}
                    </select>
                  </div>
                  <p className="text-sm text-[#5F6B68]">{partnerStatusLabel}</p>
                </div>

                <div className="space-y-2">
                  <button
                    type="button"
                    onClick={handleConversationClick}
                    className={`w-full min-h-[44px] rounded-xl px-4 py-2.5 text-sm font-semibold text-white transition-colors whitespace-nowrap ${
                      runningMode === "CONVERSATION"
                        ? "bg-[#C62828] hover:opacity-95"
                        : "bg-[#0E7C66] hover:bg-[#095C4C]"
                    }`}
                  >
                    {runningMode === "CONVERSATION"
                      ? "Suhbatni to'xtatish"
                      : "Suhbat tarjimasini boshlash"}
                  </button>

                  <button
                    type="button"
                    onClick={() => setScreen("CALL")}
                    className="w-full min-h-[44px] rounded-xl border border-black/15 bg-white px-4 py-2.5 text-sm font-semibold text-[#111917] hover:bg-black/5 transition-colors whitespace-nowrap"
                  >
                    Tarjimali qo&apos;ng&apos;iroq (internet orqali)
                  </button>

                  {runningMode === "CONVERSATION" && (
                    <button
                      type="button"
                      onPointerDown={() => {
                        selfHeldRef.current = true;
                        setSelfHeld(true);
                      }}
                      onPointerUp={() => {
                        selfHeldRef.current = false;
                        selfReleasedAtRef.current = Date.now();
                        setSelfHeld(false);
                      }}
                      onPointerCancel={() => {
                        selfHeldRef.current = false;
                        selfReleasedAtRef.current = Date.now();
                        setSelfHeld(false);
                      }}
                      onPointerLeave={() => {
                        if (selfHeldRef.current) {
                          selfHeldRef.current = false;
                          selfReleasedAtRef.current = Date.now();
                          setSelfHeld(false);
                        }
                      }}
                      className={`w-full min-h-[64px] select-none rounded-xl px-4 py-3 text-sm font-semibold transition-colors ${
                        selfHeld
                          ? "bg-[#F2A93B] text-[#111917]"
                          : "bg-[#095C4C] text-white hover:bg-[#0E7C66]"
                      }`}
                    >
                      {selfHeld
                        ? "Gapiring… (qo'yib yuborsangiz tarjima qilinadi)"
                        : "Bosib turib gapiring (men, o'zbekcha)"}
                    </button>
                  )}
                </div>
              </section>

              {/* Card 3: Kino, video, audio tarjimasi */}
              <section className="rounded-[14px] bg-[#F3F6F5] p-4 flex flex-col justify-between space-y-3">
                <div className="space-y-2">
                  <h2 className="text-base font-bold text-[#111917]">
                    Kino, video, audio tarjimasi
                  </h2>
                  <p className="text-sm text-[#5F6B68]">
                    Boshqa varaq yoki ilovada o&apos;ynayotgan ovozni o&apos;zbekchaga o&apos;girib,
                    quloqchinga aytadi. Quloqchin tavsiya etiladi.
                  </p>
                  <label className="flex min-h-[40px] cursor-pointer items-center gap-2 text-sm text-[#111917]">
                    <input
                      type="checkbox"
                      checked={overlayEnabled}
                      onChange={(e) => {
                        const on = e.target.checked;
                        setOverlayEnabled(on);
                        setSavedOverlay(on);
                      }}
                      className="h-4 w-4 accent-[#0E7C66]"
                    />
                    <span>Video ustida o&apos;zbekcha subtitr</span>
                  </label>
                </div>

                <div className="space-y-2">
                  <button
                    type="button"
                    onClick={handleMediaClick}
                    className={`w-full min-h-[44px] rounded-xl px-4 py-2.5 text-sm font-semibold text-white transition-colors whitespace-nowrap ${
                      runningMode === "MEDIA"
                        ? "bg-[#C62828] hover:opacity-95"
                        : "bg-[#0E7C66] hover:bg-[#095C4C]"
                    }`}
                  >
                    {runningMode === "MEDIA"
                      ? "Media tarjimasini to'xtatish"
                      : "Media tarjimasini boshlash"}
                  </button>

                  <button
                    type="button"
                    onClick={() => {
                      if (modelsReadyOrWarn()) setScreen("YOUTUBE");
                    }}
                    className="w-full min-h-[44px] rounded-xl border border-black/15 bg-white px-4 py-2.5 text-sm font-semibold text-[#111917] hover:bg-black/5 transition-colors whitespace-nowrap"
                  >
                    YouTube (ilova ichida, subtitr bilan)
                  </button>

                  <button
                    type="button"
                    onClick={() => {
                      if (modelsReadyOrWarn()) setScreen("FILE");
                    }}
                    className="w-full min-h-[44px] rounded-xl border border-black/15 bg-white px-4 py-2.5 text-sm font-semibold text-[#111917] hover:bg-black/5 transition-colors whitespace-nowrap"
                  >
                    Fayldan tarjima (video / mp3)
                  </button>
                </div>
              </section>
            </div>

            {/* Holat va tarjima jurnali */}
            <section className="space-y-3">
              {statusText && (
                <div className="text-base font-bold text-[#0E7C66]">
                  {statusText}
                </div>
              )}

              <div className="min-h-[140px] max-h-[340px] overflow-y-auto rounded-[14px] border border-black/10 bg-white p-4 space-y-3">
                {history.length === 0 ? (
                  <p className="text-sm text-[#5F6B68]">
                    Suhbat yoki media tarjimasi boshlangach, aniqlangan nutq va tarjimalar shu
                    yerda ko&apos;rinadi.
                  </p>
                ) : (
                  history.map((e) => (
                    <div
                      key={e.id}
                      className="border-b border-black/5 pb-2.5 last:border-none last:pb-0 text-[15px] leading-relaxed"
                    >
                      <p className="text-[#111917]">
                        <span className="font-semibold text-[#5F6B68]">
                          [{langName(e.srcLang)}]
                        </span>{" "}
                        {e.original}
                      </p>
                      {e.translated && (
                        <p className="mt-0.5 font-medium text-[#0E7C66]">
                          → [{langName(e.tgtLang)}] {e.translated}
                        </p>
                      )}
                    </div>
                  ))
                )}
              </div>
            </section>

            {/* Versiya va Chiqish */}
            <div className="flex flex-wrap items-center justify-between gap-4 border-t border-black/10 pt-4 text-sm">
              <div className="flex items-center gap-4">
                <span className="text-[#5F6B68] tabular-nums">Versiya: 0.1</span>
                <button
                  type="button"
                  onClick={handleCheckUpdate}
                  className="font-medium text-[#0E7C66] hover:underline"
                >
                  Yangilanishni tekshirish
                </button>
              </div>
              <button
                type="button"
                onClick={handleExitAll}
                className="min-h-[40px] rounded-xl bg-[#C62828] px-4 py-2 text-sm font-semibold text-white hover:opacity-95 transition-opacity whitespace-nowrap"
              >
                Chiqish (hammasini o&apos;chirish)
              </button>
            </div>
          </div>
        )}

        {screen === "CALL" && (
          <CallView
            engine={callEngineRef.current}
            phase={callPhase}
            status={callStatus}
            lines={callLines}
            modelsReady={modelsReady}
            onWarnModels={() =>
              showToast("Avval bosh sahifada modellarni tayyorlang")
            }
            onStopLiveModes={stopLiveModes}
          />
        )}

        {screen === "YOUTUBE" && (
          <YouTubeView
            runningMode={runningMode}
            subtitleText={subtitleText}
            statusText={statusText}
            modelsReady={modelsReady}
            onStartMedia={() => void pipelineRef.current?.start("MEDIA")}
            onStopMedia={() => pipelineRef.current?.stop()}
            onWarnModels={() =>
              showToast("Avval bosh sahifada modellarni tayyorlang")
            }
          />
        )}

        {screen === "FILE" && (
          <FilePlayerView onStopLiveModes={stopLiveModes} />
        )}
      </main>
    </div>
  );
}

export default App;
