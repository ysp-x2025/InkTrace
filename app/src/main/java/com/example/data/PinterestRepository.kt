package com.example.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.BuildConfig
import com.example.engine.StencilPipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

const val PINTEREST_APP_ID = "1660740"
private const val PINTEREST_API_BASE = "https://api.pinterest.com/v5"
private const val TOKEN_PLACEHOLDER = "YOUR_PINTEREST_ACCESS_TOKEN"
private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 15_000
private const val MAX_JSON_BYTES = 4 * 1024 * 1024 // 4 MB
private const val MAX_IMAGE_BYTES = 15 * 1024 * 1024 // 15 MB
private const val MAX_REDIRECTS = 3

data class PinterestImagePin(
    val id: String,
    val title: String,
    val description: String,
    val thumbnailUrl: String,
    val fullImageUrl: String,
    val width: Int,
    val height: Int,
    val dominantColor: String?,
    val sourceLink: String?,
    val mediaType: String
) {
    val displayTitle: String
        get() = title.trim().ifBlank {
            description.trim().take(48).ifBlank { "Pinterest Reference #$id" }
        }

    val attributionHost: String?
        get() = sourceLink?.let { raw ->
            runCatching { URI(raw).host?.removePrefix("www.") }.getOrNull()
        }
}

sealed interface PinterestSearchResult {
    data class Success(
        val pins: List<PinterestImagePin>,
        val filteredVideoCount: Int,
        val sourceEndpoint: String
    ) : PinterestSearchResult

    data class MissingCredentials(
        val appId: String
    ) : PinterestSearchResult

    data class Error(
        val message: String,
        val httpCode: Int? = null
    ) : PinterestSearchResult
}

data class PinterestParseOutput(
    val imagePins: List<PinterestImagePin>,
    val filteredVideoCount: Int
)

object PinterestRepository {

    private val ALLOWED_IMAGE_SUFFIXES = listOf(".pinimg.com", ".pinterest.com")
    private val ALLOWED_IMAGE_HOSTS = setOf("i.pinimg.com", "pinimg.com", "pinterest.com")

    /**
     * Validates that a URL is strictly HTTPS, has no embedded userinfo, and resolves to a
     * trusted Pinterest image CDN host (preventing SSRF or cleartext loads).
     */
    fun isAllowedImageUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "https") return false
            if (!uri.userInfo.isNullOrEmpty()) return false
            val host = uri.host?.lowercase() ?: return false
            if (host in ALLOWED_IMAGE_HOSTS) return true
            ALLOWED_IMAGE_SUFFIXES.any { suffix -> host.endsWith(suffix) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Validates optional external attribution links so only safe HTTPS URLs are surfaced.
     */
    fun sanitizeExternalLink(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme == "https" && uri.host?.isNotBlank() == true && uri.userInfo.isNullOrEmpty()) {
                trimmed
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses a Pinterest API v5 pins response JSON (`{ "items": [...] }`).
     * Keeps ONLY image pins (`image` / `multiple_images`) with valid HTTPS Pinterest image URLs,
     * and explicitly filters out & counts all video/mixed pins.
     */
    fun parsePinterestPinsJson(jsonString: String): PinterestParseOutput {
        val root = JSONObject(jsonString)
        val items = root.optJSONArray("items") ?: JSONArray()
        val imagePins = mutableListOf<PinterestImagePin>()
        var filteredVideoCount = 0

        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val media = item.optJSONObject("media") ?: continue
            val rawType = media.optString("media_type", "").trim().lowercase()

            // Strictly filter out video pins and mixed media pins containing videos.
            val isVideoType = rawType.isEmpty() ||
                rawType == "video" ||
                rawType == "multiple_videos" ||
                rawType == "multiple_mixed" ||
                rawType.contains("video")

            if (isVideoType || hasEmbeddedVideoFlag(media)) {
                filteredVideoCount++
                continue
            }

            val imagesObj: JSONObject? = when (rawType) {
                "image" -> media.optJSONObject("images")
                "multiple_images" -> extractFirstCarouselImages(media)
                else -> media.optJSONObject("images")
            }

            if (imagesObj == null) {
                filteredVideoCount++
                continue
            }

            val (thumbUrl, fullUrl, width, height) = pickBestImages(imagesObj) ?: continue
            if (!isAllowedImageUrl(fullUrl)) continue
            val safeThumb = if (isAllowedImageUrl(thumbUrl)) thumbUrl else fullUrl

            val id = item.optString("id", "").trim().ifBlank { "pin_$i" }
            val title = item.optString("title", "").trim()
            val description = item.optString("description", "").trim()
                .ifBlank { item.optString("alt_text", "").trim() }
            val dominantColor = item.optString("dominant_color", "").takeIf { it.isNotBlank() && it != "null" }
            val sourceLink = sanitizeExternalLink(item.optString("link", "").takeIf { it.isNotBlank() && it != "null" })

            imagePins.add(
                PinterestImagePin(
                    id = id,
                    title = title,
                    description = description,
                    thumbnailUrl = safeThumb,
                    fullImageUrl = fullUrl,
                    width = width,
                    height = height,
                    dominantColor = dominantColor,
                    sourceLink = sourceLink,
                    mediaType = rawType
                )
            )
        }

        return PinterestParseOutput(
            imagePins = imagePins,
            filteredVideoCount = filteredVideoCount
        )
    }

    private fun hasEmbeddedVideoFlag(media: JSONObject): Boolean {
        if (media.has("video_url") && !media.isNull("video_url")) return true
        if (media.has("cover_image_url") && !media.has("images") && !media.has("items")) return true
        return false
    }

    private fun extractFirstCarouselImages(media: JSONObject): JSONObject? {
        val carouselItems = media.optJSONArray("items") ?: return null
        for (j in 0 until carouselItems.length()) {
            val entry = carouselItems.optJSONObject(j) ?: continue
            if (entry.has("video_url") && !entry.isNull("video_url")) return null
            val imgs = entry.optJSONObject("images")
            if (imgs != null) return imgs
        }
        return null
    }

    private data class ResolvedImage(
        val thumbUrl: String,
        val fullUrl: String,
        val width: Int,
        val height: Int
    )

    private fun pickBestImages(imagesObj: JSONObject): ResolvedImage? {
        val preferredFull = listOf("originals", "1200x", "600x", "400x300", "150x150")
        val preferredThumb = listOf("600x", "400x300", "1200x", "originals", "150x150")

        var bestFull: Triple<String, Int, Int>? = null
        for (key in preferredFull) {
            val variant = imagesObj.optJSONObject(key) ?: continue
            val url = variant.optString("url", "").trim()
            if (isAllowedImageUrl(url)) {
                val w = variant.optInt("width", 0).coerceAtLeast(0)
                val h = variant.optInt("height", 0).coerceAtLeast(0)
                bestFull = Triple(url, w, h)
                break
            }
        }

        // Fall back to scanning all keys for the largest valid image variant.
        if (bestFull == null) {
            var largestArea = -1
            val keys = imagesObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val variant = imagesObj.optJSONObject(k) ?: continue
                val url = variant.optString("url", "").trim()
                if (!isAllowedImageUrl(url)) continue
                val w = variant.optInt("width", 0).coerceAtLeast(0)
                val h = variant.optInt("height", 0).coerceAtLeast(0)
                val area = w * h
                if (area > largestArea) {
                    largestArea = area
                    bestFull = Triple(url, w, h)
                }
            }
        }

        val resolvedFull = bestFull ?: return null

        var thumbUrl = resolvedFull.first
        for (key in preferredThumb) {
            val variant = imagesObj.optJSONObject(key) ?: continue
            val url = variant.optString("url", "").trim()
            if (isAllowedImageUrl(url)) {
                thumbUrl = url
                break
            }
        }

        return ResolvedImage(
            thumbUrl = thumbUrl,
            fullUrl = resolvedFull.first,
            width = resolvedFull.second,
            height = resolvedFull.third
        )
    }

    private fun readConfiguredToken(): String? {
        val raw = runCatching { BuildConfig.PINTEREST_ACCESS_TOKEN }.getOrDefault("").trim()
        return raw.takeIf { it.isNotEmpty() && it != TOKEN_PLACEHOLDER }
    }

    fun isTokenConfigured(): Boolean = readConfiguredToken() != null

    /**
     * Calls Pinterest API v5 Search Pins (`GET /v5/search/pins?query=...&page_size=25`).
     * Falls back cleanly to filtering the authenticated user's own pins (`GET /v5/pins`)
     * if the app's Pinterest tier returns 403/404 on open search.
     * Returns only image pins; video pins are filtered out and counted.
     */
    suspend fun searchPins(query: String): PinterestSearchResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim().take(120)
        if (cleanQuery.isEmpty()) {
            return@withContext PinterestSearchResult.Error("Enter a tattoo subject to search.")
        }

        val token = readConfiguredToken()
            ?: return@withContext PinterestSearchResult.MissingCredentials(PINTEREST_APP_ID)

        val encoded = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8.name())
        val searchUrl = "$PINTEREST_API_BASE/search/pins?query=$encoded&page_size=25"

        val primaryResp = executeGet(searchUrl, token)
        when (primaryResp) {
            is HttpGetResult.Success -> {
                val parsed = runCatching { parsePinterestPinsJson(primaryResp.body) }
                    .getOrElse {
                        return@withContext PinterestSearchResult.Error(
                            "Could not parse Pinterest search response."
                        )
                    }
                return@withContext PinterestSearchResult.Success(
                    pins = parsed.imagePins,
                    filteredVideoCount = parsed.filteredVideoCount,
                    sourceEndpoint = "Pinterest Search API v5"
                )
            }
            is HttpGetResult.Failure -> {
                if (primaryResp.code == 401) {
                    return@withContext PinterestSearchResult.Error(
                        message = "Pinterest token expired or unauthorized (HTTP 401). Update PINTEREST_ACCESS_TOKEN in Secrets.",
                        httpCode = 401
                    )
                }
                // Standard-access Pinterest apps may receive 403/404 on /v5/search/pins;
                // fall back to searching the authenticated account's real saved pins.
                if (primaryResp.code == 403 || primaryResp.code == 404) {
                    val userPinsResp = executeGet("$PINTEREST_API_BASE/pins?page_size=50", token)
                    if (userPinsResp is HttpGetResult.Success) {
                        val parsed = runCatching { parsePinterestPinsJson(userPinsResp.body) }
                            .getOrElse {
                                return@withContext PinterestSearchResult.Error(
                                    "Could not parse your Pinterest pins response."
                                )
                            }
                        val terms = cleanQuery.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
                        val filtered = parsed.imagePins.filter { pin ->
                            val hay = "${pin.title} ${pin.description}".lowercase()
                            terms.any { term -> hay.contains(term) }
                        }
                        return@withContext PinterestSearchResult.Success(
                            pins = filtered,
                            filteredVideoCount = parsed.filteredVideoCount,
                            sourceEndpoint = "Your Saved Pins (v5/pins)"
                        )
                    }
                }
                val apiMsg = extractPinterestErrorMessage(primaryResp.body)
                    ?: "Pinterest API returned HTTP ${primaryResp.code}."
                return@withContext PinterestSearchResult.Error(
                    message = apiMsg,
                    httpCode = primaryResp.code
                )
            }
        }
    }

    /**
     * Downloads an image pin from a validated HTTPS Pinterest CDN URL, enforcing size caps
     * and safe redirect validation, and scales it for the Stencil Pipeline.
     */
    suspend fun downloadPinBitmap(rawUrl: String): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            var currentUrl = rawUrl.trim()
            if (!isAllowedImageUrl(currentUrl)) {
                throw SecurityException("Blocked non-Pinterest or non-HTTPS image URL.")
            }

            var redirects = 0
            while (true) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Accept", "image/*")
                }
                try {
                    val code = conn.responseCode
                    if (code in 300..399) {
                        if (++redirects > MAX_REDIRECTS) {
                            throw IllegalStateException("Too many redirects while loading image.")
                        }
                        val location = conn.getHeaderField("Location")
                            ?: throw IllegalStateException("Redirect missing Location header.")
                        val resolved = URI(currentUrl).resolve(location).toString()
                        if (!isAllowedImageUrl(resolved)) {
                            throw SecurityException("Blocked redirect outside Pinterest image CDN.")
                        }
                        currentUrl = resolved
                        continue
                    }
                    if (code !in 200..299) {
                        throw IllegalStateException("Image download failed (HTTP $code).")
                    }
                    val contentType = conn.contentType?.lowercase().orEmpty()
                    if (contentType.isNotEmpty() && !contentType.startsWith("image/")) {
                        throw IllegalStateException("Unexpected content type: $contentType")
                    }
                    val bytes = readBoundedBytes(conn, MAX_IMAGE_BYTES)
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: throw IllegalStateException("Could not decode Pinterest image.")
                    return@runCatching StencilPipeline.scaleToLongEdge(decoded, 1280)
                } finally {
                    conn.disconnect()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }
    }

    private sealed interface HttpGetResult {
        data class Success(val body: String) : HttpGetResult
        data class Failure(val code: Int, val body: String) : HttpGetResult
    }

    private fun executeGet(url: String, bearerToken: String): HttpGetResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            val bytes = readBoundedBytes(conn, MAX_JSON_BYTES, useErrorStream = code !in 200..299)
            val body = bytes.toString(StandardCharsets.UTF_8)
            if (code in 200..299) HttpGetResult.Success(body)
            else HttpGetResult.Failure(code, body)
        } catch (e: Exception) {
            HttpGetResult.Failure(-1, e.localizedMessage ?: "Network request failed.")
        } finally {
            conn.disconnect()
        }
    }

    private fun readBoundedBytes(
        conn: HttpURLConnection,
        maxBytes: Int,
        useErrorStream: Boolean = false
    ): ByteArray {
        val stream = (if (useErrorStream) conn.errorStream else conn.inputStream) ?: return ByteArray(0)
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("Response exceeded safe size limit.")
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun extractPinterestErrorMessage(body: String): String? {
        if (body.isBlank()) return null
        return runCatching {
            val json = JSONObject(body)
            json.optString("message", "").takeIf { it.isNotBlank() }
        }.getOrNull() ?: body.take(180).takeIf { !it.startsWith("<") }
    }
}
