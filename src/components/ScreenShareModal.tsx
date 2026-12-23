import { Monitor, ShieldCheck, X } from "lucide-react";

interface ScreenShareModalProps {
  open: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

export function ScreenShareModal({ open, onConfirm, onCancel }: ScreenShareModalProps) {
  if (!open) return null;

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-labelledby="screen-share-consent-title"
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 p-4"
    >
      <div className="w-full max-w-md rounded-2xl bg-[#131722] border border-white/12 p-5 space-y-4 shadow-2xl">
        <div className="flex items-start justify-between gap-3">
          <div className="flex items-center gap-2.5">
            <div className="w-10 h-10 rounded-xl bg-blue-600/20 border border-blue-500/40 flex items-center justify-center text-blue-300 shrink-0">
              <Monitor className="w-5 h-5" />
            </div>
            <div>
              <h2
                id="screen-share-consent-title"
                className="text-base font-semibold text-white"
              >
                Share Screen with 002?
              </h2>
              <p className="text-xs text-slate-400">Explicit consent required</p>
            </div>
          </div>

          <button
            type="button"
            onClick={onCancel}
            aria-label="Cancel screen sharing"
            className="p-1.5 rounded-lg text-slate-400 hover:text-white hover:bg-white/5"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="space-y-2.5 text-xs text-slate-300 leading-relaxed bg-[#0C0F16] border border-white/8 rounded-xl p-3.5">
          <div className="flex items-start gap-2">
            <ShieldCheck className="w-4 h-4 text-emerald-400 shrink-0 mt-0.5" />
            <p>
              With your permission, 002 receives periodic screen frames (max 1 per second) so she can help with what you are looking at during Voice Call or Text Chat.
            </p>
          </div>
          <p className="text-slate-400 pl-6">
            A clear <strong className="text-rose-300">Stop Sharing</strong> button stays visible at the top of the screen while sharing is active. Nothing is captured in the background after you stop.
          </p>
        </div>

        <div className="flex items-center justify-end gap-2.5 pt-1">
          <button
            type="button"
            onClick={onCancel}
            className="px-4 py-2.5 min-h-[42px] rounded-xl bg-[#1C2230] hover:bg-[#252D3F] text-xs font-medium text-slate-200"
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={onConfirm}
            className="px-4 py-2.5 min-h-[42px] rounded-xl bg-blue-600 hover:bg-blue-500 text-xs font-semibold text-white"
          >
            Allow &amp; Start Sharing
          </button>
        </div>
      </div>
    </div>
  );
}
