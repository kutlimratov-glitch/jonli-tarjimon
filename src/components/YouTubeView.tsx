import React, { useRef, useState } from "react";
import { Maximize2, Minimize2 } from "lucide-react";
import { Mode } from "../lib/bus";

interface YouTubeViewProps {
  runningMode: Mode;
  subtitleText: string;
  statusText: string;
  modelsReady: boolean;
  onStartMedia: () => void;
  onStopMedia: () => void;
  onWarnModels: () => void;
}

function extractYouTubeId(input: string): string | null {
  const trimmed = input.trim();
  if (!trimmed) return null;
  if (/^[a-zA-Z0-9_-]{11}$/.test(trimmed)) return trimmed;
  try {
    const u = new URL(trimmed.startsWith("http") ? trimmed : `https://${trimmed}`);
    if (u.hostname.includes("youtu.be")) {
      return u.pathname.replace("/", "").slice(0, 11) || null;
    }
    if (u.searchParams.get("v")) {
      return u.searchParams.get("v")?.slice(0, 11) ?? null;
    }
    const parts = u.pathname.split("/").filter(Boolean);
    const embedIdx = parts.findIndex(
      (p) => p === "embed" || p === "shorts" || p === "live"
    );
    if (embedIdx >= 0 && parts[embedIdx + 1]) {
      return parts[embedIdx + 1].slice(0, 11);
    }
  } catch {
    return null;
  }
  return null;
}

export const YouTubeView: React.FC<YouTubeViewProps> = ({
  runningMode,
  subtitleText,
  statusText,
  modelsReady,
  onStartMedia,
  onStopMedia,
  onWarnModels,
}) => {
  const [urlInput, setUrlInput] = useState("");
  const [videoId, setVideoId] = useState<string>("dQw4w9WgXcQ");
  const [urlError, setUrlError] = useState<string | null>(null);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const playerBoxRef = useRef<HTMLDivElement | null>(null);

  const handleLoadUrl = (e: React.FormEvent) => {
    e.preventDefault();
    const id = extractYouTubeId(urlInput);
    if (!id) {
      setUrlError("YouTube havolasi yoki video ID sini to'g'ri kiriting");
      return;
    }
    setUrlError(null);
    setVideoId(id);
  };

  const handleToggleCapture = () => {
    if (runningMode === "MEDIA") {
      onStopMedia();
      return;
    }
    if (!modelsReady) {
      onWarnModels();
      return;
    }
    onStartMedia();
  };

  const toggleFullscreen = async () => {
    const el = playerBoxRef.current;
    if (!el) return;
    if (document.fullscreenElement) {
      await document.exitFullscreen().catch(() => {});
      setIsFullscreen(false);
    } else {
      await el.requestFullscreen?.().catch(() => {});
      setIsFullscreen(true);
    }
  };

  return (
    <div className="mx-auto w-full max-w-5xl space-y-4">
      <form
        onSubmit={handleLoadUrl}
        className="rounded-[14px] bg-[#F3F6F5] p-4 flex flex-col gap-3 sm:flex-row sm:items-center"
      >
        <input
          type="text"
          value={urlInput}
          onChange={(e) => setUrlInput(e.target.value)}
          placeholder="YouTube havolasi (masalan https://youtu.be/...)"
          className="flex-1 rounded-lg border border-black/10 bg-white px-3 py-2.5 text-sm text-[#111917] focus:outline-none focus:ring-2 focus:ring-[#0E7C66]"
        />
        <button
          type="submit"
          className="min-h-[44px] rounded-xl bg-[#0E7C66] px-5 py-2 text-sm font-semibold text-white hover:bg-[#095C4C] transition-colors whitespace-nowrap shrink-0"
        >
          Videoni ochish
        </button>
      </form>

      {urlError && (
        <p className="text-sm font-medium text-[#C62828]">{urlError}</p>
      )}

      {/* Embedded YouTube player + live Uzbek subtitle overlay */}
      <div
        ref={playerBoxRef}
        className="relative aspect-video w-full overflow-hidden rounded-[14px] bg-black"
      >
        <iframe
          src={`https://www.youtube.com/embed/${videoId}?enablejsapi=1&rel=0`}
          title="YouTube video"
          allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture"
          allowFullScreen
          className="h-full w-full border-0"
        />

        {/* Top-right status control matching YouTubeActivity.kt */}
        <div className="absolute right-3 top-3 flex items-center gap-2">
          <button
            type="button"
            onClick={handleToggleCapture}
            className="min-h-[36px] rounded-lg bg-[#0E7C66]/90 px-3 py-1.5 text-xs font-medium text-white hover:bg-[#095C4C] transition-colors whitespace-nowrap"
          >
            {runningMode === "MEDIA"
              ? statusText || "Tarjima yoqilgan"
              : "Tarjima o'chiq — yoqish uchun bosing"}
          </button>
          <button
            type="button"
            onClick={toggleFullscreen}
            aria-label="To'liq ekran"
            className="flex h-9 w-9 items-center justify-center rounded-lg bg-black/65 text-white hover:bg-black/85 transition-colors"
          >
            {isFullscreen ? <Minimize2 size={16} /> : <Maximize2 size={16} />}
          </button>
        </div>

        {/* Bottom Uzbek subtitle overlay */}
        {subtitleText && (
          <div className="pointer-events-none absolute inset-x-4 bottom-16 flex justify-center">
            <div className="max-w-2xl rounded-[10px] bg-black/75 px-3.5 py-2 text-center text-lg font-medium text-white shadow">
              {subtitleText}
            </div>
          </div>
        )}
      </div>

      <p className="text-xs leading-relaxed text-[#5F6B68]">
        Video ovozini tarjima qilish uchun yuqoridagi «Tarjima o&apos;chiq — yoqish uchun bosing»
        tugmasini bosing va brauzer oynasida joriy varaqni tanlab, «Ovozni ulashish» (Share tab
        audio) ni belgilang.
      </p>
    </div>
  );
};
