package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.PrinterMode
import com.example.engine.StencilMath
import com.example.engine.StencilPipeline
import com.example.ui.ActiveWorkspaceState
import kotlin.math.roundToInt

private tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * True-Size Printing Sheet with live tiling preview (A1, A2, B1...), 10mm overlap,
 * alignment crosshairs (+), dark-skin inverted output, exact-mm PDF, and native PrintManager.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintSheetScreen(
    workspace: ActiveWorkspaceState,
    calibrationFactor: Double,
    calibrationStale: Boolean,
    useInches: Boolean,
    onBack: () -> Unit,
    onPrint: (PrinterMode, Double, Double, Int, Boolean, Boolean) -> Unit,
    onExportPng: (Boolean) -> Unit,
    onOpenCalibration: () -> Unit
) {
    BackHandler { onBack() }
    var selectedMode by remember { mutableStateOf(PrinterMode.INKJET_A4) }
    var dpi by remember { mutableIntStateOf(300) }
    var inverted by remember { mutableStateOf(false) }

    val aspect = remember(workspace.activeStencilBitmap) {
        val b = workspace.activeStencilBitmap
        if (b != null && b.width > 0) b.height.toDouble() / b.width.toDouble() else 1.25
    }
    var widthMm by remember { mutableDoubleStateOf(workspace.physicalWidthMm) }
    val heightMm = (widthMm * aspect).coerceIn(20.0, 1200.0)

    val tilingPlan = remember(widthMm, heightMm, selectedMode) {
        StencilMath.calculateTilingLayout(
            designWidthMm = widthMm,
            designHeightMm = heightMm,
            pageWidthMm = selectedMode.pageWidthMm,
            pageHeightMm = selectedMode.pageHeightMm,
            marginMm = selectedMode.marginMm,
            overlapMm = selectedMode.overlapMm
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("True-Size Print") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenCalibration, modifier = Modifier.testTag("print_calibrate_button")) {
                        Icon(Icons.Rounded.Straighten, contentDescription = "Printer calibration")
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (calibrationStale) {
                Surface(
                    onClick = onOpenCalibration,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Calibrate printer with 100.0mm steel-ruler bar before printing critical pieces.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Live Tiling Grid Diagram
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = tilingPlan.summary,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    val pageStroke = MaterialTheme.colorScheme.primary
                    val crossCol = MaterialTheme.colorScheme.secondary
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(12.dp))
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cellW = (size.width / tilingPlan.cols) * 0.92f
                            val cellH = (size.height / tilingPlan.rows) * 0.92f
                            val gapX = if (tilingPlan.cols > 1) (size.width - cellW * tilingPlan.cols) / (tilingPlan.cols - 1) else 0f
                            val gapY = if (tilingPlan.rows > 1) (size.height - cellH * tilingPlan.rows) / (tilingPlan.rows - 1) else 0f

                            for (tile in tilingPlan.pages) {
                                val left = tile.col * (cellW + gapX)
                                val top = tile.row * (cellH + gapY)
                                drawRect(
                                    color = if (inverted) Color.Black else Color.White,
                                    topLeft = Offset(left, top),
                                    size = Size(cellW, cellH)
                                )
                                drawRect(
                                    color = pageStroke,
                                    topLeft = Offset(left, top),
                                    size = Size(cellW, cellH),
                                    style = Stroke(width = 2.dp.toPx())
                                )
                                // Corner + alignment marks
                                val m = 5.dp.toPx()
                                listOf(
                                    Offset(left + m, top + m),
                                    Offset(left + cellW - m, top + m),
                                    Offset(left + m, top + cellH - m),
                                    Offset(left + cellW - m, top + cellH - m)
                                ).forEach { c ->
                                    drawLine(crossCol, Offset(c.x - 4.dp.toPx(), c.y), Offset(c.x + 4.dp.toPx(), c.y), 1.5.dp.toPx())
                                    drawLine(crossCol, Offset(c.x, c.y - 4.dp.toPx()), Offset(c.x, c.y + 4.dp.toPx()), 1.5.dp.toPx())
                                }
                            }
                        }
                        // Overlay page labels concisely
                        Text(
                            text = tilingPlan.pages.joinToString(" · ") { it.label },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = "Raster: ${StencilMath.mmToPx(widthMm, dpi, calibrationFactor)} × ${StencilMath.mmToPx(heightMm, dpi, calibrationFactor)} px @ $dpi DPI · Scale ×${String.format("%.4f", calibrationFactor)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Printer mode selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PrinterMode.entries.forEach { mode ->
                    val selected = selectedMode == mode
                    Surface(
                        onClick = { selectedMode = mode },
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            text = mode.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            // Physical width slider (never silent fit-to-page)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Physical Width", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "${StencilMath.formatDimension(widthMm, useInches)} × ${StencilMath.formatDimension(heightMm, useInches)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Slider(
                        value = widthMm.toFloat(),
                        onValueChange = { widthMm = it.toDouble() },
                        valueRange = 40f..450f,
                        modifier = Modifier.testTag("print_width_slider")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(80.0 to "8cm", 120.0 to "12cm", 200.0 to "20cm", 400.0 to "40cm Back").forEach { (mm, label) ->
                            Surface(
                                onClick = { widthMm = mm },
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(label, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Dark-Skin Inverted Output", style = MaterialTheme.typography.labelLarge)
                            Text("White lines on pure black transfer", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = inverted, onCheckedChange = { inverted = it })
                    }
                }
            }

            // Print / Export PDF / Export PNG actions
            Button(
                onClick = { onPrint(selectedMode, widthMm, heightMm, dpi, inverted, false) },
                modifier = Modifier.fillMaxWidth().height(54.dp).testTag("print_now_button")
            ) {
                Icon(Icons.Rounded.Print, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Print True-Size (${tilingPlan.totalPages} ${if (tilingPlan.totalPages == 1) "page" else "pages"})")
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { onPrint(selectedMode, widthMm, heightMm, dpi, inverted, true) },
                    modifier = Modifier.weight(1f).height(50.dp).testTag("export_pdf_button")
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Exact-mm PDF")
                }
                OutlinedButton(
                    onClick = { onExportPng(false) },
                    modifier = Modifier.weight(1f).height(50.dp)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("2K PNG")
                }
            }
            Text(
                text = "Thermal BLE (Phomemo M02/M083 direct GATT) is not paired in this build; export the 58mm/80mm strip PDF to your printer companion app for exact millimeter transfer.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/**
 * Fullscreen Tattoo Mode:
 * - FLAG_KEEP_SCREEN_ON wake lock always enabled while open
 * - Invert toggle (white lines on pure black for dark-skin transfer)
 * - Brightness boost (100% screen brightness, restored cleanly on exit)
 * - Pinch-zoom & pan
 * - Double-tap hides/shows controls
 * - Exit requires confirmation dialog
 */
@Composable
fun TattooModeScreen(
    stencilBitmap: Bitmap?,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var inverted by remember { mutableStateOf(false) }
    var brightnessBoost by remember { mutableStateOf(true) }
    var controlsVisible by remember { mutableStateOf(true) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    BackHandler { showExitConfirm = true }

    DisposableEffect(activity, brightnessBoost) {
        val window = activity?.window
        val originalBrightness = window?.attributes?.screenBrightness ?: -1f
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (window != null) {
            val attrs = window.attributes
            attrs.screenBrightness = if (brightnessBoost) 1.0f else originalBrightness
            window.attributes = attrs
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (window != null) {
                val attrs = window.attributes
                attrs.screenBrightness = originalBrightness
                window.attributes = attrs
            }
        }
    }

    val rendered = remember(stencilBitmap, inverted) {
        when {
            stencilBitmap == null -> null
            inverted -> StencilPipeline.invertBitmap(stencilBitmap)
            else -> stencilBitmap
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (inverted) Color.Black else Color.White)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { controlsVisible = !controlsVisible })
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(0.6f, 5f)
                    offset += pan
                }
            }
    ) {
        if (rendered != null) {
            Image(
                bitmap = rendered.asImageBitmap(),
                contentDescription = "Fullscreen Tattoo Mode stencil",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = "WAKE LOCK ON · DOUBLE-TAP TO HIDE",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
                Surface(
                    onClick = { showExitConfirm = true },
                    color = Color.Black.copy(alpha = 0.78f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.testTag("tattoo_mode_close_button")
                ) {
                    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, contentDescription = "Exit Tattoo Mode", tint = Color.White)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.78f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { inverted = !inverted },
                        modifier = Modifier.testTag("tattoo_mode_invert_button")
                    ) {
                        Icon(Icons.Rounded.Contrast, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (inverted) "Standard" else "Invert", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = { brightnessBoost = !brightnessBoost }) {
                        Icon(
                            Icons.Rounded.BrightnessHigh,
                            contentDescription = null,
                            tint = if (brightnessBoost) MaterialTheme.colorScheme.tertiary else Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (brightnessBoost) "Max Bright" else "Normal", color = Color.White)
                    }
                }
            }
        }
    }

    if (showExitConfirm) {
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text(stringResource(R.string.exit_tattoo_mode_title)) },
            text = { Text(stringResource(R.string.exit_tattoo_mode_body)) },
            confirmButton = {
                Button(onClick = {
                    showExitConfirm = false
                    onExit()
                }) { Text("Exit") }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirm = false }) { Text("Stay") }
            }
        )
    }
}
