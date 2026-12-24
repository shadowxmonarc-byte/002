package com.companion.zero02.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.companion.zero02.data.AnimationTrack
import com.companion.zero02.data.CompanionMode
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.VoiceCallState
import com.companion.zero02.ui.components.CharacterStage
import com.companion.zero02.ui.components.ChatOverlay
import com.companion.zero02.ui.components.ScreenShareConsentDialog
import com.companion.zero02.ui.components.SettingsSheet
import com.companion.zero02.ui.theme.Zero02Colors
import com.companion.zero02.ui.theme.Zero02Theme
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun Zero02App(
    viewModel: CompanionViewModel,
    onRequestVoiceCall: () -> Unit,
    onLaunchScreenShareConsent: () -> Unit,
    onLaunchGlbPicker: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val backendHealth by viewModel.backendHealth.collectAsStateWithLifecycle()
    val customGlbUri by viewModel.customGlbUri.collectAsStateWithLifecycle()
    val customGlbReloadToken by viewModel.customGlbReloadToken.collectAsStateWithLifecycle()

    val isChatMode = uiState.mode == CompanionMode.TEXT_CHAT

    Zero02Theme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0A0B10),
                            Color(0xFF10131F),
                            Color(0xFF090A0F)
                        )
                    )
                )
        ) {
            // Single persistent full-height Filament 3D Character Background (never recreated across mode/mood shifts)
            CharacterStage(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0f),
                customGlbUri = customGlbUri,
                customGlbReloadToken = customGlbReloadToken,
                voiceState = uiState.voiceState,
                audioLevel = uiState.audioLevel,
                currentExpression = uiState.currentExpression,
                currentMood = uiState.currentMood,
                chatMode = isChatMode,
                isTalking = uiState.isTalking,
                qualityPreset = uiState.settings.qualityPreset,
                idleAnimIndex = uiState.settings.idleAnimationIndex,
                speakingAnimIndex = uiState.settings.speakingReactionAnimationIndex,
                manualOverride = uiState.manualAnimationOverride,
                selectedAnimIndex = uiState.selectedAnimationIndex,
                characterStatus = uiState.characterStatus,
                onAnimationsDiscovered = { viewModel.onAnimationsDiscovered(it) },
                onAssetStatusChanged = { viewModel.onCharacterStatusChanged(it) },
                onPickGlb = onLaunchGlbPicker,
                onRetryLoad = { viewModel.retryCharacterLoad() },
                onDismissError = { viewModel.dismissCharacterError() }
            )

            // Non-blocking Mood Atmosphere Overlay (gentle glow motes or calm rain synced with mood)
            MoodAtmosphereOverlay(
                mood = uiState.currentMood,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0.5f)
            )

            // Full-Screen Chat Overlay layered directly over the persistent 3D character
            AnimatedVisibility(
                visible = isChatMode,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
            ) {
                ChatOverlay(
                    messages = uiState.chatMessages,
                    isGenerating = uiState.isChatGenerating,
                    chatError = uiState.chatError,
                    currentExpression = uiState.currentExpression,
                    currentMood = uiState.currentMood,
                    voiceState = uiState.voiceState,
                    isScreenSharing = uiState.isScreenSharing,
                    onSelectExpression = { viewModel.selectExpression(it, autoSettle = false) },
                    onSendMessage = { viewModel.sendChatMessage(it) },
                    onRetryMessage = { viewModel.retryMessage(it) },
                    onClearHistory = { viewModel.clearChatHistory() },
                    onToggleVoiceCall = {
                        when (uiState.voiceState) {
                            VoiceCallState.DISCONNECTED,
                            VoiceCallState.ERROR -> onRequestVoiceCall()
                            VoiceCallState.CONNECTING,
                            VoiceCallState.LISTENING,
                            VoiceCallState.SPEAKING -> viewModel.endVoiceCall()
                        }
                    },
                    onToggleScreenShare = {
                        if (uiState.isScreenSharing) {
                            viewModel.stopScreenSharing()
                        } else {
                            viewModel.openScreenShareConsent()
                        }
                    },
                    onPickGlb = onLaunchGlbPicker,
                    onOpenSettings = { viewModel.openSettings() },
                    onSwitchToVoiceStage = { viewModel.setMode(CompanionMode.STAGE_VOICE) },
                    onDismissError = { viewModel.dismissChatError() }
                )
            }

            // Full-Screen Stage & Live Voice Mode UI Chrome
            if (!isChatMode) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "002",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = Zero02Colors.TextPrimary
                            )
                            VoiceStateChip(
                                voiceState = uiState.voiceState,
                                isMuted = uiState.isMicMuted,
                                isTalking = uiState.isTalking,
                                expression = uiState.currentExpression
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (uiState.isScreenSharing) {
                                Surface(
                                    onClick = { viewModel.stopScreenSharing() },
                                    shape = RoundedCornerShape(18.dp),
                                    color = Color(0xFF7F1D1D),
                                    border = BorderStroke(1.dp, Zero02Colors.RoseAccent)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.StopScreenShare,
                                            contentDescription = "Stop Sharing",
                                            tint = Color.White,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = "Stop Sharing",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }

                            IconButton(onClick = { viewModel.openSettings() }) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = Zero02Colors.TextPrimary
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    if (uiState.voiceError != null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xCC2B1218),
                            border = BorderStroke(1.dp, Zero02Colors.RoseAccent.copy(alpha = 0.55f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = uiState.voiceError ?: "",
                                    color = Color(0xFFFECDD3),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                val vErr = uiState.voiceError.orEmpty()
                                if (vErr.contains("Settings", ignoreCase = true) ||
                                    vErr.contains("10.0.2.2") ||
                                    vErr.contains("Cannot reach", ignoreCase = true)
                                ) {
                                    TextButton(onClick = { viewModel.openSettings() }) {
                                        Text(
                                            text = "Settings",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                TextButton(onClick = { viewModel.dismissVoiceError() }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss",
                                        tint = Color(0xFFFECDD3),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    val activeCaption = uiState.liveOutputCaption.ifBlank { uiState.liveInputCaption }
                    if (activeCaption.isNotBlank() &&
                        (uiState.voiceState == VoiceCallState.LISTENING ||
                            uiState.voiceState == VoiceCallState.SPEAKING)
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = Zero02Colors.SurfaceDark.copy(alpha = 0.82f),
                            border = BorderStroke(1.dp, Zero02Colors.BorderSubtle)
                        ) {
                            Text(
                                text = activeCaption,
                                color = Zero02Colors.TextPrimary,
                                fontSize = 13.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    }

                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(FacialExpression.entries, key = { it.id }) { expr ->
                            val selected = uiState.currentExpression == expr
                            Surface(
                                onClick = { viewModel.selectExpression(expr, autoSettle = false) },
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) {
                                    Zero02Colors.RoseAccent.copy(alpha = 0.34f)
                                } else {
                                    Zero02Colors.SurfaceDark.copy(alpha = 0.78f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) Zero02Colors.RoseAccent else Zero02Colors.BorderSubtle
                                )
                            ) {
                                Text(
                                    text = "${expr.emoji} ${expr.label}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Zero02Colors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    if (uiState.animations.isNotEmpty()) {
                        AnimationSelectorRow(
                            tracks = uiState.animations,
                            manualOverride = uiState.manualAnimationOverride,
                            selectedIndex = uiState.selectedAnimationIndex,
                            onSelectAuto = { viewModel.enableAutoAnimationMode() },
                            onSelectTrack = { viewModel.selectManualAnimation(it) }
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    VoiceControlDock(
                        voiceState = uiState.voiceState,
                        isMicMuted = uiState.isMicMuted,
                        isScreenSharing = uiState.isScreenSharing,
                        audioLevel = uiState.audioLevel,
                        onOpenChat = { viewModel.setMode(CompanionMode.TEXT_CHAT) },
                        onMicAction = {
                            when (uiState.voiceState) {
                                VoiceCallState.DISCONNECTED,
                                VoiceCallState.ERROR -> onRequestVoiceCall()
                                VoiceCallState.CONNECTING -> viewModel.endVoiceCall()
                                VoiceCallState.LISTENING,
                                VoiceCallState.SPEAKING -> viewModel.toggleMicMute()
                            }
                        },
                        onEndCall = { viewModel.endVoiceCall() },
                        onScreenShareAction = {
                            if (uiState.isScreenSharing) {
                                viewModel.stopScreenSharing()
                            } else {
                                viewModel.openScreenShareConsent()
                            }
                        }
                    )
                }
            }
        }

        if (uiState.showScreenShareConsentDialog) {
            ScreenShareConsentDialog(
                onConfirm = {
                    viewModel.dismissScreenShareConsent()
                    onLaunchScreenShareConsent()
                },
                onDismiss = { viewModel.dismissScreenShareConsent() }
            )
        }

        if (uiState.showSettingsSheet) {
            SettingsSheet(
                settings = uiState.settings,
                availableVoices = uiState.availableVoices,
                animations = uiState.animations,
                characterStatus = uiState.characterStatus,
                backendHealth = backendHealth,
                hasCustomGlb = customGlbUri != null,
                onSaveSettings = { viewModel.updateSettings(it) },
                onPickGlb = onLaunchGlbPicker,
                onResetBundledGlb = { viewModel.clearCustomGlb() },
                onTestConnection = { viewModel.refreshBackendData() },
                onDismiss = { viewModel.closeSettings() }
            )
        }
    }
}

private data class MoodParticleSeed(
    val nx: Float,
    val ny: Float,
    val radius: Float,
    val speed: Float,
    val phase: Float
)

@Composable
private fun MoodAtmosphereOverlay(
    mood: ConversationMood,
    modifier: Modifier = Modifier
) {
    val seeds = remember {
        List(32) { i ->
            val f = (i + 1).toFloat()
            MoodParticleSeed(
                nx = ((i * 37 + 13) % 100) / 100f,
                ny = ((i * 53 + 29) % 100) / 100f,
                radius = 2.2f + (i % 4) * 1.4f,
                speed = 0.25f + (i % 5) * 0.14f,
                phase = f * 0.7f
            )
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "moodAtmosphere")
    val progress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing)
        ),
        label = "moodPhase"
    )

    val (particleColor, particleAlpha) = when (mood) {
        ConversationMood.HAPPY -> Color(0xFFFDE047) to 0.32f
        ConversationMood.ROMANTIC -> Color(0xFFF472B6) to 0.34f
        ConversationMood.SAD -> Color(0xFF93C5FD) to 0.28f
        ConversationMood.EXCITED -> Color(0xFFFEF08A) to 0.36f
        ConversationMood.SURPRISED -> Color(0xFFBAE6FD) to 0.24f
        ConversationMood.ANGRY -> Color(0xFFF87171) to 0.20f
        ConversationMood.CALM -> Color(0xFF93C5FD) to 0.18f
        ConversationMood.NORMAL -> Color(0xFFCBD5E1) to 0.10f
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val isRain = mood == ConversationMood.SAD

        for (p in seeds) {
            val drift = (progress * p.speed + p.phase) % 1f
            val yFrac = if (isRain) {
                (p.ny + drift * 2.2f) % 1f
            } else {
                (1f + p.ny - drift) % 1f
            }
            val x = p.nx * w + sin(drift * 6.283f + p.phase) * if (isRain) 4f else 18f
            val y = yFrac * h

            if (isRain) {
                drawLine(
                    color = particleColor.copy(alpha = particleAlpha),
                    start = Offset(x, y),
                    end = Offset(x - 3f, y + p.radius * 4.2f),
                    strokeWidth = 1.6f
                )
            } else {
                val pulse = 0.65f + 0.35f * cos(drift * 6.283f + p.phase)
                drawCircle(
                    color = particleColor.copy(alpha = particleAlpha * pulse),
                    radius = p.radius * 2.1f,
                    center = Offset(x, y)
                )
            }
        }
    }
}

@Composable
private fun VoiceStateChip(
    voiceState: VoiceCallState,
    isMuted: Boolean,
    isTalking: Boolean,
    expression: FacialExpression
) {
    val (label, dotColor) = when {
        voiceState == VoiceCallState.SPEAKING -> "Speaking" to Zero02Colors.RoseGlow
        isTalking -> "Replying" to Zero02Colors.RoseGlow
        voiceState == VoiceCallState.LISTENING && isMuted -> "Muted" to Color(0xFFF59E0B)
        voiceState == VoiceCallState.LISTENING -> "Listening" to Zero02Colors.CyanGlow
        voiceState == VoiceCallState.CONNECTING -> "Connecting" to Zero02Colors.BlueAccent
        voiceState == VoiceCallState.ERROR -> "Attention" to Zero02Colors.RoseAccent
        else -> "Standby" to Zero02Colors.TextMuted
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Zero02Colors.SurfaceElevated.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, Zero02Colors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape)
            )
            Text(
                text = if (expression != FacialExpression.NEUTRAL) {
                    "$label · ${expression.emoji} ${expression.label}"
                } else {
                    label
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = Zero02Colors.TextPrimary
            )
        }
    }
}

@Composable
private fun AnimationSelectorRow(
    tracks: List<AnimationTrack>,
    manualOverride: Boolean,
    selectedIndex: Int,
    onSelectAuto: () -> Unit,
    onSelectTrack: (Int) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Surface(
                onClick = onSelectAuto,
                shape = RoundedCornerShape(16.dp),
                color = if (!manualOverride) Zero02Colors.RoseAccent.copy(alpha = 0.28f) else Zero02Colors.SurfaceDark.copy(alpha = 0.78f),
                border = BorderStroke(
                    1.dp,
                    if (!manualOverride) Zero02Colors.RoseAccent else Zero02Colors.BorderSubtle
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (!manualOverride) Zero02Colors.RoseGlow else Zero02Colors.TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Auto",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Zero02Colors.TextPrimary
                    )
                }
            }
        }

        items(tracks, key = { it.index }) { track ->
            val selected = manualOverride && selectedIndex == track.index
            Surface(
                onClick = { onSelectTrack(track.index) },
                shape = RoundedCornerShape(16.dp),
                color = if (selected) Zero02Colors.BlueAccent.copy(alpha = 0.28f) else Zero02Colors.SurfaceDark.copy(alpha = 0.78f),
                border = BorderStroke(
                    1.dp,
                    if (selected) Zero02Colors.BlueAccent else Zero02Colors.BorderSubtle
                )
            ) {
                Text(
                    text = track.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Zero02Colors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun VoiceControlDock(
    voiceState: VoiceCallState,
    isMicMuted: Boolean,
    isScreenSharing: Boolean,
    audioLevel: Float,
    onOpenChat: () -> Unit,
    onMicAction: () -> Unit,
    onEndCall: () -> Unit,
    onScreenShareAction: () -> Unit
) {
    val isInCall = voiceState == VoiceCallState.LISTENING ||
        voiceState == VoiceCallState.SPEAKING ||
        voiceState == VoiceCallState.CONNECTING

    val auraScale by animateFloatAsState(
        targetValue = if (voiceState == VoiceCallState.SPEAKING) 1f + audioLevel * 0.22f else 1f,
        animationSpec = tween(120),
        label = "micAura"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        shape = RoundedCornerShape(28.dp),
        color = Zero02Colors.SurfaceDark.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, Zero02Colors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            DockIconButton(
                icon = Icons.Rounded.ChatBubbleOutline,
                label = "Chat",
                active = false,
                onClick = onOpenChat
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isInCall) {
                        Box(
                            modifier = Modifier
                                .size((68f * auraScale).dp)
                                .background(
                                    color = when {
                                        voiceState == VoiceCallState.SPEAKING ->
                                            Zero02Colors.RoseAccent.copy(alpha = 0.28f)
                                        isMicMuted -> Color(0x33F59E0B)
                                        else -> Zero02Colors.CyanGlow.copy(alpha = 0.24f)
                                    },
                                    shape = CircleShape
                                )
                        )
                    }

                    Surface(
                        onClick = onMicAction,
                        shape = CircleShape,
                        color = if (isMicMuted) Color(0xFF334155) else Zero02Colors.RoseAccent,
                        shadowElevation = 8.dp,
                        modifier = Modifier.size(58.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = if (isInCall) "Toggle Mute" else "Start Voice Call",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }

                if (isInCall) {
                    Surface(
                        onClick = onEndCall,
                        shape = CircleShape,
                        color = Color(0xFF7F1D1D),
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.CallEnd,
                                contentDescription = "End Voice Call",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            DockIconButton(
                icon = if (isScreenSharing) Icons.Rounded.StopScreenShare else Icons.Rounded.ScreenShare,
                label = if (isScreenSharing) "Stop" else "Screen",
                active = isScreenSharing,
                onClick = onScreenShareAction
            )
        }
    }
}

@Composable
private fun DockIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) Zero02Colors.RoseGlow else Zero02Colors.TextPrimary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = if (active) Zero02Colors.RoseGlow else Zero02Colors.TextMuted
        )
    }
}
