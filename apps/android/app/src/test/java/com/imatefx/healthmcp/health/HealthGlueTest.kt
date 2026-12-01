package com.imatefx.healthmcp.health

import android.content.Context
import android.content.ContextWrapper
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.testing.FakeHealthConnectClient
import androidx.health.connect.client.testing.FakePermissionController
import androidx.health.connect.client.units.Power
import com.imatefx.healthmcp.relay.tools.ToolEnvFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * HealthConnectGateway / ToolEnvFactory on the plain JVM. The mockable android.jar reports Build.VERSION.SDK_INT
 * as 0, so Health Connect's own getSdkStatus() answers "unavailable" exactly as it would on a pre-Android-9 phone.
 */
class HealthGlueTest {
    /** Minimal Context: the mockable android.jar makes ContextWrapper's framework methods no-ops. */
    private val context: Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "com.imatefx.healthmcp"
    }
    private val gateway = HealthConnectGateway(context)

    private fun clientWithFeatures(status: Int, permissions: FakePermissionController = FakePermissionController(grantAll = false)): HealthConnectClient {
        val fake = FakeHealthConnectClient(permissionController = permissions)
        return object : HealthConnectClient by fake {
            override val features = object : HealthConnectFeatures {
                override fun getFeatureStatus(feature: Int): Int = status
            }
        }
    }

    @Test
    fun requestablePermissionsAddBackgroundAndHistoryOnlyWhenSupported() {
        val supported = clientWithFeatures(HealthConnectFeatures.FEATURE_STATUS_AVAILABLE)
        assertTrue(gateway.backgroundReadAvailable(supported))
        assertTrue(gateway.historyReadAvailable(supported))
        assertEquals(HealthPermissions.dataPermissions + HealthPermissions.BACKGROUND + HealthPermissions.HISTORY, gateway.requestablePermissions(supported))

        // The real fake reports every feature as unavailable.
        val unsupported = FakeHealthConnectClient()
        assertFalse(gateway.backgroundReadAvailable(unsupported))
        assertFalse(gateway.historyReadAvailable(unsupported))
        assertEquals(HealthPermissions.dataPermissions, gateway.requestablePermissions(unsupported))
    }

    @Test
    fun grantedPermissionsComeFromThePermissionController() = runBlocking {
        val controller = FakePermissionController(grantAll = false)
        controller.grantPermissions(setOf(HealthType.STEPS.readPermission, HealthPermissions.BACKGROUND))
        assertEquals(
            setOf(HealthType.STEPS.readPermission, HealthPermissions.BACKGROUND),
            gateway.grantedPermissions(clientWithFeatures(HealthConnectFeatures.FEATURE_STATUS_UNAVAILABLE, controller)),
        )
    }

    @Test
    fun withoutAvailableHealthConnectTheFactoryBuildsAClientlessEnv() = runBlocking {
        assertEquals(HealthConnectGateway.Availability.UNAVAILABLE, gateway.availability())
        assertNull(gateway.clientOrNull())

        val before = LocalDate.now(ZoneId.systemDefault())
        val env = ToolEnvFactory(context).create()
        val after = LocalDate.now(ZoneId.systemDefault())
        assertEquals(HealthConnectGateway.Availability.UNAVAILABLE, env.availability)
        assertEquals(ZoneId.systemDefault(), env.timezone)
        assertTrue(env.today == before || env.today == after)
        assertTrue(env.granted.isEmpty())
        assertFalse(env.backgroundReadAvailable)
        assertFalse(env.historyReadAvailable)
        val e = assertThrows(Exception::class.java) { env.requireClient() }
        assertEquals("Health Connect is not available on the phone", e.message)
    }
}

class RecordMapperTest {
    @Test
    fun unknownEnumValuesHaveStableFallbacks() {
        assertEquals("running", RecordMapper.exerciseTypeName(androidx.health.connect.client.records.ExerciseSessionRecord.EXERCISE_TYPE_RUNNING))
        assertEquals("other_9999", RecordMapper.exerciseTypeName(9999))
        assertEquals("unknown", RecordMapper.sleepStageName(42))
        assertNull(RecordMapper.mealTypeName(MealType.MEAL_TYPE_UNKNOWN))
        assertEquals("lunch", RecordMapper.mealTypeName(MealType.MEAL_TYPE_LUNCH))
        assertEquals("dinner", RecordMapper.mealTypeName(MealType.MEAL_TYPE_DINNER))
        assertEquals("reclining", RecordMapper.bodyPositionName(BloodPressureRecord.BODY_POSITION_RECLINING))
        assertEquals("left_wrist", RecordMapper.measurementLocationName(BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST))
    }

    @Test
    fun timesAreUtcMillisecondsAndOffsetsNeverZ() {
        assertEquals("2026-11-30T07:00:00.123Z", RecordMapper.instant(Instant.parse("2026-11-30T07:00:00.123456Z")))
        assertEquals("+00:00", RecordMapper.offset(ZoneOffset.UTC))
        assertEquals("-03:30", RecordMapper.offset(ZoneOffset.ofHoursMinutes(-3, -30)))
    }

    @Test
    fun unsupportedRecordTypesFailLoudly() {
        val bmr = BasalMetabolicRateRecord(Instant.parse("2026-11-30T07:00:00Z"), ZoneOffset.UTC, Power.kilocaloriesPerDay(1500.0), Metadata.manualEntry())
        val e = assertThrows(IllegalStateException::class.java) { RecordMapper.toJson(HealthType.STEPS, bmr) }
        assertEquals("Unsupported record type: BasalMetabolicRateRecord", e.message)
    }
}
