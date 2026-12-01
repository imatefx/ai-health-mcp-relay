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
}
