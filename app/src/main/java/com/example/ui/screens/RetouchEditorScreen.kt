package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RectF as AndroidRectF
import android.graphics.Typeface
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.engine.StencilMath
import com.example.engine.Vec2
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class RetouchTool(val label: String) {
    BRUSH("Brush"),
    ERASER("Eraser"),
    LINE("Line 15°"),
    SHAPE_SNAP("Shape"),
    DODGE("Lighten"),
    BURN("Darken"),
    TEXT("Text")
}

private data class DrawStroke(
    val tool: RetouchTool,
    val points: List<Vec2>,
    val pressures: List<Float>,
    val widthPx: Float,
    val opacity: Float,
    val snapRect: FloatArray? = null,
    val textContent: String = ""
)

/**
 * Pro-grade stylus-aware Retouch Editor:
 * - Pressure & tilt aware Brush / Eraser (reads MotionEvent.pressure + AXIS_TILT)
 * - Exponential Moving Average (EMA) stroke smoothing (0–100%)
 * - Straight line with optional 15° angle snapping
 * - Shape Snap (rough closed loops snap to exact ellipse/circle)
 * - Dodge / Burn graywash lightening & darkening
 * - Text stamp rasterized on export
 * - Base stencil layer + freehand editable layer, merged cleanly on save
 * - >= 100-step undo / redo stack
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun RetouchEditorScreen(
    baseBitmap: Bitmap?,
    defaultSmoothing: Int,
    onBack: () -> Unit,
    onSaveMerged: (Bitmap) -> Unit
) {
    BackHandler { onBack() }

    var activeTool by remember { mutableStateOf(RetouchTool.BRUSH) }
    var brushWidth by remember { mutableFloatStateOf(8f) }
    var brushOpacity by remember { mutableFloatStateOf(1f) }
    var smoothingPct by remember { mutableFloatStateOf(defaultSmoothing.toFloat()) }
    var showBaseLayer by remember { mutableStateOf(true) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var lastPressureReadout by remember { mutableFloatStateOf(1f) }

    val strokes = remember { mutableStateListOf<DrawStroke>() }
    val redoStack = remember { mutableStateListOf<DrawStroke>() }

    var livePoints by remember { mutableStateOf<List<Vec2>>(emptyList()) }
    var livePressures by remember { mutableStateOf<List<Float>>(emptyList()) }
    var showTextDialog by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("MOM") }

    val pushStroke: (DrawStroke) -> Unit = { stroke ->
        strokes.add(stroke)
        if (strokes.size > 140) strokes.removeAt(0)
        redoStack.clear()
    }

    fun mergeLayers(): Bitmap? {
        val base = baseBitmap ?: return null
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(out)
        canvas.drawColor(AndroidColor.WHITE)
        if (showBaseLayer) {
            canvas.drawBitmap(base, 0f, 0f, AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG))
        }
        val sx = if (canvasSize.width > 0) base.width.toFloat() / canvasSize.width.toFloat() else 1f
        val sy = if (canvasSize.height > 0) base.height.toFloat() / canvasSize.height.toFloat() else 1f
        val avgScale = (sx + sy) * 0.5f

        for (s in strokes) {
            val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                style = AndroidPaint.Style.STROKE
                strokeCap = AndroidPaint.Cap.ROUND
                strokeJoin = AndroidPaint.Join.ROUND
                val alpha = (s.opacity * 255).roundToInt().coerceIn(10, 255)
                color = when (s.tool) {
                    RetouchTool.ERASER -> AndroidColor.WHITE
                    RetouchTool.DODGE -> AndroidColor.argb((alpha * 0.35f).roundToInt(), 255, 255, 255)
                    RetouchTool.BURN -> AndroidColor.argb((alpha * 0.35f).roundToInt(), 20, 20, 20)
                    else -> AndroidColor.argb(alpha, 0, 0, 0)
                }
                strokeWidth = (s.widthPx * avgScale).coerceAtLeast(1.5f)
            }
            when {
                s.tool == RetouchTool.TEXT && s.points.isNotEmpty() -> {
                    val tp = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                        color = AndroidColor.BLACK
                        textSize = (s.widthPx * 3.8f * avgScale).coerceAtLeast(24f)
                        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    }
                    val p = s.points.first()
                    canvas.drawText(s.textContent, p.x * sx, p.y * sy, tp)
                }
                s.snapRect != null -> {
                    val r = s.snapRect
                    canvas.drawOval(AndroidRectF(r[0] * sx, r[1] * sy, r[2] * sx, r[3] * sy), paint)
                }
                s.points.size >= 2 -> {
                    for (i in 1 until s.points.size) {
                        val a = s.points[i - 1]
                        val b = s.points[i]
                        val pr = s.pressures.getOrElse(i) { 1f }.coerceIn(0.25f, 1.5f)
                        paint.strokeWidth = (s.widthPx * pr * avgScale).coerceAtLeast(1f)
                        canvas.drawLine(a.x * sx, a.y * sy, b.x * sx, b.y * sy, paint)
                    }
                }
            }
        }
        return out
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Retouch Editor") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        enabled = strokes.isNotEmpty(),
                        onClick = {
                            val last = strokes.removeAt(strokes.lastIndex)
                            redoStack.add(last)
                        },
                        modifier = Modifier.testTag("retouch_undo_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                    }
                    IconButton(
                        enabled = redoStack.isNotEmpty(),
                        onClick = {
                            val next = redoStack.removeAt(redoStack.lastIndex)
                            strokes.add(next)
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                    }
                    IconButton(
                        onClick = { showBaseLayer = !showBaseLayer }
                    ) {
                        Icon(
                            Icons.Rounded.Layers,
                            contentDescription = "Toggle base stencil layer",
                            tint = if (showBaseLayer) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = {
                            mergeLayers()?.let(onSaveMerged)
                        },
                        modifier = Modifier.testTag("retouch_save_button")
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = "Save merged stencil", tint = MaterialTheme.colorScheme.secondary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Zoom & pressure telemetry strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ZOOM ${(zoom * 100).roundToInt()}% · P=${String.format("%.2f", lastPressureReadout)} · ${strokes.size} strokes",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Row {
                    IconButton(onClick = { zoom = (zoom - 0.25f).coerceAtLeast(0.5f) }) {
                        Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out", modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = { zoom = (zoom + 0.25f).coerceAtMost(8f) }) {
                        Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in", modifier = Modifier.size(20.dp))
                    }
                }
            }

            // Checkerboard drawing canvas with real MotionEvent pressure & tilt
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                val baseImg = remember(baseBitmap) { baseBitmap?.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                        }
                        .onSizeChanged { canvasSize = it }
                        .pointerInteropFilter { event ->
                            val rawX = event.x
                            val rawY = event.y
                            // Read real stylus pressure & tilt dynamics for S-Pen / Android stylus
                            val tilt = event.getAxisValue(MotionEvent.AXIS_TILT)
                            val pressure = (event.pressure.coerceIn(0.15f, 1.4f)) * (1f + (tilt * 0.12f))
                            lastPressureReadout = pressure

                            val alphaSmooth = (1f - (smoothingPct / 100f) * 0.85f).coerceIn(0.15f, 1f)

                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    if (activeTool == RetouchTool.TEXT) {
                                        livePoints = listOf(Vec2(rawX, rawY))
                                        showTextDialog = true
                                    } else {
                                        livePoints = listOf(Vec2(rawX, rawY))
                                        livePressures = listOf(pressure)
                                    }
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (activeTool == RetouchTool.LINE && livePoints.isNotEmpty()) {
                                        val start = livePoints.first()
                                        val dx = rawX - start.x
                                        val dy = rawY - start.y
                                        val dist = hypot(dx, dy)
                                        // Optional 15-degree angle snapping for crisp geometric lines
                                        val angle = atan2(dy.toDouble(), dx.toDouble())
                                        val snapAngle = Math.round(angle / (PI / 12.0)) * (PI / 12.0)
                                        val end = Vec2(
                                            (start.x + cos(snapAngle) * dist).toFloat(),
                                            (start.y + sin(snapAngle) * dist).toFloat()
                                        )
                                        livePoints = listOf(start, end)
                                        livePressures = listOf(1f, 1f)
                                    } else if (activeTool != RetouchTool.TEXT) {
                                        val prev = livePoints.lastOrNull()
                                        val nextPt = if (prev != null) {
                                            Vec2(
                                                prev.x + alphaSmooth * (rawX - prev.x),
                                                prev.y + alphaSmooth * (rawY - prev.y)
                                            )
                                        } else Vec2(rawX, rawY)
                                        livePoints = livePoints + nextPt
                                        livePressures = livePressures + pressure
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP -> {
                                    if (activeTool != RetouchTool.TEXT && livePoints.size >= 2) {
                                        val snap = if (activeTool == RetouchTool.SHAPE_SNAP) {
                                            StencilMath.detectEllipseSnap(livePoints)
                                        } else null
                                        pushStroke(
                                            DrawStroke(
                                                tool = activeTool,
                                                points = livePoints,
                                                pressures = livePressures,
                                                widthPx = brushWidth,
                                                opacity = brushOpacity,
                                                snapRect = snap
                                            )
                                        )
                                    }
                                    livePoints = emptyList()
                                    livePressures = emptyList()
                                    true
                                }
                                else -> false
                            }
                        }
                ) {
                    // Checkerboard background
                    val cell = 18.dp.toPx()
                    val cols = (size.width / cell).toInt() + 1
                    val rows = (size.height / cell).toInt() + 1
                    for (r in 0..rows) {
                        for (c in 0..cols) {
                            val light = (r + c) % 2 == 0
                            drawRect(
                                color = if (light) Color(0xFFFFFFFF) else Color(0xFFE6E6EA),
                                topLeft = Offset(c * cell, r * cell),
                                size = androidx.compose.ui.geometry.Size(cell, cell)
                            )
                        }
                    }

                    // Base locked stencil layer
                    if (showBaseLayer && baseImg != null) {
                        drawImage(
                            image = baseImg,
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                        )
                    }

                    fun drawSingleStroke(s: DrawStroke) {
                        val color = when (s.tool) {
                            RetouchTool.ERASER -> Color.White
                            RetouchTool.DODGE -> Color.White.copy(alpha = s.opacity * 0.42f)
                            RetouchTool.BURN -> Color.Black.copy(alpha = s.opacity * 0.35f)
                            else -> Color.Black.copy(alpha = s.opacity)
                        }
                        when {
                            s.snapRect != null -> {
                                val r = s.snapRect
                                drawOval(
                                    color = color,
                                    topLeft = Offset(r[0], r[1]),
                                    size = androidx.compose.ui.geometry.Size(r[2] - r[0], r[3] - r[1]),
                                    style = Stroke(width = s.widthPx)
                                )
                            }
                            s.points.size >= 2 -> {
                                for (i in 1 until s.points.size) {
                                    val a = s.points[i - 1]
                                    val b = s.points[i]
                                    val pr = s.pressures.getOrElse(i) { 1f }.coerceIn(0.25f, 1.5f)
                                    drawLine(
                                        color = color,
                                        start = Offset(a.x, a.y),
                                        end = Offset(b.x, b.y),
                                        strokeWidth = s.widthPx * pr,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }
                    }

                    strokes.forEach { drawSingleStroke(it) }
                    if (livePoints.size >= 2 && activeTool != RetouchTool.TEXT) {
                        drawSingleStroke(
                            DrawStroke(activeTool, livePoints, livePressures, brushWidth, brushOpacity)
                        )
                    }
                }
            }

            // Bottom tool dock + dynamics sliders
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val toolIcons = mapOf(
                            RetouchTool.BRUSH to Icons.Rounded.Brush,
                            RetouchTool.ERASER to Icons.Rounded.AutoFixHigh,
                            RetouchTool.LINE to Icons.Rounded.LinearScale,
                            RetouchTool.SHAPE_SNAP to Icons.Rounded.RadioButtonUnchecked,
                            RetouchTool.DODGE to Icons.Rounded.Contrast,
                            RetouchTool.BURN to Icons.Rounded.Contrast,
                            RetouchTool.TEXT to Icons.Rounded.TextFields
                        )
                        RetouchTool.entries.forEach { tool ->
                            val active = activeTool == tool
                            Surface(
                                onClick = { activeTool = tool },
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.testTag("retouch_tool_${tool.name.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = toolIcons[tool] ?: Icons.Rounded.Brush,
                                        contentDescription = tool.label,
                                        tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        tool.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Size ${brushWidth.roundToInt()}px", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Slider(value = brushWidth, onValueChange = { brushWidth = it }, valueRange = 1f..40f)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Opacity ${(brushOpacity * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Slider(value = brushOpacity, onValueChange = { brushOpacity = it }, valueRange = 0.1f..1f)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Smooth ${smoothingPct.roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Slider(value = smoothingPct, onValueChange = { smoothingPct = it }, valueRange = 0f..100f)
                        }
                    }
                }
            }
        }
    }

    if (showTextDialog) {
        AlertDialog(
            onDismissRequest = { showTextDialog = false },
            title = { Text("Stamp Stencil Text") },
            text = {
                OutlinedTextField(
                    value = textDraft,
                    onValueChange = { textDraft = it },
                    label = { Text("Lettering") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (textDraft.isNotBlank() && livePoints.isNotEmpty()) {
                        pushStroke(
                            DrawStroke(
                                tool = RetouchTool.TEXT,
                                points = listOf(livePoints.first()),
                                pressures = listOf(1f),
                                widthPx = brushWidth,
                                opacity = brushOpacity,
                                textContent = textDraft
                            )
                        )
                    }
                    showTextDialog = false
                }) { Text("Place") }
            },
            dismissButton = {
                TextButton(onClick = { showTextDialog = false }) { Text("Cancel") }
            }
        )
    }
}
