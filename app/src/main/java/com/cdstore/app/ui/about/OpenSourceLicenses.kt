// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.about

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class LicenseCategory(val key: String?, val label: String) {
    ALL(null, "All"),
    APP("APP", "CDStore"),
    OPEN_SOURCE("OPEN_SOURCE", "Libraries"),
    PROPRIETARY_SDK("PROPRIETARY_SDK", "Google SDKs"),
    SDK_BUNDLED("SDK_BUNDLED", "Bundled Notices")
}

@Serializable
data class LicenseBundleIndex(
    val entries: List<LicenseNoticeEntry> = emptyList()
)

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

object OpenSourceLicensesRepository {

    private const val INDEX_ASSET_PATH = "licenses/notices_index.json"
    private const val TEXTS_ASSET_PATH = "licenses/license_texts.json"

    private val json = Json {
        ignoreUnknownKeys = true
    }

    fun parseIndex(rawJson: String): List<LicenseNoticeEntry> {
        if (rawJson.isBlank()) return emptyList()
        return json.decodeFromString(LicenseBundleIndex.serializer(), rawJson).entries
    }

    fun parseTexts(rawJson: String): Map<String, String> {
        if (rawJson.isBlank()) return emptyMap()
        return json.decodeFromString<Map<String, String>>(rawJson)
    }

    suspend fun loadIndex(context: Context): List<LicenseNoticeEntry> = withContext(Dispatchers.IO) {
        context.assets.open(INDEX_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
            parseIndex(reader.readText())
        }
    }

    suspend fun loadTexts(context: Context): Map<String, String> = withContext(Dispatchers.IO) {
        context.assets.open(TEXTS_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
            parseTexts(reader.readText())
        }
    }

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
