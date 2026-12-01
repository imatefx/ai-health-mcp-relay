package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Volume
import com.imatefx.healthmcp.health.HealthConnectGateway.Availability
import com.imatefx.healthmcp.health.HealthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.Period

class DailySummariesToolTest {
    private val tool = DailySummariesTool()
    private val client = fakeClient()

    private fun fullDay(day: LocalDate): Map<AggregateMetric<*>, Any> = mapOf(
        StepsRecord.COUNT_TOTAL to 1000L + day.dayOfMonth,
        DistanceRecord.DISTANCE_TOTAL to Length.meters(5234.567),
        ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL to Energy.kilocalories(345.6),
        TotalCaloriesBurnedRecord.ENERGY_TOTAL to Energy.kilocalories(2100.4),
        ExerciseSessionRecord.EXERCISE_DURATION_TOTAL to Duration.ofMinutes(45).plusSeconds(59),
        HeartRateRecord.BPM_MIN to 52L,
        HeartRateRecord.BPM_AVG to 71L,
        HeartRateRecord.BPM_MAX to 160L,
        RestingHeartRateRecord.BPM_AVG to 58L,
        HydrationRecord.VOLUME_TOTAL to Volume.liters(1.2345),
        NutritionRecord.ENERGY_TOTAL to Energy.kilocalories(1999.5),
    )

    @Test
    fun defaultRangeIsLastSevenDaysAndEveryDayIsListed() {
        val daily = DailyAggregates { fullDay(it) to setOf(SHEALTH) }.installOn(client)
        val out = tool.run(testEnv(client, granted = HealthType.entries.toSet() - HealthType.SLEEP))

        assertEquals("2026-11-25", out.str("from"))
        assertEquals("2026-12-01", out.str("to"))
        assertEquals("Asia/Kolkata", out.str("timezone"))
        assertEquals((25..30).map { "2026-11-%02d".format(it) } + "2026-12-01", out.objects("days").map { it.str("date") })
        assertEquals(1, daily.requests.size)
        assertEquals(Period.ofDays(1), daily.requests.single().slicer)
    }

    /**
     * REGRESSION: Health Connect drops records that start exactly at the filter start from the first bucket.
     * The tool must ask from the day before `from` and must not leak that padding bucket into the output.
     */
    @Test
    fun firstDayAggregationIsPaddedOneDayAndPaddingBucketIsDropped() {
        // The stub reproduces the quirk: the request's first bucket comes back empty.
        val daily = DailyAggregates { day ->
            mapOf<AggregateMetric<*>, Any>(StepsRecord.COUNT_TOTAL to 8_000L + day.dayOfMonth) to setOf(SHEALTH)
        }.installOn(client)

        val out = tool.run(testEnv(client, granted = setOf(HealthType.STEPS)), args("from" to "2026-11-28", "to" to "2026-11-30"))

        val filter = daily.requests.single().filter
        assertEquals(LocalDate.of(2026, 11, 27).atStartOfDay(), filter.localStartTime)
        assertEquals(LocalDate.of(2026, 12, 1).atStartOfDay(), filter.localEndTime)
        val days = out.objects("days")
        assertEquals(listOf("2026-11-28", "2026-11-29", "2026-11-30"), days.map { it.str("date") })
        // The first requested day keeps its own total (it would be null without padding).
        assertEquals(listOf(8_028L, 8_029L, 8_030L), days.map { it.long("steps") })
        assertEquals(listOf(listOf(SHEALTH)), days.take(1).map { it.strings("dataOrigins") })
    }

    @Test
    fun valuesAreConvertedAndRounded() {
        DailyAggregates { fullDay(it) to setOf(SHEALTH, FIT) }.installOn(client)
        val out = tool.run(
            testEnv(client, granted = HealthType.entries.toSet() - HealthType.SLEEP),
            args("from" to "2026-11-30", "to" to "2026-11-30"),
        )
        val day = out.objects("days").single()
        assertEquals(1030L, day.long("steps"))
        assertEquals(5.23, day.dbl("distanceKm"), 0.0)
        assertEquals(346.0, day.dbl("activeKcal"), 0.0)
        assertEquals(2100.0, day.dbl("totalKcal"), 0.0)
        assertEquals(45L, day.long("exerciseMinutes"))
        assertEquals(52L, day.long("heartRateMin"))
        assertEquals(71L, day.long("heartRateAvg"))
        assertEquals(160L, day.long("heartRateMax"))
        assertEquals(58L, day.long("restingHeartRateAvg"))
        assertEquals(1.23, day.dbl("hydrationLiters"), 0.0)
        assertEquals(2000.0, day.dbl("foodEnergyKcal"), 0.0)
        assertEquals(listOf(FIT, SHEALTH), day.strings("dataOrigins"))
        assertTrue(day.isJsonNull("sleepMinutes"))
        assertEquals(listOf("sleep"), out.strings("skippedMetrics"))
    }

    @Test
    fun sleepIsDatedByLocalEndDateAndAggregatedOverThatDaysSessions() {
        // Night before `from` ending on `from`: must count for `from` (read starts a day early).
        client.seed(
            SleepSessionRecord(at("2026-11-27", "23:00"), OFFSET, at("2026-11-28", "06:30"), OFFSET, meta()),
            // Night + afternoon nap both ending 11-29: one aggregate over the span of both.
            SleepSessionRecord(at("2026-11-28", "23:30"), OFFSET, at("2026-11-29", "07:00"), OFFSET, meta()),
            SleepSessionRecord(at("2026-11-29", "14:00"), OFFSET, at("2026-11-29", "14:40"), OFFSET, meta()),
            // Read (starts a day early) but ends before `from`: excluded.
            SleepSessionRecord(at("2026-11-27", "01:00"), OFFSET, at("2026-11-27", "06:00"), OFFSET, meta()),
            // Ends after `to`: excluded.
            SleepSessionRecord(at("2026-11-30", "23:00"), OFFSET, at("2026-12-01", "06:00"), OFFSET, meta()),
        )
        val sleepAgg = Aggregates { req ->
            val f = req.filter
            val minutes = Duration.between(f.startTime, f.endTime).toMinutes()
            // Pretend Health Connect de-duplicated to "span minus 7h of gap" for the two-session day.
            val total = if (minutes > 15 * 60) Duration.ofMinutes(450 + 40) else Duration.ofMinutes(minutes)
            aggregation(mapOf(SleepSessionRecord.SLEEP_DURATION_TOTAL to total), setOf(FIT))
        }.installOn(client)

        val out = tool.run(testEnv(client, granted = setOf(HealthType.SLEEP)), args("from" to "2026-11-28", "to" to "2026-11-30"))

        val days = out.objects("days").associateBy { it.str("date") }
        assertEquals(450L, days.getValue("2026-11-28").long("sleepMinutes"))
        assertEquals(490L, days.getValue("2026-11-29").long("sleepMinutes"))
        assertTrue(days.getValue("2026-11-30").isJsonNull("sleepMinutes"))
        assertEquals(listOf(FIT), days.getValue("2026-11-28").strings("dataOrigins"))
        assertEquals(emptyList<String>(), days.getValue("2026-11-30").strings("dataOrigins"))

        assertEquals(2, sleepAgg.requests.size)
        val nov29 = sleepAgg.requests.map { it.filter }.single { it.startTime == at("2026-11-28", "23:30") }
        assertEquals(at("2026-11-29", "14:40"), nov29.endTime)
        assertEquals(setOf<AggregateMetric<*>>(SleepSessionRecord.SLEEP_DURATION_TOTAL), sleepAgg.requests[0].metricSet)
        // Steps etc. were not permitted, so their fields are null and listed as skipped.
        assertTrue(days.getValue("2026-11-29").isJsonNull("steps"))
        assertEquals(9, out.strings("skippedMetrics").size)
    }

    @Test
    fun onlyPermittedMetricsAreRequested() {
        val daily = DailyAggregates { fullDay(it) to setOf(SHEALTH) }.installOn(client)
        val out = tool.run(
            testEnv(client, granted = setOf(HealthType.STEPS, HealthType.HEART_RATE)),
            args("from" to "2026-11-30", "to" to "2026-11-30"),
        )
        assertEquals(
            setOf<AggregateMetric<*>>(StepsRecord.COUNT_TOTAL, HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX),
            daily.requests.single().metricSet,
        )
        assertEquals(
            listOf("distance", "active_calories", "total_calories", "exercise", "sleep", "resting_heart_rate", "hydration", "nutrition"),
            out.strings("skippedMetrics"),
        )
        val day = out.objects("days").single()
        assertEquals(1030L, day.long("steps"))
        listOf("distanceKm", "activeKcal", "totalKcal", "exerciseMinutes", "sleepMinutes", "restingHeartRateAvg", "hydrationLiters", "foodEnergyKcal")
            .forEach { assertTrue(it, day.isJsonNull(it)) }
    }

    @Test
    fun noPermissionAtAllIsAnError() {
        assertToolError(tool, testEnv(client, granted = emptySet()), args(), "No permission for any daily summary metric", "steps")
    }

    @Test
    fun spanOverNinetyTwoDaysIsRejectedAndNinetyTwoIsAllowed() {
        DailyAggregates { null }.installOn(client)
        assertToolError(tool, testEnv(client), args("from" to "2026-08-30", "to" to "2026-11-30"), "is 93 days", "maximum for this tool is 92 days")
        val out = tool.run(testEnv(client, granted = setOf(HealthType.STEPS)), args("from" to "2026-09-01", "to" to "2026-12-01"))
        assertEquals(92, out.objects("days").size)
    }

    @Test
    fun healthConnectMissingIsAnError() {
        assertToolError(
            tool, testEnv(client = null, availability = Availability.NOT_INSTALLED_OR_UPDATE_REQUIRED), args(),
            "not installed or needs an update",
        )
    }
}
