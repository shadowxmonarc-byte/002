package com.companion.zero02.character

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Ensures any bundled or user-picked GLB is compatible with Google Filament's
 * Android runtime constraints without modifying the original asset on disk:
 *
 * 1. Splits skins exceeding Filament's 256-bone limit (e.g., 878-joint Rigify
 *    skeletons where individual meshes reference <= 200 joints) into compact
 *    skins of <= 200 joints each, remapping JOINTS_0 and slicing IBMs.
 * 2. Caps embedded PNG/JPEG textures at 2048px max dimension to prevent
 *    native/GPU OOM aborts when loading multiple 4K textures on mobile.
 * 3. Caches the adapted GLB in app cacheDir for instant subsequent launches.
 */
object GlbCompatibilityProcessor {

    private const val GLB_MAGIC = 0x46546C67 // "glTF"
    private const val GLB_VERSION = 2
    private const val CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val CHUNK_BIN = 0x004E4942  // "BIN\0"

    private const val MAX_SKIN_BONES = 200
    private const val MAX_TEXTURE_DIM = 2048
    private const val CACHE_VERSION = "v3"

    fun loadAssetAsCompatibleGlbBuffer(context: Context, assetPath: String): ByteBuffer {
        val rawFile = materializeAssetToTempFile(context, assetPath)
        val sig = "${assetPath.replace('/', '_')}_${rawFile.length()}"
        return try {
            processFileWithCache(context, rawFile, sig)
        } finally {
            rawFile.delete()
        }
    }

    fun loadUriAsCompatibleGlbBuffer(context: Context, uri: Uri): ByteBuffer {
        val tempIn = File.createTempFile("zero02_uri_", ".glb", context.cacheDir)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempIn).use { output ->
                    input.copyTo(output, bufferSize = 128 * 1024)
                }
            } ?: throw IllegalStateException("Cannot open selected GLB file.")
            if (tempIn.length() < 20L) {
                throw IllegalArgumentException("Selected file is empty or not a valid .glb model.")
            }
            val sig = "uri_${uri.toString().hashCode()}_${tempIn.length()}"
            processFileWithCache(context, tempIn, sig)
        } finally {
            tempIn.delete()
        }
    }

    private fun materializeAssetToTempFile(context: Context, assetPath: String): File {
        val temp = File.createTempFile("zero02_asset_", ".glb", context.cacheDir)
        try {
            context.assets.open(assetPath).use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, bufferSize = 128 * 1024)
                }
            }
            return temp
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun processFileWithCache(context: Context, sourceFile: File, signature: String): ByteBuffer {
        val cacheDir = File(context.cacheDir, "glb_compat_cache").apply { mkdirs() }
        val safeName = signature.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val cachedFile = File(cacheDir, "${CACHE_VERSION}_$safeName.glb")

        if (cachedFile.exists() && cachedFile.length() > 20L) {
            return readFileToDirectBuffer(cachedFile)
        }

        // Remove stale cached models so mobile storage & cache stay lean
        cacheDir.listFiles()?.forEach { f ->
            if (f != cachedFile && (f.name.endsWith(".glb") || f.name.endsWith(".tmp") || f.name.endsWith(".bin"))) {
                f.delete()
            }
        }

        val tmpOut = File(cacheDir, "${CACHE_VERSION}_$safeName.tmp")
        return try {
            val wroteAdapted = adaptGlbFileIfNeeded(sourceFile, tmpOut)
            if (wroteAdapted) {
                if (cachedFile.exists()) cachedFile.delete()
                if (!tmpOut.renameTo(cachedFile)) {
                    tmpOut.copyTo(cachedFile, overwrite = true)
                    tmpOut.delete()
                }
                readFileToDirectBuffer(cachedFile)
            } else {
                tmpOut.delete()
                readFileToDirectBuffer(sourceFile)
            }
        } catch (t: Throwable) {
            tmpOut.delete()
            throw t
        }
    }

    private fun adaptGlbFileIfNeeded(inputFile: File, outputFile: File): Boolean {
        RandomAccessFile(inputFile, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen < 20L) throw IllegalArgumentException("GLB file is too small.")

            val header = ByteArray(12)
            raf.readFully(header)
            val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val magic = hb.int
            val version = hb.int
            val declaredLen = hb.int.toLong() and 0xFFFFFFFFL
            if (magic != GLB_MAGIC || version != GLB_VERSION) {
                throw IllegalArgumentException("Invalid GLB header.")
            }
            val limit = minOf(fileLen, declaredLen)

            var jsonBytes: ByteArray? = null
            var binOffset = -1L
            var binLength = 0

            var cursor = 12L
            val chunkHdr = ByteArray(8)
            while (cursor + 8L <= limit) {
                raf.seek(cursor)
                raf.readFully(chunkHdr)
                val cb = ByteBuffer.wrap(chunkHdr).order(ByteOrder.LITTLE_ENDIAN)
                val cLen = cb.int
                val cType = cb.int
                if (cLen < 0 || cursor + 8L + cLen > limit) break

                when (cType) {
                    CHUNK_JSON -> {
                        if (jsonBytes == null) {
                            jsonBytes = ByteArray(cLen)
                            raf.readFully(jsonBytes)
                        }
                    }
                    CHUNK_BIN -> {
                        if (binOffset < 0L) {
                            binOffset = cursor + 8L
                            binLength = cLen
                        }
                    }
                }
                cursor += 8L + cLen.toLong()
            }

            val rawJson = jsonBytes ?: throw IllegalArgumentException("GLB missing JSON chunk.")
            val root = JSONObject(String(rawJson, Charsets.UTF_8))

            val skins = root.optJSONArray("skins")
            val needsSkinSplit = skins != null && (0 until skins.length()).any { idx ->
                (skins.getJSONObject(idx).optJSONArray("joints")?.length() ?: 0) > 255
            }

            val downscaledImages = findOversizedImages(raf, binOffset, binLength, root)
            if (!needsSkinSplit && downscaledImages.isEmpty()) {
                return false
            }

            val bufferViews = root.optJSONArray("bufferViews") ?: JSONArray().also { root.put("bufferViews", it) }
            val accessors = root.optJSONArray("accessors") ?: JSONArray().also { root.put("accessors", it) }

            val canRebuildDisjointBvs = bufferViewsDisjoint(bufferViews)
            val tmpBinFile = File.createTempFile("zero02_bin_", ".bin", outputFile.parentFile)
            try {
                var binBytesWritten = 0L
                FileOutputStream(tmpBinFile).use { binFos ->
                    if (canRebuildDisjointBvs && downscaledImages.isNotEmpty()) {
                        // Rebuild bufferViews sequentially to shrink BIN size after downscaling 4K textures
                        val imgByBv = downscaledImages.values.associateBy { it.bufferViewIndex }
                        for (bvIdx in 0 until bufferViews.length()) {
                            val bv = bufferViews.getJSONObject(bvIdx)
                            val newOffset = padFileStreamTo4(binFos, binBytesWritten)
                            binBytesWritten = newOffset.toLong()
                            val replacement = imgByBv[bvIdx]
                            if (replacement != null) {
                                binFos.write(replacement.encodedBytes)
                                binBytesWritten += replacement.encodedBytes.size
                                bv.put("byteOffset", newOffset)
                                bv.put("byteLength", replacement.encodedBytes.size)
                                val imgObj = root.getJSONArray("images").getJSONObject(replacement.imageIndex)
                                imgObj.put("mimeType", replacement.mimeType)
                            } else if (binOffset >= 0L) {
                                val oldOff = bv.optInt("byteOffset", 0)
                                val oldLen = bv.getInt("byteLength")
                                binBytesWritten += copyRangeFromRafToStream(raf, binOffset + oldOff, oldLen, binFos)
                                bv.put("byteOffset", newOffset)
                            }
                        }
                    } else {
                        // Keep original BIN byte offsets intact and append any replacements/new buffers
                        if (binOffset >= 0L && binLength > 0) {
                            binBytesWritten += copyRangeFromRafToStream(raf, binOffset, binLength, binFos)
                        }
                        for (replacement in downscaledImages.values) {
                            val newOffset = padFileStreamTo4(binFos, binBytesWritten)
                            binBytesWritten = newOffset.toLong()
                            binFos.write(replacement.encodedBytes)
                            binBytesWritten += replacement.encodedBytes.size
                            val bv = bufferViews.getJSONObject(replacement.bufferViewIndex)
                            bv.put("byteOffset", newOffset)
                            bv.put("byteLength", replacement.encodedBytes.size)
                            val imgObj = root.getJSONArray("images").getJSONObject(replacement.imageIndex)
                            imgObj.put("mimeType", replacement.mimeType)
                        }
                    }

                    if (needsSkinSplit) {
                        val skinExtra = ByteArrayOutputStream(256 * 1024)
                        val baseOff = padFileStreamTo4(binFos, binBytesWritten)
                        binBytesWritten = baseOff.toLong()
                        splitOversizedSkins(raf, binOffset, root, bufferViews, accessors, skinExtra, baseOff)
                        val extraBytes = skinExtra.toByteArray()
                        binFos.write(extraBytes)
                        binBytesWritten += extraBytes.size
                    }

                    binBytesWritten = padFileStreamTo4(binFos, binBytesWritten).toLong()
                }

                val finalBinLen = binBytesWritten.toInt()
                val buffers = root.optJSONArray("buffers") ?: JSONArray().also { root.put("buffers", it) }
                if (buffers.length() == 0) {
                    buffers.put(JSONObject().put("byteLength", finalBinLen))
                } else {
                    buffers.getJSONObject(0).put("byteLength", finalBinLen)
                }

                val rawJsonOut = root.toString().toByteArray(Charsets.UTF_8)
                val jsonPad = (4 - (rawJsonOut.size % 4)) % 4
                val paddedJsonLen = rawJsonOut.size + jsonPad
                val totalGlbLen = 12 + 8 + paddedJsonLen + 8 + finalBinLen

                FileOutputStream(outputFile).use { fos ->
                    val hdrBuf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(GLB_MAGIC)
                        .putInt(GLB_VERSION)
                        .putInt(totalGlbLen)
                    fos.write(hdrBuf.array())

                    val jsonChunkHdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(paddedJsonLen)
                        .putInt(CHUNK_JSON)
                    fos.write(jsonChunkHdr.array())
                    fos.write(rawJsonOut)
                    for (i in 0 until jsonPad) {
                        fos.write(0x20)
                    }

                    val binChunkHdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(finalBinLen)
                        .putInt(CHUNK_BIN)
                    fos.write(binChunkHdr.array())

                    tmpBinFile.inputStream().use { input ->
                        input.copyTo(fos, bufferSize = 128 * 1024)
                    }
                }
                return true
            } finally {
                tmpBinFile.delete()
            }
        }
    }

    private data class DownscaledImage(
        val imageIndex: Int,
        val bufferViewIndex: Int,
        val mimeType: String,
        val encodedBytes: ByteArray
    )

    private fun findOversizedImages(
        raf: RandomAccessFile,
        binOffset: Long,
        binLength: Int,
        root: JSONObject
    ): Map<Int, DownscaledImage> {
        if (binOffset < 0L || binLength <= 0) return emptyMap()
        val images = root.optJSONArray("images") ?: return emptyMap()
        val bufferViews = root.optJSONArray("bufferViews") ?: return emptyMap()
        val result = linkedMapOf<Int, DownscaledImage>()

        for (i in 0 until images.length()) {
            val img = images.getJSONObject(i)
            if (!img.has("bufferView")) continue
            val bvIdx = img.getInt("bufferView")
            if (bvIdx !in 0 until bufferViews.length()) continue
            val bv = bufferViews.getJSONObject(bvIdx)
            val bvOff = bv.optInt("byteOffset", 0)
            val bvLen = bv.optInt("byteLength", 0)
            if (bvLen <= 0 || bvOff.toLong() + bvLen > binLength) continue

            val rawBytes = ByteArray(bvLen)
            raf.seek(binOffset + bvOff)
            raf.readFully(rawBytes)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val maxDim = max(boundsOpts.outWidth, boundsOpts.outHeight)
            if (maxDim <= MAX_TEXTURE_DIM || boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                continue
            }

            var sampleSize = 1
            while ((maxDim / sampleSize) > MAX_TEXTURE_DIM) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = try {
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            } catch (_: Throwable) {
                null
            } ?: continue
            val encoded = try {
                val origMime = img.optString("mimeType", "image/png").lowercase()
                val useJpeg = origMime.contains("jpeg") || origMime.contains("jpg") || !bitmap.hasAlpha()
                val out = ByteArrayOutputStream(max(64 * 1024, rawBytes.size / 4))
                if (useJpeg) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                } else {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                }
                out.toByteArray() to (if (useJpeg) "image/jpeg" else "image/png")
            } catch (_: Throwable) {
                null
            } finally {
                bitmap.recycle()
            } ?: continue

            result[i] = DownscaledImage(
                imageIndex = i,
                bufferViewIndex = bvIdx,
                mimeType = encoded.second,
                encodedBytes = encoded.first
            )
        }
        return result
    }

    private data class MeshSkinUsage(
        val nodeIndex: Int,
        val meshIndex: Int,
        val usedJoints: Set<Int>
    )

    private fun splitOversizedSkins(
        raf: RandomAccessFile,
        binOffset: Long,
        root: JSONObject,
        bufferViews: JSONArray,
        accessors: JSONArray,
        binOut: ByteArrayOutputStream,
        binBaseOffset: Int
    ) {
        val origSkins = root.optJSONArray("skins") ?: return
        val nodes = root.optJSONArray("nodes") ?: return
        val meshes = root.optJSONArray("meshes") ?: return

        val nodesBySkin = mutableMapOf<Int, MutableList<Pair<Int, Int>>>()
        for (ni in 0 until nodes.length()) {
            val n = nodes.getJSONObject(ni)
            if (n.has("mesh") && n.has("skin")) {
                val sk = n.getInt("skin")
                val mi = n.getInt("mesh")
                nodesBySkin.getOrPut(sk) { mutableListOf() }.add(ni to mi)
            }
        }

        val newSkins = JSONArray()

        for (skinIdx in 0 until origSkins.length()) {
            val skinObj = origSkins.getJSONObject(skinIdx)
            val origJoints = skinObj.optJSONArray("joints")
            val jointCount = origJoints?.length() ?: 0

            if (jointCount <= 255) {
                val newIdx = newSkins.length()
                newSkins.put(skinObj)
                nodesBySkin[skinIdx]?.forEach { (ni, _) ->
                    nodes.getJSONObject(ni).put("skin", newIdx)
                }
                continue
            }

            val refs = nodesBySkin[skinIdx].orEmpty()
            val usages = refs.map { (ni, mi) ->
                val meshObj = meshes.getJSONObject(mi)
                val used = collectMeshJointIndices(raf, binOffset, meshObj, accessors, bufferViews, jointCount)
                MeshSkinUsage(nodeIndex = ni, meshIndex = mi, usedJoints = used)
            }

            data class SkinBin(
                val jointSet: MutableSet<Int>,
                val items: MutableList<MeshSkinUsage>
            )

            val bins = mutableListOf<SkinBin>()
            for (usage in usages.sortedByDescending { it.usedJoints.size }) {
                if (usage.usedJoints.size > MAX_SKIN_BONES) {
                    // Fallback chunking shouldn't happen on normal character meshes (<= 128 joints/mesh)
                    val capped = usage.usedJoints.take(MAX_SKIN_BONES).toMutableSet()
                    bins.add(SkinBin(capped, mutableListOf(usage)))
                    continue
                }
                var placed = false
                for (bin in bins) {
                    val unionCount = bin.jointSet.size + usage.usedJoints.count { it !in bin.jointSet }
                    if (unionCount <= MAX_SKIN_BONES) {
                        bin.jointSet.addAll(usage.usedJoints)
                        bin.items.add(usage)
                        placed = true
                        break
                    }
                }
                if (!placed) {
                    bins.add(SkinBin(usage.usedJoints.toMutableSet(), mutableListOf(usage)))
                }
            }

            if (bins.isEmpty()) {
                val fallbackSet = (0 until minOf(MAX_SKIN_BONES, jointCount)).toMutableSet()
                bins.add(SkinBin(fallbackSet, mutableListOf()))
            }

            val origIbmAccIdx = if (skinObj.has("inverseBindMatrices")) skinObj.getInt("inverseBindMatrices") else -1

            for ((binOrder, bin) in bins.withIndex()) {
                val sortedJoints = bin.jointSet.filter { it in 0 until jointCount }.sorted()
                val localMap = IntArray(jointCount) { -1 }
                val newJointsArray = JSONArray()
                sortedJoints.forEachIndexed { localIdx, origJ ->
                    localMap[origJ] = localIdx
                    newJointsArray.put(origJoints!!.getInt(origJ))
                }

                val compactSkin = JSONObject()
                compactSkin.put("joints", newJointsArray)
                if (skinObj.has("skeleton")) {
                    compactSkin.put("skeleton", skinObj.getInt("skeleton"))
                }
                val baseName = skinObj.optString("name", "skin_$skinIdx")
                compactSkin.put("name", "${baseName}_$binOrder")

                if (origIbmAccIdx in 0 until accessors.length() && sortedJoints.isNotEmpty() && binOffset >= 0L) {
                    val ibmBytes = sliceInverseBindMatrices(
                        raf = raf,
                        binOffset = binOffset,
                        ibmAccessor = accessors.getJSONObject(origIbmAccIdx),
                        bufferViews = bufferViews,
                        selectedJoints = sortedJoints
                    )
                    val ibmOffset = binBaseOffset + padStreamTo4(binOut)
                    binOut.write(ibmBytes)

                    val newBvIdx = bufferViews.length()
                    bufferViews.put(
                        JSONObject()
                            .put("buffer", 0)
                            .put("byteOffset", ibmOffset)
                            .put("byteLength", ibmBytes.size)
                    )
                    val newIbmAccIdx = accessors.length()
                    accessors.put(
                        JSONObject()
                            .put("bufferView", newBvIdx)
                            .put("componentType", 5126) // FLOAT
                            .put("count", sortedJoints.size)
                            .put("type", "MAT4")
                    )
                    compactSkin.put("inverseBindMatrices", newIbmAccIdx)
                }

                val newSkinIdx = newSkins.length()
                newSkins.put(compactSkin)

                val remappedMeshes = mutableSetOf<Int>()
                for (item in bin.items) {
                    nodes.getJSONObject(item.nodeIndex).put("skin", newSkinIdx)
                    if (remappedMeshes.add(item.meshIndex)) {
                        remapMeshJoinAttributes(
                            raf = raf,
                            binOffset = binOffset,
                            meshObj = meshes.getJSONObject(item.meshIndex),
                            accessors = accessors,
                            bufferViews = bufferViews,
                            localMap = localMap,
                            maxLocalJoint = (sortedJoints.size - 1).coerceAtLeast(0),
                            binOut = binOut,
                            binBaseOffset = binBaseOffset
                        )
                    }
                }
            }
        }

        root.put("skins", newSkins)
    }

    private fun collectMeshJointIndices(
        raf: RandomAccessFile,
        binOffset: Long,
        meshObj: JSONObject,
        accessors: JSONArray,
        bufferViews: JSONArray,
        jointCount: Int
    ): Set<Int> {
        if (binOffset < 0L) return emptySet()
        val primitives = meshObj.optJSONArray("primitives") ?: return emptySet()
        val result = linkedSetOf<Int>()

        for (pi in 0 until primitives.length()) {
            val attrs = primitives.getJSONObject(pi).optJSONObject("attributes") ?: continue
            val jAccIdx = attrs.optInt("JOINTS_0", -1)
            if (jAccIdx !in 0 until accessors.length()) continue

            val acc = accessors.getJSONObject(jAccIdx)
            val bvIdx = acc.optInt("bufferView", -1)
            if (bvIdx !in 0 until bufferViews.length()) continue
            val bv = bufferViews.getJSONObject(bvIdx)

            val count = acc.optInt("count", 0)
            val compType = acc.optInt("componentType", 5121)
            val elemSize = if (compType == 5121) 4 else 8
            val stride = max(elemSize, bv.optInt("byteStride", elemSize))
            val startOff = binOffset + bv.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0)

            val totalBytes = (count - 1).coerceAtLeast(0) * stride + elemSize
            if (count <= 0) continue
            val raw = ByteArray(totalBytes)
            raf.seek(startOff)
            raf.readFully(raw)

            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            for (v in 0 until count) {
                val base = v * stride
                if (compType == 5121) {
                    for (k in 0 until 4) {
                        val j = raw[base + k].toInt() and 0xFF
                        if (j in 0 until jointCount) result.add(j)
                    }
                } else {
                    for (k in 0 until 4) {
                        val j = bb.getShort(base + k * 2).toInt() and 0xFFFF
                        if (j in 0 until jointCount) result.add(j)
                    }
                }
            }
        }
        return result
    }

    private fun sliceInverseBindMatrices(
        raf: RandomAccessFile,
        binOffset: Long,
        ibmAccessor: JSONObject,
        bufferViews: JSONArray,
        selectedJoints: List<Int>
    ): ByteArray {
        val bvIdx = ibmAccessor.getInt("bufferView")
        val bv = bufferViews.getJSONObject(bvIdx)
        val startOff = binOffset + bv.optInt("byteOffset", 0) + ibmAccessor.optInt("byteOffset", 0)
        val stride = max(64, bv.optInt("byteStride", 64))
        val out = ByteArray(selectedJoints.size * 64)
        val tmp = ByteArray(64)
        selectedJoints.forEachIndexed { i, origJ ->
            raf.seek(startOff + origJ.toLong() * stride)
            raf.readFully(tmp)
            System.arraycopy(tmp, 0, out, i * 64, 64)
        }
        return out
    }

    private fun remapMeshJoinAttributes(
        raf: RandomAccessFile,
        binOffset: Long,
        meshObj: JSONObject,
        accessors: JSONArray,
        bufferViews: JSONArray,
        localMap: IntArray,
        maxLocalJoint: Int,
        binOut: ByteArrayOutputStream,
        binBaseOffset: Int
    ) {
        if (binOffset < 0L) return
        val primitives = meshObj.optJSONArray("primitives") ?: return

        for (pi in 0 until primitives.length()) {
            val attrs = primitives.getJSONObject(pi).optJSONObject("attributes") ?: continue
            val jAccIdx = attrs.optInt("JOINTS_0", -1)
            if (jAccIdx !in 0 until accessors.length()) continue

            val acc = accessors.getJSONObject(jAccIdx)
            val bvIdx = acc.optInt("bufferView", -1)
            if (bvIdx !in 0 until bufferViews.length()) continue
            val bv = bufferViews.getJSONObject(bvIdx)

            val count = acc.optInt("count", 0)
            if (count <= 0) continue
            val compType = acc.optInt("componentType", 5121)
            val elemSize = if (compType == 5121) 4 else 8
            val stride = max(elemSize, bv.optInt("byteStride", elemSize))
            val startOff = binOffset + bv.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0)

            val raw = ByteArray((count - 1) * stride + elemSize)
            raf.seek(startOff)
            raf.readFully(raw)

            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val packedOut = ByteArray(count * 4)

            for (v in 0 until count) {
                val base = v * stride
                val dstBase = v * 4
                if (compType == 5121) {
                    for (k in 0 until 4) {
                        val origJ = raw[base + k].toInt() and 0xFF
                        val mapped = if (origJ in localMap.indices && localMap[origJ] >= 0) {
                            localMap[origJ]
                        } else {
                            0
                        }
                        packedOut[dstBase + k] = mapped.coerceIn(0, maxLocalJoint).toByte()
                    }
                } else {
                    for (k in 0 until 4) {
                        val origJ = bb.getShort(base + k * 2).toInt() and 0xFFFF
                        val mapped = if (origJ in localMap.indices && localMap[origJ] >= 0) {
                            localMap[origJ]
                        } else {
                            0
                        }
                        packedOut[dstBase + k] = mapped.coerceIn(0, maxLocalJoint).toByte()
                    }
                }
            }

            val newOff = binBaseOffset + padStreamTo4(binOut)
            binOut.write(packedOut)

            val newBvIdx = bufferViews.length()
            val newBv = JSONObject()
                .put("buffer", 0)
                .put("byteOffset", newOff)
                .put("byteLength", packedOut.size)
            if (bv.has("target")) {
                newBv.put("target", bv.getInt("target"))
            }
            bufferViews.put(newBv)

            val newAccIdx = accessors.length()
            accessors.put(
                JSONObject()
                    .put("bufferView", newBvIdx)
                    .put("componentType", 5121) // UNSIGNED_BYTE (values <= 199)
                    .put("count", count)
                    .put("type", "VEC4")
            )
            attrs.put("JOINTS_0", newAccIdx)
        }
    }

    private fun bufferViewsDisjoint(bufferViews: JSONArray): Boolean {
        val spans = mutableListOf<Pair<Int, Int>>()
        for (i in 0 until bufferViews.length()) {
            val bv = bufferViews.getJSONObject(i)
            val off = bv.optInt("byteOffset", 0)
            val len = bv.optInt("byteLength", 0)
            spans.add(off to (off + len))
        }
        spans.sortBy { it.first }
        for (i in 0 until spans.size - 1) {
            if (spans[i].second > spans[i + 1].first) return false
        }
        return true
    }

    private fun copyRangeFromRafToStream(
        raf: RandomAccessFile,
        offset: Long,
        length: Int,
        out: FileOutputStream
    ): Long {
        if (length <= 0) return 0L
        raf.seek(offset)
        val chunk = ByteArray(128 * 1024)
        var remaining = length
        var total = 0L
        while (remaining > 0) {
            val read = raf.read(chunk, 0, minOf(chunk.size, remaining))
            if (read <= 0) break
            out.write(chunk, 0, read)
            remaining -= read
            total += read
        }
        return total
    }

    private fun padFileStreamTo4(stream: FileOutputStream, currentSize: Long): Int {
        val mod = (currentSize % 4L).toInt()
        val pad = if (mod == 0) 0 else 4 - mod
        repeat(pad) { stream.write(0) }
        return (currentSize + pad).toInt()
    }

    private fun padStreamTo4(stream: ByteArrayOutputStream): Int {
        val mod = stream.size() % 4
        if (mod != 0) {
            repeat(4 - mod) { stream.write(0) }
        }
        return stream.size()
    }

    private fun readFileToDirectBuffer(file: File): ByteBuffer {
        val size = file.length().toInt()
        val direct = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        file.inputStream().use { input ->
            val chunk = ByteArray(128 * 1024)
            var remaining = size
            while (remaining > 0) {
                val read = input.read(chunk, 0, minOf(chunk.size, remaining))
                if (read <= 0) break
                direct.put(chunk, 0, read)
                remaining -= read
            }
        }
        direct.flip()
        return direct
    }
}
