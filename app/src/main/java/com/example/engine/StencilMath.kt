package com.example.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure JVM math module for InkTrace.
 * Handles physical millimeter <-> pixel conversions, printer calibration scale factors,
 * multi-page tiling geometry, bicubic mesh warp + cylindrical sleeve bending,
 * edge IoU silhouette verification, and credit/money-back policy calculations.
 */

const val MM_PER_INCH = 25.4
const val PT_PER_INCH = 72.0
const val CALIBRATION_REFERENCE_MM = 100.0
const val CALIBRATION_STALE_DAYS = 30L
const val MS_PER_DAY = 86_400_000L

enum class StencilStyle(val wireName: String, val displayName: String, val description: String) {
    OUTLINE("outline", "Outline", "Crisp uniform linework — classic purple transfer look"),
    STANDARD("standard", "Standard", "Outline + 3-level graywash tuned for thermal printers"),
    HATCHING("hatching", "Hatching", "Directional cross-hatch shading for realism pieces");

    companion object {
        fun fromWire(value: String?): StencilStyle =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: OUTLINE
    }
}

enum class WarpPreset(val wireName: String, val displayName: String) {
    FLAT("flat", "Flat"),
    FOREARM("forearm", "Forearm Taper"),
    FULL_ARM("full_arm", "Full Arm Wrap"),
    THIGH("thigh", "Thigh"),
    CUSTOM("custom", "Custom");

    companion object {
        fun fromWire(value: String?): WarpPreset =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: FLAT
    }
}

enum class PrinterMode(
    val wireName: String,
    val displayName: String,
    val pageWidthMm: Double,
    val pageHeightMm: Double,
    val marginMm: Double,
    val overlapMm: Double
) {
    INKJET_A4("inkjet", "A4 Inkjet / AirPrint", 210.0, 297.0, 10.0, 10.0),
    PDF_EXACT("pdf", "Exact-mm PDF Export", 210.0, 297.0, 10.0, 10.0),
    THERMAL_80("thermal_80mm", "80mm Thermal Strip", 80.0, 240.0, 4.0, 8.0),
    THERMAL_58("thermal_58mm", "58mm Thermal Strip", 58.0, 200.0, 3.0, 8.0);

    companion object {
        fun fromWire(value: String?): PrinterMode =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: INKJET_A4
    }
}

data class Vec2(val x: Float, val y: Float)

data class TilePage(
    val row: Int,
    val col: Int,
    val label: String,
    val sourceLeftMm: Double,
    val sourceTopMm: Double,
    val sourceWidthMm: Double,
    val sourceHeightMm: Double,
    val pageWidthMm: Double,
    val pageHeightMm: Double,
    val marginMm: Double,
    val overlapMm: Double
)

data class TilingPlan(
    val cols: Int,
    val rows: Int,
    val totalPages: Int,
    val pages: List<TilePage>,
    val designWidthMm: Double,
    val designHeightMm: Double,
    val summary: String
)

data class LedgerEntryRecord(
    val idempotencyKey: String,
    val entryType: String,
    val amount: Int
)

object StencilMath {

    /**
     * Converts a physical millimeter length to raster pixels at the requested DPI.
     * scaleFactor corrects real-world printer stretch/shrink (100.0 / measuredMm).
     * Never silently scales to fit page.
     */
    fun mmToPx(mm: Double, dpi: Int, scaleFactor: Double = 1.0): Int {
        require(mm >= 0.0) { "Millimeter value must be non-negative" }
        require(dpi > 0) { "DPI must be positive" }
        val safeScale = scaleFactor.coerceIn(0.8, 1.2)
        return ((mm * safeScale) / MM_PER_INCH * dpi).roundToInt().coerceAtLeast(1)
    }

    /**
     * Converts a raster pixel length back to physical millimeters at the requested DPI.
     */
    fun pxToMm(px: Double, dpi: Int, scaleFactor: Double = 1.0): Double {
        require(px >= 0.0) { "Pixel value must be non-negative" }
        require(dpi > 0) { "DPI must be positive" }
        val safeScale = scaleFactor.coerceIn(0.8, 1.2)
        return (px / dpi * MM_PER_INCH) / safeScale
    }

    /**
     * Converts millimeters to PDF PostScript points (1 inch = 72 pt = 25.4 mm).
     */
    fun mmToPdfPoints(mm: Double, scaleFactor: Double = 1.0): Float {
        val safeScale = scaleFactor.coerceIn(0.8, 1.2)
        return ((mm * safeScale) / MM_PER_INCH * PT_PER_INCH).toFloat()
    }

    /**
     * Computes per-printer calibration factor from a measured 100.0mm test bar.
     * Example: if a printer outputs 98.6mm instead of 100.0mm, factor = 100.0 / 98.6 ≈ 1.0142.
     */
    fun calculateCalibrationFactor(
        referenceMm: Double = CALIBRATION_REFERENCE_MM,
        measuredMm: Double
    ): Double {
        require(referenceMm > 0.0) { "Reference length must be positive" }
        require(measuredMm in 80.0..125.0) { "Measured length must be between 80mm and 125mm" }
        return (referenceMm / measuredMm).coerceIn(0.8, 1.2)
    }

    fun isCalibrationStale(lastCalibratedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastCalibratedAtMs <= 0L) return true
        return (nowMs - lastCalibratedAtMs) >= CALIBRATION_STALE_DAYS * MS_PER_DAY
    }

    fun formatDimension(mm: Double, useInches: Boolean): String {
        return if (useInches) {
            val inches = mm / MM_PER_INCH
            String.format("%.2f in", inches)
        } else {
            String.format("%.1f cm", mm / 10.0)
        }
    }

    /**
     * Computes an exact multi-page tiling grid when a design exceeds printable page area.
     * Each adjacent tile advances by (usableSpan - overlapMm) so consecutive sheets share
     * an overlap seam with alignment crosshairs (+) and labels (A1, A2, B1, ...).
     */
    fun calculateTilingLayout(
        designWidthMm: Double,
        designHeightMm: Double,
        pageWidthMm: Double,
        pageHeightMm: Double,
        marginMm: Double,
        overlapMm: Double
    ): TilingPlan {
        val safeWidth = designWidthMm.coerceAtLeast(10.0)
        val safeHeight = designHeightMm.coerceAtLeast(10.0)
        val usableW = (pageWidthMm - 2.0 * marginMm).coerceAtLeast(20.0)
        val usableH = (pageHeightMm - 2.0 * marginMm).coerceAtLeast(20.0)
        val safeOverlap = overlapMm.coerceIn(0.0, min(usableW, usableH) * 0.4)

        val cols = if (safeWidth <= usableW) 1
        else ceil((safeWidth - safeOverlap) / (usableW - safeOverlap)).toInt().coerceAtLeast(1)

        val rows = if (safeHeight <= usableH) 1
        else ceil((safeHeight - safeOverlap) / (usableH - safeOverlap)).toInt().coerceAtLeast(1)

        val strideX = (usableW - safeOverlap).coerceAtLeast(1.0)
        val strideY = (usableH - safeOverlap).coerceAtLeast(1.0)

        val pages = mutableListOf<TilePage>()
        for (r in 0 until rows) {
            val rowChar = ('A' + (r % 26))
            val srcTop = r * strideY
            val srcH = min(usableH, (safeHeight - srcTop).coerceAtLeast(0.0))
            for (c in 0 until cols) {
                val srcLeft = c * strideX
                val srcW = min(usableW, (safeWidth - srcLeft).coerceAtLeast(0.0))
                val label = "$rowChar${c + 1}"
                pages += TilePage(
                    row = r,
                    col = c,
                    label = label,
                    sourceLeftMm = srcLeft,
                    sourceTopMm = srcTop,
                    sourceWidthMm = srcW,
                    sourceHeightMm = srcH,
                    pageWidthMm = pageWidthMm,
                    pageHeightMm = pageHeightMm,
                    marginMm = marginMm,
                    overlapMm = safeOverlap
                )
            }
        }

        val total = pages.size
        val summary = if (total == 1) {
            "1 page — prints at exact ${String.format("%.0f × %.0f", safeWidth, safeHeight)} mm"
        } else {
            "$total pages (${cols}×${rows}) — tape at the + marks (${safeOverlap.roundToInt()}mm overlap)"
        }
        return TilingPlan(cols, rows, total, pages, safeWidth, safeHeight, summary)
    }

    /**
     * Generates a normalized (gridSize x gridSize) identity mesh in [0, 1] x [0, 1].
     */
    fun createIdentityGrid(gridSize: Int): List<Vec2> {
        val n = gridSize.coerceAtLeast(2)
        val out = ArrayList<Vec2>(n * n)
        for (row in 0 until n) {
            val v = row.toFloat() / (n - 1)
            for (col in 0 until n) {
                val u = col.toFloat() / (n - 1)
                out += Vec2(u, v)
            }
        }
        return out
    }

    /**
     * Produces anatomical curvature preset displacement grids for common tattoo placements.
     */
    fun createPresetGrid(preset: WarpPreset, gridSize: Int): List<Vec2> {
        val n = gridSize.coerceAtLeast(2)
        val base = createIdentityGrid(n)
        return base.map { pt ->
            val uCentered = pt.x - 0.5f // [-0.5, 0.5]
            val vCentered = pt.y - 0.5f // [-0.5, 0.5]
            when (preset) {
                WarpPreset.FLAT, WarpPreset.CUSTOM -> pt
                WarpPreset.FOREARM -> {
                    // Gently tapers toward the wrist (bottom) while maintaining vertical spine alignment.
                    val taper = 1f - 0.24f * pt.y
                    Vec2(0.5f + uCentered * taper, pt.y)
                }
                WarpPreset.FULL_ARM -> {
                    // Cylindrical sleeve wrap + shoulder flare near top.
                    val flare = 1f + 0.14f * (1f - pt.y) - 0.20f * pt.y
                    val arcLift = -0.055f * (1f - 4f * uCentered * uCentered)
                    Vec2(0.5f + uCentered * flare, (pt.y + arcLift).coerceIn(0f, 1f))
                }
                WarpPreset.THIGH -> {
                    // Broad organic taper with subtle outward curve on the lateral edge.
                    val taper = 1f - 0.14f * pt.y + 0.05f * sin(pt.y * PI.toFloat())
                    val curve = 0.03f * cos(vCentered * PI.toFloat()) * (uCentered * 2f)
                    Vec2((0.5f + uCentered * taper + curve * 0.2f).coerceIn(0f, 1f), pt.y)
                }
            }
        }
    }

    /**
     * Resamples a mesh grid when switching between 4x4 and 8x8 resolutions via bilinear lookup.
     */
    fun resampleGrid(oldGrid: List<Vec2>, oldSize: Int, newSize: Int): List<Vec2> {
        if (oldSize == newSize && oldGrid.size == oldSize * oldSize) return oldGrid
        val out = ArrayList<Vec2>(newSize * newSize)
        for (r in 0 until newSize) {
            val v = r.toFloat() / (newSize - 1)
            for (c in 0 until newSize) {
                val u = c.toFloat() / (newSize - 1)
                out += evaluateBicubicMesh(oldGrid, oldSize, u, v, bend = 0f)
            }
        }
        return out
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        // Uniform Catmull-Rom spline interpolates strictly through control points p1 and p2
        // with C1 tangent continuity, avoiding sharp kinks across the tattoo stencil.
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    /**
     * Evaluates a smooth bicubic Catmull-Rom mesh warp plus optional cylindrical sleeve bend
     * at normalized destination coordinate (u, v) in [0, 1].
     *
     * The bend parameter applies a seamless cylindrical projection around the longitudinal axis:
     * bending around a cylinder shifts vertical coordinates proportionally to cos(theta) and
     * compresses horizontal spread via sin(theta)/theta so no tearing or seams occur.
     */
    fun evaluateBicubicMesh(
        grid: List<Vec2>,
        gridSize: Int,
        u: Float,
        v: Float,
        bend: Float
    ): Vec2 {
        val n = gridSize.coerceAtLeast(2)
        if (grid.size != n * n) return Vec2(u, v)

        val fx = u.coerceIn(0f, 1f) * (n - 1)
        val fy = v.coerceIn(0f, 1f) * (n - 1)
        val ix = fx.toInt().coerceIn(0, n - 2)
        val iy = fy.toInt().coerceIn(0, n - 2)
        val tx = fx - ix
        val ty = fy - iy

        fun sample(col: Int, row: Int): Vec2 {
            val sc = col.coerceIn(0, n - 1)
            val sr = row.coerceIn(0, n - 1)
            return grid[sr * n + sc]
        }

        val colXs = FloatArray(4)
        val colYs = FloatArray(4)
        for (j in -1..2) {
            val r = iy + j
            val p0 = sample(ix - 1, r)
            val p1 = sample(ix, r)
            val p2 = sample(ix + 1, r)
            val p3 = sample(ix + 2, r)
            colXs[j + 1] = catmullRom(p0.x, p1.x, p2.x, p3.x, tx)
            colYs[j + 1] = catmullRom(p0.y, p1.y, p2.y, p3.y, tx)
        }

        val meshX = catmullRom(colXs[0], colXs[1], colXs[2], colXs[3], ty)
        val meshY = catmullRom(colYs[0], colYs[1], colYs[2], colYs[3], ty)

        if (abs(bend) < 0.001f) {
            return Vec2(meshX, meshY)
        }

        // Seamless cylindrical sleeve bend along the horizontal axis around u = 0.5
        val uC = meshX - 0.5f
        val maxAngle = bend.coerceIn(-1f, 1f) * (PI.toFloat() * 0.45f)
        val theta = uC * 2f * maxAngle
        val arcDrop = (1f - cos(theta)) * 0.16f * (if (bend >= 0f) 1f else -1f)
        val cylindricalX = if (abs(maxAngle) < 0.01f) {
            meshX
        } else {
            0.5f + 0.5f * (sin(theta) / sin(abs(maxAngle)))
        }
        return Vec2(cylindricalX, meshY + arcDrop)
    }

    /**
     * Computes binary Edge Intersection-over-Union (IoU) between two edge masks.
     * Used by the Hatching pipeline guard to verify silhouette fidelity (>= 0.75).
     */
    fun computeEdgeIoU(sourceEdges: BooleanArray, outputEdges: BooleanArray): Double {
        val len = min(sourceEdges.size, outputEdges.size)
        if (len == 0) return 0.0
        var intersection = 0
        var union = 0
        for (i in 0 until len) {
            val a = sourceEdges[i]
            val b = outputEdges[i]
            if (a && b) intersection++
            if (a || b) union++
        }
        if (union == 0) return 1.0
        return intersection.toDouble() / union.toDouble()
    }

    /**
     * Computes deterministic credit balance from an append-only ledger,
     * deduplicating strictly by idempotencyKey so retries/webhooks never double-charge or double-refund.
     */
    fun computeCreditBalance(entries: List<LedgerEntryRecord>): Int {
        val seenKeys = HashSet<String>()
        var balance = 0
        for (entry in entries) {
            if (entry.idempotencyKey.isBlank()) continue
            if (!seenKeys.add(entry.idempotencyKey)) continue
            when (entry.entryType.lowercase()) {
                "grant", "refund" -> balance += entry.amount.coerceAtLeast(0)
                "consume" -> balance -= entry.amount.coerceAtLeast(0)
            }
        }
        return balance.coerceAtLeast(0)
    }

    /**
     * Computes total consumed credits deduplicated by idempotencyKey.
     */
    fun computeCreditsConsumed(entries: List<LedgerEntryRecord>): Int {
        val seenKeys = HashSet<String>()
        var consumed = 0
        for (entry in entries) {
            if (!seenKeys.add(entry.idempotencyKey)) continue
            if (entry.entryType.equals("consume", ignoreCase = true)) {
                consumed += entry.amount.coerceAtLeast(0)
            }
        }
        return consumed
    }

    /**
     * Enforces 30-day money-back eligibility: first payment only, within 30 days, < 5 credits used.
     */
    fun isEligibleForMoneyBack(
        isFirstPayment: Boolean,
        daysSincePayment: Long,
        creditsUsed: Int
    ): Boolean {
        return isFirstPayment && daysSincePayment in 0L..30L && creditsUsed in 0..4
    }

    /**
     * Evaluates whether a rough freehand closed loop resembles a circle/ellipse and returns
     * its bounding box (left, top, right, bottom) if circularity is high enough.
     */
    fun detectEllipseSnap(points: List<Vec2>): FloatArray? {
        if (points.size < 14) return null
        val start = points.first()
        val end = points.last()
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        val w = maxX - minX
        val h = maxY - minY
        val diag = kotlin.math.hypot(w, h)
        if (diag < 32f || w < 16f || h < 16f) return null

        val closeDist = kotlin.math.hypot(end.x - start.x, end.y - start.y)
        if (closeDist > diag * 0.28f) return null

        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val rx = w * 0.5f
        val ry = h * 0.5f
        var errorSum = 0f
        for (p in points) {
            val nx = (p.x - cx) / rx
            val ny = (p.y - cy) / ry
            val dist = kotlin.math.hypot(nx, ny)
            errorSum += abs(dist - 1f)
        }
        val meanError = errorSum / points.size
        return if (meanError < 0.24f) floatArrayOf(minX, minY, maxX, maxY) else null
    }
}
