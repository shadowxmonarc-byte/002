package com.companion.zero02.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mood
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.companion.zero02.data.ChatMessage
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.VoiceCallState
import com.companion.zero02.ui.theme.Zero02Colors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ChatOrderedExpressions = listOf(
    FacialExpression.HAPPY,
    FacialExpression.EXCITED,
    FacialExpression.SHY,
    FacialExpression.SURPRISED,
    FacialExpression.SAD,
    FacialExpression.ANGRY,
    FacialExpression.CONFUSED,
    FacialExpression.NEUTRAL
)

@Composable
fun ChatOverlay(
    messages: List<ChatMessage>,
    isGenerating: Boolean,
    chatError: String?,
    currentExpression: FacialExpression,
    currentMood: ConversationMood,
    voiceState: VoiceCallState,
    isScreenSharing: Boolean,
    onSelectExpression: (FacialExpression) -> Unit,
    onSendMessage: (String) -> Unit,
    onRetryMessage: (String) -> Unit = {},
    onClearHistory: () -> Unit,
    onToggleVoiceCall: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onPickGlb: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitchToVoiceStage: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var exprDrawerOpen by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val isKeyboardOpen = WindowInsets.ime.getBottom(density) > 120

    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    fun submitDraft() {
        val trimmed = draft.trim()
        if (trimmed.isNotEmpty() && !isGenerating) {
            onSendMessage(trimmed)
            draft = ""
        }
    }

    val isInCall = voiceState != VoiceCallState.DISCONNECTED && voiceState != VoiceCallState.ERROR
    val subtitleText = when {
        voiceState == VoiceCallState.SPEAKING -> "Speaking live..."
        voiceState == VoiceCallState.LISTENING -> "Listening..."
        isGenerating -> "Typing..."
        isScreenSharing -> "Screen context active"
        else -> currentMood.subtitle
    }

    val lowerScrimColor = when (currentMood) {
        ConversationMood.HAPPY -> Color(0xE81B1206)
        ConversationMood.ROMANTIC -> Color(0xEC1A0A24)
        ConversationMood.SAD -> Color(0xF0060E1B)
        ConversationMood.EXCITED -> Color(0xEC1C0B26)
        ConversationMood.SURPRISED -> Color(0xEA091524)
        ConversationMood.ANGRY -> Color(0xEC1B070C)
        ConversationMood.CALM -> Color(0xEB07101F)
        ConversationMood.NORMAL -> Color(0xEB070910)
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Top Translucent Companion Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xD8070911), Color(0x88070911), Color.Transparent)
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = onSwitchToVoiceStage,
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "Back to 3D Stage",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF7C3AED), Color(0xFFEC4899))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "002",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "002",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1
                    )
                    Text(
                        text = subtitleText,
                        fontSize = 11.sp,
                        color = Color(0xCCCBD5E1),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    onClick = onToggleScreenShare,
                    shape = CircleShape,
                    color = if (isScreenSharing) {
                        Color(0x4010B981)
                    } else {
                        Color.White.copy(alpha = 0.08f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isScreenSharing) Color(0x8834D399) else Color.White.copy(alpha = 0.12f)
                    ),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isScreenSharing) {
                                Icons.Rounded.StopScreenShare
                            } else {
                                Icons.Rounded.ScreenShare
                            },
                            contentDescription = if (isScreenSharing) "Stop Sharing" else "Share Screen",
                            tint = if (isScreenSharing) Color(0xFFA7F3D0) else Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Surface(
                    onClick = onToggleVoiceCall,
                    shape = CircleShape,
                    color = if (isInCall) {
                        Zero02Colors.RoseAccent
                    } else {
                        Color.White.copy(alpha = 0.08f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isInCall) Zero02Colors.RoseGlow else Color.White.copy(alpha = 0.12f)
                    ),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isInCall) Icons.Rounded.CallEnd else Icons.Rounded.Call,
                            contentDescription = if (isInCall) "End Voice Call" else "Call 002",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onClearHistory,
                    enabled = messages.isNotEmpty(),
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = "Clear Chat History",
                        tint = if (messages.isNotEmpty()) {
                            Color(0xFFE2E8F0)
                        } else {
                            Color(0x55CBD5E1)
                        },
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            // Open upper viewport keeps 002's face in upper-middle completely visible and touch-rotatable
            Spacer(modifier = Modifier.weight(1f))

            // Lower Translucent Chat Overlay + Mood Scrim
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                lowerScrimColor.copy(alpha = 0.56f),
                                lowerScrimColor
                            )
                        )
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                ) {
                    if (chatError != null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xCC2B1218),
                            border = BorderStroke(1.dp, Zero02Colors.RoseAccent.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = chatError,
                                    color = Color(0xFFFECDD3),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chatError.contains("Settings", ignoreCase = true) ||
                                    chatError.contains("Backend", ignoreCase = true) ||
                                    chatError.contains("URL", ignoreCase = true) ||
                                    chatError.contains("host", ignoreCase = true) ||
                                    chatError.contains("10.0.2.2") ||
                                    chatError.contains("localhost", ignoreCase = true) ||
                                    chatError.contains("Cannot reach", ignoreCase = true)
                                ) {
                                    TextButton(onClick = onOpenSettings) {
                                        Text(
                                            text = "Settings",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                TextButton(onClick = onDismissError) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss error",
                                        tint = Color(0xFFFECDD3),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Bounded Scrollable Chat Bubbles
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = if (isKeyboardOpen) 210.dp else 285.dp),
                        contentPadding = PaddingValues(top = 18.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (messages.isEmpty()) {
                            item {
                                Surface(
                                    modifier = Modifier.widthIn(max = 270.dp),
                                    shape = RoundedCornerShape(18.dp),
                                    color = Color(0xB0101422),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                                ) {
                                    Text(
                                        text = "Hi! Main 002 hoon — English, Hindi ya Hinglish me kuch bhi baat karo. Meri mood aur expressions tumhari baaton ke saath react karengi ✨",
                                        color = Color(0xFFE2E8F0),
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        } else {
                            items(messages, key = { it.id }) { msg ->
                                ChatMessageBubble(
                                    message = msg,
                                    onRetry = { onRetryMessage(msg.id) }
                                )
                            }
                        }
                    }

                    // Bottom Pill Composer Row (+, Input + Smile, Send)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = if (isKeyboardOpen) 8.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = onPickGlb,
                            shape = CircleShape,
                            color = Color(0xD8141928),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f)),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Select 3D Model",
                                    tint = Color(0xFFE2E8F0),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                            shape = RoundedCornerShape(24.dp),
                            color = Color(0xD4121726),
                            border = BorderStroke(
                                1.dp,
                                if (draft.isNotBlank()) {
                                    Color(0xAA8B5CF6)
                                } else {
                                    Color.White.copy(alpha = 0.16f)
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 15.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (draft.isEmpty()) {
                                        Text(
                                            text = "Type a message...",
                                            color = Color(0xFF94A3B8),
                                            fontSize = 14.sp
                                        )
                                    }
                                    BasicTextField(
                                        value = draft,
                                        onValueChange = { draft = it },
                                        textStyle = TextStyle(
                                            color = Color.White,
                                            fontSize = 14.sp
                                        ),
                                        cursorBrush = SolidColor(Color(0xFFA78BFA)),
                                        maxLines = 3,
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(onSend = { submitDraft() }),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onPreviewKeyEvent { keyEvent ->
                                                if (keyEvent.key == Key.Enter &&
                                                    keyEvent.type == KeyEventType.KeyDown &&
                                                    !keyEvent.isShiftPressed
                                                ) {
                                                    submitDraft()
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                    )
                                }

                                IconButton(
                                    onClick = { exprDrawerOpen = !exprDrawerOpen },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Mood,
                                        contentDescription = "Expression Presets",
                                        tint = if (exprDrawerOpen) Color(0xFFC4B5FD) else Color(0xFFCBD5E1),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        Surface(
                            onClick = { submitDraft() },
                            enabled = draft.isNotBlank() && !isGenerating,
                            shape = CircleShape,
                            color = if (draft.isNotBlank() && !isGenerating) {
                                Color(0xFF7C3AED)
                            } else {
                                Color(0xB81E2438)
                            },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = "Send Message",
                                    tint = if (draft.isNotBlank() && !isGenerating) {
                                        Color.White
                                    } else {
                                        Color(0xFF94A3B8)
                                    },
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }

                    // Slim Bottom Bar (Chat · Voice · Settings)
                    if (!isKeyboardOpen) {
                        HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChatBottomNavItem(
                                icon = Icons.Rounded.ChatBubbleOutline,
                                label = "Chat",
                                active = true,
                                onClick = {}
                            )
                            ChatBottomNavItem(
                                icon = Icons.Rounded.GraphicEq,
                                label = if (isInCall) "Live Voice" else "Voice",
                                active = isInCall,
                                activeColor = Zero02Colors.RoseGlow,
                                onClick = onSwitchToVoiceStage
                            )
                            ChatBottomNavItem(
                                icon = Icons.Rounded.Settings,
                                label = "Settings",
                                active = false,
                                onClick = onOpenSettings
                            )
                        }
                    }
                }
            }
        }

        // Collapsible Bottom-Right Vertical Expression Menu (mirrored from concept layout)
        AnimatedVisibility(
            visible = exprDrawerOpen,
            enter = fadeIn(tween(150)) + slideInVertically(initialOffsetY = { it / 4 }),
            exit = fadeOut(tween(120)) + slideOutVertically(targetOffsetY = { it / 4 }),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .imePadding()
                .padding(end = 14.dp, bottom = if (isKeyboardOpen) 62.dp else 112.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xE6101424),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                shadowElevation = 14.dp
            ) {
                Column(
                    modifier = Modifier
                        .width(142.dp)
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    ChatOrderedExpressions.forEach { expr ->
                        val active = expr == currentExpression
                        val label = if (expr == FacialExpression.NEUTRAL) "Neutral" else expr.label
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (active) Color(0xBF7C3AED) else Color.Transparent
                                )
                                .clickable {
                                    onSelectExpression(expr)
                                    exprDrawerOpen = false
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(text = expr.emoji, fontSize = 13.sp)
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) Color.White else Color(0xFFE2E8F0)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBottomNavItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color = Color(0xFFC4B5FD),
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) activeColor else Color(0xFFCBD5E1),
            modifier = Modifier.size(19.dp)
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) activeColor else Color(0xFFCBD5E1)
        )
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessage,
    onRetry: () -> Unit = {}
) {
    val alignment = if (message.isUser) Alignment.End else Alignment.Start
    val bubbleColor = when {
        message.isUser && message.isFailed -> Color(0xCC4C1D24)
        message.isUser -> Color(0xAD6D28D9)
        else -> Color(0xB8111523)
    }
    val borderColor = when {
        message.isUser && message.isFailed -> Zero02Colors.RoseAccent.copy(alpha = 0.7f)
        message.isUser -> Color(0x55C4B5FD)
        else -> Color.White.copy(alpha = 0.14f)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 285.dp)
                .then(if (message.isFailed && message.isUser) Modifier.clickable { onRetry() } else Modifier),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (message.isUser) 18.dp else 4.dp,
                bottomEnd = if (message.isUser) 4.dp else 18.dp
            ),
            color = bubbleColor,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                if (message.isStreaming && message.text.isBlank()) {
                    TypingDotsIndicator()
                } else {
                    Text(
                        text = message.text,
                        color = Color.White,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.isFailed && message.isUser) {
                        Text(
                            text = "Not sent · Tap to retry",
                            fontSize = 10.sp,
                            color = Color(0xFFFECDD3),
                            fontWeight = FontWeight.Medium
                        )
                    } else if (message.source == "voice") {
                        Text(
                            text = "Voice ·",
                            fontSize = 10.sp,
                            color = Zero02Colors.CyanGlow,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Text(
                        text = formatTime(message.timestampMillis),
                        fontSize = 10.sp,
                        color = Color(0xBBCBD5E1)
                    )
                }
            }
        }
    }
}

@Composable
private fun TypingDotsIndicator() {
    val transition = rememberInfiniteTransition(label = "typing")
    val alpha1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse),
        label = "d1"
    )
    val alpha2 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(550, delayMillis = 160), RepeatMode.Reverse),
        label = "d2"
    )
    val alpha3 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(550, delayMillis = 320), RepeatMode.Reverse),
        label = "d3"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(vertical = 3.dp)
    ) {
        listOf(alpha1, alpha2, alpha3).forEach { a ->
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .alpha(a)
                    .background(Color(0xFFA78BFA), CircleShape)
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "002 is typing...",
            fontSize = 12.sp,
            color = Color(0xFFCBD5E1)
        )
    }
}

private fun formatTime(millis: Long): String {
    val formatter = SimpleDateFormat("h:mm a", Locale.getDefault())
    return formatter.format(Date(millis))
}
