package com.imatefx.healthmcp.pairing

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/** A validated pairing request: where to redeem and which one-time code to redeem there. */
data class PairingRequest(
    /** Normalised relay base URL: scheme, host, optional port and path, no trailing slash, query or fragment. */
    val relayUrl: String,
    /** The relay host (and non-default port) shown to the user before pairing. */
    val host: String,
    /** The code as `XXXX-XXXX` (upper case, Crockford-normalised). */
    val code: String,
)

/** Why a pairing link or manual entry was rejected; [message] is safe to show to the user. */
class PairingValidationException(message: String) : IllegalArgumentException(message)

/**
 * Parses and validates `aihealthmcp://pair?relay=<url>&code=<code>` deep links and manual pairing input.
 *
 * Only `https://` relays are accepted. Plain `http://` is accepted only when [allowLocalHttp] is true (debug
 * builds) and the host is the device or emulator loopback (`localhost`, `127.0.0.1`, `10.0.2.2`). URLs with
 * credentials, a query or a fragment are rejected, so a link can't smuggle anything past the confirmation screen.
 */
object PairingLink {
    const val SCHEME = "aihealthmcp"
    const val HOST = "pair"

    private val LOCAL_HTTP_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")
    private const val CODE_LENGTH = 8
    private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val MAX_URL_LENGTH = 2048

    /** Parses a deep link; throws [PairingValidationException] with a user-facing reason when it is unusable. */
    fun parse(link: String?, allowLocalHttp: Boolean): PairingRequest {
        if (link.isNullOrBlank()) throw PairingValidationException("The pairing link is empty.")
        val uri = try {
            URI(link.trim())
        } catch (e: URISyntaxException) {
            throw PairingValidationException("The pairing link is malformed.")
        }
        if (!SCHEME.equals(uri.scheme, ignoreCase = true) || !HOST.equals(uri.host, ignoreCase = true)) {
            throw PairingValidationException("This is not a pairing link.")
        }
        val params = queryParams(uri.rawQuery)
        val relay = params["relay"]?.takeIf { it.isNotBlank() }
            ?: throw PairingValidationException("The pairing link has no relay address.")
        val code = params["code"]?.takeIf { it.isNotBlank() }
            ?: throw PairingValidationException("The pairing link has no pairing code.")
        return validate(relay, code, allowLocalHttp)
    }

    /** Validates a relay URL and code (deep link parameters or manual entry). */
    fun validate(relayUrl: String, code: String, allowLocalHttp: Boolean): PairingRequest {
        val (url, host) = validateRelayUrl(relayUrl, allowLocalHttp)
        return PairingRequest(relayUrl = url, host = host, code = normalizeCode(code))
    }

    /** Returns the normalised relay URL and its display host, or throws [PairingValidationException]. */
    fun validateRelayUrl(relayUrl: String, allowLocalHttp: Boolean): Pair<String, String> {
        val raw = relayUrl.trim()
        if (raw.isEmpty()) throw PairingValidationException("Enter the relay address.")
        if (raw.length > MAX_URL_LENGTH) throw PairingValidationException("The relay address is too long.")
        val uri = try {
            URI(raw)
        } catch (e: URISyntaxException) {
            throw PairingValidationException("The relay address is not a valid URL.")
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        if (scheme != "https" && scheme != "http") {
            throw PairingValidationException("The relay address must start with https://.")
        }
        if (host.isNullOrEmpty()) throw PairingValidationException("The relay address has no host.")
        if (scheme == "http" && !(allowLocalHttp && host in LOCAL_HTTP_HOSTS)) {
            throw PairingValidationException("The relay address must use https://.")
        }
        if (uri.rawUserInfo != null) throw PairingValidationException("The relay address must not contain a user name or password.")
        if (uri.rawQuery != null || uri.rawFragment != null) {
            throw PairingValidationException("The relay address must not contain a query or fragment.")
        }
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val path = uri.rawPath.orEmpty().trimEnd('/')
        return "$scheme://$host$port$path" to "$host$port"
    }

    /**
     * Normalises a code like the server does: upper case, dashes and spaces removed, Crockford I/L → 1 and O → 0.
     * Returns `XXXX-XXXX`, or throws [PairingValidationException] if it isn't 8 Crockford base32 characters.
     */
    fun normalizeCode(code: String): String {
        val cleaned = code.trim().uppercase()
            .filterNot { it == '-' || it == ' ' }
            .map {
                when (it) {
                    'I', 'L' -> '1'
                    'O' -> '0'
                    else -> it
                }
            }
            .joinToString("")
        if (cleaned.length != CODE_LENGTH || cleaned.any { it !in CROCKFORD }) {
            throw PairingValidationException("The pairing code must be 8 letters and digits, like ABCD-1234.")
        }
        return cleaned.substring(0, 4) + "-" + cleaned.substring(4)
    }

    private fun queryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val key = decode(part.substringBefore('='))
            val value = if ('=' in part) decode(part.substringAfter('=')) else ""
            // First occurrence wins, so an appended duplicate can't override what the link started with.
            out.putIfAbsent(key, value)
        }
        return out
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (e: IllegalArgumentException) {
        throw PairingValidationException("The pairing link is malformed.")
    }
}
