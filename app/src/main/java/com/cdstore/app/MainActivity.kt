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

class MainActivity : ComponentActivity() {

    private var pendingShortcutAction by mutableStateOf<String?>(null)
    private var pendingOpenCdId by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                var showLaunchOverlay by rememberSaveable {
                    mutableStateOf(pendingShortcutAction == null && pendingOpenCdId == null)
                }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingShortcutAction = extractShortcutAction(intent)
        pendingOpenCdId = extractOpenCdId(intent)
    }

    private fun extractShortcutAction(intent: Intent?): String? {
        return when (intent?.action) {
            ACTION_SCAN, ACTION_SEARCH, ACTION_RANDOM -> intent.action
            else -> null
        }
    }

    private fun extractOpenCdId(intent: Intent?): Long? {
        if (intent?.action != ACTION_OPEN_CD) return null
        return intent.getLongExtra(EXTRA_CD_ID, -1L).takeIf { it > 0L }
    }

    companion object {
        const val ACTION_SCAN = "com.cdstore.app.ACTION_SCAN"
        const val ACTION_SEARCH = "com.cdstore.app.ACTION_SEARCH"
        const val ACTION_RANDOM = "com.cdstore.app.ACTION_RANDOM"
        const val ACTION_OPEN_CD = "com.cdstore.app.ACTION_OPEN_CD"
        const val EXTRA_CD_ID = "extra_cd_id"
    }
}
