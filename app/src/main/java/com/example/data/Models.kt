package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class PlanTier(
    val wireName: String,
    val displayName: String,
    val monthlyUsd: Int,
    val yearlyUsd: Int,
    val creditsPerMonth: Int,
    val allows4kExport: Boolean,
    val seats: Int,
    val highlight: String
) {
    FREE("free", "Free Trial", 0, 0, 1, false, 1, "1 trial conversion"),
    HOBBY("hobby", "Hobby", 14, 140, 20, false, 1, "20 credits / month"),
    PRO("pro", "Pro", 29, 290, 100, true, 1, "100 credits + 4K export"),
    STUDIO("studio", "Studio", 69, 690, 240, true, 2, "2 seats + 240 credits");

    companion object {
        fun fromWire(raw: String?): PlanTier =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: FREE
    }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "Artist",
    val planTier: String = PlanTier.FREE.wireName,
    val units: String = "cm",
    val retentionDays: Int = 365,
    val calibrationFactor: Double = 1.0,
    val lastCalibratedAtMs: Long = 0L,
    val stylusSmoothing: Int = 45,
    val onboardingDone: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "displayName" to displayName.trim().ifBlank { "Artist" }.take(80),
        "planTier" to planTier,
        "units" to if (units == "in") "in" else "cm",
        "retentionDays" to retentionDays.coerceIn(30, 365),
        "calibrationFactor" to calibrationFactor.coerceIn(0.8, 1.2),
        "lastCalibratedAtMs" to lastCalibratedAtMs.coerceAtLeast(0L),
        "stylusSmoothing" to stylusSmoothing.coerceIn(0, 100),
        "onboardingDone" to onboardingDone,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class StencilRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val style: String = "outline",
    val physicalWidthMm: Double = 120.0,
    val physicalHeightMm: Double = 150.0,
    val dpi: Int = 300,
    val lineThickness: Int = 2,
    val shadingStrength: Int = 55,
    val hatchDensity: Int = 60,
    val seed: Int = 42,
    val modelVersion: String = "inktrace-cv-2.1",
    val warpPreset: String = "flat",
    val warpBend: Double = 0.0,
    val tags: List<String> = emptyList(),
    val localFileName: String = "",
    val sourceFileName: String = "",
    val aiTip: String? = null,
    val syncVersion: Int = 1,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> {
        val base = mutableMapOf<String, Any?>(
            "userId" to uid,
            "title" to title.trim().ifBlank { "Untitled Stencil" }.take(120),
            "style" to style,
            "physicalWidthMm" to physicalWidthMm.coerceIn(10.0, 1200.0),
            "physicalHeightMm" to physicalHeightMm.coerceIn(10.0, 1200.0),
            "dpi" to dpi.coerceIn(72, 600),
            "lineThickness" to lineThickness.coerceIn(1, 5),
            "shadingStrength" to shadingStrength.coerceIn(0, 100),
            "hatchDensity" to hatchDensity.coerceIn(0, 100),
            "seed" to seed.coerceAtLeast(0),
            "modelVersion" to modelVersion.take(80),
            "warpPreset" to warpPreset,
            "warpBend" to warpBend.coerceIn(-1.0, 1.0),
            "tags" to tags.map { it.trim().lowercase() }.filter { it.isNotBlank() }.take(10),
            "localFileName" to localFileName.ifBlank { "stencil.png" }.take(200),
            "sourceFileName" to sourceFileName.take(200),
            "aiTip" to aiTip?.take(500),
            "syncVersion" to syncVersion.coerceAtLeast(1),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        return base.filterValues { it != null }.mapValues { it.value!! }
    }
}

@Keep
@IgnoreExtraProperties
data class CreditLedgerEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val entryType: String = "grant", // grant | consume | refund
    val amount: Int = 1,
    val idempotencyKey: String = "",
    val reason: String = "",
    val jobId: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> {
        val base = mutableMapOf<String, Any?>(
            "userId" to uid,
            "entryType" to entryType,
            "amount" to amount.coerceIn(1, 1000),
            "idempotencyKey" to idempotencyKey.take(128),
            "reason" to reason.trim().ifBlank { "Credit adjustment" }.take(200),
            "jobId" to jobId?.take(128),
            "createdAt" to FieldValue.serverTimestamp()
        )
        return base.filterValues { it != null }.mapValues { it.value!! }
    }
}

@Keep
@IgnoreExtraProperties
data class ConversionJob(
    @DocumentId val id: String = "",
    val userId: String = "",
    val status: String = "queued", // queued | processing | succeeded | failed | cancelled
    val stage: String = "Queued",
    val style: String = "outline",
    val seed: Int = 42,
    val creditsSpent: Int = 1,
    val durationMs: Long = 0L,
    val timingsSummary: String = "",
    val modelVersion: String = "inktrace-cv-2.1",
    val edgeIoU: Double? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> {
        val base = mutableMapOf<String, Any?>(
            "userId" to uid,
            "status" to status,
            "stage" to stage.take(120),
            "style" to style,
            "seed" to seed.coerceAtLeast(0),
            "creditsSpent" to creditsSpent.coerceIn(0, 10),
            "durationMs" to durationMs.coerceAtLeast(0L),
            "timingsSummary" to timingsSummary.take(500),
            "modelVersion" to modelVersion.take(80),
            "edgeIoU" to edgeIoU?.coerceIn(0.0, 1.0),
            "errorCode" to errorCode?.take(80),
            "errorMessage" to errorMessage?.take(500),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        return base.filterValues { it != null }.mapValues { it.value!! }
    }
}

@Keep
@IgnoreExtraProperties
data class PrintLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val stencilId: String = "",
    val printerType: String = "inkjet",
    val dpi: Int = 300,
    val pages: Int = 1,
    val calibratedScaleFactor: Double = 1.0,
    val inverted: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "stencilId" to stencilId.take(128),
        "printerType" to printerType,
        "dpi" to dpi.coerceIn(72, 600),
        "pages" to pages.coerceIn(1, 64),
        "calibratedScaleFactor" to calibratedScaleFactor.coerceIn(0.8, 1.2),
        "inverted" to inverted,
        "createdAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class ModerationAppeal(
    @DocumentId val id: String = "",
    val userId: String = "",
    val sourceLabel: String = "",
    val reason: String = "",
    val status: String = "pending",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "sourceLabel" to sourceLabel.trim().ifBlank { "Reference image" }.take(120),
        "reason" to reason.trim().ifBlank { "Artist-owned artwork" }.take(600),
        "status" to "pending",
        "createdAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class BillingTicket(
    @DocumentId val id: String = "",
    val userId: String = "",
    val planTier: String = "free",
    val creditsUsed: Int = 0,
    val reason: String = "",
    val status: String = "pending",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "planTier" to planTier,
        "creditsUsed" to creditsUsed.coerceIn(0, 4),
        "reason" to reason.trim().ifBlank { "30-day money-back request" }.take(600),
        "status" to "pending",
        "createdAt" to FieldValue.serverTimestamp()
    )
}
