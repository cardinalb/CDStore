// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cdstore.app.R
import com.cdstore.app.util.AppInfo
import kotlinx.coroutines.delay

/**
 * Full-screen launch overlay that briefly displays the CDStore logo and build version pill
 * (from [AppInfo.fullVersionLabel]) before fading out into the main collection UI.
 *
 * Automatically invokes [onDismiss] after [displayDurationMs] via [LaunchedEffect], and lets the
 * user dismiss immediately by tapping anywhere on screen (without a touch ripple).
 *
 * @param visible Controls [AnimatedVisibility]; switching to `false` plays a 320 ms fade-out.
 * @param onDismiss Callback triggered either when the display timer elapses or on user tap.
 * @param displayDurationMs How long the overlay stays visible before auto-dismissing.
 */
@Composable
fun AppLaunchVersionOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    displayDurationMs: Long = 1400L
) {
    // Auto-dismiss timer is tied to `visible` so tapping early cancels the pending delay cleanly.
    LaunchedEffect(visible) {
        if (visible) {
            delay(displayDurationMs)
            onDismiss()
        }
    }

    // Fade out smoothly without an enter transition since the overlay starts visible on cold launch.
    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(durationMillis = 320))
    ) {
        val versionLabel = remember { AppInfo.fullVersionLabel() }
        val interactionSource = remember { MutableInteractionSource() }
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = "CDStore $versionLabel. Tap to continue."
                }
                // Suppress ripple indication so tapping anywhere feels like a clean splash skip.
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onDismiss
                ),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Keep the bottom "Tap to continue" hint clear of gesture/system navigation bars.
                    .navigationBarsPadding()
                    .padding(32.dp)
            ) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        tonalElevation = 4.dp,
                        shadowElevation = 6.dp
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_cdstore_logo),
                            contentDescription = "CDStore logo",
                            modifier = Modifier
                                .size(96.dp)
                                .clip(RoundedCornerShape(24.dp))
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "CDStore",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Physical CD Collection Manager",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = versionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                Text(
                    text = "Tap to continue",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                )
            }
        }
    }
}
