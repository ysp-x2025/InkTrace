package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.engine.StencilMath
import com.example.engine.StencilPipeline
import com.example.ui.ActiveWorkspaceState
import com.example.ui.ConversionUiState

@Composable
fun ProgressScreen(
    state: ConversionUiState,
    onCancelAndRefund: () -> Unit,
    onSubmitAppeal: (String, String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler {
        if (state is ConversionUiState.Running) onCancelAndRefund() else onBack()
    }
    var showAppealDialog by remember { mutableStateOf(false) }
    var appealText by remember { mutableStateOf("I am the original artist / hold client license for this design.") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        when (state) {
            is ConversionUiState.Running -> {
                val progress = (state.stepIndex.toFloat() / state.totalSteps.toFloat()).coerceIn(0.08f, 0.96f)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(92.dp),
                            strokeWidth = 4.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Text(
                        text = "Building Your Stencil",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = state.stageText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(CircleShape)
                    )
                    val stages = listOf(
                        "Stage 4 · AI IP & safety guardrails",
                        "Stage 0/1 · Ingest & CLAHE contrast",
                        "Stage 2 · Linework / 3-level / Hatching",
                        "Stage 3 · Clean 5% print margins",
                        "Stage 5 · Save PNG & sync metadata"
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            stages.forEachIndexed { idx, label ->
                                val done = state.stepIndex > idx + 1
                                val active = state.stepIndex == idx + 1
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.GppGood,
                                        contentDescription = null,
                                        tint = when {
                                            done -> MaterialTheme.colorScheme.secondary
                                            active -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                        },
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active || done) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    )
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onCancelAndRefund,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("cancel_conversion_button")
                    ) {
                        Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.cancel_refund))
                    }
                }
            }

            is ConversionUiState.Blocked -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = CircleShape,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.Block,
                                contentDescription = "Blocked",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                    Text(
                        text = "Reference Blocked (${state.category})",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = state.reason,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = "NO CREDIT CHARGED · 1 credit auto-refunded to ledger",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                    if (!state.appealSubmitted) {
                        Button(
                            onClick = { showAppealDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("appeal_button")
                        ) {
                            Text(stringResource(R.string.appeal_artwork))
                        }
                    } else {
                        Text(
                            text = "Appeal sent to review queue.",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                        Text("Choose Another Photo")
                    }
                }
                if (showAppealDialog) {
                    AlertDialog(
                        onDismissRequest = { showAppealDialog = false },
                        title = { Text("Submit Ownership Appeal") },
                        text = {
                            OutlinedTextField(
                                value = appealText,
                                onValueChange = { appealText = it },
                                label = { Text("Ownership or permission note") },
                                minLines = 3
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                onSubmitAppeal(state.sourceLabel, appealText)
                                showAppealDialog = false
                            }) { Text("Submit Appeal") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showAppealDialog = false }) { Text("Cancel") }
                        }
                    )
                }
            }

            is ConversionUiState.Rejected -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(56.dp))
                    Text("Content Rejected", style = MaterialTheme.typography.headlineMedium)
                    Text(state.reason, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("1 credit auto-refunded.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                    Button(onClick = onBack, modifier = Modifier.fillMaxWidth().height(50.dp)) { Text("Back") }
                }
            }

            is ConversionUiState.Error -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(56.dp))
                    Text("Conversion Failed", style = MaterialTheme.typography.headlineMedium)
                    Text(state.message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.refunded) {
                        Text(
                            text = "1 credit auto-refunded to your ledger.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Button(onClick = onBack, modifier = Modifier.fillMaxWidth().height(50.dp)) { Text("Back to Studio") }
                }
            }

            else -> {
                Button(onClick = onBack) { Text("Back to Studio") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultScreen(
    workspace: ActiveWorkspaceState,
    useInches: Boolean,
    onBack: () -> Unit,
    onTogglePurple: () -> Unit,
    onToggleInvert: () -> Unit,
    onRetouch: () -> Unit,
    onWarp: () -> Unit,
    onPrint: () -> Unit,
    onTattooMode: () -> Unit,
    onTryAnotherStyle: () -> Unit
) {
    BackHandler { onBack() }
    val rawStencil = workspace.activeStencilBitmap
    val sourceBmp = workspace.activeStencilSourceBitmap ?: workspace.sourceBitmap
    val displayStencil = remember(rawStencil, workspace.purpleTintPreview, workspace.invertedPreview) {
        if (rawStencil == null) null
        else when {
            workspace.invertedPreview -> StencilPipeline.invertBitmap(rawStencil)
            workspace.purpleTintPreview -> StencilPipeline.tintForThermalPreview(rawStencil)
            else -> rawStencil
        }
    }
    var splitFraction by remember { mutableFloatStateOf(0.55f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        workspace.activeStencilRecord?.title ?: "Stencil Ready",
                        maxLines = 1
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onTogglePurple, modifier = Modifier.testTag("result_purple_toggle")) {
                        Icon(
                            Icons.Rounded.Palette,
                            contentDescription = "Toggle purple stencil ink",
                            tint = if (workspace.purpleTintPreview && !workspace.invertedPreview) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onToggleInvert, modifier = Modifier.testTag("result_invert_toggle")) {
                        Icon(
                            Icons.Rounded.Contrast,
                            contentDescription = "Invert for dark skin",
                            tint = if (workspace.invertedPreview) MaterialTheme.colorScheme.secondary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Interactive Before / After comparison slider
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(if (workspace.invertedPreview) Color.Black else Color.White)
                    .onSizeChanged { boxSize = it }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            if (boxSize.width > 0) {
                                splitFraction = (change.position.x / boxSize.width.toFloat()).coerceIn(0.05f, 0.95f)
                            }
                        }
                    }
                    .clipToBounds()
                    .testTag("before_after_slider")
            ) {
                if (displayStencil != null) {
                    Image(
                        bitmap = displayStencil.asImageBitmap(),
                        contentDescription = "Converted tattoo stencil",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                if (sourceBmp != null && displayStencil != null) {
                    val dividerColor = MaterialTheme.colorScheme.primary
                    Box(modifier = Modifier.fillMaxSize()) {
                        Image(
                            bitmap = sourceBmp.asImageBitmap(),
                            contentDescription = "Original reference photo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(
                                    androidx.compose.foundation.shape.GenericShape { size, _ ->
                                        lineTo(size.width * splitFraction, 0f)
                                        lineTo(size.width * splitFraction, size.height)
                                        lineTo(0f, size.height)
                                        close()
                                    }
                                )
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val x = size.width * splitFraction
                            drawLine(dividerColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3.dp.toPx())
                            drawCircle(dividerColor, radius = 14.dp.toPx(), center = Offset(x, size.height * 0.5f))
                        }
                    }
                }
                // Before / After corner labels
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                ) {
                    Text(
                        "SOURCE",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                ) {
                    Text(
                        workspace.selectedStyle.displayName.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "Drag across the preview to compare source vs. stencil",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Studio action dock
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ResultActionTile(Icons.Rounded.Draw, stringResource(R.string.action_retouch), onRetouch, Modifier.weight(1f).testTag("result_retouch_button"))
                ResultActionTile(Icons.Rounded.Waves, stringResource(R.string.action_warp), onWarp, Modifier.weight(1f).testTag("result_warp_button"))
                ResultActionTile(Icons.Rounded.Print, stringResource(R.string.action_print), onPrint, Modifier.weight(1f).testTag("result_print_button"))
                ResultActionTile(Icons.Rounded.Fullscreen, "Tattoo", onTattooMode, Modifier.weight(1f).testTag("result_tattoo_mode_button"))
            }

            // Technical telemetry + AI tip card
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "SIZE ${StencilMath.formatDimension(workspace.physicalWidthMm, useInches)} × ${StencilMath.formatDimension(workspace.physicalHeightMm, useInches)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            "SEED #${workspace.lastSeed}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (workspace.lastTotalDurationMs > 0L) {
                        Text(
                            "Done in ${workspace.lastTotalDurationMs} ms · Edge IoU ${String.format("%.2f", workspace.lastEdgeIoU)} · ${StencilPipeline.MODEL_VERSION}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val tip = workspace.lastGuardrailVerdict?.lightingAdvice
                        ?: workspace.activeStencilRecord?.aiTip
                    if (!tip.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Text(tip, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                    if (!workspace.offlineAiNotice.isNullOrBlank()) {
                        Text(
                            workspace.offlineAiNotice,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }

            Button(
                onClick = onTryAnotherStyle,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.try_another_style))
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ResultActionTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.height(74.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}
