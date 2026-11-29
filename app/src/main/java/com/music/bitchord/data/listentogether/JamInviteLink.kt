package com.music.bitchord.data.listentogether

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

data class ParsedJamInvite(
    val code: String,
    val serverUrl: String? = null,
)

/** Relays a BitChord web or scheme invite from [com.music.bitchord.MainActivity] to Compose. */
object JamInviteLink {

    const val ORIGIN = "https://bitchord.kushagrasingh.in"

    private const val EXTRA_CONSUMED = "bitchord.jamInviteConsumed"
    private const val CUSTOM_SCHEME = "bitchord"
    private const val CUSTOM_HOST = "party"

    private val _pending = MutableStateFlow<ParsedJamInvite?>(null)
    val pending: StateFlow<ParsedJamInvite?> = _pending.asStateFlow()

    /** Reads a web invite from a cold launch or a new intent on the existing task. */
    fun consume(intent: Intent?): Boolean {
        if (
            intent == null ||
            intent.action != Intent.ACTION_VIEW ||
            intent.getBooleanExtra(EXTRA_CONSUMED, false)
        ) return false

        val invite = parseInvite(intent.dataString) ?: return false
        intent.putExtra(EXTRA_CONSUMED, true)
        _pending.value = invite
        return true
    }

    fun handled() {
        _pending.value = null
    }

    /** Returns the normalized party code only for the public invite URL shape. */
    fun parse(value: String?): String? = parseInvite(value)?.code

    /**
     * Parses an incoming invite:
     * 1. bitchord://party/<CODE>?server=<SERVER>
     * 2. https://bitchord.kushagrasingh.in/invite/<CODE>?server=<SERVER>
     */
    fun parseInvite(value: String?): ParsedJamInvite? {
        if (value == null) return null

        // 1. Official web domain: https://bitchord.kushagrasingh.in/invite/<CODE>
        // The code is read by the shared parser itself, so a link resolves to the same code here
        // as on desktop, and a link it refuses is refused here too.
        JamInvite.parse(value)?.let { code ->
            // The fragment goes first: a '?' after the '#' is fragment text,
            // not a query, and must not name a server.
            val query = value.trim().substringBefore('#').substringAfter('?', "")
            return ParsedJamInvite(code = code, serverUrl = serverOf(query))
        }

        // 2. Custom scheme: bitchord://party/<CODE> or bitchord://party?code=<CODE>
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != CUSTOM_SCHEME || uri.host?.lowercase() != CUSTOM_HOST) return null
        val query = uri.rawQuery
        val pathPart = uri.path.orEmpty().trim('/').takeIf { it.isNotBlank() }
        val candidate = pathPart ?: extractQueryParam(query, "code") ?: return null
        val code = cleanCode(candidate) ?: return null
        return ParsedJamInvite(code = code, serverUrl = serverOf(query))
    }

    private fun serverOf(query: String?): String? =
        extractQueryParam(query, "server")?.let { sanitizeServerUrl(it) }

    fun url(code: String, customServer: String? = null): String {
        val base = customServer?.trim()?.trimEnd('/')
        return if (!base.isNullOrBlank() && !base.equals(ORIGIN, ignoreCase = true)) {
            "$base/invite/${code.uppercase()}"
        } else {
            "$ORIGIN/invite/${code.uppercase()}"
        }
    }

    /**
     * The public invite page, carrying the server that holds the party.
     *
     * The page itself knows nothing about party servers — it is a web page on
     * a marketing host — so the server travels in the query, where the app
     * reads it. Without it the app falls back to whichever server this
     * device happens to use, which is the wrong one for anyone who has a
     * custom server configured, and a party on the public server then reads
     * as "no party with this code".
     */
    fun websiteUrl(code: String, server: String? = null): String {
        val path = "$ORIGIN/invite/${code.uppercase()}"
        val base = server?.trim()?.trimEnd('/')
        if (base.isNullOrBlank() || base.equals(ORIGIN, ignoreCase = true)) return path
        val encoded = runCatching { URLEncoder.encode(base, "UTF-8") }.getOrDefault(base)
        return "$path?server=$encoded"
    }

    fun schemeUrl(code: String, customServer: String? = null): String {
        val normalizedCode = code.uppercase()
        val base = customServer?.trim()?.trimEnd('/')
        return if (!base.isNullOrBlank()) {
            val encoded = runCatching { URLEncoder.encode(base, "UTF-8") }.getOrDefault(base)
            "bitchord://party/$normalizedCode?server=$encoded"
        } else {
            "bitchord://party/$normalizedCode"
        }
    }

    /**
     * A scheme link's code, ASCII separators ("ABC-123") dropped. Any non-ASCII character refuses
     * the code rather than being dropped or upper-cased into ASCII, as [JamInvite.code] refuses it.
     */
    private fun cleanCode(raw: String): String? {
        if (raw.any { it.code >= 0x80 }) return null
        return JamInvite.code(raw.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' })
    }

    private fun extractQueryParam(query: String?, paramName: String): String? {
        if (query.isNullOrBlank()) return null
        return query.split('&').asSequence()
            .map { it.split('=', limit = 2) }
            .firstOrNull { it.isNotEmpty() && it[0].equals(paramName, ignoreCase = true) }
            ?.getOrNull(1)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    }

    private fun sanitizeServerUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isBlank()) return null
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank()) return null
        return withScheme
    }
}
