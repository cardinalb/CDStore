// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.AppThemeMode
import com.cdstore.app.util.PriceUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class PriceUtilsTest {

    @After
    fun tearDown() {
        PriceUtils.setDefaultCurrency(AppCurrency.GBP)
    }

    @Test
    fun `parsePrice handles currency symbols, commas, and rounding`() {
        assertEquals(12.99, PriceUtils.parsePrice("12.99")!!, 0.001)
        assertEquals(12.99, PriceUtils.parsePrice("$12.99")!!, 0.001)
        assertEquals(8.50, PriceUtils.parsePrice("£8.5")!!, 0.001)
        assertEquals(1250.75, PriceUtils.parsePrice("€1,250.75")!!, 0.001)
        assertEquals(10.00, PriceUtils.parsePrice("10")!!, 0.001)
        assertEquals(0.00, PriceUtils.parsePrice("0")!!, 0.001)
        assertNull(PriceUtils.parsePrice(""))
        assertNull(PriceUtils.parsePrice("   "))
        assertNull(PriceUtils.parsePrice("-5.00"))
        assertNull(PriceUtils.parsePrice("abc"))
    }

    @Test
    fun `filterDecimalInput restricts to valid decimal input with 2 decimal places`() {
        assertEquals("12.99", PriceUtils.filterDecimalInput("12.999"))
        assertEquals("0.5", PriceUtils.filterDecimalInput(".5"))
        assertEquals("14.25", PriceUtils.filterDecimalInput("$14.2.5"))
        assertEquals("", PriceUtils.filterDecimalInput("abc"))
    }

    @Test
    fun `formatCurrency supports GBP default and switching currencies`() {
        assertEquals("12.99", PriceUtils.formatForInput(12.99))
        assertEquals("9.50", PriceUtils.formatForInput(9.5))
        assertEquals("", PriceUtils.formatForInput(null))
        assertEquals("£", PriceUtils.currencySymbol())
        assertEquals("£12.99", PriceUtils.formatCurrency(12.99))
        assertEquals("€1,250.50", PriceUtils.formatCurrency(1250.5, AppCurrency.EUR))
        assertEquals("¥1,500", PriceUtils.formatCurrency(1500.0, AppCurrency.JPY))
        assertEquals("$12.99", PriceUtils.formatCurrency(12.99, Locale.US))

        PriceUtils.setDefaultCurrency(AppCurrency.USD)
        assertEquals("$", PriceUtils.currencySymbol())
        assertEquals("$19.99", PriceUtils.formatCurrency(19.99))
    }

    @Test
    fun `theme mode and currency enum fallbacks resolve safely`() {
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromName("DARK"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromName("unknown"))
        assertEquals(AppCurrency.EUR, AppCurrency.fromCode("eur"))
        assertEquals(AppCurrency.GBP, AppCurrency.fromCode(null))
    }
}
