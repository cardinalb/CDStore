// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import android.content.Context
import com.cdstore.app.BuildConfig

/**
 * Builds the descriptive `User-Agent` header required by the MusicBrainz API
 * (and reused for Cover Art Archive and Discogs requests).
 *
 * MusicBrainz throttles or blocks generic HTTP client User-Agents and asks apps
 * to identify themselves with a name, version, and contact email or URL.
 */
object MusicBrainzUserAgent {

    const val APP_NAME = "CDStore"
    const val FALLBACK_CONTACT = "https://cdstore.app"

    /**
     * Formats a User-Agent header strictly following MusicBrainz guidelines:
     * `ApplicationName/<version> ( contact-email-or-url )`
     * e.g. `CDStore/1.0.0 ( https://cdstore.app )`
     */
    fun format(
        appName: String = APP_NAME,
        version: String = BuildConfig.VERSION_NAME,
        contact: String = BuildConfig.MUSICBRAINZ_CONTACT
    ): String {
        val cleanApp = appName.trim().ifEmpty { APP_NAME }
        val cleanVersion = version.trim().ifEmpty { "1.0.0" }
        // Strip CR/LF characters to prevent header injection or OkHttp header validation errors
        val cleanContact = contact.trim()
            .replace("\r", "")
            .replace("\n", "")
            .ifEmpty { FALLBACK_CONTACT }
        return "$cleanApp/$cleanVersion ( $cleanContact )"
    }
}

/**
 * Persists an optional user-supplied MusicBrainz contact string (email or URL)
 * in app-private `SharedPreferences`, falling back to [BuildConfig.MUSICBRAINZ_CONTACT].
 */
class UserAgentPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns the saved contact override, or the build-time default if unset or blank. */
    fun getContact(): String {
        return prefs.getString(KEY_CONTACT, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.MUSICBRAINZ_CONTACT
    }

    /** Saves a trimmed contact override, or removes it when blank to restore the default. */
    fun setContact(contact: String) {
        val trimmed = contact.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_CONTACT).apply()
        } else {
            prefs.edit().putString(KEY_CONTACT, trimmed).apply()
        }
    }

    /** Formats the active `User-Agent` header value using the current contact setting. */
    fun currentUserAgent(): String = MusicBrainzUserAgent.format(contact = getContact())

    companion object {
        private const val PREFS_NAME = "cdstore_settings"
        private const val KEY_CONTACT = "musicbrainz_contact"
    }
}
