// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.about

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Filter categories shown in [OpenSourceLicensesScreen], mapped to the `category`
 * discriminator strings emitted at build time by `GenerateThirdPartyLicensesTask`.
 *
 * @property key Serialized category value in `notices_index.json`, or `null` for [ALL].
 * @property label Human-readable label rendered on filter chips.
 */
enum class LicenseCategory(val key: String?, val label: String) {
    ALL(null, "All"),
    APP("APP", "CDStore"),
    OPEN_SOURCE("OPEN_SOURCE", "Libraries"),
    PROPRIETARY_SDK("PROPRIETARY_SDK", "Google SDKs"),
    SDK_BUNDLED("SDK_BUNDLED", "Bundled Notices")
}

/**
 * Root JSON envelope for `assets/licenses/notices_index.json`, generated at build time.
 */
@Serializable
data class LicenseBundleIndex(
    val entries: List<LicenseNoticeEntry> = emptyList()
)

/**
 * Metadata for a single app, library, proprietary SDK, or bundled third-party notice.
 *
 * Full license bodies are stored separately in `assets/licenses/license_texts.json` and
 * referenced by content hash via [textIds] to avoid duplicating shared license texts
 * (such as Apache 2.0) across every dependency.
 */
@Serializable
data class LicenseNoticeEntry(
    val id: String,
    val name: String,
    val coordinates: String? = null,
    val version: String? = null,
    val category: String = "OPEN_SOURCE",
    val licenses: List<String> = emptyList(),
    val url: String? = null,
    val textIds: List<String> = emptyList()
)

/**
 * Loads, filters, and resolves build-generated third-party license notices from APK assets.
 *
 * Assets are split into two files so the UI can load the lightweight metadata index
 * immediately and defer reading the larger deduplicated license text pool until the user
 * actually inspects an entry's full notice.
 */
object OpenSourceLicensesRepository {

    private const val INDEX_ASSET_PATH = "licenses/notices_index.json"
    private const val TEXTS_ASSET_PATH = "licenses/license_texts.json"

    // Tolerate future metadata fields emitted by the Gradle license generator.
    private val json = Json {
        ignoreUnknownKeys = true
    }

    /** Parses raw `notices_index.json` text into metadata entries; returns empty on blank input. */
    fun parseIndex(rawJson: String): List<LicenseNoticeEntry> {
        if (rawJson.isBlank()) return emptyList()
        return json.decodeFromString(LicenseBundleIndex.serializer(), rawJson).entries
    }

    /** Parses raw `license_texts.json` into a `textId -> fullText` lookup map. */
    fun parseTexts(rawJson: String): Map<String, String> {
        if (rawJson.isBlank()) return emptyMap()
        return json.decodeFromString<Map<String, String>>(rawJson)
    }

    /** Reads and parses the license metadata index from APK assets on [Dispatchers.IO]. */
    suspend fun loadIndex(context: Context): List<LicenseNoticeEntry> = withContext(Dispatchers.IO) {
        context.assets.open(INDEX_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
            parseIndex(reader.readText())
        }
    }

    /** Reads and parses the deduplicated license body pool from APK assets on [Dispatchers.IO]. */
    suspend fun loadTexts(context: Context): Map<String, String> = withContext(Dispatchers.IO) {
        context.assets.open(TEXTS_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
            parseTexts(reader.readText())
        }
    }

    /**
     * Filters [entries] by [category] and a case-insensitive substring [query] matched against
     * display name, Maven coordinates, and license labels.
     */
    fun filterEntries(
        entries: List<LicenseNoticeEntry>,
        query: String,
        category: LicenseCategory
    ): List<LicenseNoticeEntry> {
        val trimmed = query.trim()
        return entries.filter { entry ->
            val matchesCategory = category.key == null || entry.category == category.key
            if (!matchesCategory) return@filter false
            if (trimmed.isEmpty()) return@filter true
            entry.name.contains(trimmed, ignoreCase = true) ||
                (entry.coordinates?.contains(trimmed, ignoreCase = true) == true) ||
                entry.licenses.any { it.contains(trimmed, ignoreCase = true) }
        }
    }

    /**
     * Resolves all non-blank, deduplicated license bodies referenced by [entry] from [texts],
     * joining multi-notice entries with a visual divider rule.
     */
    fun resolveFullText(
        entry: LicenseNoticeEntry,
        texts: Map<String, String>
    ): String {
        val parts = entry.textIds
            .mapNotNull { texts[it]?.takeIf(String::isNotBlank) }
            .distinct()
        if (parts.isEmpty()) {
            return "License text unavailable."
        }
        return parts.joinToString("\n\n${"─".repeat(40)}\n\n")
    }
}
