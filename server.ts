import express from "express";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { createServer as createViteServer } from "vite";
import { GoogleGenAI, ThinkingLevel, Type } from "@google/genai";
import { LANGS, langByCode, normalizeLangCode } from "./src/lib/langs.ts";
import { cyrillicToLatin, hasCyrillic } from "./src/lib/translit.ts";
import { isJunkText } from "./src/lib/textFilter.ts";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PORT = 3000;

function getAiClients() {
  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey) return null;
  const httpOptions = {
    headers: {
      "User-Agent": "aistudio-build",
    },
  };
  return {
    ai: new GoogleGenAI({ apiKey, httpOptions }),
    ttsAi: new GoogleGenAI({ apiKey, apiVersion: "v1beta", httpOptions }),
  };
}

const clients = getAiClients();

const SUPPORTED_LIST = LANGS.map((l) => `${l.code} (${l.name})`).join(", ");

async function transcribeAudio(
  audioBase64: string,
  mimeType: string,
  forcedLang?: string
): Promise<string> {
  if (!clients) {
    throw new Error("GEMINI_API_KEY sozlanmagan");
  }
  const hint = forcedLang
    ? `Spoken language hint: ${langByCode(forcedLang)?.name ?? forcedLang} (${forcedLang}). `
    : "";
  const response = await clients.ai.models.generateContent({
    model: "gemini-3.5-transcribe",
    contents: {
      parts: [
        {
          inlineData: {
            mimeType,
            data: audioBase64,
          },
        },
        {
          text: `${hint}Transcribe the speech in this audio verbatim in its original language. Do not translate. If there is only silence, music, or background noise with no clear speech, return an empty string.`,
        },
      ],
    },
  });
  return (response.text ?? "").trim();
}

async function detectAndTranslate(params: {
  text: string;
  forcedLang?: string;
  targetLang?: string;
  mode?: string;
  partnerLang?: string;
  isSelf?: boolean;
}): Promise<{
  srcLang: string;
  tgtLang: string;
  original: string;
  translated: string;
}> {
  if (!clients) {
    throw new Error("GEMINI_API_KEY sozlanmagan");
  }
  const { text, forcedLang, targetLang, mode, partnerLang, isSelf } = params;

  const detectPrompt = [
    `Analyze this spoken transcript: "${text}"`,
    forcedLang
      ? `The speaker's language is known to be "${forcedLang}".`
      : `Identify the ISO 639-1 language code from this supported set: ${SUPPORTED_LIST}. If unsure, pick the closest ISO 639-1 code.`,
    mode === "conversation" && !isSelf && partnerLang
      ? `Context: live conversation between an Uzbek (uz) speaker and a partner speaking ${partnerLang}.`
      : "",
  ]
    .filter(Boolean)
    .join(" ");

  const detectRes = await clients.ai.models.generateContent({
    model: "gemini-4-hydrogen",
    contents: detectPrompt,
    config: {
      thinkingConfig: { thinkingLevel: ThinkingLevel.LOW },
      responseMimeType: "application/json",
      responseSchema: {
        type: Type.OBJECT,
        properties: {
          lang: {
            type: Type.STRING,
            description: "Two-letter ISO 639-1 language code (e.g. uz, ru, en, tr).",
          },
        },
        required: ["lang"],
      },
    },
  });

  let detectedLang = forcedLang ? normalizeLangCode(forcedLang) : "en";
  try {
    const parsed = JSON.parse((detectRes.text ?? "{}").trim()) as { lang?: string };
    if (parsed.lang && !forcedLang) {
      detectedLang = normalizeLangCode(parsed.lang);
    }
  } catch {
    // fallback to forced or en
  }

  let original = text.trim();
  if (detectedLang === "uz" && hasCyrillic(original)) {
    original = cyrillicToLatin(original);
  }

  let resolvedTarget = targetLang ? normalizeLangCode(targetLang) : "uz";
  if (mode === "conversation") {
    if (detectedLang === "uz") {
      if (!partnerLang) {
        return { srcLang: "uz", tgtLang: "?", original, translated: "" };
      }
      resolvedTarget = normalizeLangCode(partnerLang);
    } else {
      resolvedTarget = "uz";
    }
  }

  if (detectedLang === resolvedTarget) {
    return {
      srcLang: detectedLang,
      tgtLang: resolvedTarget,
      original,
      translated: "",
    };
  }

  const srcName = langByCode(detectedLang)?.name ?? detectedLang;
  const tgtName = langByCode(resolvedTarget)?.name ?? resolvedTarget;
  const uzNote =
    resolvedTarget === "uz"
      ? " Use standard modern Uzbek Latin script (o', g', sh, ch)."
      : "";

  const trRes = await clients.ai.models.generateContent({
    model: "gemini-4-hydrogen",
    contents: `Translate the following ${srcName} (${detectedLang}) text into natural ${tgtName} (${resolvedTarget}).${uzNote} Return ONLY the translated text with no quotes or explanation.\n\nText: ${original}`,
    config: {
      thinkingConfig: { thinkingLevel: ThinkingLevel.LOW },
    },
  });

  let translated = (trRes.text ?? "").trim();
  if (resolvedTarget === "uz" && hasCyrillic(translated)) {
    translated = cyrillicToLatin(translated);
  }

  return {
    srcLang: detectedLang,
    tgtLang: resolvedTarget,
    original,
    translated,
  };
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: "25mb" }));

  app.get("/api/health", (_req, res) => {
    res.json({
      ok: true,
      aiReady: Boolean(process.env.GEMINI_API_KEY),
    });
  });

  app.post("/api/stt-translate", async (req, res) => {
    try {
      const {
        audioBase64,
        mimeType = "audio/wav",
        forcedLang,
        targetLang,
        mode,
        partnerLang,
        isSelf,
      } = req.body as {
        audioBase64?: string;
        mimeType?: string;
        forcedLang?: string;
        targetLang?: string;
        mode?: "conversation" | "media" | "call" | "file";
        partnerLang?: string;
        isSelf?: boolean;
      };

      if (!audioBase64) {
        res.status(400).json({ error: "Audio ma'lumoti yuborilmadi" });
        return;
      }
      if (!clients) {
        res.status(500).json({
          error: "GEMINI_API_KEY sozlanmagan. Settings > Secrets bo'limini tekshiring.",
        });
        return;
      }

      const rawText = await transcribeAudio(
        audioBase64,
        mimeType,
        isSelf ? "uz" : forcedLang
      );

      if (!rawText || isJunkText(rawText)) {
        res.json({ empty: true });
        return;
      }

      const result = await detectAndTranslate({
        text: rawText,
        forcedLang: isSelf ? "uz" : forcedLang,
        targetLang,
        mode,
        partnerLang,
        isSelf,
      });

      res.json({
        empty: false,
        ...result,
      });
    } catch (err) {
      const message = err instanceof Error ? err.message : "Tarjima xatosi";
      console.error("/api/stt-translate error:", err);
      res.status(500).json({ error: message });
    }
  });

  app.post("/api/translate", async (req, res) => {
    try {
      const { text, srcLang, tgtLang } = req.body as {
        text?: string;
        srcLang?: string;
        tgtLang?: string;
      };
      if (!text || !tgtLang) {
        res.status(400).json({ error: "Matn yoki maqsad tili ko'rsatilmagan" });
        return;
      }
      if (!clients) {
        res.status(500).json({ error: "GEMINI_API_KEY sozlanmagan" });
        return;
      }

      const src = normalizeLangCode(srcLang || "en");
      const tgt = normalizeLangCode(tgtLang);
      if (src === tgt) {
        res.json({ translated: text });
        return;
      }

      const srcName = langByCode(src)?.name ?? src;
      const tgtName = langByCode(tgt)?.name ?? tgt;
      const uzNote =
        tgt === "uz"
          ? " Use standard modern Uzbek Latin script (o', g', sh, ch)."
          : "";

      const trRes = await clients.ai.models.generateContent({
        model: "gemini-4-hydrogen",
        contents: `Translate this ${srcName} (${src}) text to natural ${tgtName} (${tgt}).${uzNote} Return ONLY the translation.\n\nText: ${text}`,
        config: {
          thinkingConfig: { thinkingLevel: ThinkingLevel.LOW },
        },
      });

      let translated = (trRes.text ?? "").trim();
      if (tgt === "uz" && hasCyrillic(translated)) {
        translated = cyrillicToLatin(translated);
      }

      res.json({ translated });
    } catch (err) {
      const message = err instanceof Error ? err.message : "Tarjima xatosi";
      console.error("/api/translate error:", err);
      res.status(500).json({ error: message });
    }
  });

  app.post("/api/tts", async (req, res) => {
    try {
      const { text, lang = "uz", female = null } = req.body as {
        text?: string;
        lang?: string;
        female?: boolean | null;
      };
      if (!text || !text.trim()) {
        res.status(400).json({ error: "Matn bo'sh" });
        return;
      }
      if (!clients) {
        res.status(500).json({ error: "GEMINI_API_KEY sozlanmagan" });
        return;
      }

      const voiceName =
        female === true ? "Kore" : female === false ? "Charon" : "Zephyr";
      const langLabel = langByCode(lang)?.name ?? lang;

      const response = await clients.ttsAi.models.generateContent({
        model: "gemini-3.8-flash-lite-tts",
        contents: [
          {
            role: "user",
            parts: [
              {
                text: text.trim(),
                speechMetadata: {
                  style: `Clear, natural spoken ${langLabel} pronunciation`,
                },
              },
            ],
          },
        ],
        config: {
          responseModalities: ["AUDIO"],
          speechConfig: {
            voiceConfig: {
              prebuiltVoiceConfig: { voiceName },
            },
          },
        },
      });

      const base64Audio =
        response.candidates?.[0]?.content?.parts?.[0]?.inlineData?.data;
      if (!base64Audio) {
        res.status(500).json({ error: "Ovoz yaratib bo'lmadi" });
        return;
      }

      res.json({
        audioBase64: base64Audio,
        mimeType: "audio/wav",
      });
    } catch (err) {
      const message = err instanceof Error ? err.message : "TTS xatosi";
      console.error("/api/tts error:", err);
      res.status(500).json({ error: message });
    }
  });

  app.get("/api/check-update", async (_req, res) => {
    try {
      const gh = await fetch(
        "https://api.github.com/repos/kutlimratov-glitch/jonli-tarjimon/releases/latest",
        {
          headers: {
            Accept: "application/vnd.github+json",
            "User-Agent": "JonliTarjimon-Web",
          },
        }
      );
      if (!gh.ok) {
        res.json({ current: "0.1", latest: "0.1", upToDate: true });
        return;
      }
      const data = (await gh.json()) as {
        tag_name?: string;
        html_url?: string;
        body?: string;
      };
      res.json({
        current: "0.1",
        tag: data.tag_name ?? "build-1",
        url: data.html_url ?? "https://github.com/kutlimratov-glitch/jonli-tarjimon/releases",
        notes: data.body ?? "",
      });
    } catch {
      res.json({ current: "0.1", latest: "0.1", upToDate: true });
    }
  });

  if (process.env.NODE_ENV === "production") {
    const distDir = path.join(__dirname, "dist");
    app.use(express.static(distDir));
    app.get("*", (_req, res) => {
      res.sendFile(path.join(distDir, "index.html"));
    });
  } else {
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: "spa",
    });
    app.use(vite.middlewares);
  }

  app.listen(PORT, "0.0.0.0", () => {
    console.log(`Jonli Tarjimon server listening on http://0.0.0.0:${PORT}`);
  });
}

startServer();
