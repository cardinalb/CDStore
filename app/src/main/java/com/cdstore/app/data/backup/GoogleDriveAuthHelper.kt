// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.backup

import android.app.Activity
import android.content.Intent
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope

sealed interface DriveAuthOutcome {
    data class TokenReady(val accessToken: String) : DriveAuthOutcome
    data class NeedsConsent(val intentSenderRequest: IntentSenderRequest) : DriveAuthOutcome
    data class Failed(val message: String, val isDeveloperConfigError: Boolean = false) : DriveAuthOutcome
}

object GoogleDriveAuthHelper {

    fun requestDriveAuthorization(
        activity: Activity,
        onResult: (DriveAuthOutcome) -> Unit
    ) {
        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(listOf(Scope(GoogleDriveSyncClient.DRIVE_FILE_SCOPE)))
            .build()

        Identity.getAuthorizationClient(activity)
            .authorize(request)
            .addOnSuccessListener { authResult ->
                if (authResult.hasResolution()) {
                    val pendingIntent = authResult.pendingIntent
                    if (pendingIntent != null) {
                        val senderRequest = IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                        onResult(DriveAuthOutcome.NeedsConsent(senderRequest))
                    } else {
                        onResult(DriveAuthOutcome.Failed("Unable to launch Google account consent screen."))
                    }
                } else {
                    val token = authResult.accessToken
                    if (!token.isNullOrBlank()) {
                        onResult(DriveAuthOutcome.TokenReady(token))
                    } else {
                        onResult(DriveAuthOutcome.Failed("Google Play Services did not return an access token."))
                    }
                }
            }
            .addOnFailureListener { error ->
                onResult(mapAuthException(error))
            }
    }

    fun extractTokenFromConsentResult(
        activity: Activity,
        data: Intent?
    ): DriveAuthOutcome {
        return try {
            val authResult = Identity.getAuthorizationClient(activity)
                .getAuthorizationResultFromIntent(data)
            val token = authResult.accessToken
            if (!token.isNullOrBlank()) {
                DriveAuthOutcome.TokenReady(token)
            } else {
                DriveAuthOutcome.Failed("Google Drive permission was not granted.")
            }
        } catch (e: Exception) {
            mapAuthException(e)
        }
    }

    private fun mapAuthException(error: Exception): DriveAuthOutcome {
        val apiException = error as? ApiException
        val code = apiException?.statusCode
        return when (code) {
            CommonStatusCodes.DEVELOPER_ERROR -> DriveAuthOutcome.Failed(
                message = "Direct Google Drive API needs a one-time OAuth Client ID registered in Google Cloud Console for com.cdstore.app (see Setup Guide below) — or use 'Save / Share Full ZIP to Google Drive' right now with zero setup.",
                isDeveloperConfigError = true
            )
            CommonStatusCodes.SIGN_IN_REQUIRED -> DriveAuthOutcome.Failed(
                message = "No active Google account found on this phone. Sign in to Google in Android Settings first."
            )
            CommonStatusCodes.NETWORK_ERROR -> DriveAuthOutcome.Failed(
                message = "Network error while contacting Google Play Services. Check your internet connection."
            )
            CommonStatusCodes.CANCELED -> DriveAuthOutcome.Failed(
                message = "Google Drive sign-in was cancelled."
            )
            else -> DriveAuthOutcome.Failed(
                message = "Google Drive sign-in failed${code?.let { " (code $it)" }.orEmpty()}: ${error.localizedMessage ?: "Unknown error"}. You can also use the Full ZIP upload option below.",
                isDeveloperConfigError = code == 10 || code == 16
            )
        }
    }
}
