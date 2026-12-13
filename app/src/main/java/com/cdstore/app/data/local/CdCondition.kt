// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

/**
 * Standard physical media grading scale modeled on the Goldmine / Discogs convention.
 *
 * Used for both disc (`condition`) and packaging/jewel-case (`sleeveCondition`) grades and
 * persisted in Room via [Converters] using the stable enum [name].
 *
 * @property shortLabel Compact abbreviation displayed in badges and lists (e.g., `"VG+"`).
 * @property displayLabel Full human-readable label used in forms and exports.
 */
enum class CdCondition(val shortLabel: String, val displayLabel: String) {
    MINT("M", "Mint (M)"),
    NEAR_MINT("NM", "Near Mint (NM)"),
    VERY_GOOD_PLUS("VG+", "Very Good Plus (VG+)"),
    VERY_GOOD("VG", "Very Good (VG)"),
    GOOD("G", "Good (G)"),
    FAIR("F", "Fair (F)"),
    POOR("P", "Poor (P)"),
    UNSPECIFIED("—", "Unspecified");

    companion object {
        /**
         * Parses a Goldmine/Discogs grade from Room values, CSV imports, or Discogs exports.
         *
         * Attempts exact case-insensitive matches against enum [name], [shortLabel], and
         * [displayLabel] first, then falls back to prefix/alias heuristics (e.g., `"M-"` ->
         * [NEAR_MINT], `"G+"` -> [GOOD], `"Near Mint (NM or M-)"` -> [NEAR_MINT]). Unrecognized
         * or blank inputs safely map to [UNSPECIFIED].
         */
        fun fromString(raw: String?): CdCondition {
            if (raw.isNullOrBlank()) return UNSPECIFIED
            val trimmed = raw.trim()
            entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) ||
                    it.shortLabel.equals(trimmed, ignoreCase = true) ||
                    it.displayLabel.equals(trimmed, ignoreCase = true)
            }?.let { return it }

            val lower = trimmed.lowercase()
            // Order matters: check "very good plus" / "vg+" before "very good" so VG+ isn't
            // prematurely matched as VG, and check "near mint" / "m-" distinctly from "mint".
            return when {
                lower.startsWith("mint") || lower == "m" -> MINT
                lower.startsWith("near mint") || lower.startsWith("nm") || lower == "m-" -> NEAR_MINT
                lower.contains("vg+") || lower.startsWith("very good plus") -> VERY_GOOD_PLUS
                lower.startsWith("very good") || lower == "vg" -> VERY_GOOD
                lower.startsWith("good") || lower == "g+" || lower == "g" -> GOOD
                lower.startsWith("fair") || lower == "f" -> FAIR
                lower.startsWith("poor") || lower == "p" -> POOR
                else -> UNSPECIFIED
            }
        }
    }
}
