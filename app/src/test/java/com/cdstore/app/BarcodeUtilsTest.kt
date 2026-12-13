// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.remote.BarcodeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeUtilsTest {

    @Test
    fun `sanitize strips whitespace and dashes`() {
        assertEquals("074643811220", BarcodeUtils.sanitize(" 07464-38112 20 "))
    }

    @Test
    fun `normalizeForComparison equates UPC-A and leading-zero EAN-13`() {
        val upcA = BarcodeUtils.normalizeForComparison("074643811220")
        val ean13 = BarcodeUtils.normalizeForComparison("0074643811220")
        assertEquals("74643811220", upcA)
        assertEquals(upcA, ean13)
    }

    @Test
    fun `buildMusicBrainzCandidates generates EAN-13 from 12-digit UPC-A`() {
        val candidates = BarcodeUtils.buildMusicBrainzCandidates("074643811220")
        assertTrue(candidates.contains("074643811220"))
        assertTrue(candidates.contains("0074643811220"))
        assertTrue(candidates.contains("74643811220"))
    }

    @Test
    fun `buildMusicBrainzCandidates generates UPC-A from leading-zero EAN-13`() {
        val candidates = BarcodeUtils.buildMusicBrainzCandidates("0724384260927")
        assertTrue(candidates.contains("0724384260927"))
        assertTrue(candidates.contains("724384260927"))
    }

    @Test
    fun `formatDuration and parseDurationMs round-trip minutes and hours`() {
        assertEquals("3:45", BarcodeUtils.formatDuration(225_000L))
        assertEquals("1:02:05", BarcodeUtils.formatDuration(3_725_000L))
        assertEquals("—", BarcodeUtils.formatDuration(null))
        assertEquals("—", BarcodeUtils.formatDuration(0L))

        assertEquals(225_000L, BarcodeUtils.parseDurationMs("3:45"))
        assertEquals(3_725_000L, BarcodeUtils.parseDurationMs("1:02:05"))
        assertNull(BarcodeUtils.parseDurationMs("invalid"))
        assertNull(BarcodeUtils.parseDurationMs("3:75"))
    }

    @Test
    fun `extractYear parses full and partial ISO dates`() {
        assertEquals(1997, BarcodeUtils.extractYear("1997-06-16"))
        assertEquals(1982, BarcodeUtils.extractYear("1982-11"))
        assertEquals(2001, BarcodeUtils.extractYear("2001"))
        assertNull(BarcodeUtils.extractYear(""))
        assertNull(BarcodeUtils.extractYear(null))
    }
}
