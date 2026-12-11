import React, { useEffect, useRef, useState } from "react";
import { Maximize2, Minimize2 } from "lucide-react";
import { loadPref, savePref } from "../lib/bus";
import { FileTranscriber, formatMmSs } from "../lib/fileTranscriber";
import { LANGS, langName } from "../lib/langs";
import { speakText, stopSpeaking } from "../lib/speaker";
import { Cue, SubStore } from "../lib/subStore";

interface FilePlayerViewProps {
  onStopLiveModes: () => void;
}

export const FilePlayerView: React.FC<FilePlayerViewProps> = ({
  onStopLiveModes,
}) => {
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const boxRef = useRef<HTMLDivElement | null>(null);

  const [fileUrl, setFileUrl] = useState<string | null>(null);
  const [fileName, setFileName] = useState<string>("Fayl tanlanmagan");
  const [isAudioOnly, setIsAudioOnly] = useState(false);

  const [forcedLang, setForcedLang] = useState<string>(() =>
    loadPref("tarjimon_file_lang", "")
  );
  const [voiceEnabled, setVoiceEnabled] = useState<boolean>(
    () => loadPref("tarjimon_file_voice", "false") === "true"
  );
  const [showOrig, setShowOrig] = useState<boolean>(
    () => loadPref("tarjimon_file_orig", "false") === "true"
  );

  const [statusText, setStatusText] = useState<string>(
    "Video yoki audio faylni tanlang"
  );
  const [progress, setProgress] = useState<number>(0);
  const [detectedLang, setDetectedLang] = useState<string>("");
  const [activeCue, setActiveCue] = useState<Cue | null>(null);
  const [waitText, setWaitText] = useState<string | null>(null);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  const storeRef = useRef<SubStore | null>(null);
  const transcriberRef = useRef<FileTranscriber | null>(null);
  const fileRef = useRef<File | null>(null);
  const autoPausedRef = useRef(false);
  const lastSpokenStartRef = useRef<number>(-1);
  const speakingBusyRef = useRef(false);
  const switchingRef = useRef(false);

  useEffect(() => {
    onStopLiveModes();
    return () => {
      transcriberRef.current?.cancel();
      storeRef.current?.save();
      stopSpeaking();
      if (fileUrl) URL.revokeObjectURL(fileUrl);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const onFs = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener("fullscreenchange", onFs);
    return () => document.removeEventListener("fullscreenchange", onFs);
  }, []);

  const refreshStoreMetrics = () => {
    const s = storeRef.current;
    if (!s) return;
    setProgress(s.progress());
    setDetectedLang(s.lang);
  };

  const startTranscriber = (file: File, store: SubStore, fromMs: number, lang: string) => {
    transcriberRef.current?.cancel();
    const safeFrom = Math.max(0, fromMs - 1000);
    const t = new FileTranscriber(
      file,
      store,
      safeFrom,
      lang,
      (msg) => setStatusText(msg),
      () => refreshStoreMetrics()
    );
    transcriberRef.current = t;
    void t.run();
  };

  const openFile = (file: File) => {
    transcriberRef.current?.cancel();
    stopSpeaking();
    if (fileUrl) URL.revokeObjectURL(fileUrl);

    const url = URL.createObjectURL(file);
    fileRef.current = file;
    setFileUrl(url);
    setFileName(file.name);
    setIsAudioOnly(file.type.startsWith("audio/"));
    autoPausedRef.current = false;
    lastSpokenStartRef.current = -1;
    setActiveCue(null);
    setWaitText(null);

    const store = new SubStore(`${file.name}|${file.size}`, 0);
    storeRef.current = store;
    setDetectedLang(store.lang);
    setProgress(store.progress());

    if (store.count() > 0) {
      setStatusText(`Oldingi tarjima topildi (${store.count()} ta gap)`);
    } else {
      setStatusText("Tayyorlanmoqda…");
    }

    if (!store.complete()) {
      startTranscriber(file, store, 0, forcedLang);
    }
  };

  const handleFileChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const f = e.target.files?.[0];
    if (f) openFile(f);
    e.target.value = "";
  };

  const handleLangChange = (code: string) => {
    if (code === forcedLang) return;
    setForcedLang(code);
    savePref("tarjimon_file_lang", code);
    const s = storeRef.current;
    const f = fileRef.current;
    if (!s || !f) return;

    switchingRef.current = true;
    transcriberRef.current?.cancel();
    s.clear();
    setProgress(0);
    setDetectedLang("");
    const posMs = Math.round((videoRef.current?.currentTime ?? 0) * 1000);
    switchingRef.current = false;
    startTranscriber(f, s, posMs, code);
  };

  const speakCue = async (text: string, female: boolean | null) => {
    if (speakingBusyRef.current) return;
    speakingBusyRef.current = true;
    const v = videoRef.current;
    try {
      if (v) v.volume = 0.25;
      await speakText(text, "uz", female);
    } finally {
      if (v) v.volume = 1;
      speakingBusyRef.current = false;
    }
  };

  // Sync ticker every 200ms matching FilePlayerActivity.kt
  useEffect(() => {
    const id = window.setInterval(() => {
      const s = storeRef.current;
      const v = videoRef.current;
      if (!s || !v) return;

      if (Number.isFinite(v.duration) && v.duration > 0 && s.durationMs <= 0) {
        s.durationMs = Math.round(v.duration * 1000);
      }

      const posMs = Math.round(v.currentTime * 1000);
      const cue = s.at(posMs);
      setActiveCue(cue);

      if (
        cue &&
        voiceEnabled &&
        !v.paused &&
        cue.startMs !== lastSpokenStartRef.current &&
        posMs - cue.startMs < 1500
      ) {
        lastSpokenStartRef.current = cue.startMs;
        void speakCue(cue.uz, cue.female);
      }

      const t = transcriberRef.current;
      if (
        v.readyState >= 1 &&
        !switchingRef.current &&
        !s.complete() &&
        !s.covered(posMs + 1000)
      ) {
        if (
          !t ||
          t.finished ||
          posMs < t.startMs ||
          posMs > t.frontierMs + 60_000
        ) {
          if (fileRef.current && t?.finished) {
            startTranscriber(fileRef.current, s, posMs, forcedLang);
          }
        }
        if (!v.paused) {
          v.pause();
          autoPausedRef.current = true;
        }
      } else if (
        autoPausedRef.current &&
        (s.complete() || s.covered(posMs + 8000) || t?.finished)
      ) {
        autoPausedRef.current = false;
        void v.play().catch(() => {});
      }

      if (autoPausedRef.current) {
        setWaitText(
          `Tarjima tayyorlanmoqda…\n${formatMmSs(t?.frontierMs ?? posMs)} gacha tayyor`
        );
      } else {
        setWaitText(null);
      }

      setProgress(s.progress());
      setDetectedLang(s.lang);
    }, 200);

    return () => clearInterval(id);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [voiceEnabled, forcedLang]);

  const handleExportSrt = () => {
    const s = storeRef.current;
    if (!s || s.count() === 0) {
      setNotice("Hali subtitr yo'q");
      window.setTimeout(() => setNotice(null), 2500);
      return;
    }
    const base = fileName.includes(".")
      ? fileName.slice(0, fileName.lastIndexOf("."))
      : fileName;
    const blob = new Blob([s.toSrt(showOrig)], {
      type: "application/x-subrip;charset=utf-8",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `${base}.uz.srt`;
    a.click();
    URL.revokeObjectURL(url);
    setNotice("Subtitr saqlandi");
    window.setTimeout(() => setNotice(null), 2500);
  };

  const toggleFullscreen = async () => {
    const el = boxRef.current;
    if (!el) return;
    if (document.fullscreenElement) {
      await document.exitFullscreen().catch(() => {});
    } else {
      await el.requestFullscreen?.().catch(() => {});
    }
  };

  return (
    <div className="mx-auto w-full max-w-5xl space-y-4">
      <input
        ref={fileInputRef}
        type="file"
        accept="video/*,audio/*"
        onChange={handleFileChange}
        className="hidden"
      />

      {/* Video / Audio Player viewport */}
      <div
        ref={boxRef}
        className="relative flex min-h-[300px] md:min-h-[420px] w-full items-center justify-center overflow-hidden rounded-[14px] bg-black"
      >
        {fileUrl ? (
          <>
            <video
              ref={videoRef}
              src={fileUrl}
              controls
              playsInline
              className={`w-full max-h-[540px] ${
                isAudioOnly ? "h-[220px]" : "h-auto"
              }`}
              onLoadedMetadata={() => {
                if (
                  videoRef.current &&
                  Number.isFinite(videoRef.current.duration) &&
                  storeRef.current
                ) {
                  storeRef.current.durationMs = Math.round(
                    videoRef.current.duration * 1000
                  );
                }
              }}
            />
            {isAudioOnly && (
              <div className="pointer-events-none absolute inset-x-0 top-10 text-center px-4">
                <p className="text-sm font-medium text-white/80 truncate">
                  {fileName}
                </p>
              </div>
            )}
          </>
        ) : (
          <div className="flex flex-col items-center gap-3 p-8 text-center">
            <p className="text-sm text-white/80">
              Qurilmangizdan video yoki audio (mp4, mkv, webm, mp3, wav) fayl tanlang
            </p>
            <button
              type="button"
              onClick={() => fileInputRef.current?.click()}
              className="min-h-[44px] rounded-xl bg-[#0E7C66] px-5 py-2.5 text-sm font-semibold text-white hover:bg-[#095C4C] transition-colors whitespace-nowrap"
            >
              Fayl tanlash
            </button>
          </div>
        )}

        {/* Fullscreen toggle */}
        {fileUrl && (
          <button
            type="button"
            onClick={toggleFullscreen}
            aria-label={isFullscreen ? "Kichik ekran" : "To'liq ekran"}
            className="absolute right-3 top-3 flex h-10 w-10 items-center justify-center rounded-lg bg-black/60 text-white hover:bg-black/80 transition-colors"
          >
            {isFullscreen ? <Minimize2 size={18} /> : <Maximize2 size={18} />}
          </button>
        )}

        {/* Waiting overlay */}
        {waitText && (
          <div className="pointer-events-none absolute inset-0 flex items-center justify-center">
            <div className="whitespace-pre-line rounded-lg bg-black/70 px-4 py-3 text-center text-sm font-medium text-white">
              {waitText}
            </div>
          </div>
        )}

        {/* Subtitle overlay */}
        {activeCue && (
          <div className="pointer-events-none absolute inset-x-4 bottom-16 flex flex-col items-center gap-1 text-center">
            {showOrig &&
              activeCue.original &&
              activeCue.original !== activeCue.uz && (
                <div className="max-w-2xl rounded bg-black/65 px-2.5 py-0.5 text-sm text-[#DDDDDD]">
                  {activeCue.original}
                </div>
              )}
            <div className="max-w-2xl rounded-md bg-black/75 px-3 py-1 text-lg md:text-xl font-medium text-white shadow">
              {activeCue.uz}
            </div>
          </div>
        )}
      </div>

      {/* Boshqaruv paneli */}
      <section className="rounded-[14px] bg-[#F3F6F5] p-4 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="font-semibold text-[#111917] truncate max-w-md">
            {fileName}
          </div>
          {notice && (
            <span className="text-xs font-medium text-[#0E7C66]">{notice}</span>
          )}
        </div>

        <div className="space-y-1.5">
          <div className="text-sm font-medium text-[#0E7C66] tabular-nums">
            {statusText} · Tayyor: {Math.round(progress * 100)}%
            {detectedLang ? ` · til: ${langName(detectedLang)}` : ""}
          </div>
          <div className="h-2 w-full overflow-hidden rounded-full bg-black/10">
            <div
              className="h-full bg-[#0E7C66] transition-all duration-200"
              style={{ width: `${Math.round(progress * 100)}%` }}
            />
          </div>
        </div>

        <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
          <div className="flex items-center gap-3">
            <label
              htmlFor="file-lang"
              className="text-sm text-[#5F6B68] whitespace-nowrap"
            >
              Kino tili:
            </label>
            <select
              id="file-lang"
              value={forcedLang}
              onChange={(e) => handleLangChange(e.target.value)}
              className="w-full rounded-lg border border-black/10 bg-white px-3 py-2 text-sm text-[#111917] focus:outline-none focus:ring-2 focus:ring-[#0E7C66]"
            >
              <option value="">Avtomatik aniqlansin</option>
              {LANGS.map((l) => (
                <option key={l.code} value={l.code}>
                  {l.name}
                </option>
              ))}
            </select>
          </div>

          <div className="flex flex-wrap items-center gap-4">
            <label className="flex min-h-[40px] cursor-pointer items-center gap-2 text-sm">
              <input
                type="checkbox"
                checked={voiceEnabled}
                onChange={(e) => {
                  const v = e.target.checked;
                  setVoiceEnabled(v);
                  savePref("tarjimon_file_voice", v ? "true" : "false");
                }}
                className="h-4 w-4 accent-[#0E7C66]"
              />
              <span>O&apos;zbekcha ovoz bilan ham aytsin</span>
            </label>

            <label className="flex min-h-[40px] cursor-pointer items-center gap-2 text-sm">
              <input
                type="checkbox"
                checked={showOrig}
                onChange={(e) => {
                  const v = e.target.checked;
                  setShowOrig(v);
                  savePref("tarjimon_file_orig", v ? "true" : "false");
                }}
                className="h-4 w-4 accent-[#0E7C66]"
              />
              <span>Asl matnni ham ko&apos;rsatsin</span>
            </label>
          </div>
        </div>

        <div className="grid grid-cols-2 gap-3 pt-1">
          <button
            type="button"
            onClick={() => fileInputRef.current?.click()}
            className="min-h-[44px] rounded-xl border border-black/15 bg-white px-4 py-2 text-sm font-semibold text-[#111917] hover:bg-black/5 transition-colors whitespace-nowrap"
          >
            Boshqa fayl
          </button>
          <button
            type="button"
            onClick={handleExportSrt}
            className="min-h-[44px] rounded-xl bg-[#0E7C66] px-4 py-2 text-sm font-semibold text-white hover:bg-[#095C4C] transition-colors whitespace-nowrap"
          >
            Subtitrni saqlash
          </button>
        </div>

        <p className="text-xs text-[#5F6B68]">
          Tarjima tayyor bo&apos;lmagan joyga yetganda video o&apos;zi to&apos;xtab turadi.
        </p>
      </section>
    </div>
  );
};
