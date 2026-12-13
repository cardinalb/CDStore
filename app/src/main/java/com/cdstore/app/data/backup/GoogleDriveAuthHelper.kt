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

/**
 * Result of an interactive Google Drive OAuth authorization request via Google Play Services.
 */
sealed interface DriveAuthOutcome {
    /** An OAuth bearer token for `drive.file` is ready for immediate API calls. */
    data class TokenReady(val accessToken: String) : DriveAuthOutcome

    /** First-time or revoked authorization requires launching Play Services' consent UI via Activity Result API. */
    data class NeedsConsent(val intentSenderRequest: IntentSenderRequest) : DriveAuthOutcome

    /**
     * Authorization failed or was cancelled.
     *
     * @property isDeveloperConfigError True when Play Services signals a missing/mismatched OAuth
     *   client registration in Google Cloud Console, allowing the UI to expand setup guidance.
     */
    data class Failed(val message: String, val isDeveloperConfigError: Boolean = false) : DriveAuthOutcome
}

/**
 * Wraps the Google Play Services Identity [com.google.android.gms.auth.api.identity.AuthorizationClient]
 * two-step OAuth consent flow for the least-privilege [GoogleDriveSyncClient.DRIVE_FILE_SCOPE] scope.
 *
 * Typical UI flow:
 * 1. Call [requestDriveAuthorization] from an Activity/Compose screen.
 * 2. If [DriveAuthOutcome.NeedsConsent] is returned, launch `intentSenderRequest` with an
 *    `ActivityResultContracts.StartIntentSenderForResult` launcher.
 * 3. Pass the returned `Intent?` into [extractTokenFromConsentResult] to retrieve the OAuth token.
 */
object GoogleDriveAuthHelper {

    /**
     * Requests a `drive.file` access token from Play Services. Delivers [DriveAuthOutcome.TokenReady]
     * silently if consent is already cached, or [DriveAuthOutcome.NeedsConsent] with an
     * [IntentSenderRequest] to present Google's account/permission picker.
     */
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

    /**
     * Extracts the granted OAuth access token from the Activity Result [data] returned after the
     * user completes the Play Services consent dialog launched from [DriveAuthOutcome.NeedsConsent].
     */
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

    /** Translates Play Services [ApiException] status codes into user-actionable [DriveAuthOutcome.Failed] messages. */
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
                // Status 10 = DEVELOPER_ERROR (SHA-1/package mismatch); status 16 = CANCELED/API_UNAVAILABLE in some GMS flows.
                isDeveloperConfigError = code == 10 || code == 16
            )
        }
    }
}
