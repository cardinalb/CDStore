// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.AppThemeMode

// Fallback Material 3 brand palettes used when Material You dynamic color is off or unsupported.
private val LightColors = lightColorScheme(
    primary = Color(0xFF2B4593),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE1FF),
    onPrimaryContainer = Color(0xFF001551),
    secondary = Color(0xFF006874),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF97F0FF),
    onSecondaryContainer = Color(0xFF001F24),
    tertiary = Color(0xFF8B5000),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCBE),
    onTertiaryContainer = Color(0xFF2C1600),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF191B23),
    surface = Color(0xFFF9F9FF),
    onSurface = Color(0xFF191B23),
    surfaceVariant = Color(0xFFE2E2EE),
    onSurfaceVariant = Color(0xFF454650),
    outline = Color(0xFF767681),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB5C4FF),
    onPrimary = Color(0xFF00277D),
    primaryContainer = Color(0xFF102D7A),
    onPrimaryContainer = Color(0xFFDCE1FF),
    secondary = Color(0xFF4FD8EB),
    onSecondary = Color(0xFF00363D),
    secondaryContainer = Color(0xFF004F58),
    onSecondaryContainer = Color(0xFF97F0FF),
    tertiary = Color(0xFFFFB870),
    onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF693C00),
    onTertiaryContainer = Color(0xFFFFDCBE),
    background = Color(0xFF11131B),
    onBackground = Color(0xFFE2E2EC),
    surface = Color(0xFF11131B),
    onSurface = Color(0xFFE2E2EC),
    surfaceVariant = Color(0xFF454650),
    onSurfaceVariant = Color(0xFFC6C5D2),
    outline = Color(0xFF90909C),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

/** Fixed semantic amber used for star ratings across both light/dark and dynamic themes. */
val StarAmber = Color(0xFFF59E0B)

/**
 * Provides the user's selected display currency ([AppCurrency]) down the Compose hierarchy
 * so price labels stay reactive without plumbing currency through every composable signature.
 */
val LocalAppCurrency = compositionLocalOf { AppCurrency.GBP }

/**
 * Top-level Material 3 theme wrapper for CDStore.
 *
 * Resolves [themeMode] against system dark mode, opts into Material You wallpaper-derived
 * dynamic color on Android 12+ (`API 31+`) when [dynamicColor] is enabled, and publishes
 * [currency] via [LocalAppCurrency].
 */
@Composable
fun CdStoreTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    currency: AppCurrency = AppCurrency.GBP,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }

    val colorScheme = when {
        // Material You dynamic color APIs require Android 12 (API 31) or higher.
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    CompositionLocalProvider(LocalAppCurrency provides currency) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
