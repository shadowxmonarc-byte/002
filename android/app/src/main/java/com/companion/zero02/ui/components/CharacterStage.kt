package com.companion.zero02.ui.components

import android.content.Context
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.companion.zero02.character.FilamentCharacterStage
import com.companion.zero02.data.AnimationTrack
import com.companion.zero02.data.CharacterAssetStatus
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.RenderQualityPreset
import com.companion.zero02.data.VoiceCallState
import com.companion.zero02.ui.theme.Zero02Colors
import com.google.android.filament.utils.Utils

private const val STAGE_GUARD_PREFS = "zero02_stage_guard"
private const val KEY_PENDING_STEP = "pending_step"

@Composable
fun CharacterStage(
    modifier: Modifier = Modifier,
    customGlbUri: Uri?,
    customGlbReloadToken: Int = 0,
    voiceState: VoiceCallState,
    audioLevel: Float,
    currentExpression: FacialExpression,
    currentMood: ConversationMood,
    chatMode: Boolean,
    isTalking: Boolean,
    qualityPreset: RenderQualityPreset,
    idleAnimIndex: Int,
    speakingAnimIndex: Int,
    manualOverride: Boolean,
    selectedAnimIndex: Int,
    characterStatus: CharacterAssetStatus,
    onAnimationsDiscovered: (List<AnimationTrack>) -> Unit,
    onAssetStatusChanged: (CharacterAssetStatus) -> Unit,
    onPickGlb: () -> Unit,
    onRetryLoad: () -> Unit = {},
    onDismissError: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val guardPrefs = remember {
        context.applicationContext.getSharedPreferences(STAGE_GUARD_PREFS, Context.MODE_PRIVATE)
    }

    var safeModeReason by remember {
        mutableStateOf(
            guardPrefs.getString(KEY_PENDING_STEP, null)?.let { step ->
                "3D Engine native crash at step: $step"
            }
        )
    }
    var stageRef by remember { mutableStateOf<FilamentCharacterStage?>(null) }

    Box(modifier = modifier) {
        if (safeModeReason == null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TextureView(ctx).also { textureView ->
                        try {
                            guardPrefs.edit().putString(KEY_PENDING_STEP, "UTILS_INIT").commit()
                            Utils.init()

                            guardPrefs.edit().putString(KEY_PENDING_STEP, "ENGINE_INIT").commit()
                            val stage = FilamentCharacterStage(
                                context = context.applicationContext,
                                textureView = textureView,
                                onAnimationsDiscovered = onAnimationsDiscovered,
                                onAssetStatusChanged = onAssetStatusChanged,
                                onStageStep = { step ->
                                    guardPrefs.edit().putString(KEY_PENDING_STEP, step).commit()
                                },
                                onFirstCharacterFrameRendered = {
                                    guardPrefs.edit().remove(KEY_PENDING_STEP).commit()
                                }
                            )

                            guardPrefs.edit().putString(KEY_PENDING_STEP, "STAGE_START").commit()
                            stageRef = stage
                            stage.start()
                        } catch (t: Throwable) {
                            guardPrefs.edit().remove(KEY_PENDING_STEP).commit()
                            safeModeReason = "3D Engine error: ${t.javaClass.simpleName}: ${t.message}"
                        }
                    }
                }
            )
        }

        DisposableEffect(lifecycleOwner, stageRef) {
            val stage = stageRef
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> stage?.start()
                    Lifecycle.Event.ON_PAUSE -> stage?.stop()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                try {
                    stage?.destroy()
                } catch (_: Throwable) {
                }
                if (stageRef === stage) {
                    stageRef = null
                }
            }
        }

        LaunchedEffect(stageRef, customGlbUri, customGlbReloadToken) {
            val stage = stageRef ?: return@LaunchedEffect
            if (customGlbUri != null) {
                stage.loadFromUri(customGlbUri)
            } else {
                stage.loadBundledCharacter()
            }
        }

        LaunchedEffect(stageRef, qualityPreset) {
            try {
                stageRef?.applyQualityPreset(qualityPreset)
            } catch (_: Throwable) {
            }
        }

        SideEffect {
            try {
                stageRef?.updatePlaybackState(
                    voiceState = voiceState,
                    audioLevel = audioLevel,
                    expression = currentExpression,
                    mood = currentMood,
                    chatMode = chatMode,
                    isTalking = isTalking,
                    idleIndex = idleAnimIndex,
                    speakingIndex = speakingAnimIndex,
                    manualOverride = manualOverride,
                    selectedIndex = selectedAnimIndex
                )
            } catch (_: Throwable) {
            }
        }

        // Safe Mode card if Filament crashed natively or threw an error
        val safeError = safeModeReason
        if (safeError != null && !chatMode) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                shape = RoundedCornerShape(20.dp),
                color = Zero02Colors.SurfaceDark.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, Zero02Colors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "3D Engine Safe Mode",
                        color = Zero02Colors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = safeError,
                        color = Zero02Colors.TextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = {
                            guardPrefs.edit().remove(KEY_PENDING_STEP).commit()
                            safeModeReason = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Zero02Colors.RoseAccent)
                    ) {
                        Text("Retry 3D Engine")
                    }
                }
            }
        } else if (!characterStatus.isLoading && !characterStatus.isLoaded && characterStatus.errorMessage != null && !chatMode) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                shape = RoundedCornerShape(20.dp),
                color = Zero02Colors.SurfaceDark.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, Zero02Colors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = if (characterStatus.isMissingBundledGlb) "Character GLB Required" else "Character Load Error",
                        color = Zero02Colors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = characterStatus.errorMessage,
                        color = Zero02Colors.TextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!characterStatus.isMissingBundledGlb) {
                            Button(
                                onClick = onRetryLoad,
                                colors = ButtonDefaults.buttonColors(containerColor = Zero02Colors.BlueAccent)
                            ) {
                                Text("Retry")
                            }
                        }
                        Button(
                            onClick = onPickGlb,
                            colors = ButtonDefaults.buttonColors(containerColor = Zero02Colors.RoseAccent)
                        ) {
                            Text("Pick GLB")
                        }
                    }
                }
            }
        }

        // Visible loading pill when optimizing/loading a GLB in either Stage or Chat mode
        if (characterStatus.isLoading) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 66.dp),
                shape = RoundedCornerShape(20.dp),
                color = Zero02Colors.SurfaceDark.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, Zero02Colors.BlueAccent.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = Zero02Colors.CyanGlow
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = characterStatus.progressMessage ?: "Loading ${characterStatus.sourceLabel}...",
                        color = Zero02Colors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else if (characterStatus.errorMessage != null && (chatMode || characterStatus.isLoaded)) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 66.dp, start = 18.dp, end = 18.dp),
                shape = RoundedCornerShape(14.dp),
                color = Zero02Colors.SurfaceDark.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, Zero02Colors.RoseAccent.copy(alpha = 0.6f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = characterStatus.errorMessage,
                        color = Zero02Colors.RoseGlow,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRetryLoad) {
                        Text("Retry", color = Zero02Colors.CyanGlow, fontSize = 12.sp)
                    }
                    TextButton(onClick = onDismissError) {
                        Text("OK", color = Zero02Colors.TextPrimary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
