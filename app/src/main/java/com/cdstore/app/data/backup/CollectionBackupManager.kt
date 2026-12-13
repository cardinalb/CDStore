// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.data.local.CdPhotoEntity
import com.cdstore.app.data.local.CdWithTracks
import com.cdstore.app.data.local.PlayHistoryEntity
import com.cdstore.app.data.local.PortfolioSnapshotEntity
import com.cdstore.app.data.local.TrackEntity
import com.cdstore.app.data.remote.BarcodeUtils
import com.cdstore.app.util.DateUtils
import com.cdstore.app.util.PriceUtils
import com.cdstore.app.util.UrlSafety
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

// --- Serializable Backup Schema (JSON Envelope & DTOs) ---

/**
 * Top-level JSON backup envelope written by [CollectionBackupManager.exportToJson].
 *
 * Schema versioning preserves backward compatibility across app releases: new fields carry
 * defaults and `ignoreUnknownKeys = true` allows older/newer backups to deserialize cleanly.
 */
@Serializable
data class CollectionBackupEnvelope(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val cds: List<BackupCd>,
    val portfolioSnapshots: List<BackupPortfolioSnapshot> = emptyList()
) {
    companion object {
        /** Current JSON backup schema revision (v5 includes play history & portfolio snapshots). */
        const val CURRENT_SCHEMA_VERSION = 5
    }
}

/** Serialized listening-history entry embedded under [BackupCd.playHistory]. */
@Serializable
data class BackupPlayEvent(
    val playedAtEpochMs: Long,
    val note: String = ""
)

/** Serialized collection valuation point used to preserve portfolio trend charts across restores. */
@Serializable
data class BackupPortfolioSnapshot(
    val recordedAtEpochMs: Long,
    val ownedCount: Int,
    val totalSpent: Double,
    val totalEstimatedValue: Double
)

/**
 * Portable JSON representation of a single CD, its tracks, attached photo metadata, and play log.
 * Local image binaries are not inlined here; they are referenced by filename and bundled separately
 * by [ZipBackupManager] or [GoogleDriveSyncClient].
 */
@Serializable
data class BackupCd(
    val title: String,
    val artist: String,
    val barcode: String = "",
    val musicBrainzReleaseId: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val discogsReleaseId: Long? = null,
    val releaseYear: Int? = null,
    val releaseDate: String? = null,
    val label: String? = null,
    val catalogNumber: String? = null,
    val country: String? = null,
    val format: String = "CD",
    val discCount: Int = 1,
    val genre: String? = null,
    val coverArtUrl: String? = null,
    val localCoverFileName: String? = null,
    val condition: String = CdCondition.UNSPECIFIED.name,
    val sleeveCondition: String = CdCondition.UNSPECIFIED.name,
    val packagingType: String = "",
    val matrixRunout: String = "",
    val ifpiCode: String = "",
    val isRipped: Boolean = false,
    val ripFormat: String = "",
    val rippedDate: String? = null,
    val purchasePrice: Double? = null,
    val purchaseDate: String? = null,
    val purchaseStore: String = "",
    val estimatedValue: Double? = null,
    val rating: Int = 0,
    val location: String = "",
    val notes: String = "",
    val tags: String = "",
    val isWishlist: Boolean = false,
    val loanedTo: String = "",
    val loanedDate: String? = null,
    val playCount: Int = 0,
    val lastPlayedEpochMs: Long? = null,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
    val tracks: List<BackupTrack> = emptyList(),
    val photos: List<BackupPhoto> = emptyList(),
    val playHistory: List<BackupPlayEvent> = emptyList()
)

/** Serialized user-attached photo metadata (cover/inlay/matrix photos) linked by [fileName]. */
@Serializable
data class BackupPhoto(
    val fileName: String,
    val caption: String = "",
    val addedAtEpochMs: Long = System.currentTimeMillis()
)

/** Serialized tracklist entry belonging to a [BackupCd]. */
@Serializable
data class BackupTrack(
    val discNumber: Int = 1,
    val trackNumber: Int,
    val trackNumberDisplay: String = trackNumber.toString(),
    val title: String,
    val durationMs: Long? = null
)

/**
 * Intermediate output of parsing a JSON or CSV backup before persistence into Room.
 *
 * @property items Validated CDs with their tracks and photo metadata ready for import.
 * @property failedRows Count of malformed/empty rows (missing both title and artist) skipped.
 * @property playHistoryByItemIndex Play events keyed by index into [items] because Room primary
 *   keys (`cdId`) are not assigned until insertion.
 * @property portfolioSnapshots Validated historical valuation snapshots (JSON backups only).
 */
data class ParsedBackupResult(
    val items: List<CdWithTracks>,
    val failedRows: Int = 0,
    val playHistoryByItemIndex: Map<Int, List<PlayHistoryEntity>> = emptyMap(),
    val portfolioSnapshots: List<PortfolioSnapshotEntity> = emptyList()
)

/** Conflict-resolution strategy applied when importing backups into a non-empty local library. */
enum class RestoreMode(val label: String, val description: String) {
    MERGE_EXISTING(
        label = "Merge updates",
        description = "Add new CDs and merge updated notes, ratings, loans, shelves & plays onto existing ones"
    ),
    SKIP_DUPLICATES(
        label = "Skip duplicates",
        description = "Only add new CDs and leave existing entries untouched"
    ),
    IMPORT_ALL(
        label = "Import all",
        description = "Import every entry even if a matching CD already exists"
    )
}

/** Summary counters returned after committing a parsed backup into the local database and media store. */
data class ImportResult(
    val importedCount: Int,
    val skippedDuplicatesCount: Int,
    val failedRowsCount: Int,
    val restoredImagesCount: Int = 0,
    val updatedCount: Int = 0
)

/**
 * Stateless serializer and parser for CDStore JSON backups, CDStore CSV spreadsheets, and
 * third-party CSV exports (including Discogs collection CSVs).
 *
 * Security & data hygiene invariants enforced on import/export:
 * - CSV export neutralizes spreadsheet formula injection (`=`, `+`, `-`, `@`, `\t`, `\r`) via a
 *   leading single quote, which [unescapeCsvField] strips cleanly on round-trip import.
 * - Remote cover URLs are sanitized to HTTPS only via [UrlSafety.sanitizeHttpsUrl].
 * - Numeric fields (prices, ratings, disc/play counts, timestamps) are clamped/validated against
 *   NaN, infinity, and out-of-range values.
 */
object CollectionBackupManager {

    // Matches serialized CSV tracks such as "1.3 Track Title (04:12)" or "3 Track Title".
    private val CSV_TRACK_PATTERN =
        Regex("^(?:(\\d+)\\.)?(\\d+)\\s+(.+?)(?:\\s+\\((\\d+:\\d{2}(?::\\d{2})?)\\))?$")

    private val prettyJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    // Canonical 36-column header order for CDStore CSV exports.
    private val CSV_HEADERS = listOf(
        "Title",
        "Artist",
        "Barcode",
        "Year",
        "Release Date",
        "Label",
        "Catalog Number",
        "Country",
        "Format",
        "Discs",
        "Genre",
        "Condition",
        "Sleeve Condition",
        "Packaging",
        "Matrix Runout",
        "IFPI Code",
        "Ripped",
        "Rip Format",
        "Ripped Date",
        "Price Paid",
        "Purchase Date",
        "Store",
        "Estimated Value",
        "Rating",
        "Location",
        "Tags",
        "Wishlist",
        "Loaned To",
        "Loaned Date",
        "Play Count",
        "Notes",
        "MusicBrainz ID",
        "Discogs ID",
        "Cover Art URL",
        "Tracks",
        "Added At"
    )

    // --- JSON Export & Import ---

    /**
     * Serializes the collection, optional per-CD play history, and portfolio snapshots into a
     * pretty-printed [CollectionBackupEnvelope] JSON string.
     */
    fun exportToJson(
        items: List<CdWithTracks>,
        nowMs: Long = System.currentTimeMillis(),
        playHistoryByCdId: Map<Long, List<PlayHistoryEntity>> = emptyMap(),
        portfolioSnapshots: List<PortfolioSnapshotEntity> = emptyList()
    ): String {
        val envelope = CollectionBackupEnvelope(
            schemaVersion = CollectionBackupEnvelope.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = nowMs,
            cds = items.map { it.toBackupCd(playHistoryByCdId[it.cd.id].orEmpty()) },
            portfolioSnapshots = portfolioSnapshots.map {
                BackupPortfolioSnapshot(
                    recordedAtEpochMs = it.recordedAtEpochMs,
                    ownedCount = it.ownedCount,
                    totalSpent = it.totalSpent,
                    totalEstimatedValue = it.totalEstimatedValue
                )
            }
        )
        return prettyJson.encodeToString(envelope)
    }

    /**
     * Parses either a current [CollectionBackupEnvelope] JSON object or a legacy top-level JSON
     * array of [BackupCd] entries (stripping any leading UTF-8 BOM).
     *
     * Entries lacking both title and artist are counted in [ParsedBackupResult.failedRows] rather
     * than aborting the entire restore.
     */
    fun parseJson(content: String): ParsedBackupResult {
        val trimmed = content.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) {
            return ParsedBackupResult(emptyList(), 0)
        }
        val backupCds: List<BackupCd>
        val snapshots: List<PortfolioSnapshotEntity>
        // Accept bare JSON arrays from older exports alongside the standard envelope object.
        if (trimmed.startsWith("[")) {
            backupCds = prettyJson.decodeFromString<List<BackupCd>>(trimmed)
            snapshots = emptyList()
        } else {
            val envelope = prettyJson.decodeFromString<CollectionBackupEnvelope>(trimmed)
            backupCds = envelope.cds
            snapshots = envelope.portfolioSnapshots
                .filter { it.recordedAtEpochMs > 0L && it.ownedCount >= 0 }
                .map {
                    PortfolioSnapshotEntity(
                        recordedAtEpochMs = it.recordedAtEpochMs,
                        ownedCount = it.ownedCount,
                        totalSpent = it.totalSpent.coerceAtLeast(0.0),
                        totalEstimatedValue = it.totalEstimatedValue.coerceAtLeast(0.0)
                    )
                }
        }

        val valid = mutableListOf<CdWithTracks>()
        val historyByIndex = LinkedHashMap<Int, List<PlayHistoryEntity>>()
        var failed = 0
        for (backupCd in backupCds) {
            if (backupCd.title.isBlank() && backupCd.artist.isBlank()) {
                failed++
                continue
            }
            val itemIndex = valid.size
            valid.add(backupCd.toCdWithTracks())
            val events = backupCd.playHistory
                .filter { it.playedAtEpochMs > 0L }
                .map { PlayHistoryEntity(cdId = 0L, playedAtEpochMs = it.playedAtEpochMs, note = it.note.trim()) }
            if (events.isNotEmpty()) {
                historyByIndex[itemIndex] = events
            }
        }
        return ParsedBackupResult(
            items = valid,
            failedRows = failed,
            playHistoryByItemIndex = historyByIndex,
            portfolioSnapshots = snapshots
        )
    }

    // --- CSV Export & Flexible / Discogs CSV Import ---

    /**
     * Exports [items] as an RFC 4180 CSV string using CRLF line endings and spreadsheet formula
     * escaping. Tracklists are flattened into a single pipe-delimited column (`"1.1 Title (mm:ss)"`).
     *
     * Appends escaped cells directly into a pre-sized [StringBuilder] to avoid per-row intermediate
     * `List` and `joinToString` allocations on large libraries.
     */
    fun exportToCsv(items: List<CdWithTracks>): String {
        val sb = StringBuilder(((items.size + 1) * 320).coerceAtLeast(512))
        CSV_HEADERS.forEachIndexed { idx, header ->
            if (idx > 0) sb.append(',')
            appendEscapedCsvField(sb, header)
        }
        sb.append("\r\n")

        for (item in items) {
            val cd = item.cd
            val serializedTracks = serializeTracksForCsv(item.sortedTracks)
            val addedIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(cd.addedAtEpochMs))

            appendEscapedCsvField(sb, cd.title)
            sb.append(','); appendEscapedCsvField(sb, cd.artist)
            sb.append(','); appendEscapedCsvField(sb, cd.barcode)
            sb.append(','); appendEscapedCsvField(sb, cd.releaseYear?.toString().orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.releaseDate.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.label.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.catalogNumber.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.country.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.format)
            sb.append(','); appendEscapedCsvField(sb, cd.discCount.toString())
            sb.append(','); appendEscapedCsvField(sb, cd.genre.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.condition.name)
            sb.append(','); appendEscapedCsvField(sb, cd.sleeveCondition.name)
            sb.append(','); appendEscapedCsvField(sb, cd.packagingType)
            sb.append(','); appendEscapedCsvField(sb, cd.matrixRunout)
            sb.append(','); appendEscapedCsvField(sb, cd.ifpiCode)
            sb.append(','); appendEscapedCsvField(sb, if (cd.isRipped) "true" else "false")
            sb.append(','); appendEscapedCsvField(sb, cd.ripFormat)
            sb.append(','); appendEscapedCsvField(sb, cd.rippedDate.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, PriceUtils.formatForInput(cd.purchasePrice))
            sb.append(','); appendEscapedCsvField(sb, cd.purchaseDate.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.purchaseStore)
            sb.append(','); appendEscapedCsvField(sb, PriceUtils.formatForInput(cd.estimatedValue))
            sb.append(','); appendEscapedCsvField(sb, cd.rating.toString())
            sb.append(','); appendEscapedCsvField(sb, cd.location)
            sb.append(','); appendEscapedCsvField(sb, cd.tags)
            sb.append(','); appendEscapedCsvField(sb, if (cd.isWishlist) "true" else "false")
            sb.append(','); appendEscapedCsvField(sb, cd.loanedTo)
            sb.append(','); appendEscapedCsvField(sb, cd.loanedDate.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.playCount.toString())
            sb.append(','); appendEscapedCsvField(sb, cd.notes)
            sb.append(','); appendEscapedCsvField(sb, cd.musicBrainzReleaseId.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.discogsReleaseId?.toString().orEmpty())
            sb.append(','); appendEscapedCsvField(sb, cd.coverArtUrl.orEmpty())
            sb.append(','); appendEscapedCsvField(sb, serializedTracks)
            sb.append(','); appendEscapedCsvField(sb, addedIso)
            sb.append("\r\n")
        }
        return sb.toString()
    }

    /**
     * Parses a CDStore CSV or third-party collection CSV (such as a Discogs collection export).
     *
     * Columns are matched case-insensitively once upfront across common header aliases (e.g.,
     * `Catalog#` / `catno`, `CollectionFolder`, `Collection Media Condition`, `release_id`,
     * `Date Added`) so per-row field extraction uses direct integer indexing. Discogs placeholder
     * values like `"Uncategorized"`, `"All"`, and `"none"` are normalized to empty/null so they
     * don't pollute shelves or catalog numbers.
     */
    fun parseCsv(content: String): ParsedBackupResult {
        val cleaned = content.removePrefix("\uFEFF")
        val rows = parseRfc4180Csv(cleaned)
        if (rows.isEmpty()) return ParsedBackupResult(emptyList(), 0)

        val headerIndex = rows.first()
            .mapIndexed { idx, col -> col.trim().lowercase() to idx }
            .toMap()

        // Resolve all alias column indices once before scanning rows to avoid ~50 map probes per row.
        fun findCol(vararg aliases: String): Int {
            for (alias in aliases) {
                val idx = headerIndex[alias]
                if (idx != null) return idx
            }
            return -1
        }

        val titleIdx = findCol("title", "album", "album title")
        val artistIdx = findCol("artist", "band", "performer")
        val barcodeIdx = findCol("barcode", "upc", "ean")
        val releaseDateIdx = findCol("release date", "date")
        val yearIdx = findCol("year", "release year", "released")
        val discsIdx = findCol("discs", "disc count")
        val ratingIdx = findCol("rating")
        val addedAtIdx = findCol("added at", "added", "date added")
        val tracksIdx = findCol("tracks", "tracklist")
        val locationIdx = findCol("location", "shelf", "storage location", "collectionfolder", "collection folder")
        val catNoIdx = findCol("catalog number", "catno", "catalog", "catalog#")
        val mbidIdx = findCol("musicbrainz id", "mbid")
        val discogsIdIdx = findCol("discogs id", "release_id", "release id")
        val labelIdx = findCol("label")
        val countryIdx = findCol("country")
        val formatIdx = findCol("format")
        val genreIdx = findCol("genre", "genres")
        val coverUrlIdx = findCol("cover art url", "cover", "cover url")
        val conditionIdx = findCol("condition", "media condition", "collection media condition")
        val sleeveConditionIdx = findCol("sleeve condition", "case condition", "booklet condition", "collection sleeve condition")
        val packagingIdx = findCol("packaging", "packaging type", "case type")
        val matrixIdx = findCol("matrix runout", "matrix", "runout")
        val ifpiIdx = findCol("ifpi code", "ifpi", "sid code")
        val rippedIdx = findCol("ripped", "is ripped")
        val ripFormatIdx = findCol("rip format", "digital format")
        val rippedDateIdx = findCol("ripped date", "rip date")
        val priceIdx = findCol("price paid", "price", "paid", "cost")
        val purchaseDateIdx = findCol("purchase date", "bought date")
        val storeIdx = findCol("store", "where bought", "purchase store")
        val estValueIdx = findCol("estimated value", "value", "market value")
        val notesIdx = findCol("notes", "comment", "collection notes")
        val tagsIdx = findCol("tags")
        val wishlistIdx = findCol("wishlist")
        val loanedToIdx = findCol("loaned to")
        val loanedDateIdx = findCol("loaned date")
        val playCountIdx = findCol("play count", "plays")

        fun List<String>.at(idx: Int): String =
            if (idx in indices) unescapeCsvField(this[idx].trim()) else ""

        val importTimestamp = System.currentTimeMillis()
        val items = ArrayList<CdWithTracks>((rows.size - 1).coerceAtLeast(0))
        var failed = 0
        for (rowIndex in 1 until rows.size) {
            val row = rows[rowIndex]
            if (row.all { it.isBlank() }) continue

            val title = row.at(titleIdx)
            val artist = row.at(artistIdx)
            if (title.isBlank() && artist.isBlank()) {
                failed++
                continue
            }

            val barcode = BarcodeUtils.sanitize(row.at(barcodeIdx))
            val rawReleaseDate = row.at(releaseDateIdx).ifBlank { null }
            val rawYear = row.at(yearIdx)
                .toIntOrNull()
                ?.takeIf { it in 1900..2100 }
            val releaseYear = rawYear ?: BarcodeUtils.extractYear(rawReleaseDate)
            val discCount = row.at(discsIdx).toIntOrNull()?.coerceAtLeast(1) ?: 1
            val rating = row.at(ratingIdx).toIntOrNull()?.coerceIn(0, 5) ?: 0
            val addedAt = parseIsoTimestampOrMillis(row.at(addedAtIdx)) ?: importTimestamp
            val tracks = parseTracksFromCsv(row.at(tracksIdx))
            // Discogs exports default folders as "Uncategorized" or "All"; map those to no shelf.
            val rawLocation = row.at(locationIdx)
                .takeUnless {
                    it.equals("Uncategorized", ignoreCase = true) ||
                        it.equals("All", ignoreCase = true)
                }.orEmpty()
            // Discogs uses literal "none" when a release has no catalog number.
            val rawCatNo = row.at(catNoIdx)
                .takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
            val rippedRaw = row.at(rippedIdx)
            val wishlistRaw = row.at(wishlistIdx)

            val entity = CdEntity(
                barcode = barcode,
                normalizedBarcode = BarcodeUtils.normalizeForComparison(barcode),
                musicBrainzReleaseId = row.at(mbidIdx).ifBlank { null },
                discogsReleaseId = row.at(discogsIdIdx).toLongOrNull()?.takeIf { it > 0L },
                title = title.ifBlank { "Untitled Album" },
                artist = artist.ifBlank { "Unknown Artist" },
                releaseYear = releaseYear,
                releaseDate = rawReleaseDate,
                label = row.at(labelIdx).ifBlank { null },
                catalogNumber = rawCatNo,
                country = row.at(countryIdx).ifBlank { null },
                format = row.at(formatIdx).ifBlank { "CD" },
                discCount = discCount,
                genre = row.at(genreIdx).ifBlank { null },
                coverArtUrl = UrlSafety.sanitizeHttpsUrl(row.at(coverUrlIdx)),
                condition = CdCondition.fromString(row.at(conditionIdx)),
                sleeveCondition = CdCondition.fromString(row.at(sleeveConditionIdx)),
                packagingType = row.at(packagingIdx),
                matrixRunout = row.at(matrixIdx),
                ifpiCode = row.at(ifpiIdx),
                isRipped = rippedRaw.equals("true", ignoreCase = true) || rippedRaw == "1",
                ripFormat = row.at(ripFormatIdx),
                rippedDate = row.at(rippedDateIdx).ifBlank { null },
                purchasePrice = PriceUtils.parsePrice(row.at(priceIdx)),
                purchaseDate = row.at(purchaseDateIdx).ifBlank { null },
                purchaseStore = row.at(storeIdx),
                estimatedValue = PriceUtils.parsePrice(row.at(estValueIdx)),
                rating = rating,
                location = rawLocation,
                notes = row.at(notesIdx),
                tags = row.at(tagsIdx),
                isWishlist = wishlistRaw.equals("true", ignoreCase = true) || wishlistRaw == "1",
                loanedTo = row.at(loanedToIdx),
                loanedDate = row.at(loanedDateIdx).ifBlank { null },
                playCount = row.at(playCountIdx).toIntOrNull()?.coerceAtLeast(0) ?: 0,
                addedAtEpochMs = addedAt,
                updatedAtEpochMs = importTimestamp
            )
            items.add(CdWithTracks(entity, tracks))
        }
        return ParsedBackupResult(items, failed)
    }

    // --- CSV Tracklist & RFC 4180 Helpers ---

    /** Formats a CD's tracks into a single pipe-separated cell: `disc.track Title (mm:ss)`. */
    internal fun serializeTracksForCsv(tracks: List<TrackEntity>): String {
        if (tracks.isEmpty()) return ""
        return tracks.joinToString(" | ") { track ->
            val durationPart = track.durationMs?.takeIf { it > 0 }?.let {
                " (${BarcodeUtils.formatDuration(it)})"
            }.orEmpty()
            "${track.discNumber}.${track.trackNumber} ${track.title}$durationPart"
        }
    }

    /**
     * Parses a pipe-separated tracklist cell back into [TrackEntity] rows.
     * Segments that do not match [CSV_TRACK_PATTERN] fall back to plain titles on disc 1 using
     * their 1-based segment position as the track number.
     */
    internal fun parseTracksFromCsv(raw: String): List<TrackEntity> {
        if (raw.isBlank()) return emptyList()
        return raw.split("|").mapNotNullIndexedFallback { idx, segment ->
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) return@mapNotNullIndexedFallback null
            val match = CSV_TRACK_PATTERN.matchEntire(trimmed)
            if (match != null) {
                val disc = match.groupValues[1].toIntOrNull() ?: 1
                val trackNum = match.groupValues[2].toIntOrNull() ?: (idx + 1)
                val title = match.groupValues[3].trim()
                val durationMs = BarcodeUtils.parseDurationMs(match.groupValues[4].takeIf { it.isNotBlank() })
                TrackEntity(
                    discNumber = disc,
                    trackNumber = trackNum,
                    trackNumberDisplay = trackNum.toString(),
                    title = title,
                    durationMs = durationMs
                )
            } else {
                TrackEntity(
                    discNumber = 1,
                    trackNumber = idx + 1,
                    trackNumberDisplay = (idx + 1).toString(),
                    title = trimmed,
                    durationMs = null
                )
            }
        }
    }

    private inline fun <T, R> List<T>.mapNotNullIndexedFallback(transform: (Int, T) -> R?): List<R> {
        val out = mutableListOf<R>()
        forEachIndexed { index, item ->
            transform(index, item)?.let { out.add(it) }
        }
        return out
    }

    /**
     * Reverses the leading apostrophe added by [escapeCsvField] only when the remaining text
     * would have triggered [isCsvFormulaRisk], preserving legitimate values that start with `'`.
     */
    internal fun unescapeCsvField(value: String): String {
        if (value.length >= 2 && value[0] == '\'' && isCsvFormulaRisk(value.substring(1))) {
            return value.substring(1)
        }
        return value
    }

    /** Appends an RFC 4180 + formula-escaped CSV cell directly into [sb] without intermediate copies. */
    private fun appendEscapedCsvField(sb: StringBuilder, value: String) {
        val prefixFormula = isCsvFormulaRisk(value)
        var needsQuoting = false
        for (i in 0 until value.length) {
            val ch = value[i]
            if (ch == ',' || ch == '"' || ch == '\n' || ch == '\r') {
                needsQuoting = true
                break
            }
        }
        if (!needsQuoting) {
            if (prefixFormula) sb.append('\'')
            sb.append(value)
            return
        }
        sb.append('"')
        if (prefixFormula) sb.append('\'')
        for (i in 0 until value.length) {
            val ch = value[i]
            if (ch == '"') sb.append("\"\"") else sb.append(ch)
        }
        sb.append('"')
    }

    /**
     * Escapes a CSV cell per RFC 4180 and prepends a leading `'` if [isCsvFormulaRisk] is true
     * so spreadsheet apps (Excel, Sheets, Calc) treat the cell as plain text rather than a formula.
     */
    internal fun escapeCsvField(value: String): String {
        val sb = StringBuilder(value.length + 4)
        appendEscapedCsvField(sb, value)
        return sb.toString()
    }

    /**
     * Returns true if [value] begins with (or after leading whitespace begins with) a character
     * that spreadsheet software interprets as a formula trigger (`=`, `+`, `-`, `@`, `\t`, `\r`).
     */
    private fun isCsvFormulaRisk(value: String): Boolean {
        if (value.isEmpty()) return false
        val first = value[0]
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return true
        }
        val trimmedStart = value.trimStart()
        if (trimmedStart.isNotEmpty()) {
            val lead = trimmedStart[0]
            if (lead == '=' || lead == '+' || lead == '-' || lead == '@') {
                return true
            }
        }
        return false
    }

    /**
     * Stateful RFC 4180 CSV parser supporting embedded commas, CRLF/LF newlines inside quoted
     * fields, and doubled `""` quote escapes.
     */
    internal fun parseRfc4180Csv(input: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val currentField = StringBuilder()
        var inQuotes = false
        var i = 0
        val length = input.length

        while (i < length) {
            val ch = input[i]
            if (inQuotes) {
                if (ch == '"') {
                    // Two consecutive quotes inside a quoted field represent a literal `"`.
                    if (i + 1 < length && input[i + 1] == '"') {
                        currentField.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    currentField.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(currentField.toString())
                        currentField.setLength(0)
                    }
                    '\r' -> {
                        // Consume paired LF in CRLF so a single row boundary isn't counted twice.
                        if (i + 1 < length && input[i + 1] == '\n') {
                            i++
                        }
                        currentRow.add(currentField.toString())
                        currentField.setLength(0)
                        rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    '\n' -> {
                        currentRow.add(currentField.toString())
                        currentField.setLength(0)
                        rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    else -> currentField.append(ch)
                }
            }
            i++
        }

        // Flush the trailing row when the file does not end with a newline.
        if (currentField.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(currentField.toString())
            rows.add(currentRow.toList())
        }
        return rows
    }

    // Discogs CSV "Date Added" column uses space-separated UTC timestamps without a zone suffix.
    private val DISCOGS_DATE_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * Parses an added-at timestamp accepting epoch milliseconds, ISO-8601 instants, Discogs
     * `yyyy-MM-dd HH:mm:ss` UTC timestamps, or flexible date-only strings (at 00:00 UTC).
     */
    private fun parseIsoTimestampOrMillis(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toLongOrNull()?.let { return it }
        try {
            return Instant.parse(trimmed).toEpochMilli()
        } catch (_: Exception) {
        }
        try {
            return LocalDateTime.parse(trimmed, DISCOGS_DATE_TIME_FORMATTER)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        } catch (_: Exception) {
        }
        return DateUtils.parseFlexibleLocalDate(trimmed)
            ?.atStartOfDay(ZoneOffset.UTC)
            ?.toInstant()
            ?.toEpochMilli()
    }

    // --- Entity <-> Backup DTO Mapping ---

    /** Converts a Room [CdWithTracks] aggregate and its play log into a serializable [BackupCd]. */
    private fun CdWithTracks.toBackupCd(playHistory: List<PlayHistoryEntity> = emptyList()): BackupCd {
        return BackupCd(
            title = cd.title,
            artist = cd.artist,
            barcode = cd.barcode,
            musicBrainzReleaseId = cd.musicBrainzReleaseId,
            musicBrainzReleaseGroupId = cd.musicBrainzReleaseGroupId,
            discogsReleaseId = cd.discogsReleaseId,
            releaseYear = cd.releaseYear,
            releaseDate = cd.releaseDate,
            label = cd.label,
            catalogNumber = cd.catalogNumber,
            country = cd.country,
            format = cd.format,
            discCount = cd.discCount,
            genre = cd.genre,
            coverArtUrl = cd.coverArtUrl,
            localCoverFileName = cd.localCoverFileName,
            condition = cd.condition.name,
            sleeveCondition = cd.sleeveCondition.name,
            packagingType = cd.packagingType,
            matrixRunout = cd.matrixRunout,
            ifpiCode = cd.ifpiCode,
            isRipped = cd.isRipped,
            ripFormat = cd.ripFormat,
            rippedDate = cd.rippedDate,
            purchasePrice = cd.purchasePrice,
            purchaseDate = cd.purchaseDate,
            purchaseStore = cd.purchaseStore,
            estimatedValue = cd.estimatedValue,
            rating = cd.rating,
            location = cd.location,
            notes = cd.notes,
            tags = cd.tags,
            isWishlist = cd.isWishlist,
            loanedTo = cd.loanedTo,
            loanedDate = cd.loanedDate,
            playCount = cd.playCount,
            lastPlayedEpochMs = cd.lastPlayedEpochMs,
            addedAtEpochMs = cd.addedAtEpochMs,
            tracks = sortedTracks.map {
                BackupTrack(
                    discNumber = it.discNumber,
                    trackNumber = it.trackNumber,
                    trackNumberDisplay = it.trackNumberDisplay,
                    title = it.title,
                    durationMs = it.durationMs
                )
            },
            photos = sortedPhotos.map {
                BackupPhoto(
                    fileName = it.fileName,
                    caption = it.caption,
                    addedAtEpochMs = it.addedAtEpochMs
                )
            },
            playHistory = playHistory
                .sortedBy { it.playedAtEpochMs }
                .map { BackupPlayEvent(playedAtEpochMs = it.playedAtEpochMs, note = it.note) }
        )
    }

    /**
     * Maps a deserialized [BackupCd] into Room entities while sanitizing untrusted input
     * (HTTPS-only cover URLs, non-negative finite prices, clamped ratings, normalized barcodes).
     */
    private fun BackupCd.toCdWithTracks(): CdWithTracks {
        val cleanBarcode = BarcodeUtils.sanitize(barcode)
        val entity = CdEntity(
            barcode = cleanBarcode,
            normalizedBarcode = BarcodeUtils.normalizeForComparison(cleanBarcode),
            musicBrainzReleaseId = musicBrainzReleaseId?.takeIf(String::isNotBlank),
            musicBrainzReleaseGroupId = musicBrainzReleaseGroupId?.takeIf(String::isNotBlank),
            discogsReleaseId = discogsReleaseId?.takeIf { it > 0L },
            title = title.ifBlank { "Untitled Album" },
            artist = artist.ifBlank { "Unknown Artist" },
            releaseYear = releaseYear ?: BarcodeUtils.extractYear(releaseDate),
            releaseDate = releaseDate?.takeIf(String::isNotBlank),
            label = label?.takeIf(String::isNotBlank),
            catalogNumber = catalogNumber?.takeIf(String::isNotBlank),
            country = country?.takeIf(String::isNotBlank),
            format = format.ifBlank { "CD" },
            discCount = discCount.coerceAtLeast(1),
            genre = genre?.takeIf(String::isNotBlank),
            coverArtUrl = UrlSafety.sanitizeHttpsUrl(coverArtUrl),
            localCoverFileName = localCoverFileName?.takeIf(String::isNotBlank),
            condition = CdCondition.fromString(condition),
            sleeveCondition = CdCondition.fromString(sleeveCondition),
            packagingType = packagingType.trim(),
            matrixRunout = matrixRunout.trim(),
            ifpiCode = ifpiCode.trim(),
            isRipped = isRipped,
            ripFormat = ripFormat.trim(),
            rippedDate = rippedDate?.takeIf(String::isNotBlank),
            purchasePrice = purchasePrice?.takeIf { it >= 0.0 && !it.isNaN() && !it.isInfinite() },
            purchaseDate = purchaseDate?.takeIf(String::isNotBlank),
            purchaseStore = purchaseStore.trim(),
            estimatedValue = estimatedValue?.takeIf { it >= 0.0 && !it.isNaN() && !it.isInfinite() },
            rating = rating.coerceIn(0, 5),
            location = location,
            notes = notes,
            tags = tags.trim(),
            isWishlist = isWishlist,
            loanedTo = loanedTo.trim(),
            loanedDate = loanedDate?.takeIf(String::isNotBlank),
            playCount = playCount.coerceAtLeast(0),
            lastPlayedEpochMs = lastPlayedEpochMs,
            addedAtEpochMs = addedAtEpochMs,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        val trackEntities = tracks.map {
            TrackEntity(
                discNumber = it.discNumber.coerceAtLeast(1),
                trackNumber = it.trackNumber.coerceAtLeast(1),
                trackNumberDisplay = it.trackNumberDisplay.ifBlank { it.trackNumber.toString() },
                title = it.title,
                durationMs = it.durationMs
            )
        }
        val photoEntities = photos
            .filter { it.fileName.isNotBlank() }
            .map {
                CdPhotoEntity(
                    fileName = it.fileName,
                    caption = it.caption,
                    addedAtEpochMs = it.addedAtEpochMs
                )
            }
        return CdWithTracks(entity, trackEntities, photoEntities)
    }
}
