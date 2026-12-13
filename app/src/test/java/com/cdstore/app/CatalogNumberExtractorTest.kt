// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.ui.scanner.CatalogNumberExtractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogNumberExtractorTest {

    @Test
    fun `extractCandidates keeps catalog numbers and drops CD boilerplate noise`() {
        val raw = listOf(
            "COMPACT DISC",
            "DIGITAL AUDIO",
            "STEREO",
            "EK 38112",
            "WPCR-10234",
            "DDD",
            "A"
        )
        val candidates = CatalogNumberExtractor.extractCandidates(raw)
        assertTrue(candidates.contains("EK 38112"))
        assertTrue(candidates.contains("WPCR-10234"))
        assertFalse(candidates.contains("COMPACT DISC"))
        assertFalse(candidates.contains("STEREO"))
        assertFalse(candidates.contains("DDD"))
    }
}
