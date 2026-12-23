import type { ConversationMood, ExpressionPreset } from "./glbStageEngine";

export type CallState = "idle" | "connecting" | "listening" | "speaking";

export interface VoiceCallCallbacks {
  onStateChange?: (state: CallState) => void;
  onTranscript?: (role: "user" | "assistant", text: string) => void;
  onExpression?: (expression: ExpressionPreset) => void;
  onMood?: (mood: ConversationMood) => void;
  onLipLevel?: (isSpeaking: boolean, rms: number) => void;
  onMicLevel?: (rms: number) => void;
  onError?: (message: string) => void;
  onClosed?: () => void;
}

function downsampleTo16k(input: Float32Array, sourceRate: number): Int16Array {
  if (sourceRate === 16000) {
    const pcm = new Int16Array(input.length);
    for (let i = 0; i < input.length; i++) {
      const s = Math.max(-1, Math.min(1, input[i]));
      pcm[i] = s < 0 ? s * 0x8000 : s * 0x7fff;
    }
    return pcm;
  }
  const ratio = sourceRate / 16000;
  const targetLen = Math.max(1, Math.floor(input.length / ratio));
  const pcm = new Int16Array(targetLen);
  for (let i = 0; i < targetLen; i++) {
    const start = Math.floor(i * ratio);
    const end = Math.min(input.length, Math.floor((i + 1) * ratio));
    let sum = 0;
    let count = 0;
    for (let j = start; j < end; j++) {
      sum += input[j];
      count += 1;
    }
    const sample = count > 0 ? sum / count : input[start] || 0;
    const clamped = Math.max(-1, Math.min(1, sample));
    pcm[i] = clamped < 0 ? clamped * 0x8000 : clamped * 0x7fff;
  }
  return pcm;
}

function int16ToBase64(pcm: Int16Array): string {
  const bytes = new Uint8Array(pcm.buffer, pcm.byteOffset, pcm.byteLength);
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const sub = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
    binary += String.fromCharCode(...sub);
  }
  return btoa(binary);
}

function base64Pcm16ToFloat32(base64: string): Float32Array {
  const binary = atob(base64);
  const byteLen = binary.length;
  const sampleCount = Math.floor(byteLen / 2);
  const out = new Float32Array(sampleCount);
  for (let i = 0; i < sampleCount; i++) {
    const lo = binary.charCodeAt(i * 2);
    const hi = binary.charCodeAt(i * 2 + 1);
    let val = (hi << 8) | lo;
    if (val >= 0x8000) val -= 0x10000;
    out[i] = val / 32768;
  }
  return out;
}

export class VoiceCallClient {
  private callbacks: VoiceCallCallbacks;
  private ws: WebSocket | null = null;
  private inputCtx: AudioContext | null = null;
  private outputCtx: AudioContext | null = null;
  private analyser: AnalyserNode | null = null;
  private analyserData: Float32Array<ArrayBuffer> | null = null;
  private micStream: MediaStream | null = null;
  private processor: ScriptProcessorNode | null = null;
  private micSource: MediaStreamAudioSourceNode | null = null;
  private muteGain: GainNode | null = null;

  private activeSources = new Set<AudioBufferSourceNode>();
  private nextStartTime = 0;
  private muted = false;
  private speakingTimer = 0;
  private callState: CallState = "idle";
  private lastClosedError = false;

  constructor(callbacks: VoiceCallCallbacks = {}) {
    this.callbacks = callbacks;
  }

  public setCallbacks(callbacks: VoiceCallCallbacks): void {
    this.callbacks = callbacks;
  }

  private setState(next: CallState): void {
    if (this.callState !== next) {
      this.callState = next;
      this.callbacks.onStateChange?.(next);
    }
  }

  public async connect(params: {
    sessionId: string;
    voice: string;
    persona?: string;
  }): Promise<void> {
    this.disconnect();
    this.lastClosedError = false;
    this.setState("connecting");

    if (!navigator.mediaDevices?.getUserMedia) {
      this.setState("idle");
      throw new Error("Microphone access is not available in this browser context.");
    }

    // Acquire microphone stream first (requires HTTPS or localhost)
    try {
      this.micStream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
        },
        video: false,
      });
    } catch (err) {
      this.setState("idle");
      const msg = err instanceof Error ? err.message : "Microphone permission denied.";
      throw new Error(`Microphone permission required: ${msg}`);
    }

    // Initialize separate 16kHz input & 24kHz output AudioContexts per Live API rules
    const AudioCtx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    this.inputCtx = new AudioCtx({ sampleRate: 16000 });
    this.outputCtx = new AudioCtx({ sampleRate: 24000 });
    await Promise.all([
      this.inputCtx.resume().catch(() => {}),
      this.outputCtx.resume().catch(() => {}),
    ]);

    this.analyser = this.outputCtx.createAnalyser();
    this.analyser.fftSize = 256;
    this.analyserData = new Float32Array(new ArrayBuffer(this.analyser.fftSize * 4));
    this.analyser.connect(this.outputCtx.destination);

    // Start mic capture pipeline
    this.micSource = this.inputCtx.createMediaStreamSource(this.micStream);
    this.processor = this.inputCtx.createScriptProcessor(4096, 1, 1);
    this.muteGain = this.inputCtx.createGain();
    this.muteGain.gain.value = 0;

    this.processor.onaudioprocess = (event) => {
      if (!this.ws || this.ws.readyState !== WebSocket.OPEN || this.muted) {
        this.callbacks.onMicLevel?.(0);
        return;
      }
      const inputData = event.inputBuffer.getChannelData(0);
      let sumSq = 0;
      for (let i = 0; i < inputData.length; i++) {
        sumSq += inputData[i] * inputData[i];
      }
      const rms = Math.min(1, Math.sqrt(sumSq / inputData.length) * 3.2);
      this.callbacks.onMicLevel?.(rms);

      const pcm = downsampleTo16k(inputData, this.inputCtx?.sampleRate || 16000);
      const base64 = int16ToBase64(pcm);
      this.ws.send(JSON.stringify({ type: "audio", data: base64 }));
    };

    this.micSource.connect(this.processor);
    this.processor.connect(this.muteGain);
    this.muteGain.connect(this.inputCtx.destination);

    // Start real-time lip-sync meter synced to speaker output
    this.speakingTimer = window.setInterval(() => {
      if (this.activeSources.size > 0 && this.analyser && this.analyserData) {
        this.analyser.getFloatTimeDomainData(this.analyserData);
        let sumSq = 0;
        for (let i = 0; i < this.analyserData.length; i++) {
          sumSq += this.analyserData[i] * this.analyserData[i];
        }
        const rms = Math.min(1, Math.sqrt(sumSq / this.analyserData.length) * 3.8);
        this.callbacks.onLipLevel?.(true, Math.max(0.14, rms));
        this.setState("speaking");
      } else if (this.ws && this.ws.readyState === WebSocket.OPEN && this.callState !== "connecting") {
        this.callbacks.onLipLevel?.(false, 0);
        if (this.callState === "speaking") {
          this.setState("listening");
        }
      }
    }, 40);

    // Connect WebSocket to /ws/live
    const wsProtocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    const query = new URLSearchParams({
      sessionId: params.sessionId,
      voice: params.voice,
    });
    if (params.persona?.trim()) {
      query.set("persona", params.persona.trim());
    }

    const wsUrl = `${wsProtocol}//${window.location.host}/ws/live?${query.toString()}`;
    const socket = new WebSocket(wsUrl);
    this.ws = socket;

    socket.onmessage = (evt) => {
      try {
        const msg = JSON.parse(evt.data as string) as {
          type: string;
          data?: string;
          text?: string;
          expression?: ExpressionPreset;
          mood?: ConversationMood;
          message?: string;
        };

        if (msg.type === "ready") {
          this.setState("listening");
        } else if (msg.type === "audio" && msg.data) {
          this.schedulePcm24k(msg.data);
        } else if (msg.type === "interrupted") {
          this.stopPlaybackQueue();
          this.setState("listening");
        } else if (msg.type === "turn_complete") {
          // Audio queue finishes naturally via activeSources
        } else if (msg.type === "input_transcript" && msg.text) {
          this.callbacks.onTranscript?.("user", msg.text);
        } else if (msg.type === "output_transcript" && msg.text) {
          this.callbacks.onTranscript?.("assistant", msg.text);
          if (msg.expression) {
            this.callbacks.onExpression?.(msg.expression);
          }
          if (msg.mood) {
            this.callbacks.onMood?.(msg.mood);
          }
        } else if (msg.type === "error" && msg.message) {
          this.lastClosedError = true;
          this.callbacks.onError?.(msg.message);
        } else if (msg.type === "closed") {
          this.disconnect(true);
        }
      } catch {
        // Ignore malformed frame
      }
    };

    socket.onerror = () => {
      if (!this.lastClosedError) {
        this.lastClosedError = true;
        this.callbacks.onError?.("Voice call WebSocket connection failed.");
      }
      this.disconnect(true);
    };

    socket.onclose = () => {
      if (this.callState !== "idle") {
        this.disconnect(true);
      }
    };
  }

  private schedulePcm24k(base64Audio: string): void {
    const ctx = this.outputCtx;
    const dest = this.analyser || ctx?.destination;
    if (!ctx || !dest) return;

    const samples = base64Pcm16ToFloat32(base64Audio);
    if (samples.length === 0) return;

    const buffer = ctx.createBuffer(1, samples.length, 24000);
    buffer.getChannelData(0).set(samples);

    const source = ctx.createBufferSource();
    source.buffer = buffer;
    source.connect(dest);

    const now = ctx.currentTime;
    const startAt = Math.max(this.nextStartTime, now + 0.015);
    this.nextStartTime = startAt + buffer.duration;

    this.activeSources.add(source);
    source.onended = () => {
      this.activeSources.delete(source);
    };
    source.start(startAt);
    this.setState("speaking");
  }

  private stopPlaybackQueue(): void {
    for (const source of this.activeSources) {
      try {
        source.stop();
        source.disconnect();
      } catch {
        // already stopped
      }
    }
    this.activeSources.clear();
    this.nextStartTime = 0;
    this.callbacks.onLipLevel?.(false, 0);
  }

  public setMuted(muted: boolean): void {
    this.muted = muted;
    if (muted) {
      this.callbacks.onMicLevel?.(0);
    }
  }

  public sendScreenFrame(base64Jpeg: string): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ type: "screen_frame", data: base64Jpeg }));
    }
  }

  public sendTextTurn(text: string): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ type: "text", text }));
    }
  }

  public updatePersona(persona: string): void {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ type: "update_persona", persona }));
    }
  }

  public disconnect(fromRemote = false): void {
    if (this.speakingTimer) {
      clearInterval(this.speakingTimer);
      this.speakingTimer = 0;
    }

    this.stopPlaybackQueue();

    if (this.processor) {
      this.processor.onaudioprocess = null;
      this.processor.disconnect();
      this.processor = null;
    }
    if (this.micSource) {
      this.micSource.disconnect();
      this.micSource = null;
    }
    if (this.muteGain) {
      this.muteGain.disconnect();
      this.muteGain = null;
    }
    if (this.micStream) {
      this.micStream.getTracks().forEach((t) => t.stop());
      this.micStream = null;
    }
    if (this.inputCtx) {
      this.inputCtx.close().catch(() => {});
      this.inputCtx = null;
    }
    if (this.outputCtx) {
      this.outputCtx.close().catch(() => {});
      this.outputCtx = null;
    }
    this.analyser = null;
    this.analyserData = null;

    if (this.ws) {
      const sock = this.ws;
      this.ws = null;
      sock.onclose = null;
      sock.onerror = null;
      sock.onmessage = null;
      if (sock.readyState === WebSocket.OPEN || sock.readyState === WebSocket.CONNECTING) {
        sock.close();
      }
    }

    this.callbacks.onMicLevel?.(0);
    this.callbacks.onLipLevel?.(false, 0);
    this.setState("idle");
    if (fromRemote) {
      this.callbacks.onClosed?.();
    }
  }
}
