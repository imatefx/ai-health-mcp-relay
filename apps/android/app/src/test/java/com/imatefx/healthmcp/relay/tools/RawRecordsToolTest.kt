package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Volume
import com.imatefx.healthmcp.health.HealthType
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawRecordsToolTest {
    private val tool = RawRecordsTool()
    private val client = fakeClient()

    private val instantTypes = setOf(
        HealthType.RESTING_HEART_RATE, HealthType.HRV_RMSSD, HealthType.OXYGEN_SATURATION, HealthType.BLOOD_PRESSURE,
        HealthType.WEIGHT, HealthType.BODY_FAT, HealthType.HEIGHT,
    )
    private val s = at("2026-12-01", "06:00")
    private val e = at("2026-12-01", "06:30")

    /** One record per supported type plus the expected `data` object (as JSON text) for it. */
    private val samples: Map<HealthType, Pair<Record, String>> = mapOf(
        HealthType.STEPS to (StepsRecord(s, OFFSET, e, OFFSET, 1234, meta()) to """{"count":1234}"""),
        HealthType.DISTANCE to (DistanceRecord(s, OFFSET, e, OFFSET, Length.meters(1500.5), meta()) to """{"meters":1500.5}"""),
        HealthType.ACTIVE_CALORIES to (ActiveCaloriesBurnedRecord(s, OFFSET, e, OFFSET, Energy.kilocalories(88.5), meta()) to """{"kcal":88.5}"""),
        HealthType.TOTAL_CALORIES to (TotalCaloriesBurnedRecord(s, OFFSET, e, OFFSET, Energy.kilocalories(120.0), meta()) to """{"kcal":120.0}"""),
        HealthType.EXERCISE to (
            ExerciseSessionRecord(s, OFFSET, e, OFFSET, meta(), ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL, "Laps", "50 m pool") to
                """{"exerciseType":${ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL},"exerciseTypeName":"swimming_pool","title":"Laps","notes":"50 m pool"}"""
            ),
        HealthType.SLEEP to (
            SleepSessionRecord(
                s, OFFSET, e, OFFSET, meta(), title = null,
                stages = listOf(SleepSessionRecord.Stage(s, e, SleepSessionRecord.STAGE_TYPE_REM)),
            ) to """{"title":null,"stages":[{"stage":"rem","start":"2026-12-01T00:30:00Z","end":"2026-12-01T01:00:00Z"}]}"""
            ),
        HealthType.HEART_RATE to (
            HeartRateRecord(s, OFFSET, e, OFFSET, listOf(HeartRateRecord.Sample(s, 61), HeartRateRecord.Sample(s.plusSeconds(60), 64)), meta()) to
                """{"samples":[{"time":"2026-12-01T00:30:00Z","bpm":61},{"time":"2026-12-01T00:31:00Z","bpm":64}]}"""
            ),
        HealthType.RESTING_HEART_RATE to (RestingHeartRateRecord(s, OFFSET, 55, meta()) to """{"bpm":55}"""),
        HealthType.HRV_RMSSD to (HeartRateVariabilityRmssdRecord(s, OFFSET, 42.5, meta()) to """{"ms":42.5}"""),
        HealthType.OXYGEN_SATURATION to (OxygenSaturationRecord(s, OFFSET, Percentage(98.0), meta()) to """{"percent":98.0}"""),
        HealthType.BLOOD_PRESSURE to (
            BloodPressureRecord(
                s, OFFSET, meta(), Pressure.millimetersOfMercury(118.0), Pressure.millimetersOfMercury(76.0),
                BloodPressureRecord.BODY_POSITION_LYING_DOWN, BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_UPPER_ARM,
            ) to """{"systolic":118.0,"diastolic":76.0,"bodyPosition":"lying_down","measurementLocation":"right_upper_arm"}"""
            ),
        HealthType.WEIGHT to (WeightRecord(s, OFFSET, Mass.kilograms(71.5), meta()) to """{"kg":71.5}"""),
        HealthType.BODY_FAT to (BodyFatRecord(s, OFFSET, Percentage(19.5), meta()) to """{"percent":19.5}"""),
        HealthType.HEIGHT to (HeightRecord(s, OFFSET, Length.meters(1.75), meta()) to """{"meters":1.75}"""),
        HealthType.NUTRITION to (
            NutritionRecord(
                startTime = s, startZoneOffset = OFFSET, endTime = e, endZoneOffset = OFFSET, metadata = meta(),
                name = "Toast", mealType = MealType.MEAL_TYPE_SNACK, energy = Energy.kilocalories(150.0),
                protein = Mass.grams(5.0), totalFat = Mass.grams(2.0), totalCarbohydrate = Mass.grams(27.0),
            ) to """{"name":"Toast","mealType":"snack","energyKcal":150.0,"proteinG":5.0,"fatG":2.0,"carbsG":27.0}"""
            ),
        HealthType.HYDRATION to (HydrationRecord(s, OFFSET, e, OFFSET, Volume.liters(0.25), meta()) to """{"liters":0.25}"""),
    )

    @Test
    fun everyTypeIsMappedWithIdentityUtcTimesOffsetAndData() {
        assertEquals("a sample for every HealthType", HealthType.entries.toSet(), samples.keys)
        client.seed(samples.values.map { it.first })
        for ((type, sample) in samples) {
            val out = tool.run(testEnv(client), args("type" to type.wireName))
            assertEquals(type.wireName, out.str("type"))
            assertEquals("2026-12-01", out.str("from"))
            assertEquals("2026-12-01", out.str("to"))
            assertEquals(1L, out.long("count"))
            assertFalse(out.bool("truncated"))
            val r = out.objects("records").single()
            assertEquals(type.wireName, r.str("type"))
            assertTrue(type.wireName, r.str("id").startsWith("testHCid"))
            assertEquals(SHEALTH, r.str("source"))
            assertEquals("2026-12-01T00:30:00Z", r.str("start"))
            // Instantaneous records report end == start; interval records their real end.
            assertEquals(type.wireName, if (type in instantTypes) "2026-12-01T00:30:00Z" else "2026-12-01T01:00:00Z", r.str("end"))
            assertEquals("+05:30", r.str("zoneOffset"))
            assertEquals("2026-12-01T06:00:00Z", r.str("lastModified"))
            assertEquals(type.wireName, sample.second, r.obj("data").toString())
        }
    }

    @Test
    fun limitCapsRecordsAndSetsTruncated() {
        client.seed((0 until 7).map { i -> StepsRecord(s.plusSeconds(i * 60L), OFFSET, s.plusSeconds(i * 60L + 30), OFFSET, i + 1L, meta()) })
        val limited = tool.run(testEnv(client), args("type" to "steps", "limit" to 5))
        assertEquals(5L, limited.long("count"))
        assertTrue(limited.bool("truncated"))
        assertFalse("note" in limited)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), limited.objects("records").map { it.obj("data").long("count") })

        val all = tool.run(testEnv(client), args("type" to "steps", "limit" to 7))
        assertEquals(7L, all.long("count"))
        assertFalse(all.bool("truncated"))
    }

    @Test
    fun defaultRangeIsTodayOnlyAndDefaultLimitIs100() {
        client.seed(
            StepsRecord(at("2026-11-30", "10:00"), OFFSET, at("2026-11-30", "10:30"), OFFSET, 10, meta()),
            StepsRecord(at("2026-12-01", "00:00"), OFFSET, at("2026-12-01", "00:30"), OFFSET, 20, meta()),
        )
        client.seed((0 until 101).map { i -> HydrationRecord(s.plusSeconds(i * 10L), OFFSET, s.plusSeconds(i * 10L + 5), OFFSET, Volume.liters(0.1), meta()) })
        val steps = tool.run(testEnv(client), args("type" to "steps"))
        assertEquals(listOf(20L), steps.objects("records").map { it.obj("data").long("count") })
        val hydration = tool.run(testEnv(client), args("type" to "hydration"))
        assertEquals(100L, hydration.long("count"))
        assertTrue(hydration.bool("truncated"))
    }

    /**
     * The range end is local midnight after `to`: 00:15 local on 12-02 (18:45 UTC on 12-01) is excluded and 23:50
     * local on 12-01 is included, while the records themselves keep UTC times as documented.
     */
    @Test
    fun rangeEndIsLocalMidnightNotUtc() {
        client.seed(
            StepsRecord(at("2026-12-01", "23:50"), OFFSET, at("2026-12-01", "23:55"), OFFSET, 31, meta()),
            StepsRecord(at("2026-12-02", "00:15"), OFFSET, at("2026-12-02", "00:20"), OFFSET, 32, meta()),
        )
        val out = tool.run(testEnv(client), args("type" to "steps", "from" to "2026-12-01", "to" to "2026-12-01"))
        val r = out.objects("records").single()
        assertEquals(31L, r.obj("data").long("count"))
        assertEquals("2026-12-01T18:20:00Z", r.str("start"))
    }

    @Test
    fun oversizedResultsStopEarlyWithANote() {
        // Each record serialises to roughly 240 KB of samples, so the second one crosses the ~400 KB budget.
        client.seed((0 until 3).map { r ->
            val start = s.plusSeconds(r * 7200L)
            HeartRateRecord(start, OFFSET, start.plusSeconds(6000), OFFSET, (0 until 6000).map { HeartRateRecord.Sample(start.plusSeconds(it.toLong()), 60L + it % 40) }, meta())
        })
        val out = tool.run(testEnv(client), args("type" to "heart_rate", "to" to "2026-12-01"))
        assertEquals(1L, out.long("count"))
        assertTrue(out.bool("truncated"))
        assertTrue(out.str("note").contains("~400 KB"))
        assertEquals(6000, out.objects("records").single().obj("data")["samples"]!!.jsonArray.size)
        // And the whole result still fits the registry's 512 KiB result budget.
        val outcome = callTool(tool, testEnv(client), args("type" to "heart_rate"))
        assertFalse(outcome.text, outcome.isError)
    }

    @Test
    fun argumentValidation() {
        assertToolError(tool, testEnv(client), args(), "'type' is required")
        assertToolError(tool, testEnv(client), args("type" to "blood_sugar"), "'type' must be one of", "blood_sugar")
        assertToolError(tool, testEnv(client), args("type" to "steps", "limit" to 0), "'limit' must be between 1 and 500")
        assertToolError(tool, testEnv(client), args("type" to "steps", "limit" to 501), "'limit' must be between 1 and 500")
        assertToolError(tool, testEnv(client), args("type" to "steps", "limit" to "5"), "'limit' must be an integer")
        assertToolError(tool, testEnv(client), args("type" to "steps", "from" to "2026-10-31", "to" to "2026-12-01"), "maximum for this tool is 31 days")
    }

    @Test
    fun missingPermissionForTheRequestedTypeIsAClearError() {
        assertToolError(
            tool, testEnv(client, granted = HealthType.entries.toSet() - HealthType.BLOOD_PRESSURE), args("type" to "blood_pressure"),
            "Permission for blood_pressure data not granted on the phone",
        )
    }
}
