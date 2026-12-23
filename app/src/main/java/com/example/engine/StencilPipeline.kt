package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic on-device tattoo stencil conversion pipeline implementing Stages 0–3 & 5.
 * Stage 4 (AI Copyright/IP & NSFW guardrails) runs via Firebase AI Logic (GeminiGuardrailService).
 *
 * All outputs are deterministic given (source pixels, style, params, seed) and use pure white
 * backgrounds with >=5% canvas margins so thermal stencil printers transfer cleanly.
 */

data class ConversionParams(
    val style: StencilStyle = StencilStyle.OUTLINE,
    val lineThickness: Int = 2,       // 1..5 px baseline stroke dilation
    val shadingStrength: Int = 55,    // 0..100 graywash coverage for STANDARD
    val hatchDensity: Int = 60,       // 0..100 directional hatch spacing for HATCHING
    val seed: Int = 42,
    val export4k: Boolean = false,
    val autoUpscale: Boolean = true,
    val marginFraction: Float = 0.06f // >= 5% canvas margin
)

data class PipelineStageReport(
    val stageName: String,
    val durationMs: Long
)

data class PipelineResult(
    val stencilBitmap: Bitmap,
    val sourceNormalizedBitmap: Bitmap,
    val edgeIoU: Double,
    val timings: List<PipelineStageReport>,
    val totalDurationMs: Long,
    val modelVersion: String,
    val upscaledFromLowRes: Boolean
)

object StencilPipeline {

    const val MODEL_VERSION = "inktrace-cv-2.1"

    // Hard constraint for thermal stencil printing: exactly 3 tone levels for STANDARD style.
    private const val TONE_BLACK = 0xFF000000.toInt()
    private const val TONE_GRAY = 0xFF8E8E8E.toInt()
    private const val TONE_WHITE = 0xFFFFFFFF.toInt()

    // Classic hectograph purple stencil tint for authentic artist preview.
    private const val PURPLE_R = 78
    private const val PURPLE_G = 37
    private const val PURPLE_B = 168

    /**
     * Stage 0: Decodes a URI with EXIF orientation correction and safe bounding dimensions.
     */
    suspend fun decodeFromUri(context: Context, uri: Uri, maxEdge: Int = 1600): Bitmap =
        withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxEdge * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: throw IllegalStateException("Could not decode the selected image.")

            val orientation = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val rotated = applyExifOrientation(raw, orientation)
            if (rotated != raw) raw.recycle()
            scaleToLongEdge(rotated, maxEdge)
        }

    suspend fun decodeFromDrawable(context: Context, drawableRes: Int, maxEdge: Int = 1280): Bitmap =
        withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val raw = BitmapFactory.decodeResource(context.resources, drawableRes, opts)
                ?: throw IllegalStateException("Missing studio sample asset.")
            scaleToLongEdge(raw, maxEdge)
        }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun scaleToLongEdge(bitmap: Bitmap, targetLongEdge: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= targetLongEdge && longest > 0) {
            return if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
            else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        val ratio = targetLongEdge.toFloat() / longest.toFloat()
        val w = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    /**
     * Executes Stages 0–3 deterministically with per-stage timing logs and Hatching IoU retry.
     */
    suspend fun process(
        source: Bitmap,
        params: ConversionParams,
        workingLongEdge: Int = 960,
        onStageChanged: (String) -> Unit = {}
    ): PipelineResult = withContext(Dispatchers.Default) {
        val timings = mutableListOf<PipelineStageReport>()
        val pipelineStart = System.currentTimeMillis()

        // Stage 0 — INGEST & Resolution Guard
        val s0Start = System.currentTimeMillis()
        onStageChanged("Stage 0 · Normalizing photo & orientation…")
        var upscaled = false
        val ingested = if (max(source.width, source.height) < 800 && params.autoUpscale) {
            upscaled = true
            val factor = min(2.0f, workingLongEdge.toFloat() / max(1, max(source.width, source.height)))
            Bitmap.createScaledBitmap(
                source,
                (source.width * factor).roundToInt().coerceAtLeast(1),
                (source.height * factor).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            scaleToLongEdge(source, workingLongEdge)
        }
        timings += PipelineStageReport("Stage 0 · Ingest", System.currentTimeMillis() - s0Start)

        // Stage 1 — PREPROCESS (Gray-world white balance + adaptive contrast normalization)
        val s1Start = System.currentTimeMillis()
        onStageChanged("Stage 1 · Balancing light & contrast…")
        val w = ingested.width
        val h = ingested.height
        val pixels = IntArray(w * h)
        ingested.getPixels(pixels, 0, w, 0, 0, w, h)
        val luminance = computeBalancedContrastLuminance(pixels, w, h)
        val smoothedLum = gaussianBlur3x3(luminance, w, h)
        timings += PipelineStageReport("Stage 1 · Preprocess", System.currentTimeMillis() - s1Start)

        // Stage 2 — STYLIZE
        val s2Start = System.currentTimeMillis()
        val styleLabel = when (params.style) {
            StencilStyle.OUTLINE -> "Stage 2 · Extracting uniform outlines…"
            StencilStyle.STANDARD -> "Stage 2 · Quantizing 3-level graywash…"
            StencilStyle.HATCHING -> "Stage 2 · Generating directional cross-hatch…"
        }
        onStageChanged(styleLabel)

        val sobel = computeSobel(smoothedLum, w, h)
        val sourceEdgeMask = BooleanArray(w * h) { sobel.magnitude[it] > 42f }

        var outputPixels: IntArray
        var edgeIoU: Double

        when (params.style) {
            StencilStyle.OUTLINE -> {
                outputPixels = renderOutline(smoothedLum, sobel.magnitude, w, h, params.lineThickness)
                val outMask = BooleanArray(w * h) { (outputPixels[it] and 0xFF) < 120 }
                edgeIoU = StencilMath.computeEdgeIoU(sourceEdgeMask, outMask)
            }
            StencilStyle.STANDARD -> {
                outputPixels = renderStandardGraywash(
                    smoothedLum,
                    sobel.magnitude,
                    w,
                    h,
                    params.lineThickness,
                    params.shadingStrength
                )
                val outMask = BooleanArray(w * h) { (outputPixels[it] and 0xFF) < 40 }
                edgeIoU = StencilMath.computeEdgeIoU(sourceEdgeMask, outMask)
            }
            StencilStyle.HATCHING -> {
                outputPixels = renderCrossHatch(
                    smoothedLum,
                    sobel,
                    w,
                    h,
                    params.lineThickness,
                    params.hatchDensity,
                    params.seed
                )
                val outMask = BooleanArray(w * h) { (outputPixels[it] and 0xFF) < 140 }
                edgeIoU = StencilMath.computeEdgeIoU(sourceEdgeMask, outMask)
                // Silhouette fidelity guard: auto-retry once with stronger contour lock if IoU < 0.75
                if (edgeIoU < 0.75) {
                    outputPixels = renderCrossHatch(
                        smoothedLum,
                        sobel,
                        w,
                        h,
                        (params.lineThickness + 1).coerceAtMost(5),
                        (params.hatchDensity * 0.78f).roundToInt(),
                        params.seed + 1,
                        edgeBoost = true
                    )
                    val retryMask = BooleanArray(w * h) { (outputPixels[it] and 0xFF) < 140 }
                    edgeIoU = max(edgeIoU, StencilMath.computeEdgeIoU(sourceEdgeMask, retryMask))
                }
            }
        }
        timings += PipelineStageReport("Stage 2 · Stylize", System.currentTimeMillis() - s2Start)

        // Stage 3 — POSTPROCESS (pure white canvas + >=5% margin padding)
        val s3Start = System.currentTimeMillis()
        onStageChanged("Stage 3 · Applying clean print margins…")
        val rawOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        rawOut.setPixels(outputPixels, 0, w, 0, 0, w, h)
        val padded = addWhiteMargin(rawOut, params.marginFraction.coerceAtLeast(0.05f))
        if (padded != rawOut) rawOut.recycle()

        val paddedSource = addWhiteMargin(ingested, params.marginFraction.coerceAtLeast(0.05f))
        timings += PipelineStageReport("Stage 3 · Postprocess", System.currentTimeMillis() - s3Start)

        PipelineResult(
            stencilBitmap = padded,
            sourceNormalizedBitmap = paddedSource,
            edgeIoU = edgeIoU,
            timings = timings,
            totalDurationMs = System.currentTimeMillis() - pipelineStart,
            modelVersion = MODEL_VERSION,
            upscaledFromLowRes = upscaled
        )
    }

    /**
     * Generates a lightweight preview thumbnail for the Style Sheet cards so the user
     * sees genuine converted previews of their actual photo before spending a credit.
     */
    suspend fun renderPreviewThumbnail(
        source: Bitmap,
        style: StencilStyle,
        lineThickness: Int = 2,
        shadingStrength: Int = 55,
        hatchDensity: Int = 60
    ): Bitmap = withContext(Dispatchers.Default) {
        val result = process(
            source = source,
            params = ConversionParams(
                style = style,
                lineThickness = lineThickness,
                shadingStrength = shadingStrength,
                hatchDensity = hatchDensity,
                marginFraction = 0.05f
            ),
            workingLongEdge = 320
        )
        tintForThermalPreview(result.stencilBitmap)
    }

    /**
     * Applies authentic purple hectograph stencil ink tint over pure white paper.
     */
    fun tintForThermalPreview(stencil: Bitmap): Bitmap {
        val w = stencil.width
        val h = stencil.height
        val src = IntArray(w * h)
        stencil.getPixels(src, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        for (i in src.indices) {
            val lum = Color.red(src[i]) // Grayscale: R == G == B
            val ink = 1f - (lum / 255f)
            val r = (255f + (PURPLE_R - 255f) * ink).roundToInt().coerceIn(0, 255)
            val g = (255f + (PURPLE_G - 255f) * ink).roundToInt().coerceIn(0, 255)
            val b = (255f + (PURPLE_B - 255f) * ink).roundToInt().coerceIn(0, 255)
            out[i] = Color.argb(255, r, g, b)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(out, 0, w, 0, 0, w, h)
        }
    }

    /**
     * Inverts black-on-white stencil into crisp white-on-black for dark-skin transfer & Tattoo Mode.
     */
    fun invertBitmap(stencil: Bitmap): Bitmap {
        val w = stencil.width
        val h = stencil.height
        val src = IntArray(w * h)
        stencil.getPixels(src, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        for (i in src.indices) {
            val c = src[i]
            out[i] = Color.argb(255, 255 - Color.red(c), 255 - Color.green(c), 255 - Color.blue(c))
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(out, 0, w, 0, 0, w, h)
        }
    }

    /**
     * Applies bicubic mesh warp + cylindrical sleeve bend directly to a bitmap using
     * inverse coordinate sampling so output stays sharp without holes or seam tearing.
     */
    suspend fun renderWarpedBitmap(
        source: Bitmap,
        grid: List<Vec2>,
        gridSize: Int,
        bend: Float,
        maxEdge: Int = 1024
    ): Bitmap = withContext(Dispatchers.Default) {
        val scaled = scaleToLongEdge(source, maxEdge)
        val w = scaled.width
        val h = scaled.height
        val srcPixels = IntArray(w * h)
        scaled.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val outPixels = IntArray(w * h) { TONE_WHITE }

        for (y in 0 until h) {
            val v = y.toFloat() / (h - 1).coerceAtLeast(1)
            for (x in 0 until w) {
                val u = x.toFloat() / (w - 1).coerceAtLeast(1)
                val mapped = StencilMath.evaluateBicubicMesh(grid, gridSize, u, v, bend)
                val sx = (mapped.x * (w - 1))
                val sy = (mapped.y * (h - 1))
                if (sx >= 0f && sx <= w - 1f && sy >= 0f && sy <= h - 1f) {
                    outPixels[y * w + x] = sampleBilinear(srcPixels, w, h, sx, sy)
                }
            }
        }
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }

    private fun sampleBilinear(pixels: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = x - x0
        val fy = y - y0

        val c00 = pixels[y0 * w + x0]
        val c10 = pixels[y0 * w + x1]
        val c01 = pixels[y1 * w + x0]
        val c11 = pixels[y1 * w + x1]

        fun lerpCh(a: Int, b: Int, c: Int, d: Int): Int {
            val top = a + (b - a) * fx
            val bot = c + (d - c) * fx
            return (top + (bot - top) * fy).roundToInt().coerceIn(0, 255)
        }
        val r = lerpCh(Color.red(c00), Color.red(c10), Color.red(c01), Color.red(c11))
        val g = lerpCh(Color.green(c00), Color.green(c10), Color.green(c01), Color.green(c11))
        val b = lerpCh(Color.blue(c00), Color.blue(c10), Color.blue(c01), Color.blue(c11))
        return Color.argb(255, r, g, b)
    }

    /**
     * Saves bitmap as PNG inside filesDir/stencils/ and returns the filename.
     */
    suspend fun saveStencilPng(context: Context, bitmap: Bitmap, fileName: String): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.filesDir, "stencils").apply { mkdirs() }
            val file = File(dir, fileName)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            file
        }

    suspend fun loadStencilPng(context: Context, fileName: String): Bitmap? =
        withContext(Dispatchers.IO) {
            if (fileName.isBlank()) return@withContext null
            val file = File(File(context.filesDir, "stencils"), fileName)
            if (!file.exists()) return@withContext null
            BitmapFactory.decodeFile(file.absolutePath)
        }

    suspend fun exportHighResPng(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
        targetLongEdge: Int
    ): File = withContext(Dispatchers.IO) {
        val ratio = targetLongEdge.toFloat() / max(1, max(bitmap.width, bitmap.height)).toFloat()
        val out = if (ratio > 1.05f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).roundToInt(),
                (bitmap.height * ratio).roundToInt(),
                true
            )
        } else bitmap
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, fileName)
        FileOutputStream(file).use { stream ->
            out.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        if (out != bitmap) out.recycle()
        file
    }

    // --- Internal Image Processing Stages ---

    private fun computeBalancedContrastLuminance(pixels: IntArray, w: Int, h: Int): FloatArray {
        // Gray-world white balance compensates for dim warm/cool parlor lighting.
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        val step = max(1, pixels.size / 12000)
        var count = 0
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            sumR += Color.red(c)
            sumG += Color.green(c)
            sumB += Color.blue(c)
            count++
            i += step
        }
        val avgR = (sumR / max(1, count)).coerceAtLeast(1.0)
        val avgG = (sumG / max(1, count)).coerceAtLeast(1.0)
        val avgB = (sumB / max(1, count)).coerceAtLeast(1.0)
        val gray = (avgR + avgG + avgB) / 3.0
        val gR = (gray / avgR).coerceIn(0.75, 1.35)
        val gG = (gray / avgG).coerceIn(0.75, 1.35)
        val gB = (gray / avgB).coerceIn(0.75, 1.35)

        val lum = FloatArray(w * h)
        val hist = IntArray(256)
        for (idx in pixels.indices) {
            val c = pixels[idx]
            val r = (Color.red(c) * gR).coerceIn(0.0, 255.0)
            val g = (Color.green(c) * gG).coerceIn(0.0, 255.0)
            val b = (Color.blue(c) * gB).coerceIn(0.0, 255.0)
            val y = (0.299 * r + 0.587 * g + 0.114 * b).toFloat().coerceIn(0f, 255f)
            lum[idx] = y
            hist[y.toInt()]++
        }

        // Clipped histogram equalization (CLAHE-style global contrast stretch with clip limit)
        // prevents dim tattoo reference photos from losing edge separation without amplifying noise.
        val clipLimit = (w * h * 0.035f).toInt().coerceAtLeast(1)
        var excess = 0
        for (b in 0..255) {
            if (hist[b] > clipLimit) {
                excess += hist[b] - clipLimit
                hist[b] = clipLimit
            }
        }
        val addPerBin = excess / 256
        val cdf = FloatArray(256)
        var running = 0
        val total = max(1, w * h).toFloat()
        for (b in 0..255) {
            running += hist[b] + addPerBin
            cdf[b] = (running / total * 255f).coerceIn(0f, 255f)
        }
        // Blend 50% equalized + 50% original so natural highlights/shadows stay balanced.
        for (idx in lum.indices) {
            val raw = lum[idx]
            lum[idx] = raw * 0.45f + cdf[raw.toInt().coerceIn(0, 255)] * 0.55f
        }
        return lum
    }

    private fun gaussianBlur3x3(src: FloatArray, w: Int, h: Int): FloatArray {
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - 1)
            val y2 = min(h - 1, y + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - 1)
                val x2 = min(w - 1, x + 1)
                val sum =
                    src[y0 * w + x0] + 2f * src[y0 * w + x] + src[y0 * w + x2] +
                        2f * src[y * w + x0] + 4f * src[y * w + x] + 2f * src[y * w + x2] +
                        src[y2 * w + x0] + 2f * src[y2 * w + x] + src[y2 * w + x2]
                dst[y * w + x] = sum / 16f
            }
        }
        return dst
    }

    private data class SobelResult(val magnitude: FloatArray, val angle: FloatArray)

    private fun computeSobel(lum: FloatArray, w: Int, h: Int): SobelResult {
        val mag = FloatArray(w * h)
        val ang = FloatArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val p00 = lum[(y - 1) * w + (x - 1)]
                val p01 = lum[(y - 1) * w + x]
                val p02 = lum[(y - 1) * w + (x + 1)]
                val p10 = lum[y * w + (x - 1)]
                val p12 = lum[y * w + (x + 1)]
                val p20 = lum[(y + 1) * w + (x - 1)]
                val p21 = lum[(y + 1) * w + x]
                val p22 = lum[(y + 1) * w + (x + 1)]

                val gx = -p00 + p02 - 2f * p10 + 2f * p12 - p20 + p22
                val gy = -p00 - 2f * p01 - p02 + p20 + 2f * p21 + p22
                val idx = y * w + x
                mag[idx] = hypot(gx, gy)
                ang[idx] = atan2(gy, gx)
            }
        }
        return SobelResult(mag, ang)
    }

    private fun computeBoxBlur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceAtLeast(1)
        val integral = DoubleArray((w + 1) * (h + 1))
        for (y in 1..h) {
            var rowSum = 0.0
            for (x in 1..w) {
                rowSum += src[(y - 1) * w + (x - 1)]
                integral[y * (w + 1) + x] = integral[(y - 1) * (w + 1) + x] + rowSum
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - r)
            val y1 = min(h - 1, y + r) + 1
            for (x in 0 until w) {
                val x0 = max(0, x - r)
                val x1 = min(w - 1, x + r) + 1
                val area = ((x1 - x0) * (y1 - y0)).toDouble()
                val sum = integral[y1 * (w + 1) + x1] -
                    integral[y0 * (w + 1) + x1] -
                    integral[y1 * (w + 1) + x0] +
                    integral[y0 * (w + 1) + x0]
                out[y * w + x] = (sum / area).toFloat()
            }
        }
        return out
    }

    private fun renderOutline(
        lum: FloatArray,
        sobelMag: FloatArray,
        w: Int,
        h: Int,
        thickness: Int
    ): IntArray {
        val localMean = computeBoxBlur(lum, w, h, radius = 7)
        val edge = BooleanArray(w * h)
        // Combine Sobel contours with adaptive local difference-of-means (XDoG style)
        // so both bold outer silhouettes and crisp inner details (eyes, petals) stay clean.
        val edgeThreshold = 46f
        for (i in edge.indices) {
            val isStrongGradient = sobelMag[i] > edgeThreshold
            val isLocalInk = (localMean[i] - lum[i]) > 16f && sobelMag[i] > 20f
            edge[i] = isStrongGradient || isLocalInk
        }
        val cleaned = removeIsolatedSpecks(edge, w, h)
        val dilated = dilateMask(cleaned, w, h, radius = (thickness - 1).coerceIn(0, 3))
        return IntArray(w * h) { if (dilated[it]) TONE_BLACK else TONE_WHITE }
    }

    private fun renderStandardGraywash(
        lum: FloatArray,
        sobelMag: FloatArray,
        w: Int,
        h: Int,
        thickness: Int,
        shadingStrength: Int
    ): IntArray {
        val outline = renderOutline(lum, sobelMag, w, h, thickness)
        val smoothTone = computeBoxBlur(lum, w, h, radius = 4)
        // Strictly quantizes to 3 exact thermal-printer levels: BLACK, GRAY, WHITE.
        val strength = shadingStrength.coerceIn(0, 100) / 100f
        val blackCut = 38f + strength * 34f     // Darker core shadows
        val grayCut = 118f + strength * 76f     // Mid-tone graywash zone
        val out = IntArray(w * h)
        for (i in out.indices) {
            out[i] = if (outline[i] == TONE_BLACK) {
                TONE_BLACK
            } else {
                val t = smoothTone[i]
                when {
                    t < blackCut -> TONE_BLACK
                    t < grayCut -> TONE_GRAY
                    else -> TONE_WHITE
                }
            }
        }
        return out
    }

    private fun renderCrossHatch(
        lum: FloatArray,
        sobel: SobelResult,
        w: Int,
        h: Int,
        thickness: Int,
        hatchDensity: Int,
        seed: Int,
        edgeBoost: Boolean = false
    ): IntArray {
        val outline = renderOutline(lum, sobel.magnitude, w, h, thickness)
        val smoothTone = computeBoxBlur(lum, w, h, radius = 3)
        val out = outline.copyOf()

        // Spacing decreases as hatchDensity increases (tighter pen hatching lines).
        val density = hatchDensity.coerceIn(10, 100) / 100f
        val primarySpacing = (13f - density * 7f).coerceIn(5f, 13f)
        val secondarySpacing = primarySpacing * 1.15f
        val phaseOffset = (seed % 7) * 0.7f

        // Compute directional hatching directly from the perpendicular of the image gradient field
        // so strokes follow facial/petal form rather than looking like a flat stamped grid.
        val cos45 = cos(PI / 4.0).toFloat()
        val sin45 = sin(PI / 4.0).toFloat()

        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                if (out[idx] == TONE_BLACK) continue

                val tone = smoothTone[idx]
                if (tone > 195f && !edgeBoost) continue

                val mag = sobel.magnitude[idx]
                val tangentAngle = if (mag > 18f) sobel.angle[idx] + (PI.toFloat() * 0.5f) else (PI.toFloat() * 0.25f)
                val proj1 = if (mag > 24f) {
                    x * cos(tangentAngle) + y * sin(tangentAngle) + phaseOffset
                } else {
                    x * cos45 + y * sin45 + phaseOffset
                }
                val proj2 = -x * sin45 + y * cos45 + phaseOffset

                val stripe1 = abs(proj1 % primarySpacing) < 1.15f
                val stripe2 = abs(proj2 % secondarySpacing) < 1.15f

                val drawHatch = when {
                    tone < 65f -> stripe1 || stripe2 || (((x + y + seed) and 3) == 0)
                    tone < 130f -> stripe1 || stripe2
                    tone < 185f -> stripe1
                    else -> edgeBoost && mag > 28f && stripe1
                }
                if (drawHatch) {
                    out[idx] = TONE_BLACK
                }
            }
        }
        return out
    }

    private fun removeIsolatedSpecks(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = mask.copyOf()
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                if (!mask[idx]) continue
                var neighbors = 0
                if (mask[(y - 1) * w + x]) neighbors++
                if (mask[(y + 1) * w + x]) neighbors++
                if (mask[y * w + (x - 1)]) neighbors++
                if (mask[y * w + (x + 1)]) neighbors++
                if (mask[(y - 1) * w + (x - 1)]) neighbors++
                if (mask[(y - 1) * w + (x + 1)]) neighbors++
                if (mask[(y + 1) * w + (x - 1)]) neighbors++
                if (mask[(y + 1) * w + (x + 1)]) neighbors++
                if (neighbors < 2) out[idx] = false
            }
        }
        return out
    }

    private fun dilateMask(mask: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return mask
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                if (!mask[y * w + x]) continue
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                for (yy in y0..y1) {
                    val row = yy * w
                    for (xx in x0..x1) {
                        out[row + xx] = true
                    }
                }
            }
        }
        return out
    }

    private fun addWhiteMargin(bitmap: Bitmap, marginFraction: Float): Bitmap {
        val padX = (bitmap.width * marginFraction).roundToInt().coerceAtLeast(8)
        val padY = (bitmap.height * marginFraction).roundToInt().coerceAtLeast(8)
        val out = Bitmap.createBitmap(
            bitmap.width + padX * 2,
            bitmap.height + padY * 2,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, padX.toFloat(), padY.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
