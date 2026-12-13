// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

/**
 * SSRF (Server-Side Request Forgery) and privacy guardrails for outbound HTTP requests.
 *
 * Used to validate user-entered or backup-imported URLs (such as cover-art URLs) before fetching,
 * and to scope the user's MusicBrainz/Discogs contact `User-Agent` header strictly to allow-listed
 * catalog and artwork domains.
 */
object UrlSafety {

    private val ALLOWED_USER_AGENT_DOMAINS = listOf(
        "musicbrainz.org",
        "coverartarchive.org",
        "archive.org",
        "discogs.com"
    )

    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    /**
     * Validates and canonicalizes a user-supplied or imported URL, returning a safe public
     * HTTPS URL string or `null` if it fails [isSafePublicHttpsUrl] checks.
     */
    fun sanitizeHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!isSafePublicHttpsUrl(parsed)) return null
        return parsed.toString()
    }

    /**
     * Returns `true` only when [url] uses HTTPS, contains no embedded `user:pass@` credentials,
     * and does not target local/private hostnames or non-public IP literals.
     */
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
        // Strip trailing DNS root dot (e.g., "musicbrainz.org.") and enforce a dot boundary
        // on subdomain matches so lookalike hosts like "evilmusicbrainz.org" are rejected.
        val clean = host.trim().lowercase().trimEnd('.')
        return ALLOWED_USER_AGENT_DOMAINS.any { domain ->
            clean == domain || clean.endsWith(".$domain")
        }
    }

    /**
     * Rejects local/internal hostnames and non-public IPv4/IPv6 literals without performing
     * blocking DNS lookups, making validation safe on any thread.
     */
    private fun isDisallowedHost(host: String): Boolean {
        val clean = host.trimEnd('.')
        if (clean == "localhost" ||
            clean.endsWith(".localhost") ||
            clean.endsWith(".local") ||
            clean.endsWith(".internal")
        ) {
            return true
        }

        // Only pass numeric IPv4/IPv6 literals to InetAddress.getByName so hostnames never trigger
        // blocking DNS resolution; bracketed IPv6 literals (e.g. "[::1]") are unwrapped first.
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
            // Fail closed if a malformed IP literal cannot be parsed.
            true
        }
    }

    /**
     * Catches reserved private/local ranges not flagged by [InetAddress] helper properties:
     * IPv4 `0.0.0.0/8` ("this network"), IPv4 `100.64.0.0/10` (RFC 6598 CGNAT), and
     * IPv6 `fc00::/7` (RFC 4193 Unique Local Addresses).
     */
    private fun isUniqueLocalOrCarrierGradeNat(bytes: ByteArray): Boolean {
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 100.64.0.0/10 (Carrier-grade NAT) or 0.0.0.0/8
            if (b0 == 0) return true
            if (b0 == 100 && b1 in 64..127) return true
        } else if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            // fc00::/7 Unique Local Addresses (top 7 bits equal 1111110b)
            if ((b0 and 0xFE) == 0xFC) return true
        }
        return false
    }
}
