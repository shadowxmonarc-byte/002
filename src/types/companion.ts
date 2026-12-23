export interface ServerModelStatus {
  exists: boolean;
  sizeBytes: number | null;
  updatedAt: number | null;
  fileName: string;
  assetPath: string;
}

export interface HealthState {
  status: string;
  appName: string;
  geminiConfigured: boolean;
  characterGlbExists?: boolean;
  models: { chat: string; live: string };
  wsLivePath: string;
}

export interface VoiceOption {
  id: string;
  displayName: string;
  gender: string;
  languageCode: string;
  description: string;
}

export interface ChatTurn {
  id: string;
  role: "user" | "assistant";
  text: string;
  source: "text" | "voice";
  timestamp: number;
}
