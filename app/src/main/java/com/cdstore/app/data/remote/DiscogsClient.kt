// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.util.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

// --- Raw Discogs API JSON DTOs ---

/** Response envelope from `GET /database/search`. */
@Serializable
private data class DiscogsSearchResponse(
    val results: List<DiscogsSearchItem> = emptyList()
)

/** Search result entry; Discogs formats [title] as `"Artist - Release Title"`. */
@Serializable
private data class DiscogsSearchItem(
    val id: Long = 0L,
    val title: String = "",
    val year: String? = null,
    val country: String? = null,
    val catno: String? = null,
    val label: List<String> = emptyList(),
    val format: List<String> = emptyList(),
    val barcode: List<String> = emptyList(),
    val thumb: String? = null,
    @SerialName("cover_image")
    val coverImage: String? = null
)

/** Full release payload from `GET /releases/{id}` (with optional `curr_abbr` for [lowestPrice]). */
@Serializable
private data class DiscogsReleaseDetail(
    val id: Long = 0L,
    val title: String = "",
    val year: Int? = null,
    val released: String? = null,
    val country: String? = null,
    val artists: List<DiscogsArtist> = emptyList(),
    val labels: List<DiscogsLabel> = emptyList(),
    val formats: List<DiscogsFormat> = emptyList(),
    val genres: List<String> = emptyList(),
    val styles: List<String> = emptyList(),
    val tracklist: List<DiscogsTrack> = emptyList(),
    val images: List<DiscogsImage> = emptyList(),
    val thumb: String? = null,
    @SerialName("lowest_price")
    val lowestPrice: Double? = null
)

/** Artist entry whose [name] may carry a Discogs numeric disambiguation suffix like `" (2)"`. */
@Serializable
private data class DiscogsArtist(
    val name: String = "",
    val join: String = ""
)

/** Label and catalog number entry (`catno` may be the placeholder string `"none"`). */
@Serializable
private data class DiscogsLabel(
    val name: String = "",
    val catno: String? = null
)

/** Physical format descriptor (e.g. `name = "CD"`, `qty = "2"`). */
@Serializable
private data class DiscogsFormat(
    val name: String = "",
    val qty: String? = null
)

/** Tracklist row; [type] distinguishes playable `"track"` entries from `"heading"` or `"index"` rows. */
@Serializable
private data class DiscogsTrack(
    val position: String = "",
    @SerialName("type_")
    val type: String = "track",
    val title: String = "",
    val duration: String = ""
)

/** Release image entry (`type` is `"primary"` for the main front cover or `"secondary"`). */
@Serializable
private data class DiscogsImage(
    val type: String = "",
    val uri: String = "",
    val uri150: String = ""
)

/** Single Goldmine-grade price suggestion from `GET /marketplace/price_suggestions/{id}`. */
@Serializable
private data class DiscogsPriceSuggestion(
    val currency: String = "USD",
    val value: Double = 0.0
)

/** Response from `GET /oauth/identity` identifying the token owner's Discogs username. */
@Serializable
private data class DiscogsIdentityResponse(
    val username: String = ""
)

/** User collection folder (`id == 0` is "All", `id == 1` is "Uncategorized", `id > 1` are custom shelves). */
@Serializable
private data class DiscogsFolder(
    val id: Long = 0L,
    val name: String = ""
)

/** Response envelope from `GET /users/{username}/collection/folders`. */
@Serializable
private data class DiscogsFoldersResponse(
    val folders: List<DiscogsFolder> = emptyList()
)

/** Shared pagination header for Discogs collection and wantlist endpoints. */
@Serializable
private data class DiscogsPagination(
    val page: Int = 1,
    val pages: Int = 1,
    val items: Int = 0
)

/** Custom/built-in collection note field (`fieldId`: 1 = Media Condition, 2 = Sleeve Condition, 3+ = user notes). */
@Serializable
private data class DiscogsNoteField(
    @SerialName("field_id")
    val fieldId: Int = 0,
    val value: String = ""
)

/** Embedded release summary returned inside collection and wantlist page items. */
@Serializable
private data class DiscogsBasicInfo(
    val id: Long = 0L,
    val title: String = "",
    val year: Int = 0,
    val thumb: String? = null,
    @SerialName("cover_image")
    val coverImage: String? = null,
    val artists: List<DiscogsArtist> = emptyList(),
    val labels: List<DiscogsLabel> = emptyList(),
    val formats: List<DiscogsFormat> = emptyList(),
    val genres: List<String> = emptyList(),
    val styles: List<String> = emptyList()
)

/** Single item inside a user's Discogs collection page. */
@Serializable
private data class DiscogsCollectionRelease(
    val id: Long = 0L,
    val rating: Int = 0,
    @SerialName("folder_id")
    val folderId: Long = 0L,
    @SerialName("date_added")
    val dateAdded: String? = null,
    @SerialName("basic_information")
    val basicInfo: DiscogsBasicInfo = DiscogsBasicInfo(),
    val notes: List<DiscogsNoteField> = emptyList()
)

/** Paginated response from `GET /users/{username}/collection/folders/0/releases`. */
@Serializable
private data class DiscogsCollectionPage(
    val pagination: DiscogsPagination = DiscogsPagination(),
    val releases: List<DiscogsCollectionRelease> = emptyList()
)

/** Single entry inside a user's Discogs wantlist page. */
@Serializable
private data class DiscogsWantItem(
    val id: Long = 0L,
    val rating: Int = 0,
    val notes: String = "",
    @SerialName("date_added")
    val dateAdded: String? = null,
    @SerialName("basic_information")
    val basicInfo: DiscogsBasicInfo = DiscogsBasicInfo()
)

/** Paginated response from `GET /users/{username}/wants`. */
@Serializable
private data class DiscogsWantsPage(
    val pagination: DiscogsPagination = DiscogsPagination(),
    val wants: List<DiscogsWantItem> = emptyList()
)

// --- Public Valuation Model ---

/**
 * Market valuation result resolved from Discogs marketplace suggestions or release `lowest_price`.
 *
 * @property currencyMismatch `true` when Discogs only returned a price suggestion in the user's
 *           Discogs account currency rather than the app's requested currency and no converted
 *           `lowest_price` fallback was available.
 */
data class DiscogsValueEstimate(
    val discogsReleaseId: Long,
    val estimatedValue: Double,
    val currencyCode: String = "USD",
    val currencyMismatch: Boolean = false
)

/** Internal parsed price suggestion pairing a positive value with its uppercase ISO currency code. */
private data class SuggestedCurrencyPrice(
    val value: Double,
    val currencyCode: String
)

/**
 * Authenticated HTTP client for the Discogs REST API v2.
 *
 * Supports barcode/catalog/title search, release details, Goldmine condition-matched
 * marketplace valuation, and user collection/wantlist sync.
 *
 * Key invariants:
 * - **Authentication:** Every endpoint requires a Discogs Personal Access Token passed as
 *   `Authorization: Discogs token=<token>`.
 * - **Rate limiting & retries:** Discogs enforces 60 authenticated requests/min (~1 req/sec).
 *   Outgoing calls are serialized through a coroutine [Mutex] with a default `1_050L` ms
 *   spacing, proactively back off when `X-Discogs-Ratelimit-Remaining <= 2`, and retry HTTP
 *   429 (honoring `Retry-After` up to 15 s), 5xx, and transient [IOException]s up to 3 times.
 * - **Threading:** All public suspending methods dispatch on [Dispatchers.IO] and propagate
 *   coroutine cancellation cleanly.
 */
class DiscogsClient(
    private val httpClient: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val userAgentProvider: () -> String = { MusicBrainzUserAgent.format() },
    private val minRequestIntervalMs: Long = 1_050L
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val rateLimitMutex = Mutex()
    private var nextAllowedRequestNs: Long = 0L

    // --- Database Search ---

    /** Searches Discogs releases matching the sanitized [rawBarcode] (up to 20 results). */
    suspend fun searchByBarcode(rawBarcode: String, token: String): Result<List<ReleaseSearchCandidate>> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val cleaned = BarcodeUtils.sanitize(rawBarcode)
                require(cleaned.isNotBlank()) { "Barcode is empty" }
                require(token.isNotBlank()) { "Discogs token is not configured" }

                val url = baseUrl.toHttpUrl().newBuilder()
                    .addPathSegments("database/search")
                    .addQueryParameter("barcode", cleaned)
                    .addQueryParameter("type", "release")
                    .addQueryParameter("per_page", "20")
                    .build()

                val body = executeGet(url.toString(), token)
                parseSearchResults(body, cleaned)
            }
        }

    /** Searches Discogs releases matching catalog number [catno] (up to 20 results). */
    suspend fun searchByCatalogNumber(catno: String, token: String): Result<List<ReleaseSearchCandidate>> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val cleaned = catno.trim()
                require(cleaned.isNotBlank()) { "Catalog number is empty" }
                require(token.isNotBlank()) { "Discogs token is not configured" }

                val url = baseUrl.toHttpUrl().newBuilder()
                    .addPathSegments("database/search")
                    .addQueryParameter("catno", cleaned)
                    .addQueryParameter("type", "release")
                    .addQueryParameter("per_page", "20")
                    .build()

                val body = executeGet(url.toString(), token)
                parseSearchResults(body, fallbackBarcode = "")
            }
        }

    /** Searches Discogs CD releases matching album [title] and/or [artist] (up to 20 results). */
    suspend fun searchByTitleAndArtist(title: String, artist: String, token: String): Result<List<ReleaseSearchCandidate>> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                require(token.isNotBlank()) { "Discogs token is not configured" }
                val builder = baseUrl.toHttpUrl().newBuilder()
                    .addPathSegments("database/search")
                    .addQueryParameter("type", "release")
                    .addQueryParameter("format", "CD")
                    .addQueryParameter("per_page", "20")
                if (title.isNotBlank()) builder.addQueryParameter("release_title", title.trim())
                if (artist.isNotBlank()) builder.addQueryParameter("artist", artist.trim())

                val body = executeGet(builder.build().toString(), token)
                parseSearchResults(body, fallbackBarcode = "")
            }
        }

    // --- Release Details & Condition-Matched Market Valuation ---

    /**
     * Fetches full release metadata and a condition-matched marketplace price suggestion for
     * [discogsReleaseId], falling back to Discogs' currency-converted `lowest_price` if the
     * suggestion currency differs from [targetCurrency].
     */
    suspend fun getReleaseDetails(
        discogsReleaseId: Long,
        token: String,
        fallbackBarcode: String = "",
        condition: CdCondition = CdCondition.VERY_GOOD_PLUS,
        targetCurrency: AppCurrency? = null
    ): Result<CdLookupDetails> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            require(token.isNotBlank()) { "Discogs token is not configured" }

            val urlBuilder = baseUrl.toHttpUrl().newBuilder()
                .addPathSegment("releases")
                .addPathSegment(discogsReleaseId.toString())
            if (targetCurrency != null) {
                urlBuilder.addQueryParameter("curr_abbr", targetCurrency.code)
            }
            val url = urlBuilder.build()

            // Launch both requests concurrently; the rate-limit mutex still paces outgoing HTTP calls safely
            val (detail, priceSuggestion) = coroutineScope {
                val detailDeferred = async {
                    val body = executeGet(url.toString(), token)
                    json.decodeFromString<DiscogsReleaseDetail>(body)
                }
                val priceDeferred = async {
                    fetchPriceSuggestionForId(discogsReleaseId, token, condition)
                }
                detailDeferred.await() to priceDeferred.await()
            }

            // Prefer condition-matched suggestion when currency matches; avoid returning a mismatched currency when targetCurrency is specified
            val suggestedValue = when {
                priceSuggestion != null && (targetCurrency == null ||
                    priceSuggestion.currencyCode.equals(targetCurrency.code, ignoreCase = true)) -> {
                    priceSuggestion.value
                }
                detail.lowestPrice != null && detail.lowestPrice > 0.0 -> detail.lowestPrice
                targetCurrency == null -> priceSuggestion?.value
                else -> null
            }

            mapReleaseDetail(detail, fallbackBarcode, suggestedValue)
        }
    }

    /**
     * Resolves a condition-matched market value estimate from Discogs.
     *
     * When [discogsReleaseId] is `null`, attempts to locate the release via [barcode] first
     * and then [title] + [artist]. If `/marketplace/price_suggestions` returns a different
     * currency than [targetCurrency], falls back to `/releases/{id}?curr_abbr=` for server-side
     * conversion, or returns the original suggestion flagged with [DiscogsValueEstimate.currencyMismatch].
     *
     * @return `Result.success(null)` if no matching release or marketplace price exists.
     */
    suspend fun fetchEstimatedValue(
        discogsReleaseId: Long?,
        barcode: String?,
        title: String,
        artist: String,
        condition: CdCondition,
        token: String,
        targetCurrency: AppCurrency? = null
    ): Result<DiscogsValueEstimate?> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            require(token.isNotBlank()) { "Add a free Discogs Personal Access Token in Settings to fetch market values." }

            val resolvedId = discogsReleaseId ?: run {
                val fromBarcode = barcode?.takeIf(String::isNotBlank)?.let {
                    searchByBarcode(it, token).getOrNull()?.firstOrNull()?.discogsReleaseId
                }
                fromBarcode ?: searchByTitleAndArtist(title, artist, token)
                    .getOrNull()?.firstOrNull()?.discogsReleaseId
            } ?: return@runCatchingCancellable null

            val suggested = fetchPriceSuggestionForId(resolvedId, token, condition)
            if (suggested != null) {
                val matchesTarget = targetCurrency == null ||
                    suggested.currencyCode.equals(targetCurrency.code, ignoreCase = true)
                if (matchesTarget) {
                    return@runCatchingCancellable DiscogsValueEstimate(
                        discogsReleaseId = resolvedId,
                        estimatedValue = suggested.value,
                        currencyCode = suggested.currencyCode,
                        currencyMismatch = false
                    )
                }
                // Discogs price_suggestions returned a different currency than the user's app currency.
                // Ask /releases/{id}?curr_abbr=TARGET so Discogs converts lowest_price natively.
                val convertedLowest = fetchLowestPriceInCurrency(resolvedId, token, targetCurrency)
                if (convertedLowest != null) {
                    return@runCatchingCancellable DiscogsValueEstimate(
                        discogsReleaseId = resolvedId,
                        estimatedValue = convertedLowest,
                        currencyCode = targetCurrency!!.code,
                        currencyMismatch = false
                    )
                }
                return@runCatchingCancellable DiscogsValueEstimate(
                    discogsReleaseId = resolvedId,
                    estimatedValue = suggested.value,
                    currencyCode = suggested.currencyCode,
                    currencyMismatch = true
                )
            }

            // Fallback to release lowest_price (in targetCurrency if specified)
            val fallbackPrice = fetchLowestPriceInCurrency(resolvedId, token, targetCurrency)
                ?: return@runCatchingCancellable null
            DiscogsValueEstimate(
                discogsReleaseId = resolvedId,
                estimatedValue = fallbackPrice,
                currencyCode = targetCurrency?.code ?: "USD",
                currencyMismatch = false
            )
        }
    }

    /** Fetches `/releases/{releaseId}` with optional `curr_abbr` to obtain a currency-converted `lowest_price`. */
    private suspend fun fetchLowestPriceInCurrency(
        releaseId: Long,
        token: String,
        targetCurrency: AppCurrency?
    ): Double? {
        val urlBuilder = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("releases")
            .addPathSegment(releaseId.toString())
        if (targetCurrency != null) {
            urlBuilder.addQueryParameter("curr_abbr", targetCurrency.code)
        }
        val detail = json.decodeFromString<DiscogsReleaseDetail>(executeGet(urlBuilder.build().toString(), token))
        return detail.lowestPrice?.takeIf { it > 0.0 }
    }

    // --- Account Identity, Collection & Wantlist Sync ---

    /** Resolves the Discogs username associated with [token] via `/oauth/identity`. */
    suspend fun fetchUsername(token: String): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            require(token.isNotBlank()) { "Add a Discogs Personal Access Token first." }
            val url = baseUrl.toHttpUrl().newBuilder()
                .addPathSegments("oauth/identity")
                .build()
            val body = executeGet(url.toString(), token)
            val parsed = json.decodeFromString<DiscogsIdentityResponse>(body)
            parsed.username.trim().ifBlank {
                throw IOException("Unable to detect Discogs username from token")
            }
        }
    }

    /**
     * Downloads the user's Discogs collection (folder `0` = "All") and optionally their wantlist,
     * mapping custom Discogs folders (`id > 1`) onto [CdEntity.location].
     *
     * Paginates up to [MAX_IMPORT_PAGES] (50 pages × 100 items) per list and reports human-readable
     * status updates via [onProgress]. Folder lookup errors degrade gracefully to empty locations.
     */
    suspend fun fetchUserCollectionAndWantlist(
        token: String,
        usernameOverride: String? = null,
        includeWantlist: Boolean = true,
        pageDelayMs: Long = 0L,
        onProgress: (String) -> Unit = {}
    ): Result<List<CdWithTracks>> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            require(token.isNotBlank()) { "Add a Discogs Personal Access Token in Settings first." }
            onProgress("Connecting to Discogs account...")
            val username = usernameOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: fetchUsername(token).getOrThrow()

            // Best-effort folder fetch: skip built-in folder IDs 0 ("All") and 1 ("Uncategorized")
            val folderNamesById = try {
                val folderUrl = baseUrl.toHttpUrl().newBuilder()
                    .addPathSegment("users")
                    .addPathSegment(username)
                    .addPathSegments("collection/folders")
                    .build()
                val foldersResp = json.decodeFromString<DiscogsFoldersResponse>(executeGet(folderUrl.toString(), token))
                foldersResp.folders
                    .filter { it.id > 1L && it.name.isNotBlank() && !it.name.equals("Uncategorized", ignoreCase = true) }
                    .associate { it.id to it.name.trim() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyMap()
            }

            val imported = mutableListOf<CdWithTracks>()

            var page = 1
            var totalPages = 1
            while (page <= totalPages && page <= MAX_IMPORT_PAGES) {
                onProgress("Downloading Discogs collection (page $page/$totalPages)...")
                // Folder 0 is Discogs' virtual "All" folder covering every release across custom folders
                val url = baseUrl.toHttpUrl().newBuilder()
                    .addPathSegment("users")
                    .addPathSegment(username)
                    .addPathSegments("collection/folders/0/releases")
                    .addQueryParameter("per_page", "100")
                    .addQueryParameter("page", page.toString())
                    .build()
                val resp = json.decodeFromString<DiscogsCollectionPage>(executeGet(url.toString(), token))
                totalPages = resp.pagination.pages.coerceAtLeast(1)
                for (entry in resp.releases) {
                    imported.add(mapCollectionRelease(entry, folderNamesById[entry.folderId].orEmpty()))
                }
                page++
                if (page <= totalPages && pageDelayMs > 0L) delay(pageDelayMs)
            }

            if (includeWantlist) {
                var wantPage = 1
                var wantPages = 1
                while (wantPage <= wantPages && wantPage <= MAX_IMPORT_PAGES) {
                    onProgress("Downloading Discogs wantlist (page $wantPage/$wantPages)...")
                    val url = baseUrl.toHttpUrl().newBuilder()
                        .addPathSegment("users")
                        .addPathSegment(username)
                        .addPathSegment("wants")
                        .addQueryParameter("per_page", "100")
                        .addQueryParameter("page", wantPage.toString())
                        .build()
                    val resp = json.decodeFromString<DiscogsWantsPage>(executeGet(url.toString(), token))
                    wantPages = resp.pagination.pages.coerceAtLeast(1)
                    for (want in resp.wants) {
                        imported.add(mapWantItem(want))
                    }
                    wantPage++
                    if (wantPage <= wantPages && pageDelayMs > 0L) delay(pageDelayMs)
                }
            }

            imported
        }
    }

    /**
     * Adds [discogsReleaseId] to the authenticated user's Discogs collection inside folder `1`
     * ("Uncategorized", Discogs' standard write target).
     */
    suspend fun pushReleaseToCollection(
        token: String,
        discogsReleaseId: Long,
        usernameOverride: String? = null
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            require(token.isNotBlank()) { "Add a Discogs Personal Access Token in Settings first." }
            require(discogsReleaseId > 0L) { "Missing Discogs release ID" }
            val username = usernameOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: fetchUsername(token).getOrThrow()
            val url = baseUrl.toHttpUrl().newBuilder()
                .addPathSegment("users")
                .addPathSegment(username)
                .addPathSegments("collection/folders/1/releases")
                .addPathSegment(discogsReleaseId.toString())
                .build()
            executePost(url.toString(), token, "{}")
            discogsReleaseId
        }
    }

    // --- Response Mapping & Parsing Helpers ---

    /**
     * Maps a Discogs collection entry to a local [CdWithTracks] (collection pages omit tracklists).
     * Extracts Discogs' built-in note fields: `1` = Media Condition, `2` = Sleeve Condition, `3+` = custom notes.
     */
    private fun mapCollectionRelease(entry: DiscogsCollectionRelease, folderLocation: String): CdWithTracks {
        val info = entry.basicInfo
        val mediaGrade = entry.notes.firstOrNull { it.fieldId == 1 }?.value
        val sleeveGrade = entry.notes.firstOrNull { it.fieldId == 2 }?.value
        val userNotes = entry.notes
            .filter { it.fieldId >= 3 && it.value.isNotBlank() }
            .joinToString("\n") { it.value.trim() }
        val cd = mapBasicInfoToCd(
            releaseId = entry.id.takeIf { it > 0L } ?: info.id,
            info = info,
            rating = entry.rating,
            condition = parseDiscogsGrade(mediaGrade),
            sleeveCondition = parseDiscogsGrade(sleeveGrade),
            location = folderLocation,
            notes = userNotes,
            dateAdded = entry.dateAdded,
            isWishlist = false
        )
        return CdWithTracks(cd = cd, tracks = emptyList())
    }

    /** Maps a Discogs wantlist entry to a wishlist [CdWithTracks] with unspecified physical grades. */
    private fun mapWantItem(want: DiscogsWantItem): CdWithTracks {
        val info = want.basicInfo
        val cd = mapBasicInfoToCd(
            releaseId = want.id.takeIf { it > 0L } ?: info.id,
            info = info,
            rating = want.rating,
            condition = CdCondition.UNSPECIFIED,
            sleeveCondition = CdCondition.UNSPECIFIED,
            location = "",
            notes = want.notes.trim(),
            dateAdded = want.dateAdded,
            isWishlist = true
        )
        return CdWithTracks(cd = cd, tracks = emptyList())
    }

    /** Shared mapper converting [DiscogsBasicInfo] into a local [CdEntity] for collection/wantlist sync. */
    private fun mapBasicInfoToCd(
        releaseId: Long,
        info: DiscogsBasicInfo,
        rating: Int,
        condition: CdCondition,
        sleeveCondition: CdCondition,
        location: String,
        notes: String,
        dateAdded: String?,
        isWishlist: Boolean
    ): CdEntity {
        val artist = formatDiscogsArtists(info.artists)
        val firstLabel = info.labels.firstOrNull()
        val discCount = info.formats.sumOf { it.qty?.toIntOrNull() ?: 1 }.coerceAtLeast(1)
        val formatStr = info.formats.joinToString(" + ") { fmt ->
            val q = fmt.qty?.toIntOrNull() ?: 1
            if (q > 1) "${q}×${fmt.name}" else fmt.name
        }.ifBlank { "CD" }
        val genres = (info.genres + info.styles)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .take(3)
            .joinToString(", ")
            .ifBlank { null }
        val coverUrl = UrlSafety.sanitizeHttpsUrl(info.coverImage)
            ?: UrlSafety.sanitizeHttpsUrl(info.thumb)
        val addedMs = dateAdded?.let {
            try {
                Instant.parse(it).toEpochMilli()
            } catch (_: Exception) {
                null
            }
        } ?: System.currentTimeMillis()

        return CdEntity(
            discogsReleaseId = releaseId.takeIf { it > 0L },
            title = info.title.ifBlank { "Untitled Release" },
            artist = artist,
            releaseYear = info.year.takeIf { it in 1900..2100 },
            label = firstLabel?.name?.takeIf(String::isNotBlank),
            // Discogs uses the literal string "none" when a release has no printed catalog number
            catalogNumber = firstLabel?.catno?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) },
            format = formatStr,
            discCount = discCount,
            genre = genres,
            coverArtUrl = coverUrl,
            condition = condition,
            sleeveCondition = sleeveCondition,
            rating = rating.coerceIn(0, 5),
            location = location,
            notes = notes,
            isWishlist = isWishlist,
            addedAtEpochMs = addedMs
        )
    }

    /** Maps Discogs Goldmine grading labels (e.g. `"Very Good Plus (VG+)"`, `"NM"`) to [CdCondition]. */
    private fun parseDiscogsGrade(raw: String?): CdCondition {
        if (raw.isNullOrBlank()) return CdCondition.UNSPECIFIED
        val lower = raw.trim().lowercase()
        return when {
            lower.startsWith("mint") || lower == "m" -> CdCondition.MINT
            lower.startsWith("near mint") || lower.startsWith("nm") -> CdCondition.NEAR_MINT
            // Check VG+ before generic "very good" so "Very Good Plus (VG+)" isn't downgraded to VG
            lower.contains("vg+") || lower.startsWith("very good plus") -> CdCondition.VERY_GOOD_PLUS
            lower.startsWith("very good") || lower == "vg" -> CdCondition.VERY_GOOD
            lower.startsWith("good") || lower.startsWith("g") -> CdCondition.GOOD
            lower.startsWith("fair") || lower == "f" -> CdCondition.FAIR
            lower.startsWith("poor") || lower == "p" -> CdCondition.POOR
            else -> CdCondition.fromString(raw)
        }
    }

    /** Joins Discogs artist entries with their `join` tokens and strips numeric disambiguation suffixes. */
    private fun formatDiscogsArtists(artists: List<DiscogsArtist>): String {
        if (artists.isEmpty()) return "Unknown Artist"
        val sb = StringBuilder()
        artists.forEachIndexed { index, art ->
            sb.append(stripDisambiguation(art.name))
            if (index < artists.lastIndex) {
                val joiner = art.join.trim().ifEmpty { "," }
                sb.append(if (joiner == ",") ", " else " $joiner ")
            }
        }
        return sb.toString().trim().ifBlank { "Unknown Artist" }
    }

    /**
     * Queries `/marketplace/price_suggestions/{discogsReleaseId}` and selects the Goldmine grade
     * matching [condition] (mapping [CdCondition.UNSPECIFIED] to `VG+` as the mid-market baseline,
     * with fallbacks to `VG+` or any available grade). Returns `null` on non-cancellation failures
     * so missing marketplace history never breaks release loading.
     */
    private suspend fun fetchPriceSuggestionForId(
        discogsReleaseId: Long,
        token: String,
        condition: CdCondition
    ): SuggestedCurrencyPrice? {
        return try {
            val url = baseUrl.toHttpUrl().newBuilder()
                .addPathSegments("marketplace/price_suggestions")
                .addPathSegment(discogsReleaseId.toString())
                .build()
            val body = executeGet(url.toString(), token)
            val suggestions = json.decodeFromString<Map<String, DiscogsPriceSuggestion>>(body)
            val preferredKey = when (condition) {
                CdCondition.MINT -> "Mint (M)"
                CdCondition.NEAR_MINT -> "Near Mint (NM or M-)"
                CdCondition.VERY_GOOD_PLUS, CdCondition.UNSPECIFIED -> "Very Good Plus (VG+)"
                CdCondition.VERY_GOOD -> "Very Good (VG)"
                CdCondition.GOOD -> "Good Plus (G+)"
                CdCondition.FAIR -> "Fair (F)"
                CdCondition.POOR -> "Poor (P)"
            }
            val matched = suggestions[preferredKey]
                ?: suggestions["Very Good Plus (VG+)"]
                ?: suggestions.values.firstOrNull()
            val value = matched?.value?.takeIf { it > 0.0 } ?: return null
            val currency = matched.currency.trim().uppercase().ifEmpty { "USD" }
            SuggestedCurrencyPrice(value = value, currencyCode = currency)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses a Discogs `/database/search` payload into [ReleaseSearchCandidate]s, splitting
     * Discogs' `"Artist - Title"` string, assigning synthetic `"discogs:<id>"` keys, and
     * prioritizing CD formats at the top of the list.
     */
    internal fun parseSearchResults(body: String, fallbackBarcode: String): List<ReleaseSearchCandidate> {
        val parsed = json.decodeFromString<DiscogsSearchResponse>(body)
        return parsed.results
            .filter { it.id > 0L }
            .map { item ->
                // Discogs search titles conventionally combine artist and release with " - "
                val splitIdx = item.title.indexOf(" - ")
                val artist = if (splitIdx > 0) stripDisambiguation(item.title.substring(0, splitIdx)) else "Unknown Artist"
                val albumTitle = if (splitIdx > 0) item.title.substring(splitIdx + 3).trim() else item.title
                val formatSummary = item.format.take(2).joinToString(", ").ifBlank { "CD" }
                ReleaseSearchCandidate(
                    mbid = "discogs:${item.id}",
                    releaseGroupId = null,
                    title = albumTitle.ifBlank { "Untitled Release" },
                    artist = artist.ifBlank { "Unknown Artist" },
                    releaseDate = item.year,
                    releaseYear = item.year?.toIntOrNull(),
                    country = item.country?.takeIf(String::isNotBlank),
                    label = item.label.firstOrNull()?.takeIf(String::isNotBlank),
                    catalogNumber = item.catno?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) },
                    barcode = item.barcode.firstOrNull()?.takeIf(String::isNotBlank) ?: fallbackBarcode.ifBlank { null },
                    format = formatSummary,
                    discCount = 1,
                    trackCount = 0,
                    status = "Discogs",
                    score = 90,
                    coverArtThumbnailUrl = item.coverImage?.takeIf(String::isNotBlank)
                        ?: item.thumb.orEmpty(),
                    source = LookupSource.DISCOGS,
                    discogsReleaseId = item.id
                )
            }
            .sortedByDescending { it.format.contains("CD", ignoreCase = true) }
    }

    /** Converts a full [DiscogsReleaseDetail] into [CdLookupDetails], skipping non-track section headings. */
    private fun mapReleaseDetail(
        detail: DiscogsReleaseDetail,
        fallbackBarcode: String,
        estimatedValue: Double?
    ): CdLookupDetails {
        val artist = formatDiscogsArtists(detail.artists)
        val firstLabel = detail.labels.firstOrNull()
        val discCount = detail.formats.sumOf { it.qty?.toIntOrNull() ?: 1 }.coerceAtLeast(1)
        val formatStr = detail.formats.joinToString(" + ") { fmt ->
            val q = fmt.qty?.toIntOrNull() ?: 1
            if (q > 1) "${q}×${fmt.name}" else fmt.name
        }.ifBlank { "CD" }

        val genres = (detail.genres + detail.styles)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .take(3)
            .joinToString(", ")
            .ifBlank { null }

        val primaryCover = detail.images.firstOrNull { it.type == "primary" }?.uri?.takeIf(String::isNotBlank)
            ?: detail.images.firstOrNull()?.uri?.takeIf(String::isNotBlank)
            ?: detail.thumb?.takeIf(String::isNotBlank)

        val tracks = mutableListOf<TrackDraft>()
        var fallbackCounter = 1
        for (t in detail.tracklist) {
            // Skip Discogs structural entries like "heading" (disc titles) or "index" (medley groupings)
            if (!t.type.equals("track", ignoreCase = true) && t.type.isNotBlank()) continue
            if (t.title.isBlank()) continue
            val (disc, num) = parseDiscogsTrackPosition(t.position, fallbackCounter)
            tracks.add(
                TrackDraft(
                    discNumber = disc,
                    trackNumber = num,
                    trackNumberDisplay = t.position.ifBlank { num.toString() },
                    title = t.title.trim(),
                    durationMs = BarcodeUtils.parseDurationMs(t.duration)
                )
            )
            fallbackCounter++
        }

        return CdLookupDetails(
            musicBrainzReleaseId = null,
            musicBrainzReleaseGroupId = null,
            discogsReleaseId = detail.id.takeIf { it > 0L },
            title = detail.title.ifBlank { "Untitled Release" },
            artist = artist,
            barcode = fallbackBarcode,
            releaseDate = detail.released?.takeIf(String::isNotBlank) ?: detail.year?.toString(),
            releaseYear = detail.year?.takeIf { it in 1900..2100 } ?: BarcodeUtils.extractYear(detail.released),
            country = detail.country?.takeIf(String::isNotBlank),
            label = firstLabel?.name?.takeIf(String::isNotBlank),
            catalogNumber = firstLabel?.catno?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) },
            format = formatStr,
            discCount = discCount,
            genre = genres,
            primaryCoverArtUrl = primaryCover,
            fallbackCoverArtUrl = null,
            estimatedValue = estimatedValue,
            tracks = tracks
        )
    }

    /**
     * Parses Discogs track positions into `(discNumber, trackNumber)` pairs.
     *
     * Handles multi-disc notations (`"1-03"`, `"2.5"`, `"CD2-1"`, `"Disc1-4"`) and plain
     * integers (`"7"`), falling back to `(1, fallbackNum)` for non-numeric positions like `"A1"`.
     */
    private fun parseDiscogsTrackPosition(position: String, fallbackNum: Int): Pair<Int, Int> {
        val clean = position.trim()
        val multiDisc = MULTI_DISC_POSITION_REGEX.matchEntire(clean)
        if (multiDisc != null) {
            val disc = multiDisc.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: 1
            val num = multiDisc.groupValues[2].toIntOrNull()?.coerceAtLeast(1) ?: fallbackNum
            return disc to num
        }
        val simpleNum = clean.toIntOrNull()
        return 1 to (simpleNum ?: fallbackNum)
    }

    /** Removes Discogs' trailing numeric artist disambiguation suffix (e.g. `"Nirvana (2)"` -> `"Nirvana"`). */
    private fun stripDisambiguation(name: String): String {
        return name.replace(DISAMBIGUATION_REGEX, "").trim()
    }

    // --- HTTP Transport, Rate Limiting & Retry Logic ---

    /** Sentinel exception used to exit the retry loop immediately on non-retryable 4xx responses. */
    private class NonRetryableDiscogsException(message: String) : IOException(message)

    /** Issues an authenticated JSON `GET` request through [executeWithRateLimitAndRetry]. */
    private suspend fun executeGet(url: String, token: String): String {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgentProvider())
            .header("Authorization", "Discogs token=$token")
            .header("Accept", "application/json")
            .build()
        return executeWithRateLimitAndRetry(request, isPost = false)
    }

    /** Issues an authenticated JSON `POST` request through [executeWithRateLimitAndRetry]. */
    private suspend fun executePost(url: String, token: String, jsonBody: String): String {
        val request = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", userAgentProvider())
            .header("Authorization", "Discogs token=$token")
            .header("Accept", "application/json")
            .build()
        return executeWithRateLimitAndRetry(request, isPost = true)
    }

    /**
     * Executes [request] under Discogs rate-limit pacing with up to [MAX_ATTEMPTS] attempts.
     *
     * - Fails fast on HTTP 401, 403, 404, and other non-429 4xx responses with actionable messages.
     * - Retries HTTP 429 (honoring `Retry-After` clamped to `[1.5 s, 15 s]`), 5xx, and transient [IOException]s.
     * - Proactively inserts a [LOW_QUOTA_BACKOFF_MS] cooldown when `X-Discogs-Ratelimit-Remaining <= 2`
     *   to avoid tripping 429 during multi-page imports or concurrent detail/price fetches.
     */
    private suspend fun executeWithRateLimitAndRetry(request: Request, isPost: Boolean): String {
        var attempt = 0
        var lastException: Exception? = null
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            awaitRateLimitSlot()
            try {
                val outcome = httpClient.newCall(request).executeCancellable { response ->
                    val body = response.body?.string().orEmpty()
                    val remaining = response.header("X-Discogs-Ratelimit-Remaining")?.trim()?.toIntOrNull()
                    when {
                        response.isSuccessful -> {
                            AttemptOutcome.Success(body, remaining)
                        }
                        response.code == 401 -> {
                            throw NonRetryableDiscogsException("Invalid Discogs token (HTTP 401). Check your token in Settings.")
                        }
                        response.code == 403 -> {
                            throw NonRetryableDiscogsException(
                                if (isPost) "Discogs token lacks permission to modify collection (HTTP 403)."
                                else "Discogs request forbidden (HTTP 403)."
                            )
                        }
                        response.code == 404 -> {
                            throw NonRetryableDiscogsException("Release not found on Discogs (HTTP 404).")
                        }
                        response.code == 429 -> {
                            val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
                            val backoffMs = if (retryAfterSec != null) {
                                (retryAfterSec * 1_000L).coerceIn(1_500L, MAX_RETRY_AFTER_MS)
                            } else {
                                (2_500L * attempt).coerceAtMost(MAX_RETRY_AFTER_MS)
                            }
                            AttemptOutcome.Retry(
                                exception = IOException("Discogs rate limit reached (HTTP 429). Please wait a moment and try again."),
                                backoffMs = backoffMs
                            )
                        }
                        response.code in 500..599 -> {
                            AttemptOutcome.Retry(
                                exception = IOException("Discogs server error (HTTP ${response.code})"),
                                backoffMs = (1_000L * attempt).coerceAtMost(5_000L)
                            )
                        }
                        else -> {
                            val action = if (isPost) "push" else "request"
                            throw NonRetryableDiscogsException("Discogs $action failed (HTTP ${response.code})")
                        }
                    }
                }
                when (outcome) {
                    is AttemptOutcome.Success -> {
                        // Proactively cool down before exhausting the 60 req/min rolling window
                        if (outcome.remaining != null && outcome.remaining <= 2) {
                            recordBackoff(LOW_QUOTA_BACKOFF_MS)
                        }
                        return outcome.body
                    }
                    is AttemptOutcome.Retry -> {
                        lastException = outcome.exception
                        if (attempt < MAX_ATTEMPTS) {
                            recordBackoff(outcome.backoffMs)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: NonRetryableDiscogsException) {
                throw e
            } catch (e: IOException) {
                lastException = e
                if (attempt < MAX_ATTEMPTS) {
                    recordBackoff((800L * attempt).coerceAtMost(3_000L))
                } else {
                    throw e
                }
            }
        }
        throw lastException ?: IOException("Discogs request failed")
    }

    /** Classification of a single HTTP attempt inside [executeWithRateLimitAndRetry]. */
    private sealed interface AttemptOutcome {
        data class Success(val body: String, val remaining: Int?) : AttemptOutcome
        data class Retry(val exception: IOException, val backoffMs: Long) : AttemptOutcome
    }

    /**
     * Pushes [nextAllowedRequestNs] forward monotonically for retries and low-quota cooldowns.
     * Capped at 25 ms when rate limiting is disabled (unit tests).
     */
    private suspend fun recordBackoff(backoffMs: Long) {
        val scaled = if (minRequestIntervalMs <= 0L) backoffMs.coerceAtMost(25L) else backoffMs
        rateLimitMutex.withLock {
            val targetNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(scaled)
            if (targetNs > nextAllowedRequestNs) {
                nextAllowedRequestNs = targetNs
            }
        }
    }

    /**
     * Serializes outgoing requests through [rateLimitMutex] using monotonic [System.nanoTime]
     * so concurrent requests stay paced at [minRequestIntervalMs].
     */
    private suspend fun awaitRateLimitSlot() {
        rateLimitMutex.withLock {
            val nowNs = System.nanoTime()
            if (nextAllowedRequestNs > nowNs) {
                val waitMs = TimeUnit.NANOSECONDS.toMillis(nextAllowedRequestNs - nowNs).coerceAtLeast(1L)
                // Delay intentionally runs under the lock to queue concurrent callers sequentially
                delay(waitMs)
            }
            if (minRequestIntervalMs > 0L) {
                nextAllowedRequestNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(minRequestIntervalMs)
            }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.discogs.com/"
        // Safety cap (50 × 100 = 5,000 items) preventing runaway pagination loops during import
        private const val MAX_IMPORT_PAGES = 50
        private const val MAX_ATTEMPTS = 3
        private const val MAX_RETRY_AFTER_MS = 15_000L
        private const val LOW_QUOTA_BACKOFF_MS = 2_500L
        // Matches multi-disc track positions such as "1-03", "2.5", "CD2-1", or "Disc1-4"
        private val MULTI_DISC_POSITION_REGEX = Regex("^(?:CD|Disc)?(\\d+)[.-](\\d+)$", RegexOption.IGNORE_CASE)
        // Matches Discogs' trailing artist disambiguation number, e.g. " (2)"
        private val DISAMBIGUATION_REGEX = Regex("\\s+\\(\\d+\\)$")
    }
}
