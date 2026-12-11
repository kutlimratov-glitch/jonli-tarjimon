import React, { useEffect, useState } from "react";
import { LANGS, langName } from "../lib/langs";
import { CallEngine } from "../lib/callEngine";
import {
  CallLine,
  CallPhase,
  getCallOnlinePref,
  getLastDialed,
  getMyCallLang,
  getMyCallNumber,
  prettyNumber,
  setCallOnlinePref,
  setLastDialed,
  setMyCallLang,
} from "../lib/callHelpers";

interface CallViewProps {
  engine: CallEngine;
  phase: CallPhase;
  status: string;
  lines: CallLine[];
  modelsReady: boolean;
  onWarnModels: () => void;
  onStopLiveModes: () => void;
}

export const CallView: React.FC<CallViewProps> = ({
  engine,
  phase,
  status,
  lines,
  modelsReady,
  onWarnModels,
  onStopLiveModes,
}) => {
  const [myNumber] = useState(() => getMyCallNumber());
  const [myLang, setMyLang] = useState(() => getMyCallLang());
  const [onlineSwitch, setOnlineSwitch] = useState(() =>
    getCallOnlinePref() || phase !== "OFFLINE"
  );
  const [dialInput, setDialInput] = useState(() => getLastDialed());
  const [muted, setMuted] = useState(engine.muted);
  const [speaker, setSpeaker] = useState(engine.speaker);
  const [hearOriginal, setHearOriginal] = useState(engine.hearOriginal);
  const [shareMsg, setShareMsg] = useState<string | null>(null);

  useEffect(() => {
    const shouldBeOn = phase !== "OFFLINE" || getCallOnlinePref();
    setOnlineSwitch(shouldBeOn);
  }, [phase]);

  const handleToggleOnline = (checked: boolean) => {
    setOnlineSwitch(checked);
    setCallOnlinePref(checked);
    if (checked) {
      engine.goOnline();
    } else {
      engine.goOffline();
    }
  };

  const handleLangChange = (code: string) => {
    setMyLang(code);
    setMyCallLang(code);
  };

  const handleShare = async () => {
    const text =
      `Menga Jonli Tarjimon orqali tarjimali qo'ng'iroq qiling. Mening raqamim: ${prettyNumber(myNumber)}\n` +
      `Ilova: https://github.com/kutlimratov-glitch/jonli-tarjimon/releases/latest`;
    try {
      if (navigator.share) {
        await navigator.share({ title: "Jonli Tarjimon", text });
        return;
      }
    } catch {
      // fall through to clipboard
    }
    try {
      await navigator.clipboard.writeText(text);
      setShareMsg("Raqam nusxalandi");
      window.setTimeout(() => setShareMsg(null), 2500);
    } catch {
      setShareMsg(`Raqamingiz: ${prettyNumber(myNumber)}`);
      window.setTimeout(() => setShareMsg(null), 3500);
    }
  };

  const handleCall = () => {
    const num = dialInput.replace(/\D/g, "");
    if (num.length < 6) {
      setShareMsg("6 xonali raqamni kiriting");
      window.setTimeout(() => setShareMsg(null), 2500);
      return;
    }
    if (!modelsReady) {
      onWarnModels();
      return;
    }
    onStopLiveModes();
    if (!onlineSwitch) {
      setOnlineSwitch(true);
      setCallOnlinePref(true);
    }
    setLastDialed(num);
    void engine.startCall(num);
  };

  const handleAccept = () => {
    if (!modelsReady) {
      onWarnModels();
      return;
    }
    onStopLiveModes();
    void engine.accept();
  };

  const inCall =
    phase === "OUTGOING" || phase === "CONNECTING" || phase === "ACTIVE";

  return (
    <div className="mx-auto w-full max-w-4xl space-y-4">
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {/* Mening raqamim va tilim */}
        <section className="rounded-[14px] bg-[#F3F6F5] p-4 space-y-3">
          <div>
            <div className="text-xs text-[#5F6B68]">Sizning raqamingiz</div>
            <div className="mt-1 flex items-center justify-between gap-3">
              <span className="font-mono text-3xl font-bold tracking-wider text-[#0E7C66] tabular-nums">
                {prettyNumber(myNumber)}
              </span>
              <button
                type="button"
                onClick={handleShare}
                className="min-h-[40px] px-3 py-1.5 text-sm font-medium text-[#0E7C66] hover:bg-white/70 rounded-lg transition-colors whitespace-nowrap shrink-0"
              >
                Ulashish
              </button>
            </div>
            {shareMsg && (
              <p className="mt-1 text-xs font-medium text-[#0E7C66]">{shareMsg}</p>
            )}
          </div>

          <div>
            <label
              htmlFor="my-call-lang"
              className="block text-sm text-[#5F6B68]"
            >
              Mening tilim (men shu tilda gapiraman va eshitaman):
            </label>
            <select
              id="my-call-lang"
              value={myLang}
              onChange={(e) => handleLangChange(e.target.value)}
              className="mt-1.5 w-full rounded-lg border border-black/10 bg-white px-3 py-2.5 text-sm text-[#111917] focus:outline-none focus:ring-2 focus:ring-[#0E7C66]"
            >
              {LANGS.map((l) => (
                <option key={l.code} value={l.code}>
                  {l.name}
                </option>
              ))}
            </select>
          </div>

          <label className="flex min-h-[44px] cursor-pointer items-center justify-between gap-3 pt-1">
            <span className="text-sm font-medium text-[#111917]">
              Qo&apos;ng&apos;iroqlarni qabul qilish
            </span>
            <input
              type="checkbox"
              checked={onlineSwitch}
              onChange={(e) => handleToggleOnline(e.target.checked)}
              className="h-5 w-5 accent-[#0E7C66]"
            />
          </label>
        </section>

        {/* Qo'ng'iroq qilish / Kiruvchi / Suhbat davomida */}
        <section className="rounded-[14px] bg-[#F3F6F5] p-4 flex flex-col justify-between">
          {!inCall && phase !== "INCOMING" && (
            <div className="space-y-3">
              <div>
                <label
                  htmlFor="dial-number"
                  className="block text-sm text-[#5F6B68]"
                >
                  Suhbatdosh raqami
                </label>
                <input
                  id="dial-number"
                  type="tel"
                  inputMode="numeric"
                  maxLength={7}
                  value={dialInput}
                  onChange={(e) =>
                    setDialInput(e.target.value.replace(/[^\d\s]/g, ""))
                  }
                  placeholder="masalan 482913"
                  className="mt-1.5 w-full rounded-lg border border-black/10 bg-white px-3 py-2.5 font-mono text-2xl tracking-wider text-[#111917] tabular-nums focus:outline-none focus:ring-2 focus:ring-[#0E7C66]"
                />
              </div>
              <button
                type="button"
                onClick={handleCall}
                className="w-full min-h-[52px] rounded-xl bg-[#0E7C66] px-4 py-3 text-base font-semibold text-white hover:bg-[#095C4C] transition-colors whitespace-nowrap"
              >
                Qo&apos;ng&apos;iroq qilish
              </button>
            </div>
          )}

          {phase === "INCOMING" && (
            <div className="space-y-3 my-auto">
              <div className="text-base font-semibold text-[#111917]">
                Kiruvchi qo&apos;ng&apos;iroq
              </div>
              <div className="grid grid-cols-2 gap-3">
                <button
                  type="button"
                  onClick={handleAccept}
                  className="min-h-[56px] rounded-xl bg-[#2E7D32] px-4 py-3 text-base font-semibold text-white hover:opacity-95 transition-opacity whitespace-nowrap"
                >
                  Qabul qilish
                </button>
                <button
                  type="button"
                  onClick={() => engine.decline()}
                  className="min-h-[56px] rounded-xl bg-[#C62828] px-4 py-3 text-base font-semibold text-white hover:opacity-95 transition-opacity whitespace-nowrap"
                >
                  Rad etish
                </button>
              </div>
            </div>
          )}

          {inCall && (
            <div className="space-y-3">
              <div className="grid grid-cols-2 gap-2">
                <label className="flex min-h-[44px] cursor-pointer items-center gap-2 rounded-lg bg-white px-3 py-2 text-sm">
                  <input
                    type="checkbox"
                    checked={muted}
                    onChange={(e) => {
                      const v = e.target.checked;
                      setMuted(v);
                      engine.muted = v;
                      engine.applySettings();
                    }}
                    className="h-4 w-4 accent-[#0E7C66]"
                  />
                  <span>Mikrofon o&apos;chiq</span>
                </label>

                <label className="flex min-h-[44px] cursor-pointer items-center gap-2 rounded-lg bg-white px-3 py-2 text-sm">
                  <input
                    type="checkbox"
                    checked={speaker}
                    onChange={(e) => {
                      const v = e.target.checked;
                      setSpeaker(v);
                      engine.speaker = v;
                      engine.applySettings();
                    }}
                    className="h-4 w-4 accent-[#0E7C66]"
                  />
                  <span>Karnay</span>
                </label>
              </div>

              <label className="flex min-h-[44px] cursor-pointer items-center gap-2 rounded-lg bg-white px-3 py-2 text-sm">
                <input
                  type="checkbox"
                  checked={hearOriginal}
                  onChange={(e) => {
                    const v = e.target.checked;
                    setHearOriginal(v);
                    engine.hearOriginal = v;
                    engine.applySettings();
                  }}
                  className="h-4 w-4 accent-[#0E7C66]"
                />
                <span>Suhbatdoshning asl ovozini ham eshitish</span>
              </label>

              <button
                type="button"
                onClick={() => engine.hangup()}
                className="w-full min-h-[52px] rounded-xl bg-[#C62828] px-4 py-3 text-base font-semibold text-white hover:opacity-95 transition-opacity whitespace-nowrap"
              >
                Tugatish
              </button>
            </div>
          )}
        </section>
      </div>

      {/* Holat va tarjima jurnali */}
      <div className="space-y-2 pt-1">
        <div className="text-base font-bold text-[#0E7C66]">{status}</div>

        <div className="min-h-[120px] max-h-[320px] overflow-y-auto rounded-[14px] border border-black/10 bg-white p-4 space-y-3">
          {lines.length === 0 ? (
            <p className="text-sm text-[#5F6B68]">
              Qo&apos;ng&apos;iroq paytidagi nutq va tarjimalar shu yerda ko&apos;rinadi.
            </p>
          ) : (
            lines.map((l) => (
              <div
                key={l.id}
                className="border-b border-black/5 pb-2 last:border-none last:pb-0 text-[15px] leading-relaxed"
              >
                {l.mine ? (
                  <p className="text-[#111917]">
                    <span className="font-semibold text-[#095C4C]">Siz:</span>{" "}
                    {l.original}
                  </p>
                ) : (
                  <div>
                    <p className="text-[#5F6B68]">
                      <span className="font-semibold text-[#111917]">
                        Suhbatdosh [{langName(l.lang)}]:
                      </span>{" "}
                      {l.original}
                    </p>
                    {l.translated && (
                      <p className="mt-0.5 font-medium text-[#0E7C66]">
                        → {l.translated}
                      </p>
                    )}
                  </div>
                )}
              </div>
            ))
          )}
        </div>

        <p className="text-xs leading-relaxed text-[#5F6B68]">
          Ikkala qurilmada ham Jonli Tarjimon ochiq va «Qo&apos;ng&apos;iroqlarni qabul qilish»
          yoqilgan bo&apos;lishi kerak. Har kim o&apos;z tilini tanlaydi va suhbatdoshni o&apos;z
          tilida eshitadi. Har gapdan keyin bir necha soniya kechikish bo&apos;ladi.
        </p>
      </div>
    </div>
  );
};
