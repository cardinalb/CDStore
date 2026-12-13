// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

/**
 * Standard physical media grading scale (Goldmine / Discogs style).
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
        fun fromString(raw: String?): CdCondition {
            if (raw.isNullOrBlank()) return UNSPECIFIED
            val trimmed = raw.trim()
            entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) ||
                    it.shortLabel.equals(trimmed, ignoreCase = true) ||
                    it.displayLabel.equals(trimmed, ignoreCase = true)
            }?.let { return it }

            val lower = trimmed.lowercase()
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
