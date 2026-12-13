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

object PriceUtils {

    @Volatile
    private var defaultCurrency: AppCurrency = AppCurrency.GBP

    private val NON_PRICE_CHARS_REGEX = Regex("[^0-9.,-]")

    private val twoDecimalFormatter = ThreadLocal.withInitial {
        DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.UK))
    }

    private val zeroDecimalFormatter = ThreadLocal.withInitial {
        DecimalFormat("#,##0", DecimalFormatSymbols(Locale.UK))
    }

    fun getDefaultCurrency(): AppCurrency = defaultCurrency

    fun setDefaultCurrency(currency: AppCurrency) {
        defaultCurrency = currency
    }

    fun currencySymbol(currency: AppCurrency = defaultCurrency): String {
        return currency.symbol
    }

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

    fun formatCurrency(amount: Double?, locale: Locale): String {
        if (amount == null || amount.isNaN() || amount.isInfinite()) return ""
        return try {
            NumberFormat.getCurrencyInstance(locale).format(amount)
        } catch (_: Exception) {
            formatCurrency(amount, defaultCurrency)
        }
    }

    fun formatForInput(amount: Double?): String {
        if (amount == null || amount.isNaN() || amount.isInfinite()) return ""
        return String.format(Locale.US, "%.2f", amount)
    }

    /**
     * Parses a user-entered or CSV price string (e.g., "£12.99", "$9.50", "€1,250.75")
     * into a non-negative Double rounded to 2 decimal places.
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
     * Filters live keyboard input to allow digits and at most one decimal point with up to 2 decimals.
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
