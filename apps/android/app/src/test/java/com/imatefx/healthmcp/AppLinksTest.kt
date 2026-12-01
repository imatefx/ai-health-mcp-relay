package com.imatefx.healthmcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AppLinksTest {
    @Test
    fun `default links point at the hosted relay website`() {
        val links = AppLinks.Default
        assertEquals("https://health.imatefx.com/privacy", links.privacyPolicy)
        assertEquals("https://health.imatefx.com/terms", links.terms)
        assertEquals("https://health.imatefx.com/delete-account", links.deleteAccount)
        assertEquals("https://health.imatefx.com/support", links.support)
        assertEquals("mailto:support@imatefx.com", AppLinks.SUPPORT_MAILTO)
        assertEquals("https://github.com/imatefx/ai-health-mcp-relay", AppLinks.SOURCE_CODE)
    }

    @Test
    fun `only the origin of the site url is used`() {
        assertEquals("https://example.com/privacy", AppLinks("https://example.com/").privacyPolicy)
        assertEquals("https://example.com/terms", AppLinks("  https://Example.COM/relay/path?x=1  ").terms)
        assertEquals("https://example.com/support", AppLinks("https://example.com:443").support)
    }

    @Test
    fun `a non-default port is kept`() {
        assertEquals("https://example.com:8443/delete-account", AppLinks("https://example.com:8443").deleteAccount)
    }

    @Test
    fun `non-https or hostless urls are rejected`() {
        for (bad in listOf("http://example.com", "example.com", "https:///privacy", "")) {
            assertThrows(IllegalArgumentException::class.java) { AppLinks(bad) }
        }
    }
}
