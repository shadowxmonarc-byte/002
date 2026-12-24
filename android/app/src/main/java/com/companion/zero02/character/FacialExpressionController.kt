package com.companion.zero02.character

import android.opengl.Matrix
import com.companion.zero02.data.FacialCapabilities
import com.companion.zero02.data.FacialExpression
import com.google.android.filament.Engine
import com.google.android.filament.TransformManager
import com.google.android.filament.gltfio.FilamentAsset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Reusable Filament facial expression, blinking, and lip-sync controller.
 *
 * Tuned for subtle, natural anime facial animation:
 *  - Neutral preserves the original face geometry & rig untouched (except gentle automatic blinking).
 *  - Filters strictly for leaf deforming bones (ignoring parent control groups, _ref/_end/offset bones,
 *    and mesh nodes) and transforms deltas into true anatomical head-space axes so rotated rig bones
 *    never clip eyeballs or eyelashes through the cheeks.
 */
class FacialExpressionController {

    private data class EntityMorphBinding(
        val entity: Int,
        val totalMorphCount: Int,
        val mouthOpen: List<Int>,
        val mouthRound: List<Int>,
        val blink: List<Int>,
        val byExpression: Map<FacialExpression, List<Int>>
    )

    private data class BoneRef(
        val entity: Int,
        val name: String,
        val sideSign: Float, // +1f left, -1f right, 0f center
        val isInnerBrow: Boolean = false,
        val isOuterBrow: Boolean = false
    )

    private var boundAsset: FilamentAsset? = null
    private var morphBindings: List<EntityMorphBinding> = emptyList()

    private var headBone: BoneRef? = null
    private var neckBone: BoneRef? = null
    private var jawBone: BoneRef? = null
    private var eyeLeftBone: BoneRef? = null
    private var eyeRightBone: BoneRef? = null
    private val eyelidTopBones = mutableListOf<BoneRef>()
    private val eyebrowBones = mutableListOf<BoneRef>()
    private val lipSmileBones = mutableListOf<BoneRef>()
    private val lipBotBones = mutableListOf<BoneRef>()
    private val lipTopBones = mutableListOf<BoneRef>()

    private val restLocalMats = mutableMapOf<Int, FloatArray>()
    private val savedBaseMats = mutableMapOf<Int, FloatArray>()
    private val modifiedThisFrame = mutableSetOf<Int>()

    var capabilities: FacialCapabilities = FacialCapabilities()
        private set

    private val exprWeights = FloatArray(FacialExpression.entries.size)
    private var smoothedLip = 0f
    private var lipPhase = 0f
    private var elapsedTime = 0f
    private var blinkProgress = -1f
    private var nextBlinkAt = 3.4f

    var isCurrentlyBlinking: Boolean = false
        private set

    private val tempLocalMat = FloatArray(16)
    private val tempParentWorld = FloatArray(16)
    private val tempBoneWorld = FloatArray(16)
    private val tempInvMat = FloatArray(16)
    private val tempDeltaMat = FloatArray(16)
    private val tempOutMat = FloatArray(16)
    private val headWorldMat = FloatArray(16)
    private val eyeLWorldMat = FloatArray(16)
    private val eyeRWorldMat = FloatArray(16)

    private val headRight = FloatArray(3)
    private val headUp = floatArrayOf(0f, 1f, 0f)
    private val headForward = floatArrayOf(0f, 0f, 1f)
    private val worldVec4 = FloatArray(4)
    private val localVec4 = FloatArray(4)
    private var headScale = 1f
    private var eyeDistWorld = 0.22f

    fun bindAsset(asset: FilamentAsset?) {
        boundAsset = asset
        headBone = null
        neckBone = null
        jawBone = null
        eyeLeftBone = null
        eyeRightBone = null
        eyelidTopBones.clear()
        eyebrowBones.clear()
        lipSmileBones.clear()
        lipBotBones.clear()
        lipTopBones.clear()
        restLocalMats.clear()
        savedBaseMats.clear()
        modifiedThisFrame.clear()
        morphBindings = emptyList()

        if (asset == null) {
            capabilities = FacialCapabilities()
            return
        }

        val collectedMorphs = mutableListOf<EntityMorphBinding>()
        val uniqueMorphNames = linkedSetOf<String>()
        var hasMouthOpen = false
        var hasMouthRound = false
        var hasBlink = false
        val foundExprMorphs = mutableSetOf<FacialExpression>()

        val ignoredRigRegex = Regex(
            "(?:^cs_|_end(?:l|r|x)?(?:_|$)|_ref(?:l|r|x)?(?:_|$)|offset|retain|scale_fix|_base\\.)",
            RegexOption.IGNORE_CASE
        )

        for (entity in asset.entities) {
            val names = asset.getMorphTargetNames(entity)
            if (names != null && names.isNotEmpty()) {
                val mouthOpenIdx = mutableListOf<Int>()
                val mouthRoundIdx = mutableListOf<Int>()
                val blinkIdx = mutableListOf<Int>()
                val exprIdxMap = FacialExpression.entries.associateWith { mutableListOf<Int>() }

                names.forEachIndexed { index, raw ->
                    uniqueMorphNames.add(raw)
                    val n = raw.lowercase()
                    when {
                        n.contains("mouthopen") || n.contains("mouth_open") ||
                            n.contains("jawopen") || n.contains("viseme_aa") ||
                            n.contains("vrc.v_aa") || n == "aa" || n == "ah" || n == "あ" -> {
                            mouthOpenIdx.add(index)
                            hasMouthOpen = true
                        }
                        n.contains("viseme_oh") || n.contains("viseme_ou") ||
                            n.contains("vrc.v_oh") || n.contains("mth_o") || n == "oh" -> {
                            mouthRoundIdx.add(index)
                            hasMouthRound = true
                        }
                    }

                    if (n.contains("blink") || n.contains("eye_close") || n.contains("まばたき")) {
                        blinkIdx.add(index)
                        hasBlink = true
                    }
                    if (n.contains("joy") || n.contains("happy") || n.contains("smile") || n.contains("笑い")) {
                        exprIdxMap[FacialExpression.HAPPY]?.add(index)
                        foundExprMorphs.add(FacialExpression.HAPPY)
                    }
                    if (n.contains("excit") || n.contains("sparkl") || n.contains("fun")) {
                        exprIdxMap[FacialExpression.EXCITED]?.add(index)
                        foundExprMorphs.add(FacialExpression.EXCITED)
                    }
                    if (n.contains("sad") || n.contains("sorrow") || n.contains("frown") || n.contains("悲")) {
                        exprIdxMap[FacialExpression.SAD]?.add(index)
                        foundExprMorphs.add(FacialExpression.SAD)
                    }
                    if (n.contains("surpris") || n.contains("shock") || n.contains("wide")) {
                        exprIdxMap[FacialExpression.SURPRISED]?.add(index)
                        foundExprMorphs.add(FacialExpression.SURPRISED)
                    }
                    if (n.contains("angry") || n.contains("mad") || n.contains("scowl") || n.contains("怒")) {
                        exprIdxMap[FacialExpression.ANGRY]?.add(index)
                        foundExprMorphs.add(FacialExpression.ANGRY)
                    }
                    if (n.contains("confus") || n.contains("puzzl") || n.contains("doubt")) {
                        exprIdxMap[FacialExpression.CONFUSED]?.add(index)
                        foundExprMorphs.add(FacialExpression.CONFUSED)
                    }
                    if (n.contains("shy") || n.contains("blush") || n.contains("照れ")) {
                        exprIdxMap[FacialExpression.SHY]?.add(index)
                        foundExprMorphs.add(FacialExpression.SHY)
                    }
                }

                collectedMorphs.add(
                    EntityMorphBinding(
                        entity = entity,
                        totalMorphCount = names.size,
                        mouthOpen = mouthOpenIdx,
                        mouthRound = mouthRoundIdx,
                        blink = blinkIdx,
                        byExpression = exprIdxMap
                    )
                )
            }

            val rawName = asset.getName(entity).orEmpty()
            if (rawName.isNotBlank()) {
                val lower = rawName.lowercase()
                if (!ignoredRigRegex.containsMatchIn(lower)) {
                    val side = when {
                        Regex("(?:\\.l|_l)(?:_|$)|left").containsMatchIn(lower) -> 1f
                        Regex("(?:\\.r|_r)(?:_|$)|right").containsMatchIn(lower) -> -1f
                        else -> 0f
                    }
                    when {
                        headBone == null && Regex("^(head\\.|c_head\\.)").containsMatchIn(lower) -> {
                            // Prefer deforming bone "head.x_..." over control bone "c_head.x_..."
                            if (!lower.startsWith("c_")) headBone = BoneRef(entity, rawName, side)
                        }
                        neckBone == null && Regex("^(neck\\.|c_neck\\.)").containsMatchIn(lower) -> {
                            if (!lower.startsWith("c_")) neckBone = BoneRef(entity, rawName, side)
                        }
                        jawBone == null && Regex("^jawbone\\.").containsMatchIn(lower) ->
                            jawBone = BoneRef(entity, rawName, side)
                        eyeLeftBone == null && (lower.startsWith("c_eye.l") || lower.startsWith("eye.l") || lower == "eye_l") ->
                            eyeLeftBone = BoneRef(entity, rawName, 1f)
                        eyeRightBone == null && (lower.startsWith("c_eye.r") || lower.startsWith("eye.r") || lower == "eye_r") ->
                            eyeRightBone = BoneRef(entity, rawName, -1f)
                        // Match ONLY leaf upper-eyelid segment bones (c_eyelid_top_01..03), NOT parent groups (eyelid_top.l / c_eyelid_top.l)
                        Regex("^c_eyelid_top_0\\d").containsMatchIn(lower) ->
                            eyelidTopBones.add(BoneRef(entity, rawName, side))
                        // Match ONLY leaf eyebrow segment bones (c_eyebrow_01..03 & c_eyebrow_01_end), NOT c_eyebrow_full or Eyebrow mesh
                        Regex("^c_eyebrow_(?:0\\d|01_end)").containsMatchIn(lower) ->
                            eyebrowBones.add(
                                BoneRef(
                                    entity = entity,
                                    name = rawName,
                                    sideSign = side,
                                    isInnerBrow = lower.contains("01"),
                                    isOuterBrow = lower.contains("03")
                                )
                            )
                        lower.contains("c_lips_smile") ->
                            lipSmileBones.add(BoneRef(entity, rawName, side))
                        lower.contains("c_lips_bot") ->
                            lipBotBones.add(BoneRef(entity, rawName, side))
                        lower.contains("c_lips_top") ->
                            lipTopBones.add(BoneRef(entity, rawName, side))
                    }
                }
            }
        }

        // Fallback if model uses simpler Mixamo/VRM naming without Rigify prefixes
        if (headBone == null || neckBone == null) {
            for (entity in asset.entities) {
                val rawName = asset.getName(entity).orEmpty()
                val lower = rawName.lowercase()
                if (lower.isBlank() || ignoredRigRegex.containsMatchIn(lower)) continue
                if (headBone == null && (lower.startsWith("head") || lower.endsWith("_head"))) {
                    headBone = BoneRef(entity, rawName, 0f)
                } else if (neckBone == null && (lower.startsWith("neck") || lower.endsWith("_neck"))) {
                    neckBone = BoneRef(entity, rawName, 0f)
                } else if (jawBone == null && (lower.contains("jawbone") || lower == "jaw")) {
                    jawBone = BoneRef(entity, rawName, 0f)
                }
            }
        }

        morphBindings = collectedMorphs

        val boneCount =
            (if (jawBone != null) 1 else 0) +
                (if (eyeLeftBone != null) 1 else 0) +
                (if (eyeRightBone != null) 1 else 0) +
                eyelidTopBones.size +
                eyebrowBones.size +
                lipSmileBones.size +
                lipBotBones.size +
                lipTopBones.size

        val missing = buildList {
            if (!hasMouthOpen) add("viseme_aa / mouth_open morph")
            if (!hasMouthRound) add("viseme_oh / mouth_round morph")
            if (!hasBlink) add("blink / eye_close morph")
            if (FacialExpression.HAPPY !in foundExprMorphs) add("joy / smile morph")
            if (FacialExpression.SAD !in foundExprMorphs) add("sorrow / sad morph")
            if (FacialExpression.SURPRISED !in foundExprMorphs) add("surprised / wide morph")
            if (FacialExpression.ANGRY !in foundExprMorphs) add("angry / scowl morph")
            if (FacialExpression.SHY !in foundExprMorphs) add("shy / blush morph")
        }

        val hasMorphs = uniqueMorphNames.isNotEmpty()
        val hasBones = boneCount > 0
        val mode = when {
            hasMorphs && hasBones -> "Blendshapes + Bone Rig"
            hasMorphs -> "Blendshapes"
            hasBones -> "Bone-Rig Fallback (0 blendshapes in GLB)"
            else -> "No facial rig detected"
        }

        capabilities = FacialCapabilities(
            morphTargetCount = uniqueMorphNames.size,
            facialBoneCount = boneCount,
            hasMorphTargets = hasMorphs,
            hasFacialBones = hasBones,
            missingControls = missing,
            activeMode = mode
        )
    }

    /**
     * Captures clean rest-pose local transforms for all controlled facial bones right after loading.
     * Must be called once before animation playback begins so animation switches never freeze stale poses.
     */
    fun captureRestPose(engine: Engine) {
        val tm = engine.transformManager
        restLocalMats.clear()
        savedBaseMats.clear()
        modifiedThisFrame.clear()
        for (entity in allControlledBoneEntities()) {
            val inst = tm.getInstance(entity)
            if (inst != 0) {
                val mat = FloatArray(16)
                tm.getTransform(inst, mat)
                if (mat.all { it.isFinite() }) {
                    restLocalMats[entity] = mat
                }
            }
        }
    }

    /**
     * Restores every bone touched on the previous frame back to its exact pre-expression transform.
     * Must be called BEFORE `animator.applyAnimation(...)` so channels omitted by a GLB animation
     * (such as lip/brow translations in rigAction.001, or all facial channels in rigAction) never drift.
     */
    fun revertFrame(engine: Engine) {
        if (modifiedThisFrame.isEmpty()) return
        val tm = engine.transformManager
        for (entity in modifiedThisFrame) {
            val baseMat = savedBaseMats[entity] ?: continue
            val inst = tm.getInstance(entity)
            if (inst != 0 && baseMat.all { it.isFinite() }) {
                tm.setTransform(inst, baseMat)
            }
        }
        modifiedThisFrame.clear()
    }

    /**
     * Resets all controlled facial bones to their captured rest pose.
     * Call before `animator.applyAnimation(...)` whenever switching between animation clips.
     */
    fun resetToRestPose(engine: Engine) {
        modifiedThisFrame.clear()
        savedBaseMats.clear()
        val tm = engine.transformManager
        for ((entity, restMat) in restLocalMats) {
            val inst = tm.getInstance(entity)
            if (inst != 0 && restMat.all { it.isFinite() }) {
                tm.setTransform(inst, restMat)
            }
        }
    }

    private fun allControlledBoneEntities(): List<Int> = buildList {
        headBone?.let { add(it.entity) }
        neckBone?.let { add(it.entity) }
        jawBone?.let { add(it.entity) }
        eyeLeftBone?.let { add(it.entity) }
        eyeRightBone?.let { add(it.entity) }
        eyelidTopBones.forEach { add(it.entity) }
        eyebrowBones.forEach { add(it.entity) }
        lipSmileBones.forEach { add(it.entity) }
        lipBotBones.forEach { add(it.entity) }
        lipTopBones.forEach { add(it.entity) }
    }.distinct()

    /**
     * Call after `animator.applyAnimation(index, time)` and BEFORE `animator.updateBoneMatrices()`.
     */
    fun applyFrame(
        engine: Engine,
        targetExpression: FacialExpression,
        isTalking: Boolean,
        mouthRms: Float,
        deltaSeconds: Float
    ) {
        val dt = deltaSeconds.coerceIn(0.001f, 0.1f)
        elapsedTime += dt

        val tm = engine.transformManager
        updateHeadBasis(tm)

        // 1. Smoothly damp expression weights
        val dampFactor = 1f - exp(-6.5f * dt)
        for (expr in FacialExpression.entries) {
            val target = if (expr == targetExpression) 1f else 0f
            val cur = exprWeights[expr.ordinal]
            var next = cur + (target - cur) * dampFactor
            if (abs(next) < 0.002f && target == 0f) next = 0f
            exprWeights[expr.ordinal] = next
        }

        val wHappy = exprWeights[FacialExpression.HAPPY.ordinal]
        val wExcited = exprWeights[FacialExpression.EXCITED.ordinal]
        val wSad = exprWeights[FacialExpression.SAD.ordinal]
        val wSurprised = exprWeights[FacialExpression.SURPRISED.ordinal]
        val wAngry = exprWeights[FacialExpression.ANGRY.ordinal]
        val wConfused = exprWeights[FacialExpression.CONFUSED.ordinal]
        val wShy = exprWeights[FacialExpression.SHY.ordinal]

        // 2. Smooth audio-RMS + gentle syllabic lip-sync
        if (isTalking) {
            lipPhase += dt * 13f
            val syllable = 0.55f + 0.45f * sin(lipPhase) * cos(lipPhase * 0.43f)
            val desired = (mouthRms.coerceIn(0.12f, 1f) * syllable).coerceIn(0.12f, 1f)
            smoothedLip += (desired - smoothedLip) * (1f - exp(-18f * dt))
        } else {
            smoothedLip += (0f - smoothedLip) * (1f - exp(-15f * dt))
            if (smoothedLip < 0.002f) smoothedLip = 0f
        }

        // 3. Gentle natural automatic eye blink every 3.4 - 5.6s
        if (blinkProgress < 0f && elapsedTime >= nextBlinkAt) {
            blinkProgress = 0f
        }
        var blinkAmount = 0f
        if (blinkProgress >= 0f) {
            blinkProgress += dt / 0.17f
            if (blinkProgress >= 1f) {
                blinkProgress = -1f
                nextBlinkAt = elapsedTime + 3.4f + (sin(elapsedTime * 5.7f) + 1f) * 1.1f
            } else {
                blinkAmount = sin(blinkProgress * PI.toFloat())
            }
        }
        isCurrentlyBlinking = blinkAmount > 0.18f

        // 4. Drive GLB morph targets if any exist
        if (morphBindings.isNotEmpty()) {
            val rm = engine.renderableManager
            val mouthOpen = max(smoothedLip * 0.58f, wSurprised * 0.22f)
            val mouthRound = if (isTalking) {
                (smoothedLip * 0.5f * (0.45f + 0.55f * max(0f, cos(lipPhase * 0.7f)))).coerceIn(0f, 1f)
            } else {
                wSurprised * 0.24f
            }

            for (binding in morphBindings) {
                val instance = rm.getInstance(binding.entity)
                if (instance == 0) continue
                val weights = FloatArray(binding.totalMorphCount)
                for (idx in binding.mouthOpen) {
                    weights[idx] = max(weights[idx], mouthOpen)
                }
                for (idx in binding.mouthRound) {
                    weights[idx] = max(weights[idx], mouthRound)
                }
                for (idx in binding.blink) {
                    weights[idx] = max(weights[idx], blinkAmount)
                }
                for ((expr, indices) in binding.byExpression) {
                    val w = exprWeights[expr.ordinal] * 0.55f
                    for (idx in indices) {
                        weights[idx] = max(weights[idx], w)
                    }
                }
                rm.setMorphWeights(instance, weights, 0)
            }
        }

        // 5. Refined, readable head-space facial bone offsets (Neutral = zero facial offsets except blink)
        val unit = eyeDistWorld

        // Jaw + direct lip parting: kept gently bounded so outline meshes never tear around mouth corners
        val jawDeg = max(smoothedLip * 2.35f, max(wSurprised * 1.85f, wExcited * 0.65f))
        if (jawDeg > 0.1f) {
            jawBone?.let { jaw ->
                applyHeadSpaceDelta(tm, jaw.entity, rotAxisWorld = headRight, rotDeg = jawDeg)
            }
        }

        val lipTopLift = max(smoothedLip * 0.018f, max(wSurprised * 0.026f, wExcited * 0.009f)) * unit
        val lipBotDrop = max(smoothedLip * 0.024f, max(wSurprised * 0.032f, wExcited * 0.011f)) * unit
        if (lipTopLift > 0.0001f && lipTopBones.isNotEmpty()) {
            for (lip in lipTopBones) {
                applyHeadSpaceDelta(
                    tm = tm,
                    entity = lip.entity,
                    dWorldX = headUp[0] * lipTopLift,
                    dWorldY = headUp[1] * lipTopLift,
                    dWorldZ = headUp[2] * lipTopLift
                )
            }
        }
        if (lipBotDrop > 0.0001f && lipBotBones.isNotEmpty()) {
            for (lip in lipBotBones) {
                applyHeadSpaceDelta(
                    tm = tm,
                    entity = lip.entity,
                    dWorldX = -headUp[0] * lipBotDrop,
                    dWorldY = -headUp[1] * lipBotDrop,
                    dWorldZ = -headUp[2] * lipBotDrop
                )
            }
        }

        // Subtle downward glance only for Shy/Sad; zero upward eye pitch so bottom iris stays inside socket
        val eyePitchDeg = wShy * 2.1f + wSad * 1.3f
        val eyeYawDeg = wShy * 1.8f
        if (abs(eyePitchDeg) > 0.04f || abs(eyeYawDeg) > 0.04f) {
            eyeLeftBone?.let {
                if (abs(eyePitchDeg) > 0.04f) applyHeadSpaceDelta(tm, it.entity, rotAxisWorld = headRight, rotDeg = eyePitchDeg)
                if (abs(eyeYawDeg) > 0.04f) applyHeadSpaceDelta(tm, it.entity, rotAxisWorld = headUp, rotDeg = eyeYawDeg)
            }
            eyeRightBone?.let {
                if (abs(eyePitchDeg) > 0.04f) applyHeadSpaceDelta(tm, it.entity, rotAxisWorld = headRight, rotDeg = eyePitchDeg)
                if (abs(eyeYawDeg) > 0.04f) applyHeadSpaceDelta(tm, it.entity, rotAxisWorld = headUp, rotDeg = eyeYawDeg)
            }
        }

        // Upper eyelids only (lower eyelids kept untouched to preserve cheek skin over eyeballs)
        val lidExprDeg =
            wShy * 3.9f +
                wSad * 5.2f +
                wAngry * 4.8f -
                wSurprised * 5.8f -
                wExcited * 3.1f -
                wHappy * 1.2f
        val topLidDeg = lidExprDeg * (1f - blinkAmount * 0.85f) + blinkAmount * 19.5f
        if (abs(topLidDeg) > 0.04f || wConfused > 0.01f) {
            for (lid in eyelidTopBones) {
                val asym = if (wConfused > 0.01f) {
                    if (lid.sideSign > 0f) -wConfused * 2.2f else wConfused * 2.4f
                } else {
                    0f
                }
                val finalDeg = topLidDeg + asym
                if (abs(finalDeg) > 0.04f) {
                    applyHeadSpaceDelta(tm, lid.entity, rotAxisWorld = headRight, rotDeg = finalDeg)
                }
            }
        }

        // Eyebrows: transformed cleanly along anatomical headUp & headForward axes
        val baseBrowLift =
            (wSurprised * 0.052f + wExcited * 0.034f + wHappy * 0.020f + wShy * 0.012f - wAngry * 0.034f - wSad * 0.020f) * unit
        if (abs(baseBrowLift) > 0.0001f || wSad > 0.01f || wAngry > 0.01f || wShy > 0.01f || wConfused > 0.01f) {
            for (brow in eyebrowBones) {
                val innerDy = when {
                    brow.isInnerBrow -> (wShy * 0.018f + wSad * 0.032f - wAngry * 0.024f) * unit
                    brow.isOuterBrow -> -wSad * 0.016f * unit
                    else -> 0f
                }
                val confusedDy = brow.sideSign * wConfused * 0.036f * unit
                val rollDeg = brow.sideSign * (wAngry * 8.8f - wSad * 7.6f - wShy * 4.2f) + wConfused * 5.0f
                val totalUp = baseBrowLift + innerDy + confusedDy
                applyHeadSpaceDelta(
                    tm = tm,
                    entity = brow.entity,
                    dWorldX = headUp[0] * totalUp,
                    dWorldY = headUp[1] * totalUp,
                    dWorldZ = headUp[2] * totalUp,
                    rotAxisWorld = headForward,
                    rotDeg = rollDeg
                )
            }
        }

        // Lip corners: cute anime smiles, soft sadness, slight narrowed corners on Surprised "o"
        val smileLift = (wHappy * 0.024f + wExcited * 0.026f + wShy * 0.015f - wSad * 0.022f - wAngry * 0.016f) * unit
        val smileWide = (wHappy * 0.015f + wExcited * 0.016f + wShy * 0.008f - wSurprised * 0.014f) * unit
        if (abs(smileLift) > 0.0001f || abs(smileWide) > 0.0001f || wConfused > 0.01f) {
            for (corner in lipSmileBones) {
                val asymY = smileLift + corner.sideSign * wConfused * 0.012f * unit
                val wideX = corner.sideSign * smileWide
                applyHeadSpaceDelta(
                    tm = tm,
                    entity = corner.entity,
                    dWorldX = headUp[0] * asymY + headRight[0] * wideX,
                    dWorldY = headUp[1] * asymY + headRight[1] * wideX,
                    dWorldZ = headUp[2] * asymY + headRight[2] * wideX
                )
            }
        }

        // Head posture: apply pitch, yaw, and roll all on head.x so head/face/hair/hat move rigidly together
        // (In this rig head.x is NOT a child of neck.x; rotating neck.x independently tears lower jaw/dress vertices.)
        var headPitchDeg =
            -wHappy * 1.0f -
                wExcited * 1.6f -
                wSurprised * 1.85f +
                wSad * 2.75f +
                wAngry * 1.6f +
                wShy * 2.6f
        var headYawDeg = wShy * 3.15f - wAngry * 1.4f + wConfused * 1.85f
        val headRollDeg = wHappy * 2.3f + wExcited * 1.85f - wShy * 2.3f + wConfused * 5.4f

        if (isTalking) {
            headPitchDeg += sin(elapsedTime * 4.0f) * 1.0f * smoothedLip
            headYawDeg += sin(elapsedTime * 1.9f) * 0.8f
        }

        headBone?.let { head ->
            if (abs(headPitchDeg) > 0.04f) {
                applyHeadSpaceDelta(tm, head.entity, rotAxisWorld = headRight, rotDeg = headPitchDeg)
            }
            if (abs(headYawDeg) > 0.04f) {
                applyHeadSpaceDelta(tm, head.entity, rotAxisWorld = floatArrayOf(0f, 1f, 0f), rotDeg = headYawDeg * 0.65f)
            }
            if (abs(headRollDeg) > 0.04f) {
                applyHeadSpaceDelta(tm, head.entity, rotAxisWorld = headForward, rotDeg = headRollDeg * 0.72f)
            }
        }
    }

    private fun updateHeadBasis(tm: TransformManager) {
        val hInst = headBone?.let { tm.getInstance(it.entity) } ?: 0
        if (hInst != 0) {
            tm.getWorldTransform(hInst, headWorldMat)
            headScale = hypot(
                hypot(headWorldMat[0], headWorldMat[1]),
                headWorldMat[2]
            ).coerceAtLeast(0.01f)
        } else {
            Matrix.setIdentityM(headWorldMat, 0)
            headScale = 1f
        }

        val lInst = eyeLeftBone?.let { tm.getInstance(it.entity) } ?: 0
        val rInst = eyeRightBone?.let { tm.getInstance(it.entity) } ?: 0
        if (lInst != 0 && rInst != 0 && hInst != 0) {
            tm.getWorldTransform(lInst, eyeLWorldMat)
            tm.getWorldTransform(rInst, eyeRWorldMat)

            val lx = eyeLWorldMat[12]; val ly = eyeLWorldMat[13]; val lz = eyeLWorldMat[14]
            val rx = eyeRWorldMat[12]; val ry = eyeRWorldMat[13]; val rz = eyeRWorldMat[14]

            val dx = lx - rx; val dy = ly - ry; val dz = lz - rz
            val d = hypot(hypot(dx, dy), dz)
            if (d > 0.01f && d.isFinite()) {
                eyeDistWorld = d.coerceIn(0.02f * headScale, 0.45f * headScale)
                headRight[0] = dx / d; headRight[1] = dy / d; headRight[2] = dz / d
            } else {
                headRight[0] = 1f; headRight[1] = 0f; headRight[2] = 0f
                eyeDistWorld = 0.09f * headScale
            }

            val midX = (lx + rx) * 0.5f - headWorldMat[12]
            val midZ = (lz + rz) * 0.5f - headWorldMat[14]
            val fl = hypot(midX, midZ)
            if (fl > 0.005f) {
                headForward[0] = midX / fl; headForward[1] = 0f; headForward[2] = midZ / fl
            } else {
                headForward[0] = 0f; headForward[1] = 0f; headForward[2] = 1f
            }

            // headUp = cross(headForward, headRight)
            val ux = headForward[1] * headRight[2] - headForward[2] * headRight[1]
            val uy = headForward[2] * headRight[0] - headForward[0] * headRight[2]
            val uz = headForward[0] * headRight[1] - headForward[1] * headRight[0]
            val ul = hypot(hypot(ux, uy), uz).coerceAtLeast(0.001f)
            headUp[0] = ux / ul; headUp[1] = uy / ul; headUp[2] = uz / ul
        } else {
            headRight[0] = 1f; headRight[1] = 0f; headRight[2] = 0f
            headUp[0] = 0f; headUp[1] = 1f; headUp[2] = 0f
            headForward[0] = 0f; headForward[1] = 0f; headForward[2] = 1f
            eyeDistWorld = 0.09f * headScale
        }
    }

    private fun applyHeadSpaceDelta(
        tm: TransformManager,
        entity: Int,
        dWorldX: Float = 0f,
        dWorldY: Float = 0f,
        dWorldZ: Float = 0f,
        rotAxisWorld: FloatArray? = null,
        rotDeg: Float = 0f
    ) {
        if (!dWorldX.isFinite() || !dWorldY.isFinite() || !dWorldZ.isFinite() || !rotDeg.isFinite()) {
            return
        }
        val instance = tm.getInstance(entity)
        if (instance == 0) return

        tm.getTransform(instance, tempLocalMat)
        if (modifiedThisFrame.add(entity)) {
            val saved = savedBaseMats.getOrPut(entity) { FloatArray(16) }
            System.arraycopy(tempLocalMat, 0, saved, 0, 16)
        }

        // Apply world-space translation converted into parent local space
        if (dWorldX != 0f || dWorldY != 0f || dWorldZ != 0f) {
            val parentEntity = tm.getParent(instance)
            val parentInst = if (parentEntity != 0) tm.getInstance(parentEntity) else 0
            if (parentInst != 0) {
                tm.getWorldTransform(parentInst, tempParentWorld)
                if (Matrix.invertM(tempInvMat, 0, tempParentWorld, 0)) {
                    worldVec4[0] = dWorldX; worldVec4[1] = dWorldY; worldVec4[2] = dWorldZ; worldVec4[3] = 0f
                    Matrix.multiplyMV(localVec4, 0, tempInvMat, 0, worldVec4, 0)
                    tempLocalMat[12] += localVec4[0]
                    tempLocalMat[13] += localVec4[1]
                    tempLocalMat[14] += localVec4[2]
                }
            }
        }

        // Apply world-space rotation axis converted into bone's local space
        if (rotAxisWorld != null && abs(rotDeg) > 0.01f) {
            tm.getWorldTransform(instance, tempBoneWorld)
            if (Matrix.invertM(tempInvMat, 0, tempBoneWorld, 0)) {
                worldVec4[0] = rotAxisWorld[0]
                worldVec4[1] = rotAxisWorld[1]
                worldVec4[2] = rotAxisWorld[2]
                worldVec4[3] = 0f
                Matrix.multiplyMV(localVec4, 0, tempInvMat, 0, worldVec4, 0)
                val len = hypot(hypot(localVec4[0], localVec4[1]), localVec4[2])
                if (len.isFinite() && len > 1e-5f) {
                    val ax = localVec4[0] / len
                    val ay = localVec4[1] / len
                    val az = localVec4[2] / len
                    Matrix.setRotateM(tempDeltaMat, 0, rotDeg, ax, ay, az)
                    Matrix.multiplyMM(tempOutMat, 0, tempLocalMat, 0, tempDeltaMat, 0)
                    System.arraycopy(tempOutMat, 0, tempLocalMat, 0, 16)
                }
            }
        }

        if (tempLocalMat.all { it.isFinite() }) {
            tm.setTransform(instance, tempLocalMat)
        }
    }
}
