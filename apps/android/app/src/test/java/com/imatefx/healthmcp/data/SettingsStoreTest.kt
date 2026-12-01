package com.imatefx.healthmcp.data

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * SettingsStore on the plain JVM with a real Preferences DataStore file. The `preferencesDataStore` delegate keeps
 * one DataStore per process, so every test uses the same temp-backed Context and writes every value it asserts.
 */
class SettingsStoreTest {
    private companion object {
        val tempDir: File = Files.createTempDirectory("settings-store-test").toFile().also { dir ->
            Runtime.getRuntime().addShutdownHook(Thread { dir.deleteRecursively() })
        }
        val context: Context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = tempDir
        }
    }

    private val store = SettingsStore(context)

    @Test
    fun relaySettingsAreTrimmedAndPersisted() = runBlocking {
        store.setRelay("  https://relay.example.com/// ", "  device-token-123456  ")
        val s = store.current()
        assertEquals("https://relay.example.com", s.relayUrl)
        assertEquals("device-token-123456", s.deviceToken)
        assertTrue(s.isConfigured)
        // A second store instance (e.g. the service vs the UI) sees the same values.
        assertEquals(s.relayUrl, SettingsStore(context).current().relayUrl)
        assertTrue(File(tempDir, "datastore/settings.preferences_pb").isFile)
    }

    @Test
    fun keepConnectedToggles() = runBlocking {
        store.setKeepConnected(true)
        assertTrue(store.settings.first().keepConnected)
        store.setKeepConnected(false)
        assertFalse(store.current().keepConnected)
    }

    @Test
    fun deviceIdIsAStableUuid() = runBlocking {
        val id = store.deviceId()
        assertTrue(id, Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(id))
        assertEquals(id, store.deviceId())
        assertEquals(id, SettingsStore(context).deviceId())
    }

    @Test
    fun clearingTheUrlMakesSettingsUnconfigured() = runBlocking {
        store.setRelay("", "device-token-123456")
        assertFalse(store.current().isConfigured)
    }

    @Test
    fun pairingStoresCredentialsAndTurnsKeepConnectedOn() = runBlocking {
        store.setKeepConnected(false)
        store.setPaired(" https://cloud.example.com/ ", " paired-token ")
        val s = store.current()
        assertEquals("https://cloud.example.com", s.relayUrl)
        assertEquals("paired-token", s.deviceToken)
        assertTrue(s.keepConnected)
        assertTrue(s.paired)
        assertFalse(s.revoked)

        // Re-saving the same values from the self-host form (e.g. toggling Keep connected) keeps cloud mode.
        store.setRelay("https://cloud.example.com", "paired-token")
        assertTrue(store.current().paired)
        // Typing different self-host credentials leaves cloud mode.
        store.setRelay("https://self.example.com", "paired-token")
        assertFalse(store.current().paired)
    }

    @Test
    fun unpairingForgetsTheRelayAndStopsAutoConnecting() = runBlocking {
        val id = store.deviceId()
        store.setPaired("https://cloud.example.com", "paired-token")
        store.unpair()
        val s = store.current()
        assertEquals("", s.relayUrl)
        assertEquals("", s.deviceToken)
        assertFalse(s.isConfigured)
        assertFalse(s.keepConnected)
        assertFalse(s.paired)
        assertFalse(s.revoked)
        // The installation id survives, so pairing again reports the same phone.
        assertEquals(id, store.deviceId())

        // Unpairing also clears an earlier "removed from your account" notice.
        store.setPaired("https://cloud.example.com", "paired-token")
        store.markRevoked()
        store.unpair()
        assertFalse(store.current().revoked)
    }

    @Test
    fun revocationClearsTheTokenAndStopsAutoConnecting() = runBlocking {
        store.setPaired("https://cloud.example.com", "paired-token")
        assertTrue("first revocation alerts", store.markRevoked())
        assertFalse("already revoked: no second alert", store.markRevoked())
        val s = store.current()
        assertEquals("https://cloud.example.com", s.relayUrl)
        assertEquals("", s.deviceToken)
        assertFalse(s.isConfigured)
        assertFalse(s.keepConnected)
        assertFalse(s.paired)
        assertTrue(s.revoked)

        // Pairing again clears the notice.
        store.setPaired("https://cloud.example.com", "new-token")
        assertFalse(store.current().revoked)
        store.markRevoked()
        // So does entering self-host credentials.
        store.setRelay("https://self.example.com", "self-token")
        assertFalse(store.current().revoked)
    }
}
