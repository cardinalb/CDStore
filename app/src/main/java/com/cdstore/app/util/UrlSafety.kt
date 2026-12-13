// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

object UrlSafety {

    private val ALLOWED_USER_AGENT_DOMAINS = listOf(
        "musicbrainz.org",
        "coverartarchive.org",
        "archive.org",
        "discogs.com"
    )

    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    /**
     * Validates that a user-supplied or imported URL is a public HTTPS URL with no embedded
     * credentials and not targeting loopback/link-local/private IP literals or local hostnames.
     */
    fun sanitizeHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!isSafePublicHttpsUrl(parsed)) return null
        return parsed.toString()
    }

    fun isSafePublicHttpsUrl(url: HttpUrl): Boolean {
        if (!url.isHttps) return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host.trim().lowercase()
        if (host.isEmpty()) return false
        if (isDisallowedHost(host)) return false
        return true
    }

    /**
     * Restricts sending the user's MusicBrainz/Discogs contact User-Agent header strictly to
     * known catalog/artwork hosts so contact emails are never leaked to arbitrary third-party servers.
     */
    fun isAllowedUserAgentHost(host: String): Boolean {
        val clean = host.trim().lowercase().trimEnd('.')
        return ALLOWED_USER_AGENT_DOMAINS.any { domain ->
            clean == domain || clean.endsWith(".$domain")
        }
    }

    private fun isDisallowedHost(host: String): Boolean {
        val clean = host.trimEnd('.')
        if (clean == "localhost" ||
            clean.endsWith(".localhost") ||
            clean.endsWith(".local") ||
            clean.endsWith(".internal")
        ) {
            return true
        }

        // Check IPv4 and IPv6 literals without performing blocking DNS lookups
        val unbracketed = clean.removePrefix("[").removeSuffix("]")
        val isIpLiteral = IPV4_LITERAL_REGEX.matches(unbracketed) || unbracketed.contains(':')
        if (!isIpLiteral) return false

        return try {
            val addr = InetAddress.getByName(unbracketed)
            addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress ||
                isUniqueLocalOrCarrierGradeNat(addr.address)
        } catch (_: Exception) {
            true
        }
    }

    private fun isUniqueLocalOrCarrierGradeNat(bytes: ByteArray): Boolean {
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 100.64.0.0/10 (Carrier-grade NAT) or 0.0.0.0/8
            if (b0 == 0) return true
            if (b0 == 100 && b1 in 64..127) return true
        } else if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            // fc00::/7 Unique Local Addresses
            if ((b0 and 0xFE) == 0xFC) return true
        }
        return false
    }
}
