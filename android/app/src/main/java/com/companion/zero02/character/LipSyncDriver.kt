package com.companion.zero02.character

import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentAsset
import kotlin.math.abs

/**
 * Prepared lip-sync architecture for GLB facial morph targets (blendshapes).
 * Automatically binds to any standard mouth/viseme morph target present in the loaded GLB.
 */
interface LipSyncDriver {
    val detectedTargetCount: Int
    fun bindAsset(asset: FilamentAsset?)
    fun update(engine: Engine, mouthOpenAmount: Float, deltaSeconds: Float)
}

class FilamentMorphLipSyncDriver : LipSyncDriver {

    private data class MorphBinding(
        val entity: Int,
        val totalMorphCount: Int,
        val mouthIndices: List<Int>
    )

    private var boundAsset: FilamentAsset? = null
    private var bindings: List<MorphBinding> = emptyList()
    private var smoothedMouth = 0f

    override var detectedTargetCount: Int = 0
        private set

    override fun bindAsset(asset: FilamentAsset?) {
        boundAsset = asset
        if (asset == null) {
            bindings = emptyList()
            detectedTargetCount = 0
            return
        }

        val collected = mutableListOf<MorphBinding>()
        var totalDetected = 0

        for (entity in asset.entities) {
            val names = asset.getMorphTargetNames(entity) ?: continue
            if (names.isEmpty()) continue

            val mouthIndices = names.mapIndexedNotNull { idx, rawName ->
                val n = rawName.lowercase()
                val isMouthViseme =
                    n.contains("mouthopen") ||
                        n.contains("mouth_open") ||
                        n.contains("jawopen") ||
                        n.contains("viseme_aa") ||
                        n.contains("vrc.v_aa") ||
                        n == "aa" ||
                        n == "a" ||
                        n == "あ" ||
                        n.contains("mouth_a")
                if (isMouthViseme) idx else null
            }

            if (mouthIndices.isNotEmpty()) {
                totalDetected += mouthIndices.size
                collected.add(
                    MorphBinding(
                        entity = entity,
                        totalMorphCount = names.size,
                        mouthIndices = mouthIndices
                    )
                )
            }
        }

        bindings = collected
        detectedTargetCount = totalDetected
    }

    override fun update(engine: Engine, mouthOpenAmount: Float, deltaSeconds: Float) {
        val asset = boundAsset ?: return
        if (bindings.isEmpty()) return

        val clampedTarget = mouthOpenAmount.coerceIn(0f, 1f)
        val lerpRate = (deltaSeconds * 16f).coerceIn(0f, 1f)
        smoothedMouth += (clampedTarget - smoothedMouth) * lerpRate
        if (abs(smoothedMouth) < 0.002f && clampedTarget == 0f) {
            smoothedMouth = 0f
        }

        val renderableManager = engine.renderableManager
        for (binding in bindings) {
            val instance = renderableManager.getInstance(binding.entity)
            if (instance == 0) continue

            val weights = FloatArray(binding.totalMorphCount)
            for (idx in binding.mouthIndices) {
                if (idx in weights.indices) {
                    weights[idx] = smoothedMouth
                }
            }
            renderableManager.setMorphWeights(instance, weights, 0)
        }
    }
}
