package com.imatefx.healthmcp.e2e

import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.imatefx.healthmcp.data.Settings
import com.imatefx.healthmcp.data.SettingsStore
import com.imatefx.healthmcp.relay.RelayConnection
import com.imatefx.healthmcp.relay.RelayPhase
import com.imatefx.healthmcp.relay.RelayStatus
import com.imatefx.healthmcp.relay.tools.ToolRegistry
import com.imatefx.healthmcp.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * (b) Full stack: the app's own [RelayConnection] (the code [com.imatefx.healthmcp.relay.RelayService] runs)
 * connects to a real relay; the instrumentation then acts as the MCP client over HTTP and checks that the
 * seeded Health Connect values come back through relay -> WebSocket -> phone -> Health Connect -> relay.
 *
 * Runner arguments (CI passes them; the emulator reaches the host's Docker relay at 10.0.2.2):
 *  - `relayUrl` e.g. `http://10.0.2.2:3000`, `relayDeviceToken` (DEVICE_TOKEN), `relayMcpToken` (MCP_TOKEN);
 *  - `e2eRequireRelay=true` turns "arguments missing" into a failure instead of a skip.
 *
 * Never point this at a relay a real phone uses: one phone at a time, so the emulator would replace it (4000).
 */
@RunWith(AndroidJUnit4::class)
class RelayFullStackE2eTest {

    private fun expect() = SeededExpectations(seed, E2eDevice.context.packageName, mcp::callTool)

    @Test
    fun toolsListIsThePhoneManifestPlusRelayStatus() {
        val names = mcp.listToolNames()
        val phoneTools = ToolRegistry().tools.map { it.name }
        assertEquals((phoneTools + "get_phone_status").toSet(), names.toSet())
        assertEquals("no duplicates", names.size, names.toSet().size)
    }

    @Test
    fun phoneStatusDescribesThisDevice() {
        val status = phoneStatus()
        assertEquals("true", status["connected"].toString())
        val device = status.obj("device")
        assertEquals(deviceId, device.str("id"))
        assertEquals(Build.MODEL, device.str("model"))
        assertEquals(seed.zone.id, status.str("timezone"))
        assertEquals(ToolRegistry().tools.size.toLong(), status.long("toolCount"))
    }

    @Test
    fun dailySummariesThroughRelay() {
        expect().dailySummarySingleDay()
        expect().dailySummaryTwoDays()
    }

    @Test
    fun sleepThroughRelay() = expect().sleepSessions()

    @Test
    fun heartRateThroughRelay() {
        expect().heartRateByDay()
        expect().heartRateByHour()
    }

    @Test
    fun exerciseAndBodyThroughRelay() {
        expect().exerciseSessions()
        expect().bodyMeasurements()
    }

    @Test
    fun vitalsAndNutritionThroughRelay() {
        expect().vitals()
        expect().nutrition()
    }

    @Test
    fun rawRecordsThroughRelay() = expect().rawSteps()

    @Test
    fun toolErrorsComeBackAsIsError() {
        expect().errorsAreToolErrors()
        val unknownArg = mcp.callTool("get_raw_records", JsonObject(emptyMap()))
        assertTrue(unknownArg.isError)
        assertTrue(unknownArg.text, unknownArg.text.contains("'type' is required"))
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 45_000L

        private lateinit var client: HealthConnectClient
        private lateinit var seed: SeedData
        private lateinit var mcp: McpHttpClient
        private lateinit var deviceId: String
        private var store: SettingsStore? = null
        private var previous: Settings? = null
        private var scope: CoroutineScope? = null
        private var connection: RelayConnection? = null
        private var activity: ActivityScenario<MainActivity>? = null

        private fun phoneStatus(): JsonObject {
            val r = mcp.callTool("get_phone_status")
            assertFalse(r.text, r.isError)
            return Json.parseToJsonElement(r.text).jsonObject
        }

        @BeforeClass
        @JvmStatic
        fun connectPhoneToRelay() {
            E2eDevice.assumeSafeDevice()
            val url = E2eDevice.arg("relayUrl")
            val deviceToken = E2eDevice.arg("relayDeviceToken")
            val mcpToken = E2eDevice.arg("relayMcpToken")
            val configured = url != null && deviceToken != null && mcpToken != null
            if (E2eDevice.arg("e2eRequireRelay") == "true") {
                assertTrue("relayUrl, relayDeviceToken and relayMcpToken runner arguments are required", configured)
            }
            assumeTrue("relay runner arguments not set; skipping the full-stack e2e test", configured)

            client = E2eDevice.healthConnectWithPermissions()
            seed = E2eDevice.newSeed()
            mcp = McpHttpClient(url!!, mcpToken!!)

            val context = E2eDevice.context
            val settings = SettingsStore(context).also { store = it }
            runBlocking {
                seed.seed(client)
                previous = settings.current()
                settings.setRelay(url, deviceToken!!)
                deviceId = settings.deviceId()
            }
            // Foreground app: Health Connect on API 34 serves reads only to the app on screen.
            activity = ActivityScenario.launch(MainActivity::class.java)

            val connScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
            connection = RelayConnection(context, connScope).also { it.start() }
            runBlocking {
                withTimeout(CONNECT_TIMEOUT_MS) {
                    RelayStatus.state.first { it.phase == RelayPhase.CONNECTED }
                }
                // The relay records the phone after `hello`; poll its own status tool until it names this device.
                // (Network round trips: polling is unavoidable here, bounded by the timeout.)
                assertTrue("initialize returns serverInfo", "serverInfo" in mcp.initialize())
                withTimeout(CONNECT_TIMEOUT_MS) {
                    while (true) {
                        val status = phoneStatus()
                        val id = (status["device"] as? JsonObject)?.get("id")?.toString()?.trim('"')
                        if (status["connected"].toString() == "true" && id == deviceId) break
                        delay(250)
                    }
                }
            }
        }

        @AfterClass
        @JvmStatic
        fun disconnectAndCleanUp() {
            connection?.stop()
            scope?.cancel()
            activity?.close()
            runBlocking {
                previous?.let { store?.setRelay(it.relayUrl, it.deviceToken) }
                if (::seed.isInitialized) seed.clear(client)
            }
        }
    }
}
