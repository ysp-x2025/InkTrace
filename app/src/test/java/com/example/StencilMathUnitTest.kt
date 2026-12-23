package com.example

import com.example.engine.LedgerEntryRecord
import com.example.engine.PrinterMode
import com.example.engine.StencilMath
import com.example.engine.Vec2
import com.example.engine.WarpPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class StencilMathUnitTest {

    @Test
    fun `mm to px and back at 300 dpi is exact`() {
        val px = StencilMath.mmToPx(mm = 100.0, dpi = 300, scaleFactor = 1.0)
        // 100mm / 25.4 * 300 = 1181.10 -> 1181 px
        assertEquals(1181, px)
        val roundTripMm = StencilMath.pxToMm(px.toDouble(), dpi = 300, scaleFactor = 1.0)
        assertEquals(100.0, roundTripMm, 0.15)
    }

    @Test
    fun `calibration factor compensates printer shrinkage accurately`() {
        // Printer printed 98.6mm instead of 100.0mm
        val factor = StencilMath.calculateCalibrationFactor(referenceMm = 100.0, measuredMm = 98.6)
        assertEquals(100.0 / 98.6, factor, 0.0001)
        val adjustedMm = 100.0 * factor
        assertEquals(101.42, adjustedMm, 0.05)
    }

    @Test
    fun `40cm back piece tiles across multiple A4 pages with overlap and labels`() {
        val plan = StencilMath.calculateTilingLayout(
            designWidthMm = 400.0,
            designHeightMm = 500.0,
            pageWidthMm = PrinterMode.INKJET_A4.pageWidthMm,
            pageHeightMm = PrinterMode.INKJET_A4.pageHeightMm,
            marginMm = PrinterMode.INKJET_A4.marginMm,
            overlapMm = PrinterMode.INKJET_A4.overlapMm
        )
        assertTrue(plan.cols >= 2)
        assertTrue(plan.rows >= 2)
        assertEquals(plan.cols * plan.rows, plan.totalPages)
        assertEquals("A1", plan.pages.first().label)
        assertEquals("A2", plan.pages[1].label)
        assertTrue(plan.summary.contains("tape at the + marks"))
    }

    @Test
    fun `small design fits cleanly on a single A4 page`() {
        val plan = StencilMath.calculateTilingLayout(
            designWidthMm = 120.0,
            designHeightMm = 150.0,
            pageWidthMm = 210.0,
            pageHeightMm = 297.0,
            marginMm = 10.0,
            overlapMm = 10.0
        )
        assertEquals(1, plan.totalPages)
        assertEquals("A1", plan.pages.single().label)
    }

    @Test
    fun `bicubic identity warp leaves coordinates invariant`() {
        val grid = StencilMath.createIdentityGrid(4)
        val out = StencilMath.evaluateBicubicMesh(grid, 4, u = 0.37f, v = 0.62f, bend = 0f)
        assertEquals(0.37f, out.x, 0.005f)
        assertEquals(0.62f, out.y, 0.005f)
    }

    @Test
    fun `cylindrical bend produces symmetric vertical arc drop around centerline`() {
        val grid = StencilMath.createIdentityGrid(4)
        val center = StencilMath.evaluateBicubicMesh(grid, 4, u = 0.5f, v = 0.5f, bend = 0.6f)
        val left = StencilMath.evaluateBicubicMesh(grid, 4, u = 0.1f, v = 0.5f, bend = 0.6f)
        val right = StencilMath.evaluateBicubicMesh(grid, 4, u = 0.9f, v = 0.5f, bend = 0.6f)
        assertEquals(left.y, right.y, 0.001f)
        assertTrue(left.y > center.y)
    }

    @Test
    fun `grid resampling converts 4x4 to 8x8 seamlessly`() {
        val grid4 = StencilMath.createPresetGrid(WarpPreset.FOREARM, 4)
        val grid8 = StencilMath.resampleGrid(grid4, 4, 8)
        assertEquals(64, grid8.size)
    }

    @Test
    fun `edge IoU matches expected ratios`() {
        val a = booleanArrayOf(true, true, false, false)
        val b = booleanArrayOf(true, false, true, false)
        // intersection = 1, union = 3
        assertEquals(1.0 / 3.0, StencilMath.computeEdgeIoU(a, b), 0.0001)
        assertEquals(1.0, StencilMath.computeEdgeIoU(a, a), 0.0001)
    }

    @Test
    fun `credit ledger deduplicates idempotency keys and handles refunds`() {
        val entries = listOf(
            LedgerEntryRecord("grant_welcome", "grant", 3),
            LedgerEntryRecord("grant_welcome", "grant", 3), // duplicate retry
            LedgerEntryRecord("consume_j1", "consume", 1),
            LedgerEntryRecord("consume_j1", "consume", 1), // duplicate retry
            LedgerEntryRecord("refund_j1", "refund", 1),
            LedgerEntryRecord("consume_j2", "consume", 1)
        )
        assertEquals(2, StencilMath.computeCreditBalance(entries))
        assertEquals(2, StencilMath.computeCreditsConsumed(entries))
    }

    @Test
    fun `money back eligibility enforces first payment, 30 days, and under 5 credits`() {
        assertTrue(StencilMath.isEligibleForMoneyBack(isFirstPayment = true, daysSincePayment = 10, creditsUsed = 4))
        assertFalse(StencilMath.isEligibleForMoneyBack(isFirstPayment = true, daysSincePayment = 10, creditsUsed = 5))
        assertFalse(StencilMath.isEligibleForMoneyBack(isFirstPayment = false, daysSincePayment = 10, creditsUsed = 1))
        assertFalse(StencilMath.isEligibleForMoneyBack(isFirstPayment = true, daysSincePayment = 31, creditsUsed = 1))
    }

    @Test
    fun `shape snap detects rough circle loop`() {
        val pts = (0..24).map { i ->
            val angle = (i / 24.0) * 2.0 * PI
            Vec2((100.0 + cos(angle) * 50.0).toFloat(), (100.0 + sin(angle) * 50.0).toFloat())
        }
        val rect = StencilMath.detectEllipseSnap(pts)
        assertNotNull(rect)
        assertEquals(50f, rect!![0], 2f)
        assertEquals(150f, rect[2], 2f)
    }
}
