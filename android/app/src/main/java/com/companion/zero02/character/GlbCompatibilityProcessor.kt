package com.companion.zero02.character

import android.app.ActivityManager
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
 * 2. Caps embedded PNG/JPEG textures at 1024px (low/mid-RAM) or 2048px max dimension
 *    to prevent native/GPU OOM aborts and speed up loading on mobile.
 * 3. Caches the adapted GLB in app cacheDir for instant subsequent launches.
 */
object GlbCompatibilityProcessor {

    private const val GLB_MAGIC = 0x46546C67 // "glTF"
    private const val GLB_VERSION = 2
    private const val CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val CHUNK_BIN = 0x004E4942  // "BIN\0"

    private const val MAX_SKIN_BONES = 200
    private const val CACHE_VERSION = "v4"
    private const val MAX_CACHED_BV_BYTES = 12 * 1024 * 1024

    private fun resolveMaxTextureDim(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return if (am == null || am.isLowRamDevice || am.memoryClass <= 256) 1024 else 2048
    }

    fun loadAssetAsCompatibleGlbBuffer(
        context: Context,
        assetPath: String,
        onProgress: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): ByteBuffer {
        val maxTexDim = resolveMaxTextureDim(context)
        // Fast path: check cached adapted GLB by asset file descriptor length BEFORE copying 65MB
        val fdLength = try {
            context.assets.openFd(assetPath).use { it.length }
        } catch (_: Exception) {
            -1L
        }
        if (fdLength > 20L) {
            val fastSig = "${assetPath.replace('/', '_')}_${fdLength}_$maxTexDim"
            val cachedFast = findValidCachedFile(context, fastSig)
            if (cachedFast != null) {
                onProgress("Loading cached 3D model...")
                return readFileToDirectBuffer(cachedFast, isCancelled)
            }
        }

        if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
        onProgress("Preparing $assetPath...")
        val rawFile = materializeAssetToTempFile(context, assetPath, isCancelled)
        val sig = "${assetPath.replace('/', '_')}_${rawFile.length()}_$maxTexDim"
        return try {
            processFileWithCache(context, rawFile, sig, maxTexDim, onProgress, isCancelled)
        } finally {
            rawFile.delete()
        }
    }

    fun loadUriAsCompatibleGlbBuffer(
        context: Context,
        uri: Uri,
        onProgress: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): ByteBuffer {
        val maxTexDim = resolveMaxTextureDim(context)
        onProgress("Reading selected GLB file...")
        val tempIn = File.createTempFile("zero02_uri_", ".glb", context.cacheDir)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempIn).use { output ->
                    val chunk = ByteArray(128 * 1024)
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
                        val read = input.read(chunk)
                        if (read <= 0) break
                        output.write(chunk, 0, read)
                    }
                }
            } ?: throw IllegalStateException("Cannot open selected GLB file.")
            if (tempIn.length() < 20L) {
                throw IllegalArgumentException("Selected file is empty or not a valid .glb model.")
            }
            if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
            val sig = "uri_${uri.toString().hashCode()}_${tempIn.length()}_$maxTexDim"
            processFileWithCache(context, tempIn, sig, maxTexDim, onProgress, isCancelled)
        } finally {
            tempIn.delete()
        }
    }

    private fun findValidCachedFile(context: Context, signature: String): File? {
        val cacheDir = File(context.cacheDir, "glb_compat_cache")
        val safeName = signature.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val cachedFile = File(cacheDir, "${CACHE_VERSION}_$safeName.glb")
        return if (cachedFile.exists() && cachedFile.length() > 20L) cachedFile else null
    }

    private fun materializeAssetToTempFile(
        context: Context,
        assetPath: String,
        isCancelled: () -> Boolean
    ): File {
        val temp = File.createTempFile("zero02_asset_", ".glb", context.cacheDir)
        try {
            context.assets.open(assetPath).use { input ->
                FileOutputStream(temp).use { output ->
                    val chunk = ByteArray(128 * 1024)
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
                        val read = input.read(chunk)
                        if (read <= 0) break
                        output.write(chunk, 0, read)
                    }
                }
            }
            return temp
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun processFileWithCache(
        context: Context,
        sourceFile: File,
        signature: String,
        maxTexDim: Int,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ): ByteBuffer {
        val cacheDir = File(context.cacheDir, "glb_compat_cache").apply { mkdirs() }
        val safeName = signature.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val cachedFile = File(cacheDir, "${CACHE_VERSION}_$safeName.glb")

        if (cachedFile.exists() && cachedFile.length() > 20L) {
            onProgress("Loading cached 3D model...")
            return readFileToDirectBuffer(cachedFile, isCancelled)
        }

        // Remove stale cached models so mobile storage & cache stay lean
        cacheDir.listFiles()?.forEach { f ->
            if (f != cachedFile && (f.name.endsWith(".glb") || f.name.endsWith(".tmp") || f.name.endsWith(".bin"))) {
                f.delete()
            }
        }

        val tmpOut = File(cacheDir, "${CACHE_VERSION}_$safeName.tmp")
        return try {
            val wroteAdapted = adaptGlbFileIfNeeded(sourceFile, tmpOut, maxTexDim, onProgress, isCancelled)
            if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
            if (wroteAdapted) {
                if (cachedFile.exists()) cachedFile.delete()
                if (!tmpOut.renameTo(cachedFile)) {
                    tmpOut.copyTo(cachedFile, overwrite = true)
                    tmpOut.delete()
                }
                onProgress("Opening optimized 3D model...")
                readFileToDirectBuffer(cachedFile, isCancelled)
            } else {
                tmpOut.delete()
                onProgress("Opening 3D model...")
                readFileToDirectBuffer(sourceFile, isCancelled)
            }
        } catch (t: Throwable) {
            tmpOut.delete()
            throw t
        }
    }

    private fun adaptGlbFileIfNeeded(
        inputFile: File,
        outputFile: File,
        maxTexDim: Int,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ): Boolean {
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
                throw IllegalArgumentException("Invalid GLB header (not a binary glTF 2.0 file).")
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

            val downscaledImages = findOversizedImages(raf, binOffset, binLength, root, maxTexDim, onProgress, isCancelled)
            if (!needsSkinSplit && downscaledImages.isEmpty()) {
                return false
            }

            val bufferViews = root.optJSONArray("bufferViews") ?: JSONArray().also { root.put("bufferViews", it) }
            val accessors = root.optJSONArray("accessors") ?: JSONArray().also { root.put("accessors", it) }

            // Snapshot original bufferView offsets/strides/lengths BEFORE mutating bufferViews
            val origBvOffsets = IntArray(bufferViews.length()) { i ->
                bufferViews.getJSONObject(i).optInt("byteOffset", 0)
            }
            val origBvLengths = IntArray(bufferViews.length()) { i ->
                bufferViews.getJSONObject(i).optInt("byteLength", 0)
            }
            val origBvStrides = IntArray(bufferViews.length()) { i ->
                bufferViews.getJSONObject(i).optInt("byteStride", 0)
            }

            val canRebuildDisjointBvs = bufferViewsDisjoint(bufferViews)
            val tmpBinFile = File.createTempFile("zero02_bin_", ".bin", outputFile.parentFile)
            try {
                var binBytesWritten = 0L
                FileOutputStream(tmpBinFile).use { binFos ->
                    if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
                    onProgress("Rebuilding optimized model...")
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
                                val oldOff = origBvOffsets[bvIdx]
                                val oldLen = origBvLengths[bvIdx]
                                binBytesWritten += copyRangeFromRafToStream(raf, binOffset + oldOff, oldLen, binFos, isCancelled)
                                bv.put("byteOffset", newOffset)
                            }
                        }
                    } else {
                        // Keep original BIN byte offsets intact and append any replacements/new buffers
                        if (binOffset >= 0L && binLength > 0) {
                            binBytesWritten += copyRangeFromRafToStream(raf, binOffset, binLength, binFos, isCancelled)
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
                        if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
                        onProgress("Splitting character skeleton...")
                        val skinExtra = ByteArrayOutputStream(256 * 1024)
                        val baseOff = padFileStreamTo4(binFos, binBytesWritten)
                        binBytesWritten = baseOff.toLong()
                        splitOversizedSkins(
                            raf = raf,
                            binOffset = binOffset,
                            binLength = binLength,
                            root = root,
                            bufferViews = bufferViews,
                            accessors = accessors,
                            origBvOffsets = origBvOffsets,
                            origBvLengths = origBvLengths,
                            origBvStrides = origBvStrides,
                            binOut = skinExtra,
                            binBaseOffset = baseOff,
                            onProgress = onProgress,
                            isCancelled = isCancelled
                        )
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
        root: JSONObject,
        maxTexDim: Int,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ): Map<Int, DownscaledImage> {
        if (binOffset < 0L || binLength <= 0) return emptyMap()
        val images = root.optJSONArray("images") ?: return emptyMap()
        val bufferViews = root.optJSONArray("bufferViews") ?: return emptyMap()
        val result = linkedMapOf<Int, DownscaledImage>()
        val total = images.length()

        for (i in 0 until total) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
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
            if (maxDim <= maxTexDim || boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                continue
            }

            onProgress("Optimizing texture ${i + 1}/$total...")

            var sampleSize = 1
            while ((maxDim / sampleSize) > maxTexDim) {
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
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
                } else {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 85, out)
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
        binLength: Int,
        root: JSONObject,
        bufferViews: JSONArray,
        accessors: JSONArray,
        origBvOffsets: IntArray,
        origBvLengths: IntArray,
        origBvStrides: IntArray,
        binOut: ByteArrayOutputStream,
        binBaseOffset: Int,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ) {
        val origSkins = root.optJSONArray("skins") ?: return
        val nodes = root.optJSONArray("nodes") ?: return
        val meshes = root.optJSONArray("meshes") ?: return
        val bvCache = HashMap<Int, ByteArray>()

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
            val usages = refs.mapIndexed { idx, (ni, mi) ->
                if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
                if (idx % 32 == 0) {
                    onProgress("Analyzing rig (${idx + 1}/${refs.size})...")
                }
                val meshObj = meshes.getJSONObject(mi)
                val used = collectMeshJointIndices(
                    raf = raf,
                    binOffset = binOffset,
                    binLength = binLength,
                    meshObj = meshObj,
                    accessors = accessors,
                    origBvOffsets = origBvOffsets,
                    origBvLengths = origBvLengths,
                    origBvStrides = origBvStrides,
                    bvCache = bvCache,
                    jointCount = jointCount
                )
                MeshSkinUsage(nodeIndex = ni, meshIndex = mi, usedJoints = used)
            }

            data class SkinBin(
                val jointSet: MutableSet<Int>,
                val items: MutableList<MeshSkinUsage>
            )

            val bins = mutableListOf<SkinBin>()
            for (usage in usages.sortedByDescending { it.usedJoints.size }) {
                if (usage.usedJoints.size > MAX_SKIN_BONES) {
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
                        binLength = binLength,
                        ibmAccessor = accessors.getJSONObject(origIbmAccIdx),
                        origBvOffsets = origBvOffsets,
                        origBvLengths = origBvLengths,
                        origBvStrides = origBvStrides,
                        bvCache = bvCache,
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
                            binLength = binLength,
                            meshObj = meshes.getJSONObject(item.meshIndex),
                            accessors = accessors,
                            bufferViews = bufferViews,
                            origBvOffsets = origBvOffsets,
                            origBvLengths = origBvLengths,
                            origBvStrides = origBvStrides,
                            bvCache = bvCache,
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

    private fun readOriginalBufferView(
        raf: RandomAccessFile,
        binOffset: Long,
        binLength: Int,
        bvIdx: Int,
        origBvOffsets: IntArray,
        origBvLengths: IntArray,
        bvCache: MutableMap<Int, ByteArray>
    ): ByteArray? {
        if (bvIdx !in origBvOffsets.indices) return null
        bvCache[bvIdx]?.let { return it }
        val len = origBvLengths[bvIdx]
        val off = origBvOffsets[bvIdx]
        if (len <= 0 || len > MAX_CACHED_BV_BYTES || off.toLong() + len > binLength) return null
        val bytes = ByteArray(len)
        raf.seek(binOffset + off)
        raf.readFully(bytes)
        bvCache[bvIdx] = bytes
        return bytes
    }

    private fun collectMeshJointIndices(
        raf: RandomAccessFile,
        binOffset: Long,
        binLength: Int,
        meshObj: JSONObject,
        accessors: JSONArray,
        origBvOffsets: IntArray,
        origBvLengths: IntArray,
        origBvStrides: IntArray,
        bvCache: MutableMap<Int, ByteArray>,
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
            if (bvIdx !in origBvOffsets.indices) continue

            val count = acc.optInt("count", 0)
            if (count <= 0) continue
            val compType = acc.optInt("componentType", 5121)
            val elemSize = if (compType == 5121) 4 else 8
            val stride = max(elemSize, origBvStrides[bvIdx])
            val accOffset = acc.optInt("byteOffset", 0)
            val totalBytes = (count - 1).coerceAtLeast(0) * stride + elemSize

            val cached = readOriginalBufferView(raf, binOffset, binLength, bvIdx, origBvOffsets, origBvLengths, bvCache)
            val raw: ByteArray
            val startInRaw: Int
            if (cached != null && accOffset + totalBytes <= cached.size) {
                raw = cached
                startInRaw = accOffset
            } else {
                raw = ByteArray(totalBytes)
                raf.seek(binOffset + origBvOffsets[bvIdx] + accOffset)
                raf.readFully(raw)
                startInRaw = 0
            }

            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            for (v in 0 until count) {
                val base = startInRaw + v * stride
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
        binLength: Int,
        ibmAccessor: JSONObject,
        origBvOffsets: IntArray,
        origBvLengths: IntArray,
        origBvStrides: IntArray,
        bvCache: MutableMap<Int, ByteArray>,
        selectedJoints: List<Int>
    ): ByteArray {
        val bvIdx = ibmAccessor.getInt("bufferView")
        val accOff = ibmAccessor.optInt("byteOffset", 0)
        val stride = max(64, origBvStrides[bvIdx])
        val cached = readOriginalBufferView(raf, binOffset, binLength, bvIdx, origBvOffsets, origBvLengths, bvCache)
        val out = ByteArray(selectedJoints.size * 64)
        if (cached != null) {
            selectedJoints.forEachIndexed { i, origJ ->
                val srcPos = accOff + origJ * stride
                if (srcPos >= 0 && srcPos + 64 <= cached.size) {
                    System.arraycopy(cached, srcPos, out, i * 64, 64)
                }
            }
        } else {
            val startOff = binOffset + origBvOffsets[bvIdx] + accOff
            val tmp = ByteArray(64)
            selectedJoints.forEachIndexed { i, origJ ->
                raf.seek(startOff + origJ.toLong() * stride)
                raf.readFully(tmp)
                System.arraycopy(tmp, 0, out, i * 64, 64)
            }
        }
        return out
    }

    private fun remapMeshJoinAttributes(
        raf: RandomAccessFile,
        binOffset: Long,
        binLength: Int,
        meshObj: JSONObject,
        accessors: JSONArray,
        bufferViews: JSONArray,
        origBvOffsets: IntArray,
        origBvLengths: IntArray,
        origBvStrides: IntArray,
        bvCache: MutableMap<Int, ByteArray>,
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
            if (bvIdx !in origBvOffsets.indices) continue
            val bv = bufferViews.getJSONObject(bvIdx)

            val count = acc.optInt("count", 0)
            if (count <= 0) continue
            val compType = acc.optInt("componentType", 5121)
            val elemSize = if (compType == 5121) 4 else 8
            val stride = max(elemSize, origBvStrides[bvIdx])
            val accOffset = acc.optInt("byteOffset", 0)
            val totalBytes = (count - 1) * stride + elemSize

            val cached = readOriginalBufferView(raf, binOffset, binLength, bvIdx, origBvOffsets, origBvLengths, bvCache)
            val raw: ByteArray
            val startInRaw: Int
            if (cached != null && accOffset + totalBytes <= cached.size) {
                raw = cached
                startInRaw = accOffset
            } else {
                raw = ByteArray(totalBytes)
                raf.seek(binOffset + origBvOffsets[bvIdx] + accOffset)
                raf.readFully(raw)
                startInRaw = 0
            }

            val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val packedOut = ByteArray(count * 4)

            for (v in 0 until count) {
                val base = startInRaw + v * stride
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
        out: FileOutputStream,
        isCancelled: () -> Boolean
    ): Long {
        if (length <= 0) return 0L
        raf.seek(offset)
        val chunk = ByteArray(128 * 1024)
        var remaining = length
        var total = 0L
        while (remaining > 0) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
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

    private fun readFileToDirectBuffer(
        file: File,
        isCancelled: () -> Boolean
    ): ByteBuffer {
        val len = file.length()
        if (len < 20L || len > Int.MAX_VALUE) {
            throw IllegalStateException("Invalid GLB size (${len} bytes).")
        }
        val size = len.toInt()
        val direct = try {
            ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        } catch (_: OutOfMemoryError) {
            throw IllegalStateException("Not enough RAM on this device to load this ${size / (1024 * 1024)} MB 3D model.")
        }
        file.inputStream().use { input ->
            val chunk = ByteArray(128 * 1024)
            var remaining = size
            while (remaining > 0) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("GLB load cancelled")
                val read = input.read(chunk, 0, minOf(chunk.size, remaining))
                if (read <= 0) break
                direct.put(chunk, 0, read)
                remaining -= read
            }
        }
        direct.flip()
        if (direct.remaining() != size) {
            throw IllegalStateException("Incomplete read of GLB file (${direct.remaining()}/$size bytes).")
        }
        return direct
    }
}
