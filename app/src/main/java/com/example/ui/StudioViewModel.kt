package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.ai.GeminiGuardrailService
import com.example.ai.GuardrailVerdict
import com.example.data.ConversionJob
import com.example.data.CreditLedgerEntry
import com.example.data.PinterestImagePin
import com.example.data.PinterestRepository
import com.example.data.PinterestSearchResult
import com.example.data.PlanTier
import com.example.data.PrintLog
import com.example.data.StencilRecord
import com.example.data.StudioRepository
import com.example.data.UserProfile
import com.example.engine.ConversionParams
import com.example.engine.LedgerEntryRecord
import com.example.engine.PipelineStageReport
import com.example.engine.PrintEngine
import com.example.engine.PrinterMode
import com.example.engine.StencilMath
import com.example.engine.StencilPipeline
import com.example.engine.StencilStyle
import com.example.engine.Vec2
import com.example.engine.WarpPreset
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

sealed interface ConversionUiState {
    data object Idle : ConversionUiState
    data class Running(
        val jobId: String,
        val stageText: String,
        val stepIndex: Int,
        val totalSteps: Int = 5,
        val elapsedMs: Long = 0L
    ) : ConversionUiState
    data class Blocked(
        val jobId: String,
        val category: String,
        val reason: String,
        val sourceLabel: String,
        val appealSubmitted: Boolean = false
    ) : ConversionUiState
    data class Rejected(
        val jobId: String,
        val reason: String
    ) : ConversionUiState
    data class Error(
        val message: String,
        val refunded: Boolean
    ) : ConversionUiState
    data object Succeeded : ConversionUiState
}

sealed interface PinterestSearchUiState {
    data object Idle : PinterestSearchUiState
    data class Loading(val query: String) : PinterestSearchUiState
    data class Success(
        val query: String,
        val pins: List<PinterestImagePin>,
        val filteredVideoCount: Int,
        val endpointLabel: String
    ) : PinterestSearchUiState
    data class NeedsToken(val appId: String) : PinterestSearchUiState
    data class Error(val query: String, val message: String) : PinterestSearchUiState
}

data class ActiveWorkspaceState(
    val sourceBitmap: Bitmap? = null,
    val sourceLabel: String = "",
    val selectedStyle: StencilStyle = StencilStyle.OUTLINE,
    val lineThickness: Int = 2,
    val shadingStrength: Int = 55,
    val hatchDensity: Int = 60,
    val export4k: Boolean = false,
    val purpleTintPreview: Boolean = true,
    val invertedPreview: Boolean = false,
    val physicalWidthMm: Double = 120.0,
    val physicalHeightMm: Double = 150.0,
    val stylePreviews: Map<StencilStyle, Bitmap> = emptyMap(),
    val activeStencilRecord: StencilRecord? = null,
    val activeStencilBitmap: Bitmap? = null,
    val activeStencilSourceBitmap: Bitmap? = null,
    val lastTimings: List<PipelineStageReport> = emptyList(),
    val lastTotalDurationMs: Long = 0L,
    val lastEdgeIoU: Double = 0.0,
    val lastSeed: Int = 42,
    val lastGuardrailVerdict: GuardrailVerdict? = null,
    val offlineAiNotice: String? = null,
    val warpGridSize: Int = 4,
    val warpPreset: WarpPreset = WarpPreset.FLAT,
    val warpBend: Float = 0f,
    val warpControlPoints: List<Vec2> = StencilMath.createIdentityGrid(4),
    val snackbarMessage: String? = null
)

class StudioViewModel(
    private val appContext: Context,
    val currentUserId: String,
    private val displayName: String,
    private val repository: StudioRepository,
    private val guardrailService: GeminiGuardrailService = GeminiGuardrailService()
) : ViewModel() {

    private var activeConversionJob: Job? = null

    val profile: StateFlow<UserProfile?> = repository.observeProfile(currentUserId)
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), null)

    // Combine online Firestore stencils with offline Room cache so Airplane Mode works transparently.
    val stencils: StateFlow<List<StencilRecord>> = combine(
        repository.observeStencils(currentUserId)
            .catch { error ->
                val fsErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (fsErr == null && error is CancellationException) throw error
                emit(emptyList())
            },
        repository.observeCachedStencils(currentUserId)
    ) { remote, cached ->
        if (remote.isNotEmpty()) remote else cached
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val creditLedger: StateFlow<List<CreditLedgerEntry>> = repository.observeCreditLedger(currentUserId)
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val creditBalance: StateFlow<Int> = creditLedger
        .map { entries ->
            StencilMath.computeCreditBalance(entries.map {
                LedgerEntryRecord(it.idempotencyKey, it.entryType, it.amount)
            })
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), 0)

    val creditsUsedTotal: StateFlow<Int> = creditLedger
        .map { entries ->
            StencilMath.computeCreditsConsumed(entries.map {
                LedgerEntryRecord(it.idempotencyKey, it.entryType, it.amount)
            })
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), 0)

    val jobs: StateFlow<List<ConversionJob>> = repository.observeJobs(currentUserId)
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val printLogs: StateFlow<List<PrintLog>> = repository.observePrintLogs(currentUserId)
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _workspace = MutableStateFlow(ActiveWorkspaceState())
    val workspace: StateFlow<ActiveWorkspaceState> = _workspace.asStateFlow()

    private val _conversionState = MutableStateFlow<ConversionUiState>(ConversionUiState.Idle)
    val conversionState: StateFlow<ConversionUiState> = _conversionState.asStateFlow()

    private val _pinterestState = MutableStateFlow<PinterestSearchUiState>(PinterestSearchUiState.Idle)
    val pinterestState: StateFlow<PinterestSearchUiState> = _pinterestState.asStateFlow()

    private val _isImportingPin = MutableStateFlow(false)
    val isImportingPin: StateFlow<Boolean> = _isImportingPin.asStateFlow()

    private var activeSearchJob: Job? = null

    init {
        viewModelScope.launch {
            repository.ensureUserInitialized(displayName)
        }
    }

    fun clearSnackbar() {
        _workspace.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(message: String) {
        _workspace.update { it.copy(snackbarMessage = message) }
    }

    fun loadSourceFromDrawable(drawableRes: Int, label: String, onReady: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val bmp = StencilPipeline.decodeFromDrawable(appContext, drawableRes, maxEdge = 1280)
                setSourceBitmap(bmp, label)
                onReady()
            } catch (e: Exception) {
                showMessage("Failed to load sample: ${e.localizedMessage}")
            }
        }
    }

    fun loadSourceFromUri(uri: Uri, label: String = "Client Reference", onReady: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val bmp = StencilPipeline.decodeFromUri(appContext, uri, maxEdge = 1280)
                setSourceBitmap(bmp, label)
                onReady()
            } catch (e: Exception) {
                showMessage("Could not open photo: ${e.localizedMessage}")
            }
        }
    }

    fun searchPinterest(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            _pinterestState.value = PinterestSearchUiState.Error("", "Enter a tattoo photo keyword to search.")
            return
        }
        activeSearchJob?.cancel()
        _pinterestState.value = PinterestSearchUiState.Loading(clean)
        activeSearchJob = viewModelScope.launch {
            when (val res = PinterestRepository.searchPins(clean)) {
                is PinterestSearchResult.Success -> {
                    _pinterestState.value = PinterestSearchUiState.Success(
                        query = clean,
                        pins = res.pins,
                        filteredVideoCount = res.filteredVideoCount,
                        endpointLabel = res.sourceEndpoint
                    )
                }
                is PinterestSearchResult.MissingCredentials -> {
                    _pinterestState.value = PinterestSearchUiState.NeedsToken(res.appId)
                }
                is PinterestSearchResult.Error -> {
                    _pinterestState.value = PinterestSearchUiState.Error(clean, res.message)
                }
            }
        }
    }

    fun clearPinterestSearch() {
        activeSearchJob?.cancel()
        _pinterestState.value = PinterestSearchUiState.Idle
    }

    fun importPinterestPin(pin: PinterestImagePin, onReady: () -> Unit) {
        if (_isImportingPin.value) return
        _isImportingPin.value = true
        viewModelScope.launch {
            try {
                val result = PinterestRepository.downloadPinBitmap(pin.fullImageUrl)
                val bmp = result.getOrElse { err ->
                    showMessage("Could not import pin: ${err.localizedMessage ?: "Download failed"}")
                    return@launch
                }
                setSourceBitmap(bmp, pin.displayTitle)
                showMessage("Reference imported to Generator.")
                onReady()
            } finally {
                _isImportingPin.value = false
            }
        }
    }

    private fun setSourceBitmap(bmp: Bitmap, label: String) {
        val ratio = bmp.height.toDouble() / bmp.width.coerceAtLeast(1).toDouble()
        val widthMm = 120.0
        val heightMm = (widthMm * ratio).coerceIn(40.0, 400.0)
        _workspace.update {
            it.copy(
                sourceBitmap = bmp,
                sourceLabel = label,
                physicalWidthMm = widthMm,
                physicalHeightMm = heightMm,
                stylePreviews = emptyMap(),
                offlineAiNotice = null
            )
        }
        generateStylePreviews(bmp)
    }

    private fun generateStylePreviews(source: Bitmap) {
        viewModelScope.launch {
            val map = mutableMapOf<StencilStyle, Bitmap>()
            for (style in StencilStyle.entries) {
                val thumb = StencilPipeline.renderPreviewThumbnail(source, style)
                map[style] = thumb
                _workspace.update { it.copy(stylePreviews = map.toMap()) }
            }
        }
    }

    fun selectStyle(style: StencilStyle) {
        _workspace.update { it.copy(selectedStyle = style) }
    }

    fun updateStyleParams(
        lineThickness: Int? = null,
        shadingStrength: Int? = null,
        hatchDensity: Int? = null,
        export4k: Boolean? = null,
        physicalWidthMm: Double? = null
    ) {
        _workspace.update { cur ->
            val src = cur.sourceBitmap
            val newW = physicalWidthMm ?: cur.physicalWidthMm
            val newH = if (physicalWidthMm != null && src != null && src.width > 0) {
                (newW * (src.height.toDouble() / src.width.toDouble())).coerceIn(30.0, 800.0)
            } else cur.physicalHeightMm
            cur.copy(
                lineThickness = lineThickness ?: cur.lineThickness,
                shadingStrength = shadingStrength ?: cur.shadingStrength,
                hatchDensity = hatchDensity ?: cur.hatchDensity,
                export4k = export4k ?: cur.export4k,
                physicalWidthMm = newW,
                physicalHeightMm = newH
            )
        }
    }

    fun togglePurpleTint() {
        _workspace.update { it.copy(purpleTintPreview = !it.purpleTintPreview) }
    }

    fun toggleInvertPreview() {
        _workspace.update { it.copy(invertedPreview = !it.invertedPreview) }
    }

    fun startConversion(onNavigateToProgress: () -> Unit, onNavigateToResult: () -> Unit) {
        val state = _workspace.value
        val source = state.sourceBitmap ?: run {
            showMessage("Select or capture a reference image first.")
            return
        }
        val balance = creditBalance.value
        if (balance < 1) {
            _conversionState.value = ConversionUiState.Error(
                message = "Insufficient credits (0 remaining). Upgrade your plan in Account to continue.",
                refunded = false
            )
            onNavigateToProgress()
            return
        }

        val jobId = "job_${UUID.randomUUID().toString().replace("-", "").take(14)}"
        val seed = (source.width * 31 + source.height * 17 + state.lineThickness * 7 +
            state.shadingStrength * 3 + state.hatchDensity).coerceAtLeast(1)

        onNavigateToProgress()
        activeConversionJob?.cancel()
        activeConversionJob = viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            var creditConsumed = false
            try {
                // 1) Atomic consume with idempotency key per job
                _conversionState.value = ConversionUiState.Running(
                    jobId = jobId,
                    stageText = "Reserving 1 credit (idempotent)…",
                    stepIndex = 0
                )
                val consumeKey = "consume_$jobId"
                val consumeRes = repository.appendCreditEntry(
                    entryType = "consume",
                    amount = 1,
                    idempotencyKey = consumeKey,
                    reason = "Stencil conversion (${state.selectedStyle.displayName})",
                    jobId = jobId
                )
                if (consumeRes.isFailure) {
                    throw consumeRes.exceptionOrNull() ?: IllegalStateException("Could not reserve credit.")
                }
                creditConsumed = true
                repository.createJob(jobId, state.selectedStyle.wireName, seed, StencilPipeline.MODEL_VERSION)

                // 2) Stage 4 — Gemini AI Guardrails BEFORE heavy stencil synthesis
                _conversionState.value = ConversionUiState.Running(
                    jobId = jobId,
                    stageText = "Stage 4 · Running AI IP & safety guardrails…",
                    stepIndex = 1,
                    elapsedMs = System.currentTimeMillis() - startMs
                )
                var verdict: GuardrailVerdict? = null
                var offlineNotice: String? = null
                val guardRes = guardrailService.evaluateReference(source)
                if (guardRes.isSuccess) {
                    verdict = guardRes.getOrNull()
                    if (verdict?.blocked == true) {
                        refundJobCredit(jobId, "Auto-refund: IP guardrail block")
                        creditConsumed = false
                        repository.completeJob(
                            jobId = jobId,
                            status = "failed",
                            stage = "Blocked by IP guardrail",
                            durationMs = System.currentTimeMillis() - startMs,
                            timingsSummary = "guardrail=blocked(${verdict.category})",
                            errorCode = "content_blocked",
                            errorMessage = verdict.reason
                        )
                        _conversionState.value = ConversionUiState.Blocked(
                            jobId = jobId,
                            category = verdict.category,
                            reason = verdict.reason,
                            sourceLabel = state.sourceLabel.ifBlank { verdict.subjectLabel }
                        )
                        return@launch
                    }
                    if (verdict?.rejectedNsfw == true) {
                        refundJobCredit(jobId, "Auto-refund: safety policy rejection")
                        creditConsumed = false
                        repository.completeJob(
                            jobId = jobId,
                            status = "failed",
                            stage = "Rejected by safety gate",
                            durationMs = System.currentTimeMillis() - startMs,
                            timingsSummary = "guardrail=nsfw",
                            errorCode = "content_rejected",
                            errorMessage = verdict.reason
                        )
                        _conversionState.value = ConversionUiState.Rejected(
                            jobId = jobId,
                            reason = verdict.reason
                        )
                        return@launch
                    }
                } else {
                    val errText = guardRes.exceptionOrNull()?.localizedMessage ?: "AI review unavailable"
                    Log.w("StudioVM", "AI guardrail unavailable: $errText")
                    offlineNotice = "AI preflight review skipped ($errText). Local deterministic conversion succeeded."
                }

                // 3) Stages 0–3 — Deterministic Stencil Pipeline
                val params = ConversionParams(
                    style = state.selectedStyle,
                    lineThickness = state.lineThickness,
                    shadingStrength = state.shadingStrength,
                    hatchDensity = state.hatchDensity,
                    seed = seed,
                    export4k = state.export4k
                )
                val result = StencilPipeline.process(
                    source = source,
                    params = params,
                    workingLongEdge = 1024,
                    onStageChanged = { text ->
                        val idx = when {
                            text.startsWith("Stage 0") -> 2
                            text.startsWith("Stage 1") -> 2
                            text.startsWith("Stage 2") -> 3
                            else -> 4
                        }
                        _conversionState.value = ConversionUiState.Running(
                            jobId = jobId,
                            stageText = text,
                            stepIndex = idx,
                            elapsedMs = System.currentTimeMillis() - startMs
                        )
                    }
                )

                // 4) Stage 5 — Persist PNGs locally + sync metadata to Firestore
                _conversionState.value = ConversionUiState.Running(
                    jobId = jobId,
                    stageText = "Stage 5 · Saving stencil to library…",
                    stepIndex = 5,
                    elapsedMs = System.currentTimeMillis() - startMs
                )
                val stamp = System.currentTimeMillis()
                val stencilFileName = "stencil_${stamp}.png"
                val sourceFileName = "source_${stamp}.png"
                StencilPipeline.saveStencilPng(appContext, result.stencilBitmap, stencilFileName)
                StencilPipeline.saveStencilPng(appContext, result.sourceNormalizedBitmap, sourceFileName)

                val defaultTitle = verdict?.subjectLabel?.takeIf { it.isNotBlank() }
                    ?: state.sourceLabel.ifBlank { "${state.selectedStyle.displayName} Stencil" }
                val record = StencilRecord(
                    userId = currentUserId,
                    title = defaultTitle,
                    style = state.selectedStyle.wireName,
                    physicalWidthMm = state.physicalWidthMm,
                    physicalHeightMm = state.physicalHeightMm,
                    dpi = 300,
                    lineThickness = state.lineThickness,
                    shadingStrength = state.shadingStrength,
                    hatchDensity = state.hatchDensity,
                    seed = seed,
                    modelVersion = result.modelVersion,
                    warpPreset = WarpPreset.FLAT.wireName,
                    warpBend = 0.0,
                    tags = listOf(state.selectedStyle.wireName, "stencil"),
                    localFileName = stencilFileName,
                    sourceFileName = sourceFileName,
                    aiTip = verdict?.lightingAdvice,
                    syncVersion = 1
                )
                val savedId = repository.saveStencil(record).getOrElse { "" }
                val savedRecord = record.copy(id = savedId)

                val timingSummary = result.timings.joinToString(" · ") { "${it.stageName}=${it.durationMs}ms" }
                repository.completeJob(
                    jobId = jobId,
                    status = "succeeded",
                    stage = "Completed",
                    durationMs = System.currentTimeMillis() - startMs,
                    timingsSummary = timingSummary,
                    edgeIoU = result.edgeIoU
                )

                _workspace.update {
                    it.copy(
                        activeStencilRecord = savedRecord,
                        activeStencilBitmap = result.stencilBitmap,
                        activeStencilSourceBitmap = result.sourceNormalizedBitmap,
                        lastTimings = result.timings,
                        lastTotalDurationMs = System.currentTimeMillis() - startMs,
                        lastEdgeIoU = result.edgeIoU,
                        lastSeed = seed,
                        lastGuardrailVerdict = verdict,
                        offlineAiNotice = offlineNotice,
                        warpPreset = WarpPreset.FLAT,
                        warpBend = 0f,
                        warpControlPoints = StencilMath.createIdentityGrid(it.warpGridSize)
                    )
                }
                _conversionState.value = ConversionUiState.Succeeded
                onNavigateToResult()
            } catch (e: CancellationException) {
                if (creditConsumed) {
                    refundJobCredit(jobId, "Auto-refund: artist cancelled job")
                    repository.completeJob(
                        jobId = jobId,
                        status = "cancelled",
                        stage = "Cancelled by artist",
                        durationMs = System.currentTimeMillis() - startMs,
                        timingsSummary = "cancelled",
                        errorCode = "cancelled",
                        errorMessage = "Job cancelled; 1 credit refunded."
                    )
                }
                _conversionState.value = ConversionUiState.Idle
                throw e
            } catch (e: Exception) {
                if (creditConsumed) {
                    refundJobCredit(jobId, "Auto-refund: conversion error")
                    repository.completeJob(
                        jobId = jobId,
                        status = "failed",
                        stage = "Failed",
                        durationMs = System.currentTimeMillis() - startMs,
                        timingsSummary = "failed",
                        errorCode = "pipeline_error",
                        errorMessage = e.localizedMessage
                    )
                }
                _conversionState.value = ConversionUiState.Error(
                    message = e.localizedMessage ?: "Conversion failed.",
                    refunded = creditConsumed
                )
            }
        }
    }

    private suspend fun refundJobCredit(jobId: String, reason: String) {
        repository.appendCreditEntry(
            entryType = "refund",
            amount = 1,
            idempotencyKey = "refund_$jobId",
            reason = reason,
            jobId = jobId
        )
    }

    fun cancelActiveConversion() {
        activeConversionJob?.cancel()
        activeConversionJob = null
        showMessage("Conversion cancelled. Any reserved credit was refunded.")
    }

    fun submitAppeal(sourceLabel: String, reason: String) {
        viewModelScope.launch {
            val res = repository.submitAppeal(sourceLabel, reason)
            if (res.isSuccess) {
                val cur = _conversionState.value
                if (cur is ConversionUiState.Blocked) {
                    _conversionState.value = cur.copy(appealSubmitted = true)
                }
                showMessage("Appeal submitted to studio review queue.")
            } else {
                showMessage("Could not submit appeal right now.")
            }
        }
    }

    fun openSavedStencil(record: StencilRecord, onOpened: () -> Unit) {
        viewModelScope.launch {
            val stencilBmp = StencilPipeline.loadStencilPng(appContext, record.localFileName)
            val sourceBmp = StencilPipeline.loadStencilPng(appContext, record.sourceFileName)
            if (stencilBmp == null) {
                showMessage("Local image file not found on this device.")
                return@launch
            }
            val preset = WarpPreset.fromWire(record.warpPreset)
            _workspace.update {
                it.copy(
                    activeStencilRecord = record,
                    activeStencilBitmap = stencilBmp,
                    activeStencilSourceBitmap = sourceBmp ?: stencilBmp,
                    sourceBitmap = sourceBmp ?: it.sourceBitmap,
                    sourceLabel = record.title,
                    selectedStyle = StencilStyle.fromWire(record.style),
                    lineThickness = record.lineThickness,
                    shadingStrength = record.shadingStrength,
                    hatchDensity = record.hatchDensity,
                    physicalWidthMm = record.physicalWidthMm,
                    physicalHeightMm = record.physicalHeightMm,
                    lastSeed = record.seed,
                    warpPreset = preset,
                    warpBend = record.warpBend.toFloat(),
                    warpControlPoints = StencilMath.createPresetGrid(preset, it.warpGridSize)
                )
            }
            onOpened()
        }
    }

    fun saveRetouchedBitmap(merged: Bitmap, onSaved: () -> Unit) {
        viewModelScope.launch {
            val cur = _workspace.value.activeStencilRecord
            val fileName = cur?.localFileName?.ifBlank { "stencil_${System.currentTimeMillis()}.png" }
                ?: "stencil_${System.currentTimeMillis()}.png"
            StencilPipeline.saveStencilPng(appContext, merged, fileName)
            _workspace.update { it.copy(activeStencilBitmap = merged) }
            if (cur != null && cur.id.isNotBlank()) {
                repository.updateStencil(
                    cur.id,
                    mapOf("localFileName" to fileName, "syncVersion" to cur.syncVersion + 1)
                )
            }
            showMessage("Retouched stencil saved locally & synced.")
            onSaved()
        }
    }

    fun setWarpGridSize(size: Int) {
        _workspace.update { cur ->
            val resampled = StencilMath.resampleGrid(cur.warpControlPoints, cur.warpGridSize, size)
            cur.copy(warpGridSize = size, warpControlPoints = resampled)
        }
    }

    fun selectWarpPreset(preset: WarpPreset) {
        _workspace.update { cur ->
            cur.copy(
                warpPreset = preset,
                warpControlPoints = StencilMath.createPresetGrid(preset, cur.warpGridSize),
                warpBend = when (preset) {
                    WarpPreset.FULL_ARM -> 0.45f
                    WarpPreset.FOREARM -> 0.25f
                    WarpPreset.THIGH -> 0.15f
                    WarpPreset.FLAT -> 0f
                    WarpPreset.CUSTOM -> cur.warpBend
                }
            )
        }
    }

    fun updateWarpBend(bend: Float) {
        _workspace.update { it.copy(warpBend = bend.coerceIn(-1f, 1f)) }
    }

    fun moveWarpControlPoint(index: Int, newPoint: Vec2) {
        _workspace.update { cur ->
            if (index !in cur.warpControlPoints.indices) return@update cur
            val updated = cur.warpControlPoints.toMutableList()
            updated[index] = Vec2(newPoint.x.coerceIn(-0.25f, 1.25f), newPoint.y.coerceIn(-0.25f, 1.25f))
            cur.copy(warpControlPoints = updated, warpPreset = WarpPreset.CUSTOM)
        }
    }

    fun resetWarp() {
        _workspace.update { cur ->
            cur.copy(
                warpPreset = WarpPreset.FLAT,
                warpBend = 0f,
                warpControlPoints = StencilMath.createIdentityGrid(cur.warpGridSize)
            )
        }
    }

    fun applyAndSaveWarp(onSaved: () -> Unit) {
        val state = _workspace.value
        val base = state.activeStencilBitmap ?: return
        viewModelScope.launch {
            val warped = StencilPipeline.renderWarpedBitmap(
                source = base,
                grid = state.warpControlPoints,
                gridSize = state.warpGridSize,
                bend = state.warpBend
            )
            val rec = state.activeStencilRecord
            val fileName = "stencil_warp_${System.currentTimeMillis()}.png"
            StencilPipeline.saveStencilPng(appContext, warped, fileName)
            _workspace.update { it.copy(activeStencilBitmap = warped) }
            if (rec != null && rec.id.isNotBlank()) {
                repository.updateStencil(
                    rec.id,
                    mapOf(
                        "warpPreset" to state.warpPreset.wireName,
                        "warpBend" to state.warpBend.toDouble(),
                        "localFileName" to fileName,
                        "syncVersion" to rec.syncVersion + 1
                    )
                )
            }
            showMessage("Warp applied and saved (${state.warpPreset.displayName}).")
            onSaved()
        }
    }

    fun deleteStencil(record: StencilRecord) {
        viewModelScope.launch {
            val res = repository.deleteStencil(record)
            if (res.isSuccess) showMessage("Stencil deleted.")
            else showMessage("Failed to delete stencil.")
        }
    }

    fun renameStencil(record: StencilRecord, newTitle: String, newTags: List<String>) {
        viewModelScope.launch {
            repository.updateStencil(
                record.id,
                mapOf(
                    "title" to newTitle.trim().take(120),
                    "tags" to newTags.take(10),
                    "syncVersion" to record.syncVersion + 1
                )
            )
            showMessage("Stencil details updated.")
        }
    }

    fun printStencil(
        context: Context,
        mode: PrinterMode,
        widthMm: Double,
        heightMm: Double,
        dpi: Int,
        inverted: Boolean,
        exportOnly: Boolean
    ) {
        val state = _workspace.value
        val bitmap = state.activeStencilBitmap ?: run {
            showMessage("No active stencil to print.")
            return
        }
        val calFactor = profile.value?.calibrationFactor ?: 1.0
        val title = state.activeStencilRecord?.title ?: state.sourceLabel.ifBlank { "InkTrace Stencil" }
        viewModelScope.launch {
            try {
                val (pdf, plan) = PrintEngine.generateStencilPdf(
                    context = context,
                    stencilBitmap = bitmap,
                    title = title,
                    designWidthMm = widthMm,
                    designHeightMm = heightMm,
                    mode = mode,
                    calibrationScaleFactor = calFactor,
                    inverted = inverted
                )
                repository.logPrintJob(
                    stencilId = state.activeStencilRecord?.id ?: "adhoc",
                    printerType = mode.wireName,
                    dpi = dpi,
                    pages = plan.totalPages,
                    calibratedScaleFactor = calFactor,
                    inverted = inverted
                )
                if (exportOnly) {
                    PrintEngine.shareFile(context, pdf, "application/pdf")
                } else {
                    PrintEngine.launchSystemPrint(context, pdf, "InkTrace - $title")
                }
                showMessage("Prepared ${plan.summary}")
            } catch (e: Exception) {
                showMessage("Print error: ${e.localizedMessage}")
            }
        }
    }

    fun exportStencilPng(context: Context, export4k: Boolean) {
        val state = _workspace.value
        val bitmap = state.activeStencilBitmap ?: return
        viewModelScope.launch {
            try {
                val target = if (export4k) 4096 else 2048
                val file = StencilPipeline.exportHighResPng(
                    context = context,
                    bitmap = bitmap,
                    fileName = "inktrace_stencil_${target}px.png",
                    targetLongEdge = target
                )
                PrintEngine.shareFile(context, file, "image/png")
            } catch (e: Exception) {
                showMessage("Export failed: ${e.localizedMessage}")
            }
        }
    }

    fun printCalibrationSheet(context: Context) {
        viewModelScope.launch {
            try {
                val pdf = PrintEngine.generateCalibrationPdf(context)
                PrintEngine.launchSystemPrint(context, pdf, "InkTrace 100mm Calibration")
                showMessage("Print at 100% Actual Size, then enter measured mm.")
            } catch (e: Exception) {
                showMessage("Calibration PDF failed: ${e.localizedMessage}")
            }
        }
    }

    fun saveCalibrationMeasurement(measuredMm: Double) {
        viewModelScope.launch {
            try {
                val factor = StencilMath.calculateCalibrationFactor(measuredMm = measuredMm)
                repository.updateProfileFields(
                    mapOf(
                        "calibrationFactor" to factor,
                        "lastCalibratedAtMs" to System.currentTimeMillis()
                    )
                )
                showMessage("Saved printer scale factor: ${String.format("%.4f", factor)}")
            } catch (e: Exception) {
                showMessage(e.localizedMessage ?: "Enter a measurement between 80 and 125 mm.")
            }
        }
    }

    fun updateSettings(
        units: String? = null,
        retentionDays: Int? = null,
        stylusSmoothing: Int? = null,
        onboardingDone: Boolean? = null
    ) {
        viewModelScope.launch {
            val map = mutableMapOf<String, Any>()
            units?.let { map["units"] = it }
            retentionDays?.let { map["retentionDays"] = it.coerceIn(30, 365) }
            stylusSmoothing?.let { map["stylusSmoothing"] = it.coerceIn(0, 100) }
            onboardingDone?.let { map["onboardingDone"] = it }
            if (map.isNotEmpty()) repository.updateProfileFields(map)
        }
    }

    fun activatePlan(tier: PlanTier, yearly: Boolean) {
        viewModelScope.launch {
            repository.updateProfileFields(mapOf("planTier" to tier.wireName))
            val key = "grant_plan_${tier.wireName}_${System.currentTimeMillis()}"
            repository.appendCreditEntry(
                entryType = "grant",
                amount = tier.creditsPerMonth,
                idempotencyKey = key,
                reason = "${tier.displayName} ${if (yearly) "annual" else "monthly"} plan grant"
            )
            showMessage("${tier.displayName} active — +${tier.creditsPerMonth} credits granted.")
        }
    }

    fun requestMoneyBack(reason: String) {
        viewModelScope.launch {
            val tier = profile.value?.planTier ?: PlanTier.FREE.wireName
            val used = creditsUsedTotal.value
            val res = repository.submitMoneyBackTicket(tier, used, reason)
            if (res.isSuccess) showMessage("30-day money-back request submitted for review.")
            else showMessage(res.exceptionOrNull()?.localizedMessage ?: "Not eligible for money-back refund.")
        }
    }

    fun exportGdprData(context: Context) {
        viewModelScope.launch {
            try {
                val file = repository.exportUserDataJson(profile.value, stencils.value, creditLedger.value)
                PrintEngine.shareFile(context, file, "application/json")
            } catch (e: Exception) {
                showMessage("Export failed: ${e.localizedMessage}")
            }
        }
    }

    fun deleteAccountData(onDone: () -> Unit) {
        viewModelScope.launch {
            repository.purgeLocalAndCloudData()
            showMessage("All studio stencils and profile records purged.")
            onDone()
        }
    }

    companion object {
        fun provideFactory(
            context: Context,
            userId: String,
            displayName: String
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val repo = StudioRepository(context.applicationContext)
                StudioViewModel(
                    appContext = context.applicationContext,
                    currentUserId = userId,
                    displayName = displayName,
                    repository = repo
                )
            }
        }
    }
}
