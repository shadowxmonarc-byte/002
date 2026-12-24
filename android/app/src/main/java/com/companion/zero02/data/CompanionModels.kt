package com.companion.zero02.data

import com.companion.zero02.BuildConfig

enum class VoiceCallState {
    DISCONNECTED,
    CONNECTING,
    LISTENING,
    SPEAKING,
    ERROR
}

enum class RenderQualityPreset(
    val label: String,
    val msaaSamples: Int,
    val targetFpsIntervalMs: Long
) {
    MID_RANGE_BALANCED("Balanced (Mid-Range)", msaaSamples = 1, targetFpsIntervalMs = 0L),
    HIGH_FIDELITY("High Quality (4x MSAA)", msaaSamples = 4, targetFpsIntervalMs = 0L)
}

enum class CompanionMode {
    STAGE_VOICE,
    TEXT_CHAT
}

enum class FacialExpression(
    val id: String,
    val label: String,
    val emoji: String
) {
    NEUTRAL("neutral", "Calm", "\uD83D\uDE10"),
    HAPPY("happy", "Happy", "\uD83D\uDE0A"),
    EXCITED("excited", "Excited", "\uD83E\uDD29"),
    SAD("sad", "Sad", "\uD83D\uDE22"),
    SURPRISED("surprised", "Surprised", "\uD83D\uDE2E"),
    ANGRY("angry", "Angry", "\uD83D\uDE20"),
    CONFUSED("confused", "Confused", "\uD83E\uDD14"),
    SHY("shy", "Shy", "\uD83D\uDE33");

    companion object {
        fun fromId(raw: String?): FacialExpression {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == clean } ?: NEUTRAL
        }
    }
}

enum class ConversationMood(
    val id: String,
    val subtitle: String
) {
    NORMAL("normal", "Your Anime AI Companion"),
    CALM("calm", "Calm · Peaceful Aura"),
    HAPPY("happy", "Happy · Warm Glow"),
    ROMANTIC("romantic", "Affectionate · Dreamy Mood"),
    SAD("sad", "Gentle Rain · Comforting"),
    EXCITED("excited", "Excited · Sparkle Mode"),
    SURPRISED("surprised", "Surprised · Bright Focus"),
    ANGRY("angry", "Intense · Deep Glow");

    companion object {
        fun fromId(raw: String?): ConversationMood {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == clean } ?: NORMAL
        }
    }
}

data class FacialCapabilities(
    val morphTargetCount: Int = 0,
    val facialBoneCount: Int = 0,
    val hasMorphTargets: Boolean = false,
    val hasFacialBones: Boolean = false,
    val missingControls: List<String> = emptyList(),
    val activeMode: String = "Pending"
)

data class AnimationTrack(
    val index: Int,
    val name: String,
    val durationSeconds: Float
)

data class ChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestampMillis: Long,
    val isStreaming: Boolean = false,
    val isFailed: Boolean = false,
    val source: String = "text"
)

data class VoiceOption(
    val id: String,
    val displayName: String,
    val gender: String,
    val languageCode: String,
    val description: String
)

data class CompanionSettings(
    val backendUrl: String = BuildConfig.DEFAULT_BACKEND_URL,
    val selectedVoice: String = "Zephyr",
    val personaInstruction: String = "",
    val qualityPreset: RenderQualityPreset = RenderQualityPreset.MID_RANGE_BALANCED,
    val idleAnimationIndex: Int = 0,
    val speakingReactionAnimationIndex: Int = 1
)

data class CharacterAssetStatus(
    val isLoaded: Boolean = false,
    val isLoading: Boolean = false,
    val isMissingBundledGlb: Boolean = false,
    val sourceLabel: String = "assets/002_character.glb",
    val progressMessage: String? = null,
    val errorMessage: String? = null,
    val morphTargetsDetected: Int = 0,
    val facialCapabilities: FacialCapabilities = FacialCapabilities()
)

data class CompanionUiState(
    val mode: CompanionMode = CompanionMode.STAGE_VOICE,
    val voiceState: VoiceCallState = VoiceCallState.DISCONNECTED,
    val isMicMuted: Boolean = false,
    val isScreenSharing: Boolean = false,
    val showScreenShareConsentDialog: Boolean = false,
    val showSettingsSheet: Boolean = false,
    val audioLevel: Float = 0f,
    val lipSyncMouthOpen: Float = 0f,
    val currentExpression: FacialExpression = FacialExpression.NEUTRAL,
    val currentMood: ConversationMood = ConversationMood.NORMAL,
    val isTalking: Boolean = false,
    val isBlinking: Boolean = false,
    val animations: List<AnimationTrack> = emptyList(),
    val selectedAnimationIndex: Int = 0,
    val manualAnimationOverride: Boolean = false,
    val chatMessages: List<ChatMessage> = emptyList(),
    val isChatGenerating: Boolean = false,
    val chatError: String? = null,
    val voiceError: String? = null,
    val liveInputCaption: String = "",
    val liveOutputCaption: String = "",
    val availableVoices: List<VoiceOption> = defaultVoices(),
    val settings: CompanionSettings = CompanionSettings(),
    val characterStatus: CharacterAssetStatus = CharacterAssetStatus()
)

fun defaultVoices(): List<VoiceOption> = listOf(
    VoiceOption("Zephyr", "Zephyr", "female", "en-US", "Bright & expressive"),
    VoiceOption("Kore", "Kore", "female", "en-US", "Warm & gentle"),
    VoiceOption("Aoede", "Aoede", "female", "en-US", "Melodic & calm"),
    VoiceOption("Puck", "Puck", "male", "en-US", "Upbeat & playful")
)
