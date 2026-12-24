import { useCallback, useEffect, useRef, useState } from "react";
import {
  AlertCircle,
  CheckCircle2,
  MonitorOff,
  Settings,
  Upload,
  X,
} from "lucide-react";
import { ChatOverlay } from "./components/ChatOverlay";
import { CompanionDock } from "./components/CompanionDock";
import { ScreenShareModal } from "./components/ScreenShareModal";
import { SettingsModal } from "./components/SettingsModal";
import {
  GlbStageEngine,
  type BackdropTheme,
  type CameraPreset,
  type ConversationMood,
  type ExpressionPreset,
  type ModelStats,
  type ShadingMode,
} from "./lib/glbStageEngine";
import { ScreenShareClient } from "./lib/screenShareClient";
import { VoiceCallClient, type CallState } from "./lib/voiceCallClient";
import type {
  ChatTurn,
  HealthState,
  ServerModelStatus,
  VoiceOption,
} from "./types/companion";

interface NoticeBanner {
  kind: "success" | "error";
  text: string;
}

const DEFAULT_VOICES: VoiceOption[] = [
  { id: "Zephyr", displayName: "Zephyr", gender: "female", languageCode: "en-US", description: "Bright & expressive" },
  { id: "Kore", displayName: "Kore", gender: "female", languageCode: "en-US", description: "Warm & gentle" },
  { id: "Aoede", displayName: "Aoede", gender: "female", languageCode: "en-US", description: "Melodic & calm" },
  { id: "Puck", displayName: "Puck", gender: "male", languageCode: "en-US", description: "Upbeat & playful" },
];

const SESSION_ID = "zero02-companion";

export default function App() {
  const canvasMountRef = useRef<HTMLDivElement>(null);
  const engineRef = useRef<GlbStageEngine | null>(null);
  const voiceClientRef = useRef<VoiceCallClient | null>(null);
  const screenClientRef = useRef<ScreenShareClient | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const dragDepthRef = useRef(0);
  const textLipTimeoutRef = useRef<number>(0);
  const exprResetTimeoutRef = useRef<number>(0);

  const [stats, setStats] = useState<ModelStats | null>(null);
  const [serverModel, setServerModel] = useState<ServerModelStatus | null>(null);
  const [health, setHealth] = useState<HealthState | null>(null);
  const [voices, setVoices] = useState<VoiceOption[]>(DEFAULT_VOICES);
  const [contextLost, setContextLost] = useState(false);

  const [chatOpen, setChatOpen] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [screenConsentOpen, setScreenConsentOpen] = useState(false);
  const [faceCameraMode, setFaceCameraMode] = useState(false);

  const [isDraggingFile, setIsDraggingFile] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [uploadPercent, setUploadPercent] = useState<number | null>(null);
  const [uploadStatusText, setUploadStatusText] = useState<string | null>(null);
  const [notice, setNotice] = useState<NoticeBanner | null>(null);

  const [backdrop, setBackdrop] = useState<BackdropTheme>("obsidian");
  const [shadingMode, setShadingMode] = useState<ShadingMode>("pbr");
  const [exposure, setExposure] = useState(1.1);
  const [showGrid, setShowGrid] = useState(true);
  const [autoRotate, setAutoRotate] = useState(false);
  const [showBounds, setShowBounds] = useState(false);
  const [showSkeleton, setShowSkeleton] = useState(false);

  const [selectedVoice, setSelectedVoice] = useState(() => {
    try {
      return localStorage.getItem("zero02_voice") || "Zephyr";
    } catch {
      return "Zephyr";
    }
  });

  const [persona, setPersona] = useState(() => {
    try {
      return localStorage.getItem("zero02_persona") || "";
    } catch {
      return "";
    }
  });

  const [isAnimPlaying, setIsAnimPlaying] = useState(true);
  const [activeClipIndex, setActiveClipIndex] = useState(0);
  const [expression, setExpression] = useState<ExpressionPreset>("neutral");
  const [mood, setMood] = useState<ConversationMood>("normal");

  const [callState, setCallState] = useState<CallState>("idle");
  const callStateRef = useRef<CallState>("idle");
  const [muted, setMuted] = useState(false);
  const [micLevel, setMicLevel] = useState(0);
  const [liveCaption, setLiveCaption] = useState("");

  const [screenSharingActive, setScreenSharingActive] = useState(false);

  const [messages, setMessages] = useState<ChatTurn[]>([]);
  const [chatStreaming, setChatStreaming] = useState(false);
  const [chatError, setChatError] = useState<string | null>(null);

  const refreshServerState = useCallback(async () => {
    try {
      const [healthRes, modelRes, voicesRes, historyRes] = await Promise.all([
        fetch("/api/health"),
        fetch("/api/model/status"),
        fetch("/api/voices"),
        fetch(`/api/chat/history?sessionId=${encodeURIComponent(SESSION_ID)}`),
      ]);
      if (healthRes.ok) {
        setHealth((await healthRes.json()) as HealthState);
      }
      if (voicesRes.ok) {
        const vData = (await voicesRes.json()) as { voices?: VoiceOption[] };
        if (vData.voices && vData.voices.length > 0) {
          setVoices(vData.voices);
        }
      }
      if (historyRes.ok) {
        const hData = (await historyRes.json()) as {
          turns?: Array<{
            role: "user" | "assistant";
            text: string;
            source: "text" | "voice";
            timestamp: number;
          }>;
        };
        if (hData.turns) {
          setMessages(
            hData.turns.map((t, i) => ({
              id: `srv-${t.timestamp}-${i}`,
              role: t.role,
              text: t.text,
              source: t.source,
              timestamp: t.timestamp,
            }))
          );
        }
      }
      if (modelRes.ok) {
        const m = (await modelRes.json()) as ServerModelStatus;
        setServerModel(m);
        return m;
      }
    } catch {
      // Ignore transient boot poll errors
    }
    return null;
  }, []);

  const fetchBundledGlbBuffer = useCallback(
    async (url: string, totalSize: number | null): Promise<ArrayBuffer> => {
      const CHUNK_BYTES = 10 * 1024 * 1024;
      if (totalSize && totalSize > 20 * 1024 * 1024) {
        const merged = new Uint8Array(totalSize);
        let offset = 0;
        let usedChunked = false;
        while (offset < totalSize) {
          const end = Math.min(totalSize - 1, offset + CHUNK_BYTES - 1);
          const chunkRes = await fetch(url, {
            headers: { Range: `bytes=${offset}-${end}` },
          });
          if (chunkRes.status === 206) {
            usedChunked = true;
            const part = new Uint8Array(await chunkRes.arrayBuffer());
            merged.set(part, offset);
            offset += part.byteLength;
            if (part.byteLength === 0) break;
          } else if (chunkRes.ok && !usedChunked) {
            return await chunkRes.arrayBuffer();
          } else {
            throw new Error(`Model download failed (HTTP ${chunkRes.status})`);
          }
        }
        return merged.buffer;
      }
      const res = await fetch(url);
      if (!res.ok) throw new Error(`Model download failed (HTTP ${res.status})`);
      return await res.arrayBuffer();
    },
    []
  );

  // Initialize 3D Stage Engine, Voice Call Client & Screen Share Client
  useEffect(() => {
    const mount = canvasMountRef.current;
    if (!mount) return;

    const engine = new GlbStageEngine(mount, {
      onStatsChange: (nextStats) => {
        setStats(nextStats);
        setActiveClipIndex(0);
      },
      onContextLost: (lost) => {
        setContextLost(lost);
      },
    });
    engineRef.current = engine;

    const voiceClient = new VoiceCallClient({
      onStateChange: (nextState) => {
        callStateRef.current = nextState;
        setCallState(nextState);
        if (nextState === "idle") {
          engineRef.current?.setSpeakingState(false, 0);
        }
        if (nextState === "listening" || nextState === "idle") {
          window.clearTimeout(exprResetTimeoutRef.current);
          exprResetTimeoutRef.current = window.setTimeout(() => {
            setExpression("neutral");
            engineRef.current?.setExpression("neutral");
            if (nextState === "idle") {
              setMood("normal");
              engineRef.current?.setConversationMood("normal");
            }
          }, 4800);
        }
      },
      onLipLevel: (speaking, rms) => {
        engineRef.current?.setSpeakingState(speaking, rms);
      },
      onMicLevel: (rms) => {
        setMicLevel(rms);
      },
      onExpression: (expr) => {
        window.clearTimeout(exprResetTimeoutRef.current);
        setExpression(expr);
        engineRef.current?.setExpression(expr);
      },
      onMood: (nextMood) => {
        setMood(nextMood);
        engineRef.current?.setConversationMood(nextMood);
      },
      onTranscript: (role, text) => {
        const trimmed = text.trim();
        if (!trimmed) return;
        setLiveCaption(role === "assistant" ? trimmed : `You: ${trimmed}`);
        setMessages((prev) => {
          const last = prev[prev.length - 1];
          if (last && last.role === role && last.source === "voice") {
            const updated = [...prev];
            updated[updated.length - 1] = {
              ...last,
              text: `${last.text} ${trimmed}`.trim(),
              timestamp: Date.now(),
            };
            return updated;
          }
          return [
            ...prev,
            {
              id: `v-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
              role,
              text: trimmed,
              source: "voice",
              timestamp: Date.now(),
            },
          ];
        });
      },
      onError: (msg) => {
        setNotice({ kind: "error", text: msg });
      },
      onClosed: () => {
        setCallState("idle");
        setLiveCaption("");
        engineRef.current?.setSpeakingState(false, 0);
      },
    });
    voiceClientRef.current = voiceClient;

    const screenClient = new ScreenShareClient({
      onFrame: (base64Jpeg) => {
        voiceClientRef.current?.sendScreenFrame(base64Jpeg);
      },
      onStop: () => {
        setScreenSharingActive(false);
        setNotice({ kind: "success", text: "Screen sharing stopped." });
      },
      onError: (msg) => {
        setScreenSharingActive(false);
        setNotice({ kind: "error", text: msg });
      },
    });
    screenClientRef.current = screenClient;

    refreshServerState().then(async (status) => {
      if (status?.exists && engineRef.current) {
        try {
          const url = `/api/model/002_character.glb?t=${status.updatedAt || Date.now()}`;
          const buf = await fetchBundledGlbBuffer(url, status.sizeBytes);
          await engineRef.current.loadGlbBuffer(buf, status.fileName || "002_character.glb");
        } catch (err) {
          setNotice({
            kind: "error",
            text:
              err instanceof Error
                ? err.message
                : "Found 002_character.glb on disk but could not parse it.",
          });
        }
      }
    });

    return () => {
      window.clearTimeout(textLipTimeoutRef.current);
      window.clearTimeout(exprResetTimeoutRef.current);
      voiceClient.disconnect();
      screenClient.stop(true);
      engine.dispose();
      engineRef.current = null;
    };
  }, [fetchBundledGlbBuffer, refreshServerState]);

  // Keep camera framed waist-up in Chat background mode & restore Stage framing on exit
  useEffect(() => {
    const engine = engineRef.current;
    if (!engine) return;
    engine.setChatStageMode(chatOpen);
    if (!chatOpen) {
      engine.setAutoFocus(faceCameraMode);
      engine.setCameraPreset(faceCameraMode ? "portrait" : "hero", false);
    }
  }, [chatOpen, faceCameraMode]);

  const parseJsonSafe = async <T,>(res: Response): Promise<T> => {
    const text = await res.text();
    try {
      return JSON.parse(text) as T;
    } catch {
      throw new Error(
        `Server returned ${res.status}: ${text.slice(0, 120) || "Unexpected response"}`
      );
    }
  };

  const handleGlbFile = useCallback(
    async (file: File) => {
      const lower = file.name.toLowerCase();
      if (!lower.endsWith(".glb") && !lower.endsWith(".gltf")) {
        setNotice({
          kind: "error",
          text: `"${file.name}" is not a .glb or .gltf file. Please select a 3D GLB model.`,
        });
        return;
      }

      if (!engineRef.current) return;
      setUploading(true);
      setUploadPercent(0);
      setUploadStatusText(`Preparing "${file.name}"...`);
      setNotice(null);

      const blobUrl = URL.createObjectURL(file);
      let previewError: string | null = null;
      try {
        if (lower.endsWith(".glb")) {
          const CHUNK_SIZE = 2 * 1024 * 1024;
          const totalSize = file.size;
          const totalChunks = Math.max(1, Math.ceil(totalSize / CHUNK_SIZE));
          const totalMb = (totalSize / (1024 * 1024)).toFixed(1);

          setUploadStatusText(`Starting upload (${totalMb} MB)...`);
          const initRes = await fetch("/api/model/upload/init", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              totalSize,
              totalChunks,
              fileName: file.name,
            }),
          });
          const initData = await parseJsonSafe<{
            ok?: boolean;
            uploadId?: string;
            error?: string;
          }>(initRes);
          if (!initRes.ok || !initData.ok || !initData.uploadId) {
            throw new Error(initData.error || "Failed to initialize GLB upload.");
          }

          const uploadId = initData.uploadId;
          for (let index = 0; index < totalChunks; index++) {
            const start = index * CHUNK_SIZE;
            const end = Math.min(totalSize, start + CHUNK_SIZE);
            const chunkBuf = await file.slice(start, end).arrayBuffer();

            let lastErr: Error | null = null;
            let sentOk = false;
            for (let attempt = 1; attempt <= 3; attempt++) {
              try {
                const chunkRes = await fetch(
                  `/api/model/upload/chunk?uploadId=${encodeURIComponent(uploadId)}&index=${index}`,
                  {
                    method: "POST",
                    headers: { "Content-Type": "application/octet-stream" },
                    body: chunkBuf,
                  }
                );
                const chunkData = await parseJsonSafe<{ ok?: boolean; error?: string }>(
                  chunkRes
                );
                if (chunkRes.ok && chunkData.ok) {
                  sentOk = true;
                  break;
                }
                lastErr = new Error(
                  chunkData.error || `Chunk ${index + 1}/${totalChunks} failed (HTTP ${chunkRes.status}).`
                );
                if (chunkRes.status >= 400 && chunkRes.status < 500 && chunkRes.status !== 408 && chunkRes.status !== 429) {
                  break;
                }
              } catch (e) {
                lastErr = e instanceof Error ? e : new Error("Network error during upload.");
              }
              if (attempt < 3) {
                setUploadStatusText(
                  `Retrying part ${index + 1}/${totalChunks} (attempt ${attempt + 1}/3)...`
                );
                await new Promise((r) => setTimeout(r, 600 * attempt));
              }
            }
            if (!sentOk) {
              throw lastErr || new Error(`Chunk ${index + 1}/${totalChunks} failed.`);
            }

            const pct = Math.round((end / totalSize) * 100);
            const sentMb = (end / (1024 * 1024)).toFixed(1);
            setUploadPercent(pct);
            setUploadStatusText(`Uploading: ${sentMb} / ${totalMb} MB (${pct}%)`);
          }

          setUploadStatusText("Finalizing 002_character.glb...");
          const completeRes = await fetch("/api/model/upload/complete", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ uploadId }),
          });
          const completeData = await parseJsonSafe<{ ok?: boolean; error?: string }>(
            completeRes
          );
          if (!completeRes.ok || !completeData.ok) {
            throw new Error(completeData.error || "Failed to finalize GLB upload.");
          }

          await refreshServerState();
          setUploadStatusText(`Saved! Loading 3D preview of "${file.name}"...`);
          try {
            await engineRef.current.loadGlbFromUrl(blobUrl, file.name);
          } catch (err) {
            previewError =
              err instanceof Error ? err.message : "3D preview skipped on this device.";
          }

          setNotice({
            kind: "success",
            text: previewError
              ? `Saved "${file.name}" (${totalMb} MB) to Android assets/002_character.glb. (${previewError})`
              : `Loaded "${file.name}" (${totalMb} MB) and synced to Android assets/002_character.glb`,
          });
        } else {
          await engineRef.current.loadGlbFromUrl(blobUrl, file.name);
          setNotice({
            kind: "success",
            text: `Previewing "${file.name}" locally. Use binary .glb for Android.`,
          });
        }
      } catch (err) {
        setNotice({
          kind: "error",
          text:
            err instanceof Error
              ? err.message
              : "Could not read or upload the selected GLB file.",
        });
      } finally {
        URL.revokeObjectURL(blobUrl);
        setUploading(false);
        setUploadPercent(null);
        setUploadStatusText(null);
      }
    },
    [refreshServerState]
  );

  const handleFileInputChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (file) void handleGlbFile(file);
    e.target.value = "";
  };

  const handleDragEnter = (e: React.DragEvent) => {
    e.preventDefault();
    e.stopPropagation();
    dragDepthRef.current += 1;
    if (e.dataTransfer.types.includes("Files")) setIsDraggingFile(true);
  };

  const handleDragOver = (e: React.DragEvent) => {
    e.preventDefault();
    e.stopPropagation();
  };

  const handleDragLeave = (e: React.DragEvent) => {
    e.preventDefault();
    e.stopPropagation();
    dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
    if (dragDepthRef.current === 0) setIsDraggingFile(false);
  };

  const handleDrop = (e: React.DragEvent) => {
    e.preventDefault();
    e.stopPropagation();
    dragDepthRef.current = 0;
    setIsDraggingFile(false);
    const file = e.dataTransfer.files?.[0];
    if (file) void handleGlbFile(file);
  };

  const mapExpressionToMood = (expr: ExpressionPreset): ConversationMood => {
    switch (expr) {
      case "happy":
        return "happy";
      case "excited":
        return "excited";
      case "shy":
        return "romantic";
      case "sad":
        return "sad";
      case "surprised":
        return "surprised";
      case "angry":
        return "angry";
      case "confused":
        return "calm";
      default:
        return "normal";
    }
  };

  const handleSelectExpression = (
    expr: ExpressionPreset,
    autoSettle = false,
    explicitMood?: ConversationMood
  ) => {
    window.clearTimeout(exprResetTimeoutRef.current);
    setExpression(expr);
    engineRef.current?.setExpression(expr);
    const resolvedMood = explicitMood ?? mapExpressionToMood(expr);
    setMood(resolvedMood);
    engineRef.current?.setConversationMood(resolvedMood);

    if (autoSettle && expr !== "neutral") {
      exprResetTimeoutRef.current = window.setTimeout(() => {
        if (callStateRef.current !== "speaking") {
          setExpression("neutral");
          engineRef.current?.setExpression("neutral");
        }
      }, 5200);
    }
  };

  const handleToggleVoiceCall = async () => {
    const vc = voiceClientRef.current;
    if (!vc) return;

    if (callState !== "idle") {
      vc.disconnect();
      setMuted(false);
      setLiveCaption("");
      engineRef.current?.setSpeakingState(false, 0);
      return;
    }

    setNotice(null);
    setMuted(false);
    setLiveCaption("");
    try {
      await vc.connect({
        sessionId: SESSION_ID,
        voice: selectedVoice,
        persona,
      });
    } catch (err) {
      setNotice({
        kind: "error",
        text: err instanceof Error ? err.message : "Could not start voice call.",
      });
    }
  };

  const handleToggleMute = () => {
    const next = !muted;
    setMuted(next);
    voiceClientRef.current?.setMuted(next);
  };

  const handleToggleScreenShare = () => {
    if (screenSharingActive) {
      screenClientRef.current?.stop(false);
      setScreenSharingActive(false);
      return;
    }
    setScreenConsentOpen(true);
  };

  const handleConfirmScreenShare = async () => {
    setScreenConsentOpen(false);
    try {
      await screenClientRef.current?.start();
      setScreenSharingActive(true);
      setNotice({
        kind: "success",
        text: "Screen sharing active. 002 can now see what is on your screen.",
      });
    } catch (err) {
      setScreenSharingActive(false);
      setNotice({
        kind: "error",
        text: err instanceof Error ? err.message : "Unable to start screen sharing.",
      });
    }
  };

  const handleSendChatMessage = async (trimmed: string) => {
    if (!trimmed.trim() || chatStreaming) return;
    setChatError(null);
    const now = Date.now();
    const userMsg: ChatTurn = {
      id: `u-${now}`,
      role: "user",
      text: trimmed,
      source: "text",
      timestamp: now,
    };
    const assistantId = `a-${now}`;
    setMessages((prev) => [
      ...prev,
      userMsg,
      { id: assistantId, role: "assistant", text: "", source: "text", timestamp: now },
    ]);
    setChatStreaming(true);

    const controller = new AbortController();
    const timeoutId = window.setTimeout(() => controller.abort(), 30000);

    try {
      const latestFrame = screenSharingActive
        ? screenClientRef.current?.getLatestFrame() || undefined
        : undefined;

      const res = await fetch("/api/chat/stream", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        signal: controller.signal,
        body: JSON.stringify({
          sessionId: SESSION_ID,
          message: trimmed,
          persona: persona.trim() || undefined,
          screenFrameBase64: latestFrame,
        }),
      });
      if (!res.ok || !res.body) {
        throw new Error(`Chat request failed (${res.status})`);
      }

      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      let receivedAnyEvent = false;

      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const parts = buffer.split("\n\n");
        buffer = parts.pop() || "";

        for (const chunk of parts) {
          const line = chunk.trim();
          if (!line.startsWith("data:")) continue;
          const jsonStr = line.slice(5).trim();
          if (!jsonStr) continue;
          const payload = JSON.parse(jsonStr) as {
            type: string;
            text?: string;
            expression?: ExpressionPreset;
            mood?: ConversationMood;
            message?: string;
          };

          if (payload.type === "delta" && payload.text) {
            receivedAnyEvent = true;
            setMessages((prev) =>
              prev.map((m) =>
                m.id === assistantId ? { ...m, text: m.text + payload.text } : m
              )
            );
            // Pulse lip-sync gently while text reply streams (unless real voice call is already driving audio RMS)
            if (callStateRef.current !== "speaking") {
              engineRef.current?.setSpeakingState(true, 0.52);
              window.clearTimeout(textLipTimeoutRef.current);
              textLipTimeoutRef.current = window.setTimeout(() => {
                if (callStateRef.current !== "speaking") {
                  engineRef.current?.setSpeakingState(false, 0);
                }
              }, 350);
            }
          } else if (payload.type === "expression" && payload.expression) {
            handleSelectExpression(payload.expression, false, payload.mood);
          } else if (payload.type === "done") {
            receivedAnyEvent = true;
            if (payload.expression) {
              handleSelectExpression(payload.expression, true, payload.mood);
            } else {
              handleSelectExpression("neutral", false, payload.mood);
            }
            window.clearTimeout(textLipTimeoutRef.current);
            if (callStateRef.current !== "speaking") {
              engineRef.current?.setSpeakingState(false, 0);
            }
          } else if (payload.type === "error") {
            receivedAnyEvent = true;
            setChatError(payload.message || "Unable to reach 002 chat service.");
            setMessages((prev) => prev.filter((m) => !(m.id === assistantId && !m.text)));
          }
        }
      }

      if (!receivedAnyEvent) {
        setChatError("002 did not receive a reply in time. Please try again.");
        setMessages((prev) => prev.filter((m) => !(m.id === assistantId && !m.text)));
      }
    } catch (err) {
      const msg =
        err instanceof DOMException && err.name === "AbortError"
          ? "Response timed out. Please try again."
          : err instanceof Error
          ? err.message
          : "Failed to send message.";
      setChatError(msg);
      setMessages((prev) => prev.filter((m) => !(m.id === assistantId && !m.text)));
    } finally {
      window.clearTimeout(timeoutId);
      setChatStreaming(false);
    }
  };

  const handleClearHistory = async () => {
    setMessages([]);
    setChatError(null);
    await fetch("/api/chat/clear", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ sessionId: SESSION_ID }),
    }).catch(() => {});
  };

  const handleResetDefault = async () => {
    try {
      const status = await refreshServerState();
      if (status?.exists && engineRef.current) {
        const url = `/api/model/002_character.glb?t=${status.updatedAt || Date.now()}`;
        const buf = await fetchBundledGlbBuffer(url, status.sizeBytes);
        await engineRef.current.loadGlbBuffer(buf, status.fileName || "002_character.glb");
        setNotice({
          kind: "success",
          text: "Restored bundled 002_character.glb.",
        });
        return;
      }
    } catch {
      // ignore
    }
    engineRef.current?.loadProceduralDefault();
    setNotice(null);
  };

  const handleSnapshot = () => {
    if (!engineRef.current) return;
    const dataUrl = engineRef.current.captureSnapshot();
    const a = document.createElement("a");
    a.href = dataUrl;
    a.download = `${(stats?.fileName || "002-stage").replace(/\.[^.]+$/, "")}.png`;
    a.click();
  };

  const handleSelectVoice = (voiceId: string) => {
    setSelectedVoice(voiceId);
    try {
      localStorage.setItem("zero02_voice", voiceId);
    } catch {
      // ignore
    }
  };

  const handlePersonaChange = (val: string) => {
    setPersona(val);
    try {
      localStorage.setItem("zero02_persona", val);
    } catch {
      // ignore
    }
    voiceClientRef.current?.updatePersona(val);
  };

  const companionStatusText =
    callState === "connecting"
      ? "Connecting..."
      : callState === "speaking"
      ? "Speaking"
      : callState === "listening"
      ? "Listening"
      : chatStreaming
      ? "Thinking"
      : "Standby";

  return (
    <div
      className="relative w-screen h-dvh overflow-hidden select-none bg-[#090B10]"
      onDragEnter={handleDragEnter}
      onDragOver={handleDragOver}
      onDragLeave={handleDragLeave}
      onDrop={handleDrop}
    >
      <input
        ref={fileInputRef}
        type="file"
        onChange={handleFileInputChange}
        className="hidden"
      />

      {/* Persistent Full-Screen Interactive 3D Character Stage (both Stage & Chat modes) */}
      <div
        ref={canvasMountRef}
        className="fixed inset-0 w-full h-full z-0 touch-none"
      />

      {/* WebGL Context Lost Fallback */}
      {contextLost && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-[#090B10] p-6">
          <div className="max-w-md text-center space-y-3">
            <h2 className="text-lg font-semibold text-white">3D Viewport Paused</h2>
            <p className="text-sm text-slate-400">
              WebGL rendering context was interrupted. Reload to restore 002.
            </p>
            <button
              type="button"
              onClick={() => window.location.reload()}
              className="px-4 py-2.5 rounded-xl bg-rose-600 hover:bg-rose-500 text-xs font-semibold text-white"
            >
              Reload Companion
            </button>
          </div>
        </div>
      )}

      {/* Stage Top Bar (hidden when immersive Chat header is shown) */}
      {!chatOpen && (
        <header className="fixed top-0 left-0 right-0 z-30 flex items-center justify-between gap-3 px-4 sm:px-6 py-2.5 bg-[#0D1018]/95 border-b border-white/10">
          <div className="flex items-center gap-3 min-w-0">
            <span className="text-base font-bold tracking-tight text-white">002</span>
            <span className="text-xs font-medium text-slate-400 truncate">
              {companionStatusText}
            </span>
          </div>

          <div className="flex items-center gap-2 shrink-0">
            {screenSharingActive && (
              <button
                type="button"
                onClick={() => {
                  screenClientRef.current?.stop(false);
                  setScreenSharingActive(false);
                }}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 min-h-[38px] rounded-xl bg-rose-600 hover:bg-rose-500 text-xs font-semibold text-white whitespace-nowrap"
              >
                <MonitorOff className="w-3.5 h-3.5" />
                <span>Stop Sharing</span>
              </button>
            )}

            <button
              type="button"
              onClick={() => fileInputRef.current?.click()}
              disabled={uploading}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 min-h-[38px] rounded-xl bg-[#171C28] hover:bg-[#202738] border border-white/10 text-xs font-medium text-slate-100 whitespace-nowrap tabular-nums"
            >
              <Upload className="w-3.5 h-3.5 text-blue-400" />
              <span>
                {uploading
                  ? uploadPercent !== null
                    ? `${uploadPercent}%`
                    : "Uploading..."
                  : stats?.isProceduralDefault
                  ? "Upload GLB"
                  : "Model"}
              </span>
            </button>

            <button
              type="button"
              onClick={() => setSettingsOpen(true)}
              aria-label="Open Settings"
              className="inline-flex items-center justify-center min-h-[38px] min-w-[38px] rounded-xl bg-[#171C28] hover:bg-[#202738] border border-white/10 text-slate-200"
            >
              <Settings className="w-4 h-4" />
            </button>
          </div>
        </header>
      )}

      {/* Inline Upload Progress & Feedback Banner */}
      {uploading && uploadStatusText ? (
        <div
          role="status"
          className="fixed top-[66px] left-4 right-4 sm:left-auto sm:right-6 sm:w-80 z-[60] px-3.5 py-2.5 rounded-xl border border-blue-500/40 bg-[#131B2A] text-xs text-slate-100 shadow-lg space-y-2"
        >
          <div className="font-mono tabular-nums truncate">{uploadStatusText}</div>
          <div className="w-full h-1.5 rounded-full bg-white/10 overflow-hidden">
            <div
              className="h-full bg-blue-500 transition-[width] duration-150"
              style={{ width: `${uploadPercent ?? 0}%` }}
            />
          </div>
        </div>
      ) : notice ? (
        <div
          role="status"
          className={`fixed top-[66px] left-4 right-4 sm:left-auto sm:right-6 sm:max-w-md z-[60] flex items-center gap-2.5 px-3.5 py-2.5 rounded-xl border text-xs shadow-lg ${
            notice.kind === "error"
              ? "bg-[#241318] border-rose-500/40 text-rose-100"
              : "bg-[#12211A] border-emerald-500/40 text-emerald-100"
          }`}
        >
          {notice.kind === "error" ? (
            <AlertCircle className="w-4 h-4 text-rose-400 shrink-0" />
          ) : (
            <CheckCircle2 className="w-4 h-4 text-emerald-400 shrink-0" />
          )}
          <span className="leading-snug flex-1">{notice.text}</span>
          <button
            type="button"
            onClick={() => setNotice(null)}
            aria-label="Dismiss message"
            className="text-slate-400 hover:text-white shrink-0 p-1"
          >
            <X className="w-4 h-4" />
          </button>
        </div>
      ) : null}

      {/* Drag-and-Drop GLB Overlay */}
      {isDraggingFile && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-[#090B10]/90 border-2 border-dashed border-blue-500 m-4 rounded-2xl pointer-events-none">
          <div className="text-center space-y-2 px-6">
            <Upload className="w-10 h-10 text-blue-400 mx-auto" />
            <p className="text-lg font-semibold text-white">Drop .glb file to load</p>
            <p className="text-xs text-slate-300">
              Updates 002 stage and syncs to Android assets/002_character.glb
            </p>
          </div>
        </div>
      )}

      {/* Translucent Chat Overlay layered over Persistent 3D Character Background */}
      <ChatOverlay
        open={chatOpen}
        messages={messages}
        isStreaming={chatStreaming}
        errorText={chatError}
        screenSharingActive={screenSharingActive}
        callState={callState}
        expression={expression}
        mood={mood}
        onSelectExpression={(expr) => handleSelectExpression(expr, false)}
        onSendMessage={(text) => void handleSendChatMessage(text)}
        onClearHistory={() => void handleClearHistory()}
        onToggleVoiceCall={() => void handleToggleVoiceCall()}
        onToggleScreenShare={handleToggleScreenShare}
        onTriggerUpload={() => fileInputRef.current?.click()}
        onOpenSettings={() => setSettingsOpen(true)}
        onClose={() => setChatOpen(false)}
      />

      {/* Explicit Screen Share Consent Modal */}
      <ScreenShareModal
        open={screenConsentOpen}
        onConfirm={() => void handleConfirmScreenShare()}
        onCancel={() => setScreenConsentOpen(false)}
      />

      {/* Companion Settings Modal */}
      <SettingsModal
        open={settingsOpen}
        onClose={() => setSettingsOpen(false)}
        voices={voices}
        selectedVoice={selectedVoice}
        onSelectVoice={handleSelectVoice}
        persona={persona}
        onPersonaChange={handlePersonaChange}
        stats={stats}
        serverModel={serverModel}
        health={health}
        uploading={uploading}
        uploadPercent={uploadPercent}
        uploadStatusText={uploadStatusText}
        onTriggerUpload={() => fileInputRef.current?.click()}
        onResetDefault={() => void handleResetDefault()}
        onSnapshot={handleSnapshot}
        backdrop={backdrop}
        onBackdropChange={(b) => {
          setBackdrop(b);
          engineRef.current?.setBackdrop(b);
        }}
        shadingMode={shadingMode}
        onShadingModeChange={(m) => {
          setShadingMode(m);
          engineRef.current?.setShadingMode(m);
        }}
        exposure={exposure}
        onExposureChange={(v) => {
          setExposure(v);
          engineRef.current?.setExposure(v);
        }}
        showGrid={showGrid}
        onToggleGrid={() => {
          setShowGrid((prev) => {
            const next = !prev;
            engineRef.current?.setShowGrid(next);
            return next;
          });
        }}
        autoRotate={autoRotate}
        onToggleAutoRotate={() => {
          setAutoRotate((prev) => {
            const next = !prev;
            engineRef.current?.setAutoRotate(next);
            return next;
          });
        }}
        showBounds={showBounds}
        onToggleBounds={() => {
          setShowBounds((prev) => {
            const next = !prev;
            engineRef.current?.setShowBounds(next);
            return next;
          });
        }}
        showSkeleton={showSkeleton}
        onToggleSkeleton={() => {
          setShowSkeleton((prev) => {
            const next = !prev;
            engineRef.current?.setShowSkeleton(next);
            return next;
          });
        }}
        onCameraPreset={(preset: CameraPreset) => {
          setFaceCameraMode(preset === "portrait");
          engineRef.current?.setCameraPreset(preset, false);
        }}
        onToggleMeshVisibility={(uuid) => {
          engineRef.current?.toggleMeshVisibility(uuid);
          setStats((prev) =>
            prev
              ? {
                  ...prev,
                  meshes: prev.meshes.map((m) =>
                    m.uuid === uuid ? { ...m, visible: !m.visible } : m
                  ),
                }
              : prev
          );
        }}
      />

      {/* Unified Companion Bottom Action Bar (shown on 3D Stage / Voice view) */}
      {!chatOpen && (
        <CompanionDock
          callState={callState}
          muted={muted}
          micLevel={micLevel}
          liveCaption={liveCaption}
          chatOpen={chatOpen}
          screenSharingActive={screenSharingActive}
          expression={expression}
          onSelectExpression={handleSelectExpression}
          animations={stats?.animations ?? []}
          activeClipIndex={activeClipIndex}
          isAnimPlaying={isAnimPlaying}
          onSelectClip={(idx) => {
            setActiveClipIndex(idx);
            engineRef.current?.selectAnimationClip(idx);
          }}
          onToggleAnimPlay={() => {
            setIsAnimPlaying((prev) => {
              const next = !prev;
              engineRef.current?.setAnimationPlaying(next);
              return next;
            });
          }}
          faceCameraMode={faceCameraMode}
          onToggleFaceCamera={() => {
            setFaceCameraMode((prev) => {
              const next = !prev;
              engineRef.current?.setCameraPreset(next ? "portrait" : "hero", false);
              return next;
            });
          }}
          onToggleChat={() => setChatOpen((prev) => !prev)}
          onToggleVoiceCall={() => void handleToggleVoiceCall()}
          onToggleMute={handleToggleMute}
          onToggleScreenShare={handleToggleScreenShare}
          onOpenSettings={() => setSettingsOpen(true)}
        />
      )}
    </div>
  );
}
