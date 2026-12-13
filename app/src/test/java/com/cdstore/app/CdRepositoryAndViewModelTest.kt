// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import android.graphics.Bitmap
import android.net.Uri
import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.BackupCountsRow
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdDao
import com.cdstore.app.data.local.CdDedupKey
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PendingScanEntity
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.local.WidgetStatsRow
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.remote.ReleaseSearchCandidate
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.data.repository.MediaStoreGateway
import com.cdstore.app.data.repository.PreferencesGateway
import com.cdstore.app.ui.collection.CollectionViewModel
import com.cdstore.app.ui.collection.GroupMode
import com.cdstore.app.ui.search.CatalogSearchUiState
import com.cdstore.app.util.DateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

class CdRepositoryAndViewModelTest {

    private fun createTempMediaGateway(): FakeMediaStoreGateway {
        val dir = Files.createTempDirectory("cdstore_repo_test").toFile()
        dir.deleteOnExit()
        return FakeMediaStoreGateway(dir)
    }

    private fun buildRepo(
        dao: FakeCdDao = FakeCdDao(),
        media: FakeMediaStoreGateway = createTempMediaGateway(),
        onMutated: () -> Unit = {}
    ): CdRepository {
        val http = OkHttpClient()
        val prefs = object : PreferencesGateway {
            override fun getDiscogsToken(): String = ""
            override fun currentCurrency(): AppCurrency = AppCurrency.GBP
        }
        return CdRepository(
            cdDao = dao,
            musicBrainzClient = MusicBrainzClient(httpClient = http, minRequestIntervalMs = 0L),
            discogsClient = DiscogsClient(httpClient = http),
            appPreferences = prefs,
            mediaStore = media,
            driveSyncClient = GoogleDriveSyncClient(httpClient = http),
            onLibraryMutated = onMutated
        )
    }

    @Test
    fun `discogs multi-pressing import keeps distinct discogsReleaseIds and skips exact re-import`() = runTest {
        val dao = FakeCdDao()
        var mutations = 0
        val repo = buildRepo(dao = dao, onMutated = { mutations++ })

        val usPressing = CdEntity(
            title = "Kind of Blue",
            artist = "Miles Davis",
            discogsReleaseId = 1001L,
            releaseYear = 1984
        )
        val japanPressing = CdEntity(
            title = "Kind of Blue",
            artist = "Miles Davis",
            discogsReleaseId = 2002L,
            releaseYear = 2015
        )
        val firstImportJson = CollectionBackupManager.exportToJson(
            listOf(CdWithTracks(usPressing, emptyList()), CdWithTracks(japanPressing, emptyList()))
        )

        val first = repo.importJson(firstImportJson, skipDuplicates = true)
        assertEquals(2, first.importedCount)
        assertEquals(0, first.skippedDuplicatesCount)
        assertEquals(1, mutations)

        val second = repo.importJson(firstImportJson, skipDuplicates = true)
        assertEquals(0, second.importedCount)
        assertEquals(2, second.skippedDuplicatesCount)
    }

    @Test
    fun `backup v5 export and import restores play history and deduplicates portfolio snapshots`() = runTest {
        val dao1 = FakeCdDao()
        val repo1 = buildRepo(dao = dao1)
        val id = repo1.saveCd(
            cd = CdEntity(title = "Rumours", artist = "Fleetwood Mac", purchasePrice = 10.0, estimatedValue = 22.0),
            tracks = listOf(TrackEntity(discNumber = 1, trackNumber = 1, title = "Second Hand News"))
        )
        repo1.recordPlay(id, "Evening spin")
        repo1.recordPortfolioSnapshotIfChanged()

        val exportedJson = repo1.exportJson()

        val dao2 = FakeCdDao()
        val repo2 = buildRepo(dao = dao2)
        val imported = repo2.importJson(exportedJson, skipDuplicates = true)
        assertEquals(1, imported.importedCount)

        val restoredCds = dao2.getAllWithTracks()
        assertEquals(1, restoredCds.size)
        val restoredHistory = dao2.getAllPlayHistory()
        assertEquals(1, restoredHistory.size)
        assertEquals(restoredCds.first().cd.id, restoredHistory.first().cdId)
        assertEquals("Evening spin", restoredHistory.first().note)
        assertEquals(1, dao2.getAllPortfolioSnapshots().size)

        // Importing again should not duplicate snapshots
        repo2.importJson(exportedJson, skipDuplicates = true)
        assertEquals(1, dao2.getAllPortfolioSnapshots().size)
    }

    @Test
    fun `undoable delete preserves media until dismissed and restores cd, tracks, photos, and history on undo`() = runTest {
        val dao = FakeCdDao()
        val media = createTempMediaGateway()
        media.writeBytes(MediaCategory.COVER, "cover_a.jpg", byteArrayOf(1, 2, 3))
        media.writeBytes(MediaCategory.PHOTO, "photo_a.jpg", byteArrayOf(4, 5, 6))
        var mutations = 0
        val repo = buildRepo(dao = dao, media = media, onMutated = { mutations++ })

        val id = repo.saveCd(
            cd = CdEntity(title = "Abbey Road", artist = "The Beatles", localCoverFileName = "cover_a.jpg"),
            tracks = listOf(TrackEntity(discNumber = 1, trackNumber = 1, title = "Come Together")),
            photos = listOf(CdPhotoEntity(fileName = "photo_a.jpg", caption = "Back"))
        )
        repo.recordPlay(id, "Spin 1")

        val snap = repo.deleteCdForUndo(id)
        assertNotNull(snap)
        assertEquals(0, dao.getAllCdsOnly().size)
        // Media stays on disk while Undo is pending
        assertTrue(media.exists(MediaCategory.COVER, "cover_a.jpg"))
        assertTrue(media.exists(MediaCategory.PHOTO, "photo_a.jpg"))
        assertNotNull(repo.pendingUndoDelete.value)

        // Undo restores everything
        val restoredCount = repo.undoPendingDelete()
        assertEquals(1, restoredCount)
        assertNull(repo.pendingUndoDelete.value)
        assertEquals(1, dao.getAllCdsOnly().size)
        assertEquals(1, dao.getAllPlayHistory().size)

        // Now delete again and dismiss Undo -> orphan files get cleaned up
        val restoredId = dao.getAllCdsOnly().first().id
        repo.deleteCdForUndo(restoredId)
        repo.dismissPendingUndoDelete()
        assertFalse(media.exists(MediaCategory.COVER, "cover_a.jpg"))
        assertFalse(media.exists(MediaCategory.PHOTO, "photo_a.jpg"))
        assertTrue(mutations >= 4)
    }

    @Test
    fun `mergeDuplicateCds combines metadata, play counts, tags, photos, play history, and cleans orphan cover`() = runTest {
        val dao = FakeCdDao()
        val media = createTempMediaGateway()
        media.writeBytes(MediaCategory.COVER, "cover_keep.jpg", byteArrayOf(1, 1))
        media.writeBytes(MediaCategory.COVER, "cover_dup.jpg", byteArrayOf(2, 2))
        media.writeBytes(MediaCategory.PHOTO, "photo_1.jpg", byteArrayOf(3, 3))
        media.writeBytes(MediaCategory.PHOTO, "photo_2.jpg", byteArrayOf(4, 4))
        val repo = buildRepo(dao = dao, media = media)

        val primaryId = repo.saveCd(
            cd = CdEntity(
                title = "OK Computer",
                artist = "Radiohead",
                localCoverFileName = "cover_keep.jpg",
                condition = CdCondition.NEAR_MINT,
                tags = "UK Press",
                playCount = 3,
                rating = 4
            ),
            tracks = emptyList(),
            photos = listOf(CdPhotoEntity(fileName = "photo_1.jpg", caption = "Disc"))
        )
        val duplicateId = repo.saveCd(
            cd = CdEntity(
                title = "OK Computer",
                artist = "Radiohead",
                barcode = "724385522925",
                localCoverFileName = "cover_dup.jpg",
                sleeveCondition = CdCondition.VERY_GOOD_PLUS,
                packagingType = "Jewel Case",
                isRipped = true,
                ripFormat = "FLAC",
                purchasePrice = 11.50,
                tags = "UK Press, Favorite",
                notes = "Mint booklet",
                playCount = 5,
                rating = 5
            ),
            tracks = listOf(TrackEntity(discNumber = 1, trackNumber = 1, title = "Airbag")),
            photos = listOf(CdPhotoEntity(fileName = "photo_2.jpg", caption = "Back"))
        )
        repo.recordPlay(duplicateId, "Dup spin")

        val mergeResult = repo.mergeDuplicateCds(primaryId, listOf(duplicateId))
        assertEquals(primaryId, mergeResult.keptCdId)
        assertEquals(1, mergeResult.mergedCount)
        assertEquals(1, mergeResult.photosCombined)

        val remaining = dao.getAllWithTracks()
        assertEquals(1, remaining.size)
        val merged = remaining.first()
        assertEquals("724385522925", merged.cd.barcode)
        assertEquals(CdCondition.NEAR_MINT, merged.cd.condition)
        assertEquals(CdCondition.VERY_GOOD_PLUS, merged.cd.sleeveCondition)
        assertEquals("Jewel Case", merged.cd.packagingType)
        assertTrue(merged.cd.isRipped)
        assertEquals("FLAC", merged.cd.ripFormat)
        assertEquals(11.50, merged.cd.purchasePrice!!, 0.001)
        assertEquals(5, merged.cd.rating)
        assertEquals(9, merged.cd.playCount) // 3 + (5 + 1 recorded)
        assertEquals(listOf("UK Press", "Favorite"), merged.cd.parsedTags())
        assertEquals("Mint booklet", merged.cd.notes)
        assertEquals(1, merged.tracks.size)
        assertEquals(2, merged.photos.size)
        // Play history was reassigned to primaryId
        val history = dao.getAllPlayHistory()
        assertEquals(1, history.size)
        assertEquals(primaryId, history.first().cdId)
        // Unused duplicate cover was cleaned up, primary cover retained
        assertTrue(media.exists(MediaCategory.COVER, "cover_keep.jpg"))
        assertFalse(media.exists(MediaCategory.COVER, "cover_dup.jpg"))
    }

    @Test
    fun `fts prefix query builder sanitizes operators and finds matching track cd ids`() = runTest {
        assertEquals("don* t* stop* live*", CdRepository.buildFtsPrefixQuery("don't stop! (live)"))
        assertNull(CdRepository.buildFtsPrefixQuery("   ---   "))

        val dao = FakeCdDao()
        val repo = buildRepo(dao = dao)
        val id = repo.saveCd(
            cd = CdEntity(title = "A Night at the Opera", artist = "Queen"),
            tracks = listOf(TrackEntity(discNumber = 1, trackNumber = 11, title = "Bohemian Rhapsody"))
        )
        val hits = repo.findCdIdsMatchingTrackTitle("Bohemian")
        assertEquals(setOf(id), hits)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `collection viewmodel handles grouping, multi-select, bulk delete, and undo`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val dao = FakeCdDao()
            val repo = buildRepo(dao = dao)
            val id1 = repo.saveCd(CdEntity(title = "Kid A", artist = "Radiohead", releaseYear = 2000), emptyList())
            val id2 = repo.saveCd(CdEntity(title = "Dummy", artist = "Portishead", releaseYear = 1994), emptyList())

            val vm = CollectionViewModel(repo)
            val initial = vm.uiState.first { !it.isLoading && it.items.size == 2 }
            assertEquals(2, initial.ownedCount)

            vm.updateGroupMode(GroupMode.DECADE)
            val grouped = vm.uiState.first { it.groupedSections.size == 2 }
            assertEquals(listOf("1990s", "2000s"), grouped.groupedSections.map { it.title })

            vm.toggleSelection(id1)
            assertEquals(setOf(id1), vm.selectedIds.value)
            vm.bulkDeleteSelected()
            val afterDelete = vm.uiState.first { it.items.size == 1 }
            assertEquals(listOf(id2), afterDelete.items.map { it.cd.id })
            assertNotNull(vm.pendingUndoDelete.value)

            vm.undoDelete()
            val afterUndo = vm.uiState.first { it.items.size == 2 }
            assertEquals(2, afterUndo.ownedCount)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `deletePlayHistoryEntry decrements playCount and restores previous lastPlayed timestamp`() = runTest {
        val dao = FakeCdDao()
        val repo = buildRepo(dao = dao)
        val id = repo.saveCd(CdEntity(title = "In Rainbows", artist = "Radiohead"), emptyList())

        dao.recordPlayWithHistory(id, 1_700_000_000_000L, "First spin")
        dao.recordPlayWithHistory(id, 1_700_000_500_000L, "Accidental double tap")

        val entries = dao.getAllPlayHistory()
        assertEquals(2, entries.size)
        val newest = entries.first()
        repo.deletePlayHistoryEntry(newest.id, id)

        val cdAfter = dao.getByIdWithTracks(id)!!.cd
        assertEquals(1, cdAfter.playCount)
        assertEquals(1_700_000_000_000L, cdAfter.lastPlayedEpochMs)
        assertEquals(1, dao.getAllPlayHistory().size)
    }

    @Test
    fun `storage inspector detects orphans and cleaner preserves referenced and pending-undo files`() = runTest {
        val dao = FakeCdDao()
        val media = createTempMediaGateway()
        media.simulatedCacheBytes = 4096L
        media.writeBytes(MediaCategory.COVER, "cover_active.jpg", ByteArray(100))
        media.writeBytes(MediaCategory.COVER, "cover_orphan.jpg", ByteArray(250))
        media.writeBytes(MediaCategory.PHOTO, "photo_active.jpg", ByteArray(300))
        media.writeBytes(MediaCategory.PHOTO, "photo_orphan.jpg", ByteArray(450))

        val repo = buildRepo(dao = dao, media = media)
        repo.saveCd(
            cd = CdEntity(title = "Active", artist = "Band", localCoverFileName = "cover_active.jpg"),
            tracks = emptyList(),
            photos = listOf(CdPhotoEntity(fileName = "photo_active.jpg", caption = "Disc"))
        )

        val before = repo.inspectStorageUsage()
        assertEquals(1, before.coverCount)
        assertEquals(100L, before.coverBytes)
        assertEquals(1, before.photoCount)
        assertEquals(300L, before.photoBytes)
        assertEquals(2, before.orphanCount)
        assertEquals(700L, before.orphanBytes)
        assertEquals(4096L, before.cacheBytes)

        val cleaned = repo.cleanOrphanMediaAndCache()
        assertEquals(2, cleaned.deletedOrphansCount)
        assertEquals(700L + 4096L, cleaned.freedBytes)
        assertTrue(media.exists(MediaCategory.COVER, "cover_active.jpg"))
        assertTrue(media.exists(MediaCategory.PHOTO, "photo_active.jpg"))
        assertFalse(media.exists(MediaCategory.COVER, "cover_orphan.jpg"))
        assertFalse(media.exists(MediaCategory.PHOTO, "photo_orphan.jpg"))
    }

    @Test
    fun `two-way discogs push posts to collection endpoint and persists release id`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"id": 7, "username": "cd_collector"}"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"instance_id": 555}"""))

            val dao = FakeCdDao()
            val media = createTempMediaGateway()
            val http = OkHttpClient()
            val prefs = object : PreferencesGateway {
                override fun getDiscogsToken(): String = "secret-token"
                override fun currentCurrency(): AppCurrency = AppCurrency.GBP
            }
            val repo = CdRepository(
                cdDao = dao,
                musicBrainzClient = MusicBrainzClient(httpClient = http, minRequestIntervalMs = 0L),
                discogsClient = DiscogsClient(httpClient = http, baseUrl = server.url("/").toString()),
                appPreferences = prefs,
                mediaStore = media,
                driveSyncClient = GoogleDriveSyncClient(httpClient = http)
            )
            val id = repo.saveCd(
                cd = CdEntity(title = "Blue Train", artist = "John Coltrane", discogsReleaseId = 900123L),
                tracks = emptyList()
            )
            val cd = dao.getByIdWithTracks(id)!!.cd
            val result = repo.pushCdToDiscogsCollection(cd)
            assertTrue(result.isSuccess)
            assertEquals(900123L, result.getOrThrow())

            val identityReq = server.takeRequest()
            assertEquals("/oauth/identity", identityReq.path)
            val postReq = server.takeRequest()
            assertEquals("POST", postReq.method)
            assertEquals("/users/cd_collector/collection/folders/1/releases/900123", postReq.path)
            assertEquals("Discogs token=secret-token", postReq.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `date utils parses iso and fallback formats and catalog search filters by country and decade`() {
        assertEquals(LocalDate.of(2026, 12, 13), DateUtils.parseFlexibleLocalDate("2026-12-13"))
        assertEquals(LocalDate.of(2026, 12, 13), DateUtils.parseFlexibleLocalDate("13/12/2026"))
        val millis = DateUtils.utcMillisFromIsoDate("2026-05-01")!!
        assertEquals("2026-05-01", DateUtils.isoDateFromUtcMillis(millis))

        val c1 = ReleaseSearchCandidate("m1", null, "Album", "Artist", "1997", 1997, "GB", "EMI", null, null, "CD", 1, 12, null, 100, "")
        val c2 = ReleaseSearchCandidate("m2", null, "Album", "Artist", "2008", 2008, "JP", "EMI", null, null, "CD", 1, 12, null, 95, "")
        val ui = CatalogSearchUiState(results = listOf(c1, c2), selectedCountry = "JP", selectedDecade = 2000)
        assertEquals(listOf("GB", "JP"), ui.availableCountries)
        assertEquals(listOf(1990, 2000), ui.availableDecades)
        assertEquals(listOf("m2"), ui.filteredResults.map { it.mbid })
    }
}

internal class FakeMediaStoreGateway(rootDir: File) : FileMediaStorage(rootDir), MediaStoreGateway {
    var simulatedCacheBytes: Long = 0L

    override suspend fun importFromUri(uri: Uri, category: MediaCategory): String? = null
    override suspend fun downloadCoverArt(url: String): String? = null
    override suspend fun downloadImageAsPhoto(url: String): String? = null
    override suspend fun saveCroppedCoverBitmap(bitmap: Bitmap): String? = null
    override suspend fun deleteTempFile(file: File?) {
        file?.delete()
    }
    override fun createTempZipExportTarget(fileName: String): Pair<File, Uri> =
        throw UnsupportedOperationException("Not needed in JVM test")
    override fun createTempPdfExportTarget(fileName: String): Pair<File, Uri> =
        throw UnsupportedOperationException("Not needed in JVM test")
    override fun createTempCollageExportTarget(fileName: String): Pair<File, Uri> =
        throw UnsupportedOperationException("Not needed in JVM test")
    override fun cacheUsageBytes(): Long = simulatedCacheBytes
    override fun clearAppCaches(): Long {
        val freed = simulatedCacheBytes
        simulatedCacheBytes = 0L
        return freed
    }
}

internal class FakeCdDao : CdDao {
    private var nextCdId = 1L
    private var nextTrackId = 1L
    private var nextPhotoId = 1L
    private var nextHistoryId = 1L
    private var nextSnapshotId = 1L
    private var nextScanId = 1L

    private val cds = MutableStateFlow<List<CdEntity>>(emptyList())
    private val tracks = MutableStateFlow<List<TrackEntity>>(emptyList())
    private val photos = MutableStateFlow<List<CdPhotoEntity>>(emptyList())
    private val history = MutableStateFlow<List<PlayHistoryEntity>>(emptyList())
    private val snapshots = MutableStateFlow<List<PortfolioSnapshotEntity>>(emptyList())
    private val pendingScans = MutableStateFlow<List<PendingScanEntity>>(emptyList())

    private fun composeWithTracks(cd: CdEntity): CdWithTracks = CdWithTracks(
        cd = cd,
        tracks = tracks.value.filter { it.cdId == cd.id },
        photos = photos.value.filter { it.cdId == cd.id }
    )

    override fun observeAllWithTracks(): Flow<List<CdWithTracks>> =
        cds.map { list -> list.sortedByDescending { it.addedAtEpochMs }.map(::composeWithTracks) }

    override suspend fun getAllWithTracks(): List<CdWithTracks> =
        cds.value.sortedByDescending { it.addedAtEpochMs }.map(::composeWithTracks)

    override fun observeAllSummaries(): Flow<List<CdSummary>> =
        cds.map { list ->
            list.sortedByDescending { it.addedAtEpochMs }.map { cd ->
                CdSummary(cd = cd, trackCount = tracks.value.count { it.cdId == cd.id })
            }
        }

    override suspend fun getWidgetStats(): WidgetStatsRow {
        val owned = cds.value.filter { !it.isWishlist }
        return WidgetStatsRow(
            ownedCount = owned.size,
            totalDiscs = owned.sumOf { it.discCount.coerceAtLeast(1) },
            totalEstimatedValue = owned.mapNotNull { it.estimatedValue }.takeIf { it.isNotEmpty() }?.sum(),
            totalPurchasePrice = owned.mapNotNull { it.purchasePrice }.takeIf { it.isNotEmpty() }?.sum()
        )
    }

    override suspend fun getOwnedCdById(id: Long): CdEntity? =
        cds.value.firstOrNull { it.id == id && !it.isWishlist }

    override suspend fun getRandomOwnedCdExcluding(excludeId: Long): CdEntity? =
        cds.value.firstOrNull { !it.isWishlist && it.id != excludeId }

    override suspend fun getAnyRandomOwnedCd(): CdEntity? =
        cds.value.firstOrNull { !it.isWishlist }

    override fun observeAllCdsOnly(): Flow<List<CdEntity>> =
        cds.map { it.sortedByDescending { c -> c.addedAtEpochMs } }

    override suspend fun getAllCdsOnly(): List<CdEntity> =
        cds.value.sortedByDescending { it.addedAtEpochMs }

    override fun observeBackupCounts(): Flow<BackupCountsRow> =
        cds.map { list ->
            BackupCountsRow(
                cdCount = list.size,
                coversCount = list.count { !it.localCoverFileName.isNullOrBlank() || !it.coverArtUrl.isNullOrBlank() },
                photosCount = photos.value.size
            )
        }

    override suspend fun findCdIdsMatchingTrackTitle(lowerQuery: String): List<Long> =
        tracks.value.filter { it.title.lowercase().contains(lowerQuery) }.map { it.cdId }.distinct()

    override suspend fun findCdIdsMatchingTrackTitleFts(ftsQuery: String): List<Long> {
        val prefixes = ftsQuery.split(" ").map { it.removeSuffix("*").lowercase() }.filter { it.isNotEmpty() }
        return tracks.value.filter { t ->
            val words = t.title.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
            prefixes.all { p -> words.any { w -> w.startsWith(p) } }
        }.map { it.cdId }.distinct()
    }

    override suspend fun findOwnedMusicBrainzIds(mbids: List<String>): List<String> =
        cds.value.filter { !it.isWishlist && it.musicBrainzReleaseId in mbids }
            .mapNotNull { it.musicBrainzReleaseId }.distinct()

    override suspend fun getAllDedupKeys(): List<CdDedupKey> =
        cds.value.map {
            CdDedupKey(it.musicBrainzReleaseId, it.discogsReleaseId, it.normalizedBarcode, it.title, it.artist)
        }

    override suspend fun countByLocalCoverFileName(fileName: String): Int =
        cds.value.count { it.localCoverFileName == fileName }

    override suspend fun countPhotosByFileName(fileName: String): Int =
        photos.value.count { it.fileName == fileName }

    override fun observeByIdWithTracks(id: Long): Flow<CdWithTracks?> =
        cds.map { list -> list.firstOrNull { it.id == id }?.let(::composeWithTracks) }

    override suspend fun getByIdWithTracks(id: Long): CdWithTracks? =
        cds.value.firstOrNull { it.id == id }?.let(::composeWithTracks)

    override suspend fun findByNormalizedBarcode(normalizedBarcode: String): List<CdEntity> =
        cds.value.filter { it.normalizedBarcode == normalizedBarcode && normalizedBarcode.isNotEmpty() }

    override suspend fun findByMusicBrainzReleaseId(mbid: String): List<CdEntity> =
        cds.value.filter { it.musicBrainzReleaseId == mbid }

    override suspend fun findByTitleAndArtist(title: String, artist: String): List<CdEntity> =
        cds.value.filter {
            it.title.trim().equals(title.trim(), ignoreCase = true) &&
                it.artist.trim().equals(artist.trim(), ignoreCase = true)
        }

    override fun observeDistinctLocations(): Flow<List<String>> =
        cds.map { list -> list.map { it.location.trim() }.filter { it.isNotEmpty() }.distinct().sorted() }

    override fun observeDistinctGenres(): Flow<List<String>> =
        cds.map { list -> list.mapNotNull { it.genre?.trim() }.filter { it.isNotEmpty() }.distinct().sorted() }

    override fun observeDistinctStores(): Flow<List<String>> =
        cds.map { list -> list.map { it.purchaseStore.trim() }.filter { it.isNotEmpty() }.distinct().sorted() }

    override fun observeRawTags(): Flow<List<String>> =
        cds.map { list -> list.map { it.tags }.filter { it.isNotBlank() }.distinct() }

    override suspend fun insertCd(cd: CdEntity): Long {
        val assignedId = if (cd.id > 0L) cd.id else nextCdId++
        if (assignedId >= nextCdId) nextCdId = assignedId + 1
        val stored = cd.copy(id = assignedId)
        cds.value = cds.value.filterNot { it.id == assignedId } + stored
        return assignedId
    }

    override suspend fun updateCd(cd: CdEntity) {
        cds.value = cds.value.map { if (it.id == cd.id) cd else it }
    }

    override suspend fun insertTracks(tracks: List<TrackEntity>) {
        val added = tracks.map { it.copy(id = if (it.id > 0L) it.id else nextTrackId++) }
        this.tracks.value = this.tracks.value + added
    }

    override suspend fun deleteTracksForCd(cdId: Long) {
        tracks.value = tracks.value.filterNot { it.cdId == cdId }
    }

    override suspend fun insertPhotos(photos: List<CdPhotoEntity>) {
        val added = photos.map { it.copy(id = if (it.id > 0L) it.id else nextPhotoId++) }
        this.photos.value = this.photos.value + added
    }

    override suspend fun deletePhotosForCd(cdId: Long) {
        photos.value = photos.value.filterNot { it.cdId == cdId }
    }

    override suspend fun deleteCdById(id: Long) {
        deleteCdsByIds(listOf(id))
    }

    override suspend fun updateRating(id: Long, rating: Int, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(rating = rating, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun updateCondition(id: Long, condition: CdCondition, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(condition = condition, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun updateSleeveCondition(id: Long, sleeveCondition: CdCondition, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(sleeveCondition = sleeveCondition, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun updateRipStatus(id: Long, isRipped: Boolean, ripFormat: String, rippedDate: String?, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) it.copy(isRipped = isRipped, ripFormat = ripFormat, rippedDate = rippedDate, updatedAtEpochMs = updatedAt) else it
        }
    }

    override suspend fun bulkUpdateLocation(ids: List<Long>, location: String, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id in ids) it.copy(location = location, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun bulkUpdateCondition(ids: List<Long>, condition: CdCondition, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id in ids) it.copy(condition = condition, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun bulkUpdateRipStatus(ids: List<Long>, isRipped: Boolean, ripFormat: String, rippedDate: String?, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id in ids) it.copy(isRipped = isRipped, ripFormat = ripFormat, rippedDate = rippedDate, updatedAtEpochMs = updatedAt) else it
        }
    }

    override suspend fun getCdsByIds(ids: List<Long>): List<CdEntity> =
        cds.value.filter { it.id in ids }

    override suspend fun getAllWithTracksByIds(ids: List<Long>): List<CdWithTracks> =
        cds.value.filter { it.id in ids }.map(::composeWithTracks)

    override suspend fun deleteCdsByIds(ids: List<Long>) {
        val idSet = ids.toSet()
        cds.value = cds.value.filterNot { it.id in idSet }
        tracks.value = tracks.value.filterNot { it.cdId in idSet }
        photos.value = photos.value.filterNot { it.cdId in idSet }
        history.value = history.value.filterNot { it.cdId in idSet }
    }

    override suspend fun getLoanedOutCds(): List<CdEntity> =
        cds.value.filter { !it.isWishlist && it.loanedTo.isNotBlank() }

    override suspend fun insertPlayHistory(entry: PlayHistoryEntity): Long {
        val id = nextHistoryId++
        history.value = history.value + entry.copy(id = id)
        return id
    }

    override suspend fun insertPlayHistoryBatch(entries: List<PlayHistoryEntity>) {
        val added = entries.map { it.copy(id = nextHistoryId++) }
        history.value = history.value + added
    }

    override fun observePlayHistoryForCd(cdId: Long): Flow<List<PlayHistoryEntity>> =
        history.map { list -> list.filter { it.cdId == cdId }.sortedByDescending { it.playedAtEpochMs } }

    override fun observeRecentPlayHistory(): Flow<List<PlayHistoryEntity>> =
        history.map { it.sortedByDescending { h -> h.playedAtEpochMs } }

    override suspend fun getAllPlayHistory(): List<PlayHistoryEntity> =
        history.value.sortedByDescending { it.playedAtEpochMs }

    override suspend fun getPlayHistoryForCds(cdIds: List<Long>): List<PlayHistoryEntity> =
        history.value.filter { it.cdId in cdIds }.sortedBy { it.playedAtEpochMs }

    override suspend fun reassignPlayHistory(fromCdIds: List<Long>, toCdId: Long) {
        val idSet = fromCdIds.toSet()
        history.value = history.value.map { if (it.cdId in idSet) it.copy(cdId = toCdId) else it }
    }

    override suspend fun deletePlayHistoryById(entryId: Long) {
        history.value = history.value.filterNot { it.id == entryId }
    }

    override suspend fun getLatestPlayedAtForCd(cdId: Long): Long? =
        history.value.filter { it.cdId == cdId }.maxOfOrNull { it.playedAtEpochMs }

    override suspend fun decrementPlayCount(id: Long, lastPlayed: Long?, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) {
                it.copy(
                    playCount = (it.playCount - 1).coerceAtLeast(0),
                    lastPlayedEpochMs = lastPlayed,
                    updatedAtEpochMs = updatedAt
                )
            } else {
                it
            }
        }
    }

    override suspend fun getAllReferencedCoverFileNames(): List<String> =
        cds.value.mapNotNull { it.localCoverFileName?.takeIf(String::isNotBlank) }

    override suspend fun getAllReferencedPhotoFileNames(): List<String> =
        photos.value.mapNotNull { it.fileName.takeIf(String::isNotBlank) }

    override suspend fun updateDiscogsReleaseId(id: Long, discogsReleaseId: Long, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) it.copy(discogsReleaseId = discogsReleaseId, updatedAtEpochMs = updatedAt) else it
        }
    }

    override suspend fun insertPortfolioSnapshot(snapshot: PortfolioSnapshotEntity): Long {
        val id = nextSnapshotId++
        snapshots.value = snapshots.value + snapshot.copy(id = id)
        return id
    }

    override suspend fun insertPortfolioSnapshots(snapshots: List<PortfolioSnapshotEntity>) {
        val added = snapshots.map { it.copy(id = nextSnapshotId++) }
        this.snapshots.value = this.snapshots.value + added
    }

    override fun observePortfolioSnapshots(): Flow<List<PortfolioSnapshotEntity>> =
        snapshots.map { it.sortedBy { s -> s.recordedAtEpochMs } }

    override suspend fun getAllPortfolioSnapshots(): List<PortfolioSnapshotEntity> =
        snapshots.value.sortedBy { it.recordedAtEpochMs }

    override suspend fun getLatestPortfolioSnapshot(): PortfolioSnapshotEntity? =
        snapshots.value.maxByOrNull { it.recordedAtEpochMs }

    override suspend fun insertPendingScan(scan: PendingScanEntity): Long {
        val id = nextScanId++
        pendingScans.value = pendingScans.value + scan.copy(id = id)
        return id
    }

    override fun observePendingScans(): Flow<List<PendingScanEntity>> = pendingScans

    override suspend fun getAllPendingScans(): List<PendingScanEntity> = pendingScans.value

    override suspend fun findPendingScanByBarcode(normalizedBarcode: String): PendingScanEntity? =
        pendingScans.value.firstOrNull { it.normalizedBarcode == normalizedBarcode }

    override suspend fun updatePendingScanStatus(id: Long, status: String, lastError: String?) {
        pendingScans.value = pendingScans.value.map {
            if (it.id == id) it.copy(status = status, lastError = lastError) else it
        }
    }

    override suspend fun deletePendingScanById(id: Long) {
        pendingScans.value = pendingScans.value.filterNot { it.id == id }
    }

    override suspend fun clearAllPendingScans() {
        pendingScans.value = emptyList()
    }

    override suspend fun updateEnrichedMetadata(
        id: Long,
        genre: String?,
        label: String?,
        catalogNumber: String?,
        releaseYear: Int?,
        releaseDate: String?,
        country: String?,
        coverArtUrl: String?,
        mbid: String?,
        updatedAt: Long
    ) {
        cds.value = cds.value.map {
            if (it.id == id) {
                it.copy(
                    genre = genre ?: it.genre,
                    label = label ?: it.label,
                    catalogNumber = catalogNumber ?: it.catalogNumber,
                    releaseYear = releaseYear ?: it.releaseYear,
                    releaseDate = releaseDate ?: it.releaseDate,
                    country = country ?: it.country,
                    coverArtUrl = coverArtUrl ?: it.coverArtUrl,
                    musicBrainzReleaseId = mbid ?: it.musicBrainzReleaseId,
                    updatedAtEpochMs = updatedAt
                )
            } else {
                it
            }
        }
    }

    override suspend fun getCdIdsWithTracks(): List<Long> =
        tracks.value.map { it.cdId }.distinct()

    override suspend fun countTracksForCd(cdId: Long): Int = tracks.value.count { it.cdId == cdId }

    override suspend fun getPhotoFileNamesForCds(cdIds: List<Long>): List<String> =
        photos.value.filter { it.cdId in cdIds }.map { it.fileName }

    override suspend fun getPhotosForCd(cdId: Long): List<CdPhotoEntity> =
        photos.value.filter { it.cdId == cdId }

    override suspend fun updatePurchasePrice(id: Long, purchasePrice: Double?, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(purchasePrice = purchasePrice, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun updatePurchaseDetails(id: Long, purchaseDate: String?, purchaseStore: String, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) it.copy(purchaseDate = purchaseDate, purchaseStore = purchaseStore, updatedAtEpochMs = updatedAt) else it
        }
    }

    override suspend fun updateEstimatedValue(id: Long, estimatedValue: Double?, discogsReleaseId: Long?, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) {
                it.copy(
                    estimatedValue = estimatedValue,
                    discogsReleaseId = discogsReleaseId ?: it.discogsReleaseId,
                    updatedAtEpochMs = updatedAt
                )
            } else {
                it
            }
        }
    }

    override suspend fun updateTags(id: Long, tags: String, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(tags = tags, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun updateLoan(id: Long, loanedTo: String, loanedDate: String?, updatedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) it.copy(loanedTo = loanedTo, loanedDate = loanedDate, updatedAtEpochMs = updatedAt) else it
        }
    }

    override suspend fun recordPlay(id: Long, playedAt: Long) {
        cds.value = cds.value.map {
            if (it.id == id) it.copy(playCount = it.playCount + 1, lastPlayedEpochMs = playedAt, updatedAtEpochMs = playedAt) else it
        }
    }

    override suspend fun moveWishlistToCollection(
        id: Long,
        condition: CdCondition,
        purchasePrice: Double?,
        purchaseDate: String?,
        location: String,
        updatedAt: Long
    ) {
        cds.value = cds.value.map {
            if (it.id == id) {
                it.copy(
                    isWishlist = false,
                    condition = condition,
                    purchasePrice = purchasePrice,
                    purchaseDate = purchaseDate,
                    location = location,
                    updatedAtEpochMs = updatedAt
                )
            } else {
                it
            }
        }
    }

    override suspend fun updateLocation(id: Long, location: String, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(location = location, updatedAtEpochMs = updatedAt) else it }
    }

    override suspend fun renameLocation(oldLocation: String, newLocation: String, updatedAt: Long): Int {
        var count = 0
        cds.value = cds.value.map {
            if (it.location.trim().equals(oldLocation.trim(), ignoreCase = true)) {
                count++
                it.copy(location = newLocation, updatedAtEpochMs = updatedAt)
            } else {
                it
            }
        }
        return count
    }

    override suspend fun bulkUpdateWishlist(ids: List<Long>, isWishlist: Boolean, updatedAt: Long) {
        val idSet = ids.toSet()
        cds.value = cds.value.map {
            if (it.id in idSet) it.copy(isWishlist = isWishlist, updatedAtEpochMs = updatedAt) else it
        }
    }

    override suspend fun updateLocalCoverFileName(id: Long, fileName: String?, updatedAt: Long) {
        cds.value = cds.value.map { if (it.id == id) it.copy(localCoverFileName = fileName, updatedAtEpochMs = updatedAt) else it }
    }
}
