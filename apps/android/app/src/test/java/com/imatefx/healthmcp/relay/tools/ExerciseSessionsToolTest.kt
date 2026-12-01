package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.testing.stubs.MutableStub
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import com.imatefx.healthmcp.health.HealthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ExerciseSessionsToolTest {
    private val tool = ExerciseSessionsTool()
    private val client = fakeClient()

    private fun session(start: Instant, end: Instant, type: Int, title: String? = null) =
        ExerciseSessionRecord(start, OFFSET, end, OFFSET, meta(), type, title)

    private val run = session(at("2026-11-28", "07:00"), at("2026-11-28", "07:42").plusSeconds(30), ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, "Morning run")
    // Starts 23:30 local on 11-29 and ends after midnight: dated by its local START date.
    private val lateYoga = session(at("2026-11-29", "23:30"), at("2026-11-30", "00:20"), ExerciseSessionRecord.EXERCISE_TYPE_YOGA)

    private fun allMetrics() = Aggregates {
        aggregation(
            mapOf(
                DistanceRecord.DISTANCE_TOTAL to Length.meters(5012.0),
                ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL to Energy.kilocalories(321.4),
                HeartRateRecord.BPM_AVG to 150L,
                HeartRateRecord.BPM_MAX to 178L,
            ).filterKeys { k -> k in it.metricSet }
        )
    }

    @Test
    fun sessionsHaveTypeDurationSourceAndPerSessionAggregates() {
        client.seed(run, lateYoga)
        val agg = allMetrics().installOn(client)
        val out = tool.run(testEnv(client), args("from" to "2026-11-28", "to" to "2026-11-30"))

        assertEquals(emptyList<String>(), out.strings("skippedMetrics"))
        assertFalse(out.bool("truncated"))
        assertFalse("aggregateError" in out)
        val byType = out.objects("sessions").associateBy { it.str("exerciseTypeName") }
        val r = byType.getValue("running")
        assertEquals("2026-11-28", r.str("date"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING.toLong(), r.long("exerciseType"))
        assertEquals("Morning run", r.str("title"))
        assertEquals("2026-11-28T07:00+05:30", r.str("start"))
        assertEquals(42L, r.long("durationMinutes"))
        assertEquals(SHEALTH, r.str("source"))
        assertEquals(5.01, r.dbl("distanceKm"), 0.0)
        assertEquals(321.0, r.dbl("activeKcal"), 0.0)
        assertEquals(150L, r.long("heartRateAvg"))
        assertEquals(178L, r.long("heartRateMax"))

        val y = byType.getValue("yoga")
        assertEquals("2026-11-29", y.str("date"))
        assertEquals(50L, y.long("durationMinutes"))
        assertFalse("title" in y)

        // One aggregate per session, over exactly that session's window.
        assertEquals(
            setOf(run.startTime to run.endTime, lateYoga.startTime to lateYoga.endTime),
            agg.requests.map { it.filter.startTime to it.filter.endTime }.toSet(),
        )
    }

    /** 01:30 local on 11-30 is 20:00 UTC on 11-29: the session is dated (and timed) in the phone zone. */
    @Test
    fun sessionJustAfterLocalMidnightIsDatedInThePhoneZoneNotUtc() {
        client.seed(
            session(at("2026-11-30", "01:30"), at("2026-11-30", "02:10"), ExerciseSessionRecord.EXERCISE_TYPE_WALKING),
            // 00:20 local on 12-01 (11-30 in UTC): outside the requested local range.
            session(at("2026-12-01", "00:20"), at("2026-12-01", "00:50"), ExerciseSessionRecord.EXERCISE_TYPE_BIKING),
        )
        val out = tool.run(testEnv(client, granted = setOf(HealthType.EXERCISE)), args("from" to "2026-11-30", "to" to "2026-11-30"))
        val s = out.objects("sessions").single()
        assertEquals("walking", s.str("exerciseTypeName"))
        assertEquals("2026-11-30", s.str("date"))
        assertEquals("2026-11-30T01:30+05:30", s.str("start"))
        assertEquals("2026-11-30T02:10+05:30", s.str("end"))
        assertEquals(40L, s.long("durationMinutes"))
    }

    @Test
    fun readsNewestFirstWithinLocalDayBounds() {
        val reads = client.spyReads()
        tool.run(testEnv(client, granted = setOf(HealthType.EXERCISE)), args("from" to "2026-11-28", "to" to "2026-11-30"))
        val req = reads.single()
        assertFalse(req.ascendingOrder)
        assertEquals(at("2026-11-28", "00:00"), req.timeRangeFilter.startTime)
        assertEquals(at("2026-12-01", "00:00"), req.timeRangeFilter.endTime)
    }

    @Test
    fun metricsWithoutPermissionAreSkippedAndNotAggregated() {
        client.seed(run)
        // No aggregate stub installed: the fake throws if the tool calls aggregate.
        val out = tool.run(testEnv(client, granted = setOf(HealthType.EXERCISE)), args("from" to "2026-11-28", "to" to "2026-11-28"))
        assertEquals(listOf("distance", "active_calories", "heart_rate"), out.strings("skippedMetrics"))
        val s = out.objects("sessions").single()
        listOf("distanceKm", "activeKcal", "heartRateAvg", "heartRateMax").forEach { assertFalse(it, it in s) }
        assertFalse("aggregateError" in out)
    }

    @Test
    fun onlyPermittedMetricsAreRequested() {
        client.seed(run)
        val agg = allMetrics().installOn(client)
        val out = tool.run(testEnv(client, granted = setOf(HealthType.EXERCISE, HealthType.DISTANCE)), args("from" to "2026-11-28", "to" to "2026-11-28"))
        assertEquals(setOf<AggregateMetric<*>>(DistanceRecord.DISTANCE_TOTAL), agg.requests.single().metricSet)
        val s = out.objects("sessions").single()
        assertEquals(5.01, s.dbl("distanceKm"), 0.0)
        assertFalse("heartRateAvg" in s)
    }

    @Test
    fun aggregateFailureStopsFurtherAggregatesButKeepsSessions() {
        client.seed(run, lateYoga)
        var calls = 0
        client.overrides.aggregate = MutableStub(defaultHandler = { calls++; throw IllegalStateException("rate limited") })
        val out = tool.run(testEnv(client), args("from" to "2026-11-28", "to" to "2026-11-30"))
        assertEquals(1, calls)
        assertEquals(2, out.objects("sessions").size)
        out.objects("sessions").forEach { assertFalse("distanceKm" in it) }
        assertEquals("Per-session metrics stopped after an error: rate limited", out.str("aggregateError"))
    }

    @Test
    fun atMostThreeHundredSessionsAndTruncatedFlag() {
        val base = at("2026-11-20", "06:00")
        client.seed((0 until 301).map { i ->
            val start = base.plusSeconds(i * 1200L)
            session(start, start.plusSeconds(600), ExerciseSessionRecord.EXERCISE_TYPE_WALKING)
        })
        val out = tool.run(testEnv(client, granted = setOf(HealthType.EXERCISE)), args("from" to "2026-11-20", "to" to "2026-11-30"))
        assertTrue(out.bool("truncated"))
        assertEquals(300, out.objects("sessions").size)
    }

    @Test
    fun defaultIsFourteenDaysAndMaxIs366() {
        val out = tool.run(testEnv(client, granted = setOf(HealthType.EXERCISE)))
        assertEquals("2026-11-18", out.str("from"))
        assertEquals("2026-12-01", out.str("to"))
        assertToolError(tool, testEnv(client), args("from" to "2025-11-30", "to" to "2026-12-01"), "is 367 days", "366")
    }

    @Test
    fun missingExercisePermissionIsAClearError() {
        assertToolError(tool, testEnv(client, granted = setOf(HealthType.DISTANCE)), args(), "Permission for exercise data not granted")
    }
}
