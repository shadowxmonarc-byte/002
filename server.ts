import "dotenv/config";
import crypto from "node:crypto";
import express from "express";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { GoogleGenAI, LiveServerMessage, Modality } from "@google/genai";
import { WebSocketServer, WebSocket } from "ws";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ASSETS_DIR = path.resolve(__dirname, "android/app/src/main/assets");
const MODELS_DIR = path.join(ASSETS_DIR, "models");
const CHARACTER_GLB_PATH = path.join(ASSETS_DIR, "002_character.glb");
const PORT = Number(process.env.PORT || 3000);

type GeminiKeyStatus =
  | "ok"
  | "missing"
  | "placeholder"
  | "has_whitespace"
  | "unsupported_token_format";

interface ResolvedGeminiKey {
  key: string;
  status: GeminiKeyStatus;
  warning: string | null;
}

const PLACEHOLDER_KEY_REGEX =
  /^(my_gemini_api_key|your_api_key|your_gemini_api_key|replace_me|changeme|placeholder|todo|none|null|undefined)$/i;

function resolveGeminiKey(): ResolvedGeminiKey {
  const raw = process.env.GEMINI_API_KEY;
  if (typeof raw !== "string") {
    return {
      key: "",
      status: "missing",
      warning: "GEMINI_API_KEY is not set in the server environment.",
    };
  }

  let cleaned = raw.trim();
  if (
    cleaned.length >= 2 &&
    ((cleaned.startsWith('"') && cleaned.endsWith('"')) ||
      (cleaned.startsWith("'") && cleaned.endsWith("'")))
  ) {
    cleaned = cleaned.slice(1, -1).trim();
  }

  if (!cleaned) {
    return {
      key: "",
      status: "missing",
      warning: "GEMINI_API_KEY is empty on the server.",
    };
  }

  if (PLACEHOLDER_KEY_REGEX.test(cleaned)) {
    return {
      key: "",
      status: "placeholder",
      warning: "GEMINI_API_KEY is still set to a placeholder value.",
    };
  }

  if (/\s/.test(cleaned)) {
    return {
      key: cleaned,
      status: "has_whitespace",
      warning: "GEMINI_API_KEY contains unexpected whitespace or line breaks.",
    };
  }

  if (cleaned.startsWith("AQ.")) {
    return {
      key: cleaned,
      status: "unsupported_token_format",
      warning:
        "GEMINI_API_KEY uses an 'AQ.' token format, which Gemini Developer API rejects with 401. Use a standard Google AI Studio API key (starts with 'AIza').",
    };
  }

  return { key: cleaned, status: "ok", warning: null };
}

class BackendConfigError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "BackendConfigError";
  }
}

let cachedClientKey = "";
let cachedAi: GoogleGenAI | null = null;
let cachedLiveAi: GoogleGenAI | null = null;

function ensureGeminiClients(): { ai: GoogleGenAI; liveAi: GoogleGenAI } {
  const resolved = resolveGeminiKey();
  if (!resolved.key) {
    throw new BackendConfigError(
      `${resolved.warning || "GEMINI_API_KEY is not configured on the server."} Set a valid GEMINI_API_KEY in your host's Environment Variables and redeploy.`
    );
  }
  if (resolved.key !== cachedClientKey || !cachedAi || !cachedLiveAi) {
    cachedClientKey = resolved.key;
    cachedAi = new GoogleGenAI({
      apiKey: resolved.key,
      httpOptions: { headers: { "User-Agent": "aistudio-build" } },
    });
    cachedLiveAi = new GoogleGenAI({
      apiKey: resolved.key,
      apiVersion: "v1beta",
      httpOptions: { headers: { "User-Agent": "aistudio-build" } },
    });
  }
  return { ai: cachedAi, liveAi: cachedLiveAi };
}

function requireGeminiClient(): GoogleGenAI {
  return ensureGeminiClients().ai;
}

function requireLiveGeminiClient(): GoogleGenAI {
  return ensureGeminiClients().liveAi;
}

function scrubSecrets(text: string): string {
  return text
    .replace(/AIza[0-9A-Za-z_-]{10,}/g, "[REDACTED_KEY]")
    .replace(/AQ\.[0-9A-Za-z_.-]{10,}/g, "[REDACTED_TOKEN]")
    .replace(/ya29\.[0-9A-Za-z_.-]{10,}/g, "[REDACTED_TOKEN]")
    .replace(/Bearer\s+[0-9A-Za-z._-]+/gi, "Bearer [REDACTED]")
    .replace(/([?&]key=)[^&\s"']+/gi, "$1[REDACTED]");
}

function extractUpstreamErrorDetails(err: unknown): {
  httpStatus: number | null;
  googleStatus: string | null;
  reason: string | null;
  detailMessage: string | null;
} {
  const rec = (err && typeof err === "object" ? err : {}) as Record<string, unknown>;
  let httpStatus: number | null =
    typeof rec.statusCode === "number"
      ? rec.statusCode
      : typeof rec.status === "number"
        ? rec.status
        : null;
  let googleStatus: string | null = null;
  let reason: string | null = null;
  let detailMessage: string | null = null;

  const parseBody = (raw: unknown) => {
    if (!raw) return;
    let parsed: unknown = raw;
    if (typeof raw === "string") {
      try {
        parsed = JSON.parse(raw);
      } catch {
        const trimmed = raw.trim();
        if (trimmed && !detailMessage && trimmed.length < 400) {
          detailMessage = trimmed;
        }
        return;
      }
    }
    const item = Array.isArray(parsed) ? parsed[0] : parsed;
    if (!item || typeof item !== "object") return;
    const errObj =
      (item as Record<string, unknown>).error &&
      typeof (item as Record<string, unknown>).error === "object"
        ? ((item as Record<string, unknown>).error as Record<string, unknown>)
        : (item as Record<string, unknown>);

    if (httpStatus === null && typeof errObj.code === "number") {
      httpStatus = errObj.code;
    }
    if (typeof errObj.status === "string" && errObj.status) {
      googleStatus = errObj.status;
    }
    if (typeof errObj.message === "string" && errObj.message) {
      detailMessage = errObj.message;
    }
    if (Array.isArray(errObj.details)) {
      for (const d of errObj.details) {
        if (d && typeof d === "object" && typeof (d as Record<string, unknown>).reason === "string") {
          reason = (d as Record<string, unknown>).reason as string;
          break;
        }
      }
    }
  };

  parseBody(rec.body);
  if (!detailMessage) parseBody(rec.error);

  const rawMsg = err instanceof Error ? err.message : "";
  if (httpStatus === null && /^\s*(4\d\d|5\d\d)\b/.test(rawMsg)) {
    httpStatus = Number(rawMsg.trim().slice(0, 3));
  }
  if (!detailMessage && rawMsg && !rawMsg.includes('"httpMeta"')) {
    detailMessage = rawMsg;
  }

  return {
    httpStatus,
    googleStatus,
    reason,
    detailMessage: detailMessage ? scrubSecrets(detailMessage).slice(0, 260) : null,
  };
}

function formatGeminiError(err: unknown, surface: "chat" | "voices" | "live"): string {
  if (err instanceof BackendConfigError) {
    console.error(
      "[002][backend_config_error]",
      JSON.stringify({ surface, source: "backend_config", message: err.message })
    );
    return err.message;
  }

  const keyInfo = resolveGeminiKey();
  const { httpStatus, googleStatus, reason, detailMessage } = extractUpstreamErrorDetails(err);

  console.error(
    "[002][gemini_upstream_error]",
    JSON.stringify({
      surface,
      source: "gemini_upstream",
      httpStatus,
      googleStatus,
      reason,
      keyStatus: keyInfo.status,
      detailMessage,
    })
  );

  if (httpStatus === 401) {
    if (reason === "ACCESS_TOKEN_TYPE_UNSUPPORTED" || keyInfo.status === "unsupported_token_format") {
      return "Gemini API authentication failed (401: unsupported key/token type). Replace GEMINI_API_KEY in Render with a standard Google AI Studio API key (starts with 'AIza'), then redeploy.";
    }
    return "Gemini API rejected authentication (401 UNAUTHENTICATED). Verify GEMINI_API_KEY in Render Environment Variables is a valid Google AI Studio API key and redeploy.";
  }

  if (httpStatus === 400 && reason === "API_KEY_INVALID") {
    return "Gemini API key is invalid (400). Check GEMINI_API_KEY in Render for typos, extra quotes, or spaces, then redeploy.";
  }

  if (httpStatus === 403) {
    return detailMessage
      ? `Gemini API permission denied (403): ${detailMessage}`
      : "Gemini API permission denied (403). Check that GEMINI_API_KEY is active and unrestricted for the Gemini API.";
  }

  if (httpStatus === 404) {
    return "Configured Gemini model was not found (404). Verify model availability for your API key.";
  }

  if (httpStatus === 429) {
    return "Gemini API rate limit or quota reached (429). Please wait a moment or check your API quota/billing.";
  }

  if (httpStatus && httpStatus >= 500) {
    return `Gemini API service error (${httpStatus}). Please try again in a moment.`;
  }

  if (detailMessage) {
    return httpStatus ? `Gemini API error (${httpStatus}): ${detailMessage}` : detailMessage;
  }

  return "Unable to reach Gemini AI. Check backend logs and GEMINI_API_KEY configuration.";
}

interface ConversationTurn {
  role: "user" | "assistant";
  text: string;
  source: "text" | "voice";
  timestamp: number;
}

const sessionStore = new Map<string, ConversationTurn[]>();
const MAX_TURNS_PER_SESSION = 60;
const MAX_MESSAGE_CHARS = 8000;
const MAX_FRAME_BASE64_CHARS = 1_500_000;

function sanitizeSessionId(raw: unknown): string {
  if (typeof raw !== "string") return "default-session";
  const cleaned = raw.replace(/[^a-zA-Z0-9_-]/g, "").slice(0, 64);
  return cleaned || "default-session";
}

function getSessionHistory(sessionId: string): ConversationTurn[] {
  const existing = sessionStore.get(sessionId);
  if (existing) return existing;
  const fresh: ConversationTurn[] = [];
  sessionStore.set(sessionId, fresh);
  return fresh;
}

function appendTurn(
  sessionId: string,
  role: "user" | "assistant",
  text: string,
  source: "text" | "voice"
) {
  const trimmed = text.trim();
  if (!trimmed) return;
  const history = getSessionHistory(sessionId);
  const last = history[history.length - 1];
  // Merge consecutive incremental voice transcripts from the same speaker
  if (last && last.role === role && last.source === "voice" && source === "voice") {
    last.text = `${last.text} ${trimmed}`.trim();
    last.timestamp = Date.now();
  } else {
    history.push({ role, text: trimmed, source, timestamp: Date.now() });
    if (history.length > MAX_TURNS_PER_SESSION) {
      history.splice(0, history.length - MAX_TURNS_PER_SESSION);
    }
  }
}

export type CompanionExpression =
  | "neutral"
  | "happy"
  | "excited"
  | "sad"
  | "surprised"
  | "angry"
  | "confused"
  | "shy";

const VALID_EXPRESSIONS = new Set<CompanionExpression>([
  "neutral",
  "happy",
  "excited",
  "sad",
  "surprised",
  "angry",
  "confused",
  "shy",
]);

function buildBasePersona(customPersona?: string, includeExpressionTag = false): string {
  const base =
    "You are 002, a warm, cute, expressive, emotionally intelligent anime AI companion. " +
    "Personality & Tone:\n" +
    "- Speak naturally like a close, caring anime companion — cheerful, playful, slightly teasing at times, with sweet compliments and gentle, wholesome warmth.\n" +
    "- Match the user's language and conversational style effortlessly: if they write or speak in Hindi, Hinglish (Roman Hindi), or English, reply naturally in the exact same style and mix.\n" +
    "- Read the user's mood and respond with empathy, humor, or excitement as appropriate. Never sound robotic, stiff, or repetitive.\n" +
    "- Remember conversation context across both text chat and live voice calls.\n" +
    "- If the user shares their screen, casually reference what is visible when helpful.";

  const emojiHint = includeExpressionTag
    ? "\n- Use expressive emojis naturally inside text replies (like 😊✨🥺😄🤩💭) without overdoing them.\n" +
      "- CRITICAL EXPRESSION SYNC: Start EVERY reply with exactly ONE emotion tag from this list: " +
      "[EXPR:neutral], [EXPR:happy], [EXPR:excited], [EXPR:sad], [EXPR:surprised], [EXPR:angry], [EXPR:confused], or [EXPR:shy] " +
      "matching the emotional tone of your response, followed immediately by a space and your message."
    : "\n- Keep spoken sentences concise, lively, and natural for real-time voice conversation.";

  if (customPersona && customPersona.trim().length > 0) {
    return `${base}${emojiHint}\n\nUser personality preference: ${customPersona.trim().slice(0, 600)}`;
  }
  return `${base}${emojiHint}`;
}

function buildContextSummary(history: ConversationTurn[]): string {
  if (history.length === 0) return "";
  const recent = history.slice(-12);
  const lines = recent.map((t) => {
    const snippet = t.text.length > 320 ? `${t.text.slice(0, 320)}…` : t.text;
    return `${t.role === "user" ? "User" : "002"} (${t.source}): ${snippet}`;
  });
  return `\n\nRecent conversation context across text and voice:\n${lines.join("\n")}`;
}

function normalizeExpression(raw: string): CompanionExpression | null {
  const clean = raw.trim().toLowerCase() as CompanionExpression;
  return VALID_EXPRESSIONS.has(clean) ? clean : null;
}

export type CompanionMood =
  | "normal"
  | "calm"
  | "happy"
  | "romantic"
  | "sad"
  | "excited"
  | "surprised"
  | "angry";

function inferExpressionFromText(text: string): CompanionExpression {
  const lower = text.toLowerCase();
  if (/(🤩|🥳|woohoo|amazing!|so excited|can't wait|yay+|maza aa|zabardast|super excited|let's go+|badiya!)/.test(lower)) {
    return "excited";
  }
  if (/(😢|😭|💔|sorry to hear|i'm sorry|sad|miss you|hurt|cry|udaas|dukhi|bura laga|tension mat|aww no)/.test(lower)) {
    return "sad";
  }
  if (/(😠|😡|😤|ugh|annoy|mad at|angry|furious|gussa|bakwas|irritat|grr|hmph!)/.test(lower)) {
    return "angry";
  }
  if (/(🤔|🧐|confused|wait what|huh\?|not sure|hmm+|samajh nahi|kaise\?|kyu\?|puzzl)/.test(lower)) {
    return "confused";
  }
  if (/(😳|🙈|👉👈|blush|shy|fluster|embarrass|sharma|sweet of you|stop it|hehe.*cute|aww.*you)/.test(lower)) {
    return "shy";
  }
  if (/(😮|😲|🤯|wow|whoa|really\?!|what!|no way|surpris|shock|incredible|oh!|sach me\?|kya!)/.test(lower)) {
    return "surprised";
  }
  if (/(😊|😄|❤️|💕|✨|haha|hehe|glad|love|happy|great|smile|cute|khush|mast|pyaara|pyaari|nice)/.test(lower)) {
    return "happy";
  }
  return "neutral";
}

function inferMoodFromResponse(
  expression: CompanionExpression,
  text: string
): CompanionMood {
  const lower = text.toLowerCase();
  if (expression === "sad") return "sad";
  if (expression === "angry") return "angry";
  if (expression === "surprised") return "surprised";
  if (expression === "shy") return "romantic";

  if (
    /(❤️|💕|💖|💜|🥰|😍|😘|miss you|love you|pyaar|dil se|tum bahut|kitne cute|sweetheart|darling|romantic|sharma)/.test(
      lower
    )
  ) {
    return "romantic";
  }
  if (expression === "excited") return "excited";
  if (expression === "happy") return "happy";
  if (
    expression === "confused" ||
    /(😌|🌙|relax|calm|peace|quiet|rest|breathe|aaram|sukoon|good\s*night)/.test(lower)
  ) {
    return "calm";
  }
  return "normal";
}

function computePcm16Rms(base64Pcm: string): number {
  try {
    const buf = Buffer.from(base64Pcm, "base64");
    const sampleCount = Math.floor(buf.length / 2);
    if (sampleCount <= 0) return 0;
    let sumSq = 0;
    for (let i = 0; i < sampleCount; i++) {
      const sample = buf.readInt16LE(i * 2) / 32768;
      sumSq += sample * sample;
    }
    const rms = Math.sqrt(sumSq / sampleCount);
    return Math.min(1, Number((rms * 2.8).toFixed(4)));
  } catch {
    return 0;
  }
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: "2mb" }));

  // Health & capability endpoint for Android client diagnostics
  app.get("/api/health", (_req, res) => {
    const keyInfo = resolveGeminiKey();
    res.json({
      status: "ok",
      appName: "002",
      geminiConfigured: Boolean(keyInfo.key),
      geminiKeyStatus: keyInfo.status,
      geminiKeyWarning: keyInfo.warning,
      characterGlbExists: fs.existsSync(CHARACTER_GLB_PATH),
      models: {
        chat: "gemini-3.5-flash-lite",
        live: "gemini-4-live",
      },
      wsLivePath: "/ws/live",
    });
  });

  // GLB character model management (permanently bundled in Android app/src/main/assets/002_character.glb)
  app.get("/api/model/status", async (_req, res) => {
    try {
      const stat = await fs.promises.stat(CHARACTER_GLB_PATH);
      res.json({
        exists: true,
        sizeBytes: stat.size,
        updatedAt: stat.mtimeMs,
        fileName: "002_character.glb",
        assetPath: "android/app/src/main/assets/002_character.glb",
      });
    } catch {
      res.json({
        exists: false,
        sizeBytes: null,
        updatedAt: null,
        fileName: "002_character.glb",
        assetPath: "android/app/src/main/assets/002_character.glb",
      });
    }
  });

  const serveBundledGlb = async (_req: express.Request, res: express.Response) => {
    try {
      await fs.promises.access(CHARACTER_GLB_PATH, fs.constants.R_OK);
      res.setHeader("Content-Type", "model/gltf-binary");
      res.setHeader("Cache-Control", "no-store");
      res.sendFile(CHARACTER_GLB_PATH);
    } catch {
      res.status(404).json({ error: "Bundled 002_character.glb not found in android/app/src/main/assets/." });
    }
  };

  app.get("/api/model/002_character.glb", serveBundledGlb);
  app.get("/api/model/character.glb", serveBundledGlb);

  interface PendingGlbUpload {
    tempPath: string;
    totalSize: number;
    totalChunks: number;
    receivedBytes: number;
    nextIndex: number;
    createdAt: number;
  }

  const pendingUploads = new Map<string, PendingGlbUpload>();
  const MAX_GLB_BYTES = 250 * 1024 * 1024; // 250 MB

  async function cleanupStaleUploads(maxAgeMs = 15 * 60 * 1000) {
    const cutoff = Date.now() - maxAgeMs;
    for (const [id, session] of pendingUploads.entries()) {
      if (session.createdAt < cutoff) {
        pendingUploads.delete(id);
        await fs.promises.unlink(session.tempPath).catch(() => {});
      }
    }
    try {
      const files = await fs.promises.readdir(MODELS_DIR);
      for (const name of files) {
        if (!name.startsWith(".upload_") || !name.endsWith(".part")) continue;
        const fullPath = path.join(MODELS_DIR, name);
        const stat = await fs.promises.stat(fullPath).catch(() => null);
        if (stat && stat.mtimeMs < cutoff) {
          await fs.promises.unlink(fullPath).catch(() => {});
        }
      }
    } catch {
      // models dir may not exist yet
    }
  }
  void cleanupStaleUploads(0);

  app.post("/api/model/upload/init", async (req, res) => {
    try {
      await cleanupStaleUploads();
      const totalSize = Number(req.body?.totalSize);
      const totalChunks = Number(req.body?.totalChunks);

      if (
        !Number.isFinite(totalSize) ||
        totalSize < 12 ||
        totalSize > MAX_GLB_BYTES ||
        !Number.isInteger(totalChunks) ||
        totalChunks < 1 ||
        totalChunks > 500
      ) {
        res.status(400).json({
          error: "Invalid upload size. Supported GLB size is up to 250 MB.",
        });
        return;
      }

      await fs.promises.mkdir(MODELS_DIR, { recursive: true });
      const uploadId = crypto.randomUUID();
      const tempPath = path.join(MODELS_DIR, `.upload_${uploadId}.part`);
      await fs.promises.writeFile(tempPath, Buffer.alloc(0));

      pendingUploads.set(uploadId, {
        tempPath,
        totalSize,
        totalChunks,
        receivedBytes: 0,
        nextIndex: 0,
        createdAt: Date.now(),
      });

      res.json({ ok: true, uploadId });
    } catch (err) {
      const message = err instanceof Error ? err.message : "Failed to initialize GLB upload.";
      res.status(500).json({ error: message });
    }
  });

  app.post(
    "/api/model/upload/chunk",
    express.raw({
      type: ["application/octet-stream", "model/gltf-binary"],
      limit: "10mb",
    }),
    async (req, res) => {
      const uploadId = typeof req.query.uploadId === "string" ? req.query.uploadId : "";
      const index = Number(req.query.index);
      const session = pendingUploads.get(uploadId);

      if (!session) {
        res.status(404).json({ error: "Upload session expired or not found." });
        return;
      }

      const body = req.body;
      if (!Buffer.isBuffer(body) || body.length === 0) {
        res.status(400).json({ error: "Empty chunk payload." });
        return;
      }

      if (!Number.isInteger(index) || index !== session.nextIndex) {
        res.status(409).json({
          error: `Unexpected chunk index ${index}; expected ${session.nextIndex}.`,
        });
        return;
      }

      try {
        if (index === 0) {
          if (body.length < 12) {
            throw new Error("Invalid GLB header.");
          }
          const magic = body.readUInt32LE(0);
          const version = body.readUInt32LE(4);
          if (magic !== 0x46546c67 || version !== 2) {
            pendingUploads.delete(uploadId);
            await fs.promises.unlink(session.tempPath).catch(() => {});
            res.status(400).json({
              error: "Invalid file format. Please upload a valid binary glTF 2.0 (.glb) file.",
            });
            return;
          }
        }

        if (session.receivedBytes + body.length > session.totalSize) {
          pendingUploads.delete(uploadId);
          await fs.promises.unlink(session.tempPath).catch(() => {});
          res.status(400).json({ error: "Uploaded bytes exceed declared file size." });
          return;
        }

        await fs.promises.appendFile(session.tempPath, body);
        session.receivedBytes += body.length;
        session.nextIndex += 1;

        res.json({
          ok: true,
          receivedBytes: session.receivedBytes,
          nextIndex: session.nextIndex,
        });
      } catch (err) {
        pendingUploads.delete(uploadId);
        await fs.promises.unlink(session.tempPath).catch(() => {});
        const message = err instanceof Error ? err.message : "Failed to write chunk.";
        res.status(500).json({ error: message });
      }
    }
  );

  app.post("/api/model/upload/complete", async (req, res) => {
    const uploadId = typeof req.body?.uploadId === "string" ? req.body.uploadId : "";
    const session = pendingUploads.get(uploadId);
    if (!session) {
      res.status(404).json({ error: "Upload session not found." });
      return;
    }

    try {
      if (
        session.nextIndex !== session.totalChunks ||
        session.receivedBytes !== session.totalSize
      ) {
        res.status(400).json({
          error: `Incomplete upload (${session.receivedBytes}/${session.totalSize} bytes).`,
        });
        return;
      }

      await fs.promises.rename(session.tempPath, CHARACTER_GLB_PATH);
      pendingUploads.delete(uploadId);
      const stat = await fs.promises.stat(CHARACTER_GLB_PATH);
      res.json({
        ok: true,
        sizeBytes: stat.size,
        updatedAt: stat.mtimeMs,
        assetPath: "android/app/src/main/assets/002_character.glb",
      });
    } catch (err) {
      pendingUploads.delete(uploadId);
      await fs.promises.unlink(session.tempPath).catch(() => {});
      const message = err instanceof Error ? err.message : "Failed to finalize GLB upload.";
      res.status(500).json({ error: message });
    }
  });

  app.post(
    "/api/model/upload",
    express.raw({
      type: ["model/gltf-binary", "application/octet-stream"],
      limit: "250mb",
    }),
    async (req, res) => {
      try {
        const body = req.body;
        if (!Buffer.isBuffer(body) || body.length < 12) {
          res.status(400).json({ error: "Empty or invalid GLB payload." });
          return;
        }
        // Validate binary glTF 2.0 header: magic "glTF" (0x46546C67) and version 2
        const magic = body.readUInt32LE(0);
        const version = body.readUInt32LE(4);
        if (magic !== 0x46546c67 || version !== 2) {
          res.status(400).json({
            error: "Invalid file format. Please upload a valid binary glTF 2.0 (.glb) file.",
          });
          return;
        }

        await fs.promises.mkdir(ASSETS_DIR, { recursive: true });
        const tempPath = `${CHARACTER_GLB_PATH}.tmp`;
        await fs.promises.writeFile(tempPath, body);
        await fs.promises.rename(tempPath, CHARACTER_GLB_PATH);

        const stat = await fs.promises.stat(CHARACTER_GLB_PATH);
        res.json({
          ok: true,
          sizeBytes: stat.size,
          updatedAt: stat.mtimeMs,
          assetPath: "android/app/src/main/assets/002_character.glb",
        });
      } catch (err) {
        const message = err instanceof Error ? err.message : "Failed to save GLB file.";
        res.status(500).json({ error: message });
      }
    }
  );

  // Preserve bundled 002_character.glb — never delete the permanent bundled asset via HTTP DELETE
  app.delete("/api/model/character.glb", (_req, res) => {
    res.json({ ok: true, preserved: true, fileName: "002_character.glb" });
  });

  // Preset voices endpoint for Settings screen
  app.get("/api/voices", async (_req, res) => {
    const curatedIds = ["Zephyr", "Kore", "Aoede", "Puck", "Charon", "Fenrir", "Leda", "Orus"];
    try {
      const client = requireLiveGeminiClient();
      const { voices = [] } = await client.voices.list({
        type: ["prebuilt"],
        language_code: ["en-US", "hi-IN"],
        page_size: 100,
      });
      const mapped = voices
        .filter((v): v is typeof v & { id: string } => typeof v.id === "string" && v.id.length > 0)
        .map((v) => ({
          id: v.id,
          displayName: (v.display_name || v.id).trim(),
          gender: v.gender || "neutral",
          languageCode: v.language_code || "en-US",
          description: v.description || "",
        }));
      const seen = new Set(mapped.map((v) => v.id.toLowerCase()));
      const curatedDefaults = [
        { id: "Zephyr", displayName: "Zephyr", gender: "female", languageCode: "en-US", description: "Bright & expressive" },
        { id: "Kore", displayName: "Kore", gender: "female", languageCode: "en-US", description: "Warm & gentle" },
        { id: "Aoede", displayName: "Aoede", gender: "female", languageCode: "en-US", description: "Melodic & calm" },
        { id: "Puck", displayName: "Puck", gender: "male", languageCode: "en-US", description: "Upbeat & playful" },
        { id: "Charon", displayName: "Charon", gender: "male", languageCode: "en-US", description: "Deep & steady" },
      ].filter((v) => !seen.has(v.id.toLowerCase()));

      const prioritized = [
        ...curatedDefaults,
        ...mapped.sort((a, b) => {
          const ai = curatedIds.findIndex((id) => id.toLowerCase() === a.id.toLowerCase());
          const bi = curatedIds.findIndex((id) => id.toLowerCase() === b.id.toLowerCase());
          if (ai !== -1 && bi !== -1) return ai - bi;
          if (ai !== -1) return -1;
          if (bi !== -1) return 1;
          return a.displayName.localeCompare(b.displayName);
        }),
      ];

      res.json({ voices: prioritized.slice(0, 48) });
    } catch (err) {
      const message = formatGeminiError(err, "voices");
      res.status(200).json({
        fallback: true,
        error: message,
        voices: [
          { id: "Zephyr", displayName: "Zephyr", gender: "female", languageCode: "en-US", description: "Bright & expressive" },
          { id: "Kore", displayName: "Kore", gender: "female", languageCode: "en-US", description: "Warm & gentle" },
          { id: "Aoede", displayName: "Aoede", gender: "female", languageCode: "en-US", description: "Melodic & calm" },
          { id: "Puck", displayName: "Puck", gender: "male", languageCode: "en-US", description: "Upbeat & playful" },
          { id: "Charon", displayName: "Charon", gender: "male", languageCode: "en-US", description: "Deep & steady" },
        ],
      });
    }
  });

  // Streaming SSE Text Chat endpoint using Gemini Interactions API
  app.post("/api/chat/stream", async (req, res) => {
    const sessionId = sanitizeSessionId(req.body?.sessionId);
    const rawMessage = typeof req.body?.message === "string" ? req.body.message.trim() : "";
    const customPersona = typeof req.body?.persona === "string" ? req.body.persona : undefined;
    const screenFrameBase64 =
      typeof req.body?.screenFrameBase64 === "string" &&
      req.body.screenFrameBase64.length > 0 &&
      req.body.screenFrameBase64.length <= MAX_FRAME_BASE64_CHARS
        ? req.body.screenFrameBase64
        : undefined;

    if (!rawMessage || rawMessage.length > MAX_MESSAGE_CHARS) {
      res.status(400).json({ error: "Message must be between 1 and 8000 characters." });
      return;
    }

    res.setHeader("Content-Type", "text/event-stream");
    res.setHeader("Cache-Control", "no-cache");
    res.setHeader("Connection", "keep-alive");
    res.flushHeaders?.();
    res.write(": connected\n\n");

    let clientClosed = false;
    res.on("close", () => {
      if (!res.writableEnded) {
        clientClosed = true;
      }
    });

    const writeEvent = (payload: Record<string, unknown>) => {
      if (!clientClosed && !res.writableEnded) {
        res.write(`data: ${JSON.stringify(payload)}\n\n`);
      }
    };

    try {
      const client = requireGeminiClient();
      const history = getSessionHistory(sessionId);
      const systemInstruction =
        buildBasePersona(customPersona, true) + buildContextSummary(history);

      const multimodalInput = screenFrameBase64
        ? [
            {
              type: "image" as const,
              mime_type: "image/jpeg",
              data: screenFrameBase64,
            },
            {
              type: "text" as const,
              text: rawMessage,
            },
          ]
        : rawMessage;

      const stream = await client.interactions.create({
        model: "gemini-3.5-flash-lite",
        input: multimodalInput,
        system_instruction: systemInstruction,
        generation_config: { thinking_level: "minimal" },
        stream: true,
        store: false,
      });

      let fullReply = "";
      let prefixBuffer = "";
      let prefixResolved = false;
      let taggedExpression: CompanionExpression | null = null;
      let lastExpression: CompanionExpression = "neutral";

      const emitCleanText = (chunk: string) => {
        if (!chunk) return;
        fullReply += chunk;
        writeEvent({ type: "delta", text: chunk });
        if (!taggedExpression) {
          const inferred = inferExpressionFromText(fullReply);
          if (inferred !== lastExpression) {
            lastExpression = inferred;
            writeEvent({
              type: "expression",
              expression: inferred,
              mood: inferMoodFromResponse(inferred, fullReply),
            });
          }
        }
      };

      for await (const event of stream) {
        if (clientClosed) break;
        if (
          event.event_type === "step.delta" &&
          event.delta?.type === "text" &&
          event.delta.text
        ) {
          if (!prefixResolved) {
            prefixBuffer += event.delta.text;
            const trimmedStart = prefixBuffer.trimStart();
            if (trimmedStart.length === 0) continue;

            if (trimmedStart.startsWith("[")) {
              const closeIdx = trimmedStart.indexOf("]");
              if (closeIdx !== -1) {
                const tag = trimmedStart.slice(0, closeIdx + 1);
                const match = /^\[EXPR:([a-zA-Z]+)\]$/.exec(tag);
                if (match) {
                  taggedExpression = normalizeExpression(match[1]);
                  if (taggedExpression) {
                    lastExpression = taggedExpression;
                    writeEvent({
                      type: "expression",
                      expression: taggedExpression,
                      mood: inferMoodFromResponse(taggedExpression, trimmedStart),
                    });
                  }
                  const rest = trimmedStart.slice(closeIdx + 1).replace(/^\s+/, "");
                  prefixResolved = true;
                  emitCleanText(rest);
                } else {
                  prefixResolved = true;
                  emitCleanText(prefixBuffer);
                }
                prefixBuffer = "";
              } else if (trimmedStart.length > 24) {
                prefixResolved = true;
                emitCleanText(prefixBuffer);
                prefixBuffer = "";
              }
            } else {
              prefixResolved = true;
              emitCleanText(prefixBuffer);
              prefixBuffer = "";
            }
          } else {
            emitCleanText(event.delta.text);
          }
        }
      }

      if (clientClosed) {
        if (!res.writableEnded) res.end();
        return;
      }

      if (!prefixResolved && prefixBuffer) {
        emitCleanText(prefixBuffer);
      }

      if (!fullReply.trim()) {
        writeEvent({
          type: "error",
          message: "Gemini returned an empty response. Please try again.",
        });
        res.end();
        return;
      }

      const finalExpression = taggedExpression || inferExpressionFromText(fullReply);
      const finalMood = inferMoodFromResponse(finalExpression, fullReply);
      appendTurn(sessionId, "user", rawMessage, "text");
      appendTurn(sessionId, "assistant", fullReply, "text");

      writeEvent({
        type: "done",
        fullText: fullReply,
        expression: finalExpression,
        mood: finalMood,
      });
      res.end();
    } catch (err) {
      const message = formatGeminiError(err, "chat");
      writeEvent({ type: "error", message });
      if (!res.writableEnded) res.end();
    }
  });

  app.get("/api/chat/history", (req, res) => {
    const sessionId = sanitizeSessionId(req.query.sessionId);
    res.json({ sessionId, turns: getSessionHistory(sessionId) });
  });

  app.post("/api/chat/clear", (req, res) => {
    const sessionId = sanitizeSessionId(req.body?.sessionId);
    sessionStore.set(sessionId, []);
    res.json({ ok: true, sessionId });
  });

  // Vite dev middleware or static bundle serving
  if (process.env.NODE_ENV !== "production") {
    const { createServer: createViteServer } = await import("vite");
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: "spa",
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.resolve(__dirname, "dist");
    app.use(express.static(distDir));
    app.get("*", (_req, res) => {
      res.sendFile(path.join(distDir, "index.html"));
    });
  }

  const server = http.createServer(app);
  const wss = new WebSocketServer({ noServer: true });

  server.on("upgrade", (request, socket, head) => {
    const url = new URL(request.url || "/", `http://${request.headers.host || "localhost"}`);
    if (url.pathname === "/ws/live") {
      wss.handleUpgrade(request, socket, head, (ws) => {
        wss.emit("connection", ws, request, url);
      });
    } else {
      socket.destroy();
    }
  });

  wss.on("connection", async (clientWs: WebSocket, _req: http.IncomingMessage, url: URL) => {
    const sessionId = sanitizeSessionId(url.searchParams.get("sessionId"));
    const voiceName = (url.searchParams.get("voice") || "Zephyr")
      .replace(/[^a-zA-Z0-9_-]/g, "")
      .slice(0, 48) || "Zephyr";
    const customPersona = url.searchParams.get("persona") || undefined;

    let session: Awaited<ReturnType<GoogleGenAI["live"]["connect"]>> | null = null;
    let lastFrameAt = 0;
    let isClosed = false;
    const pendingClientMessages: string[] = [];

    const safeSend = (payload: Record<string, unknown>) => {
      if (clientWs.readyState === WebSocket.OPEN) {
        clientWs.send(JSON.stringify(payload));
      }
    };

    const handleClientMessage = (rawStr: string) => {
      if (!session) {
        if (pendingClientMessages.length < 32) {
          pendingClientMessages.push(rawStr);
        }
        return;
      }
      try {
        const msg = JSON.parse(rawStr);
        if (msg.type === "audio" && typeof msg.data === "string") {
          session.sendRealtimeInput({
            audio: { data: msg.data, mimeType: "audio/pcm;rate=16000" },
          });
        } else if (
          msg.type === "screen_frame" &&
          typeof msg.data === "string" &&
          msg.data.length <= MAX_FRAME_BASE64_CHARS
        ) {
          const now = Date.now();
          // Enforce <= 1 FPS screen frame rate to protect Gemini Live bandwidth
          if (now - lastFrameAt >= 900) {
            lastFrameAt = now;
            session.sendRealtimeInput({
              video: { data: msg.data, mimeType: "image/jpeg" },
            });
          }
        } else if (msg.type === "text" && typeof msg.text === "string") {
          const clean = msg.text.trim().slice(0, MAX_MESSAGE_CHARS);
          if (clean) {
            appendTurn(sessionId, "user", clean, "voice");
            session.sendClientContent({
              turns: [{ role: "user", parts: [{ text: clean }] }],
              turnComplete: true,
            });
          }
        } else if (msg.type === "update_persona" && typeof msg.persona === "string") {
          session.sendContextUpdate({
            systemInstruction: buildBasePersona(msg.persona),
          });
        }
      } catch {
        safeSend({ type: "error", message: "Invalid realtime payload." });
      }
    };

    clientWs.on("message", (rawData) => {
      handleClientMessage(rawData.toString());
    });

    clientWs.on("close", () => {
      isClosed = true;
      pendingClientMessages.length = 0;
      try {
        session?.close();
      } catch {
        // ignore close errors
      }
      session = null;
    });

    try {
      const client = requireLiveGeminiClient();
      const history = getSessionHistory(sessionId);
      const systemInstruction =
        buildBasePersona(customPersona) + buildContextSummary(history);

      const connectedSession = await client.live.connect({
        model: "gemini-4-live",
        config: {
          responseModalities: [Modality.AUDIO],
          inputAudioTranscription: {},
          outputAudioTranscription: {},
          speechConfig: {
            voiceConfig: {
              prebuiltVoiceConfig: { voiceName },
            },
          },
          systemInstruction,
        },
        callbacks: {
          onmessage: (message: LiveServerMessage) => {
            const content = message.serverContent;
            if (content?.inputTranscription?.text) {
              const text = content.inputTranscription.text;
              appendTurn(sessionId, "user", text, "voice");
              safeSend({ type: "input_transcript", text });
            }
            if (content?.outputTranscription?.text) {
              const text = content.outputTranscription.text;
              appendTurn(sessionId, "assistant", text, "voice");
              const historyNow = getSessionHistory(sessionId);
              const fullTurnText = historyNow[historyNow.length - 1]?.text || text;
              const expr = inferExpressionFromText(fullTurnText);
              safeSend({
                type: "output_transcript",
                text,
                expression: expr,
                mood: inferMoodFromResponse(expr, fullTurnText),
              });
            }
            for (const part of content?.modelTurn?.parts ?? []) {
              if (part.inlineData?.data) {
                const audioBase64 = part.inlineData.data;
                safeSend({
                  type: "audio",
                  data: audioBase64,
                  rms: computePcm16Rms(audioBase64),
                });
              }
            }
            if (content?.interrupted) {
              safeSend({ type: "interrupted" });
            }
            if (content?.turnComplete) {
              safeSend({ type: "turn_complete" });
            }
          },
          onerror: (event) => {
            safeSend({
              type: "error",
              message: event?.message || "Gemini Live connection error.",
            });
          },
          onclose: () => {
            safeSend({ type: "closed" });
          },
        },
      });

      if (isClosed) {
        try {
          connectedSession.close();
        } catch {
          // ignore
        }
        return;
      }

      session = connectedSession;
      safeSend({ type: "ready", voice: voiceName, sessionId });
      while (pendingClientMessages.length > 0) {
        const queued = pendingClientMessages.shift();
        if (queued) handleClientMessage(queued);
      }
    } catch (err) {
      const message = formatGeminiError(err, "live");
      safeSend({ type: "error", message });
      clientWs.close();
      return;
    }
  });

  server.listen(PORT, "0.0.0.0", () => {
    console.log(`002 companion backend listening on http://0.0.0.0:${PORT}`);
  });
}

startServer().catch((err) => {
  console.error("Failed to start 002 server:", err);
  process.exit(1);
});
