package com.refermate.attribution

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

object RefermateClickParser {
    const val CLICK_PARAM_NAME = "rm_click"

    private val LIVE_CLICK_REGEX = Regex("^[0-9a-f]{16}$")
    private val TEST_CLICK_REGEX = Regex("^rmv_[A-Za-z0-9_-]{32}$")
    private val VALID_DNS_HOST_REGEX =
        Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*$")

    private fun trimUnicodeWhitespace(value: String): String {
        var start = 0
        var end = value.length
        while (start < end && isTrimChar(value[start])) start++
        while (end > start && isTrimChar(value[end - 1])) end--
        return value.substring(start, end)
    }

    private fun isTrimChar(ch: Char): Boolean {
        return ch.isWhitespace() || ch == '\u00A0' || ch == '\uFEFF'
    }

    fun parseClickId(value: String?, allowTest: Boolean = true): String? {
        if (value == null) return null
        val trimmed = trimUnicodeWhitespace(value)
        if (trimmed.isEmpty()) return null
        if (LIVE_CLICK_REGEX.matches(trimmed)) return trimmed
        if (allowTest && TEST_CLICK_REGEX.matches(trimmed)) return trimmed
        return null
    }

    fun extractClickFromUrl(link: String?, allowTest: Boolean = true): String? {
        if (link == null) return null
        val trimmed = trimUnicodeWhitespace(link)
        if (trimmed.isEmpty()) return null
        val hashIndex = trimmed.indexOf('#')
        val beforeHash = if (hashIndex >= 0) trimmed.substring(0, hashIndex) else trimmed
        val queryStart = beforeHash.indexOf('?')
        if (queryStart < 0) return null
        val query = beforeHash.substring(queryStart + 1)
        return parseClickId(extractQueryParam(query, CLICK_PARAM_NAME), allowTest)
    }

    fun parsePlayInstallReferrerClick(referrer: String?, allowTest: Boolean = true): String? {
        if (referrer == null) return null
        val trimmed = trimUnicodeWhitespace(referrer)
        if (trimmed.isEmpty()) return null
        val direct = parseClickId(extractQueryParam(trimmed, CLICK_PARAM_NAME), allowTest)
        if (direct != null) return direct
        if (trimmed.contains('=') || !trimmed.contains('%')) return null
        val decoded = safeDecodeQueryComponent(trimmed) ?: return null
        return parseClickId(extractQueryParam(decoded, CLICK_PARAM_NAME), allowTest)
    }

    fun parseIosDeferredClickPayload(
        raw: String?,
        allowedHosts: List<String>? = null,
        allowBareToken: Boolean = false,
        allowTest: Boolean = true,
    ): String? {
        if (raw == null) return null
        val trimmed = trimUnicodeWhitespace(raw)
        if (trimmed.isEmpty()) return null

        if (allowBareToken) {
            val bare = parseClickId(trimmed, allowTest)
            if (bare != null) return bare
        }

        val parsedHost = parseHttpUrlHostStrict(trimmed) ?: return null

        if (allowedHosts != null) {
            val normalizedAllowed = allowedHosts.map(::normalizeHost).filter { it.isNotEmpty() }
            if (normalizedAllowed.isEmpty()) return null
            if (!hostMatchesAllowed(parsedHost, normalizedAllowed)) return null
        }

        return extractClickFromUrl(trimmed, allowTest)
    }

    fun partnerAppEventId(
        event: String,
        clickId: String? = null,
        customerId: String? = null,
        test: Boolean = false,
    ): String? {
        val scope = if (test) "test" else "live"
        if (!clickId.isNullOrEmpty()) {
            return "$event:$scope:click:$clickId"
        }
        if (!customerId.isNullOrEmpty()) {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(customerId.toByteArray(StandardCharsets.UTF_8))
            val hex = buildString(digest.size * 2) {
                for (b in digest) {
                    append(String.format(Locale.US, "%02x", b.toInt() and 0xff))
                }
            }
            return "$event:$scope:customer:sha256:${hex.substring(0, 32)}"
        }
        return null
    }

    internal fun extractQueryParam(query: String, paramName: String): String? {
        val body = if (query.startsWith("?")) query.substring(1) else query
        if (body.isEmpty()) return null
        for (part in body.split('&')) {
            if (part.isEmpty()) continue
            val eqIndex = part.indexOf('=')
            val rawKey = if (eqIndex >= 0) part.substring(0, eqIndex) else part
            val key = safeDecodeQueryComponent(rawKey) ?: continue
            if (key != paramName) continue
            val rawValue = if (eqIndex >= 0) part.substring(eqIndex + 1) else ""
            return safeDecodeQueryComponent(rawValue)
        }
        return null
    }

    internal fun safeDecodeQueryComponent(value: String): String? {
        val plusReplaced = value.replace('+', ' ')
        val inputBytes = plusReplaced.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArray(inputBytes.size)
        var outLen = 0
        var i = 0
        while (i < inputBytes.size) {
            val b = inputBytes[i].toInt() and 0xff
            if (b == 0x25) { // '%'
                if (i + 2 >= inputBytes.size) return null
                val hi = hexDigit(inputBytes[i + 1].toInt() and 0xff) ?: return null
                val lo = hexDigit(inputBytes[i + 2].toInt() and 0xff) ?: return null
                out[outLen++] = ((hi shl 4) or lo).toByte()
                i += 3
            } else {
                out[outLen++] = b.toByte()
                i += 1
            }
        }
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(out, 0, outLen)).toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun hexDigit(b: Int): Int? = when (b) {
        in 0x30..0x39 -> b - 0x30
        in 0x41..0x46 -> b - 0x41 + 10
        in 0x61..0x66 -> b - 0x61 + 10
        else -> null
    }

    private fun parseHttpUrlHostStrict(raw: String): String? {
        val lower = raw.lowercase()
        val remainder = when {
            lower.startsWith("https://") -> raw.substring(8)
            lower.startsWith("http://") -> raw.substring(7)
            else -> return null
        }
        var end = remainder.length
        for (i in remainder.indices) {
            val ch = remainder[i]
            if (ch == '/' || ch == '?' || ch == '#' || ch == '\\') {
                end = i
                break
            }
        }
        val authority = remainder.substring(0, end)
        if (authority.isEmpty() || authority.contains('@')) return null
        for (ch in authority) {
            if (ch.code <= 0x1F || ch.code == 0x7F || ch.isWhitespace()) return null
        }
        val colonIndex = authority.lastIndexOf(':')
        var hostPart = authority
        if (colonIndex >= 0) {
            val portPart = authority.substring(colonIndex + 1)
            if (portPart.isEmpty() || portPart.length > 5 || !portPart.all { it in '0'..'9' }) {
                return null
            }
            val port = portPart.toIntOrNull() ?: return null
            if (port > 65535) return null
            hostPart = authority.substring(0, colonIndex)
        }
        val normalized = normalizeHost(hostPart)
        if (normalized.isEmpty() || !VALID_DNS_HOST_REGEX.matches(normalized)) return null
        return normalized
    }

    private fun normalizeHost(host: String): String {
        var result = trimUnicodeWhitespace(host).lowercase()
        while (result.endsWith('.')) {
            result = result.dropLast(1)
        }
        return result
    }

    private fun hostMatchesAllowed(host: String, allowedHosts: List<String>): Boolean {
        val normalizedHost = normalizeHost(host)
        if (normalizedHost.isEmpty()) return false
        for (allowed in allowedHosts) {
            val normalizedAllowed = normalizeHost(allowed)
            if (normalizedAllowed.isEmpty()) continue
            if (normalizedHost == normalizedAllowed || normalizedHost.endsWith(".$normalizedAllowed")) {
                return true
            }
        }
        return false
    }
}
