package com.imatefx.healthmcp.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingLinkTest {
    private fun reject(link: String?, allowLocalHttp: Boolean = false): String =
        assertThrows(PairingValidationException::class.java) { PairingLink.parse(link, allowLocalHttp) }.message!!

    @Test
    fun parsesAnHttpsLinkWithAnEncodedRelayUrl() {
        val request = PairingLink.parse(
            "aihealthmcp://pair?relay=https%3A%2F%2Fcloud.example.com%2F&code=abcd-1234",
            allowLocalHttp = false,
        )
        assertEquals(PairingRequest("https://cloud.example.com", "cloud.example.com", "ABCD-1234"), request)
    }

    @Test
    fun keepsPortAndPathButLowercasesSchemeAndHost() {
        val request = PairingLink.parse(
            "AIHEALTHMCP://PAIR?relay=HTTPS://Cloud.Example.com:8443/relay/&code=ABCD1234",
            allowLocalHttp = false,
        )
        assertEquals("https://cloud.example.com:8443/relay", request.relayUrl)
        assertEquals("cloud.example.com:8443", request.host)
        assertEquals("ABCD-1234", request.code)
    }

    @Test
    fun firstQueryParameterWins() {
        val request = PairingLink.parse(
            "aihealthmcp://pair?relay=https://a.example.com&code=AAAA-BBBB&relay=https://evil.example.com&flag",
            allowLocalHttp = false,
        )
        assertEquals("a.example.com", request.host)
    }

    @Test
    fun rejectsNonHttpsRelays() {
        assertEquals("The relay address must use https://.", reject("aihealthmcp://pair?relay=http://cloud.example.com&code=ABCD1234"))
        assertEquals(
            "The relay address must start with https://.",
            reject("aihealthmcp://pair?relay=ftp://cloud.example.com&code=ABCD1234"),
        )
        assertEquals(
            "The relay address must start with https://.",
            reject("aihealthmcp://pair?relay=javascript:alert(1)&code=ABCD1234"),
        )
        assertEquals(
            "The relay address must start with https://.",
            reject("aihealthmcp://pair?relay=javascript%3Aalert%28document.cookie%29&code=ABCD1234"),
        )
        assertEquals(
            "The relay address must start with https://.",
            reject("aihealthmcp://pair?relay=cloud.example.com&code=ABCD1234"),
        )
    }

    @Test
    fun httpIsOnlyForLoopbackHostsInDebug() {
        // Release: never.
        assertEquals("The relay address must use https://.", reject("aihealthmcp://pair?relay=http://10.0.2.2:3000&code=ABCD1234"))
        // Debug: emulator host and device loopback only.
        for (host in listOf("10.0.2.2:3000", "localhost:8080", "127.0.0.1")) {
            val request = PairingLink.parse("aihealthmcp://pair?relay=http://$host&code=ABCD1234", allowLocalHttp = true)
            assertEquals("http://$host", request.relayUrl)
        }
        assertEquals(
            "The relay address must use https://.",
            reject("aihealthmcp://pair?relay=http://192.168.1.20:3000&code=ABCD1234", allowLocalHttp = true),
        )
    }

    @Test
    fun rejectsMissingOrMalformedParts() {
        assertEquals("The pairing link is empty.", reject(null))
        assertEquals("The pairing link is empty.", reject("  "))
        assertEquals("The pairing link is malformed.", reject("aihealthmcp://pair?relay=%zz&code=1"))
        assertEquals("The pairing link is malformed.", reject("aihealthmcp://pa ir"))
        assertEquals("This is not a pairing link.", reject("javascript:alert(1)"))
        assertEquals("This is not a pairing link.", reject("https://cloud.example.com/pair?code=ABCD1234"))
        assertEquals("This is not a pairing link.", reject("aihealthmcp://other?relay=https://a.example.com&code=ABCD1234"))
        assertEquals("The pairing link has no relay address.", reject("aihealthmcp://pair"))
        assertEquals("The pairing link has no relay address.", reject("aihealthmcp://pair?code=ABCD1234&relay="))
        assertEquals("The pairing link has no pairing code.", reject("aihealthmcp://pair?relay=https://a.example.com"))
        assertEquals("The pairing link has no pairing code.", reject("aihealthmcp://pair?relay=https://a.example.com&code"))
    }

    @Test
    fun rejectsRelayUrlsThatHideSomething() {
        assertEquals(
            "The relay address must not contain a user name or password.",
            reject("aihealthmcp://pair?relay=https%3A%2F%2Fuser%3Apw%40evil.example.com&code=ABCD1234"),
        )
        assertEquals(
            "The relay address must not contain a query or fragment.",
            reject("aihealthmcp://pair?relay=https%3A%2F%2Fa.example.com%2F%3Fx%3D1&code=ABCD1234"),
        )
        assertEquals(
            "The relay address must not contain a query or fragment.",
            reject("aihealthmcp://pair?relay=https%3A%2F%2Fa.example.com%23frag&code=ABCD1234"),
        )
        assertEquals("The relay address is not a valid URL.", reject("aihealthmcp://pair?relay=https%3A%2F%2F&code=ABCD1234"))
        assertEquals("The relay address has no host.", reject("aihealthmcp://pair?relay=https%3A%2Fpath&code=ABCD1234"))
        assertEquals("The relay address is not a valid URL.", reject("aihealthmcp://pair?relay=https%3A%2F%2Fa%20b&code=ABCD1234"))
        assertEquals(
            "The relay address is too long.",
            reject("aihealthmcp://pair?relay=https://a.example.com/${"x".repeat(2100)}&code=ABCD1234"),
        )
    }

    @Test
    fun manualEntryIsValidatedTheSameWay() {
        assertEquals(
            PairingRequest("https://a.example.com", "a.example.com", "ABCD-1234"),
            PairingLink.validate(" https://a.example.com/ ", " abcd 1234 ", allowLocalHttp = false),
        )
        val error = assertThrows(PairingValidationException::class.java) {
            PairingLink.validate("", "ABCD1234", allowLocalHttp = false)
        }
        assertEquals("Enter the relay address.", error.message)
    }

    @Test
    fun codesAreNormalisedLikeTheServer() {
        assertEquals("1100-ABCD", PairingLink.normalizeCode("il-oo-abcd"))
        assertEquals("ABCD-1234", PairingLink.normalizeCode("abcd1234"))
        val bad = listOf("", "ABC-123", "ABCD-12345", "ABCD-123U", "ABCD 12!4")
        for (code in bad) {
            val e = assertThrows(PairingValidationException::class.java) { PairingLink.normalizeCode(code) }
            assertEquals("The pairing code must be 8 letters and digits, like ABCD-1234.", e.message)
        }
        assertEquals("The pairing code must be 8 letters and digits, like ABCD-1234.", reject("aihealthmcp://pair?relay=https://a.example.com&code=nope"))
    }
}
