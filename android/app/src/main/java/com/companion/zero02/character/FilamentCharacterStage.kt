```kotlin
package com.companion.zero02.character

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.opengl.Matrix
import android.view.Choreographer
import android.view.TextureView
import com.companion.zero02.data.AnimationTrack
import com.companion.zero02.data.CharacterAssetStatus
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.RenderQualityPreset
import com.companion.zero02.data.VoiceCallState
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.View
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Skybox
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.utils.ModelViewer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Google Filament 3D stage controller that loads the supplied GLB without altering
 * original materials, textures, skeleton, or animations, drives idle / speaking /
 * manual animations + lip-sync morph weights, dynamically adapts lighting/background
 * to conversation mood, and smoothly frames 002 for Stage vs Chat mode.
 */
class FilamentCharacterStage(
    private val context: Context,
    private val textureView: TextureView,
    private val onAnimationsDiscovered: (List<AnimationTrack>) -> Unit,
    private val onAssetStatusChanged: (CharacterAssetStatus) -> Unit
) {
    private data class MoodLightingSpec(
        val skyR: Float,
        val skyG: Float,
        val skyB: Float,
        val keyR: Float,
        val keyG: Float,
        val keyB: Float,
        val keyIntensity: Float,
        val fillR: Float,
        val fillG: Float,
        val fillB: Float,
        val fillIntensity: Float,
        val rimR: Float,
        val rimG: Float,
        val rimB: Float,
        val rimIntensity: Float
    )

    private data class RenderableBoundsInfo(
        val entity: Int,
        val name: String,
        val minX: Float,
        val minY: Float,
        val minZ: Float,
        val maxX: Float,
        val maxY: Float,
        val maxZ: Float,
        val diagonal: Float,
        val isNamedDome: Boolean
    )

    private val modelViewer = ModelViewer(
        textureView = textureView,
        engine = Engine.Builder().backend(Engine.Backend.OPENGL).build()
    )
    private val expressionController = FacialExpressionController()

    private val choreographer = Choreographer.getInstance()
    private var isRunning = false
    private var startTimeNanos = 0L
    private var lastFrameNanos = 0L

    private var keyLightEntity = 0
    private var fillLightEntity = 0
    private var rimLightEntity = 0
    private var indirectLight: IndirectLight? = null
    private var skybox: Skybox? = null

    private var voiceState: VoiceCallState = VoiceCallState.DISCONNECTED
    private var audioLevel: Float = 0f
    private var currentExpression: FacialExpression = FacialExpression.NEUTRAL
    private var currentMood: ConversationMood = ConversationMood.NORMAL
    private var isChatMode: Boolean = false
    private var isTalking: Boolean = false
    private var idleAnimIndex = 0
    private var speakingAnimIndex = 1
    private var manualOverride = false
    private var selectedAnimIndex = 0

    // Character bounds (isolated from oversized sky/backdrop dome meshes)
    private val envDomeEntities = mutableListOf<Int>()
    private var lastDomeChatState: Boolean? = null
    private var charCenterX = 0f
    private var charCenterY = 1f
    private var charCenterZ = 0f
    private var charMinY = 0f
    private var charHeight = 2f
    private var charSpan = 2f
    private var framingInitialized = false

    // Smoothed camera-framing parameters driven via asset.root transform
    private var chatModeBlend = 0f
    private var chatZoomBlend = 0f
    private var curScale = 1f
    private var curPivotY = 1f
    private var curOffsetY = 0f
    private val rootTransform = FloatArray(16)
    private val tempWorldMat = FloatArray(16)
    private val tempBox = Box()

    // Smoothed mood sky + 3-point light values
    private var curSkyR = 0.039f
    private var curSkyG = 0.043f
    private var curSkyB = 0.063f
    private var curKeyR = 1.0f
    private var curKeyG = 0.96f
    private var curKeyB = 0.92f
    private var curKeyInt = 85_000f
    private var curFillR = 0.75f
    private var curFillG = 0.85f
    private var curFillB = 1.0f
    private var curFillInt = 32_000f
    private var curRimR = 0.96f
    private var curRimG = 0.56f
    private var curRimB = 0.68f
    private var curRimInt = 42_000f

    init {
        configureStudioLighting()
        configureTouchInteraction()
    }

    private fun moodSpec(mood: ConversationMood): MoodLightingSpec = when (mood) {
        ConversationMood.NORMAL -> MoodLightingSpec(
            skyR = 0.043f, skyG = 0.049f, skyB = 0.075f,
            keyR = 1.00f, keyG = 0.96f, keyB = 0.92f, keyIntensity = 85_000f,
            fillR = 0.75f, fillG = 0.85f, fillB = 1.00f, fillIntensity = 32_000f,
            rimR = 0.74f, rimG = 0.82f, rimB = 1.00f, rimIntensity = 42_000f
        )
        ConversationMood.CALM -> MoodLightingSpec(
            skyR = 0.032f, skyG = 0.062f, skyB = 0.125f,
            keyR = 0.90f, keyG = 0.94f, keyB = 1.00f, keyIntensity = 78_000f,
            fillR = 0.58f, fillG = 0.78f, fillB = 1.00f, fillIntensity = 36_000f,
            rimR = 0.48f, rimG = 0.74f, rimB = 1.00f, rimIntensity = 48_000f
        )
        ConversationMood.HAPPY -> MoodLightingSpec(
            skyR = 0.095f, skyG = 0.068f, skyB = 0.032f,
            keyR = 1.00f, keyG = 0.92f, keyB = 0.74f, keyIntensity = 92_000f,
            fillR = 0.98f, fillG = 0.84f, fillB = 0.62f, fillIntensity = 36_000f,
            rimR = 1.00f, rimG = 0.80f, rimB = 0.36f, rimIntensity = 52_000f
        )
        ConversationMood.ROMANTIC -> MoodLightingSpec(
            skyR = 0.088f, skyG = 0.038f, skyB = 0.128f,
            keyR = 1.00f, keyG = 0.88f, keyB = 0.95f, keyIntensity = 86_000f,
            fillR = 0.92f, fillG = 0.66f, fillB = 0.98f, fillIntensity = 36_000f,
            rimR = 0.96f, rimG = 0.50f, rimB = 0.88f, rimIntensity = 56_000f
        )
        ConversationMood.SAD -> MoodLightingSpec(
            skyR = 0.025f, skyG = 0.052f, skyB = 0.105f,
            keyR = 0.78f, keyG = 0.88f, keyB = 1.00f, keyIntensity = 68_000f,
            fillR = 0.44f, fillG = 0.68f, fillB = 0.98f, fillIntensity = 32_000f,
            rimR = 0.34f, rimG = 0.72f, rimB = 1.00f, rimIntensity = 44_000f
        )
        ConversationMood.EXCITED -> MoodLightingSpec(
            skyR = 0.098f, skyG = 0.044f, skyB = 0.138f,
            keyR = 1.00f, keyG = 0.94f, keyB = 0.84f, keyIntensity = 94_000f,
            fillR = 1.00f, fillG = 0.74f, fillB = 0.86f, fillIntensity = 38_000f,
            rimR = 1.00f, rimG = 0.48f, rimB = 0.68f, rimIntensity = 58_000f
        )
        ConversationMood.SURPRISED -> MoodLightingSpec(
            skyR = 0.042f, skyG = 0.075f, skyB = 0.138f,
            keyR = 0.95f, keyG = 0.98f, keyB = 1.00f, keyIntensity = 90_000f,
            fillR = 0.62f, fillG = 0.86f, fillB = 1.00f, fillIntensity = 38_000f,
            rimR = 0.45f, rimG = 0.82f, rimB = 1.00f, rimIntensity = 54_000f
        )
        ConversationMood.ANGRY -> MoodLightingSpec(
            skyR = 0.092f, skyG = 0.028f, skyB = 0.042f,
            keyR = 1.00f, keyG = 0.84f, keyB = 0.84f, keyIntensity = 76_000f,
            fillR = 0.72f, fillG = 0.45f, fillB = 0.52f, fillIntensity = 28_000f,
            rimR = 0.96f, rimG = 0.28f, rimB = 0.30f, rimIntensity = 52_000f
        )
    }

    private fun configureStudioLighting() {
        val engine = modelViewer.engine
        val scene = modelViewer.scene
        val view = modelViewer.view
        view.setPostProcessingEnabled(false)
        view.setShadowingEnabled(false)
        view.setAntiAliasing(View.AntiAliasing.NONE)

        skybox = Skybox.Builder()
            .color(curSkyR, curSkyG, curSkyB, 1.0f)
            .build(engine)
        scene.skybox = skybox

        val sh = floatArrayOf(
            0.35f, 0.36f, 0.40f,
            0.05f, 0.06f, 0.09f,
            -0.02f, -0.02f, -0.01f,
            0.03f, 0.02f, 0.02f,
            0.01f, 0.01f, 0.01f,
            -0.01f, -0.01f, -0.01f,
            0.02f, 0.02f, 0.03f,
            0.00f, 0.00f, 0.00f,
            0.01f, 0.01f, 0.01f
        )
        indirectLight = IndirectLight.Builder()
            .irradiance(3, sh)
            .intensity(28_000f)
            .build(engine)
        scene.indirectLight = indirectLight

        keyLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(curKeyR, curKeyG, curKeyB)
            .intensity(curKeyInt)
            .direction(-0.45f, -0.75f, -0.48f)
            .castShadows(false)
            .build(engine, keyLightEntity)
        scene.addEntity(keyLightEntity)

        fillLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(curFillR, curFillG, curFillB)
            .intensity(curFillInt)
            .direction(0.65f, -0.35f, -0.55f)
            .castShadows(false)
            .build(engine, fillLightEntity)
        scene.addEntity(fillLightEntity)

        rimLightEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(curRimR, curRimG, curRimB)
            .intensity(curRimInt)
            .direction(0.15f, -0.25f, 0.92f)
            .castShadows(false)
            .build(engine, rimLightEntity)
        scene.addEntity(rimLightEntity)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun configureTouchInteraction() {
        textureView.setOnTouchListener { _, event ->
            modelViewer.onTouchEvent(event)
            true
        }
    }

    fun applyQualityPreset(preset: RenderQualityPreset) {
        modelViewer.view.setShadowingEnabled(preset == RenderQualityPreset.HIGH_FIDELITY)
    }

    fun updatePlaybackState(
        voiceState: VoiceCallState,
        audioLevel: Float,
        expression: FacialExpression,
        mood: ConversationMood,
        chatMode: Boolean,
        isTalking: Boolean,
        idleIndex: Int,
        speakingIndex: Int,
        manualOverride: Boolean,
        selectedIndex: Int
    ) {
        this.voiceState = voiceState
        this.audioLevel = audioLevel
        this.currentExpression = expression
        this.currentMood = mood
        this.isChatMode = chatMode
        this.isTalking = isTalking
        this.idleAnimIndex = idleIndex
        this.speakingAnimIndex = speakingIndex
        this.manualOverride = manualOverride
        this.selectedAnimIndex = selectedIndex
        syncEnvironmentDomeVisibility()
    }

    suspend fun loadBundledCharacter() {
        val label = "assets/002_character.glb"
        try {
            val buffer = withContext(Dispatchers.IO) {
                try {
                    readAssetToDirectBuffer("002_character.glb")
                } catch (_: FileNotFoundException) {
                    readAssetToDirectBuffer("models/character.glb")
                }
            }
            applyGlbBuffer(buffer, label)
        } catch (_: FileNotFoundException) {
            onAnimationsDiscovered(emptyList())
            onAssetStatusChanged(
                CharacterAssetStatus(
                    isLoaded = false,
                    isMissingBundledGlb = true,
                    sourceLabel = label,
                    errorMessage = "002_character.glb not found in app/src/main/assets/. Place your GLB at android/app/src/main/assets/002_character.glb."
                )
            )
        } catch (e: Exception) {
            onAnimationsDiscovered(emptyList())
            onAssetStatusChanged(
                CharacterAssetStatus(
                    isLoaded = false,
                    isMissingBundledGlb = false,
                    sourceLabel = label,
                    errorMessage = e.message ?: "Failed to load bundled 002_character.glb"
                )
            )
        }
    }

    suspend fun loadFromUri(uri: Uri) {
        val label = uri.lastPathSegment ?: "Picked GLB"
        try {
            val buffer = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    readStreamToDirectBuffer(stream)
                } ?: throw IllegalStateException("Cannot open selected GLB file.")
            }
            applyGlbBuffer(buffer, label)
        } catch (e: Exception) {
            onAssetStatusChanged(
                CharacterAssetStatus(
                    isLoaded = false,
                    isMissingBundledGlb = false,
                    sourceLabel = label,
                    errorMessage = e.message ?: "Unable to load selected GLB file."
                )
            )
        }
    }

    private fun applyGlbBuffer(directBuffer: ByteBuffer, sourceLabel: String) {
        modelViewer.loadModelGlb(directBuffer)

        val asset = modelViewer.asset
        val animator = modelViewer.animator
        if (animator != null && animator.animationCount > 0) {
            animator.applyAnimation(idleAnimIndex.coerceIn(0, animator.animationCount - 1), 0f)
            animator.updateBoneMatrices()
        }

        computeCharacterBounds(asset)
        framingInitialized = false
        lastDomeChatState = null
        syncEnvironmentDomeVisibility()
        applyRootFramingTransform(snapImmediate = true, deltaSeconds = 0.016f)

        expressionController.bindAsset(asset)

        val tracks = if (animator != null && animator.animationCount > 0) {
            (0 until animator.animationCount).map { idx ->
                val rawName = animator.getAnimationName(idx).orEmpty()
                AnimationTrack(
                    index = idx,
                    name = rawName.ifBlank { "Animation ${idx + 1}" },
                    durationSeconds = animator.getAnimationDuration(idx).coerceAtLeast(0.1f)
                )
            }
        } else {
            emptyList()
        }

        onAnimationsDiscovered(tracks)
        onAssetStatusChanged(
            CharacterAssetStatus(
                isLoaded = asset != null,
                isMissingBundledGlb = false,
                sourceLabel = sourceLabel,
                errorMessage = null,
                morphTargetsDetected = expressionController.capabilities.morphTargetCount,
                facialCapabilities = expressionController.capabilities
            )
        )
    }

    private fun computeCharacterBounds(asset: FilamentAsset?) {
        envDomeEntities.clear()
        if (asset == null) {
            charCenterX = 0f
            charCenterY = 1f
            charCenterZ = 0f
            charMinY = 0f
            charHeight = 2f
            charSpan = 2f
            return
        }

        val engine = modelViewer.engine
        val rm = engine.renderableManager
        val tm = engine.transformManager
        val domeRegex = Regex("^(coast|sky|dome|backdrop)", RegexOption.IGNORE_CASE)
        val entries = mutableListOf<RenderableBoundsInfo>()

        for (entity in asset.renderableEntities) {
            val rmInst = rm.getInstance(entity)
            if (rmInst == 0) continue

            rm.getAxisAlignedBoundingBox(rmInst, tempBox)
            val c = tempBox.center
            val h = tempBox.halfExtent

            val tmInst = tm.getInstance(entity)
            if (tmInst != 0) {
                tm.getWorldTransform(tmInst, tempWorldMat)
            } else {
                Matrix.setIdentityM(tempWorldMat, 0)
            }

            val wx = tempWorldMat[0] * c[0] + tempWorldMat[4] * c[1] + tempWorldMat[8] * c[2] + tempWorldMat[12]
            val wy = tempWorldMat[1] * c[0] + tempWorldMat[5] * c[1] + tempWorldMat[9] * c[2] + tempWorldMat[13]
            val wz = tempWorldMat[2] * c[0] + tempWorldMat[6] * c[1] + tempWorldMat[10] * c[2] + tempWorldMat[14]

            val ex = abs(tempWorldMat[0]) * h[0] + abs(tempWorldMat[4]) * h[1] + abs(tempWorldMat[8]) * h[2]
            val ey = abs(tempWorldMat[1]) * h[0] + abs(tempWorldMat[5]) * h[1] + abs(tempWorldMat[9]) * h[2]
            val ez = abs(tempWorldMat[2]) * h[0] + abs(tempWorldMat[6]) * h[1] + abs(tempWorldMat[10]) * h[2]

            val name = asset.getName(entity).orEmpty()
            val diag = hypot(hypot(ex * 2f, ey * 2f), ez * 2f)
            entries.add(
                RenderableBoundsInfo(
                    entity = entity,
                    name = name,
                    minX = wx - ex,
                    minY = wy - ey,
                    minZ = wz - ez,
                    maxX = wx + ex,
                    maxY = wy + ey,
                    maxZ = wz + ez,
                    diagonal = diag,
                    isNamedDome = domeRegex.containsMatchIn(name)
                )
            )
        }

        val coreCandidates = entries.filter { !it.isNamedDome }
        val sortedDiags = coreCandidates.map { it.diagonal }.sorted()
        val medianDiag = if (sortedDiags.isNotEmpty()) sortedDiags[sortedDiags.size / 2] else 1f
        val oversizedThreshold = (medianDiag * 8f).coerceAtLeast(12f)

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY

        for (info in entries) {
            val isDome = info.isNamedDome || info.diagonal > oversizedThreshold
            if (isDome) {
                envDomeEntities.add(info.entity)
            } else {
                minX = minOf(minX, info.minX)
                minY = minOf(minY, info.minY)
                minZ = minOf(minZ, info.minZ)
                maxX = maxOf(maxX, info.maxX)
                maxY = maxOf(maxY, info.maxY)
                maxZ = maxOf(maxZ, info.maxZ)
            }
        }

        if (!minX.isFinite() || !maxY.isFinite()) {
            val fallback = asset.boundingBox
            val fc = fallback.center
            val fh = fallback.halfExtent
            charCenterX = fc[0]
            charCenterY = fc[1]
            charCenterZ = fc[2]
            charMinY = fc[1] - fh[1]
            charHeight = (fh[1] * 2f).coerceAtLeast(0.2f)
            charSpan = maxOf(fh[0] * 2f, charHeight, fh[2] * 2f).coerceAtLeast(0.2f)
        } else {
            charCenterX = (minX + maxX) * 0.5f
            charCenterY = (minY + maxY) * 0.5f
            charCenterZ = (minZ + maxZ) * 0.5f
            charMinY = minY
            charHeight = (maxY - minY).coerceAtLeast(0.2f)
            charSpan = maxOf(maxX - minX, charHeight, maxZ - minZ).coerceAtLeast(0.2f)
        }
    }

    private fun syncEnvironmentDomeVisibility() {
        if (lastDomeChatState == isChatMode || envDomeEntities.isEmpty()) return
        lastDomeChatState = isChatMode
        val rm = modelViewer.engine.renderableManager
        val mask = if (isChatMode) 0x00 else 0x01
        for (entity in envDomeEntities) {
            val inst = rm.getInstance(entity)
            if (inst != 0) {
                rm.setLayerMask(inst, 0xFF, mask)
            }
        }
    }

    private fun applyRootFramingTransform(snapImmediate: Boolean, deltaSeconds: Float) {
        val asset = modelViewer.asset ?: return
        val tm = modelViewer.engine.transformManager
        val rootInst = tm.getInstan
