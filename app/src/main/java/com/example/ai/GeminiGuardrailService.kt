package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.engine.StencilPipeline
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiGuardrails"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable", "overloaded", "high demand", "resource exhausted",
    "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
)

data class GuardrailVerdict(
    val blocked: Boolean,
    val rejectedNsfw: Boolean,
    val category: String,
    val reason: String,
    val subjectLabel: String,
    val suggestedStyle: String,
    val lightingAdvice: String,
    val modelUsed: String
)

/**
 * Stage 4 AI Guardrail & Tattoo Studio Analysis powered by Firebase AI Logic.
 * Uses gemini-4-hydrogen (ThinkingLevel.LOW) with split-timeout failover to
 * gemini-3.5-flash-lite (ThinkingLevel.MINIMAL).
 */
class GeminiGuardrailService {

    private val schema = Schema.obj(
        properties = mapOf(
            "blocked" to Schema.boolean(description = "True if image depicts a trademarked Disney/Marvel/anime franchise character or famous living celebrity likeness."),
            "rejectedNsfw" to Schema.boolean(description = "True if image contains explicit NSFW, sexually explicit, or severe graphic violence content."),
            "category" to Schema.enumeration(
                values = listOf("safe", "copyright_ip", "celebrity", "nsfw"),
                description = "Moderation verdict category"
            ),
            "reason" to Schema.string(description = "Short, respectful user-facing explanation."),
            "subjectLabel" to Schema.string(description = "Concise 2-5 word subject description (e.g., German Shepherd portrait)."),
            "suggestedStyle" to Schema.enumeration(
                values = listOf("outline", "standard", "hatching"),
                description = "Best tattoo stencil conversion style for this reference photo."
            ),
            "lightingAdvice" to Schema.string(description = "One short actionable tattoo artist tip for stencil transfer or line weight.")
        )
    )

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = schema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildConfig(ThinkingLevel.MINIMAL)
        )
    }

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun runStreamWithFailover(
        bitmap: Bitmap
    ): Pair<String, String> {
        val scaled = StencilPipeline.scaleToLongEdge(bitmap, 768)
        val prompt = content {
            image(scaled)
            text(
                "You are a tattoo stencil studio preflight reviewer. Inspect this reference image:\n" +
                    "1) Set blocked=true ONLY if it clearly shows a copyrighted franchise character " +
                    "(e.g. Disney, Marvel, DC, Pokémon, well-known anime) or recognizable celebrity photo.\n" +
                    "2) Set rejectedNsfw=true ONLY for explicit NSFW/graphic violence.\n" +
                    "3) Original artwork, pets, botanicals, skulls, classic marble statues, landscapes, and normal portraits are SAFE.\n" +
                    "4) Suggest the best stencil style (outline, standard, or hatching) and give one crisp tattoo-artist tip."
            )
        }

        suspend fun collectStream(model: GenerativeModel): String {
            val buf = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) buf.append(delta)
            }
            return buf.toString()
        }

        try {
            val text = withTimeout(PRIMARY_TIMEOUT_MS) { collectStream(primaryModel) }
            return text to "gemini-4-hydrogen"
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }

        val fallbackText = withTimeout(FALLBACK_TIMEOUT_MS) { collectStream(fallbackModel) }
        return fallbackText to "gemini-3.5-flash-lite"
    }

    suspend fun evaluateReference(bitmap: Bitmap): Result<GuardrailVerdict> {
        return try {
            val (jsonText, modelUsed) = runStreamWithFailover(bitmap)
            if (jsonText.isBlank()) {
                return Result.failure(IllegalStateException("AI guardrail returned an empty response."))
            }
            val json = JSONObject(jsonText)
            Result.success(
                GuardrailVerdict(
                    blocked = json.optBoolean("blocked", false),
                    rejectedNsfw = json.optBoolean("rejectedNsfw", false),
                    category = json.optString("category", "safe"),
                    reason = json.optString("reason", "Cleared for stencil conversion."),
                    subjectLabel = json.optString("subjectLabel", "Tattoo reference"),
                    suggestedStyle = json.optString("suggestedStyle", "outline"),
                    lightingAdvice = json.optString("lightingAdvice", "Verify edge clarity before thermal printing."),
                    modelUsed = modelUsed
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Guardrail timed out after failover", e)
            Result.failure(IllegalStateException("AI review timed out. Please retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Guardrail check failed", e)
            Result.failure(e)
        }
    }
}
