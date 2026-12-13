// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.repository

import com.cdstore.app.data.local.CdDao
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.DiscogsValueEstimate
import com.cdstore.app.data.remote.LookupSource
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.remote.ReleaseSearchCandidate

/**
 * Coordinates remote release catalog lookups and Discogs market-value refreshes.
 *
 * All search entry points follow a **MusicBrainz-first, Discogs-fallback** strategy:
 * 1. Query MusicBrainz first (requires no user token and yields rich release/track metadata).
 * 2. If MusicBrainz returns no candidates (empty list or failure) *and* the user has configured
 *    a Discogs Personal Access Token via [PreferencesGateway], fall back to Discogs.
 * 3. Error precedence: if MusicBrainz succeeded with zero results and Discogs subsequently failed
 *    (e.g., invalid token or rate limit), the Discogs failure is surfaced so the UI can report it;
 *    otherwise the original MusicBrainz result is returned.
 */
class CatalogLookupService(
    private val cdDao: CdDao,
    private val musicBrainzClient: MusicBrainzClient,
    private val discogsClient: DiscogsClient,
    private val preferences: PreferencesGateway
) {
    /**
     * Searches remote catalogs by UPC/EAN barcode using the MusicBrainz -> Discogs fallback order.
     */
    suspend fun lookupByBarcode(rawBarcode: String): Result<List<ReleaseSearchCandidate>> {
        val mbResult = musicBrainzClient.searchByBarcode(rawBarcode)
        val mbList = mbResult.getOrNull()
        if (!mbList.isNullOrEmpty()) {
            return Result.success(mbList)
        }
        val discogsToken = preferences.getDiscogsToken()
        if (discogsToken.isNotBlank()) {
            val discogsResult = discogsClient.searchByBarcode(rawBarcode, discogsToken)
            if (discogsResult.isSuccess && !discogsResult.getOrNull().isNullOrEmpty()) {
                return discogsResult
            }
            // Prefer surfacing a Discogs error when MusicBrainz simply had no matches, so auth/quota issues aren't hidden.
            if (discogsResult.isFailure && mbResult.isSuccess) {
                return discogsResult
            }
        }
        return mbResult
    }

    /**
     * Searches remote catalogs by record-label catalog number using the MusicBrainz -> Discogs
     * fallback order.
     */
    suspend fun lookupByCatalogNumber(rawCatNo: String): Result<List<ReleaseSearchCandidate>> {
        val mbResult = musicBrainzClient.searchByCatalogNumber(rawCatNo)
        val mbList = mbResult.getOrNull()
        if (!mbList.isNullOrEmpty()) {
            return Result.success(mbList)
        }
        val discogsToken = preferences.getDiscogsToken()
        if (discogsToken.isNotBlank()) {
            val discogsResult = discogsClient.searchByCatalogNumber(rawCatNo, discogsToken)
            if (discogsResult.isSuccess && !discogsResult.getOrNull().isNullOrEmpty()) {
                return discogsResult
            }
            if (discogsResult.isFailure && mbResult.isSuccess) {
                return discogsResult
            }
        }
        return mbResult
    }

    /**
     * Searches remote catalogs by album [title] and [artist] using the MusicBrainz -> Discogs
     * fallback order.
     */
    suspend fun searchCatalog(title: String, artist: String): Result<List<ReleaseSearchCandidate>> {
        val mbResult = musicBrainzClient.searchByTitleAndArtist(title, artist)
        val mbList = mbResult.getOrNull()
        if (!mbList.isNullOrEmpty()) {
            return Result.success(mbList)
        }
        val discogsToken = preferences.getDiscogsToken()
        if (discogsToken.isNotBlank()) {
            val discogsResult = discogsClient.searchByTitleAndArtist(title, artist, discogsToken)
            if (discogsResult.isSuccess && !discogsResult.getOrNull().isNullOrEmpty()) {
                return discogsResult
            }
            if (discogsResult.isFailure && mbResult.isSuccess) {
                return discogsResult
            }
        }
        return mbResult
    }

    /**
     * Fetches full release metadata, tracklist, and cover art URLs for a chosen search [candidate],
     * routing to [DiscogsClient] or [MusicBrainzClient] based on [ReleaseSearchCandidate.source].
     *
     * @param fallbackBarcode Original scanned barcode to preserve if the remote release omits one.
     */
    suspend fun fetchCandidateDetails(
        candidate: ReleaseSearchCandidate,
        fallbackBarcode: String = ""
    ): Result<CdLookupDetails> {
        return when (candidate.source) {
            LookupSource.DISCOGS -> {
                val discogsId = candidate.discogsReleaseId
                    ?: return Result.failure(IllegalArgumentException("Missing Discogs release ID"))
                val token = preferences.getDiscogsToken()
                discogsClient.getReleaseDetails(
                    discogsReleaseId = discogsId,
                    token = token,
                    fallbackBarcode = fallbackBarcode,
                    targetCurrency = preferences.currentCurrency()
                )
            }
            LookupSource.MUSICBRAINZ -> {
                musicBrainzClient.getReleaseDetails(candidate.mbid, fallbackBarcode)
            }
        }
    }

    /**
     * Fetches a Discogs marketplace valuation for [cd] in the user's configured currency and
     * persists the result to Room.
     *
     * If Discogs returns a price in a different currency (`estimate.currencyMismatch == true`),
     * the valuation is intentionally **not** persisted so portfolio totals stay currency-consistent;
     * however, a newly discovered `discogsReleaseId` is still cached on the CD to accelerate
     * subsequent lookups.
     */
    suspend fun refreshDiscogsEstimatedValue(cd: CdEntity): Result<DiscogsValueEstimate?> {
        val token = preferences.getDiscogsToken()
        val targetCurrency = preferences.currentCurrency()
        val result = discogsClient.fetchEstimatedValue(
            discogsReleaseId = cd.discogsReleaseId,
            barcode = cd.barcode.ifBlank { null },
            title = cd.title,
            artist = cd.artist,
            condition = cd.condition,
            token = token,
            targetCurrency = targetCurrency
        )
        result.getOrNull()?.let { estimate ->
            if (!estimate.currencyMismatch) {
                cdDao.updateEstimatedValue(
                    id = cd.id,
                    estimatedValue = estimate.estimatedValue,
                    discogsReleaseId = estimate.discogsReleaseId,
                    updatedAt = System.currentTimeMillis()
                )
            } else if (cd.discogsReleaseId == null) {
                // Currency didn't match, so skip saving the price, but retain the matched Discogs ID.
                cdDao.updateDiscogsReleaseId(
                    id = cd.id,
                    discogsReleaseId = estimate.discogsReleaseId,
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
        return result
    }
}
