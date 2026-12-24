package com.companion.zero02.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.companion.zero02.data.AnimationTrack
import com.companion.zero02.data.CharacterAssetStatus
import com.companion.zero02.data.CompanionSettings
import com.companion.zero02.data.RenderQualityPreset
import com.companion.zero02.data.VoiceOption
import com.companion.zero02.network.BackendHealth
import com.companion.zero02.network.CompanionApiClient
import com.companion.zero02.ui.theme.Zero02Colors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    settings: CompanionSettings,
    availableVoices: List<VoiceOption>,
    animations: List<AnimationTrack>,
    characterStatus: CharacterAssetStatus,
    backendHealth: BackendHealth?,
    hasCustomGlb: Boolean,
    onSaveSettings: (CompanionSettings) -> Unit,
    onPickGlb: () -> Unit,
    onResetBundledGlb: () -> Unit,
    onTestConnection: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var backendUrl by remember(settings.backendUrl) { mutableStateOf(settings.backendUrl) }
    var persona by remember(settings.personaInstruction) { mutableStateOf(settings.personaInstruction) }
    var selectedVoice by remember(settings.selectedVoice) { mutableStateOf(settings.selectedVoice) }
    var quality by remember(settings.qualityPreset) { mutableStateOf(settings.qualityPreset) }
    var idleAnim by remember(settings.idleAnimationIndex) { mutableStateOf(settings.idleAnimationIndex) }
    var speakAnim by remember(settings.speakingReactionAnimationIndex) {
        mutableStateOf(settings.speakingReactionAnimationIndex)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Zero02Colors.SurfaceDark,
        contentColor = Zero02Colors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "002 Settings",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = Zero02Colors.TextPrimary
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close Settings")
                }
            }

            // 3D Character GLB Asset Section
            SectionLabel("3D Character Asset")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Zero02Colors.SurfaceElevated,
                border = BorderStroke(1.dp, Zero02Colors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = when {
                            characterStatus.isLoading -> characterStatus.progressMessage
                                ?: "Loading ${characterStatus.sourceLabel}..."
                            characterStatus.errorMessage != null -> characterStatus.errorMessage
                            characterStatus.isLoaded -> "Loaded: ${characterStatus.sourceLabel}"
                            else -> "Ready: assets/002_character.glb"
                        },
                        fontSize = 13.sp,
                        color = when {
                            characterStatus.isLoading -> Zero02Colors.CyanGlow
                            characterStatus.errorMessage != null -> Zero02Colors.RoseGlow
                            characterStatus.isLoaded -> Zero02Colors.TextPrimary
                            else -> Zero02Colors.TextMuted
                        }
                    )
                    val caps = characterStatus.facialCapabilities
                    Text(
                        text = "Animations: ${animations.size} · Morph targets: ${caps.morphTargetCount} · Face bones: ${caps.facialBoneCount}",
                        fontSize = 12.sp,
                        color = Zero02Colors.TextMuted
                    )
                    Text(
                        text = "Rig Mode: ${caps.activeMode}",
                        fontSize = 12.sp,
                        color = Zero02Colors.TextPrimary
                    )
                    if (caps.missingControls.isNotEmpty()) {
                        Text(
                            text = "Missing GLB blendshapes: ${caps.missingControls.joinToString(", ")}",
                            fontSize = 11.sp,
                            color = Zero02Colors.RoseGlow,
                            lineHeight = 16.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                onPickGlb()
                                onDismiss()
                            },
                            enabled = !characterStatus.isLoading
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp)
                            )
                            Text(if (characterStatus.isLoading) "Loading..." else "Pick GLB")
                        }
                        if (hasCustomGlb) {
                            TextButton(onClick = onResetBundledGlb) {
                                Text("Use 002_character.glb", color = Zero02Colors.TextMuted)
                            }
                        }
                    }
                }
            }

            // Animation Mapping (Idle & Speaking Reaction)
            if (animations.isNotEmpty()) {
                SectionLabel("Animation Reactions")
                Text("Idle Animation", fontSize = 12.sp, color = Zero02Colors.TextMuted)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    animations.forEach { track ->
                        FilterChip(
                            selected = idleAnim == track.index,
                            onClick = { idleAnim = track.index },
                            label = { Text(track.name, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Zero02Colors.BlueAccent.copy(alpha = 0.25f),
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                Text("Speaking Reaction Animation", fontSize = 12.sp, color = Zero02Colors.TextMuted)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    animations.forEach { track ->
                        FilterChip(
                            selected = speakAnim == track.index,
                            onClick = { speakAnim = track.index },
                            label = { Text(track.name, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Zero02Colors.RoseAccent.copy(alpha = 0.28f),
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }

            HorizontalDivider(color = Zero02Colors.BorderSubtle)

            // Gemini Voice Selection
            SectionLabel("Gemini Live Voice")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableVoices.forEach { voice ->
                    FilterChip(
                        selected = selectedVoice == voice.id,
                        onClick = { selectedVoice = voice.id },
                        label = { Text(voice.displayName, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Zero02Colors.RoseAccent.copy(alpha = 0.28f),
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }

            // Persona Instruction
            OutlinedTextField(
                value = persona,
                onValueChange = { persona = it },
                label = { Text("Companion Persona (Optional)") },
                placeholder = { Text("e.g., Warm, witty, concise anime companion") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Zero02Colors.RoseAccent,
                    unfocusedBorderColor = Zero02Colors.BorderSubtle
                )
            )

            // Render Quality
            SectionLabel("3D Rendering Quality")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RenderQualityPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = quality == preset,
                        onClick = { quality = preset },
                        label = { Text(preset.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Zero02Colors.BlueAccent.copy(alpha = 0.25f),
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }

            HorizontalDivider(color = Zero02Colors.BorderSubtle)

            // Secure Backend Bridge URL
            SectionLabel("Secure Backend Bridge")
            val draftValidationError = CompanionApiClient.validationError(backendUrl)
            val isEmulator = remember { CompanionApiClient.isAndroidEmulator() }
            OutlinedTextField(
                value = backendUrl,
                onValueChange = { backendUrl = it },
                label = { Text("Backend URL") },
                isError = draftValidationError != null,
                placeholder = {
                    Text(if (isEmulator) "http://10.0.2.2:3000" else "https://your-deployed-server.run.app")
                },
                supportingText = {
                    Text(
                        text = draftValidationError ?: if (isEmulator) {
                            "Emulator detected: use http://10.0.2.2:3000 for local server or a deployed https:// URL."
                        } else {
                            "Real phone: enter a deployed https:// URL, or your PC's Wi-Fi IPv4 (4 numbers 0–255, e.g. http://192.168.1.50:3000). Do not use 10.0.2.2, localhost, or 'x'."
                        },
                        fontSize = 11.sp,
                        color = if (draftValidationError != null) Zero02Colors.RoseGlow else Zero02Colors.TextMuted,
                        lineHeight = 15.sp
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Zero02Colors.BlueAccent,
                    unfocusedBorderColor = Zero02Colors.BorderSubtle
                )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = draftValidationError ?: backendHealth?.message ?: "Not tested yet",
                    fontSize = 12.sp,
                    color = when {
                        draftValidationError != null -> Zero02Colors.RoseGlow
                        backendHealth == null -> Zero02Colors.TextMuted
                        backendHealth.ok && backendHealth.geminiConfigured -> Zero02Colors.EmeraldActive
                        else -> Zero02Colors.RoseGlow
                    },
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = draftValidationError == null,
                    onClick = {
                        onSaveSettings(
                            settings.copy(
                                backendUrl = CompanionApiClient.normalizeBackendUrl(backendUrl),
                                selectedVoice = selectedVoice,
                                personaInstruction = persona,
                                qualityPreset = quality,
                                idleAnimationIndex = idleAnim,
                                speakingReactionAnimationIndex = speakAnim
                            )
                        )
                        onTestConnection()
                    }
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    Text("Test")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                enabled = draftValidationError == null,
                onClick = {
                    onSaveSettings(
                        settings.copy(
                            backendUrl = CompanionApiClient.normalizeBackendUrl(backendUrl),
                            selectedVoice = selectedVoice,
                            personaInstruction = persona,
                            qualityPreset = quality,
                            idleAnimationIndex = idleAnim,
                            speakingReactionAnimationIndex = speakAnim
                        )
                    )
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Zero02Colors.RoseAccent)
            ) {
                Text("Save Settings", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = Zero02Colors.TextPrimary
    )
}
