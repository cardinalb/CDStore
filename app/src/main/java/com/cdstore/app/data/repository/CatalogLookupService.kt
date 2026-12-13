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

class CatalogLookupService(
    private val cdDao: CdDao,
    private val musicBrainzClient: MusicBrainzClient,
    private val discogsClient: DiscogsClient,
    private val preferences: PreferencesGateway
) {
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
            if (discogsResult.isFailure && mbResult.isSuccess) {
                return discogsResult
            }
        }
        return mbResult
    }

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
