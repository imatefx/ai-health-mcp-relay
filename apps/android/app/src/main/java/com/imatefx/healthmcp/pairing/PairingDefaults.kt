package com.imatefx.healthmcp.pairing

import com.imatefx.healthmcp.data.Settings

/** Where manual code entry starts: the built-in hosted relay, or a relay the user already chose. */
data class ManualTarget(val relayUrl: String, val custom: Boolean)

object PairingDefaults {
    /**
     * Picks the manual-entry target. A phone already set up against another relay (self-hosted, or paired with a
     * different host) keeps that address so pairing never silently moves it; everything else uses [defaultRelayUrl].
     */
    fun manualTarget(current: Settings?, defaultRelayUrl: String): ManualTarget {
        val saved = current?.relayUrl?.trim()?.trimEnd('/').orEmpty()
        if (current == null || !current.isConfigured || saved.isEmpty()) return ManualTarget(defaultRelayUrl, custom = false)
        if (sameHost(saved, defaultRelayUrl)) return ManualTarget(defaultRelayUrl, custom = false)
        return ManualTarget(saved, custom = true)
    }

    /** The host (and non-default port) to show for [relayUrl], or the raw text when it does not parse. */
    fun displayHost(relayUrl: String): String =
        runCatching { PairingLink.validateRelayUrl(relayUrl, allowLocalHttp = true).second }.getOrDefault(relayUrl)

    private fun sameHost(a: String, b: String): Boolean {
        val ha = runCatching { PairingLink.validateRelayUrl(a, allowLocalHttp = true).second }.getOrNull()
        val hb = runCatching { PairingLink.validateRelayUrl(b, allowLocalHttp = true).second }.getOrNull()
        return ha != null && ha.equals(hb, ignoreCase = true)
    }
}
