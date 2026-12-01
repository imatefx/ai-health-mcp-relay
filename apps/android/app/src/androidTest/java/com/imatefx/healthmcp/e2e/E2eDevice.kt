package com.imatefx.healthmcp.e2e

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.test.platform.app.InstrumentationRegistry
import com.imatefx.healthmcp.health.HealthPermissions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

/**
 * Device-side guard rails and setup shared by the e2e tests.
 *
 * Safety: these tests insert and delete Health Connect records and (for the relay test) overwrite the app's relay
 * settings, and `connectedDebugAndroidTest` uninstalls the app afterwards. They therefore only run on an emulator
 * unless the runner argument `e2eAllowRealDevice=true` is passed explicitly.
 *
 * Runner arguments:
 *  - `e2eAllowRealDevice=true`: also run on a real phone (destructive for this app's own Health Connect data).
 *  - `e2eRequireDevice=true` (CI): refusing the device is a FAILURE instead of a skip, so a CI run can never go
 *    green with every test skipped.
 */
object E2eDevice {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val args: Bundle get() = InstrumentationRegistry.getArguments()

    /** The app under test (the test APK runs in its process, so Health Connect sees this package). */
    val context: Context get() = instrumentation.targetContext

    fun arg(name: String): String? = args.getString(name)?.takeIf { it.isNotBlank() }

    private val isEmulator: Boolean
        get() = Build.HARDWARE in setOf("ranchu", "goldfish") ||
            Build.FINGERPRINT.startsWith("generic") ||
            Build.PRODUCT.contains("sdk")

    /**
     * Skips on a real phone so a stray `connectedAndroidTest` cannot touch the user's data. With
     * `e2eRequireDevice=true` (set by CI) the same refusal fails instead, so CI cannot pass vacuously.
     */
    fun assumeSafeDevice() {
        val message = "Refusing to run Health Connect e2e tests on a real device (${Build.MANUFACTURER} ${Build.MODEL}); " +
            "pass -Pandroid.testInstrumentationRunnerArguments.e2eAllowRealDevice=true to override"
        val safe = isEmulator || arg("e2eAllowRealDevice") == "true"
        if (arg("e2eRequireDevice") == "true") assertTrue(message, safe) else assumeTrue(message, safe)
    }

    /**
     * Pins this process's default timezone (the app code under test runs in the same process and reads
     * `ZoneId.systemDefault()`), so the seeded dataset has the same local/UTC shape whatever zone the device is
     * in. CI also boots the emulator with `-timezone Asia/Kolkata`, so the device and the process agree. The
     * expectations hard-code the +05:30 offset in places, so the zone is fixed, not configurable.
     */
    fun pinTimezone(): ZoneId {
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneId.of(ZONE_ID)))
        val zone = ZoneId.systemDefault()
        assertEquals("process timezone after pinning", ZONE_ID, zone.id)
        return zone
    }

    /**
     * Pins the timezone and builds the dataset for "today", failing (not skipping) when the zone would not give
     * the dataset its local-vs-UTC shape, since the UTC-day assertions could then not catch anything.
     */
    fun newSeed(): SeedData {
        val zone = pinTimezone()
        val seed = SeedData(zone, LocalDate.now(zone))
        assertEquals("seeded dataset local/UTC shape", emptyList<String>(), seed.utcDayShapeProblems())
        return seed
    }

    /** Non-UTC, half-hour offset east of UTC: local early-morning times fall on the previous UTC day. */
    const val ZONE_ID = "Asia/Kolkata"

    /** Write permissions the seeder needs; declared only in src/debug/AndroidManifest.xml. */
    val writePermissions: Set<String> = setOf(
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getWritePermission(DistanceRecord::class),
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(WeightRecord::class),
        HealthPermission.getWritePermission(BloodPressureRecord::class),
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),
        HealthPermission.getWritePermission(NutritionRecord::class),
    )

    /**
     * Health Connect is part of the platform from API 34, so `pm grant` can grant its permissions without the
     * permission UI. Fails (rather than skips) when Health Connect is missing: CI must not go green without it.
     */
    fun healthConnectWithPermissions(): HealthConnectClient {
        assertTrue(
            "Health Connect e2e needs an API 34+ image (Health Connect in the platform); this is API ${Build.VERSION.SDK_INT}",
            Build.VERSION.SDK_INT >= 34,
        )
        assertEquals(
            "Health Connect SDK status",
            HealthConnectClient.SDK_AVAILABLE,
            HealthConnectClient.getSdkStatus(context),
        )
        val pkg = context.packageName
        (HealthPermissions.dataPermissions + writePermissions).forEach { shell("pm grant $pkg $it") }
        // Background read (API 35+ / newer Health Connect) is optional: grant it when the platform knows it.
        shell("pm grant $pkg ${HealthPermissions.BACKGROUND}")

        val client = HealthConnectClient.getOrCreate(context)
        val granted = runBlocking { client.permissionController.getGrantedPermissions() }
        val missing = (HealthPermissions.dataPermissions + writePermissions) - granted
        assertTrue("Health Connect permissions not granted via pm grant: $missing", missing.isEmpty())
        return client
    }

    /** Runs a shell command as the shell user and returns its stdout (stderr is not captured by UiAutomation). */
    fun shell(command: String): String {
        val pfd: ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }
}
