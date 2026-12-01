package com.imatefx.healthmcp.e2e

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_AWAKE
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_AWAKE_IN_BED
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_DEEP
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_LIGHT
import androidx.health.connect.client.records.SleepSessionRecord.Companion.STAGE_TYPE_REM
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.reflect.KClass

/**
 * The known dataset the e2e tests seed into Health Connect, written by this app (so it is the only data origin).
 *
 * Dates are relative to the device's "today" in its own timezone so the data is always inside Health Connect's
 * 30-day read window: [day] (D) = today - 2 and [prev] (P) = D - 1. Expected tool outputs below are hand
 * computed from the records, not derived from the code under test. The zone is pinned to [E2eDevice.ZONE_ID]
 * (Asia/Kolkata, UTC+05:30) by the tests; [utcDayShapeProblems] checks the shape that relies on it.
 *
 *  - Steps: a whole-day record on D starting exactly at local midnight (5000), and 3000 on P. On Samsung phones
 *    Health Connect leaves such a record out of the FIRST aggregate bucket; the emulator's platform Health
 *    Connect may not, so this dataset cannot prove the tools pad their start. That contract is locked by the JVM
 *    tests (DailySummariesToolTest / HeartRateToolTest / NutritionToolTest, which reproduce the quirk). What the
 *    emulator CAN prove is the other half: the padding bucket is dropped, because P has its own data (below).
 *  - Sleep: night 1 ends on P (P-1 23:30 to P 06:30, 420 min, 15 min awake + 15 min awake_in_bed); night 2 ends
 *    on D (P 23:00 to D 07:00, 480 min, only light/deep/rem stages that cover the whole session).
 *  - Heart rate on D: 00:00 [50, 70], 12:00 [60, 90, 120], 18:10 [140, 170] during the run: day min 50 /
 *    avg 100 / max 170. On P: 80 bpm at 12:00 and 80 bpm at 23:30 (the latter lands in the padded hour bucket
 *    P 23:00 of an hourly D..D query, the former in the padded day bucket of a daily D..D query).
 *  - Exercise on D: walking 02:00 to 02:30 "E2E early walk" (P 20:30-21:00 UTC: the previous UTC day), and
 *    running 18:00 to 18:45 "E2E run" with 5000 m distance over the same window.
 *  - Weight on D 01:00 (P 19:30 UTC: the previous UTC day): 72.5 kg.
 *  - Blood pressure on D 09:00: 120/80 mmHg, sitting down, left upper arm. SpO2 on D 09:05: 97.5 %.
 *  - Nutrition on D 13:00 to 13:30: "E2E lunch", lunch, 500 kcal, protein 30 g, fat 20 g, carbs 50 g.
 */
class SeedData(val zone: ZoneId, today: LocalDate) {
    val day: LocalDate = today.minusDays(2)
    val prev: LocalDate = day.minusDays(1)

    fun at(date: LocalDate, hh: Int, mm: Int, ss: Int = 0): Instant =
        date.atTime(LocalTime.of(hh, mm, ss)).atZone(zone).toInstant()

    private fun off(i: Instant): ZoneOffset = zone.rules.getOffset(i)

    private fun meta(id: String) = Metadata.manualEntry(clientRecordId = "$CLIENT_ID_PREFIX$id")

    /** Local minute-precision time as the tools print it, computed independently of the app's formatter. */
    fun local(i: Instant): String = LOCAL.format(i.atZone(zone))

    val wholeDayStepsStart = at(day, 0, 0)
    val wholeDayStepsEnd = at(day, 23, 59, 59)

    val night1Start = at(prev.minusDays(1), 23, 30)
    val night1End = at(prev, 6, 30)
    val night2Start = at(prev, 23, 0)
    val night2End = at(day, 7, 0)

    val walkStart = at(day, 2, 0)
    val walkEnd = at(day, 2, 30)
    val runStart = at(day, 18, 0)
    val runEnd = at(day, 18, 45)
    val weighIn = at(day, 1, 0)

    val bloodPressureTime = at(day, 9, 0)
    val spo2Time = at(day, 9, 5)
    val lunchStart = at(day, 13, 0)
    val lunchEnd = at(day, 13, 30)

    /**
     * Empty when the zone gives the dataset its intended shape: the early walk and the weigh-in fall on D in local
     * time but on the previous UTC day, so a tool that dates or ranges by UTC puts them on P. Otherwise a list of
     * what is off (e.g. the test ran in UTC), which would make those assertions unable to catch a UTC bug.
     */
    fun utcDayShapeProblems(): List<String> = listOf(
        "walk start" to walkStart, "walk end" to walkEnd, "weigh-in" to weighIn,
    ).mapNotNull { (what, instant) ->
        val utcDate = instant.atZone(ZoneOffset.UTC).toLocalDate()
        if (utcDate == prev) null else "$what ${local(instant)} is on UTC date $utcDate, expected $prev"
    }

    fun records(): List<Record> = listOf(
        StepsRecord(
            startTime = wholeDayStepsStart, startZoneOffset = off(wholeDayStepsStart),
            endTime = wholeDayStepsEnd, endZoneOffset = off(wholeDayStepsEnd),
            count = 5000, metadata = meta("steps-whole-day"),
        ),
        StepsRecord(
            startTime = at(prev, 8, 0), startZoneOffset = off(at(prev, 8, 0)),
            endTime = at(prev, 9, 0), endZoneOffset = off(at(prev, 9, 0)),
            count = 3000, metadata = meta("steps-prev"),
        ),
        SleepSessionRecord(
            startTime = night1Start, startZoneOffset = off(night1Start),
            endTime = night1End, endZoneOffset = off(night1End),
            metadata = meta("sleep-night1"),
            stages = listOf(
                stage(night1Start, at(prev.minusDays(1), 23, 45), STAGE_TYPE_AWAKE),
                stage(at(prev.minusDays(1), 23, 45), at(prev, 2, 0), STAGE_TYPE_LIGHT),
                stage(at(prev, 2, 0), at(prev, 3, 30), STAGE_TYPE_DEEP),
                stage(at(prev, 3, 30), at(prev, 5, 0), STAGE_TYPE_REM),
                stage(at(prev, 5, 0), at(prev, 6, 15), STAGE_TYPE_LIGHT),
                stage(at(prev, 6, 15), night1End, STAGE_TYPE_AWAKE_IN_BED),
            ),
        ),
        SleepSessionRecord(
            startTime = night2Start, startZoneOffset = off(night2Start),
            endTime = night2End, endZoneOffset = off(night2End),
            metadata = meta("sleep-night2"),
            title = "E2E night",
            stages = listOf(
                stage(night2Start, at(day, 1, 0), STAGE_TYPE_LIGHT),
                stage(at(day, 1, 0), at(day, 2, 30), STAGE_TYPE_DEEP),
                stage(at(day, 2, 30), at(day, 4, 0), STAGE_TYPE_REM),
                stage(at(day, 4, 0), night2End, STAGE_TYPE_LIGHT),
            ),
        ),
        heartRate("hr-prev-noon", at(prev, 12, 0), at(prev, 12, 5), listOf(at(prev, 12, 0) to 80L)),
        heartRate("hr-prev-late", at(prev, 23, 30), at(prev, 23, 35), listOf(at(prev, 23, 30) to 80L)),
        heartRate("hr-midnight", at(day, 0, 0), at(day, 0, 6), listOf(at(day, 0, 0) to 50L, at(day, 0, 5) to 70L)),
        heartRate("hr-noon", at(day, 12, 0), at(day, 12, 10), listOf(at(day, 12, 0) to 60L, at(day, 12, 5) to 90L, at(day, 12, 9) to 120L)),
        heartRate("hr-run", at(day, 18, 10), at(day, 18, 20), listOf(at(day, 18, 10) to 140L, at(day, 18, 15) to 170L)),
        ExerciseSessionRecord(
            startTime = walkStart, startZoneOffset = off(walkStart),
            endTime = walkEnd, endZoneOffset = off(walkEnd),
            metadata = meta("exercise-walk"),
            exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
            title = "E2E early walk",
        ),
        ExerciseSessionRecord(
            startTime = runStart, startZoneOffset = off(runStart),
            endTime = runEnd, endZoneOffset = off(runEnd),
            metadata = meta("exercise-run"),
            exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            title = "E2E run",
        ),
        DistanceRecord(
            startTime = runStart, startZoneOffset = off(runStart),
            endTime = runEnd, endZoneOffset = off(runEnd),
            distance = Length.meters(5000.0), metadata = meta("distance-run"),
        ),
        WeightRecord(time = weighIn, zoneOffset = off(weighIn), weight = Mass.kilograms(72.5), metadata = meta("weight")),
        BloodPressureRecord(
            time = bloodPressureTime, zoneOffset = off(bloodPressureTime),
            systolic = Pressure.millimetersOfMercury(120.0),
            diastolic = Pressure.millimetersOfMercury(80.0),
            bodyPosition = BloodPressureRecord.BODY_POSITION_SITTING_DOWN,
            measurementLocation = BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_UPPER_ARM,
            metadata = meta("blood-pressure"),
        ),
        OxygenSaturationRecord(
            time = spo2Time, zoneOffset = off(spo2Time),
            percentage = Percentage(97.5),
            metadata = meta("spo2"),
        ),
        NutritionRecord(
            startTime = lunchStart, startZoneOffset = off(lunchStart),
            endTime = lunchEnd, endZoneOffset = off(lunchEnd),
            name = "E2E lunch",
            mealType = MealType.MEAL_TYPE_LUNCH,
            energy = Energy.kilocalories(500.0),
            protein = Mass.grams(30.0),
            totalFat = Mass.grams(20.0),
            totalCarbohydrate = Mass.grams(50.0),
            metadata = meta("lunch"),
        ),
    )

    private fun stage(start: Instant, end: Instant, type: Int) = SleepSessionRecord.Stage(start, end, type)

    private fun heartRate(id: String, start: Instant, end: Instant, samples: List<Pair<Instant, Long>>) = HeartRateRecord(
        startTime = start, startZoneOffset = off(start),
        endTime = end, endZoneOffset = off(end),
        samples = samples.map { (t, bpm) -> HeartRateRecord.Sample(t, bpm) },
        metadata = meta(id),
    )

    /**
     * Deletes every record of the seeded types that THIS app wrote around the seeded window (Health Connect only
     * lets an app delete its own records), so a crashed earlier run cannot skew the exact-value assertions.
     */
    suspend fun clear(client: HealthConnectClient) {
        val filter = TimeRangeFilter.between(at(prev.minusDays(2), 0, 0), at(day.plusDays(2), 0, 0))
        SEEDED_TYPES.forEach { client.deleteRecords(it, filter) }
    }

    suspend fun seed(client: HealthConnectClient) {
        clear(client)
        client.insertRecords(records())
    }

    companion object {
        const val CLIENT_ID_PREFIX = "healthmcp-e2e-"
        private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mmxxx")
        val SEEDED_TYPES: List<KClass<out Record>> = listOf(
            StepsRecord::class, SleepSessionRecord::class, HeartRateRecord::class,
            ExerciseSessionRecord::class, DistanceRecord::class, WeightRecord::class,
            BloodPressureRecord::class, OxygenSaturationRecord::class, NutritionRecord::class,
        )
    }
}
