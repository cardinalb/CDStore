// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import android.content.Context
import com.cdstore.app.BuildConfig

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
        val cleanContact = contact.trim()
            .replace("\r", "")
            .replace("\n", "")
            .ifEmpty { FALLBACK_CONTACT }
        return "$cleanApp/$cleanVersion ( $cleanContact )"
    }
}

class UserAgentPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getContact(): String {
        return prefs.getString(KEY_CONTACT, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.MUSICBRAINZ_CONTACT
    }

    fun setContact(contact: String) {
        val trimmed = contact.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_CONTACT).apply()
        } else {
            prefs.edit().putString(KEY_CONTACT, trimmed).apply()
        }
    }

    fun currentUserAgent(): String = MusicBrainzUserAgent.format(contact = getContact())

    companion object {
        private const val PREFS_NAME = "cdstore_settings"
        private const val KEY_CONTACT = "musicbrainz_contact"
    }
}
