// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.local.AppPreferences
import com.cdstore.app.data.local.CdDatabase
import com.cdstore.app.data.media.CdMediaStore
import com.cdstore.app.data.remote.CdLookupDetails
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.remote.UserAgentPreferences
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.util.UrlSafety
import com.cdstore.app.widget.CdStoreWidgetProvider
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File

class CdStoreApplication : Application(), ImageLoaderFactory {

    val userAgentPreferences: UserAgentPreferences by lazy {
        UserAgentPreferences(this)
    }

    val appPreferences: AppPreferences by lazy {
        AppPreferences(this)
    }

    // Shared connection pool & dispatcher WITHOUT a disk cache (used by authenticated Drive/Discogs clients and Coil)
    val httpClient: OkHttpClient by lazy {
        MusicBrainzClient.defaultOkHttpClient(
            userAgentProvider = { userAgentPreferences.currentUserAgent() },
            userAgentHostFilter = UrlSafety::isAllowedUserAgentHost
        )
    }

    // Separate disk-cached child client strictly for public, unauthenticated MusicBrainz GET requests
    private val musicBrainzHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .cache(Cache(File(cacheDir, "mb_http_cache"), 5L * 1024L * 1024L))
            .build()
    }

    val database: CdDatabase by lazy { CdDatabase.getInstance(this) }

    val musicBrainzClient: MusicBrainzClient by lazy {
        MusicBrainzClient(
            httpClient = musicBrainzHttpClient,
            userAgentProvider = { userAgentPreferences.currentUserAgent() }
        )
    }

    val discogsClient: DiscogsClient by lazy {
        DiscogsClient(
            httpClient = httpClient,
            userAgentProvider = { userAgentPreferences.currentUserAgent() }
        )
    }

    val mediaStore: CdMediaStore by lazy {
        CdMediaStore(
            context = this,
            httpClient = httpClient,
            userAgentProvider = { userAgentPreferences.currentUserAgent() }
        )
    }

    val driveSyncClient: GoogleDriveSyncClient by lazy {
        GoogleDriveSyncClient(httpClient = httpClient)
    }

    val repository: CdRepository by lazy {
        CdRepository(
            cdDao = database.cdDao(),
            musicBrainzClient = musicBrainzClient,
            discogsClient = discogsClient,
            appPreferences = appPreferences,
            mediaStore = mediaStore,
            driveSyncClient = driveSyncClient,
            onLibraryMutated = { CdStoreWidgetProvider.requestUpdate(this) }
        )
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient(httpClient)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }

    private val draftJson = Json { ignoreUnknownKeys = true }

    private val pendingDraftFile: File
        get() = File(cacheDir, "pending_lookup_draft.json")

    @Volatile
    private var cachedPendingLookupDraft: CdLookupDetails? = null

    var pendingLookupDraft: CdLookupDetails?
        get() {
            cachedPendingLookupDraft?.let { return it }
            val file = pendingDraftFile
            if (!file.isFile) return null
            return try {
                draftJson.decodeFromString<CdLookupDetails>(file.readText(Charsets.UTF_8))
                    .also { cachedPendingLookupDraft = it }
            } catch (_: Exception) {
                file.delete()
                null
            }
        }
        set(value) {
            cachedPendingLookupDraft = value
            val file = pendingDraftFile
            try {
                if (value == null) {
                    file.delete()
                } else {
                    file.writeText(draftJson.encodeToString(value), Charsets.UTF_8)
                }
            } catch (_: Exception) {
            }
        }

    fun consumePendingLookupDraft(): CdLookupDetails? {
        val draft = pendingLookupDraft
        pendingLookupDraft = null
        return draft
    }
}
