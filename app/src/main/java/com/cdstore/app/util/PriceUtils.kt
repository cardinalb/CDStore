// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import com.cdstore.app.data.local.AppCurrency
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale

/**
 * Thread-safe currency formatting, tolerant price parsing (for user forms and CSV imports),
 * and live decimal keyboard input filtering.
 */
object PriceUtils {

    // Process-wide fallback currency synchronized with AppPreferences for callers outside Compose.
    @Volatile
    private var defaultCurrency: AppCurrency = AppCurrency.GBP

    private val NON_PRICE_CHARS_REGEX = Regex("[^0-9.,-]")

    // DecimalFormat is not thread-safe; ThreadLocal avoids contention across UI and IO threads.
    // Locale.UK symbols are pinned so `.` decimal and `,` grouping remain consistent everywhere.
    private val twoDecimalFormatter = ThreadLocal.withInitial {
        DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.UK))
    }

    private val zeroDecimalFormatter = ThreadLocal.withInitial {
        DecimalFormat("#,##0", DecimalFormatSymbols(Locale.UK))
    }

    /** Returns the process-wide default currency used when callers omit an explicit [AppCurrency]. */
    fun getDefaultCurrency(): AppCurrency = defaultCurrency

    /** Updates the process-wide default currency (called when appearance preferences load/change). */
    fun setDefaultCurrency(currency: AppCurrency) {
        defaultCurrency = currency
    }

    /** Returns the display symbol (e.g., `£`, `$`, `€`, `¥`) for [currency]. */
    fun currencySymbol(currency: AppCurrency = defaultCurrency): String {
        return currency.symbol
    }

    /**
     * Formats [amount] with [currency]'s symbol and configured decimal precision (0 decimals for
     * currencies such as JPY, 2 decimals otherwise), placing any minus sign before the symbol.
     *
     * @return Formatted string (e.g., `£12.99`, `-£5.00`), or `""` for `null`/`NaN`/infinite inputs.
     */
    fun formatCurrency(amount: Double?, currency: AppCurrency = defaultCurrency): String {
        if (amount == null || amount.isNaN() || amount.isInfinite()) return ""
        val formatter = if (currency.decimalPlaces == 0) {
            zeroDecimalFormatter.get()!!
        } else {
            twoDecimalFormatter.get()!!
        }
        val formattedNumber = formatter.format(kotlin.math.abs(amount))
        val sign = if (amount < 0) "-" else ""
        return "$sign${currency.symbol}$formattedNumber"
    }

    /**
     * Formats [amount] using Java's locale-specific currency formatter, falling back to
     * [defaultCurrency] if [NumberFormat] throws for an unsupported locale.
     */
    fun formatCurrency(amount: Double?, locale: Locale): String {
        if (amount == null || amount.isNaN() || amount.isInfinite()) return ""
        return try {
            NumberFormat.getCurrencyInstance(locale).format(amount)
        } catch (_: Exception) {
            formatCurrency(amount, defaultCurrency)
        }
    }

    /**
     * Formats [amount] as a plain 2-decimal numeric string with a `.` separator (`Locale.US`)
     * suitable for pre-populating editable price fields.
     */
    fun formatForInput(amount: Double?): String {
        if (amount == null || amount.isNaN() || amount.isInfinite()) return ""
        return String.format(Locale.US, "%.2f", amount)
    }

    /**
     * Parses a user-entered or CSV price string (e.g., "£12.99", "$9.50", "€1,250.75")
     * into a non-negative Double rounded to 2 decimal places, or `null` if invalid/negative.
     *
     * Strips currency symbols/whitespace and thousands commas, then rounds via [BigDecimal]
     * (`HALF_UP`) to avoid binary floating-point representation drift.
     */
    fun parsePrice(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(NON_PRICE_CHARS_REGEX, "")
            .replace(",", "")
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "-") return null
        return try {
            val bd = BigDecimal(cleaned).setScale(2, RoundingMode.HALF_UP)
            if (bd < BigDecimal.ZERO) null else bd.toDouble()
        } catch (_: NumberFormatException) {
            null
        }
    }

    /**
     * Filters live keyboard input to allow up to 7 integer digits and at most one decimal point
     * with up to 2 fractional digits. Leading `.` is normalized to `0.`.
     */
    fun filterDecimalInput(raw: String): String {
        val sb = StringBuilder()
        var dotSeen = false
        var decimalsAfterDot = 0
        for (ch in raw) {
            when {
                ch.isDigit() -> {
                    if (dotSeen) {
                        if (decimalsAfterDot < 2) {
                            sb.append(ch)
                            decimalsAfterDot++
                        }
                    } else if (sb.length < 7) {
                        sb.append(ch)
                    }
                }
                ch == '.' && !dotSeen -> {
                    if (sb.isEmpty()) sb.append('0')
                    sb.append('.')
                    dotSeen = true
                }
            }
        }
        return sb.toString()
    }
}
