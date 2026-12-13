// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.backup.ZipBackupManager
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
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
import com.cdstore.app.data.repository.MediaStoreGateway
import com.cdstore.app.data.repository.PreferencesGateway
import com.cdstore.app.ui.collection.CollectionFilterEngine
import com.cdstore.app.ui.collection.CollectionFilterState
import com.cdstore.app.ui.collection.CollectionViewModel
import com.cdstore.app.ui.collection.GroupMode
import com.cdstore.app.ui.collection.SortOption
import com.cdstore.app.ui.health.LibraryHealthEngine
import com.cdstore.app.ui.scanner.computeSpineSensorCropRect
import com.cdstore.app.ui.stats.CollectionStats
import com.cdstore.app.ui.stats.CollectionStatsEngine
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
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Collections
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

    @Test
    fun `LibraryHealthEngine single-pass normalizeForDup groups punctuation and spacing variants`() {
        val summaries = listOf(
            CdSummary(CdEntity(id = 1, title = "OK Computer (Remastered)!", artist = "Radiohead"), trackCount = 12),
            CdSummary(CdEntity(id = 2, title = "  ok   computer remastered ", artist = "RADIOHEAD"), trackCount = 12),
            CdSummary(CdEntity(id = 3, title = "Kid A", artist = "Radiohead"), trackCount = 10),
            CdSummary(CdEntity(id = 4, title = "21st Century Breakdown", artist = "Green Day"), trackCount = 18),
            CdSummary(CdEntity(id = 5, title = "21st-Century   Breakdown!!", artist = "green  day"), trackCount = 18)
        )

        val report = LibraryHealthEngine.analyze(summaries)
        assertEquals(2, report.duplicateGroups.size)
        val groupedIds = report.duplicateGroups.map { group -> group.copies.map { it.cd.id }.toSet() }.toSet()
        assertEquals(setOf(setOf(1L, 2L), setOf(4L, 5L)), groupedIds)
    }

    @Test
    fun `CollectionBackupManager CSV export and pre-indexed parse round-trip special fields and Discogs aliases`() {
        val original = CdWithTracks(
            cd = CdEntity(
                id = 1L,
                title = "Wish You Were Here, \"Deluxe\"",
                artist = "Pink Floyd",
                barcode = "5099902943527",
                releaseYear = 1975,
                releaseDate = "1975-09-12",
                label = "Harvest",
                catalogNumber = "SHVL 814",
                country = "UK",
                genre = "Progressive Rock",
                format = "CD",
                discCount = 2,
                condition = CdCondition.NEAR_MINT,
                sleeveCondition = CdCondition.VERY_GOOD_PLUS,
                rating = 5,
                location = "Shelf A",
                purchasePrice = 14.5,
                estimatedValue = 28.0,
                purchaseDate = "2024-03-10",
                purchaseStore = "Rough Trade",
                tags = "First Press, Remaster",
                isWishlist = false,
                playCount = 7,
                loanedTo = "Alex",
                loanedDate = "2025-01-02",
                isRipped = true,
                ripFormat = "FLAC",
                rippedDate = "2024-03-11",
                packagingType = "Digipak",
                matrixRunout = "SHVL-814-A1",
                ifpiCode = "IFPI L041",
                notes = "=SUM(A1:A2), great pressing"
            ),
            tracks = listOf(TrackEntity(cdId = 1L, trackNumber = 1, title = "Shine On You Crazy Diamond"))
        )

        val csv = CollectionBackupManager.exportToCsv(listOf(original))
        // Verify formula-injection guard prefixes '=' with a single quote in exported CSV.
        assertTrue("Formula-like notes cell should be neutralized", csv.contains("'=SUM(A1:A2), great pressing"))

        val parsed = CollectionBackupManager.parseCsv(csv)
        assertEquals(0, parsed.failedRows)
        assertEquals(1, parsed.items.size)
        val restored = parsed.items.first().cd
        assertEquals(original.cd.title, restored.title)
        assertEquals(original.cd.artist, restored.artist)
        assertEquals(original.cd.barcode, restored.barcode)
        assertEquals(original.cd.condition, restored.condition)
        assertEquals(original.cd.sleeveCondition, restored.sleeveCondition)
        assertEquals(original.cd.rating, restored.rating)
        assertEquals(original.cd.purchasePrice, restored.purchasePrice)
        assertEquals(original.cd.estimatedValue, restored.estimatedValue)
        assertEquals(original.cd.isRipped, restored.isRipped)
        assertEquals(original.cd.ripFormat, restored.ripFormat)
        assertEquals(original.cd.loanedTo, restored.loanedTo)
        assertEquals(original.cd.packagingType, restored.packagingType)

        // Discogs-style CSV with alias headers, "Uncategorized" folder, and "none" catalog number
        val discogsCsv = """
            Catalog#,Artist,Title,Label,Format,Rating,Released,release_id,CollectionFolder,Date Added,Collection Media Condition,Collection Sleeve Condition,Barcode,Ripped
            none,"Aphex Twin","Selected Ambient Works 85-92",Apollo,CD,5,1992,424242,Uncategorized,2024-06-01T12:00:00Z,NM,VG+,5021603018228,1
        """.trimIndent()
        val discogsParsed = CollectionBackupManager.parseCsv(discogsCsv)
        assertEquals(0, discogsParsed.failedRows)
        assertEquals(1, discogsParsed.items.size)
        val discogsCd = discogsParsed.items.first().cd
        assertEquals("Selected Ambient Works 85-92", discogsCd.title)
        assertEquals("Aphex Twin", discogsCd.artist)
        assertNull("Placeholder 'none' catalog number should normalize to null", discogsCd.catalogNumber)
        assertEquals(424242L, discogsCd.discogsReleaseId)
        assertEquals("", discogsCd.location)
        assertEquals("5021603018228", discogsCd.barcode)
        assertEquals(1992, discogsCd.releaseYear)
        assertEquals(java.time.Instant.parse("2024-06-01T12:00:00Z").toEpochMilli(), discogsCd.addedAtEpochMs)
        assertEquals(CdCondition.NEAR_MINT, discogsCd.condition)
        assertEquals(CdCondition.VERY_GOOD_PLUS, discogsCd.sleeveCondition)
        assertTrue(discogsCd.isRipped)
    }

    @Test
    fun `CdDao widget queries aggregate owned stats and exclude wishlist or excluded IDs`() = runTest {
        val dao = FakeCdDao()
        val owned1 = dao.insertCd(
            CdEntity(
                title = "Blue Train",
                artist = "John Coltrane",
                discCount = 1,
                purchasePrice = 12.0,
                estimatedValue = 25.0,
                loanedTo = "Sam"
            )
        )
        val owned2 = dao.insertCd(
            CdEntity(
                title = "Kind of Blue",
                artist = "Miles Davis",
                discCount = 2,
                purchasePrice = 18.0,
                estimatedValue = 30.0
            )
        )
        val wishlistId = dao.insertCd(
            CdEntity(
                title = "A Love Supreme",
                artist = "John Coltrane",
                discCount = 1,
                purchasePrice = 99.0,
                estimatedValue = 199.0,
                isWishlist = true
            )
        )

        val stats = dao.getWidgetStats()
        assertEquals(2, stats.ownedCount)
        assertEquals(3, stats.totalDiscs)
        assertEquals(30.0, stats.totalPurchasePrice!!, 0.001)
        assertEquals(55.0, stats.totalEstimatedValue!!, 0.001)

        assertEquals(owned1, dao.getOwnedCdById(owned1)?.id)
        assertNull("Wishlist CD must not be returned by getOwnedCdById", dao.getOwnedCdById(wishlistId))

        repeat(10) {
            val picked = dao.getRandomOwnedCdExcluding(owned1)
            assertEquals("Should only pick the non-excluded owned CD", owned2, picked?.id)
        }
        val anyPicked = dao.getAnyRandomOwnedCd()
        assertNotNull(anyPicked)
        assertFalse(anyPicked!!.isWishlist)
    }

    @Test
    fun `fetchAndAttachExtraArtwork downloads concurrently and preserves deterministic caption numbering`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val mbid = "11111111-2222-3333-4444-555555555555"
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "images": [
                        {"front": false, "back": true, "types": ["Back"], "image": "https://coverartarchive.org/1.jpg"},
                        {"front": false, "back": false, "types": ["Booklet"], "image": "https://coverartarchive.org/2.jpg"},
                        {"front": false, "back": false, "types": ["Booklet"], "image": "https://coverartarchive.org/3.jpg"},
                        {"front": false, "back": false, "types": ["Medium"], "image": "https://coverartarchive.org/4.jpg"}
                      ]
                    }
                    """.trimIndent()
                )
            )

            val inFlight = AtomicInteger(0)
            val maxInFlight = AtomicInteger(0)
            val baseMedia = FakeMediaStoreGateway(tempFolder.newFolder("extra_art_media"))
            val concurrentMedia = object : MediaStoreGateway by baseMedia {
                override suspend fun downloadImageAsPhoto(imageUrl: String): String? {
                    val active = inFlight.incrementAndGet()
                    maxInFlight.accumulateAndGet(active) { prev, cur -> maxOf(prev, cur) }
                    try {
                        // Reverse delays so later artworks finish before earlier ones; captions must still stay ordered.
                        val sleepMs = when {
                            imageUrl.endsWith("/1.jpg") -> 80L
                            imageUrl.endsWith("/2.jpg") -> 60L
                            imageUrl.endsWith("/3.jpg") -> 30L
                            else -> 10L
                        }
                        delay(sleepMs)
                        return "photo_${imageUrl.substringAfterLast('/')}"
                    } finally {
                        inFlight.decrementAndGet()
                    }
                }
            }

            val dao = FakeCdDao()
            val cdId = dao.insertCd(CdEntity(title = "Homework", artist = "Daft Punk", musicBrainzReleaseId = mbid))
            val http = OkHttpClient()
            val repo = CdRepository(
                cdDao = dao,
                musicBrainzClient = MusicBrainzClient(
                    httpClient = http,
                    coverArtBaseUrl = server.url("/").toString(),
                    minRequestIntervalMs = 0L
                ),
                discogsClient = DiscogsClient(httpClient = http),
                appPreferences = object : PreferencesGateway {
                    override fun getDiscogsToken(): String = ""
                    override fun currentCurrency(): AppCurrency = AppCurrency.GBP
                },
                mediaStore = concurrentMedia,
                driveSyncClient = GoogleDriveSyncClient(httpClient = http)
            )

            val result = repo.fetchAndAttachExtraArtwork(cdId, mbid)
            assertTrue("Expected success: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals(4, result.getOrThrow())
            assertTrue("Expected concurrent downloads (maxInFlight=${maxInFlight.get()})", maxInFlight.get() >= 2)

            // MusicBrainzClient sorts extra artwork by type priority (Back -> Medium -> Booklet),
            // and fetchAndAttachExtraArtwork preserves that order for deterministic caption suffixes
            // even though photo_3.jpg finished downloading faster than photo_2.jpg.
            val savedPhotos = dao.getPhotosForCd(cdId)
            assertEquals(
                listOf(
                    "photo_1.jpg" to "Back Cover",
                    "photo_4.jpg" to "Disc Art",
                    "photo_2.jpg" to "Booklet",
                    "photo_3.jpg" to "Booklet 2"
                ),
                savedPhotos.map { it.fileName to it.caption }
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `GoogleDriveSyncClient uploadBackup streams files through bounded worker pool`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val media = FileMediaStorage(tempFolder.newFolder("drive_pool_media"))
            val expectedPayloads = mutableMapOf<String, ByteArray>()
            val items = (1..8).map { idx ->
                val fileName = "cover_pool_$idx.jpg"
                val bytes = ByteArray(1024) { ((idx * 31 + it) % 251).toByte() }
                media.writeBytes(MediaCategory.COVER, fileName, bytes)
                expectedPayloads[fileName] = bytes
                CdWithTracks(
                    cd = CdEntity(
                        id = idx.toLong(),
                        title = "Album $idx",
                        artist = "Artist $idx",
                        localCoverFileName = fileName
                    ),
                    tracks = emptyList()
                )
            }

            val inFlightUploads = AtomicInteger(0)
            val maxInFlightUploads = AtomicInteger(0)
            val uploadedMultipartBodies = Collections.synchronizedList(mutableListOf<ByteArray>())

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    val q = request.requestUrl?.queryParameter("q").orEmpty()
                    return when {
                        request.method == "GET" && q.contains("name = 'CDStore Backup'") ->
                            MockResponse().setBody("""{"files":[{"id":"f_root","name":"CDStore Backup"}]}""")
                        request.method == "GET" && q.contains("name = 'images'") ->
                            MockResponse().setBody("""{"files":[{"id":"f_imgs","name":"images"}]}""")
                        request.method == "GET" && q.contains("name = 'covers'") ->
                            MockResponse().setBody("""{"files":[{"id":"f_cov","name":"covers"}]}""")
                        request.method == "GET" && q.contains("name = 'photos'") ->
                            MockResponse().setBody("""{"files":[{"id":"f_pho","name":"photos"}]}""")
                        request.method == "GET" ->
                            MockResponse().setBody("""{"files":[]}""")
                        path.startsWith("/upload/drive/v3/files") -> {
                            val active = inFlightUploads.incrementAndGet()
                            maxInFlightUploads.accumulateAndGet(active) { prev, cur -> maxOf(prev, cur) }
                            try {
                                Thread.sleep(25L)
                                uploadedMultipartBodies.add(request.body.readByteArray())
                            } finally {
                                inFlightUploads.decrementAndGet()
                            }
                            MockResponse().setBody("""{"id":"up_id","name":"file"}""")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            val client = GoogleDriveSyncClient(
                httpClient = OkHttpClient(),
                apiBaseUrl = server.url("/drive/v3/").toString(),
                uploadBaseUrl = server.url("/upload/drive/v3/").toString()
            )

            val summary = client.uploadBackup("pool-token", items, media)
            assertEquals(8, summary.cdCount)
            assertEquals(8, summary.uploadedImagesCount)
            assertEquals(0, summary.skippedExistingImagesCount)
            assertTrue(
                "Upload concurrency must be bounded to <= 4 workers, observed ${maxInFlightUploads.get()}",
                maxInFlightUploads.get() in 1..4
            )
            // 8 covers + 1 backup JSON + 1 CSV = 10 multipart uploads
            assertEquals(10, uploadedMultipartBodies.size)
            for ((fileName, payload) in expectedPayloads) {
                val matched = uploadedMultipartBodies.any { body ->
                    body.toString(Charsets.ISO_8859_1).contains(fileName) &&
                        body.toString(Charsets.ISO_8859_1).contains(payload.toString(Charsets.ISO_8859_1))
                }
                assertTrue("Expected streamed file payload for $fileName in Drive upload", matched)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `CollectionStatsEngine enrichWithPlayHistory formats 6-month window with hoisted formatter`() {
        val zone = ZoneOffset.UTC
        val nowMs = LocalDate.of(2026, 6, 15).atStartOfDay(zone).toInstant().toEpochMilli()
        val history = listOf(
            PlayHistoryEntity(id = 1, cdId = 1, playedAtEpochMs = LocalDate.of(2026, 6, 15).atStartOfDay(zone).toInstant().toEpochMilli()),
            PlayHistoryEntity(id = 2, cdId = 1, playedAtEpochMs = LocalDate.of(2026, 6, 14).atStartOfDay(zone).toInstant().toEpochMilli()),
            PlayHistoryEntity(id = 3, cdId = 1, playedAtEpochMs = LocalDate.of(2026, 1, 10).atStartOfDay(zone).toInstant().toEpochMilli())
        )

        val enriched = CollectionStatsEngine.enrichWithPlayHistory(
            stats = CollectionStats(ownedCount = 1),
            history = history,
            nowMs = nowMs,
            zoneId = zone
        )
        assertEquals(2, enriched.playsThisMonth)
        assertEquals(2, enriched.listeningStreakDays)
        assertEquals(
            listOf("Jan 26", "Feb 26", "Mar 26", "Apr 26", "May 26", "Jun 26"),
            enriched.monthlyPlays.map { it.label }
        )
        assertEquals(listOf(1, 0, 0, 0, 0, 2), enriched.monthlyPlays.map { it.count })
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
