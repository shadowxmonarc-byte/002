package com.companion.zero02.character

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.opengl.Matrix
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import com.companion.zero02.data.AnimationTrack
import com.companion.zero02.data.CharacterAssetStatus
import com.companion.zero02.data.ConversationMood
import com.companion.zero02.data.FacialExpression
import com.companion.zero02.data.RenderQualityPreset
import com.companion.zero02.data.VoiceCallState
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Direct Google Filament 3D stage controller with explicit Engine / UiHelper / SwapChain
 * and gltfio ResourceLoader lifecycle management (replacing ModelViewer's implicit
 * detach-destroys-engine behavior).
 *
 * Loads 002_character.glb via GlbCompatibilityProcessor (splitting >255-bone skins and
 * capping >2K textures in cache without modifying the bundled asset), drives idle /
 * speaking / manual animations + subtle facial expressions, adapts lighting/background
 * to conversation mood, and smoothly frames 002 for Stage vs Chat mode.
 */
class FilamentCharacterStage(
    private val context: Context,
    private val textureView: TextureView,
    private val onAnimationsDiscovered: (List<AnimationTrack>) -> Unit,
    private val onAssetStatusChanged: (CharacterAssetStatus) -> Unit,
    private val onStageStep: (String) -> Unit = {},
    private val onFirstCharacterFrameRendered: () -> Unit = {}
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

    private val engine: Engine = Engine.create()
    private val renderer: Renderer = engine.createRenderer()
    private val scene: Scene = engine.createScene()
    private val view: View = engine.createView()
    private val cameraEntity: Int = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(cameraEntity)

    private val materialProvider = UbershaderProvider(engine)
    private val assetLoader = AssetLoader(engine, materialProvider, EntityManager.get())
    private val resourceLoader = ResourceLoader(engine, true)

    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val displayHelper = DisplayHelper(context)
    private var swapChain: SwapChain? = null
    private var isDisplayAttached = false

    private val expressionController = FacialExpressionController()
    private val choreographer = Choreographer.getInstance()

    private var isRunning = false
    private var isDestroyed = false
    private var startTimeNanos = 0L
    private var lastFrameNanos = 0L

    private var currentAsset: FilamentAsset? = null
    private var activeGlbBuffer: ByteBuffer? = null
    private var assetResourcesReady = false
    private var assetEntitiesAdded = false
    private var reportedFirstFrame = false
    private var lastActiveAnimIndex = -1
    @Volatile private var activeLoadId = 0
    private var pendingSourceLabel = "assets/002_character.glb"
    private var pendingTracks: List<AnimationTrack> = emptyList()
    private var lastAsyncProgress = -1f
    private var lastAsyncProgressNanos = 0L
    private var lastAsyncUiUpdateNanos = 0L
    private var syncFallbackAttempted = false
    private var renderReadyWaitStartNanos = 0L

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

    // Orbital touch camera parameters (safe pure-Kotlin state, no native Manipulator JNI)
    private var orbitYawDeg = 0f
    private var orbitPitchDeg = 2f
    private var orbitDistance = 3.65f
    private var isPinching = false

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
        configureSurfaceAndRenderer()
        configureStudioLighting()
        configureTouchInteraction()
    }

    private fun configureSurfaceAndRenderer() {
        view.scene = scene
        view.camera = camera
        camera.setExposure(16.0f, 1.0f / 125.0f, 100.0f)

        renderer.clearOptions = renderer.clearOptions.apply {
            clear = true
        }

        uiHelper.isOpaque = true
        uiHelper.renderCallback = object : UiHelper.RendererCallback {
            override fun onNativeWindowChanged(surface: Surface) {
                if (isDestroyed) return
                swapChain?.let {
                    engine.destroySwapChain(it)
                    swapChain = null
                }
                swapChain = engine.createSwapChain(surface)
                val display = textureView.display
                if (display != null) {
                    if (isDisplayAttached) {
                        displayHelper.detach()
                    }
                    displayHelper.attach(renderer, display)
                    isDisplayAttached = true
                }
            }

            override fun onDetachedFromSurface() {
                if (isDisplayAttached) {
                    displayHelper.detach()
                    isDisplayAttached = false
                }
                swapChain?.let {
                    engine.destroySwapChain(it)
                    engine.flushAndWait()
                    swapChain = null
                }
            }

            override fun onResized(width: Int, height: Int) {
                if (isDestroyed || width <= 0 || height <= 0) return
                view.viewport = Viewport(0, 0, width, height)
                val aspect = width.toDouble() / height.toDouble()
                camera.setProjection(45.0, aspect, 0.1, 100.0, Camera.Fov.VERTICAL)
            }
        }
        uiHelper.attachTo(textureView)
        updateCameraLookAt()
    }

    private fun updateCameraLookAt() {
        val yawRad = Math.toRadians(orbitYawDeg.toDouble())
        val pitchRad = Math.toRadians(orbitPitchDeg.toDouble())
        val d = orbitDistance.toDouble()
        val cosP = cos(pitchRad)
        val eyeX = d * cosP * sin(yawRad)
        val eyeY = d * sin(pitchRad)
        val eyeZ = d * cosP * cos(yawRad)
        camera.lookAt(
            eyeX, eyeY, eyeZ,
            0.0, 0.0, 0.0,
            0.0, 1.0, 0.0
        )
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
        view.isPostProcessingEnabled = false
        view.setShadowingEnabled(false)
        view.antiAliasing = View.AntiAliasing.NONE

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
        val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (isPinching || isDestroyed) return false
                    orbitYawDeg = (orbitYawDeg - distanceX * 0.22f).coerceIn(-160f, 160f)
                    orbitPitchDeg = (orbitPitchDeg + distanceY * 0.16f).coerceIn(-28f, 32f)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    orbitYawDeg = 0f
                    orbitPitchDeg = 2f
                    orbitDistance = 3.65f
                    return true
                }
            }
        )

        val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isPinching = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor.takeIf { it.isFinite() && it > 0.2f } ?: 1f
                    orbitDistance = (orbitDistance / factor).coerceIn(1.65f, 6.25f)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    isPinching = false
                }
            }
        )

        textureView.setOnTouchListener { _, event ->
            if (!isDestroyed) {
                scaleDetector.onTouchEvent(event)
                gestureDetector.onTouchEvent(event)
            }
            true
        }
    }

    fun applyQualityPreset(preset: RenderQualityPreset) {
        if (isDestroyed) return
        view.setShadowingEnabled(preset == RenderQualityPreset.HIGH_FIDELITY)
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
        if (isDestroyed) return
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
        if (isDestroyed) return
        val loadId = ++activeLoadId
        pendingSourceLabel = label
        onAssetStatusChanged(
            CharacterAssetStatus(
                isLoaded = currentAsset != null && assetEntitiesAdded,
                isLoading = true,
                sourceLabel = label,
                progressMessage = "Checking $label...",
                errorMessage = null
            )
        )
        try {
            onStageStep("GLB_PREPARE")
            val buffer = withTimeout(90_000L) {
                withContext(Dispatchers.IO) {
                    try {
                        GlbCompatibilityProcessor.loadAssetAsCompatibleGlbBuffer(
                            context = context,
                            assetPath = "002_character.glb",
                            onProgress = { msg ->
                                if (!isDestroyed && loadId == activeLoadId) {
                                    onAssetStatusChanged(
                                        CharacterAssetStatus(
                                            isLoaded = currentAsset != null && assetEntitiesAdded,
                                            isLoading = true,
                                            sourceLabel = label,
                                            progressMessage = msg,
                                            errorMessage = null
                                        )
                                    )
                                }
                            },
                            isCancelled = { isDestroyed || loadId != activeLoadId }
                        )
                    } catch (_: FileNotFoundException) {
                        GlbCompatibilityProcessor.loadAssetAsCompatibleGlbBuffer(
                            context = context,
                            assetPath = "models/character.glb",
                            onProgress = { msg ->
                                if (!isDestroyed && loadId == activeLoadId) {
                                    onAssetStatusChanged(
                                        CharacterAssetStatus(
                                            isLoaded = currentAsset != null && assetEntitiesAdded,
                                            isLoading = true,
                                            sourceLabel = label,
                                            progressMessage = msg,
                                            errorMessage = null
                                        )
                                    )
                                }
                            },
                            isCancelled = { isDestroyed || loadId != activeLoadId }
                        )
                    }
                }
            }
            if (isDestroyed || loadId != activeLoadId) {
                if (loadId == activeLoadId) {
                    onAssetStatusChanged(
                        CharacterAssetStatus(
                            isLoaded = false,
                            isLoading = false,
                            sourceLabel = label,
                            progressMessage = null
                        )
                    )
                }
                return
            }
            applyGlbBuffer(buffer, label)
        } catch (_: CancellationException) {
            if (!isDestroyed && loadId == activeLoadId) {
                onAssetStatusChanged(
                    CharacterAssetStatus(
                        isLoaded = currentAsset != null && assetEntitiesAdded,
                        isLoading = false,
                        sourceLabel = label,
                        progressMessage = null,
                        errorMessage = "Loading took too long or was cancelled. Tap Retry to load $label."
                    )
                )
            }
            onFirstCharacterFrameRendered()
        } catch (_: FileNotFoundException) {
            if (loadId != activeLoadId) return
            onAnimationsDiscovered(emptyList())
            onAssetStatusChanged(
                CharacterAssetStatus(
                    isLoaded = false,
                    isLoading = false,
                    isMissingBundledGlb = true,
                    sourceLabel = label,
                    progressMessage = null,
                    errorMessage = "002_character.glb not found in app/src/main/assets/. Place your GLB at android/app/src/main/assets/002_character.glb."
                )
            )
            onFirstCharacterFrameRendered()
        } catch (t: Throwable) {
            if (loadId != activeLoadId) return
            onAnimationsDiscovered(emptyList())
            onAssetStatusChanged(
                CharacterAssetStatus(
                    isLoaded = false,
                    isLoading = false,
                    isMissingBundledGlb = false,
                    sourceLabel = label,
                    progressMessage = null,
                    errorMessage = t.message ?: "Failed to load bundled 002_character.glb (${t.javaClass.simpleName})"
                )
            )
            onFirstCharacterFrameRendered()
        }
    }

    suspend fun loadFromUri(uri: Uri) {
        val label = uri.lastPathSegment ?: "Picked GLB"
        if (isDestroyed) return
        val loadId = ++activeLoadId
        pendingSourceLabel = label
        onAssetStatusChanged(
            CharacterAssetStatus(
                isLoaded = currentAsset != null && assetEntitiesAdded,
                isLoading = true,
                sourceLabel = label,
                progressMessage = "Opening $label...",
                errorMessage = null
            )
        )
        try {
            onStageStep("GLB_PREPARE")
            val buffer = withTimeout(90_000L) {
                withContext(Dispatchers.IO) {
                    GlbCompatibilityProcessor.loadUriAsCompatibleGlbBuffer(
                        context = context,
                        uri = uri,
                        onProgress = { msg ->
                            if (!isDestroyed && loadId == activeLoadId) {
                                onAssetStatusChanged(
                                    CharacterAssetStatus(
                                        isLoaded = currentAsset != null && assetEntitiesAdded,
                                        isLoading = true,
                                        sourceLabel = label,
                                        progressMessage = msg,
                                        errorMessage = null
                                    )
                                )
                            }
                        },
                        isCancelled = { isDestroyed || loadId != activeLoadId }
                    )
                }
            }
            if (isDestroyed || loadId != activeLoadId) return
            applyGlbBuffer(buffer, label)
        } catch (_: CancellationException) {
            if (!isDestroyed && loadId == activeLoadId) {
                onAssetStatusChanged(
                    CharacterAssetStatus(
                        isLoaded = currentAsset != null && assetEntitiesAdded,
                        isLoading = false,
                        sourceLabel = label,
                        progressMessage = null,
                        errorMessage = "Loading timed out or was cancelled for $label. Tap Retry."
                    )
                )
            }
            onFirstCharacterFrameRendered()
        } catch (t: Throwable) {
            if (loadId != activeLoadId) return
            onAssetStatusChanged(
                CharacterAssetStatus(
                    isLoaded = currentAsset != null && assetEntitiesAdded,
                    isLoading = false,
                    isMissingBundledGlb = false,
                    sourceLabel = label,
                    progressMessage = null,
                    errorMessage = t.message ?: "Unable to load selected GLB file (${t.javaClass.simpleName})."
                )
            )
            onFirstCharacterFrameRendered()
        }
    }

    private fun destroyCurrentAsset() {
        currentAsset?.let { prev ->
            if (assetEntitiesAdded) {
                scene.removeEntities(prev.entities)
                assetEntitiesAdded = false
            }
            assetLoader.destroyAsset(prev)
            currentAsset = null
        }
        assetResourcesReady = false
        activeGlbBuffer = null
        lastAsyncProgress = -1f
        lastAsyncProgressNanos = 0L
        syncFallbackAttempted = false
        renderReadyWaitStartNanos = 0L
    }

    private fun applyGlbBuffer(directBuffer: ByteBuffer, sourceLabel: String) {
        if (isDestroyed) return
        onStageStep("GLB_UPLOAD")
        onAssetStatusChanged(
            CharacterAssetStatus(
                isLoaded = false,
                isLoading = true,
                sourceLabel = sourceLabel,
                progressMessage = "Parsing 3D geometry...",
                errorMessage = null
            )
        )

        destroyCurrentAsset()
        reportedFirstFrame = false
        lastActiveAnimIndex = -1
        pendingSourceLabel = sourceLabel

        // Keep directBuffer strongly referenced until async ResourceLoader completes
        activeGlbBuffer = directBuffer
        val asset = assetLoader.createAsset(directBuffer)
            ?: throw IllegalStateException("Unable to parse 3D GLB geometry.")
        currentAsset = asset

        val asyncStarted = resourceLoader.asyncBeginLoad(asset)
        if (!asyncStarted) {
            resourceLoader.loadResources(asset)
            assetResourcesReady = true
            scene.addEntities(asset.entities)
            assetEntitiesAdded = true
            asset.releaseSourceData()
            activeGlbBuffer = null
        } else {
            lastAsyncProgress = 0f
            lastAsyncProgressNanos = System.nanoTime()
            lastAsyncUiUpdateNanos = 0L
            syncFallbackAttempted = false
        }

        val animator = asset.instance?.animator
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
        expressionController.captureRestPose(engine)

        pendingTracks = if (animator != null && animator.animationCount > 0) {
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

        onStageStep("FIRST_RENDER")
        onAnimationsDiscovered(pendingTracks)

        // Keep isLoading=true until textures finish uploading AND the first frame actually renders
        onAssetStatusChanged(
            CharacterAssetStatus(
                isLoaded = false,
                isLoading = true,
                isMissingBundledGlb = false,
                sourceLabel = sourceLabel,
                progressMessage = if (assetResourcesReady) "Rendering character..." else "Uploading textures...",
                errorMessage = null,
                morphTargetsDetected = expressionController.capabilities.morphTargetCount,
                facialCapabilities = expressionController.capabilities
            )
        )
    }

    private fun markCharacterVisible() {
        if (reportedFirstFrame) return
        reportedFirstFrame = true
        onFirstCharacterFrameRendered()
        onAssetStatusChanged(
            CharacterAssetStatus(
                isLoaded = true,
                isLoading = false,
                isMissingBundledGlb = false,
                sourceLabel = pendingSourceLabel,
                progressMessage = null,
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

            if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite() ||
                !ex.isFinite() || !ey.isFinite() || !ez.isFinite()
            ) {
                continue
            }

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
            charCenterX = fc[0].takeIf { it.isFinite() } ?: 0f
            charCenterY = fc[1].takeIf { it.isFinite() } ?: 1f
            charCenterZ = fc[2].takeIf { it.isFinite() } ?: 0f
            charMinY = charCenterY - (fh[1].takeIf { it.isFinite() } ?: 1f)
            charHeight = ((fh[1].takeIf { it.isFinite() } ?: 1f) * 2f).coerceAtLeast(0.2f)
            charSpan = maxOf(fh[0] * 2f, charHeight, fh[2] * 2f)
                .takeIf { it.isFinite() }?.coerceAtLeast(0.2f) ?: 2f
        } else {
            charCenterX = ((minX + maxX) * 0.5f).takeIf { it.isFinite() } ?: 0f
            charCenterY = ((minY + maxY) * 0.5f).takeIf { it.isFinite() } ?: 1f
            charCenterZ = ((minZ + maxZ) * 0.5f).takeIf { it.isFinite() } ?: 0f
            charMinY = minY.takeIf { it.isFinite() } ?: 0f
            charHeight = (maxY - minY).takeIf { it.isFinite() }?.coerceAtLeast(0.2f) ?: 2f
            charSpan = maxOf(maxX - minX, charHeight, maxZ - minZ)
                .takeIf { it.isFinite() }?.coerceAtLeast(0.2f) ?: 2f
        }
    }

    private fun syncEnvironmentDomeVisibility() {
        if (isDestroyed || lastDomeChatState == isChatMode || envDomeEntities.isEmpty()) return
        lastDomeChatState = isChatMode
        val rm = engine.renderableManager
        val mask = if (isChatMode) 0x00 else 0x01
        for (entity in envDomeEntities) {
            val inst = rm.getInstance(entity)
            if (inst != 0) {
                rm.setLayerMask(inst, 0xFF, mask)
            }
        }
    }

    private fun applyRootFramingTransform(snapImmediate: Boolean, deltaSeconds: Float) {
        val asset = currentAsset ?: return
        val tm = engine.transformManager
        val rootInst = tm.getInstance(asset.root)
        if (rootInst == 0) return

        val talkingOrEmoting = isTalking ||
            voiceState == VoiceCallState.SPEAKING ||
            currentExpression != FacialExpression.NEUTRAL

        val targetModeBlend = if (isChatMode) 1f else 0f
        val targetZoomBlend = if (isChatMode && talkingOrEmoting) 1f else 0f

        if (snapImmediate || !framingInitialized) {
            chatModeBlend = targetModeBlend
            chatZoomBlend = targetZoomBlend
            framingInitialized = true
        } else {
            val kMode = 1f - exp(-4.8f * deltaSeconds)
            val kZoom = 1f - exp(-3.4f * deltaSeconds)
            chatModeBlend += (targetModeBlend - chatModeBlend) * kMode
            chatZoomBlend += (targetZoomBlend - chatZoomBlend) * kZoom
        }

        // Stage: full-body + witch hat framed symmetrically
        val stageScale = 2.15f / charSpan.coerceAtLeast(0.2f)
        val stagePivotY = charCenterY
        val stageOffsetY = 0f

        // Chat calm: waist-up framing placing eyes/face in upper-middle (~32% from top) & hat uncropped
        val safeHeight = charHeight.coerceAtLeast(0.2f)
        val chatCalmScale = 4.60f / safeHeight
        val chatZoomScale = 5.45f / safeHeight
        val chatScale = chatCalmScale + (chatZoomScale - chatCalmScale) * chatZoomBlend
        val chatPivotY = charMinY + 0.78f * safeHeight
        val chatOffsetY = 0.48f + (0.42f - 0.48f) * chatZoomBlend

        curScale = (stageScale + (chatScale - stageScale) * chatModeBlend)
            .takeIf { it.isFinite() } ?: 1f
        curPivotY = (stagePivotY + (chatPivotY - stagePivotY) * chatModeBlend)
            .takeIf { it.isFinite() } ?: 1f
        curOffsetY = (stageOffsetY + (chatOffsetY - stageOffsetY) * chatModeBlend)
            .takeIf { it.isFinite() } ?: 0f

        Matrix.setIdentityM(rootTransform, 0)
        Matrix.translateM(rootTransform, 0, 0f, curOffsetY, 0f)
        Matrix.scaleM(rootTransform, 0, curScale, curScale, curScale)
        Matrix.translateM(rootTransform, 0, -charCenterX, -curPivotY, -charCenterZ)
        tm.setTransform(rootInst, rootTransform)
    }

    private fun updateMoodEnvironment(deltaSeconds: Float) {
        val target = moodSpec(currentMood)
        val k = 1f - exp(-2.8f * deltaSeconds)

        curSkyR += (target.skyR - curSkyR) * k
        curSkyG += (target.skyG - curSkyG) * k
        curSkyB += (target.skyB - curSkyB) * k
        curKeyR += (target.keyR - curKeyR) * k
        curKeyG += (target.keyG - curKeyG) * k
        curKeyB += (target.keyB - curKeyB) * k
        curKeyInt += (target.keyIntensity - curKeyInt) * k
        curFillR += (target.fillR - curFillR) * k
        curFillG += (target.fillG - curFillG) * k
        curFillB += (target.fillB - curFillB) * k
        curFillInt += (target.fillIntensity - curFillInt) * k
        curRimR += (target.rimR - curRimR) * k
        curRimG += (target.rimG - curRimG) * k
        curRimB += (target.rimB - curRimB) * k
        curRimInt += (target.rimIntensity - curRimInt) * k

        skybox?.setColor(curSkyR, curSkyG, curSkyB, 1.0f)

        val lm = engine.lightManager
        if (keyLightEntity != 0) {
            val inst = lm.getInstance(keyLightEntity)
            if (inst != 0) {
                lm.setColor(inst, curKeyR, curKeyG, curKeyB)
                lm.setIntensity(inst, curKeyInt)
            }
        }
        if (fillLightEntity != 0) {
            val inst = lm.getInstance(fillLightEntity)
            if (inst != 0) {
                lm.setColor(inst, curFillR, curFillG, curFillB)
                lm.setIntensity(inst, curFillInt)
            }
        }
        if (rimLightEntity != 0) {
            val inst = lm.getInstance(rimLightEntity)
            if (inst != 0) {
                lm.setColor(inst, curRimR, curRimG, curRimB)
                lm.setIntensity(inst, curRimInt)
            }
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isRunning || isDestroyed) return
            choreographer.postFrameCallback(this)

            if (startTimeNanos == 0L) {
                startTimeNanos = frameTimeNanos
                lastFrameNanos = frameTimeNanos
            }
            val elapsedSeconds = (frameTimeNanos - startTimeNanos) / 1_000_000_000.0
            val deltaSeconds = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0)
                .toFloat()
                .coerceIn(0.001f, 0.1f)
            lastFrameNanos = frameTimeNanos

            updateCameraLookAt()
            updateMoodEnvironment(deltaSeconds)

            val asset = currentAsset
            if (asset != null && !assetResourcesReady) {
                try {
                    resourceLoader.asyncUpdateLoad()
                    val progress = resourceLoader.asyncGetLoadProgress().coerceIn(0f, 1f)
                    if (progress > lastAsyncProgress + 0.02f) {
                        lastAsyncProgress = progress
                        lastAsyncProgressNanos = frameTimeNanos
                    }
                    if (frameTimeNanos - lastAsyncUiUpdateNanos > 250_000_000L && progress < 1f) {
                        lastAsyncUiUpdateNanos = frameTimeNanos
                        val pct = (progress * 100f).toInt().coerceIn(0, 99)
                        onAssetStatusChanged(
                            CharacterAssetStatus(
                                isLoaded = false,
                                isLoading = true,
                                sourceLabel = pendingSourceLabel,
                                progressMessage = "Uploading textures ($pct%)...",
                                errorMessage = null,
                                morphTargetsDetected = expressionController.capabilities.morphTargetCount,
                                facialCapabilities = expressionController.capabilities
                            )
                        )
                    }
                    val stalled = lastAsyncProgressNanos > 0L &&
                        (frameTimeNanos - lastAsyncProgressNanos) > 25_000_000_000L
                    if (progress >= 1.0f || stalled) {
                        if (stalled && !syncFallbackAttempted) {
                            syncFallbackAttempted = true
                            resourceLoader.asyncCancelLoad()
                            resourceLoader.loadResources(asset)
                        }
                        assetResourcesReady = true
                        if (!assetEntitiesAdded) {
                            scene.addEntities(asset.entities)
                            assetEntitiesAdded = true
                            lastDomeChatState = null
                            syncEnvironmentDomeVisibility()
                        }
                        asset.releaseSourceData()
                        activeGlbBuffer = null
                        renderReadyWaitStartNanos = frameTimeNanos
                    }
                } catch (t: Throwable) {
                    destroyCurrentAsset()
                    reportedFirstFrame = true
                    onFirstCharacterFrameRendered()
                    onAssetStatusChanged(
                        CharacterAssetStatus(
                            isLoaded = false,
                            isLoading = false,
                            sourceLabel = pendingSourceLabel,
                            progressMessage = null,
                            errorMessage = t.message ?: "Failed to upload 3D textures (${t.javaClass.simpleName})."
                        )
                    )
                }
            }

            if (asset != null && assetResourcesReady) {
                applyRootFramingTransform(snapImmediate = false, deltaSeconds = deltaSeconds)

                val animator = asset.instance?.animator
                val talkingActive = isTalking || voiceState == VoiceCallState.SPEAKING
                val mouthTarget = if (talkingActive) {
                    if (voiceState == VoiceCallState.SPEAKING) audioLevel else 0.52f
                } else {
                    0f
                }
                if (animator != null && animator.animationCount > 0) {
                    val count = animator.animationCount
                    val activeIndex = when {
                        manualOverride -> selectedAnimIndex.coerceIn(0, count - 1)
                        talkingActive && speakingAnimIndex in 0 until count ->
                            speakingAnimIndex
                        else -> idleAnimIndex.coerceIn(0, count - 1)
                    }
                    if (activeIndex != lastActiveAnimIndex) {
                        expressionController.resetToRestPose(engine)
                        lastActiveAnimIndex = activeIndex
                    } else {
                        expressionController.revertFrame(engine)
                    }
                    val duration = animator.getAnimationDuration(activeIndex).coerceAtLeast(0.01f)
                    val animTime = (elapsedSeconds % duration).toFloat()
                    animator.applyAnimation(activeIndex, animTime)

                    expressionController.applyFrame(
                        engine = engine,
                        targetExpression = currentExpression,
                        isTalking = talkingActive,
                        mouthRms = mouthTarget,
                        deltaSeconds = deltaSeconds
                    )

                    animator.updateBoneMatrices()
                } else {
                    expressionController.revertFrame(engine)
                    expressionController.applyFrame(
                        engine = engine,
                        targetExpression = currentExpression,
                        isTalking = talkingActive,
                        mouthRms = mouthTarget,
                        deltaSeconds = deltaSeconds
                    )
                    animator?.updateBoneMatrices()
                }
            }

            val sc = swapChain
            if (sc != null && uiHelper.isReadyToRender &&
                textureView.isAvailable && textureView.width > 0 && textureView.height > 0
            ) {
                if (renderer.beginFrame(sc, frameTimeNanos)) {
                    renderer.render(view)
                    renderer.endFrame()
                    if (assetEntitiesAdded && !reportedFirstFrame) {
                        markCharacterVisible()
                    }
                }
            } else if (assetEntitiesAdded && !reportedFirstFrame) {
                if (renderReadyWaitStartNanos == 0L) {
                    renderReadyWaitStartNanos = frameTimeNanos
                } else if (frameTimeNanos - renderReadyWaitStartNanos > 15_000_000_000L) {
                    reportedFirstFrame = true
                    onFirstCharacterFrameRendered()
                    onAssetStatusChanged(
                        CharacterAssetStatus(
                            isLoaded = false,
                            isLoading = false,
                            sourceLabel = pendingSourceLabel,
                            progressMessage = null,
                            errorMessage = "3D display surface did not become ready. Tap Retry."
                        )
                    )
                }
            }
        }
    }

    fun start() {
        if (isRunning || isDestroyed) return
        isRunning = true
        lastAsyncProgressNanos = System.nanoTime()
        choreographer.postFrameCallback(frameCallback)
    }

    fun stop() {
        isRunning = false
        choreographer.removeFrameCallback(frameCallback)
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        activeLoadId++
        stop()

        destroyCurrentAsset()

        uiHelper.detach()
        if (isDisplayAttached) {
            displayHelper.detach()
            isDisplayAttached = false
        }
        swapChain?.let {
            engine.destroySwapChain(it)
            engine.flushAndWait()
            swapChain = null
        }

        if (keyLightEntity != 0) {
            scene.remove(keyLightEntity)
            engine.destroyEntity(keyLightEntity)
            EntityManager.get().destroy(keyLightEntity)
            keyLightEntity = 0
        }
        if (fillLightEntity != 0) {
            scene.remove(fillLightEntity)
            engine.destroyEntity(fillLightEntity)
            EntityManager.get().destroy(fillLightEntity)
            fillLightEntity = 0
        }
        if (rimLightEntity != 0) {
            scene.remove(rimLightEntity)
            engine.destroyEntity(rimLightEntity)
            EntityManager.get().destroy(rimLightEntity)
            rimLightEntity = 0
        }
        indirectLight?.let { engine.destroyIndirectLight(it) }
        indirectLight = null
        skybox?.let { engine.destroySkybox(it) }
        skybox = null

        resourceLoader.destroy()
        assetLoader.destroy()
        materialProvider.destroy()

        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }
}
