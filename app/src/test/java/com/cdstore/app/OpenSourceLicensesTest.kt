// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.ui.about.LicenseCategory
import com.cdstore.app.ui.about.LicenseNoticeEntry
import com.cdstore.app.ui.about.OpenSourceLicensesRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSourceLicensesTest {

    @Test
    fun `parseIndex and filterEntries support categories and search queries`() {
        val sampleJson = """
            {
              "entries": [
                {
                  "id": "app:cdstore-license",
                  "name": "CDStore — Apache License, Version 2.0",
                  "coordinates": "com.cdstore.app",
                  "category": "APP",
                  "licenses": ["Apache-2.0"],
                  "url": "https://www.apache.org/licenses/LICENSE-2.0",
                  "textIds": ["abc123"]
                },
                {
                  "id": "dep:com.squareup.okhttp3:okhttp:4.12.0",
                  "name": "okhttp",
                  "coordinates": "com.squareup.okhttp3:okhttp",
                  "version": "4.12.0",
                  "category": "OPEN_SOURCE",
                  "licenses": ["Apache License 2.0", "MPL 2.0 (Mozilla Public Suffix List)"],
                  "url": "https://www.apache.org/licenses/LICENSE-2.0.txt",
                  "textIds": ["abc123", "psl456"]
                },
                {
                  "id": "dep:com.google.mlkit:barcode-scanning:17.3.0",
                  "name": "barcode-scanning",
                  "coordinates": "com.google.mlkit:barcode-scanning",
                  "version": "17.3.0",
                  "category": "PROPRIETARY_SDK",
                  "licenses": ["ML Kit Terms of Service"],
                  "url": "https://developers.google.com/ml-kit/terms",
                  "textIds": ["mlkit789"]
                }
              ]
            }
        """.trimIndent()

        val entries = OpenSourceLicensesRepository.parseIndex(sampleJson)
        assertEquals(3, entries.size)

        val proprietaryOnly = OpenSourceLicensesRepository.filterEntries(
            entries = entries,
            query = "",
            category = LicenseCategory.PROPRIETARY_SDK
        )
        assertEquals(listOf("barcode-scanning"), proprietaryOnly.map { it.name })

        val mplMatches = OpenSourceLicensesRepository.filterEntries(
            entries = entries,
            query = "MPL 2.0",
            category = LicenseCategory.ALL
        )
        assertEquals(listOf("okhttp"), mplMatches.map { it.name })
    }

    @Test
    fun `parseTexts and resolveFullText combine multiple notices`() {
        val rawMapJson = """{"a1":"Apache 2.0 Text","b2":"Public Suffix List Notice (MPL 2.0)"}"""

        val texts = OpenSourceLicensesRepository.parseTexts(rawMapJson)
        assertEquals(2, texts.size)

        val entry = LicenseNoticeEntry(
            id = "dep:okhttp",
            name = "okhttp",
            textIds = listOf("a1", "b2", "a1")
        )
        val combined = OpenSourceLicensesRepository.resolveFullText(entry, texts)
        assertTrue(combined.contains("Apache 2.0 Text"))
        assertTrue(combined.contains("Public Suffix List Notice (MPL 2.0)"))
        assertEquals(1, combined.split("Apache 2.0 Text").size - 1)
    }
}
