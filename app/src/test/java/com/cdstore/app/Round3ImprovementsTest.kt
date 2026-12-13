// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.backup.CollectionBackupManager
import com.cdstore.app.data.backup.EmptyBackupOverwriteException
import com.cdstore.app.data.backup.GoogleDriveSyncClient
import com.cdstore.app.data.backup.RestoreMode
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.media.FileMediaStorage
import com.cdstore.app.data.remote.DiscogsClient
import com.cdstore.app.data.remote.MusicBrainzClient
import com.cdstore.app.data.repository.CdRepository
import com.cdstore.app.data.repository.PreferencesGateway
import com.cdstore.app.ui.scanner.BatchReviewItem
import com.cdstore.app.ui.scanner.ScanViewModel
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Round3ImprovementsTest {

    @Test
    fun `official Discogs CSV import maps all standard columns and round-trips formula titles`() {
        val discogsCsv = """
            Catalog#,Artist,Title,Label,Format,Rating,Released,release_id,CollectionFolder,Date Added,Collection Media Condition,Collection Sleeve Condition,Collection Notes
            CDV 2940,Daft Punk,Discovery,Virgin,CD,5,2001,123456,Electronic Shelf,2024-03-15 10:30:00,Near Mint (NM or M-),Very Good Plus (VG+),Original EU press
            CAT 002,Ed Sheeran,'+ (Plus),Asylum,CD,4,2011,999111,Uncategorized,2024-04-01 08:00:00,Mint (M),Mint (M),'=Signed sleeve
        """.trimIndent()

        val parsed = CollectionBackupManager.parseCsv(discogsCsv)
        assertEquals(0, parsed.failedRows)
        assertEquals(2, parsed.items.size)

        val first = parsed.items[0].cd
        assertEquals("CDV 2940", first.catalogNumber)
        assertEquals(2001, first.releaseYear)
        assertEquals(123456L, first.discogsReleaseId)
        assertEquals("Electronic Shelf", first.location)
        assertEquals(CdCondition.NEAR_MINT, first.condition)
        assertEquals(CdCondition.VERY_GOOD_PLUS, first.sleeveCondition)
        assertEquals("Original EU press", first.notes)

        val second = parsed.items[1].cd
        assertEquals("+ (Plus)", second.title)
        assertEquals("=Signed sleeve", second.notes)
        assertEquals("", second.location) // Uncategorized normalized to empty

        // Export and re-import round-trip preserves leading + / = characters cleanly
        val reExported = CollectionBackupManager.exportToCsv(parsed.items)
        val reParsed = CollectionBackupManager.parseCsv(reExported)
        assertEquals("+ (Plus)", reParsed.items[1].cd.title)
        assertEquals("=Signed sleeve", reParsed.items[1].cd.notes)
    }

    @Test
    fun `smart merge restore updates existing CDs without creating duplicates`() = runTest {
        val tempDir = Files.createTempDirectory("cdstore_r3_merge_").toFile()
        try {
            val dao = FakeCdDao()
            val media = FakeMediaStoreGateway(tempDir)
            val repo = CdRepository(
                cdDao = dao,
                musicBrainzClient = MusicBrainzClient(minRequestIntervalMs = 0L, verifyCoverArtFallback = false),
                discogsClient = DiscogsClient(OkHttpClient(), minRequestIntervalMs = 0L),
                appPreferences = object : PreferencesGateway {
                    override fun getDiscogsToken() = ""
                    override fun currentCurrency() = AppCurrency.GBP
                },
                mediaStore = media,
                driveSyncClient = GoogleDriveSyncClient(OkHttpClient())
            )

            val existingId = repo.saveCd(
                CdEntity(
                    title = "OK Computer",
                    artist = "Radiohead",
                    barcode = "724385522925",
                    rating = 4,
                    playCount = 2,
                    tags = "Classic"
                ),
                emptyList()
            )

            val backupJson = CollectionBackupManager.exportToJson(
                listOf(
                    CdWithTracks(
                        cd = CdEntity(
                            title = "OK Computer",
                            artist = "Radiohead",
                            barcode = "724385522925",
                            location = "Living Room",
                            playCount = 7,
                            tags = "90s, Favorite",
                            notes = "Remastered pressing",
                            isRipped = true,
                            ripFormat = "FLAC"
                        ),
                        tracks = emptyList()
                    )
                )
            )

            val result = repo.importJson(backupJson, RestoreMode.MERGE_EXISTING)
            assertEquals(0, result.importedCount)
            assertEquals(1, result.updatedCount)

            val merged = repo.getCdById(existingId)!!.cd
            assertEquals("Living Room", merged.location)
            assertEquals(7, merged.playCount)
            assertTrue(merged.isRipped)
            assertEquals("FLAC", merged.ripFormat)
            assertTrue(merged.parsedTags().containsAll(listOf("Classic", "90s", "Favorite")))
            assertEquals("Remastered pressing", merged.notes)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `GoogleDriveSyncClient blocks empty local upload from overwriting existing remote backup`() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("mimeType+%3D+%27application%2Fvnd.google-apps.folder%27") ||
                        path.contains("mimeType%20%3D%20%27application%2Fvnd.google-apps.folder%27") -> {
                        MockResponse().setBody("""{"files":[{"id":"root-folder","name":"CDStore Backup"}]}""")
                    }
                    path.contains("root-folder") -> {
                        MockResponse().setBody("""{"files":[{"id":"json-id","name":"cdstore-backup.json"}]}""")
                    }
                    else -> MockResponse().setBody("""{"files":[]}""")
                }
            }
        }
        server.start()
        val tempDir = Files.createTempDirectory("cdstore_r3_drive_").toFile()
        try {
            val client = GoogleDriveSyncClient(
                httpClient = OkHttpClient(),
                apiBaseUrl = server.url("/drive/v3/").toString(),
                uploadBaseUrl = server.url("/upload/drive/v3/").toString()
            )
            var threwGuard = false
            try {
                client.uploadBackup(
                    accessToken = "tok",
                    items = emptyList(),
                    mediaStorage = FileMediaStorage(tempDir)
                )
            } catch (_: EmptyBackupOverwriteException) {
                threwGuard = true
            }
            assertTrue("Expected EmptyBackupOverwriteException", threwGuard)
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `DiscogsClient retries HTTP 429 and flags currency mismatch when target currency differs`() = runTest {
        val server = MockWebServer()
        var priceHits = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/marketplace/price_suggestions/555") -> {
                        priceHits++
                        if (priceHits == 1) {
                            MockResponse().setResponseCode(429).addHeader("Retry-After", "1")
                        } else {
                            MockResponse().setBody(
                                """{"Very Good Plus (VG+)":{"currency":"USD","value":29.99}}"""
                            )
                        }
                    }
                    path.startsWith("/releases/555") -> {
                        // Simulate no lowest_price returned so mismatch flag is surfaced
                        MockResponse().setBody("""{"id":555,"title":"Test","lowest_price":null}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = DiscogsClient(
                httpClient = OkHttpClient(),
                baseUrl = server.url("/").toString(),
                minRequestIntervalMs = 0L
            )
            val result = client.fetchEstimatedValue(
                discogsReleaseId = 555L,
                barcode = null,
                title = "Test",
                artist = "Artist",
                condition = CdCondition.VERY_GOOD_PLUS,
                token = "tok",
                targetCurrency = AppCurrency.GBP
            )
            assertTrue(result.isSuccess)
            val est = result.getOrThrow()!!
            assertEquals(29.99, est.estimatedValue, 0.001)
            assertEquals("USD", est.currencyCode)
            assertTrue(est.currencyMismatch)
            assertEquals(2, priceHits)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `global shelf and tag rename and merge updates all matching CDs`() = runTest {
        val tempDir = Files.createTempDirectory("cdstore_r3_tags_").toFile()
        try {
            val dao = FakeCdDao()
            val repo = CdRepository(
                cdDao = dao,
                musicBrainzClient = MusicBrainzClient(minRequestIntervalMs = 0L, verifyCoverArtFallback = false),
                discogsClient = DiscogsClient(OkHttpClient(), minRequestIntervalMs = 0L),
                appPreferences = object : PreferencesGateway {
                    override fun getDiscogsToken() = ""
                    override fun currentCurrency() = AppCurrency.GBP
                },
                mediaStore = FakeMediaStoreGateway(tempDir),
                driveSyncClient = GoogleDriveSyncClient(OkHttpClient())
            )

            val id1 = repo.saveCd(CdEntity(title = "Album 1", artist = "A", location = "Shelf A", tags = "Fav, 90s"), emptyList())
            val id2 = repo.saveCd(CdEntity(title = "Album 2", artist = "B", location = "shelf a", tags = "fav, Rock"), emptyList())

            val moved = repo.renameOrMergeLocation("Shelf A", "Living Room")
            assertEquals(2, moved)
            assertEquals("Living Room", repo.getCdById(id1)!!.cd.location)
            assertEquals("Living Room", repo.getCdById(id2)!!.cd.location)

            val tagged = repo.renameOrMergeTag("Fav", "Favorites")
            assertEquals(2, tagged)
            assertEquals(listOf("Favorites", "90s"), repo.getCdById(id1)!!.cd.parsedTags())

            val removed = repo.renameOrMergeTag("Favorites", null)
            assertEquals(2, removed)
            assertEquals(listOf("90s"), repo.getCdById(id1)!!.cd.parsedTags())
            assertEquals(listOf("Rock"), repo.getCdById(id2)!!.cd.parsedTags())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ScanViewModel batch undo reverts wishlist promotion and review item stays queued until consumed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val tempDir = Files.createTempDirectory("cdstore_r3_scan_").toFile()
        try {
            val dao = FakeCdDao()
            val repo = CdRepository(
                cdDao = dao,
                musicBrainzClient = MusicBrainzClient(minRequestIntervalMs = 0L, verifyCoverArtFallback = false),
                discogsClient = DiscogsClient(OkHttpClient(), minRequestIntervalMs = 0L),
                appPreferences = object : PreferencesGateway {
                    override fun getDiscogsToken() = ""
                    override fun currentCurrency() = AppCurrency.GBP
                },
                mediaStore = FakeMediaStoreGateway(tempDir),
                driveSyncClient = GoogleDriveSyncClient(OkHttpClient())
            )

            val wishId = repo.saveCd(
                CdEntity(
                    title = "Wish Album",
                    artist = "Wish Artist",
                    barcode = "012345678905",
                    condition = CdCondition.MINT,
                    location = "Want List",
                    isWishlist = true
                ),
                emptyList()
            )

            val vm = ScanViewModel(repo)
            vm.toggleBatchMode()
            vm.onBarcodeScanned("012345678905")
            advanceUntilIdle()
            vm.uiState.first { it.batchAddedItems.size == 1 && !it.batchBusy }

            // Promoted from wishlist to owned collection
            assertFalse(repo.getCdById(wishId)!!.cd.isWishlist)
            assertEquals(1, vm.uiState.value.batchAddedItems.size)

            // Undoing reverts back to Wishlist instead of deleting the CD!
            vm.undoLastBatchAdd()
            advanceUntilIdle()
            vm.uiState.first { it.batchAddedItems.isEmpty() }
            val reverted = repo.getCdById(wishId)
            assertTrue("Wishlist CD must not be deleted on undo", reverted != null)
            assertTrue(reverted!!.cd.isWishlist)
            assertEquals(CdCondition.MINT, reverted.cd.condition)
            assertEquals("Want List", reverted.cd.location)

            // Opening a review item and backing out keeps any queued barcode intact
            val reviewItem = BatchReviewItem(barcode = "999999999999", reason = "Not found")
            vm.openBatchReviewItem(reviewItem)
            assertTrue(vm.uiState.value.step is com.cdstore.app.ui.scanner.ScanUiStep.NotFound)
            vm.resumeScanning()
            assertTrue(vm.uiState.value.step is com.cdstore.app.ui.scanner.ScanUiStep.Scanning)
        } finally {
            Dispatchers.resetMain()
            tempDir.deleteRecursively()
        }
    }
}
