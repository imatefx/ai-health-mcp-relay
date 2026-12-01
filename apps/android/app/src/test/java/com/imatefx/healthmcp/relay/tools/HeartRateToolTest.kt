package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.testing.stubs.MutableStub
import com.imatefx.healthmcp.health.HealthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.Period

class HeartRateToolTest {
    private val tool = HeartRateTool()
    private val client = fakeClient()
    private val padDay = LocalDate.of(2026, 11, 27)

    /** Heart rate on every day (padding day with absurd values), resting HR only on 11-28 and the padding day. */
    private fun installDaily() = DailyAggregates(reproduceFirstBucketQuirk = false) { day ->
        val hr = if (day == padDay) {
            mapOf<AggregateMetric<*>, Any>(HeartRateRecord.BPM_MIN to 1L, HeartRateRecord.BPM_AVG to 2L, HeartRateRecord.BPM_MAX to 3L)
        } else if (day == LocalDate.of(2026, 11, 29)) {
            emptyMap() // no heart rate that day: no row
        } else {
            mapOf<AggregateMetric<*>, Any>(HeartRateRecord.BPM_MIN to 50L + day.dayOfMonth, HeartRateRecord.BPM_AVG to 70L, HeartRateRecord.BPM_MAX to 150L)
        }
        val resting = when (day) {
            padDay -> mapOf<AggregateMetric<*>, Any>(RestingHeartRateRecord.BPM_AVG to 999L)
            LocalDate.of(2026, 11, 28) -> mapOf<AggregateMetric<*>, Any>(RestingHeartRateRecord.BPM_AVG to 57L)
            else -> emptyMap()
        }
        (hr + resting) to setOf(SHEALTH)
    }.installOn(client)

    @Test
    fun dailyBucketsArePaddedOneDayAndPaddingIsDropped() {
        val daily = installDaily()
        val out = tool.run(testEnv(client), args("from" to "2026-11-28", "to" to "2026-11-30"))

        assertEquals("day", out.str("bucket"))
        // Heart rate + resting heart rate requests, both padded to the day before `from` (regression).
        assertEquals(2, daily.requests.size)
        daily.requests.forEach {
            assertEquals(padDay.atStartOfDay(), it.filter.localStartTime)
            assertEquals(LocalDate.of(2026, 12, 1).atStartOfDay(), it.filter.localEndTime)
            assertEquals(Period.ofDays(1), it.slicer)
        }
        assertEquals(
            setOf<AggregateMetric<*>>(HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MAX),
            daily.requests[0].metricSet,
        )

        val rows = out.objects("heartRate")
        assertEquals(listOf("2026-11-28", "2026-11-30"), rows.map { it.str("date") })
        assertEquals(78L, rows[0].long("min"))
        assertEquals(70L, rows[0].long("avg"))
        assertEquals(150L, rows[0].long("max"))
        assertFalse(out.toString().contains("999"))

        val dailyRows = out.objects("daily")
        assertEquals(listOf("2026-11-28"), dailyRows.map { it.str("date") })
        assertEquals(57L, dailyRows.single().long("restingHeartRateAvg"))
        assertFalse("hrvRmssdAvgMs" in dailyRows.single())
    }

    /** REGRESSION for hourly buckets: the request must start one hour early and that hour must not be output. */
    @Test
    fun hourlyBucketsArePaddedOneHourAndPaddingHourIsDropped() {
        val hourly = HourlyAggregates { start ->
            mapOf(HeartRateRecord.BPM_MIN to 60L, HeartRateRecord.BPM_AVG to 65L + start.atZone(ZONE).hour, HeartRateRecord.BPM_MAX to 90L)
        }.installOn(client)
        DailyAggregates { null }.installOn(client)

        val out = tool.run(testEnv(client, granted = setOf(HealthType.HEART_RATE)), args("bucket" to "hour", "from" to "2026-11-30", "to" to "2026-11-30"))

        val req = hourly.requests.single()
        assertEquals(at("2026-11-29", "23:00"), req.filter.startTime)
        assertEquals(at("2026-12-01", "00:00"), req.filter.endTime)
        assertEquals(Duration.ofHours(1), req.slicer)
        val rows = out.objects("heartRate")
        assertEquals(24, rows.size)
        assertEquals("2026-11-30T00:00", rows.first().str("hour"))
        assertEquals(65L, rows.first().long("avg"))
        assertEquals("2026-11-30T23:00", rows.last().str("hour"))
        assertFalse(rows.any { it.str("hour").startsWith("2026-11-29") })
        assertFalse("date" in rows.first())
        assertEquals(listOf("resting_heart_rate", "hrv_rmssd"), out.strings("skippedMetrics"))
    }

    /**
     * The hourly stub above blanks the padding hour (first-bucket quirk), so it cannot tell whether the tool drops
     * that hour itself. Here Health Connect answers EVERY hour, padding hour (11-29 23:00 local) included, with
     * data: the tool must still emit exactly the 24 local hours of 11-30 and never the padding hour's values.
     */
    @Test
    fun nonEmptyPaddingHourIsNeverOutput() {
        val requests = mutableListOf<AggregateGroupByDurationRequest>()
        client.overrides.aggregateGroupByDuration = MutableStub(defaultHandler = { req ->
            requests += req
            val out = mutableListOf<AggregationResultGroupedByDuration>()
            var t = req.filter.startTime!!
            while (t.isBefore(req.filter.endTime!!)) {
                val padding = t == at("2026-11-29", "23:00")
                val avg = if (padding) 999L else 100L + t.atZone(ZONE).hour
                val values = mapOf<AggregateMetric<*>, Any>(HeartRateRecord.BPM_MIN to 40L, HeartRateRecord.BPM_AVG to avg, HeartRateRecord.BPM_MAX to 180L)
                out += AggregationResultGroupedByDuration(aggregation(values), t, t.plusSeconds(3600), OFFSET)
                t = t.plusSeconds(3600)
            }
            out
        })

        val out = tool.run(testEnv(client, granted = setOf(HealthType.HEART_RATE)), args("bucket" to "hour", "from" to "2026-11-30", "to" to "2026-11-30"))

        // The stub really did return a non-empty padding bucket (25 buckets for a 24-hour day).
        assertEquals(at("2026-11-29", "23:00"), requests.single().filter.startTime)
        val rows = out.objects("heartRate")
        assertEquals((0..23).map { "2026-11-30T%02d:00".format(it) }, rows.map { it.str("hour") })
        assertEquals((0..23).map { 100L + it }, rows.map { it.long("avg") })
        assertFalse(rows.any { it.long("avg") == 999L })
    }

    @Test
    fun hourBucketDefaultsToTodayAndAllowsAtMostSevenDays() {
        HourlyAggregates { null }.installOn(client)
        val out = tool.run(testEnv(client, granted = setOf(HealthType.HEART_RATE)), args("bucket" to "hour"))
        assertEquals("2026-12-01", out.str("from"))
        assertEquals("2026-12-01", out.str("to"))
        assertEquals("hour", out.str("bucket"))
        assertToolError(tool, testEnv(client), args("bucket" to "hour", "from" to "2026-11-23", "to" to "2026-11-30"), "maximum for this tool is 7 days")
    }

    @Test
    fun dayBucketDefaultsToSevenDaysAndAllowsNinetyTwo() {
        installDaily()
        val out = tool.run(testEnv(client, granted = setOf(HealthType.HEART_RATE)))
        assertEquals("2026-11-25", out.str("from"))
        assertToolError(tool, testEnv(client), args("from" to "2026-08-30", "to" to "2026-11-30"), "maximum for this tool is 92 days")
    }

    @Test
    fun hrvReadingsAreSummarisedPerLocalDay() {
        DailyAggregates { null }.installOn(client)
        client.seed(
            HeartRateVariabilityRmssdRecord(at("2026-11-30", "02:00"), OFFSET, 40.2, meta()),
            HeartRateVariabilityRmssdRecord(at("2026-11-30", "03:00"), OFFSET, 50.0, meta()),
            HeartRateVariabilityRmssdRecord(at("2026-11-30", "04:00"), OFFSET, 60.06, meta()),
            // 00:15 local on 12-01 is still 11-30 in UTC: must count for 12-01.
            HeartRateVariabilityRmssdRecord(at("2026-12-01", "00:15"), OFFSET, 33.0, meta()),
        )
        val out = tool.run(
            testEnv(client, granted = setOf(HealthType.HEART_RATE, HealthType.HRV_RMSSD)),
            args("from" to "2026-11-30", "to" to "2026-12-01"),
        )
        assertEquals(listOf("resting_heart_rate"), out.strings("skippedMetrics"))
        val days = out.objects("daily").associateBy { it.str("date") }
        val nov30 = days.getValue("2026-11-30")
        assertEquals(50.1, nov30.dbl("hrvRmssdAvgMs"), 0.0)
        assertEquals(40.2, nov30.dbl("hrvRmssdMinMs"), 0.0)
        assertEquals(60.1, nov30.dbl("hrvRmssdMaxMs"), 0.0)
        assertEquals(3L, nov30.long("hrvReadings"))
        assertTrue(nov30.isJsonNull("restingHeartRateAvg"))
        assertEquals(1L, days.getValue("2026-12-01").long("hrvReadings"))
        assertEquals(emptyList<String>(), out.objects("heartRate").map { it.str("date") })
    }

    @Test
    fun invalidBucketIsRejected() {
        assertToolError(tool, testEnv(client), args("bucket" to "week"), "'bucket' must be one of day, hour")
    }

    @Test
    fun missingHeartRatePermissionIsAClearError() {
        assertToolError(
            tool, testEnv(client, granted = setOf(HealthType.RESTING_HEART_RATE, HealthType.HRV_RMSSD)), args(),
            "Permission for heart_rate data not granted",
        )
    }
}
