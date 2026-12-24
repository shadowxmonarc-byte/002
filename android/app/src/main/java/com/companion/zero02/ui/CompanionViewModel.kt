package com.companion.zero02.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.companion.zero02.audio.VoiceAudioEngine
import com.companion.zero02.data.AnimationTrack
import com.companion.zero02.data.CharacterAssetStatus
import com.companion.zero02.data.ChatMessage
import com.companion.zero02.data.CompanionMode
import com.companion.zero02.data.CompanionSettings
import com.companion.zero02.data.CompanionUiState
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.SettingsStore
import com.companion.zero02.data.VoiceCallState
import com.companion.zero02.network.BackendHealth
import com.companion.zero02.network.ChatStreamEvent
import com.companion.zero02.network.CompanionApiClient
import com.companion.zero02.network.GeminiLiveClient
import com.companion.zero02.network.LiveSocketEvent
import com.companion.zero02.screen.ScreenCaptureService
import com.companion.zero02.screen.ScreenShareBus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CompanionViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val apiClient = CompanionApiClient()
    private val sessionId = "android-002-session"

    private val _uiState = MutableStateFlow(
        CompanionUiState(settings = settingsStore.load())
    )
    val uiState: StateFlow<CompanionUiState> = _uiState.asStateFlow()

    private val _backendHealth = MutableStateFlow<BackendHealth?>(null)
    val backendHealth: StateFlow<BackendHealth?> = _backendHealth.asStateFlow()

    private val _customGlbUri = MutableStateFlow<Uri?>(
        settingsStore.loadCustomGlbUri()?.let { Uri.parse(it) }
    )
    val customGlbUri: StateFlow<Uri?> = _customGlbUri.asStateFlow()

    private val _customGlbReloadToken = MutableStateFlow(0)
    val customGlbReloadToken: StateFlow<Int> = _customGlbReloadToken.asStateFlow()

    private var chatJob: Job? = null
    private var expressionResetJob: Job? = null
    private var textTalkPulseJob: Job? = null

    private val liveClient = GeminiLiveClient(apiClient.httpClient) { event ->
        handleLiveEvent(event)
    }

    private val audioEngine = VoiceAudioEngine(viewModelScope) { base64Pcm, _ ->
        liveClient.sendAudioChunk(base64Pcm)
    }

    init {
        viewModelScope.launch {
            ScreenShareBus.isSharing.collect { sharing ->
                _uiState.update { it.copy(isScreenSharing = sharing) }
            }
        }
        viewModelScope.launch {
            ScreenShareBus.frames.collect { base64Frame ->
                val state = _uiState.value
                if (state.isScreenSharing &&
                    (state.voiceState == VoiceCallState.LISTENING ||
                        state.voiceState == VoiceCallState.SPEAKING)
                ) {
                    liveClient.sendScreenFrame(base64Frame)
                }
            }
        }
        viewModelScope.launch {
            ScreenShareBus.errors.collect { err ->
                _uiState.update { it.copy(voiceError = err) }
            }
        }
        refreshBackendData()
    }

    fun refreshBackendData() {
        val backendUrl = CompanionApiClient.normalizeBackendUrl(_uiState.value.settings.backendUrl)
        CompanionApiClient.validationError(backendUrl)?.let { err ->
            _backendHealth.value = BackendHealth(
                ok = false,
                geminiConfigured = false,
                characterGlbExists = false,
                message = err
            )
            return
        }
        viewModelScope.launch {
            val health = apiClient.checkHealth(backendUrl)
            _backendHealth.value = health
            if (health.ok) {
                val voices = apiClient.fetchVoices(backendUrl)
                val history = apiClient.fetchHistory(backendUrl, sessionId)
                _uiState.update { current ->
                    current.copy(
                        availableVoices = voices,
                        chatMessages = if (current.chatMessages.isEmpty()) history else current.chatMessages
                    )
                }
            }
        }
    }

    fun setMode(mode: CompanionMode) {
        _uiState.update { it.copy(mode = mode) }
    }

    fun onAnimationsDiscovered(tracks: List<AnimationTrack>) {
        _uiState.update { state ->
            val maxIdx = (tracks.size - 1).coerceAtLeast(0)
            state.copy(
                animations = tracks,
                selectedAnimationIndex = state.selectedAnimationIndex.coerceIn(0, maxIdx),
                settings = state.settings.copy(
                    idleAnimationIndex = state.settings.idleAnimationIndex.coerceIn(0, maxIdx),
                    speakingReactionAnimationIndex = state.settings.speakingReactionAnimationIndex.coerceIn(0, maxIdx)
                )
            )
        }
    }

    fun onCharacterStatusChanged(status: CharacterAssetStatus) {
        _uiState.update { it.copy(characterStatus = status) }
    }

    fun selectManualAnimation(index: Int) {
        _uiState.update {
            it.copy(
                manualAnimationOverride = true,
                selectedAnimationIndex = index
            )
        }
    }

    fun enableAutoAnimationMode() {
        _uiState.update { it.copy(manualAnimationOverride = false) }
    }

    fun selectExpression(
        expression: FacialExpression,
        autoSettle: Boolean = false,
        moodOverride: ConversationMood? = null
    ) {
        expressionResetJob?.cancel()
        val resolvedMood = moodOverride ?: moodForExpression(expression)
        _uiState.update { it.copy(currentExpression = expression, currentMood = resolvedMood) }
        if (autoSettle && expression != FacialExpression.NEUTRAL) {
            expressionResetJob = viewModelScope.launch {
                delay(5200L)
                if (_uiState.value.voiceState != VoiceCallState.SPEAKING && !_uiState.value.isTalking) {
                    _uiState.update { it.copy(currentExpression = FacialExpression.NEUTRAL) }
                }
            }
        }
    }

    private fun moodForExpression(expression: FacialExpression, text: String = ""): ConversationMood {
        if (expression == FacialExpression.SAD) return ConversationMood.SAD
        if (expression == FacialExpression.ANGRY) return ConversationMood.ANGRY
        if (expression == FacialExpression.SURPRISED) return ConversationMood.SURPRISED
        if (expression == FacialExpression.SHY) return ConversationMood.ROMANTIC

        val lower = text.lowercase()
        val isRomanticCue = Regex(
            "(❤️|💕|💖|💜|🥰|😍|😘|miss you|love you|pyaar|dil se|tum bahut|kitne cute|sweetheart|darling|romantic|sharma)"
        ).containsMatchIn(lower)
        if (isRomanticCue) return ConversationMood.ROMANTIC

        return when (expression) {
            FacialExpression.HAPPY -> ConversationMood.HAPPY
            FacialExpression.EXCITED -> ConversationMood.EXCITED
            FacialExpression.CONFUSED -> ConversationMood.CALM
            FacialExpression.NEUTRAL -> {
                if (Regex("(😌|🌙|relax|calm|peace|quiet|rest|breathe|aaram|sukoon|good\\s*night)")
                        .containsMatchIn(lower)
                ) {
                    ConversationMood.CALM
                } else {
                    ConversationMood.NORMAL
                }
            }
            else -> ConversationMood.NORMAL
        }
    }

    fun onCustomGlbPicked(uri: Uri) {
        try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Provider may not grant persistable permission; still readable for current session
        }
        settingsStore.saveCustomGlbUri(uri.toString())
        _uiState.update {
            it.copy(
                characterStatus = it.characterStatus.copy(
                    isLoading = true,
                    progressMessage = "Opening selected GLB...",
                    errorMessage = null
                )
            )
        }
        _customGlbUri.value = uri
        _customGlbReloadToken.value += 1
    }

    fun clearCustomGlb() {
        settingsStore.saveCustomGlbUri(null)
        _customGlbUri.value = null
        _customGlbReloadToken.value += 1
    }

    fun retryCharacterLoad() {
        _uiState.update {
            it.copy(
                characterStatus = it.characterStatus.copy(
                    isLoading = true,
                    progressMessage = "Retrying...",
                    errorMessage = null
                )
            )
        }
        _customGlbReloadToken.value += 1
    }

    fun dismissCharacterError() {
        _uiState.update {
            it.copy(characterStatus = it.characterStatus.copy(errorMessage = null))
        }
    }

    fun startVoiceCall() {
        val current = _uiState.value
        if (current.voiceState == VoiceCallState.CONNECTING ||
            current.voiceState == VoiceCallState.LISTENING ||
            current.voiceState == VoiceCallState.SPEAKING
        ) {
            return
        }

        _uiState.update {
            it.copy(
                voiceState = VoiceCallState.CONNECTING,
                voiceError = null,
                isMicMuted = false,
                liveInputCaption = "",
                liveOutputCaption = ""
            )
        }

        try {
            audioEngine.isMuted = false
            audioEngine.startPlayback()
            audioEngine.startCapture()
            liveClient.connect(
                backendUrl = current.settings.backendUrl,
                sessionId = sessionId,
                voiceName = current.settings.selectedVoice,
                persona = current.settings.personaInstruction
            )
        } catch (e: Exception) {
            audioEngine.stopAll()
            _uiState.update {
                it.copy(
                    voiceState = VoiceCallState.ERROR,
                    voiceError = e.message ?: "Unable to start voice session."
                )
            }
        }
    }

    fun endVoiceCall() {
        liveClient.disconnect()
        audioEngine.stopAll()
        selectExpression(FacialExpression.NEUTRAL, autoSettle = false)
        _uiState.update {
            it.copy(
                voiceState = VoiceCallState.DISCONNECTED,
                audioLevel = 0f,
                lipSyncMouthOpen = 0f,
                isTalking = false,
                isMicMuted = false
            )
        }
    }

    fun toggleMicMute() {
        val nextMuted = !_uiState.value.isMicMuted
        audioEngine.isMuted = nextMuted
        _uiState.update { it.copy(isMicMuted = nextMuted) }
    }

    fun dismissVoiceError() {
        _uiState.update {
            it.copy(
                voiceError = null,
                voiceState = if (it.voiceState == VoiceCallState.ERROR) {
                    VoiceCallState.DISCONNECTED
                } else {
                    it.voiceState
                }
            )
        }
    }

    private fun handleLiveEvent(event: LiveSocketEvent) {
        when (event) {
            is LiveSocketEvent.Ready -> {
                _uiState.update {
                    it.copy(voiceState = VoiceCallState.LISTENING, voiceError = null)
                }
            }
            is LiveSocketEvent.AudioOutput -> {
                audioEngine.enqueuePlaybackBase64(event.base64Pcm)
                _uiState.update {
                    it.copy(
                        voiceState = VoiceCallState.SPEAKING,
                        audioLevel = event.rms,
                        lipSyncMouthOpen = event.rms,
                        isTalking = true
                    )
                }
            }
            is LiveSocketEvent.InputTranscript -> {
                _uiState.update { state ->
                    val updatedMsgs = mergeVoiceTurn(state.chatMessages, isUser = true, text = event.text)
                    state.copy(
                        liveInputCaption = event.text,
                        chatMessages = updatedMsgs
                    )
                }
            }
            is LiveSocketEvent.OutputTranscript -> {
                val resolvedExpr = event.expression ?: _uiState.value.currentExpression
                val resolvedMood = event.mood ?: moodForExpression(resolvedExpr, event.text)
                selectExpression(resolvedExpr, autoSettle = false, moodOverride = resolvedMood)
                _uiState.update { state ->
                    val updatedMsgs = mergeVoiceTurn(state.chatMessages, isUser = false, text = event.text)
                    state.copy(
                        liveOutputCaption = event.text,
                        chatMessages = updatedMsgs,
                        currentMood = resolvedMood
                    )
                }
            }
            is LiveSocketEvent.Interrupted -> {
                audioEngine.interruptPlayback()
                _uiState.update {
                    it.copy(
                        voiceState = VoiceCallState.LISTENING,
                        audioLevel = 0f,
                        lipSyncMouthOpen = 0f,
                        isTalking = false
                    )
                }
            }
            is LiveSocketEvent.TurnComplete -> {
                selectExpression(_uiState.value.currentExpression, autoSettle = true)
                _uiState.update {
                    it.copy(
                        voiceState = if (it.voiceState == VoiceCallState.SPEAKING) {
                            VoiceCallState.LISTENING
                        } else {
                            it.voiceState
                        },
                        audioLevel = 0f,
                        lipSyncMouthOpen = 0f,
                        isTalking = false
                    )
                }
            }
            is LiveSocketEvent.Error -> {
                audioEngine.stopAll()
                _uiState.update {
                    it.copy(
                        voiceState = VoiceCallState.ERROR,
                        voiceError = event.message,
                        audioLevel = 0f,
                        lipSyncMouthOpen = 0f
                    )
                }
            }
            is LiveSocketEvent.Closed -> {
                audioEngine.stopAll()
                _uiState.update {
                    it.copy(
                        voiceState = if (it.voiceState == VoiceCallState.ERROR) {
                            VoiceCallState.ERROR
                        } else {
                            VoiceCallState.DISCONNECTED
                        },
                        audioLevel = 0f,
                        lipSyncMouthOpen = 0f
                    )
                }
            }
        }
    }

    private fun mergeVoiceTurn(
        existing: List<ChatMessage>,
        isUser: Boolean,
        text: String
    ): List<ChatMessage> {
        val clean = text.trim()
        if (clean.isEmpty()) return existing
        val last = existing.lastOrNull()
        return if (last != null && last.isUser == isUser && last.source == "voice") {
            val merged = "${last.text} $clean".trim()
            existing.dropLast(1) + last.copy(text = merged, timestampMillis = System.currentTimeMillis())
        } else {
            existing + ChatMessage(
                id = "voice-${System.currentTimeMillis()}-${existing.size}",
                isUser = isUser,
                text = clean,
                timestampMillis = System.currentTimeMillis(),
                source = "voice"
            )
        }
    }

    fun retryMessage(messageId: String) {
        if (_uiState.value.isChatGenerating) return
        val target = _uiState.value.chatMessages.firstOrNull { it.id == messageId && it.isUser } ?: return
        sendChatMessage(target.text, replacingMessageId = messageId)
    }

    fun sendChatMessage(rawText: String, replacingMessageId: String? = null) {
        val message = rawText.trim()
        if (message.isEmpty() || _uiState.value.isChatGenerating) return

        val settings = _uiState.value.settings
        val normalizedUrl = CompanionApiClient.normalizeBackendUrl(settings.backendUrl)
        val urlError = CompanionApiClient.validationError(normalizedUrl)
        if (urlError != null) {
            _uiState.update { state ->
                val marked = if (replacingMessageId != null) {
                    state.chatMessages.map { if (it.id == replacingMessageId) it.copy(isFailed = true) else it }
                } else {
                    state.chatMessages
                }
                state.copy(
                    chatMessages = marked,
                    isChatGenerating = false,
                    chatError = urlError
                )
            }
            return
        }

        val now = System.currentTimeMillis()
        val userMsgId = replacingMessageId ?: "u-$now"
        val userMsg = ChatMessage(
            id = userMsgId,
            isUser = true,
            text = message,
            timestampMillis = now,
            isFailed = false,
            source = "text"
        )
        val assistantId = "a-$now"
        val pendingAiMsg = ChatMessage(
            id = assistantId,
            isUser = false,
            text = "",
            timestampMillis = now,
            isStreaming = true,
            source = "text"
        )

        _uiState.update { state ->
            val baseList = when {
                replacingMessageId != null ->
                    state.chatMessages.filterNot { it.id == replacingMessageId }
                // Avoid stacking duplicate failed copies of the exact same text
                state.chatMessages.lastOrNull()?.let { it.isUser && it.isFailed && it.text == message } == true ->
                    state.chatMessages.dropLast(1)
                else -> state.chatMessages
            }
            state.copy(
                chatMessages = baseList + userMsg + pendingAiMsg,
                isChatGenerating = true,
                chatError = null
            )
        }

        val screenFrame = if (_uiState.value.isScreenSharing) {
            ScreenShareBus.latestFrameBase64.value
        } else {
            null
        }

        fun failStream(errorMessage: String) {
            textTalkPulseJob?.cancel()
            _uiState.update { state ->
                val hasAssistantText = state.chatMessages.any { it.id == assistantId && it.text.isNotBlank() }
                state.copy(
                    isChatGenerating = false,
                    isTalking = state.voiceState == VoiceCallState.SPEAKING,
                    chatError = errorMessage,
                    chatMessages = state.chatMessages
                        .filterNot { it.id == assistantId && it.text.isBlank() }
                        .map { msg ->
                            when {
                                msg.id == assistantId -> msg.copy(isStreaming = false)
                                msg.id == userMsgId && !hasAssistantText -> msg.copy(isFailed = true)
                                else -> msg
                            }
                        }
                )
            }
        }

        chatJob?.cancel()
        chatJob = viewModelScope.launch {
            var completed = false
            try {
                apiClient.streamChat(
                    baseUrl = normalizedUrl,
                    sessionId = sessionId,
                    message = message,
                    persona = settings.personaInstruction,
                    screenFrameBase64 = screenFrame
                ).catch { err ->
                    completed = true
                    failStream(CompanionApiClient.friendlyConnectionError(normalizedUrl, err))
                }.collect { event ->
                    when (event) {
                        is ChatStreamEvent.Delta -> {
                            textTalkPulseJob?.cancel()
                            textTalkPulseJob = viewModelScope.launch {
                                delay(350L)
                                if (_uiState.value.voiceState != VoiceCallState.SPEAKING) {
                                    _uiState.update { it.copy(isTalking = false) }
                                }
                            }
                            _uiState.update { state ->
                                state.copy(
                                    isTalking = true,
                                    chatMessages = state.chatMessages.map { msg ->
                                        if (msg.id == assistantId) {
                                            msg.copy(text = msg.text + event.text)
                                        } else {
                                            msg
                                        }
                                    }
                                )
                            }
                        }
                        is ChatStreamEvent.Expression -> {
                            selectExpression(
                                expression = event.expression,
                                autoSettle = false,
                                moodOverride = event.mood ?: moodForExpression(event.expression)
                            )
                        }
                        is ChatStreamEvent.Done -> {
                            completed = true
                            textTalkPulseJob?.cancel()
                            val currentText = _uiState.value.chatMessages
                                .firstOrNull { it.id == assistantId }?.text.orEmpty()
                            val resolvedText = currentText.ifBlank { event.fullText }
                            if (resolvedText.isBlank()) {
                                failStream("AI returned an empty response. Please try again.")
                            } else {
                                val finalExpr = event.expression ?: FacialExpression.NEUTRAL
                                val finalMood = event.mood ?: moodForExpression(finalExpr, resolvedText)
                                selectExpression(finalExpr, autoSettle = true, moodOverride = finalMood)
                                _uiState.update { state ->
                                    state.copy(
                                        isChatGenerating = false,
                                        isTalking = state.voiceState == VoiceCallState.SPEAKING,
                                        currentMood = finalMood,
                                        chatMessages = state.chatMessages.map { msg ->
                                            if (msg.id == assistantId) {
                                                msg.copy(
                                                    text = resolvedText,
                                                    isStreaming = false,
                                                    timestampMillis = System.currentTimeMillis()
                                                )
                                            } else {
                                                msg
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        is ChatStreamEvent.Error -> {
                            completed = true
                            failStream(event.message)
                        }
                    }
                }
            } finally {
                if (!completed && _uiState.value.isChatGenerating) {
                    _uiState.update { state ->
                        state.copy(
                            isChatGenerating = false,
                            isTalking = state.voiceState == VoiceCallState.SPEAKING,
                            chatMessages = state.chatMessages
                                .filterNot { it.id == assistantId && it.text.isBlank() }
                                .map { if (it.id == assistantId) it.copy(isStreaming = false) else it }
                        )
                    }
                }
            }
        }
    }

    fun clearChatHistory() {
        chatJob?.cancel()
        val backendUrl = _uiState.value.settings.backendUrl
        _uiState.update {
            it.copy(
                chatMessages = emptyList(),
                isChatGenerating = false,
                chatError = null,
                currentMood = ConversationMood.NORMAL,
                currentExpression = FacialExpression.NEUTRAL
            )
        }
        viewModelScope.launch {
            apiClient.clearHistory(backendUrl, sessionId)
        }
    }

    fun dismissChatError() {
        _uiState.update { it.copy(chatError = null) }
    }

    fun openScreenShareConsent() {
        _uiState.update { it.copy(showScreenShareConsentDialog = true) }
    }

    fun dismissScreenShareConsent() {
        _uiState.update { it.copy(showScreenShareConsentDialog = false) }
    }

    fun stopScreenSharing() {
        val app = getApplication<Application>()
        app.startService(ScreenCaptureService.stopIntent(app))
        ScreenShareBus.setSharing(false)
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettingsSheet = true) }
        refreshBackendData()
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettingsSheet = false) }
    }

    fun updateSettings(newSettings: CompanionSettings) {
        val normalized = newSettings.copy(
            backendUrl = CompanionApiClient.normalizeBackendUrl(newSettings.backendUrl)
        )
        settingsStore.save(normalized)
        _uiState.update { it.copy(settings = normalized) }

        val state = _uiState.value
        if (state.voiceState == VoiceCallState.LISTENING ||
            state.voiceState == VoiceCallState.SPEAKING
        ) {
            liveClient.sendPersonaUpdate(normalized.personaInstruction)
        }
        refreshBackendData()
    }

    override fun onCleared() {
        chatJob?.cancel()
        liveClient.disconnect()
        audioEngine.stopAll()
        super.onCleared()
    }
}
