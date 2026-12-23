package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Toll
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.CreditLedgerEntry
import com.example.data.PlanTier
import com.example.data.StencilRecord
import com.example.data.UserProfile
import com.example.engine.StencilMath
import com.example.engine.StencilStyle
import kotlin.math.roundToInt

@Composable
fun LibraryScreen(
    stencils: List<StencilRecord>,
    useInches: Boolean,
    onOpenStencil: (StencilRecord) -> Unit,
    onDeleteStencil: (StencilRecord) -> Unit,
    onRenameStencil: (StencilRecord, String, List<String>) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var styleFilter by remember { mutableStateOf<String?>(null) }
    var selectedDetail by remember { mutableStateOf<StencilRecord?>(null) }

    val filtered = remember(stencils, query, styleFilter) {
        stencils.filter { s ->
            val matchesStyle = styleFilter == null || s.style.equals(styleFilter, ignoreCase = true)
            val q = query.trim().lowercase()
            val matchesQuery = q.isBlank() ||
                s.title.lowercase().contains(q) ||
                s.tags.any { it.lowercase().contains(q) }
            matchesStyle && matchesQuery
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Stencil Library", style = MaterialTheme.typography.headlineLarge)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Cached locally for offline editing, printing & Tattoo Mode.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text("Search by title or tag…") },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().testTag("library_search_input")
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf<Pair<String?, String>>(
                    null to "All",
                    "outline" to "Outline",
                    "standard" to "Standard",
                    "hatching" to "Hatching"
                ).forEach { (key, label) ->
                    val active = styleFilter == key
                    Surface(
                        onClick = { styleFilter = key },
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (stencils.isEmpty()) "No stencils saved yet. Convert a photo from Studio to populate your library."
                        else "No stencils match your filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            }
        } else {
            items(filtered, key = { it.id.ifBlank { it.localFileName } }) { record ->
                StencilRowCard(
                    record = record,
                    useInches = useInches,
                    onClick = { selectedDetail = record }
                )
            }
        }
    }

    selectedDetail?.let { rec ->
        var editTitle by remember(rec) { mutableStateOf(rec.title) }
        var editTags by remember(rec) { mutableStateOf(rec.tags.joinToString(", ")) }
        AlertDialog(
            onDismissRequest = { selectedDetail = null },
            title = { Text(rec.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Style: ${StencilStyle.fromWire(rec.style).displayName} · Seed #${rec.seed} · ${rec.modelVersion}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        "Size: ${StencilMath.formatDimension(rec.physicalWidthMm, useInches)} × ${StencilMath.formatDimension(rec.physicalHeightMm, useInches)} · Warp: ${rec.warpPreset}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it },
                        label = { Text("Title") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = editTags,
                        onValueChange = { editTags = it },
                        label = { Text("Tags (comma separated)") },
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            onDeleteStencil(rec)
                            selectedDetail = null
                        }) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = {
                            val tags = editTags.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
                            onRenameStencil(rec, editTitle, tags)
                            selectedDetail = null
                        }) {
                            Text("Save Info")
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    selectedDetail = null
                    onOpenStencil(rec)
                }) { Text("Open Stencil") }
            },
            dismissButton = {
                TextButton(onClick = { selectedDetail = null }) { Text("Close") }
            }
        )
    }
}

@Composable
fun SettingsScreen(
    profile: UserProfile?,
    onPrintCalibrationBar: () -> Unit,
    onSaveCalibrationMm: (Double) -> Unit,
    onUpdateUnits: (String) -> Unit,
    onUpdateSmoothing: (Int) -> Unit,
    onUpdateRetention: (Int) -> Unit,
    onExportGdpr: () -> Unit,
    onDeleteEverything: () -> Unit
) {
    var measuredInput by remember { mutableStateOf("100.0") }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showLegalDialog by remember { mutableStateOf<String?>(null) }

    val factor = profile?.calibrationFactor ?: 1.0
    val useInches = profile?.units == "in"
    val smoothing = profile?.stylusSmoothing ?: 45
    val retention = profile?.retentionDays ?: 365

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Studio Settings", style = MaterialTheme.typography.headlineLarge)
        }

        // 100.0mm Printer Calibration
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Straighten, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Text(stringResource(R.string.calibration_title), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        stringResource(R.string.calibration_prompt),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Active scale factor: ×${String.format("%.4f", factor)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    OutlinedButton(
                        onClick = onPrintCalibrationBar,
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("print_calibration_bar_button")
                    ) {
                        Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Print 100.0mm Test Sheet")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = measuredInput,
                            onValueChange = { measuredInput = it },
                            label = { Text("Measured mm") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("calibration_mm_input")
                        )
                        Button(
                            onClick = {
                                measuredInput.toDoubleOrNull()?.let { onSaveCalibrationMm(it) }
                            },
                            modifier = Modifier.height(54.dp).testTag("save_calibration_button")
                        ) { Text("Save") }
                    }
                }
            }
        }

        // Units & Stylus Preferences
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Studio Preferences", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Use Inches (instead of cm)", style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = useInches, onCheckedChange = { onUpdateUnits(if (it) "in" else "cm") })
                    }
                    Column {
                        Text(
                            "Default Stylus Smoothing: $smoothing%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = smoothing.toFloat(),
                            onValueChange = { onUpdateSmoothing(it.roundToInt()) },
                            valueRange = 0f..100f
                        )
                    }
                    Column {
                        Text(
                            "Source Upload Auto-Retention: $retention days",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = retention.toFloat(),
                            onValueChange = { onUpdateRetention(it.roundToInt()) },
                            valueRange = 30f..365f
                        )
                    }
                }
            }
        }

        // Data, Privacy & Legal
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Data & Privacy", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(
                        onClick = onExportGdpr,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Export Studio Data (JSON)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showLegalDialog = "Privacy Policy" }) { Text("Privacy Policy") }
                        TextButton(onClick = { showLegalDialog = "Terms of Service" }) { Text("Terms of Service") }
                    }
                    OutlinedButton(
                        onClick = { showDeleteConfirm = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Delete All Data & Purge Media")
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete All Studio Data?") },
            text = { Text("This permanently deletes all saved local stencils and removes your cloud records. This cannot be undone.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteEverything()
                    }
                ) { Text("Delete Everything") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }

    showLegalDialog?.let { title ->
        AlertDialog(
            onDismissRequest = { showLegalDialog = null },
            title = { Text(title) },
            text = {
                Text(
                    if (title == "Privacy Policy")
                        "InkTrace stores stencil metadata in your isolated user workspace. Reference photos are retained locally for offline work and purged on request or after your configured retention period (default 365 days). AI guardrail checks run over encrypted TLS."
                    else
                        "Artists confirm they hold rights to submitted reference artwork. Copyrighted franchise characters blocked by IP guardrails receive an automatic credit refund and may be appealed. Subscriptions carry a first-payment 30-day money-back guarantee (<5 credits used)."
                )
            },
            confirmButton = { TextButton(onClick = { showLegalDialog = null }) { Text("OK") } }
        )
    }
}

@Composable
fun AccountScreen(
    email: String,
    profile: UserProfile?,
    creditBalance: Int,
    creditsUsedTotal: Int,
    ledger: List<CreditLedgerEntry>,
    onSelectPlan: (PlanTier, Boolean) -> Unit,
    onRequestMoneyBack: (String) -> Unit,
    onSignOut: () -> Unit
) {
    var yearly by remember { mutableStateOf(false) }
    var showMoneyBackDialog by remember { mutableStateOf(false) }
    var refundReason by remember { mutableStateOf("Did not fit my studio workflow.") }
    val currentTier = PlanTier.fromWire(profile?.planTier)
    val eligibleRefund = StencilMath.isEligibleForMoneyBack(
        isFirstPayment = currentTier != PlanTier.FREE,
        daysSincePayment = 1,
        creditsUsed = creditsUsedTotal
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Account & Plans", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        email.ifBlank { "Studio Artist" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onSignOut, modifier = Modifier.testTag("sign_out_button")) {
                    Icon(Icons.Rounded.Logout, contentDescription = "Sign out")
                }
            }
        }

        // Balance Hero Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            "AVAILABLE CREDITS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                        Text(
                            "$creditBalance",
                            style = MaterialTheme.typography.displayLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            "${currentTier.displayName} plan · $creditsUsedTotal used",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Icon(
                        Icons.Rounded.Toll,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(44.dp)
                    )
                }
            }
        }

        // Plans & Paywall
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Plans", style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Yearly (10×)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                    Switch(checked = yearly, onCheckedChange = { yearly = it })
                }
            }
        }

        items(PlanTier.entries.filter { it != PlanTier.FREE }) { tier ->
            val active = currentTier == tier
            val priceText = if (yearly) "$${tier.yearlyUsd}/yr" else "$${tier.monthlyUsd}/mo"
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (active) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(if (active) 2.dp else 1.dp, if (active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(tier.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (active) Icon(Icons.Rounded.Verified, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
                        }
                        Text(tier.highlight, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(
                        onClick = { onSelectPlan(tier, yearly) },
                        modifier = Modifier.testTag("select_plan_${tier.wireName}")
                    ) { Text(priceText) }
                }
            }
        }

        item {
            OutlinedButton(
                onClick = { showMoneyBackDialog = true },
                enabled = eligibleRefund,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(
                    if (eligibleRefund) "Request 30-Day Money-Back Guarantee"
                    else "30-Day Guarantee (paid plan, <5 credits used)"
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text("Append-Only Credit Ledger", style = MaterialTheme.typography.titleLarge)
        }

        if (ledger.isEmpty()) {
            item {
                Text("No ledger entries yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(ledger, key = { it.idempotencyKey.ifBlank { it.id } }) { entry ->
                val isPositive = entry.entryType == "grant" || entry.entryType == "refund"
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.reason, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "${entry.entryType.uppercase()} · key=${entry.idempotencyKey.take(26)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = if (isPositive) "+${entry.amount}" else "-${entry.amount}",
                            style = MaterialTheme.typography.titleMedium,
                            color = if (isPositive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    if (showMoneyBackDialog) {
        AlertDialog(
            onDismissRequest = { showMoneyBackDialog = false },
            title = { Text("30-Day Money-Back Request") },
            text = {
                OutlinedTextField(
                    value = refundReason,
                    onValueChange = { refundReason = it },
                    label = { Text("Reason") },
                    minLines = 2
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRequestMoneyBack(refundReason)
                    showMoneyBackDialog = false
                }) { Text("Submit Request") }
            },
            dismissButton = {
                TextButton(onClick = { showMoneyBackDialog = false }) { Text("Cancel") }
            }
        )
    }
}
