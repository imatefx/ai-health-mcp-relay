package com.imatefx.healthmcp.pairing

import com.imatefx.healthmcp.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingDefaultsTest {
    private val hosted = "https://health.imatefx.com"

    private fun settings(url: String, token: String = "tok", paired: Boolean = false) =
        Settings(relayUrl = url, deviceToken = token, keepConnected = true, paired = paired)

    @Test
    fun `fresh install uses the hosted relay`() {
        assertEquals(ManualTarget(hosted, custom = false), PairingDefaults.manualTarget(null, hosted))
        assertEquals(ManualTarget(hosted, custom = false), PairingDefaults.manualTarget(settings("", ""), hosted))
    }

    @Test
    fun `a url without a token is not treated as a chosen relay`() {
        assertEquals(ManualTarget(hosted, custom = false), PairingDefaults.manualTarget(settings("https://relay.example.com", ""), hosted))
    }

    @Test
    fun `already on the hosted relay stays hosted, ignoring case and trailing slash`() {
        val target = PairingDefaults.manualTarget(settings("https://HEALTH.imatefx.com/", paired = true), hosted)
        assertEquals(ManualTarget(hosted, custom = false), target)
    }

    @Test
    fun `a self-hosted relay is kept and shown as custom`() {
        val target = PairingDefaults.manualTarget(settings("https://relay.example.com/"), hosted)
        assertEquals(ManualTarget("https://relay.example.com", custom = true), target)
    }

    @Test
    fun `a different port on the hosted name counts as a different relay`() {
        val target = PairingDefaults.manualTarget(settings("https://health.imatefx.com:8443"), hosted)
        assertEquals(ManualTarget("https://health.imatefx.com:8443", custom = true), target)
    }

    @Test
    fun `displayHost shows the host, or the raw text when it does not parse`() {
        assertEquals("health.imatefx.com", PairingDefaults.displayHost(hosted))
        assertEquals("not a url", PairingDefaults.displayHost("not a url"))
    }
}
