package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Grid4x4
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.engine.StencilPipeline
import com.example.engine.Vec2
import com.example.engine.WarpPreset
import com.example.ui.ActiveWorkspaceState
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Non-destructive mesh warp & cylindrical sleeve bend screen with CameraX Ghost Overlay.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WarpScreen(
    workspace: ActiveWorkspaceState,
    onBack: () -> Unit,
    onSetGridSize: (Int) -> Unit,
    onSelectPreset: (WarpPreset) -> Unit,
    onBendChange: (Float) -> Unit,
    onMovePoint: (Int, Vec2) -> Unit,
    onReset: () -> Unit,
    onApplyAndSave: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    var ghostEnabled by remember { mutableStateOf(false) }
    var ghostOpacity by remember { mutableFloatStateOf(0.55f) }
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (granted) ghostEnabled = true
    }

    var previewBitmap by remember { mutableStateOf<Bitmap?>(workspace.activeStencilBitmap) }
    LaunchedEffect(
        workspace.activeStencilBitmap,
        workspace.warpControlPoints,
        workspace.warpGridSize,
        workspace.warpBend
    ) {
        val base = workspace.activeStencilBitmap ?: return@LaunchedEffect
        previewBitmap = StencilPipeline.renderWarpedBitmap(
            source = base,
            grid = workspace.warpControlPoints,
            gridSize = workspace.warpGridSize,
            bend = workspace.warpBend,
            maxEdge = 420
        )
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var draggedIndex by remember { mutableIntStateOf(-1) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Curvature Warp") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onSetGridSize(if (workspace.warpGridSize == 4) 8 else 4) },
                        modifier = Modifier.testTag("warp_grid_toggle")
                    ) {
                        Icon(Icons.Rounded.Grid4x4, contentDescription = "Toggle 4x4 or 8x8 mesh grid")
                    }
                    IconButton(onClick = onReset, modifier = Modifier.testTag("warp_reset_button")) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset warp")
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(if (ghostEnabled) Color.Black else MaterialTheme.colorScheme.surface)
                    .onSizeChanged { canvasSize = it }
            ) {
                if (ghostEnabled && hasCameraPerm) {
                    CameraGhostPreview(modifier = Modifier.fillMaxSize())
                }
                previewBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Warped stencil preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(18.dp)
                            .alpha(if (ghostEnabled) ghostOpacity else 1f)
                    )
                }

                // Interactive draggable mesh control grid overlay
                if (!ghostEnabled) {
                    val lineCol = MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                    val nodeCol = MaterialTheme.colorScheme.primary
                    val n = workspace.warpGridSize
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(18.dp)
                            .pointerInput(n, workspace.warpControlPoints) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        val w = size.width.toFloat().coerceAtLeast(1f)
                                        val h = size.height.toFloat().coerceAtLeast(1f)
                                        var best = -1
                                        var bestDist = 48.dp.toPx()
                                        workspace.warpControlPoints.forEachIndexed { idx, pt ->
                                            val d = hypot(pt.x * w - start.x, pt.y * h - start.y)
                                            if (d < bestDist) {
                                                bestDist = d
                                                best = idx
                                            }
                                        }
                                        draggedIndex = best
                                    },
                                    onDragEnd = { draggedIndex = -1 },
                                    onDragCancel = { draggedIndex = -1 },
                                    onDrag = { change, _ ->
                                        if (draggedIndex >= 0) {
                                            change.consume()
                                            val w = size.width.toFloat().coerceAtLeast(1f)
                                            val h = size.height.toFloat().coerceAtLeast(1f)
                                            onMovePoint(
                                                draggedIndex,
                                                Vec2(change.position.x / w, change.position.y / h)
                                            )
                                        }
                                    }
                                )
                            }
                    ) {
                        val pts = workspace.warpControlPoints
                        if (pts.size == n * n) {
                            for (r in 0 until n) {
                                for (c in 0 until n - 1) {
                                    val a = pts[r * n + c]
                                    val b = pts[r * n + c + 1]
                                    drawLine(lineCol, Offset(a.x * size.width, a.y * size.height), Offset(b.x * size.width, b.y * size.height), 1.5.dp.toPx())
                                }
                            }
                            for (r in 0 until n - 1) {
                                for (c in 0 until n) {
                                    val a = pts[r * n + c]
                                    val b = pts[(r + 1) * n + c]
                                    drawLine(lineCol, Offset(a.x * size.width, a.y * size.height), Offset(b.x * size.width, b.y * size.height), 1.5.dp.toPx())
                                }
                            }
                            pts.forEachIndexed { idx, p ->
                                drawCircle(
                                    color = if (idx == draggedIndex) Color.White else nodeCol,
                                    radius = if (n == 4) 7.dp.toPx() else 4.5.dp.toPx(),
                                    center = Offset(p.x * size.width, p.y * size.height)
                                )
                            }
                        }
                    }
                }
            }

            // Warp controls sheet
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WarpPreset.entries.forEach { preset ->
                            val selected = workspace.warpPreset == preset
                            Surface(
                                onClick = { onSelectPreset(preset) },
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Cylindrical Sleeve Bend",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = "${(workspace.warpBend * 100).roundToInt()}% · ${workspace.warpGridSize}×${workspace.warpGridSize}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Slider(
                        value = workspace.warpBend,
                        onValueChange = onBendChange,
                        valueRange = -1f..1f,
                        modifier = Modifier.testTag("warp_bend_slider")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                            Text("AR Ghost Overlay", style = MaterialTheme.typography.labelLarge)
                        }
                        Switch(
                            checked = ghostEnabled,
                            onCheckedChange = { enable ->
                                if (enable && !hasCameraPerm) {
                                    permLauncher.launch(Manifest.permission.CAMERA)
                                } else {
                                    ghostEnabled = enable
                                }
                            }
                        )
                    }
                    if (ghostEnabled) {
                        Slider(value = ghostOpacity, onValueChange = { ghostOpacity = it }, valueRange = 0.15f..0.9f)
                    }

                    Button(
                        onClick = onApplyAndSave,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("warp_apply_button")
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Apply & Save Warp")
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraGhostPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }

    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        val executor = ContextCompat.getMainExecutor(context)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            } catch (_: Exception) {
            }
        }, executor)
        onDispose {
            try {
                future.get().unbindAll()
            } catch (_: Exception) {
            }
        }
    }

    AndroidView(factory = { previewView }, modifier = modifier)
}
