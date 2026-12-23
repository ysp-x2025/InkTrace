package com.example.engine

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * True-size printing engine using Android PdfDocument + native PrintManager.
 *
 * Truth rule: PostScript points are strictly 72 pt / inch (1 inch = 25.4 mm).
 * Designs larger than printable page bounds NEVER silently scale-to-fit —
 * they tile automatically with 10mm overlap, alignment crosshairs (+), and labels (A1, A2, ...).
 */
object PrintEngine {

    /**
     * Generates an exact 100.0 mm physical calibration PDF with 1mm/5mm/10mm ticks
     * and a fiducial QR-style alignment square.
     */
    suspend fun generateCalibrationPdf(context: Context): File = withContext(Dispatchers.IO) {
        val pageW = StencilMath.mmToPdfPoints(210.0)
        val pageH = StencilMath.mmToPdfPoints(297.0)
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW.roundToInt(), pageH.roundToInt(), 1).create())
        val canvas = page.canvas
        canvas.drawColor(Color.WHITE)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 18f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = 10.5f
            typeface = Typeface.SANS_SERIF
        }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            strokeWidth = 2.0f
            style = Paint.Style.STROKE
        }
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            strokeWidth = 0.8f
        }

        val leftX = StencilMath.mmToPdfPoints(55.0)
        val barWidthPt = StencilMath.mmToPdfPoints(100.0)
        val topY = StencilMath.mmToPdfPoints(75.0)

        canvas.drawText("INKTRACE CALIBRATION SHEET", leftX, StencilMath.mmToPdfPoints(42.0), titlePaint)
        canvas.drawText("Print at 100% / Actual Size (disable Fit-to-Page).", leftX, StencilMath.mmToPdfPoints(52.0), bodyPaint)
        canvas.drawText("Measure between the 0 and 100 marks with a steel ruler.", leftX, StencilMath.mmToPdfPoints(59.0), bodyPaint)

        // Horizontal 100.0mm reference bar
        canvas.drawLine(leftX, topY, leftX + barWidthPt, topY, barPaint)
        for (mm in 0..100) {
            val tx = leftX + StencilMath.mmToPdfPoints(mm.toDouble())
            val tickLen = when {
                mm % 10 == 0 -> StencilMath.mmToPdfPoints(7.5)
                mm % 5 == 0 -> StencilMath.mmToPdfPoints(4.5)
                else -> StencilMath.mmToPdfPoints(2.5)
            }
            canvas.drawLine(tx, topY, tx, topY + tickLen, tickPaint)
            if (mm % 10 == 0) {
                canvas.drawText(
                    "$mm",
                    tx - if (mm >= 100) 8f else if (mm >= 10) 5f else 2.5f,
                    topY + tickLen + 11f,
                    bodyPaint
                )
            }
        }
        canvas.drawText("100.0 mm EXACT", leftX + barWidthPt * 0.34f, topY - 12f, titlePaint)

        // Vertical 100.0mm bar to verify Y-axis aspect ratio
        val vX = StencilMath.mmToPdfPoints(55.0)
        val vTop = StencilMath.mmToPdfPoints(115.0)
        val vLen = StencilMath.mmToPdfPoints(100.0)
        canvas.drawLine(vX, vTop, vX, vTop + vLen, barPaint)
        for (mm in 0..100 step 5) {
            val ty = vTop + StencilMath.mmToPdfPoints(mm.toDouble())
            val len = if (mm % 10 == 0) StencilMath.mmToPdfPoints(6.5) else StencilMath.mmToPdfPoints(3.5)
            canvas.drawLine(vX, ty, vX + len, ty, tickPaint)
        }
        canvas.drawText("Y-AXIS 100.0 mm", vX + StencilMath.mmToPdfPoints(10.0), vTop + vLen * 0.5f, bodyPaint)

        // Fiducial marker square (25x25 mm)
        val fidX = StencilMath.mmToPdfPoints(130.0)
        val fidY = StencilMath.mmToPdfPoints(155.0)
        val fidSize = StencilMath.mmToPdfPoints(25.0)
        val fillPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
        canvas.drawRect(fidX, fidY, fidX + fidSize, fidY + fidSize, barPaint)
        canvas.drawRect(fidX + 5f, fidY + 5f, fidX + 20f, fidY + 20f, fillPaint)
        canvas.drawRect(fidX + fidSize - 20f, fidY + 5f, fidX + fidSize - 5f, fidY + 20f, fillPaint)
        canvas.drawRect(fidX + 5f, fidY + fidSize - 20f, fidX + 20f, fidY + fidSize - 5f, fillPaint)
        canvas.drawText("25mm ID", fidX + 10f, fidY + fidSize + 13f, bodyPaint)

        doc.finishPage(page)
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "inktrace_calibration_100mm.pdf")
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        file
    }

    /**
     * Generates a true-size single or multi-page tiled PDF of a stencil bitmap.
     */
    suspend fun generateStencilPdf(
        context: Context,
        stencilBitmap: Bitmap,
        title: String,
        designWidthMm: Double,
        designHeightMm: Double,
        mode: PrinterMode,
        calibrationScaleFactor: Double,
        inverted: Boolean
    ): Pair<File, TilingPlan> = withContext(Dispatchers.IO) {
        val bitmapToPrint = if (inverted) StencilPipeline.invertBitmap(stencilBitmap) else stencilBitmap
        val plan = StencilMath.calculateTilingLayout(
            designWidthMm = designWidthMm,
            designHeightMm = designHeightMm,
            pageWidthMm = mode.pageWidthMm,
            pageHeightMm = mode.pageHeightMm,
            marginMm = mode.marginMm,
            overlapMm = mode.overlapMm
        )

        val doc = PdfDocument()
        val cutBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GRAY
            style = Paint.Style.STROKE
            strokeWidth = 0.7f
            pathEffect = DashPathEffect(floatArrayOf(5f, 4f), 0f)
        }
        val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (inverted) Color.WHITE else Color.rgb(78, 37, 168)
            strokeWidth = 1.2f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = 9.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        val scale = calibrationScaleFactor.coerceIn(0.8, 1.2)

        for ((index, tile) in plan.pages.withIndex()) {
            val pageW = StencilMath.mmToPdfPoints(tile.pageWidthMm).roundToInt()
            val pageH = StencilMath.mmToPdfPoints(tile.pageHeightMm).roundToInt()
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, index + 1).create())
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            val marginPt = StencilMath.mmToPdfPoints(tile.marginMm)
            val srcLeftPx = (tile.sourceLeftMm / designWidthMm * bitmapToPrint.width).roundToInt().coerceIn(0, bitmapToPrint.width - 1)
            val srcTopPx = (tile.sourceTopMm / designHeightMm * bitmapToPrint.height).roundToInt().coerceIn(0, bitmapToPrint.height - 1)
            val srcRightPx = ((tile.sourceLeftMm + tile.sourceWidthMm) / designWidthMm * bitmapToPrint.width).roundToInt().coerceIn(srcLeftPx + 1, bitmapToPrint.width)
            val srcBottomPx = ((tile.sourceTopMm + tile.sourceHeightMm) / designHeightMm * bitmapToPrint.height).roundToInt().coerceIn(srcTopPx + 1, bitmapToPrint.height)

            val destW = StencilMath.mmToPdfPoints(tile.sourceWidthMm, scale)
            val destH = StencilMath.mmToPdfPoints(tile.sourceHeightMm, scale)
            val destRect = RectF(marginPt, marginPt, marginPt + destW, marginPt + destH)

            if (inverted) {
                val bg = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
                canvas.drawRect(destRect, bg)
            }
            canvas.drawBitmap(
                bitmapToPrint,
                Rect(srcLeftPx, srcTopPx, srcRightPx, srcBottomPx),
                destRect,
                Paint(Paint.FILTER_BITMAP_FLAG)
            )

            // Alignment border + crosshairs (+) at all four corners of the active tile
            canvas.drawRect(destRect, cutBorderPaint)
            drawCrosshair(canvas, destRect.left, destRect.top, crossPaint)
            drawCrosshair(canvas, destRect.right, destRect.top, crossPaint)
            drawCrosshair(canvas, destRect.left, destRect.bottom, crossPaint)
            drawCrosshair(canvas, destRect.right, destRect.bottom, crossPaint)

            // Footer metadata label
            val footerY = pageH - max(8f, marginPt * 0.45f)
            val footer = "INKTRACE · ${tile.label} (${index + 1}/${plan.totalPages}) · ${title.take(22)} · ${String.format("%.0f×%.0fmm", designWidthMm, designHeightMm)} · x${String.format("%.3f", scale)}"
            canvas.drawText(footer, marginPt, footerY, labelPaint)

            doc.finishPage(page)
        }

        if (bitmapToPrint != stencilBitmap) bitmapToPrint.recycle()

        val safeName = title.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "stencil" }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "inktrace_${safeName}_${plan.totalPages}p.pdf")
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        file to plan
    }

    private fun drawCrosshair(canvas: Canvas, cx: Float, cy: Float, paint: Paint) {
        val arm = 8f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, paint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, paint)
    }

    /**
     * Dispatches any generated PDF file to the native Android PrintManager (AirPrint/Inkjet/Save PDF).
     */
    fun launchSystemPrint(context: Context, pdfFile: File, jobName: String) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder(pdfFile.name)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                try {
                    FileInputStream(pdfFile).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            input.copyTo(output)
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.localizedMessage)
                }
            }
        }
        printManager.print(jobName, adapter, PrintAttributes.Builder().build())
    }

    fun shareFile(context: Context, file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export InkTrace File"))
    }
}
