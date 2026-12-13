// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

object BarcodeUtils {

    private val WHITESPACE_AND_DASHES_REGEX = Regex("[\\s-]+")
    private val LEADING_YEAR_REGEX = Regex("^(\\d{4})")

    /**
     * Strips whitespace and common formatting dashes from a raw barcode string.
     */
    fun sanitize(raw: String): String {
        return raw.trim().replace(WHITESPACE_AND_DASHES_REGEX, "")
    }

    /**
     * Produces a canonical string for duplicate comparison so equivalent
     * UPC-A (12 digits) and EAN-13 (leading-zero 13 digits) match reliably.
     */
    fun normalizeForComparison(raw: String): String {
        val cleaned = sanitize(raw)
        if (cleaned.isEmpty()) return ""
        val digitsOnly = cleaned.filter { it.isDigit() }
        if (digitsOnly.isNotEmpty() && digitsOnly.length == cleaned.length) {
            val trimmed = digitsOnly.trimStart('0')
            return trimmed.ifEmpty { "0" }
        }
        return cleaned.lowercase()
    }

    /**
     * Builds ordered barcode variants to query against MusicBrainz, handling
     * common UPC-A <-> EAN-13 leading-zero differences.
     */
    fun buildMusicBrainzCandidates(raw: String): List<String> {
        val cleaned = sanitize(raw)
        if (cleaned.isEmpty()) return emptyList()

        val candidates = linkedSetOf<String>()
        candidates.add(cleaned)

        val digitsOnly = cleaned.filter { it.isDigit() }
        if (digitsOnly.isNotEmpty() && digitsOnly.length == cleaned.length) {
            when (digitsOnly.length) {
                12 -> {
                    // UPC-A -> also check EAN-13 with leading zero
                    candidates.add("0$digitsOnly")
                }
                13 -> {
                    if (digitsOnly.startsWith("0")) {
                        // EAN-13 starting with 0 -> also check 12-digit UPC-A
                        candidates.add(digitsOnly.drop(1))
                    }
                }
                11 -> {
                    // Sometimes leading zero was stripped from UPC-A
                    candidates.add("0$digitsOnly")
                    candidates.add("00$digitsOnly")
                }
            }
            val stripped = digitsOnly.trimStart('0')
            if (stripped.length in 10..12 && stripped != digitsOnly) {
                candidates.add(stripped)
            }
        }
        return candidates.toList()
    }

    /**
     * Formats milliseconds as M:SS or H:MM:SS.
     */
    fun formatDuration(durationMs: Long?): String {
        if (durationMs == null || durationMs <= 0L) return "—"
        val totalSeconds = (durationMs + 500L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /**
     * Parses a duration like "3:45" or "1:02:05" into milliseconds.
     */
    fun parseDurationMs(input: String?): Long? {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "—") return null
        val parts = trimmed.split(":")
        return try {
            when (parts.size) {
                2 -> {
                    val minutes = parts[0].toLong()
                    val seconds = parts[1].toLong()
                    if (minutes < 0 || seconds !in 0..59) null
                    else (minutes * 60L + seconds) * 1000L
                }
                3 -> {
                    val hours = parts[0].toLong()
                    val minutes = parts[1].toLong()
                    val seconds = parts[2].toLong()
                    if (hours < 0 || minutes !in 0..59 || seconds !in 0..59) null
                    else (hours * 3600L + minutes * 60L + seconds) * 1000L
                }
                else -> null
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    fun extractYear(dateString: String?): Int? {
        if (dateString.isNullOrBlank()) return null
        val match = LEADING_YEAR_REGEX.find(dateString.trim()) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 1900..2100 }
    }
}
