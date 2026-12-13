// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.scanner

/**
 * Stateless heuristic parser that extracts likely CD label catalog numbers from raw ML Kit
 * Spine OCR text lines (e.g., `"EK 38112"`, `"CDV 2821"`, `"WPCR-10234"`).
 *
 * Candidates are filtered by length, minimum digit count, boilerplate blocklist, and an
 * alphanumeric token-group regex, then ranked so realistic label codes surface ahead of bare
 * numbers or album titles.
 */
object CatalogNumberExtractor {

    /** Common packaging/edition words printed on CD spines that should never be treated as catalog codes. */
    private val NOISE_WORDS = setOf(
        "COMPACT", "DISC", "DIGITAL", "AUDIO", "STEREO", "MONO",
        "DDD", "ADD", "AAD", "REMASTERED", "EDITION", "DELUXE",
        "RECORDS", "MUSIC", "ENTERTAINMENT", "PRINTED", "MADE"
    )

    /** Matches 1–5 short alphanumeric groups separated by spaces, hyphens, dots, or slashes. */
    private val CATNO_PATTERN = Regex("^[A-Z0-9]{1,8}(?:[\\s\\-./][A-Z0-9]{1,8}){0,4}$")
    private val WHITESPACE_REGEX = Regex("\\s+")
    /** Splits multi-segment spine lines delimited by pipe characters or wide whitespace gaps. */
    private val CHUNK_SPLIT_REGEX = Regex("\\s{2,}|\\|")

    /**
     * Extracts plausible CD spine catalog numbers (e.g. `"EK 38112"`, `"CDV 2821"`, `"WPCR-10234"`)
     * from raw OCR text lines, filtering out common boilerplate labels.
     *
     * @return Up to 6 deduplicated candidates ordered from highest to lowest confidence score.
     */
    fun extractCandidates(rawLines: List<String>): List<String> {
        // LinkedHashMap preserves first-seen tie order while tracking each candidate's best score
        val scored = LinkedHashMap<String, Int>()
        for (line in rawLines) {
            val normalized = line.trim()
                .replace(WHITESPACE_REGEX, " ")
                .uppercase()
            if (normalized.length !in 4..26) continue

            // Evaluate the whole normalized line plus pipe/wide-space sub-chunks on longer spine lines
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
                // Require at least 2 digits to reject plain artist/title words and single-digit volume markers
                if (digitCount < 2) continue
                if (candidate in NOISE_WORDS) continue
                if (!CATNO_PATTERN.matches(candidate)) continue

                // Score candidates to prefer structured alphanumeric catalog codes over bare numbers
                var score = 0
                // Strongest signal: short label prefix (1..8 letters) paired with numeric catalog sequence
                if (letterCount in 1..8 && digitCount >= 2) score += 10
                // Explicit separator between prefix and number (e.g., "EK 38112", "WPCR-10234")
                if (candidate.contains('-') || candidate.contains(' ')) score += 3
                // Typical catalog number digit length (3..7 digits)
                if (digitCount in 3..7) score += 4
                // Compact overall length sweet spot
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
