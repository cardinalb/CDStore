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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File

/**
 * Application composition root and manual dependency-injection container for CDStore.
 *
 * All core services (database, HTTP clients, media storage, repository) are initialized lazily
 * to keep cold start fast. Also implements Coil's [ImageLoaderFactory] for shared cover-art
 * caching and provides a process-death-resilient handoff slot ([pendingLookupDraft]) for
 * transferring rich catalog lookup payloads between screens.
 */
class CdStoreApplication : Application(), ImageLoaderFactory {

    /** Persists the user's custom MusicBrainz/Discogs contact User-Agent string. */
    val userAgentPreferences: UserAgentPreferences by lazy {
        UserAgentPreferences(this)
    }

    /** Persists UI appearance, currency, sort/filter, and backup preferences. */
    val appPreferences: AppPreferences by lazy {
        AppPreferences(this)
    }

    // Shared connection pool & dispatcher WITHOUT an HTTP disk cache: authenticated Google Drive
    // and Discogs responses must never be cached to disk, and Coil manages its own image cache.
    // The host filter ensures the contact User-Agent is only sent to allow-listed catalog domains.
    val httpClient: OkHttpClient by lazy {
        MusicBrainzClient.defaultOkHttpClient(
            userAgentProvider = { userAgentPreferences.currentUserAgent() },
            userAgentHostFilter = UrlSafety::isAllowedUserAgentHost
        )
    }

    // Child client sharing httpClient's connection pool and dispatcher, adding a 5 MB disk cache
    // strictly for public, unauthenticated MusicBrainz GET requests.
    private val musicBrainzHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .cache(Cache(File(cacheDir, "mb_http_cache"), 5L * 1024L * 1024L))
            .build()
    }

    /** Singleton Room database storing the CD catalog, tracks, and FTS4 search index. */
    val database: CdDatabase by lazy { CdDatabase.getInstance(this) }

    /** Public MusicBrainz + Cover Art Archive lookup client (uses the disk-cached child client). */
    val musicBrainzClient: MusicBrainzClient by lazy {
        MusicBrainzClient(
            httpClient = musicBrainzHttpClient,
            userAgentProvider = { userAgentPreferences.currentUserAgent() }
        )
    }

    /** Discogs API client sharing the uncached [httpClient] connection pool. */
    val discogsClient: DiscogsClient by lazy {
        DiscogsClient(
            httpClient = httpClient,
            userAgentProvider = { userAgentPreferences.currentUserAgent() }
        )
    }

    /** Manages local cover-art and attachment files under app-private storage. */
    val mediaStore: CdMediaStore by lazy {
        CdMediaStore(
            context = this,
            httpClient = httpClient,
            userAgentProvider = { userAgentPreferences.currentUserAgent() }
        )
    }

    /** Handles authenticated backup/restore sync with Google Drive appDataFolder. */
    val driveSyncClient: GoogleDriveSyncClient by lazy {
        GoogleDriveSyncClient(httpClient = httpClient)
    }

    /**
     * Single source of truth for CD library operations.
     * Triggers an App Widget refresh whenever library data changes.
     */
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

    /**
     * Configures the app-wide Coil [ImageLoader] sharing [httpClient]'s connection pool.
     *
     * Allocates up to 25% of available heap for the in-memory cache and 64 MB on disk.
     * `respectCacheHeaders(false)` is set because cover-art URLs are effectively immutable and
     * upstream artwork hosts often omit or send short `Cache-Control` headers.
     */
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

    // --- Lookup Draft Handoff ---

    // Single-threaded IO dispatcher keeps best-effort cache writes/deletes strictly ordered (FIFO)
    // without blocking the Main thread during navigation transitions.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val draftIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val draftJson = Json { ignoreUnknownKeys = true }

    private val pendingDraftFile: File
        get() = File(cacheDir, "pending_lookup_draft.json")

    // Fast in-memory cache; backed by pendingDraftFile so the draft survives process death.
    @Volatile
    private var cachedPendingLookupDraft: CdLookupDetails? = null

    /**
     * Temporary handoff slot for passing a rich [CdLookupDetails] payload (including full
     * tracklists and metadata) from Scan/Search screens to Add/Edit without exceeding
     * Navigation argument or Binder transaction limits.
     *
     * Persisted as JSON in [cacheDir] so a background process kill during navigation does not
     * drop the draft. Corrupt or unreadable cache files are deleted and treated as absent.
     */
    var pendingLookupDraft: CdLookupDetails?
        get() {
            cachedPendingLookupDraft?.let { return it }
            val file = pendingDraftFile
            if (!file.isFile) return null
            return try {
                draftJson.decodeFromString<CdLookupDetails>(file.readText(Charsets.UTF_8))
                    .also { cachedPendingLookupDraft = it }
            } catch (_: Exception) {
                // Self-heal by removing corrupt or schema-incompatible draft files.
                file.delete()
                null
            }
        }
        set(value) {
            cachedPendingLookupDraft = value
            val file = pendingDraftFile
            // Persist/delete off the Main thread; cachedPendingLookupDraft serves the live process immediately.
            draftIoScope.launch {
                try {
                    if (value == null) {
                        file.delete()
                    } else {
                        file.writeText(draftJson.encodeToString(value), Charsets.UTF_8)
                    }
                } catch (_: Exception) {
                    // Best-effort disk persistence; in-memory cache remains valid for the live process.
                }
            }
        }

    /**
     * Reads and clears [pendingLookupDraft] in a single step so the Add/Edit screen applies
     * each lookup result at most once.
     */
    fun consumePendingLookupDraft(): CdLookupDetails? {
        val draft = pendingLookupDraft
        pendingLookupDraft = null
        return draft
    }
}
