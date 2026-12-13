// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.scanner

object CatalogNumberExtractor {

    private val NOISE_WORDS = setOf(
        "COMPACT", "DISC", "DIGITAL", "AUDIO", "STEREO", "MONO",
        "DDD", "ADD", "AAD", "REMASTERED", "EDITION", "DELUXE",
        "RECORDS", "MUSIC", "ENTERTAINMENT", "PRINTED", "MADE"
    )

    private val CATNO_PATTERN = Regex("^[A-Z0-9]{1,8}(?:[\\s\\-./][A-Z0-9]{1,8}){0,4}$")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CHUNK_SPLIT_REGEX = Regex("\\s{2,}|\\|")

    /**
     * Extracts plausible CD spine catalog numbers (e.g. "EK 38112", "CDV 2821", "WPCR-10234")
     * from raw OCR text lines, filtering out common boilerplate labels.
     */
    fun extractCandidates(rawLines: List<String>): List<String> {
        val scored = LinkedHashMap<String, Int>()
        for (line in rawLines) {
            val normalized = line.trim()
                .replace(WHITESPACE_REGEX, " ")
                .uppercase()
            if (normalized.length !in 4..26) continue

            // Consider whole line plus whitespace-split sub-chunks if line is long
            val slices = buildList {
                add(normalized)
                if (normalized.contains("  ") || normalized.length > 18) {
                    normalized.split(CHUNK_SPLIT_REGEX).forEach { add(it.trim()) }
                }
            }

            for (candidate in slices) {
                if (candidate.length !in 4..22) continue
                val digitCount = candidate.count { it.isDigit() }
                val letterCount = candidate.count { it.isLetter() }
                if (digitCount < 2) continue
                if (candidate in NOISE_WORDS) continue
                if (!CATNO_PATTERN.matches(candidate)) continue

                // Prefer alphanumeric catalog codes (letters + digits) over pure numbers
                var score = 0
                if (letterCount in 1..8 && digitCount >= 2) score += 10
                if (candidate.contains('-') || candidate.contains(' ')) score += 3
                if (digitCount in 3..7) score += 4
                if (candidate.length in 5..14) score += 2
                val prev = scored[candidate] ?: -1
                if (score > prev) {
                    scored[candidate] = score
                }
            }
        }
        return scored.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(6)
    }
}
