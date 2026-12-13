// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cdstore.app.data.local.AppThemeMode
import com.cdstore.app.ui.components.AppLaunchVersionOverlay
import com.cdstore.app.ui.navigation.CdStoreNavGraph
import com.cdstore.app.ui.theme.CdStoreTheme

/**
 * Single-Activity entry point (`launchMode="singleTop"`) hosting the Compose UI tree.
 *
 * Responsibilities:
 * - Configures edge-to-edge rendering and dynamically updates status/navigation bar icon contrast
 *   when the user switches between light, dark, and system themes.
 * - Bridges cold-start ([onCreate]) and warm-start ([onNewIntent]) intents from launcher shortcuts
 *   (`res/xml/shortcuts.xml`) and the home-screen widget into one-shot Compose navigation events.
 * - Suppresses the launch version overlay whenever the user deep-links directly into a task.
 */
class MainActivity : ComponentActivity() {

    // One-shot Compose state holders consumed by CdStoreNavGraph once navigation is dispatched.
    private var pendingShortcutAction by mutableStateOf<String?>(null)
    private var pendingOpenCdId by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dismiss the Android 12+ system splash immediately so Compose (and our version overlay
        // or deep-link destination) takes over without a redundant exit animation.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashScreenView ->
                splashScreenView.remove()
            }
        }
        enableEdgeToEdge()
        pendingShortcutAction = extractShortcutAction(intent)
        pendingOpenCdId = extractOpenCdId(intent)
        val app = application as CdStoreApplication
        setContent {
            val appearance by app.appPreferences.appearanceSettings.collectAsStateWithLifecycle()
            val darkTheme = when (appearance.themeMode) {
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }
            // Re-apply transparent system bars whenever the resolved dark-mode state changes
            // so status/navigation bar icons maintain readable contrast.
            LaunchedEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }
            CdStoreTheme(
                themeMode = appearance.themeMode,
                dynamicColor = appearance.dynamicColor,
                currency = appearance.currency
            ) {
                // Skip the launch version overlay when entering via a shortcut or widget deep-link,
                // and remember dismissal across configuration changes.
                var showLaunchOverlay by rememberSaveable {
                    mutableStateOf(pendingShortcutAction == null && pendingOpenCdId == null)
                }
                // Hide the overlay immediately if a warm deep-link arrives while it is still visible.
                LaunchedEffect(pendingShortcutAction, pendingOpenCdId) {
                    if (pendingShortcutAction != null || pendingOpenCdId != null) {
                        showLaunchOverlay = false
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    CdStoreNavGraph(
                        app = app,
                        shortcutAction = pendingShortcutAction,
                        onConsumeShortcutAction = { pendingShortcutAction = null },
                        openCdId = pendingOpenCdId,
                        onConsumeOpenCdId = { pendingOpenCdId = null }
                    )
                    AppLaunchVersionOverlay(
                        visible = showLaunchOverlay,
                        onDismiss = { showLaunchOverlay = false }
                    )
                }
            }
        }
    }

    /**
     * Handles warm-start launches when this `singleTop` activity is already at the top of the
     * task stack (e.g., tapping a home-screen widget or launcher shortcut while the app is open).
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Update the cached Activity intent so configuration changes see the latest intent.
        setIntent(intent)
        pendingShortcutAction = extractShortcutAction(intent)
        pendingOpenCdId = extractOpenCdId(intent)
    }

    /** Allow-lists recognized launcher shortcut actions and ignores unrelated intents. */
    private fun extractShortcutAction(intent: Intent?): String? {
        return when (intent?.action) {
            ACTION_SCAN, ACTION_SEARCH, ACTION_RANDOM -> intent.action
            else -> null
        }
    }

    /** Extracts a validated positive CD primary key from a widget [ACTION_OPEN_CD] intent. */
    private fun extractOpenCdId(intent: Intent?): Long? {
        if (intent?.action != ACTION_OPEN_CD) return null
        return intent.getLongExtra(EXTRA_CD_ID, -1L).takeIf { it > 0L }
    }

    /** Intent action and extra constants shared with `res/xml/shortcuts.xml` and the App Widget. */
    companion object {
        const val ACTION_SCAN = "com.cdstore.app.ACTION_SCAN"
        const val ACTION_SEARCH = "com.cdstore.app.ACTION_SEARCH"
        const val ACTION_RANDOM = "com.cdstore.app.ACTION_RANDOM"
        const val ACTION_OPEN_CD = "com.cdstore.app.ACTION_OPEN_CD"
        const val EXTRA_CD_ID = "extra_cd_id"
    }
}
