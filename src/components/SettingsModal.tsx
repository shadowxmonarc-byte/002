import { useState } from "react";
import {
  Camera,
  Check,
  Copy,
  Download,
  Eye,
  EyeOff,
  Sliders,
  Smartphone,
  Sparkles,
  Trash2,
  Upload,
  Volume2,
  X,
} from "lucide-react";
import type {
  BackdropTheme,
  CameraPreset,
  ModelStats,
  ShadingMode,
} from "../lib/glbStageEngine";
import type {
  HealthState,
  ServerModelStatus,
  VoiceOption,
} from "../types/companion";

interface SettingsModalProps {
  open: boolean;
  onClose: () => void;
  voices: VoiceOption[];
  selectedVoice: string;
  onSelectVoice: (voiceId: string) => void;
  persona: string;
  onPersonaChange: (val: string) => void;
  stats: ModelStats | null;
  serverModel: ServerModelStatus | null;
  health: HealthState | null;
  uploading: boolean;
  uploadPercent: number | null;
  uploadStatusText?: string | null;
  onTriggerUpload: () => void;
  onResetDefault: () => void;
  onSnapshot: () => void;
  backdrop: BackdropTheme;
  onBackdropChange: (b: BackdropTheme) => void;
  shadingMode: ShadingMode;
  onShadingModeChange: (m: ShadingMode) => void;
  exposure: number;
  onExposureChange: (val: number) => void;
  showGrid: boolean;
  onToggleGrid: () => void;
  autoRotate: boolean;
  onToggleAutoRotate: () => void;
  showBounds: boolean;
  onToggleBounds: () => void;
  showSkeleton: boolean;
  onToggleSkeleton: () => void;
  onCameraPreset: (preset: CameraPreset) => void;
  onToggleMeshVisibility: (uuid: string) => void;
}

type SettingsSection = "companion" | "stage" | "model" | "android";

function formatBytes(bytes: number | null): string {
  if (!bytes || bytes <= 0) return "0 B";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

export function SettingsModal({
  open,
  onClose,
  voices,
  selectedVoice,
  onSelectVoice,
  persona,
  onPersonaChange,
  stats,
  serverModel,
  health,
  uploading,
  uploadPercent,
  uploadStatusText,
  onTriggerUpload,
  onResetDefault,
  onSnapshot,
  backdrop,
  onBackdropChange,
  shadingMode,
  onShadingModeChange,
  exposure,
  onExposureChange,
  showGrid,
  onToggleGrid,
  autoRotate,
  onToggleAutoRotate,
  showBounds,
  onToggleBounds,
  showSkeleton,
  onToggleSkeleton,
  onCameraPreset,
  onToggleMeshVisibility,
}: SettingsModalProps) {
  const [section, setSection] = useState<SettingsSection>("companion");
  const [copiedUrl, setCopiedUrl] = useState(false);

  if (!open) return null;

  const handleCopyUrl = () => {
    navigator.clipboard?.writeText(window.location.origin).then(() => {
      setCopiedUrl(true);
      window.setTimeout(() => setCopiedUrl(false), 2000);
    });
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="002 Settings"
      className="fixed inset-0 z-50 flex items-end sm:items-center justify-center bg-black/75 sm:p-4"
    >
      <div className="w-full sm:max-w-xl max-h-[88dvh] flex flex-col rounded-t-2xl sm:rounded-2xl bg-[#121621] border-t sm:border border-white/12 shadow-2xl overflow-hidden">
        {/* Header */}
        <div className="flex items-center justify-between px-4 sm:px-5 py-3.5 border-b border-white/10">
          <div>
            <h2 className="text-base font-semibold text-white">002 Settings</h2>
            <p className="text-xs text-slate-400">Voice, personality, 3D stage &amp; model</p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close settings"
            className="inline-flex items-center justify-center min-h-[40px] min-w-[40px] rounded-xl bg-[#1B2130] hover:bg-[#252D40] text-slate-200"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {/* Section Switcher */}
        <div className="grid grid-cols-4 gap-1 p-2 bg-[#0C0F17] border-b border-white/8">
          {(
            [
              { id: "companion", label: "Voice & AI", icon: Volume2 },
              { id: "stage", label: "3D Stage", icon: Sliders },
              { id: "model", label: "Model", icon: Sparkles },
              { id: "android", label: "Android", icon: Smartphone },
            ] as const
          ).map((tab) => {
            const Icon = tab.icon;
            const active = section === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                onClick={() => setSection(tab.id)}
                className={`flex items-center justify-center gap-1.5 min-h-[40px] px-2 rounded-lg text-xs font-medium transition-colors ${
                  active
                    ? "bg-[#21283B] text-white"
                    : "text-slate-400 hover:text-slate-200"
                }`}
              >
                <Icon className="w-3.5 h-3.5 shrink-0" />
                <span className="truncate">{tab.label}</span>
              </button>
            );
          })}
        </div>

        {/* Content */}
        <div className="flex-1 overflow-y-auto p-4 sm:p-5 space-y-4">
          {section === "companion" && (
            <div className="space-y-4">
              <div className="space-y-2">
                <label className="block text-xs font-semibold text-slate-200">
                  002 Live Voice Preset
                </label>
                <div className="grid grid-cols-2 sm:grid-cols-3 gap-2 max-h-[190px] overflow-y-auto pr-0.5">
                  {voices.map((v) => {
                    const selected = selectedVoice === v.id;
                    return (
                      <button
                        key={v.id}
                        type="button"
                        onClick={() => onSelectVoice(v.id)}
                        className={`text-left px-3 py-2.5 rounded-xl border transition-colors ${
                          selected
                            ? "bg-rose-600/20 border-rose-500 text-white"
                            : "bg-[#0C0F17] border-white/10 text-slate-300 hover:border-white/25"
                        }`}
                      >
                        <div className="text-xs font-semibold truncate">{v.displayName}</div>
                        <div className="text-[11px] text-slate-400 truncate mt-0.5">
                          {v.description || `${v.gender} · ${v.languageCode}`}
                        </div>
                      </button>
                    );
                  })}
                </div>
              </div>

              <div className="space-y-2 pt-3 border-t border-white/8">
                <label
                  htmlFor="settings-persona"
                  className="block text-xs font-semibold text-slate-200"
                >
                  002 Personality &amp; Speaking Style
                </label>
                <textarea
                  id="settings-persona"
                  rows={3}
                  value={persona}
                  onChange={(e) => onPersonaChange(e.target.value)}
                  placeholder="e.g., Cheerful, affectionate anime companion who answers in friendly Hinglish or English."
                  className="w-full px-3.5 py-2.5 rounded-xl bg-[#0C0F17] border border-white/12 text-xs text-slate-100 placeholder:text-slate-500 focus:outline-none focus:border-rose-500 resize-none"
                />
              </div>

              <div className="pt-2 border-t border-white/8 text-xs text-slate-400 flex items-center justify-between">
                <span>Gemini Backend</span>
                <span className={health?.geminiConfigured ? "text-emerald-400 font-medium" : "text-amber-400 font-medium"}>
                  {health?.geminiConfigured ? "Connected (Live & Chat ready)" : "Missing GEMINI_API_KEY"}
                </span>
              </div>
            </div>
          )}

          {section === "stage" && (
            <div className="space-y-4">
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                <div className="space-y-1.5">
                  <div className="text-xs font-medium text-slate-400">Shading Mode</div>
                  <div className="flex items-center gap-1 p-1 rounded-xl bg-[#0C0F17]">
                    {(
                      [
                        { id: "pbr", label: "PBR" },
                        { id: "clay", label: "Clay" },
                        { id: "wireframe", label: "Wire" },
                        { id: "normals", label: "Normals" },
                      ] as const
                    ).map((mode) => (
                      <button
                        key={mode.id}
                        type="button"
                        onClick={() => onShadingModeChange(mode.id)}
                        className={`flex-1 py-2 rounded-lg text-xs font-medium transition-colors ${
                          shadingMode === mode.id
                            ? "bg-[#22293C] text-white"
                            : "text-slate-400 hover:text-slate-200"
                        }`}
                      >
                        {mode.label}
                      </button>
                    ))}
                  </div>
                </div>

                <div className="space-y-1.5">
                  <div className="text-xs font-medium text-slate-400">Backdrop</div>
                  <div className="flex items-center gap-1 p-1 rounded-xl bg-[#0C0F17]">
                    {(
                      [
                        { id: "obsidian", label: "Dark" },
                        { id: "slate", label: "Slate" },
                        { id: "alabaster", label: "Light" },
                      ] as const
                    ).map((bg) => (
                      <button
                        key={bg.id}
                        type="button"
                        onClick={() => onBackdropChange(bg.id)}
                        className={`flex-1 py-2 rounded-lg text-xs font-medium transition-colors ${
                          backdrop === bg.id
                            ? "bg-[#22293C] text-white"
                            : "text-slate-400 hover:text-slate-200"
                        }`}
                      >
                        {bg.label}
                      </button>
                    ))}
                  </div>
                </div>
              </div>

              <div className="space-y-2 pt-2 border-t border-white/8">
                <div className="flex items-center justify-between text-xs">
                  <label htmlFor="stage-exposure" className="text-slate-400">
                    Stage Brightness
                  </label>
                  <span className="font-mono tabular-nums text-slate-200">
                    {exposure.toFixed(1)}
                  </span>
                </div>
                <input
                  id="stage-exposure"
                  type="range"
                  min={0.5}
                  max={2.0}
                  step={0.05}
                  value={exposure}
                  onChange={(e) => onExposureChange(Number(e.target.value))}
                  className="w-full cursor-pointer"
                />
              </div>

              <div className="space-y-2 pt-2 border-t border-white/8">
                <div className="text-xs font-medium text-slate-400">Camera &amp; Overlays</div>
                <div className="flex flex-wrap gap-2">
                  {(
                    [
                      { id: "hero", label: "Hero" },
                      { id: "portrait", label: "Face" },
                      { id: "front", label: "Front" },
                      { id: "side", label: "Side" },
                      { id: "top", label: "Top" },
                    ] as const
                  ).map((cam) => (
                    <button
                      key={cam.id}
                      type="button"
                      onClick={() => onCameraPreset(cam.id)}
                      className="px-3 py-2 min-h-[38px] rounded-lg bg-[#1A202E] hover:bg-[#242C3E] text-xs font-medium text-slate-200"
                    >
                      {cam.label}
                    </button>
                  ))}
                  <button
                    type="button"
                    onClick={onSnapshot}
                    className="inline-flex items-center gap-1.5 px-3 py-2 min-h-[38px] rounded-lg bg-[#1A202E] hover:bg-[#242C3E] text-xs font-medium text-slate-200"
                  >
                    <Camera className="w-3.5 h-3.5" />
                    <span>Photo</span>
                  </button>
                </div>

                <div className="flex flex-wrap gap-2 pt-1">
                  {[
                    { label: "Grid", active: showGrid, onClick: onToggleGrid },
                    { label: "Auto-Rotate", active: autoRotate, onClick: onToggleAutoRotate },
                    { label: "Bounds", active: showBounds, onClick: onToggleBounds },
                    { label: "Skeleton", active: showSkeleton, onClick: onToggleSkeleton },
                  ].map((toggle) => (
                    <button
                      key={toggle.label}
                      type="button"
                      onClick={toggle.onClick}
                      className={`px-3 py-2 min-h-[38px] rounded-lg text-xs font-medium border ${
                        toggle.active
                          ? "bg-blue-600/20 border-blue-500/50 text-blue-200"
                          : "bg-[#1A202E] border-white/10 text-slate-300"
                      }`}
                    >
                      {toggle.label}
                    </button>
                  ))}
                </div>
              </div>
            </div>
          )}

          {section === "model" && (
            <div className="space-y-4">
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={onTriggerUpload}
                  disabled={uploading}
                  className="inline-flex items-center gap-1.5 px-4 py-2.5 min-h-[42px] rounded-xl bg-blue-600 hover:bg-blue-500 disabled:opacity-60 text-xs font-semibold text-white"
                >
                  <Upload className="w-4 h-4" />
                  <span>
                    {uploading && uploadPercent !== null
                      ? `Uploading ${uploadPercent}%`
                      : "Upload / Replace GLB"}
                  </span>
                </button>

                {(serverModel?.exists || (stats && !stats.isProceduralDefault)) && (
                  <button
                    type="button"
                    onClick={onResetDefault}
                    className="inline-flex items-center gap-1.5 px-3.5 py-2.5 min-h-[42px] rounded-xl bg-[#1C2230] hover:bg-[#252D40] border border-white/10 text-xs font-medium text-slate-200"
                  >
                    <Trash2 className="w-4 h-4" />
                    <span>Reload 002_character.glb</span>
                  </button>
                )}
              </div>

              {uploading && uploadStatusText && (
                <div className="p-3 rounded-xl bg-[#131B2A] border border-blue-500/40 space-y-2 text-xs text-slate-100">
                  <div className="font-mono tabular-nums truncate">{uploadStatusText}</div>
                  <div className="w-full h-1.5 rounded-full bg-white/10 overflow-hidden">
                    <div
                      className="h-full bg-blue-500 transition-[width] duration-150"
                      style={{ width: `${uploadPercent ?? 0}%` }}
                    />
                  </div>
                </div>
              )}

              {stats && (
                <>
                  <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 pt-3 border-t border-white/8">
                    <div>
                      <div className="text-[11px] text-slate-400">Triangles</div>
                      <div className="font-mono text-sm tabular-nums text-white mt-0.5">
                        {stats.triangleCount.toLocaleString()}
                      </div>
                    </div>
                    <div>
                      <div className="text-[11px] text-slate-400">Meshes</div>
                      <div className="font-mono text-sm tabular-nums text-white mt-0.5">
                        {stats.meshCount}
                      </div>
                    </div>
                    <div>
                      <div className="text-[11px] text-slate-400">Morph Targets</div>
                      <div className="font-mono text-sm tabular-nums text-white mt-0.5">
                        {stats.morphStats.facialCapabilities.morphTargetCount}
                      </div>
                    </div>
                    <div>
                      <div className="text-[11px] text-slate-400">Facial Bones</div>
                      <div className="font-mono text-sm tabular-nums text-white mt-0.5">
                        {stats.morphStats.facialCapabilities.boneControlsCount}
                      </div>
                    </div>
                  </div>

                  {/* Honest GLB Facial Rig Inspection */}
                  <div className="p-3 rounded-xl bg-[#0C0F17] border border-white/10 space-y-1.5 text-xs">
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-medium text-slate-200">Facial Expression Rig</span>
                      <span className="text-[11px] text-slate-300 font-mono">
                        {stats.morphStats.facialCapabilities.activeMode}
                      </span>
                    </div>
                    <p className="text-[11px] text-slate-400 leading-relaxed">
                      {stats.morphStats.facialCapabilities.hasMorphTargets
                        ? `Detected ${stats.morphStats.facialCapabilities.morphTargetCount} GLB morph targets alongside ${stats.morphStats.facialCapabilities.boneControlsCount} skeletal facial bones.`
                        : stats.morphStats.facialCapabilities.hasFacialBones
                        ? `This GLB has 0 facial blendshapes (morph targets). Expressions, blinking, and lip-sync run via ${stats.morphStats.facialCapabilities.boneControlsCount} skeletal face bones without altering original mesh geometry or materials.`
                        : "Neither facial morph targets nor skeletal face bones were found in this GLB."}
                    </p>
                    {stats.morphStats.facialCapabilities.missingControls.length > 0 && (
                      <div className="text-[11px] text-amber-300/90 leading-snug pt-0.5">
                        Missing GLB blendshapes:{" "}
                        {stats.morphStats.facialCapabilities.missingControls.join(", ")}
                      </div>
                    )}
                  </div>

                  {stats.meshes.length > 0 && (
                    <div className="pt-3 border-t border-white/8 space-y-2">
                      <div className="text-xs font-medium text-slate-300">
                        Mesh Visibility
                      </div>
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-1.5 max-h-[150px] overflow-y-auto">
                        {stats.meshes.map((mesh) => (
                          <button
                            key={mesh.uuid}
                            type="button"
                            onClick={() => onToggleMeshVisibility(mesh.uuid)}
                            className="flex items-center justify-between gap-2 px-3 py-2 min-h-[38px] rounded-lg bg-[#0C0F17] hover:bg-[#19202F] border border-white/8 text-left"
                          >
                            <span className="text-xs text-slate-200 truncate">{mesh.name}</span>
                            {mesh.visible ? (
                              <Eye className="w-4 h-4 text-slate-300 shrink-0" />
                            ) : (
                              <EyeOff className="w-4 h-4 text-slate-500 shrink-0" />
                            )}
                          </button>
                        ))}
                      </div>
                    </div>
                  )}
                </>
              )}
            </div>
          )}

          {section === "android" && (
            <div className="space-y-3 text-xs">
              <p className="text-slate-300 leading-relaxed">
                Full native Kotlin + Jetpack Compose + Google Filament Android project is synced in <code className="text-slate-100">/android</code>. Build it in Android Studio to install as an APK, or use all features directly here in your mobile browser.
              </p>

              <div className="grid grid-cols-2 gap-3 pt-2 border-t border-white/8">
                <div>
                  <div className="text-slate-400">Bundled 002_character.glb</div>
                  <div className="font-medium text-white mt-0.5">
                    {serverModel?.exists
                      ? `Bundled (${formatBytes(serverModel.sizeBytes)})`
                      : "Missing"}
                  </div>
                </div>
                <div>
                  <div className="text-slate-400">Gemini Live &amp; Chat</div>
                  <div className="font-medium text-white mt-0.5">
                    {health?.geminiConfigured ? "Active" : "Needs API key"}
                  </div>
                </div>
              </div>

              <div className="flex flex-wrap items-center gap-2 pt-2 border-t border-white/8">
                <button
                  type="button"
                  onClick={handleCopyUrl}
                  className="inline-flex items-center gap-1.5 px-3.5 py-2 min-h-[40px] rounded-xl bg-[#1C2230] hover:bg-[#252D40] text-xs font-medium text-slate-100"
                >
                  {copiedUrl ? (
                    <>
                      <Check className="w-3.5 h-3.5 text-emerald-400" />
                      <span>Backend URL Copied</span>
                    </>
                  ) : (
                    <>
                      <Copy className="w-3.5 h-3.5" />
                      <span>Copy Backend URL</span>
                    </>
                  )}
                </button>

                {serverModel?.exists && (
                  <a
                    href="/api/model/002_character.glb"
                    download="002_character.glb"
                    className="inline-flex items-center gap-1.5 px-3.5 py-2 min-h-[40px] rounded-xl bg-[#1C2230] hover:bg-[#252D40] text-xs font-medium text-slate-100"
                  >
                    <Download className="w-3.5 h-3.5" />
                    <span>Download 002_character.glb</span>
                  </a>
                )}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
