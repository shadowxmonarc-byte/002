export interface ScreenShareCallbacks {
  onFrame?: (base64Jpeg: string, previewDataUrl: string) => void;
  onStop?: () => void;
  onError?: (message: string) => void;
}

export class ScreenShareClient {
  private callbacks: ScreenShareCallbacks;
  private stream: MediaStream | null = null;
  private videoEl: HTMLVideoElement | null = null;
  private canvasEl: HTMLCanvasElement | null = null;
  private timerId = 0;
  private latestBase64: string | null = null;
  private latestPreviewUrl: string | null = null;
  private active = false;

  constructor(callbacks: ScreenShareCallbacks = {}) {
    this.callbacks = callbacks;
  }

  public setCallbacks(callbacks: ScreenShareCallbacks): void {
    this.callbacks = callbacks;
  }

  public isActive(): boolean {
    return this.active;
  }

  public getLatestFrame(): string | null {
    return this.latestBase64;
  }

  public async start(): Promise<void> {
    this.stop(true);

    if (!navigator.mediaDevices || typeof navigator.mediaDevices.getDisplayMedia !== "function") {
      throw new Error(
        "Screen sharing (getDisplayMedia) is not supported by this mobile WebView. Open in Chrome Desktop or use the native Android MediaProjection app in /android."
      );
    }

    try {
      this.stream = await navigator.mediaDevices.getDisplayMedia({
        video: {
          frameRate: { ideal: 2, max: 4 },
        },
        audio: false,
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : "Screen sharing permission cancelled.";
      throw new Error(`Screen sharing declined or unavailable: ${msg}`);
    }

    const videoTrack = this.stream.getVideoTracks()[0];
    if (!videoTrack) {
      this.stop(true);
      throw new Error("No screen video track was returned.");
    }

    videoTrack.onended = () => {
      this.stop(false);
    };

    const video = document.createElement("video");
    video.muted = true;
    video.playsInline = true;
    video.srcObject = this.stream;
    await video.play();

    this.videoEl = video;
    this.canvasEl = document.createElement("canvas");
    this.active = true;

    // Capture immediately, then strictly at 1 FPS (1000 ms) per Live API guidelines
    this.captureOneFrame();
    this.timerId = window.setInterval(() => {
      this.captureOneFrame();
    }, 1000);
  }

  private captureOneFrame(): void {
    if (!this.active || !this.videoEl || !this.canvasEl) return;
    const vw = this.videoEl.videoWidth;
    const vh = this.videoEl.videoHeight;
    if (!vw || !vh) return;

    const maxWidth = 960;
    const scale = vw > maxWidth ? maxWidth / vw : 1;
    const w = Math.max(1, Math.round(vw * scale));
    const h = Math.max(1, Math.round(vh * scale));

    this.canvasEl.width = w;
    this.canvasEl.height = h;
    const ctx = this.canvasEl.getContext("2d");
    if (!ctx) return;

    ctx.drawImage(this.videoEl, 0, 0, w, h);
    const dataUrl = this.canvasEl.toDataURL("image/jpeg", 0.72);
    const commaIdx = dataUrl.indexOf(",");
    if (commaIdx === -1) return;

    const base64 = dataUrl.slice(commaIdx + 1);
    this.latestBase64 = base64;
    this.latestPreviewUrl = dataUrl;
    this.callbacks.onFrame?.(base64, dataUrl);
  }

  public getLatestPreview(): string | null {
    return this.latestPreviewUrl;
  }

  public stop(silent = false): void {
    if (this.timerId) {
      clearInterval(this.timerId);
      this.timerId = 0;
    }
    if (this.stream) {
      this.stream.getTracks().forEach((t) => {
        t.onended = null;
        t.stop();
      });
      this.stream = null;
    }
    if (this.videoEl) {
      this.videoEl.pause();
      this.videoEl.srcObject = null;
      this.videoEl = null;
    }
    this.canvasEl = null;
    const wasActive = this.active;
    this.active = false;
    this.latestBase64 = null;
    this.latestPreviewUrl = null;
    if (!silent && wasActive) {
      this.callbacks.onStop?.();
    }
  }
}
