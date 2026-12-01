package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import com.imatefx.healthmcp.health.HealthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VitalsToolTest {
    private val tool = VitalsTool()
    private val client = fakeClient()

    private fun bp(date: String, time: String, sys: Double, dia: Double, position: Int, location: Int) =
        BloodPressureRecord(at(date, time), OFFSET, meta(), Pressure.millimetersOfMercury(sys), Pressure.millimetersOfMercury(dia), position, location)

    @Test
    fun readingsAreConvertedWithEnumNamesAndLocalTimes() {
        client.seed(
            OxygenSaturationRecord(at("2026-11-30", "03:10"), OFFSET, Percentage(97.46), meta()),
            bp("2026-11-30", "08:05", 120.4, 79.6, BloodPressureRecord.BODY_POSITION_SITTING_DOWN, BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_UPPER_ARM),
            bp("2026-11-30", "21:00", 131.0, 85.0, BloodPressureRecord.BODY_POSITION_UNKNOWN, BloodPressureRecord.MEASUREMENT_LOCATION_UNKNOWN),
            // Outside the requested range.
            OxygenSaturationRecord(at("2026-11-28", "03:10"), OFFSET, Percentage(90.0), meta()),
        )
        val out = tool.run(testEnv(client), args("from" to "2026-11-29", "to" to "2026-11-30"))

        assertEquals(emptyList<String>(), out.strings("skipped"))
        assertFalse(out.bool("oxygenSaturationTruncated"))
        val spo2 = out.objects("oxygenSaturation").single()
        assertEquals("2026-11-30T03:10+05:30", spo2.str("time"))
        assertEquals(97.5, spo2.dbl("percent"), 0.0)
        assertEquals(SHEALTH, spo2.str("source"))

        val readings = out.objects("bloodPressure")
        assertEquals(2, readings.size)
        assertEquals(120.0, readings[0].dbl("systolic"), 0.0)
        assertEquals(80.0, readings[0].dbl("diastolic"), 0.0)
        assertEquals("sitting_down", readings[0].str("bodyPosition"))
        assertEquals("left_upper_arm", readings[0].str("measurementLocation"))
        assertTrue(readings[1].isJsonNull("bodyPosition"))
        assertTrue(readings[1].isJsonNull("measurementLocation"))
        assertFalse(out.bool("bloodPressureTruncated"))
    }

    /**
     * Range bounds and times are local: 02:00 local on `from` (20:30 UTC the day before) is in, 00:30 local the day
     * after `to` (still `to` in UTC) is out, and times are rendered in the phone zone.
     */
    @Test
    fun readingsNearLocalMidnightUseThePhoneZone() {
        client.seed(
            OxygenSaturationRecord(at("2026-11-30", "02:00"), OFFSET, Percentage(95.0), meta()),
            OxygenSaturationRecord(at("2026-11-29", "23:50"), OFFSET, Percentage(91.0), meta()),
            OxygenSaturationRecord(at("2026-12-01", "00:30"), OFFSET, Percentage(92.0), meta()),
            bp("2026-11-30", "23:59", 125.0, 82.0, BloodPressureRecord.BODY_POSITION_UNKNOWN, BloodPressureRecord.MEASUREMENT_LOCATION_UNKNOWN),
            bp("2026-12-01", "01:00", 140.0, 90.0, BloodPressureRecord.BODY_POSITION_UNKNOWN, BloodPressureRecord.MEASUREMENT_LOCATION_UNKNOWN),
        )
        val out = tool.run(testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30"))
        val spo2 = out.objects("oxygenSaturation").single()
        assertEquals("2026-11-30T02:00+05:30", spo2.str("time"))
        assertEquals(95.0, spo2.dbl("percent"), 0.0)
        val bp = out.objects("bloodPressure").single()
        assertEquals("2026-11-30T23:59+05:30", bp.str("time"))
        assertEquals(125.0, bp.dbl("systolic"), 0.0)
    }

    @Test
    fun onlyPermittedKindIsReadAndOtherIsSkipped() {
        client.seed(bp("2026-11-30", "08:05", 120.0, 80.0, BloodPressureRecord.BODY_POSITION_STANDING_UP, BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_WRIST))
        val out = tool.run(testEnv(client, granted = setOf(HealthType.BLOOD_PRESSURE)), args("from" to "2026-11-30"))
        assertEquals(listOf("oxygen_saturation"), out.strings("skipped"))
        assertFalse("oxygenSaturation" in out)
        assertFalse("oxygenSaturationTruncated" in out)
        assertEquals("standing_up", out.objects("bloodPressure").single().str("bodyPosition"))
        assertEquals("right_wrist", out.objects("bloodPressure").single().str("measurementLocation"))
    }

    @Test
    fun defaultIsThirtyDaysAndMaxIs366() {
        val out = tool.run(testEnv(client))
        assertEquals("2026-11-02", out.str("from"))
        assertEquals("2026-12-01", out.str("to"))
        assertToolError(tool, testEnv(client), args("from" to "2025-11-30", "to" to "2026-12-01"), "maximum for this tool is 366 days")
    }

    @Test
    fun noVitalsPermissionIsAClearError() {
        assertToolError(
            tool, testEnv(client, granted = setOf(HealthType.HEART_RATE)), args(),
            "Permission for oxygen_saturation and blood_pressure data not granted on the phone",
        )
    }
}

class BodyMeasurementsToolTest {
    private val tool = BodyMeasurementsTool()
    private val client = fakeClient()

    @Test
    fun readingsAreConvertedAndRounded() {
        client.seed(
            WeightRecord(at("2026-11-30", "07:00"), OFFSET, Mass.kilograms(72.456), meta()),
            BodyFatRecord(at("2026-11-30", "07:00"), OFFSET, Percentage(18.25), meta()),
            HeightRecord(at("2026-10-01", "09:00"), OFFSET, Length.meters(1.7756), meta()),
        )
        val out = tool.run(testEnv(client))

        assertEquals("2026-09-03", out.str("from"))
        assertEquals(emptyList<String>(), out.strings("skipped"))
        val w = out.objects("weight").single()
        assertEquals(72.46, w.dbl("kg"), 0.0)
        assertEquals("2026-11-30T07:00+05:30", w.str("time"))
        assertEquals(SHEALTH, w.str("source"))
        assertEquals(18.3, out.objects("bodyFat").single().dbl("percent"), 0.0)
        assertEquals(1.776, out.objects("height").single().dbl("meters"), 0.0)
        listOf("weightTruncated", "bodyFatTruncated", "heightTruncated").forEach { assertFalse(it, out.bool(it)) }
    }

    /** Same local-midnight boundaries for body measurements. */
    @Test
    fun readingsNearLocalMidnightUseThePhoneZone() {
        client.seed(
            WeightRecord(at("2026-11-30", "00:30"), OFFSET, Mass.kilograms(71.0), meta()),
            WeightRecord(at("2026-11-29", "23:30"), OFFSET, Mass.kilograms(79.0), meta()),
            WeightRecord(at("2026-12-01", "00:10"), OFFSET, Mass.kilograms(78.0), meta()),
            BodyFatRecord(at("2026-11-30", "03:00"), OFFSET, Percentage(20.0), meta()),
            HeightRecord(at("2026-11-30", "04:59"), OFFSET, Length.meters(1.8), meta()),
        )
        val out = tool.run(testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30"))
        val w = out.objects("weight").single()
        assertEquals("2026-11-30T00:30+05:30", w.str("time"))
        assertEquals(71.0, w.dbl("kg"), 0.0)
        assertEquals("2026-11-30T03:00+05:30", out.objects("bodyFat").single().str("time"))
        assertEquals("2026-11-30T04:59+05:30", out.objects("height").single().str("time"))
    }

    @Test
    fun onlyPermittedKindsAreRead() {
        client.seed(WeightRecord(at("2026-11-30", "07:00"), OFFSET, Mass.kilograms(70.0), meta()))
        val out = tool.run(testEnv(client, granted = setOf(HealthType.WEIGHT)))
        assertEquals(listOf("body_fat", "height"), out.strings("skipped"))
        assertEquals(1, out.objects("weight").size)
        assertFalse("bodyFat" in out)
        assertFalse("height" in out)
    }

    /** Exercises readAll paging across three pages (1000 + 1000 + 1) and the 2000-reading cap. */
    @Test
    fun moreThanTheReadLimitIsTruncatedAfterPaging() {
        val start = at("2026-11-01", "00:00")
        client.seed((0 until DEFAULT_READ_LIMIT + 1).map { i ->
            WeightRecord(start.plusSeconds(i * 60L), OFFSET, Mass.kilograms(70.0 + i / 10_000.0), meta())
        })
        val reads = client.spyReads()
        val out = tool.run(testEnv(client, granted = setOf(HealthType.WEIGHT)), args("from" to "2026-11-01", "to" to "2026-11-30"))
        assertTrue(out.bool("weightTruncated"))
        val weights = out.objects("weight")
        assertEquals(DEFAULT_READ_LIMIT, weights.size)
        assertEquals("2026-11-01T00:00+05:30", weights.first().str("time"))
        assertEquals(listOf(1000, 1000, 1), reads.map { it.pageSize })
        assertEquals(listOf(null, "1000", "2000"), reads.map { it.pageToken })
    }

    @Test
    fun exactlyTheReadLimitIsNotTruncated() {
        val start = at("2026-11-01", "00:00")
        client.seed((0 until DEFAULT_READ_LIMIT).map { i -> WeightRecord(start.plusSeconds(i * 60L), OFFSET, Mass.kilograms(70.0), meta()) })
        val out = tool.run(testEnv(client, granted = setOf(HealthType.WEIGHT)), args("from" to "2026-11-01", "to" to "2026-11-30"))
        assertFalse(out.bool("weightTruncated"))
        assertEquals(DEFAULT_READ_LIMIT, out.objects("weight").size)
    }

    @Test
    fun maxSpanIs731Days() {
        tool.run(testEnv(client), args("from" to "2024-11-30", "to" to "2026-11-30")) // 731 days: allowed
        assertToolError(tool, testEnv(client), args("from" to "2024-11-29", "to" to "2026-11-30"), "is 732 days", "maximum for this tool is 731 days")
    }

    @Test
    fun noBodyPermissionIsAClearError() {
        assertToolError(tool, testEnv(client, granted = setOf(HealthType.STEPS)), args(), "Permission for weight, body_fat and height data not granted")
    }
}
