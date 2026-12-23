import {
  Camera,
  MessageSquare,
  Mic,
  MicOff,
  Monitor,
  MonitorOff,
  Pause,
  PhoneOff,
  Play,
  Settings,
  Smile,
} from "lucide-react";
import type {
  AnimationClipInfo,
  ExpressionPreset,
} from "../lib/glbStageEngine";
import type { CallState } from "../lib/voiceCallClient";

interface CompanionDockProps {
  callState: CallState;
  muted: boolean;
  micLevel: number;
  liveCaption: string;
  chatOpen: boolean;
  screenSharingActive: boolean;
  expression: ExpressionPreset;
  onSelectExpression: (expr: ExpressionPreset) => void;
  animations: AnimationClipInfo[];
  activeClipIndex: number;
  isAnimPlaying: boolean;
  onSelectClip: (idx: number) => void;
  onToggleAnimPlay: () => void;
  faceCameraMode: boolean;
  onToggleFaceCamera: () => void;
  onToggleChat: () => void;
  onToggleVoiceCall: () => void;
  onToggleMute: () => void;
  onToggleScreenShare: () => void;
  onOpenSettings: () => void;
}

const EXPRESSIONS: Array<{ id: ExpressionPreset; emoji: string; label: string }> = [
  { id: "neutral", emoji: "😐", label: "Calm" },
  { id: "happy", emoji: "😊", label: "Happy" },
  { id: "excited", emoji: "🤩", label: "Excited" },
  { id: "sad", emoji: "😢", label: "Sad" },
  { id: "surprised", emoji: "😮", label: "Surprised" },
  { id: "angry", emoji: "😠", label: "Angry" },
  { id: "confused", emoji: "🤔", label: "Confused" },
  { id: "shy", emoji: "😳", label: "Shy" },
];

export function CompanionDock({
  callState,
  muted,
  micLevel,
  liveCaption,
  chatOpen,
  screenSharingActive,
  expression,
  onSelectExpression,
  animations,
  activeClipIndex,
  isAnimPlaying,
  onSelectClip,
  onToggleAnimPlay,
  faceCameraMode,
  onToggleFaceCamera,
  onToggleChat,
  onToggleVoiceCall,
  onToggleMute,
  onToggleScreenShare,
  onOpenSettings,
}: CompanionDockProps) {
  const isInCall = callState !== "idle";

  return (
    <div className="fixed bottom-0 left-0 right-0 z-30 pointer-events-none">
      <div className="mx-auto w-full max-w-2xl px-3 pb-3 sm:pb-4 space-y-2">
        {/* Live Voice Caption Strip */}
        {isInCall && liveCaption && !chatOpen && (
          <div className="pointer-events-auto mx-auto max-w-lg px-3.5 py-2 rounded-xl bg-[#0F131D]/95 border border-white/10 text-xs text-slate-100 text-center leading-snug shadow-lg">
            {liveCaption}
          </div>
        )}

        {/* Quick Expressions & 3-Animation Switcher (Visible on Stage / Voice View) */}
        {!chatOpen && (
          <div className="pointer-events-auto flex items-center justify-between gap-2 overflow-x-auto no-scrollbar px-1">
            {/* Expression Switcher */}
            <div className="flex items-center gap-1 p-1 rounded-xl bg-[#10141F]/95 border border-white/10 shrink-0">
              <span className="inline-flex items-center px-1.5 text-rose-400" title="Facial Expressions">
                <Smile className="w-3.5 h-3.5" />
              </span>
              {EXPRESSIONS.map((item) => {
                const active = expression === item.id;
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => onSelectExpression(item.id)}
                    className={`inline-flex items-center gap-1 px-2.5 py-1.5 min-h-[34px] rounded-lg text-[11px] font-medium transition-colors whitespace-nowrap ${
                      active
                        ? "bg-rose-600 text-white"
                        : "text-slate-300 hover:text-white hover:bg-white/5"
                    }`}
                  >
                    <span>{item.emoji}</span>
                    <span>{item.label}</span>
                  </button>
                );
              })}
            </div>

            {/* GLB Animation Clips (e.g. all 3 animations) */}
            {animations.length > 0 && (
              <div className="flex items-center gap-1 p-1 rounded-xl bg-[#10141F]/95 border border-white/10 shrink-0">
                <button
                  type="button"
                  onClick={onToggleAnimPlay}
                  aria-label={isAnimPlaying ? "Pause animation" : "Play animation"}
                  className="inline-flex items-center justify-center w-8 h-[34px] rounded-lg text-slate-200 hover:bg-white/5"
                >
                  {isAnimPlaying ? (
                    <Pause className="w-3.5 h-3.5" />
                  ) : (
                    <Play className="w-3.5 h-3.5" />
                  )}
                </button>
                {animations.map((clip, idx) => {
                  const active = activeClipIndex === clip.index;
                  return (
                    <button
                      key={clip.index}
                      type="button"
                      onClick={() => onSelectClip(clip.index)}
                      title={clip.name}
                      className={`px-2.5 py-1.5 min-h-[34px] rounded-lg text-[11px] font-medium transition-colors whitespace-nowrap max-w-[92px] truncate ${
                        active
                          ? "bg-blue-600 text-white"
                          : "text-slate-300 hover:text-white hover:bg-white/5"
                      }`}
                    >
                      {animations.length <= 3 ? `Anim ${idx + 1}` : clip.name}
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        )}

        {/* Primary 002 Companion Action Bar */}
        <div className="pointer-events-auto flex items-center justify-between gap-1 sm:gap-2 px-2 sm:px-3 py-2 rounded-2xl bg-[#111520]/96 border border-white/12 shadow-2xl">
          {/* Chat Button */}
          <button
            type="button"
            onClick={onToggleChat}
            className={`flex flex-col items-center justify-center gap-0.5 min-w-[46px] sm:min-w-[56px] min-h-[46px] px-1.5 sm:px-2.5 rounded-xl text-[10px] sm:text-[11px] font-medium transition-colors ${
              chatOpen
                ? "bg-[#22293C] text-white"
                : "text-slate-300 hover:text-white hover:bg-white/5"
            }`}
          >
            <MessageSquare className="w-4 h-4" />
            <span>Chat</span>
          </button>

          {/* Screen Share Button */}
          <button
            type="button"
            onClick={onToggleScreenShare}
            className={`flex flex-col items-center justify-center gap-0.5 min-w-[46px] sm:min-w-[56px] min-h-[46px] px-1.5 sm:px-2.5 rounded-xl text-[10px] sm:text-[11px] font-medium transition-colors ${
              screenSharingActive
                ? "bg-emerald-600/20 text-emerald-300 border border-emerald-500/40"
                : "text-slate-300 hover:text-white hover:bg-white/5"
            }`}
          >
            {screenSharingActive ? (
              <MonitorOff className="w-4 h-4" />
            ) : (
              <Monitor className="w-4 h-4" />
            )}
            <span>{screenSharingActive ? "Sharing" : "Screen"}</span>
          </button>

          {/* Center Voice Call Controls */}
          <div className="flex items-center gap-1.5 sm:gap-2 shrink-0">
            {isInCall && (
              <button
                type="button"
                onClick={onToggleMute}
                aria-label={muted ? "Unmute microphone" : "Mute microphone"}
                className={`inline-flex items-center justify-center w-10 h-10 sm:w-11 sm:h-11 rounded-full border transition-colors ${
                  muted
                    ? "bg-amber-600/25 border-amber-500/60 text-amber-200"
                    : "bg-[#1A2030] border-white/12 text-slate-200 hover:bg-[#232B40]"
                }`}
              >
                {muted ? <MicOff className="w-4 h-4" /> : <Mic className="w-4 h-4" />}
              </button>
            )}

            <button
              type="button"
              onClick={onToggleVoiceCall}
              aria-label={isInCall ? "End voice call" : "Start voice call with 002"}
              style={
                isInCall
                  ? {
                      boxShadow: `0 0 ${14 + Math.round(micLevel * 20)}px rgba(244, 63, 94, 0.55)`,
                    }
                  : {
                      boxShadow: "0 0 18px rgba(244, 63, 94, 0.35)",
                    }
              }
              className={`inline-flex items-center justify-center gap-1.5 sm:gap-2 min-h-[48px] sm:min-h-[52px] px-4 sm:px-5 rounded-full font-semibold text-xs text-white transition-all active:scale-95 ${
                isInCall
                  ? "bg-rose-600 hover:bg-rose-500"
                  : "bg-gradient-to-r from-rose-600 to-pink-600 hover:from-rose-500 hover:to-pink-500"
              }`}
            >
              {isInCall ? (
                <>
                  <PhoneOff className="w-4 h-4" />
                  <span>End</span>
                </>
              ) : (
                <>
                  <Mic className="w-4 h-4" />
                  <span>Call 002</span>
                </>
              )}
            </button>
          </div>

          {/* Face / Full Body Camera Toggle */}
          <button
            type="button"
            onClick={onToggleFaceCamera}
            className={`flex flex-col items-center justify-center gap-0.5 min-w-[46px] sm:min-w-[56px] min-h-[46px] px-1.5 sm:px-2.5 rounded-xl text-[10px] sm:text-[11px] font-medium transition-colors ${
              faceCameraMode
                ? "bg-blue-600/20 text-blue-200 border border-blue-500/40"
                : "text-slate-300 hover:text-white hover:bg-white/5"
            }`}
          >
            <Camera className="w-4 h-4" />
            <span>{faceCameraMode ? "Face" : "View"}</span>
          </button>

          {/* Settings Button */}
          <button
            type="button"
            onClick={onOpenSettings}
            className="flex flex-col items-center justify-center gap-0.5 min-w-[46px] sm:min-w-[56px] min-h-[46px] px-1.5 sm:px-2.5 rounded-xl text-[10px] sm:text-[11px] font-medium text-slate-300 hover:text-white hover:bg-white/5 transition-colors"
          >
            <Settings className="w-4 h-4" />
            <span>Settings</span>
          </button>
        </div>
      </div>
    </div>
  );
}
