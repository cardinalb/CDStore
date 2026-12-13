// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Date parsing and UTC epoch-millisecond conversion utilities used across user date pickers,
 * persisted ISO-8601 date strings, and CSV/backup imports.
 */
object DateUtils {

    // Ordered fallback patterns tried after strict ISO-8601 (`yyyy-MM-dd`).
    // Day-first formats precede `MM/dd/yyyy` so ambiguous slash dates favor UK/international order.
    private val FALLBACK_FORMATS = listOf(
        DateTimeFormatter.ofPattern("dd/MM/yyyy"),
        DateTimeFormatter.ofPattern("d/M/yyyy"),
        DateTimeFormatter.ofPattern("MM/dd/yyyy"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd")
    )

    /**
     * Parses an ISO-8601 (`yyyy-MM-dd`) or common slash-delimited date string into a [LocalDate].
     *
     * @return The parsed [LocalDate], or `null` if [raw] is blank or matches no supported format.
     */
    fun parseFlexibleLocalDate(raw: String?): LocalDate? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        try {
            return LocalDate.parse(clean)
        } catch (_: Exception) {
        }
        for (fmt in FALLBACK_FORMATS) {
            try {
                return LocalDate.parse(clean, fmt)
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * Converts UTC epoch milliseconds (such as Material 3 `DatePicker` selections) to an
     * ISO-8601 `yyyy-MM-dd` string using [ZoneOffset.UTC] to avoid local-timezone day shifts.
     */
    fun isoDateFromUtcMillis(millis: Long): String {
        return Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()
    }

    /**
     * Parses [raw] via [parseFlexibleLocalDate] and returns UTC midnight epoch milliseconds,
     * matching the representation expected by Material 3 `DatePickerState`.
     */
    fun utcMillisFromIsoDate(raw: String?): Long? {
        return parseFlexibleLocalDate(raw)
            ?.atStartOfDay(ZoneOffset.UTC)
            ?.toInstant()
            ?.toEpochMilli()
    }
}
