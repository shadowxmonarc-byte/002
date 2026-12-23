import { useEffect, useRef, useState } from "react";
import {
  AlertCircle,
  ChevronLeft,
  MessageCircle,
  Mic,
  Monitor,
  MonitorOff,
  Phone,
  PhoneOff,
  Plus,
  RotateCcw,
  Send,
  Settings,
  Smile,
} from "lucide-react";
import type { ConversationMood, ExpressionPreset } from "../lib/glbStageEngine";
import type { CallState } from "../lib/voiceCallClient";
import type { ChatTurn } from "../types/companion";

interface ChatOverlayProps {
  open: boolean;
  messages: ChatTurn[];
  isStreaming: boolean;
  errorText: string | null;
  screenSharingActive: boolean;
  callState: CallState;
  expression: ExpressionPreset;
  mood: ConversationMood;
  onSelectExpression: (expr: ExpressionPreset) => void;
  onSendMessage: (text: string) => void;
  onClearHistory: () => void;
  onToggleVoiceCall: () => void;
  onToggleScreenShare: () => void;
  onTriggerUpload: () => void;
  onOpenSettings: () => void;
  onClose: () => void;
}

const CHAT_EXPRESSIONS: Array<{ id: ExpressionPreset; emoji: string; label: string }> = [
  { id: "happy", emoji: "😊", label: "Happy" },
  { id: "excited", emoji: "🤩", label: "Excited" },
  { id: "shy", emoji: "😳", label: "Shy" },
  { id: "surprised", emoji: "😮", label: "Surprised" },
  { id: "sad", emoji: "😢", label: "Sad" },
  { id: "angry", emoji: "😠", label: "Angry" },
  { id: "confused", emoji: "🤔", label: "Confused" },
  { id: "neutral", emoji: "😐", label: "Neutral" },
];

const MOOD_GLOW_CLASSES: Record<ConversationMood, string> = {
  normal: "from-[#070910]/92 via-[#090C16]/52 to-transparent",
  calm: "from-[#07101F]/92 via-[#0B1B36]/55 to-transparent",
  happy: "from-[#1B1206]/90 via-[#2B1D0A]/48 to-transparent",
  romantic: "from-[#1A0A24]/92 via-[#2B103D]/54 to-transparent",
  sad: "from-[#060E1B]/94 via-[#0A182E]/60 to-transparent",
  excited: "from-[#1C0B26]/90 via-[#2E1242]/50 to-transparent",
  surprised: "from-[#091524]/92 via-[#10243D]/50 to-transparent",
  angry: "from-[#1B070C]/92 via-[#2B0B13]/52 to-transparent",
};

const MOOD_LABEL: Record<ConversationMood, string> = {
  normal: "Your Anime AI Companion",
  calm: "Calm · Peaceful Aura",
  happy: "Happy · Warm Glow",
  romantic: "Affectionate · Dreamy Mood",
  sad: "Gentle Rain · Comforting",
  excited: "Excited · Sparkle Mode",
  surprised: "Surprised · Bright Focus",
  angry: "Intense · Deep Glow",
};

function formatClock(ts: number): string {
  return new Date(ts).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
}

export function ChatOverlay({
  open,
  messages,
  isStreaming,
  errorText,
  screenSharingActive,
  callState,
  expression,
  mood,
  onSelectExpression,
  onSendMessage,
  onClearHistory,
  onToggleVoiceCall,
  onToggleScreenShare,
  onTriggerUpload,
  onOpenSettings,
  onClose,
}: ChatOverlayProps) {
  const [draft, setDraft] = useState("");
  const [exprMenuOpen, setExprMenuOpen] = useState(false);
  const [compactKeyboard, setCompactKeyboard] = useState(false);
  const scrollRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (!open) return;
    if (scrollRef.current) {
      scrollRef.current.scrollTo({
        top: scrollRef.current.scrollHeight,
        behavior: "smooth",
      });
    }
  }, [open, messages, isStreaming]);

  useEffect(() => {
    if (!open) {
      setExprMenuOpen(false);
      return;
    }
    const updateHeight = () => {
      const vh = window.visualViewport?.height ?? window.innerHeight;
      setCompactKeyboard(vh < 540);
    };
    updateHeight();
    window.visualViewport?.addEventListener("resize", updateHeight);
    window.addEventListener("resize", updateHeight);
    return () => {
      window.visualViewport?.removeEventListener("resize", updateHeight);
      window.removeEventListener("resize", updateHeight);
    };
  }, [open]);

  if (!open) return null;

  const submit = () => {
    const trimmed = draft.trim();
    if (!trimmed || isStreaming) return;
    setDraft("");
    onSendMessage(trimmed);
  };

  const isInCall = callState !== "idle";
  const subtitleText =
    callState === "speaking"
      ? "Speaking live..."
      : callState === "listening"
      ? "Listening..."
      : isStreaming
      ? "Typing..."
      : screenSharingActive
      ? "Screen context active"
      : MOOD_LABEL[mood];

  return (
    <section
      aria-label="Chat with 002"
      className="fixed inset-0 z-20 flex flex-col justify-between pointer-events-none"
    >
      {/* Subtle Rainy-Window Atmospheric Vignette when Sad */}
      <div
        aria-hidden="true"
        className={`fixed inset-0 pointer-events-none transition-opacity duration-1000 ${
          mood === "sad" ? "opacity-100" : "opacity-0"
        }`}
        style={{
          backgroundImage:
            "radial-gradient(circle at 20% 25%, rgba(96,165,250,0.09), transparent 45%), radial-gradient(circle at 80% 18%, rgba(56,189,248,0.08), transparent 40%)",
        }}
      />

      {/* Top Glass Header Bar (mirrors concept UI: Back, 002 Identity, Screen, Call, Clear, Settings) */}
      <header className="pointer-events-auto flex items-center justify-between gap-2 px-3 sm:px-6 py-2.5 bg-gradient-to-b from-[#070911]/85 via-[#070911]/55 to-transparent">
        <div className="flex items-center gap-2.5 min-w-0">
          <button
            type="button"
            onClick={onClose}
            aria-label="Back to 3D Stage"
            className="inline-flex items-center justify-center min-w-[40px] min-h-[40px] rounded-full bg-white/8 hover:bg-white/15 border border-white/10 text-white transition-colors shrink-0"
          >
            <ChevronLeft className="w-5 h-5" />
          </button>

          <div className="flex items-center justify-center w-9 h-9 rounded-full bg-gradient-to-br from-violet-500 to-rose-500 text-xs font-bold text-white border border-white/25 shadow-md shrink-0">
            002
          </div>

          <div className="min-w-0">
            <h1 className="text-sm font-bold text-white leading-tight truncate">002</h1>
            <p className="text-[11px] text-slate-300/90 leading-tight truncate">
              {subtitleText}
            </p>
          </div>
        </div>

        <div className="flex items-center gap-1.5 shrink-0">
          <button
            type="button"
            onClick={onToggleScreenShare}
            aria-label={screenSharingActive ? "Stop screen share" : "Share screen with 002"}
            title={screenSharingActive ? "Stop sharing screen" : "Share screen"}
            className={`inline-flex items-center justify-center min-w-[40px] min-h-[40px] rounded-full border transition-colors ${
              screenSharingActive
                ? "bg-emerald-500/25 border-emerald-400/50 text-emerald-200"
                : "bg-white/8 hover:bg-white/15 border-white/10 text-slate-100"
            }`}
          >
            {screenSharingActive ? (
              <MonitorOff className="w-4 h-4" />
            ) : (
              <Monitor className="w-4 h-4" />
            )}
          </button>

          <button
            type="button"
            onClick={onToggleVoiceCall}
            aria-label={isInCall ? "End voice call" : "Start voice call"}
            title={isInCall ? "End voice call" : "Call 002"}
            className={`inline-flex items-center justify-center min-w-[40px] min-h-[40px] rounded-full border transition-colors ${
              isInCall
                ? "bg-rose-600 border-rose-400 text-white shadow-lg shadow-rose-600/35"
                : "bg-white/8 hover:bg-white/15 border-white/10 text-slate-100"
            }`}
          >
            {isInCall ? <PhoneOff className="w-4 h-4" /> : <Phone className="w-4 h-4" />}
          </button>

          <button
            type="button"
            onClick={onClearHistory}
            disabled={messages.length === 0}
            aria-label="Clear chat history"
            title="Clear chat history"
            className="inline-flex items-center justify-center min-w-[40px] min-h-[40px] rounded-full bg-white/8 hover:bg-white/15 border border-white/10 text-slate-200 disabled:opacity-40 transition-colors"
          >
            <RotateCcw className="w-4 h-4" />
          </button>
        </div>
      </header>

      {/* Open Upper Viewport (keeps 002's face in upper-middle completely clear & interactive) */}
      <div className="flex-1 min-h-[120px] pointer-events-none" aria-hidden="true" />

      {/* Lower Translucent Chat Area with Dynamic Mood Scrim */}
      <div
        className={`relative pointer-events-none bg-gradient-to-t transition-colors duration-1000 ${MOOD_GLOW_CLASSES[mood]}`}
      >
        {/* Scrollable Message Overlay Container (bounded to lower half so face never gets covered) */}
        <div
          ref={scrollRef}
          className={`pointer-events-auto mx-auto w-full max-w-2xl overflow-y-auto px-3 sm:px-6 pt-6 pb-2 space-y-2.5 ${
            compactKeyboard ? "max-h-[34dvh]" : "max-h-[43dvh]"
          }`}
        >
          {messages.length === 0 ? (
            <div className="max-w-xs sm:max-w-sm rounded-2xl bg-[#101422]/68 backdrop-blur-md border border-white/12 px-3.5 py-2.5 text-xs text-slate-200 leading-relaxed">
              Hi! Main 002 hoon — English, Hindi ya Hinglish me kuch bhi baat karo. Meri mood aur expressions tumhari baaton ke saath react karengi ✨
            </div>
          ) : (
            messages.map((msg) => {
              const isUser = msg.role === "user";
              const isEmptyStreaming = !isUser && !msg.text && isStreaming;
              return (
                <div
                  key={msg.id}
                  className={`flex flex-col ${isUser ? "items-end" : "items-start"}`}
                >
                  <div
                    className={`max-w-[82%] sm:max-w-[70%] px-3.5 py-2 rounded-2xl text-[13.5px] leading-relaxed whitespace-pre-wrap break-words backdrop-blur-md shadow-md ${
                      isUser
                        ? "bg-violet-600/68 border border-violet-300/25 text-white rounded-br-sm"
                        : "bg-[#111523]/72 border border-white/14 text-slate-100 rounded-bl-sm"
                    }`}
                  >
                    {isEmptyStreaming ? (
                      <span className="inline-flex items-center gap-1.5 text-slate-300 text-xs py-0.5">
                        <span className="w-1.5 h-1.5 rounded-full bg-violet-400 animate-bounce" />
                        <span className="w-1.5 h-1.5 rounded-full bg-violet-400 animate-bounce [animation-delay:120ms]" />
                        <span className="w-1.5 h-1.5 rounded-full bg-violet-400 animate-bounce [animation-delay:240ms]" />
                        <span className="ml-1">002 is typing...</span>
                      </span>
                    ) : (
                      msg.text
                    )}
                  </div>
                  <div className="flex items-center gap-1.5 text-[10px] text-slate-300/75 mt-0.5 px-1 tabular-nums">
                    {msg.source === "voice" && <span>Voice ·</span>}
                    <span>{formatClock(msg.timestamp)}</span>
                  </div>
                </div>
              );
            })
          )}

          {errorText && (
            <div className="flex items-start gap-2 p-2.5 rounded-xl bg-rose-950/75 backdrop-blur-md border border-rose-500/40 text-xs text-rose-100 max-w-md">
              <AlertCircle className="w-4 h-4 text-rose-400 shrink-0 mt-0.5" />
              <span>{errorText}</span>
            </div>
          )}
        </div>

        {/* Concept-Inspired Floating Vertical Expression Drawer (Bottom-Right above Composer) */}
        {exprMenuOpen && (
          <div className="pointer-events-auto absolute right-3 sm:right-6 bottom-[118px] z-30 w-[142px] rounded-2xl bg-[#101424]/88 backdrop-blur-xl border border-white/15 p-1.5 shadow-2xl space-y-0.5">
            {CHAT_EXPRESSIONS.map((item) => {
              const active = expression === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => {
                    onSelectExpression(item.id);
                    setExprMenuOpen(false);
                  }}
                  className={`w-full flex items-center gap-2 px-2.5 py-1.5 rounded-xl text-xs font-medium transition-colors text-left ${
                    active
                      ? "bg-violet-600/75 text-white border border-violet-300/35"
                      : "text-slate-200 hover:bg-white/10"
                  }`}
                >
                  <span className="text-sm leading-none">{item.emoji}</span>
                  <span className="truncate">{item.label}</span>
                </button>
              );
            })}
          </div>
        )}

        {/* Fixed Bottom Message Composer + Slim Navigation Bar */}
        <div className="pointer-events-auto mx-auto w-full max-w-2xl px-3 sm:px-6 pt-1 pb-2 space-y-1.5">
          <form
            onSubmit={(e) => {
              e.preventDefault();
              submit();
            }}
            className="flex items-center gap-2"
          >
            <button
              type="button"
              onClick={onTriggerUpload}
              aria-label="Upload GLB model"
              title="Upload GLB model"
              className="inline-flex items-center justify-center min-w-[44px] min-h-[44px] rounded-full bg-[#141928]/85 hover:bg-[#1E253B] backdrop-blur-md border border-white/14 text-slate-200 shrink-0 transition-colors"
            >
              <Plus className="w-5 h-5" />
            </button>

            <div className="flex-1 flex items-center min-h-[44px] pl-4 pr-1.5 rounded-full bg-[#121726]/82 backdrop-blur-md border border-white/15 focus-within:border-violet-400/70 transition-colors">
              <input
                ref={inputRef}
                type="text"
                enterKeyHint="send"
                value={draft}
                onChange={(e) => setDraft(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && !e.shiftKey) {
                    e.preventDefault();
                    submit();
                  }
                }}
                placeholder="Type a message..."
                className="flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400 focus:outline-none min-w-0"
              />
              <button
                type="button"
                onClick={() => setExprMenuOpen((prev) => !prev)}
                aria-label="Select expression mood"
                title="Expressions"
                className={`inline-flex items-center justify-center w-9 h-9 rounded-full transition-colors shrink-0 ${
                  exprMenuOpen
                    ? "bg-violet-600/40 text-violet-200"
                    : "text-slate-300 hover:text-white"
                }`}
              >
                <Smile className="w-5 h-5" />
              </button>
            </div>

            <button
              type="submit"
              disabled={isStreaming || !draft.trim()}
              aria-label="Send message"
              className="inline-flex items-center justify-center min-w-[44px] min-h-[44px] rounded-full bg-gradient-to-tr from-violet-600 to-fuchsia-600 hover:from-violet-500 hover:to-fuchsia-500 disabled:opacity-45 text-white shadow-lg shadow-violet-600/25 transition-all shrink-0"
            >
              <Send className="w-4 h-4" />
            </button>
          </form>

          {/* Compact Bottom Bar (hides gracefully when mobile keyboard is open) */}
          {!compactKeyboard && (
            <nav
              aria-label="Chat navigation"
              className="flex items-center justify-around pt-1 pb-0.5 border-t border-white/10"
            >
              <button
                type="button"
                onClick={() => inputRef.current?.focus()}
                className="inline-flex flex-col items-center justify-center gap-0.5 min-w-[64px] min-h-[40px] text-[11px] font-medium text-violet-300"
              >
                <MessageCircle className="w-4 h-4" />
                <span>Chat</span>
              </button>
              <button
                type="button"
                onClick={onToggleVoiceCall}
                className={`inline-flex flex-col items-center justify-center gap-0.5 min-w-[64px] min-h-[40px] text-[11px] font-medium transition-colors ${
                  isInCall ? "text-rose-400" : "text-slate-300 hover:text-white"
                }`}
              >
                <Mic className="w-4 h-4" />
                <span>{isInCall ? "Live Voice" : "Voice"}</span>
              </button>
              <button
                type="button"
                onClick={onOpenSettings}
                className="inline-flex flex-col items-center justify-center gap-0.5 min-w-[64px] min-h-[40px] text-[11px] font-medium text-slate-300 hover:text-white transition-colors"
              >
                <Settings className="w-4 h-4" />
                <span>Settings</span>
              </button>
            </nav>
          )}
        </div>
      </div>
    </section>
  );
}
