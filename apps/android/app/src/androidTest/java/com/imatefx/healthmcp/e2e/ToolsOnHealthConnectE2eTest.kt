package com.imatefx.healthmcp.e2e

import androidx.health.connect.client.HealthConnectClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.relay.tools.ToolEnvFactory
import com.imatefx.healthmcp.relay.tools.ToolRegistry
import com.imatefx.healthmcp.ui.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/**
 * (a) Every phone tool, run in-process through [ToolRegistry] with the production [ToolEnvFactory] against the
 * real Health Connect on an emulator, seeded with [SeedData]. Asserts exact values.
 *
 * Scope, honestly: the emulator runs the platform's own Health Connect, which may not reproduce the Samsung
 * first-aggregate-bucket quirk, so nothing here proves the tools pad their aggregate start. That contract is
 * locked by the JVM tests (DailySummariesToolTest, HeartRateToolTest, NutritionToolTest). These tests prove the
 * rest on a real Health Connect: exact values per local day, local-vs-UTC dating (Asia/Kolkata, pinned), and
 * that the padding day's own data never leaks into the requested range.
 */
@RunWith(AndroidJUnit4::class)
class ToolsOnHealthConnectE2eTest {
    private var activity: ActivityScenario<MainActivity>? = null

    // Health Connect on API 34 only serves reads to a foreground app (background read is a separate, newer
    // permission), so keep the app's activity on screen while tools run.
    @Before
    fun foreground() {
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun closeActivity() {
        activity?.close()
    }

    private val registry = ToolRegistry()
    private val envFactory = ToolEnvFactory(E2eDevice.context)

    private fun call(tool: String, args: JsonObject): ToolText = runBlocking {
        val outcome = registry.call(tool, args) { envFactory.create() }
        ToolText(outcome.text, outcome.isError)
    }

    private val expect get() = SeededExpectations(seed, E2eDevice.context.packageName, ::call)

    @Test
    fun envFactorySeesHealthConnectAndAllReadPermissions() = runBlocking {
        val env = envFactory.create()
        assertEquals(Availability.AVAILABLE, env.availability)
        HealthType.entries.forEach { assertTrue("${it.wireName} granted", env.has(it)) }
        assertEquals(ZoneId.of(E2eDevice.ZONE_ID), env.timezone)
        assertEquals(LocalDate.now(seed.zone), env.today)
    }

    @Test
    fun overview() = expect.overview(LocalDate.now(seed.zone), HealthType.entries.map { it.wireName })

    @Test
    fun dailySummariesSingleDayExactValues() = expect.dailySummarySingleDay()

    @Test
    fun dailySummariesTwoDays() = expect.dailySummaryTwoDays()

    @Test
    fun sleepSessionsWithStages() = expect.sleepSessions()

    @Test
    fun heartRateByDayDropsPaddingDay() = expect.heartRateByDay()

    @Test
    fun heartRateByHourOnlyRequestedDaysHours() = expect.heartRateByHour()

    @Test
    fun exerciseSessionsByLocalDay() = expect.exerciseSessions()

    @Test
    fun bodyMeasurementsByLocalDay() = expect.bodyMeasurements()

    @Test
    fun vitalsBloodPressureAndSpo2() = expect.vitals()

    @Test
    fun nutritionLunchWithMacros() = expect.nutrition()

    @Test
    fun rawStepsRecord() = expect.rawSteps()

    @Test
    fun invalidArgumentsAreToolErrors() {
        expect.errorsAreToolErrors()
        val unknown = call("no_such_tool", JsonObject(emptyMap()))
        assertTrue(unknown.isError)
    }

    companion object {
        private lateinit var client: HealthConnectClient
        private lateinit var seed: SeedData

        @BeforeClass
        @JvmStatic
        fun seedHealthConnect() {
            E2eDevice.assumeSafeDevice()
            client = E2eDevice.healthConnectWithPermissions()
            seed = E2eDevice.newSeed()
            runBlocking { seed.seed(client) }
        }

        @AfterClass
        @JvmStatic
        fun cleanUp() {
            if (::seed.isInitialized) runBlocking { seed.clear(client) }
        }
    }
}
