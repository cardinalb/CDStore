// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.backup.ZipBackupManager
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdDao
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdSummary
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.MergedCdUpdate
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.media.MediaCategory
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.data.repository.PreferencesGateway
import com.cdstore.app.ui.collection.CollectionFilterEngine
import com.cdstore.app.ui.collection.CollectionFilterState
import com.cdstore.app.ui.collection.CollectionViewModel
import com.cdstore.app.ui.collection.GroupMode
import com.cdstore.app.ui.collection.SortOption
import com.cdstore.app.ui.scanner.computeSpineSensorCropRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class PerformanceOptimizationsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `FileMediaStorage resolveDisplayFile matches resolveFile and moveFileInto relocates atomically`() {
        val root = tempFolder.newFolder("media_perf")
        val storage = FileMediaStorage(root)

        assertEquals(
            storage.resolveFile(MediaCategory.COVER, "cover_123.jpg").path,
            storage.resolveDisplayFile(MediaCategory.COVER, "cover_123.jpg").path
        )
        assertEquals(
            "passwd",
            storage.resolveDisplayFile(MediaCategory.COVER, "../../etc/passwd").name
        )

        val payload = ByteArray(4096) { (it % 251).toByte() }
        val staged = File(storage.stagingBaseDir(), "staged_cover.jpg").apply { writeBytes(payload) }
        val savedName = storage.moveFileInto(MediaCategory.COVER, "cover_atomic.jpg", staged)
        assertEquals("cover_atomic.jpg", savedName)
        assertFalse("Staged file should have been moved atomically", staged.exists())
        assertArrayEquals(payload, storage.readBytes(MediaCategory.COVER, savedName))
    }

    @Test
    fun `CollectionFilterEngine sortKeyIgnoringArticles and Schwartzian sorts handle edge cases`() {
        assertEquals("Beatles", CollectionFilterEngine.sortKeyIgnoringArticles("The Beatles"))
        assertEquals("Who", CollectionFilterEngine.sortKeyIgnoringArticles("  THE\t  Who  "))
        assertEquals("Tribe Called Quest", CollectionFilterEngine.sortKeyIgnoringArticles("A Tribe Called Quest"))
        assertEquals("Awesome Wave", CollectionFilterEngine.sortKeyIgnoringArticles("An Awesome Wave"))
        assertEquals("The", CollectionFilterEngine.sortKeyIgnoringArticles("The"))
        assertEquals("A", CollectionFilterEngine.sortKeyIgnoringArticles("A"))
        assertEquals("An", CollectionFilterEngine.sortKeyIgnoringArticles("An"))
        assertEquals("Theatre of Tragedy", CollectionFilterEngine.sortKeyIgnoringArticles("Theatre of Tragedy"))
        assertEquals("And Justice for All", CollectionFilterEngine.sortKeyIgnoringArticles("And Justice for All"))

        val summaries = listOf(
            CdSummary(CdEntity(id = 1, title = "The Bends", artist = "Radiohead", releaseYear = 1995, purchasePrice = 10.0), 12),
            CdSummary(CdEntity(id = 2, title = "Abbey Road", artist = "The Beatles", releaseYear = 1969, purchasePrice = 15.0), 17),
            CdSummary(CdEntity(id = 3, title = "A Moon Shaped Pool", artist = "Radiohead", releaseYear = 2016, purchasePrice = null), 11),
            CdSummary(CdEntity(id = 4, title = "An Awesome Wave", artist = "alt-J", releaseYear = 2012, purchasePrice = 8.0), 14)
        )

        val byArtist = CollectionFilterEngine.applySummaries(
            summaries,
            CollectionFilterState(sortOption = SortOption.ARTIST_ASC)
        )
        assertEquals(listOf(4L, 2L, 1L, 3L), byArtist.map { it.cd.id })

        val byTitle = CollectionFilterEngine.applySummaries(
            summaries,
            CollectionFilterState(sortOption = SortOption.TITLE_ASC)
        )
        assertEquals(listOf(2L, 4L, 1L, 3L), byTitle.map { it.cd.id })

        val byPriceAsc = CollectionFilterEngine.applySummaries(
            summaries,
            CollectionFilterState(sortOption = SortOption.PRICE_ASC)
        )
        assertEquals(listOf(4L, 1L, 2L, 3L), byPriceAsc.map { it.cd.id })
    }

    @Test
    fun `CollectionViewModel does not re-run FTS4 track search when non-query filters change`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val baseDao = FakeCdDao()
            val ftsCalls = AtomicInteger(0)
            val dao = object : CdDao by baseDao {
                override suspend fun findCdIdsMatchingTrackTitleFts(ftsQuery: String): List<Long> {
                    ftsCalls.incrementAndGet()
                    return baseDao.findCdIdsMatchingTrackTitleFts(ftsQuery)
                }

                override suspend fun findCdIdsMatchingTrackTitle(lowerQuery: String): List<Long> {
                    ftsCalls.incrementAndGet()
                    return baseDao.findCdIdsMatchingTrackTitle(lowerQuery)
                }
            }
            val repo = createTestRepo(dao)
            repo.saveCd(
                cd = CdEntity(title = "A Night at the Opera", artist = "Queen", releaseYear = 1975, rating = 5),
                tracks = listOf(TrackEntity(cdId = 0L, trackNumber = 11, title = "Bohemian Rhapsody"))
            )

            val vm = CollectionViewModel(repo)
            val collector = launch { vm.uiState.collect { } }
            try {
                withContext(Dispatchers.Default) {
                    withTimeout(3_000L) {
                        vm.uiState.first { !it.isLoading && it.items.size == 1 }
                    }
                }

                vm.updateQuery("bohemian")
                withContext(Dispatchers.Default) {
                    withTimeout(3_000L) {
                        vm.uiState.first { it.filter.query == "bohemian" && it.items.size == 1 }
                    }
                }
                val callsAfterSearch = ftsCalls.get()
                assertEquals("Expected exactly one FTS4 lookup for the search query", 1, callsAfterSearch)

                // Mutate several non-query filters; FTS4 must NOT be queried again.
                vm.updateSort(SortOption.ARTIST_ASC)
                vm.updateGroupMode(GroupMode.ARTIST)
                vm.updateMinRating(4)
                vm.updateUnrippedOnly(true)
                withContext(Dispatchers.Default) {
                    withTimeout(3_000L) {
                        vm.uiState.first {
                            it.filter.sortOption == SortOption.ARTIST_ASC &&
                                it.filter.groupMode == GroupMode.ARTIST &&
                                it.filter.minRating == 4 &&
                                it.filter.unrippedOnly
                        }
                    }
                    delay(200L)
                }

                assertEquals(
                    "Toggling non-query filters must not re-query SQLite FTS4",
                    callsAfterSearch,
                    ftsCalls.get()
                )
            } finally {
                collector.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `MERGE_EXISTING batches updates into one transaction and skips unchanged track or photo rewrites`() = runTest {
        val baseDao = FakeCdDao()
        val batchTxCalls = AtomicInteger(0)
        val trackDeletes = AtomicInteger(0)
        val photoDeletes = AtomicInteger(0)
        val recordedUpdateFlags = mutableListOf<Pair<Boolean, Boolean>>()

        val dao = object : CdDao by baseDao {
            override suspend fun applyMergedUpdatesTransaction(
                updates: List<MergedCdUpdate>,
                newPlayHistory: List<PlayHistoryEntity>
            ) {
                batchTxCalls.incrementAndGet()
                updates.forEach { recordedUpdateFlags += it.updateTracks to it.updatePhotos }
                for (update in updates) {
                    if (update.updateTracks) trackDeletes.incrementAndGet()
                    if (update.updatePhotos) photoDeletes.incrementAndGet()
                    baseDao.updateCdWithTracksAndPhotos(
                        cd = update.cd,
                        tracks = update.tracks,
                        photos = update.photos,
                        updateTracks = update.updateTracks,
                        updatePhotos = update.updatePhotos
                    )
                }
                if (newPlayHistory.isNotEmpty()) {
                    baseDao.insertPlayHistoryBatch(newPlayHistory)
                }
            }
        }

        val repo = createTestRepo(dao)
        repo.saveCd(
            cd = CdEntity(title = "OK Computer", artist = "Radiohead", musicBrainzReleaseId = "mbid-1"),
            tracks = listOf(TrackEntity(cdId = 0L, trackNumber = 1, title = "Airbag")),
            photos = listOf(CdPhotoEntity(cdId = 0L, fileName = "p1.jpg"))
        )
        repo.saveCd(
            cd = CdEntity(title = "Kid A", artist = "Radiohead", musicBrainzReleaseId = "mbid-2"),
            tracks = emptyList()
        )
        // Reset counters after initial saveCd setup
        trackDeletes.set(0)
        photoDeletes.set(0)

        val incomingJson = CollectionBackupManager.exportToJson(
            items = listOf(
                // CD 1: only estimatedValue changed; tracks & photos unchanged -> must NOT rewrite tracks/photos.
                CdWithTracks(
                    cd = CdEntity(title = "OK Computer", artist = "Radiohead", musicBrainzReleaseId = "mbid-1", estimatedValue = 18.50),
                    tracks = listOf(TrackEntity(cdId = 0L, trackNumber = 1, title = "Airbag")),
                    photos = emptyList()
                ),
                // CD 2: tracks backfilled (previously empty) -> must update tracks only.
                CdWithTracks(
                    cd = CdEntity(title = "Kid A", artist = "Radiohead", musicBrainzReleaseId = "mbid-2"),
                    tracks = listOf(TrackEntity(cdId = 0L, trackNumber = 1, title = "Everything in Its Right Place")),
                    photos = emptyList()
                )
            )
        )

        val result = repo.importJson(incomingJson, RestoreMode.MERGE_EXISTING)
        assertEquals(2, result.updatedCount)
        assertEquals("Expected all merged updates in a single transaction", 1, batchTxCalls.get())
        assertEquals(listOf(false to false, true to false), recordedUpdateFlags)
        assertEquals("Only CD 2 (which gained tracks) should rewrite tracks", 1, trackDeletes.get())
        assertEquals("No CD had photo changes, so photos should not be rewritten", 0, photoDeletes.get())
    }

    @Test
    fun `ZipBackupManager streaming write and atomic-move restore round-trip media cleanly`() {
        val srcRoot = tempFolder.newFolder("zip_src")
        val dstRoot = tempFolder.newFolder("zip_dst")
        val srcStorage = FileMediaStorage(srcRoot)
        val dstStorage = FileMediaStorage(dstRoot)

        val coverBytes = ByteArray(20_000) { (it * 7 % 256).toByte() }
        val photoBytes = ByteArray(15_000) { (it * 13 % 256).toByte() }
        val coverName = srcStorage.writeBytes(MediaCategory.COVER, "cover_stream.jpg", coverBytes)
        val photoName = srcStorage.writeBytes(MediaCategory.PHOTO, "photo_stream.jpg", photoBytes)

        val items = listOf(
            CdWithTracks(
                cd = CdEntity(id = 1, title = "Discovery", artist = "Daft Punk", localCoverFileName = coverName),
                tracks = listOf(TrackEntity(cdId = 1, trackNumber = 1, title = "One More Time")),
                photos = listOf(CdPhotoEntity(cdId = 1, fileName = photoName, caption = "Booklet"))
            )
        )

        val zipBuffer = ByteArrayOutputStream()
        val exportSummary = ZipBackupManager.writeZipBackup(items, srcStorage, zipBuffer)
        assertEquals(1, exportSummary.coversBundledCount)
        assertEquals(1, exportSummary.photosBundledCount)

        val readResult = ZipBackupManager.readZipBackup(ByteArrayInputStream(zipBuffer.toByteArray()), dstStorage)
        assertEquals(2, readResult.restoredImagesCount)
        assertArrayEquals(coverBytes, dstStorage.readBytes(MediaCategory.COVER, coverName))
        assertArrayEquals(photoBytes, dstStorage.readBytes(MediaCategory.PHOTO, photoName))
        val leftoverStages = dstRoot.listFiles()?.filter { it.name.startsWith(".cdstore_zip_stage_") }.orEmpty()
        assertTrue("Temporary ZIP staging directories should be cleaned up", leftoverStages.isEmpty())
    }

    @Test
    fun `computeSpineSensorCropRect maps all four rotations to even-aligned sub-rectangles`() {
        val sensorW = 1280
        val sensorH = 720
        val fullArea = sensorW * sensorH

        for (rotation in listOf(0, 90, 180, 270)) {
            val crop = computeSpineSensorCropRect(sensorW, sensorH, rotation)
            assertNotNull("Expected valid crop rect for rotation $rotation", crop)
            crop!!
            assertEquals("left must be even for rotation $rotation", 0, crop.left % 2)
            assertEquals("top must be even for rotation $rotation", 0, crop.top % 2)
            assertEquals("width must be even for rotation $rotation", 0, crop.width % 2)
            assertEquals("height must be even for rotation $rotation", 0, crop.height % 2)
            assertTrue(crop.left >= 0 && crop.left + crop.width <= sensorW)
            assertTrue(crop.top >= 0 && crop.top + crop.height <= sensorH)
            val areaRatio = (crop.width * crop.height).toDouble() / fullArea.toDouble()
            assertTrue("Expected cropped ROI to be ~36% of full frame, got $areaRatio", areaRatio in 0.30..0.42)
        }

        // Portrait phone (90 deg CW): upright Y band 0.24..0.64 maps along sensor X (1280 wide).
        val portrait = computeSpineSensorCropRect(1280, 720, 90)!!
        assertTrue(portrait.left in 300..312)
        assertTrue(portrait.width in 508..516)
        assertTrue(portrait.top in 32..40)
        assertTrue(portrait.height in 644..652)
    }

    private fun createTestRepo(dao: CdDao): CdRepository {
        val http = OkHttpClient()
        return CdRepository(
            cdDao = dao,
            musicBrainzClient = MusicBrainzClient(httpClient = http, minRequestIntervalMs = 0L),
            discogsClient = DiscogsClient(httpClient = http),
            appPreferences = object : PreferencesGateway {
                override fun getDiscogsToken(): String = ""
                override fun currentCurrency(): AppCurrency = AppCurrency.GBP
            },
            mediaStore = FakeMediaStoreGateway(tempFolder.newFolder()),
            driveSyncClient = GoogleDriveSyncClient(httpClient = http)
        )
    }
}
