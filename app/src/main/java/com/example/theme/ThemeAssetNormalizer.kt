package com.example.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Decodes, validates, auto-trims excess transparent padding, and normalizes custom theme
 * vehicle PNG assets into centered 256×256 transparent PNGs so per-vehicle Map Icon Scale
 * (1.0x–2.5x) scales custom theme packs identically to built-in silhouettes.
 */
object ThemeAssetNormalizer {

    const val NORMALIZED_SIZE_PX = 256
    private const val TARGET_CONTENT_MAX_PX = 236
    private const val MAX_INPUT_DIMENSION_PX = 4096
    private const val ALPHA_TRIM_THRESHOLD = 8

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(),
        0x50, // P
        0x4E, // N
        0x47, // G
        0x0D,
        0x0A,
        0x1A,
        0x0A
    )

    data class BoundsSpec(
        val sourceWidth: Int,
        val sourceHeight: Int,
        val contentBounds: Rect
    )

    data class NormalizedImageResult(
        val outputFile: File,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val contentBounds: Rect
    )

    fun hasPngSignature(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_SIGNATURE.size) return false
        for (i in PNG_SIGNATURE.indices) {
            if (bytes[i] != PNG_SIGNATURE[i]) return false
        }
        return true
    }

    /**
     * Decodes a PNG byte array with strict dimension checks (prevents bitmap OOM/decompression bombs)
     * and returns its dimensions plus tight non-transparent pixel bounding box.
     */
    fun inspectPngBounds(bytes: ByteArray, assetLabel: String): BoundsSpec {
        val bitmap = decodeValidatedPng(bytes, assetLabel)
        try {
            val bounds = findOpaqueBounds(bitmap)
                ?: throw IllegalArgumentException("Asset '$assetLabel' is completely transparent.")
            return BoundsSpec(
                sourceWidth = bitmap.width,
                sourceHeight = bitmap.height,
                contentBounds = bounds
            )
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Computes a shared union crop box across [baseBytes] and any same-dimension overlay layers
     * so stacked layers (`base`, `roofDown`, `sunroofOpen`, `stripes`, `alertFlash`) stay
     * pixel-aligned after auto-trimming and 256×256 centering.
     */
    fun computeAlignedLayerBounds(
        layerBytesByPath: Map<String, ByteArray>,
        basePath: String?
    ): BoundsSpec? {
        if (basePath == null) return null
        val baseBytes = layerBytesByPath[basePath] ?: return null
        val baseSpec = inspectPngBounds(baseBytes, basePath)
        var minLeft = baseSpec.contentBounds.left
        var minTop = baseSpec.contentBounds.top
        var maxRight = baseSpec.contentBounds.right
        var maxBottom = baseSpec.contentBounds.bottom

        for ((path, bytes) in layerBytesByPath) {
            if (path == basePath) continue
            val dim = peekDimensions(bytes) ?: continue
            if (dim.first != baseSpec.sourceWidth || dim.second != baseSpec.sourceHeight) continue
            val spec = runCatching { inspectPngBounds(bytes, path) }.getOrNull() ?: continue
            minLeft = minOf(minLeft, spec.contentBounds.left)
            minTop = minOf(minTop, spec.contentBounds.top)
            maxRight = maxOf(maxRight, spec.contentBounds.right)
            maxBottom = maxOf(maxBottom, spec.contentBounds.bottom)
        }

        return BoundsSpec(
            sourceWidth = baseSpec.sourceWidth,
            sourceHeight = baseSpec.sourceHeight,
            contentBounds = Rect(minLeft, minTop, maxRight, maxBottom)
        )
    }

    /**
     * Normalizes raw PNG [bytes] into a centered 256×256 transparent PNG written to [destinationFile].
     * When [sharedAlignmentBounds] is supplied and matches the image dimensions, uses that shared
     * crop box so multi-layer vehicle overlays align identically with `layers.base`.
     */
    fun normalizePngTo256(
        bytes: ByteArray,
        assetLabel: String,
        destinationFile: File,
        sharedAlignmentBounds: BoundsSpec? = null
    ): NormalizedImageResult {
        val sourceBitmap = decodeValidatedPng(bytes, assetLabel)
        var normalizedBitmap: Bitmap? = null
        try {
            val ownBounds = findOpaqueBounds(sourceBitmap)
                ?: throw IllegalArgumentException("Asset '$assetLabel' contains no visible pixels.")
            val cropRect = if (
                sharedAlignmentBounds != null &&
                sharedAlignmentBounds.sourceWidth == sourceBitmap.width &&
                sharedAlignmentBounds.sourceHeight == sourceBitmap.height
            ) {
                Rect(
                    sharedAlignmentBounds.contentBounds.left.coerceIn(0, sourceBitmap.width - 1),
                    sharedAlignmentBounds.contentBounds.top.coerceIn(0, sourceBitmap.height - 1),
                    sharedAlignmentBounds.contentBounds.right.coerceIn(1, sourceBitmap.width),
                    sharedAlignmentBounds.contentBounds.bottom.coerceIn(1, sourceBitmap.height)
                )
            } else {
                ownBounds
            }

            val cropW = cropRect.width().coerceAtLeast(1)
            val cropH = cropRect.height().coerceAtLeast(1)
            val scale = min(
                TARGET_CONTENT_MAX_PX.toFloat() / cropW.toFloat(),
                TARGET_CONTENT_MAX_PX.toFloat() / cropH.toFloat()
            )
            val destW = (cropW * scale).roundToInt().coerceIn(1, NORMALIZED_SIZE_PX)
            val destH = (cropH * scale).roundToInt().coerceIn(1, NORMALIZED_SIZE_PX)
            val left = (NORMALIZED_SIZE_PX - destW) / 2f
            val top = (NORMALIZED_SIZE_PX - destH) / 2f

            val output = Bitmap.createBitmap(
                NORMALIZED_SIZE_PX,
                NORMALIZED_SIZE_PX,
                Bitmap.Config.ARGB_8888
            )
            normalizedBitmap = output
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(
                sourceBitmap,
                cropRect,
                RectF(left, top, left + destW, top + destH),
                paint
            )

            destinationFile.parentFile?.mkdirs()
            FileOutputStream(destinationFile).use { fos ->
                if (!output.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    throw IllegalStateException("Failed to write normalized PNG for '$assetLabel'.")
                }
            }

            return NormalizedImageResult(
                outputFile = destinationFile,
                sourceWidth = sourceBitmap.width,
                sourceHeight = sourceBitmap.height,
                contentBounds = cropRect
            )
        } finally {
            normalizedBitmap?.recycle()
            sourceBitmap.recycle()
        }
    }

    private fun peekDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (!hasPngSignature(bytes)) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        return opts.outWidth to opts.outHeight
    }

    private fun decodeValidatedPng(bytes: ByteArray, assetLabel: String): Bitmap {
        if (!hasPngSignature(bytes)) {
            throw IllegalArgumentException("Asset '$assetLabel' is not a valid PNG image.")
        }
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            throw IllegalArgumentException("Asset '$assetLabel' could not be decoded as a PNG.")
        }
        if (boundsOpts.outWidth > MAX_INPUT_DIMENSION_PX || boundsOpts.outHeight > MAX_INPUT_DIMENSION_PX) {
            throw IllegalArgumentException(
                "Asset '$assetLabel' exceeds max ${MAX_INPUT_DIMENSION_PX}×${MAX_INPUT_DIMENSION_PX} PNG size."
            )
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = true
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            ?: throw IllegalArgumentException("Asset '$assetLabel' failed PNG decoding.")
    }

    internal fun findOpaqueBounds(bitmap: Bitmap): Rect? {
        val width = bitmap.width
        val height = bitmap.height
        val row = IntArray(width)

        fun scanWithThreshold(threshold: Int): Rect? {
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                for (x in 0 until width) {
                    val alpha = (row[x] ushr 24) and 0xFF
                    if (alpha > threshold) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) return null
            return Rect(minX, minY, maxX + 1, maxY + 1)
        }

        return scanWithThreshold(ALPHA_TRIM_THRESHOLD) ?: scanWithThreshold(0)
    }
}
