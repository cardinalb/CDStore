// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Cover Art Archive `/release/{mbid}` JSON metadata envelope. */
@Serializable
private data class CaaReleaseResponse(
    val images: List<CaaImageItem> = emptyList()
)

/** Single image record inside [CaaReleaseResponse], including size-keyed thumbnail URLs. */
@Serializable
private data class CaaImageItem(
    val front: Boolean = false,
    val back: Boolean = false,
    val types: List<String> = emptyList(),
    val image: String = "",
    val thumbnails: Map<String, String> = emptyMap()
)

/**
 * Non-front physical artwork image fetched from Cover Art Archive (e.g. Back Cover,
 * Disc Art, Booklet, Obi Strip) with a validated HTTPS [imageUrl].
 */
data class ExtraCoverArtwork(
    val typeLabel: String,
    val imageUrl: String
)

/**
 * HTTP client for the MusicBrainz `ws/2` API and Cover Art Archive (CAA).
 *
 * Key invariants:
 * - **Rate limiting:** Enforces MusicBrainz's 1 req/sec policy via a coroutine [Mutex]
 *   with a default `1_100L` ms minimum spacing ([minRequestIntervalMs]) between network calls.
 * - **Disk-cache fast path:** Checks OkHttp's local HTTP cache with [CacheControl.FORCE_CACHE]
 *   before waiting for a rate-limit slot so fresh cached responses return immediately.
 * - **Retries & backoff:** Retries HTTP 429/503 (respecting `Retry-After` up to 10 s),
 *   5xx, and transient [IOException]s up to 3 attempts; fails fast on non-429 4xx errors.
 * - **User-Agent:** Evaluated dynamically via [userAgentProvider] so contact changes in
 *   Settings apply immediately. See [defaultOkHttpClient] for optional host allowlisting.
 * - **Threading:** All public suspending methods dispatch on [Dispatchers.IO] and propagate
 *   coroutine cancellation cleanly via [executeCancellable].
 */
class MusicBrainzClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val coverArtBaseUrl: String = DEFAULT_COVER_ART_BASE_URL,
    private val minRequestIntervalMs: Long = 1_100L,
    private val userAgentProvider: () -> String = { DEFAULT_USER_AGENT },
    private val verifyCoverArtFallback: Boolean = true
) {
    /** Convenience constructor accepting a static [userAgent] string (e.g. for tests). */
    constructor(
        httpClient: OkHttpClient = defaultOkHttpClient(),
        baseUrl: String = DEFAULT_BASE_URL,
        minRequestIntervalMs: Long = 1_100L,
        userAgent: String,
        verifyCoverArtFallback: Boolean = true
    ) : this(
        httpClient = httpClient,
        baseUrl = baseUrl,
        coverArtBaseUrl = DEFAULT_COVER_ART_BASE_URL,
        minRequestIntervalMs = minRequestIntervalMs,
        userAgentProvider = { userAgent },
        verifyCoverArtFallback = verifyCoverArtFallback
    )

    private val rateLimitMutex = Mutex()
    private var nextAllowedRequestNs: Long = 0L

    // --- Release Search & Detail Lookups ---

    /**
     * Searches MusicBrainz releases matching [rawBarcode], expanding UPC-A/EAN-13
     * leading-zero variants into a single Lucene `OR` query to use only one rate-limit slot.
     */
    suspend fun searchByBarcode(rawBarcode: String): Result<List<ReleaseSearchCandidate>> =
        withContext(Dispatchers.IO) {
            val candidates = BarcodeUtils.buildMusicBrainzCandidates(rawBarcode)
            if (candidates.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Barcode is empty"))
            }
            val luceneQuery = candidates.joinToString(" OR ") { "barcode:\"${escapeLucene(it)}\"" }
            executeReleaseSearch(luceneQuery)
        }

    /**
     * Searches MusicBrainz releases by catalog number, querying both the trimmed input
     * and a compact variant (spaces/hyphens stripped) in one Lucene `OR` query.
     */
    suspend fun searchByCatalogNumber(rawCatNo: String): Result<List<ReleaseSearchCandidate>> =
        withContext(Dispatchers.IO) {
            val cleaned = rawCatNo.trim()
            if (cleaned.length < 2) {
                return@withContext Result.failure(IllegalArgumentException("Catalog number is too short"))
            }
            val compact = cleaned.replace(CATNO_COMPACT_REGEX, "")
            val variants = linkedSetOf(cleaned, compact).filter { it.isNotBlank() }
            val query = variants.joinToString(" OR ") { "catno:\"${escapeLucene(it)}\"" }
            executeReleaseSearch(query)
        }

    /**
     * Searches MusicBrainz releases by album [title] and/or [artist] using a quoted
     * Lucene `AND` query. Fails with [IllegalArgumentException] if both inputs are blank.
     */
    suspend fun searchByTitleAndArtist(title: String, artist: String): Result<List<ReleaseSearchCandidate>> =
        withContext(Dispatchers.IO) {
            val parts = mutableListOf<String>()
            val cleanTitle = escapeLucene(title.trim())
            val cleanArtist = escapeLucene(artist.trim())
            if (cleanTitle.isNotEmpty()) {
                parts.add("release:\"$cleanTitle\"")
            }
            if (cleanArtist.isNotEmpty()) {
                parts.add("artist:\"$cleanArtist\"")
            }
            if (parts.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Enter a title or artist to search"))
            }
            executeReleaseSearch(parts.joinToString(" AND "))
        }

    /**
     * Fetches full release metadata (artists, recordings, labels, release-group, and genres)
     * for [mbid], resolving the release-group Cover Art Archive fallback if the release itself
     * has no front cover.
     */
    suspend fun getReleaseDetails(mbid: String, fallbackBarcode: String = ""): Result<CdLookupDetails> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val url = baseUrl.toHttpUrl().newBuilder()
                    .addPathSegment("release")
                    .addPathSegment(mbid)
                    // Use addEncodedQueryParameter so '+' separators in MusicBrainz's inc parameter aren't percent-encoded
                    .addEncodedQueryParameter("inc", "artists+recordings+labels+release-groups+genres")
                    .addQueryParameter("fmt", "json")
                    .build()

                val body = executeWithRateLimit(url.toString())
                val parsed = MusicBrainzParser.parseReleaseDetail(body, fallbackBarcode)
                val resolvedCover = resolveBestCoverArt(parsed)
                parsed.copy(primaryCoverArtUrl = resolvedCover)
            }
        }

    // --- Cover Art Archive ---

    /**
     * Queries Cover Art Archive for non-front artwork (Back Cover, Disc/Medium, Booklet, Obi, Spine)
     * associated with a MusicBrainz release ID. HTTP 404 is treated as an empty list because many
     * releases have no archived images.
     */
    suspend fun fetchExtraCoverArt(mbid: String, maxImages: Int = 4): Result<List<ExtraCoverArtwork>> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val cleanMbid = mbid.trim()
                require(cleanMbid.isNotEmpty()) { "Missing MusicBrainz release ID" }
                val url = coverArtBaseUrl.toHttpUrl().newBuilder()
                    .addPathSegment("release")
                    .addPathSegment(cleanMbid)
                    .build()
                val body = executeWithRateLimit(
                    url = url.toString(),
                    treat404AsEmpty = true,
                    serviceName = "Cover Art Archive"
                )
                if (body.isBlank()) return@runCatchingCancellable emptyList()
                parseExtraCoverArtJson(body, maxImages)
            }
        }

    /**
     * Parses a Cover Art Archive release JSON document into up to [maxImages] non-front
     * images ordered by sleeve-scan priority (`Back` -> `Medium` -> `Booklet` -> `Tray` -> `Obi` -> `Spine`).
     * Prefers mid-sized thumbnails (`500` / `large` / `1200`), upgrades legacy `http://` CAA links
     * to HTTPS, and filters URLs through [UrlSafety.sanitizeHttpsUrl].
     */
    internal fun parseExtraCoverArtJson(body: String, maxImages: Int = 4): List<ExtraCoverArtwork> {
        val parsed = MusicBrainzParser.json.decodeFromString<CaaReleaseResponse>(body)
        val priorityOrder = listOf("Back", "Medium", "Booklet", "Tray", "Obi", "Spine")
        return parsed.images
            .filter { !it.front }
            .sortedBy { img ->
                val idx = priorityOrder.indexOfFirst { p ->
                    img.types.any { it.equals(p, ignoreCase = true) } || (p == "Back" && img.back)
                }
                if (idx >= 0) idx else Int.MAX_VALUE
            }
            .mapNotNull { img ->
                val rawUrl = img.thumbnails["500"]
                    ?: img.thumbnails["large"]
                    ?: img.thumbnails["1200"]
                    ?: img.image
                // CAA JSON frequently uses http:// links that redirect to https://
                val upgraded = if (rawUrl.startsWith("http://coverartarchive.org/", ignoreCase = true)) {
                    "https://" + rawUrl.substring(7)
                } else {
                    rawUrl
                }
                val safeUrl = UrlSafety.sanitizeHttpsUrl(upgraded) ?: return@mapNotNull null
                val label = when {
                    img.back || img.types.any { it.equals("Back", ignoreCase = true) } -> "Back Cover"
                    img.types.any { it.equals("Medium", ignoreCase = true) } -> "Disc Art"
                    img.types.any { it.equals("Booklet", ignoreCase = true) } -> "Booklet"
                    img.types.any { it.equals("Obi", ignoreCase = true) } -> "Obi Strip"
                    img.types.any { it.equals("Tray", ignoreCase = true) } -> "Tray"
                    img.types.any { it.equals("Spine", ignoreCase = true) } -> "Spine"
                    img.types.isNotEmpty() -> img.types.first()
                    else -> "Extra Artwork"
                }
                ExtraCoverArtwork(typeLabel = label, imageUrl = safeUrl)
            }
            .distinctBy { it.imageUrl }
            .take(maxImages)
    }

    /** Executes a Lucene query against `/ws/2/release` (up to 25 matches). */
    private suspend fun executeReleaseSearch(query: String): Result<List<ReleaseSearchCandidate>> =
        runCatchingCancellable {
            val url = baseUrl.toHttpUrl().newBuilder()
                .addPathSegment("release")
                .addQueryParameter("query", query)
                .addQueryParameter("fmt", "json")
                .addQueryParameter("limit", "25")
                .build()

            val body = executeWithRateLimit(url.toString())
            MusicBrainzParser.parseSearchResponse(body)
        }

    /**
     * Returns the release-level cover URL when present; otherwise falls back to the
     * release-group Cover Art Archive URL, optionally verifying its existence via an
     * HTTP `HEAD` probe so missing artwork resolves to `null` instead of a broken image.
     */
    private suspend fun resolveBestCoverArt(details: CdLookupDetails): String? {
        if (!details.primaryCoverArtUrl.isNullOrBlank()) {
            return details.primaryCoverArtUrl
        }
        val fallback = details.fallbackCoverArtUrl ?: return null
        if (!verifyCoverArtFallback) return fallback
        return try {
            // CAA redirects HEAD probes to archive.org without counting against the MusicBrainz ws/2 rate limit
            val request = Request.Builder()
                .url(fallback)
                .head()
                .header("User-Agent", userAgentProvider())
                .build()
            httpClient.newCall(request).executeCancellable { response ->
                if (response.isSuccessful) fallback else null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    // --- Rate Limiting, Cache Fast-Path & Retry Engine ---

    /** Sentinel exception used to abort the retry loop immediately on non-retryable 4xx errors. */
    private class NonRetryableHttpException(message: String) : IOException(message)

    /**
     * Probes OkHttp's local disk cache using [CacheControl.FORCE_CACHE] (never hits the network).
     * Returns the cached body on a fresh cache hit, or `null` on miss/error.
     */
    private suspend fun tryReadDiskCache(url: String): String? {
        if (httpClient.cache == null) return null
        return try {
            val cacheRequest = Request.Builder()
                .url(url)
                .get()
                .cacheControl(CacheControl.FORCE_CACHE)
                .header("User-Agent", userAgentProvider())
                .header("Accept", "application/json")
                .build()
            httpClient.newCall(cacheRequest).executeCancellable { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches [url] with disk-cache fast-path, rate-limit pacing, and bounded retries.
     *
     * Retries HTTP 429/503 (using `Retry-After` when supplied), 5xx errors, and transient
     * [IOException]s up to [MAX_ATTEMPTS] times. Throws immediately on 4xx client errors
     * (unless [treat404AsEmpty] is `true` and the status is 404).
     */
    private suspend fun executeWithRateLimit(
        url: String,
        treat404AsEmpty: Boolean = false,
        serviceName: String = "MusicBrainz"
    ): String {
        // Fast path: serve fresh local HTTP disk cache hit without burning the 1.1s rate-limit slot
        tryReadDiskCache(url)?.let { cachedBody ->
            return cachedBody
        }

        var attempt = 0
        var lastException: Exception? = null
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            awaitRateLimitSlot()
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", userAgentProvider())
                .header("Accept", "application/json")
                .build()
            try {
                val outcome = httpClient.newCall(request).executeCancellable { response ->
                    when {
                        response.isSuccessful -> {
                            val body = response.body?.string()
                                ?: throw IOException("Empty response from $serviceName")
                            HttpAttemptOutcome.Success(body)
                        }
                        response.code == 404 && treat404AsEmpty -> {
                            HttpAttemptOutcome.Success("")
                        }
                        response.code == 404 -> {
                            throw NonRetryableHttpException("Release not found on $serviceName (HTTP 404)")
                        }
                        response.code == 503 || response.code == 429 -> {
                            // MusicBrainz typically signals rate-limit throttling with HTTP 503 (and occasionally 429)
                            val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
                            val backoffMs = if (retryAfterSec != null) {
                                (retryAfterSec * 1_000L).coerceIn(1_000L, MAX_RETRY_AFTER_MS)
                            } else {
                                (1_500L * attempt).coerceAtMost(MAX_RETRY_AFTER_MS)
                            }
                            HttpAttemptOutcome.Retry(
                                exception = IOException("$serviceName is temporarily rate-limiting requests (HTTP ${response.code})"),
                                backoffMs = backoffMs
                            )
                        }
                        response.code in 400..499 -> {
                            throw NonRetryableHttpException("$serviceName request failed (HTTP ${response.code})")
                        }
                        else -> {
                            HttpAttemptOutcome.Retry(
                                exception = IOException("$serviceName request failed (HTTP ${response.code})"),
                                backoffMs = (800L * attempt).coerceAtMost(4_000L)
                            )
                        }
                    }
                }
                when (outcome) {
                    is HttpAttemptOutcome.Success -> return outcome.body
                    is HttpAttemptOutcome.Retry -> {
                        lastException = outcome.exception
                        if (attempt < MAX_ATTEMPTS) {
                            recordBackoff(outcome.backoffMs)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: NonRetryableHttpException) {
                throw e
            } catch (e: IOException) {
                lastException = e
                if (attempt < MAX_ATTEMPTS) {
                    recordBackoff((600L * attempt).coerceAtMost(3_000L))
                } else {
                    throw e
                }
            }
        }
        throw lastException ?: IOException("$serviceName request failed")
    }

    /** Classification of a single HTTP attempt inside [executeWithRateLimit]. */
    private sealed interface HttpAttemptOutcome {
        data class Success(val body: String) : HttpAttemptOutcome
        data class Retry(val exception: IOException, val backoffMs: Long) : HttpAttemptOutcome
    }

    /**
     * Advances [nextAllowedRequestNs] monotonically so both retries and concurrent callers
     * pause for [backoffMs]. Capped at 50 ms when rate limiting is disabled (unit tests).
     */
    private suspend fun recordBackoff(backoffMs: Long) {
        val scaledBackoffMs = if (minRequestIntervalMs <= 0L) backoffMs.coerceAtMost(50L) else backoffMs
        rateLimitMutex.withLock {
            val targetNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(scaledBackoffMs)
            if (targetNs > nextAllowedRequestNs) {
                nextAllowedRequestNs = targetNs
            }
        }
    }

    /**
     * Serializes outgoing requests through [rateLimitMutex] using monotonic [System.nanoTime]
     * so wall-clock adjustments cannot violate the [minRequestIntervalMs] spacing.
     */
    private suspend fun awaitRateLimitSlot() {
        rateLimitMutex.withLock {
            val nowNs = System.nanoTime()
            if (nextAllowedRequestNs > nowNs) {
                val waitMs = TimeUnit.NANOSECONDS.toMillis(nextAllowedRequestNs - nowNs).coerceAtLeast(1L)
                // Delay intentionally runs inside the lock so queued callers are spaced one slot apart
                delay(waitMs)
            }
            if (minRequestIntervalMs > 0L) {
                nextAllowedRequestNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(minRequestIntervalMs)
            }
        }
    }

    /** Escapes backslashes and quotes for embedding user input inside quoted Lucene literals. */
    private fun escapeLucene(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://musicbrainz.org/ws/2/"
        const val DEFAULT_COVER_ART_BASE_URL = "https://coverartarchive.org/"
        private const val MAX_ATTEMPTS = 3
        private const val MAX_RETRY_AFTER_MS = 10_000L
        private val CATNO_COMPACT_REGEX = Regex("[\\s-]+")
        val DEFAULT_USER_AGENT: String
            get() = MusicBrainzUserAgent.format()

        /**
         * Builds the shared [OkHttpClient] with timeouts, redirect following, optional HTTP
         * disk [cache], and an optional `User-Agent` interceptor.
         *
         * @param userAgentHostFilter Host allowlist controlling which domains receive the
         *        injected `User-Agent` (prevents sending a user's personal MusicBrainz contact
         *        string to unrelated third-party image hosts).
         */
        fun defaultOkHttpClient(
            userAgentProvider: (() -> String)? = null,
            cache: Cache? = null,
            userAgentHostFilter: (String) -> Boolean = { true }
        ): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
            if (cache != null) {
                builder.cache(cache)
            }
            if (userAgentProvider != null) {
                builder.addInterceptor { chain ->
                    val original = chain.request()
                    // Only attach the app User-Agent when no explicit header was set and the host is allowlisted
                    val request = if (original.header("User-Agent") == null &&
                        userAgentHostFilter(original.url.host)
                    ) {
                        original.newBuilder()
                            .header("User-Agent", userAgentProvider())
                            .build()
                    } else {
                        original
                    }
                    chain.proceed(request)
                }
            }
            return builder.build()
        }
    }
}
