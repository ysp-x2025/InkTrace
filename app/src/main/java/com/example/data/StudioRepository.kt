package com.example.data

import android.content.Context
import com.example.R
import com.example.engine.LedgerEntryRecord
import com.example.engine.StencilMath
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Unified InkTrace data layer backed by named Cloud Firestore database + Room offline cache.
 * Authentication is strictly managed in the UI layer via Credential Manager Google Sign-In.
 */
class StudioRepository(
    private val context: Context,
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
    ),
    private val cacheDb: LocalCacheDb = LocalCacheDb.getInstance(context.applicationContext)
) {
    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("Please sign in with Google to continue.")
        }
        return uid
    }

    private fun userDoc(uid: String) = db.collection("users").document(uid)

    fun observeProfile(uid: String): Flow<UserProfile?> = flow {
        require(uid.isNotBlank())
        val path = "users/$uid"
        emitAll(
            userDoc(uid).snapshots()
                .map { snap ->
                    if (!snap.exists()) null
                    else snap.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeStencils(uid: String): Flow<List<StencilRecord>> = flow {
        require(uid.isNotBlank())
        val path = "users/$uid/stencils"
        emitAll(
            userDoc(uid).collection("stencils")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snap ->
                    val list = snap.toObjects(
                        StencilRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                    cacheDb.stencilDao().upsertAll(list.map { CachedStencilEntity.fromModel(it) })
                    list
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCachedStencils(uid: String): Flow<List<StencilRecord>> =
        cacheDb.stencilDao().observeForUser(uid).map { rows -> rows.map { it.toModel() } }

    fun observeCreditLedger(uid: String): Flow<List<CreditLedgerEntry>> = flow {
        require(uid.isNotBlank())
        val path = "users/$uid/credit_ledger"
        emitAll(
            userDoc(uid).collection("credit_ledger")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        CreditLedgerEntry::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeJobs(uid: String): Flow<List<ConversionJob>> = flow {
        require(uid.isNotBlank())
        val path = "users/$uid/jobs"
        emitAll(
            userDoc(uid).collection("jobs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        ConversionJob::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observePrintLogs(uid: String): Flow<List<PrintLog>> = flow {
        require(uid.isNotBlank())
        val path = "users/$uid/print_logs"
        emitAll(
            userDoc(uid).collection("print_logs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(30)
                .snapshots()
                .map { snap ->
                    snap.toObjects(
                        PrintLog::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val fsErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsErr ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    /**
     * Ensures the artist profile exists and grants idempotent welcome trial credits on first launch.
     */
    suspend fun ensureUserInitialized(displayName: String): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            path = "users/$uid"
            val docRef = userDoc(uid)
            val snap = docRef.get().await()
            if (!snap.exists()) {
                val profile = UserProfile(
                    userId = uid,
                    displayName = displayName.ifBlank { "Studio Artist" },
                    planTier = PlanTier.FREE.wireName,
                    units = "cm",
                    retentionDays = 365,
                    calibrationFactor = 1.0,
                    lastCalibratedAtMs = 0L,
                    stylusSmoothing = 45,
                    onboardingDone = false
                )
                docRef.set(profile.toCreateMap(uid)).await()

                // Grant 3 starter trial credits (1 trial + 2 style-test credits) idempotently
                val grantId = "grant_welcome_$uid"
                val ledgerRef = docRef.collection("credit_ledger").document(grantId)
                if (!ledgerRef.get().await().exists()) {
                    val entry = CreditLedgerEntry(
                        userId = uid,
                        entryType = "grant",
                        amount = 3,
                        idempotencyKey = grantId,
                        reason = "Welcome studio trial credits"
                    )
                    ledgerRef.set(entry.toCreateMap(uid)).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updateProfileFields(fields: Map<String, Any>): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            path = "users/$uid"
            val allowed = setOf(
                "displayName", "planTier", "units", "retentionDays",
                "calibrationFactor", "lastCalibratedAtMs", "stylusSmoothing", "onboardingDone"
            )
            val payload = fields.filterKeys { it in allowed }.toMutableMap()
            payload["updatedAt"] = FieldValue.serverTimestamp()
            userDoc(uid).update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun appendCreditEntry(
        entryType: String,
        amount: Int,
        idempotencyKey: String,
        reason: String,
        jobId: String? = null
    ): Result<Unit> {
        val safeKey = idempotencyKey.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/credit_ledger/$safeKey"
        return try {
            val uid = requireUserId()
            path = "users/$uid/credit_ledger/$safeKey"
            val docRef = userDoc(uid).collection("credit_ledger").document(safeKey)
            if (docRef.get().await().exists()) {
                return Result.success(Unit) // Strictly idempotent
            }
            val entry = CreditLedgerEntry(
                userId = uid,
                entryType = entryType,
                amount = amount,
                idempotencyKey = safeKey,
                reason = reason,
                jobId = jobId
            )
            docRef.set(entry.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun createJob(jobId: String, style: String, seed: Int, modelVersion: String): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/jobs/$jobId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/jobs/$jobId"
            val job = ConversionJob(
                userId = uid,
                status = "processing",
                stage = "Stage 0 · Ingesting photo",
                style = style,
                seed = seed,
                creditsSpent = 1,
                durationMs = 0L,
                timingsSummary = "",
                modelVersion = modelVersion
            )
            userDoc(uid).collection("jobs").document(jobId).set(job.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun completeJob(
        jobId: String,
        status: String,
        stage: String,
        durationMs: Long,
        timingsSummary: String,
        edgeIoU: Double? = null,
        errorCode: String? = null,
        errorMessage: String? = null
    ): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/jobs/$jobId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/jobs/$jobId"
            val map = mutableMapOf<String, Any?>(
                "status" to status,
                "stage" to stage.take(120),
                "durationMs" to durationMs.coerceAtLeast(0L),
                "timingsSummary" to timingsSummary.take(500),
                "edgeIoU" to edgeIoU?.coerceIn(0.0, 1.0),
                "errorCode" to errorCode?.take(80),
                "errorMessage" to errorMessage?.take(500),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }.mapValues { it.value!! }
            userDoc(uid).collection("jobs").document(jobId).update(map).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun saveStencil(stencil: StencilRecord): Result<String> {
        val docId = stencil.id.ifBlank { "st_${UUID.randomUUID().toString().replace("-", "").take(16)}" }
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/stencils/$docId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/stencils/$docId"
            val withOwner = stencil.copy(id = docId, userId = uid)
            cacheDb.stencilDao().upsert(CachedStencilEntity.fromModel(withOwner))
            userDoc(uid).collection("stencils").document(docId).set(withOwner.toCreateMap(uid)).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateStencil(stencilId: String, updates: Map<String, Any>): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/stencils/$stencilId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/stencils/$stencilId"
            val allowed = setOf(
                "title", "style", "physicalWidthMm", "physicalHeightMm", "dpi",
                "lineThickness", "shadingStrength", "hatchDensity", "warpPreset",
                "warpBend", "tags", "localFileName", "aiTip", "syncVersion"
            )
            val payload = updates.filterKeys { it in allowed }.toMutableMap()
            payload["updatedAt"] = FieldValue.serverTimestamp()
            userDoc(uid).collection("stencils").document(stencilId).update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteStencil(stencil: StencilRecord): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/stencils/${stencil.id}"
        return try {
            val uid = requireUserId()
            path = "users/$uid/stencils/${stencil.id}"
            cacheDb.stencilDao().deleteById(stencil.id)
            withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, "stencils")
                if (stencil.localFileName.isNotBlank()) File(dir, stencil.localFileName).delete()
                if (stencil.sourceFileName.isNotBlank()) File(dir, stencil.sourceFileName).delete()
            }
            userDoc(uid).collection("stencils").document(stencil.id).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun logPrintJob(
        stencilId: String,
        printerType: String,
        dpi: Int,
        pages: Int,
        calibratedScaleFactor: Double,
        inverted: Boolean
    ): Result<Unit> {
        val logId = "pr_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/print_logs/$logId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/print_logs/$logId"
            val entry = PrintLog(
                userId = uid,
                stencilId = stencilId.ifBlank { "calibration" },
                printerType = printerType,
                dpi = dpi,
                pages = pages,
                calibratedScaleFactor = calibratedScaleFactor,
                inverted = inverted
            )
            userDoc(uid).collection("print_logs").document(logId).set(entry.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun submitAppeal(sourceLabel: String, reason: String): Result<Unit> {
        val appealId = "ap_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/appeals/$appealId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/appeals/$appealId"
            val appeal = ModerationAppeal(
                userId = uid,
                sourceLabel = sourceLabel,
                reason = reason,
                status = "pending"
            )
            userDoc(uid).collection("appeals").document(appealId).set(appeal.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun submitMoneyBackTicket(planTier: String, creditsUsed: Int, reason: String): Result<Unit> {
        val ticketId = "mb_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/billing_tickets/$ticketId"
        return try {
            val uid = requireUserId()
            require(creditsUsed < 5) { "Money-back requires fewer than 5 credits used." }
            path = "users/$uid/billing_tickets/$ticketId"
            val ticket = BillingTicket(
                userId = uid,
                planTier = planTier,
                creditsUsed = creditsUsed,
                reason = reason,
                status = "pending"
            )
            userDoc(uid).collection("billing_tickets").document(ticketId).set(ticket.toCreateMap(uid)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun exportUserDataJson(
        profile: UserProfile?,
        stencils: List<StencilRecord>,
        ledger: List<CreditLedgerEntry>
    ): File = withContext(Dispatchers.IO) {
        val root = JSONObject().apply {
            put("exportedAt", System.currentTimeMillis())
            put("balance", StencilMath.computeCreditBalance(ledger.map {
                LedgerEntryRecord(it.idempotencyKey, it.entryType, it.amount)
            }))
            put("profile", JSONObject().apply {
                put("planTier", profile?.planTier)
                put("units", profile?.units)
                put("retentionDays", profile?.retentionDays)
                put("calibrationFactor", profile?.calibrationFactor)
            })
            put("stencils", JSONArray().apply {
                stencils.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id)
                        put("title", s.title)
                        put("style", s.style)
                        put("physicalWidthMm", s.physicalWidthMm)
                        put("physicalHeightMm", s.physicalHeightMm)
                        put("seed", s.seed)
                        put("modelVersion", s.modelVersion)
                    })
                }
            })
            put("creditLedger", JSONArray().apply {
                ledger.forEach { e ->
                    put(JSONObject().apply {
                        put("type", e.entryType)
                        put("amount", e.amount)
                        put("idempotencyKey", e.idempotencyKey)
                        put("reason", e.reason)
                    })
                }
            })
        }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "inktrace_data_export.json")
        file.writeText(root.toString(2))
        file
    }

    suspend fun purgeLocalAndCloudData(): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            path = "users/$uid"
            // Delete local cached stencil files and Room records
            withContext(Dispatchers.IO) {
                File(context.filesDir, "stencils").deleteRecursively()
                cacheDb.stencilDao().clearForUser(uid)
            }
            // Delete Firestore subcollections and profile doc
            val stencils = userDoc(uid).collection("stencils").get().await()
            stencils.documents.forEach { it.reference.delete().await() }
            userDoc(uid).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
