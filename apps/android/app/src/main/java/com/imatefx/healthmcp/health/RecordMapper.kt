package com.imatefx.healthmcp.health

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Maps Health Connect records to compact JSON for the `get_raw_records` tool, plus shared enum names. */
object RecordMapper {

    private val OFFSET_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("xxx")

    /** ISO-8601 UTC instant, millisecond precision, e.g. 2026-11-30T07:00:00Z. */
    fun instant(value: Instant): String = value.truncatedTo(ChronoUnit.MILLIS).toString()

    /** Always `±HH:MM` (UTC is `+00:00`, never `Z`). */
    fun offset(value: ZoneOffset): String = OFFSET_FORMAT.format(value)

    /** One raw record: identity, source, UTC times, offset at start and type-specific `data`. */
    fun toJson(type: HealthType, record: Record): JsonObject {
        val (start, end, zone) = timing(record)
        return buildJsonObject {
            put("type", type.wireName)
            put("id", record.metadata.id)
            put("source", record.metadata.dataOrigin.packageName)
            put("start", instant(start))
            put("end", instant(end))
            put("zoneOffset", zone?.let(::offset))
            put("lastModified", instant(record.metadata.lastModifiedTime))
            put("data", data(record))
        }
    }

    /** (start, end, offset at start). Instant records use end == start. */
    fun timing(r: Record): Triple<Instant, Instant, ZoneOffset?> = when (r) {
        // Interval records
        is StepsRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is DistanceRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is ActiveCaloriesBurnedRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is TotalCaloriesBurnedRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is ExerciseSessionRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is SleepSessionRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is HeartRateRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is NutritionRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        is HydrationRecord -> Triple(r.startTime, r.endTime, r.startZoneOffset)
        // Instantaneous records
        is RestingHeartRateRecord -> Triple(r.time, r.time, r.zoneOffset)
        is HeartRateVariabilityRmssdRecord -> Triple(r.time, r.time, r.zoneOffset)
        is OxygenSaturationRecord -> Triple(r.time, r.time, r.zoneOffset)
        is BloodPressureRecord -> Triple(r.time, r.time, r.zoneOffset)
        is WeightRecord -> Triple(r.time, r.time, r.zoneOffset)
        is BodyFatRecord -> Triple(r.time, r.time, r.zoneOffset)
        is HeightRecord -> Triple(r.time, r.time, r.zoneOffset)
        else -> error("Unsupported record type: ${r::class.simpleName}")
    }

    private fun data(record: Record): JsonObject = when (record) {
        is StepsRecord -> buildJsonObject { put("count", record.count) }
        is DistanceRecord -> buildJsonObject { put("meters", record.distance.inMeters) }
        is ActiveCaloriesBurnedRecord -> buildJsonObject { put("kcal", record.energy.inKilocalories) }
        is TotalCaloriesBurnedRecord -> buildJsonObject { put("kcal", record.energy.inKilocalories) }
        is ExerciseSessionRecord -> buildJsonObject {
            put("exerciseType", record.exerciseType)
            put("exerciseTypeName", exerciseTypeName(record.exerciseType))
            put("title", record.title)
            put("notes", record.notes)
        }
        is SleepSessionRecord -> buildJsonObject {
            put("title", record.title)
            put("stages", buildJsonArray {
                record.stages.forEach { stage ->
                    add(buildJsonObject {
                        put("stage", sleepStageName(stage.stage))
                        put("start", instant(stage.startTime))
                        put("end", instant(stage.endTime))
                    })
                }
            })
        }
        is HeartRateRecord -> buildJsonObject {
            put("samples", buildJsonArray {
                record.samples.forEach { sample ->
                    add(buildJsonObject {
                        put("time", instant(sample.time))
                        put("bpm", sample.beatsPerMinute)
                    })
                }
            })
        }
        is RestingHeartRateRecord -> buildJsonObject { put("bpm", record.beatsPerMinute) }
        is HeartRateVariabilityRmssdRecord -> buildJsonObject { put("ms", record.heartRateVariabilityMillis) }
        is OxygenSaturationRecord -> buildJsonObject { put("percent", record.percentage.value) }
        is BloodPressureRecord -> buildJsonObject {
            put("systolic", record.systolic.inMillimetersOfMercury)
            put("diastolic", record.diastolic.inMillimetersOfMercury)
            put("bodyPosition", bodyPositionName(record.bodyPosition))
            put("measurementLocation", measurementLocationName(record.measurementLocation))
        }
        is WeightRecord -> buildJsonObject { put("kg", record.weight.inKilograms) }
        is BodyFatRecord -> buildJsonObject { put("percent", record.percentage.value) }
        is HeightRecord -> buildJsonObject { put("meters", record.height.inMeters) }
        is NutritionRecord -> buildJsonObject {
            put("name", record.name)
            put("mealType", mealTypeName(record.mealType))
            put("energyKcal", record.energy?.inKilocalories)
            put("proteinG", record.protein?.inGrams)
            put("fatG", record.totalFat?.inGrams)
            put("carbsG", record.totalCarbohydrate?.inGrams)
        }
        is HydrationRecord -> buildJsonObject { put("liters", record.volume.inLiters) }
        else -> error("Unsupported record type: ${record::class.simpleName}")
    }

    private val EXERCISE_TYPE_NAMES: Map<Int, String> = mapOf(
        ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT to "other_workout",
        ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON to "badminton",
        ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL to "basketball",
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING to "biking",
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY to "biking_stationary",
        ExerciseSessionRecord.EXERCISE_TYPE_BOOT_CAMP to "boot_camp",
        ExerciseSessionRecord.EXERCISE_TYPE_BOXING to "boxing",
        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS to "calisthenics",
        ExerciseSessionRecord.EXERCISE_TYPE_CRICKET to "cricket",
        ExerciseSessionRecord.EXERCISE_TYPE_DANCING to "dancing",
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL to "elliptical",
        ExerciseSessionRecord.EXERCISE_TYPE_EXERCISE_CLASS to "exercise_class",
        ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AMERICAN to "football_american",
        ExerciseSessionRecord.EXERCISE_TYPE_GOLF to "golf",
        ExerciseSessionRecord.EXERCISE_TYPE_GUIDED_BREATHING to "guided_breathing",
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING to "high_intensity_interval_training",
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING to "hiking",
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS to "martial_arts",
        ExerciseSessionRecord.EXERCISE_TYPE_PILATES to "pilates",
        ExerciseSessionRecord.EXERCISE_TYPE_ROCK_CLIMBING to "rock_climbing",
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING to "rowing",
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE to "rowing_machine",
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING to "running",
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL to "running_treadmill",
        ExerciseSessionRecord.EXERCISE_TYPE_SKIING to "skiing",
        ExerciseSessionRecord.EXERCISE_TYPE_SNOWBOARDING to "snowboarding",
        ExerciseSessionRecord.EXERCISE_TYPE_SOCCER to "soccer",
        ExerciseSessionRecord.EXERCISE_TYPE_SQUASH to "squash",
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING to "stair_climbing",
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE to "stair_climbing_machine",
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING to "strength_training",
        ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING to "stretching",
        ExerciseSessionRecord.EXERCISE_TYPE_SURFING to "surfing",
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER to "swimming_open_water",
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL to "swimming_pool",
        ExerciseSessionRecord.EXERCISE_TYPE_TABLE_TENNIS to "table_tennis",
        ExerciseSessionRecord.EXERCISE_TYPE_TENNIS to "tennis",
        ExerciseSessionRecord.EXERCISE_TYPE_VOLLEYBALL to "volleyball",
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING to "walking",
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING to "weightlifting",
        ExerciseSessionRecord.EXERCISE_TYPE_WHEELCHAIR to "wheelchair",
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA to "yoga",
    )

    fun exerciseTypeName(type: Int): String = EXERCISE_TYPE_NAMES[type] ?: "other_$type"

    fun sleepStageName(stage: Int): String = when (stage) {
        SleepSessionRecord.STAGE_TYPE_AWAKE -> "awake"
        SleepSessionRecord.STAGE_TYPE_SLEEPING -> "sleeping"
        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "out_of_bed"
        SleepSessionRecord.STAGE_TYPE_LIGHT -> "light"
        SleepSessionRecord.STAGE_TYPE_DEEP -> "deep"
        SleepSessionRecord.STAGE_TYPE_REM -> "rem"
        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "awake_in_bed"
        else -> "unknown"
    }

    /** `BODY_POSITION_UNKNOWN` maps to null (contract: enum strings are nullable). */
    fun bodyPositionName(value: Int): String? = when (value) {
        BloodPressureRecord.BODY_POSITION_STANDING_UP -> "standing_up"
        BloodPressureRecord.BODY_POSITION_SITTING_DOWN -> "sitting_down"
        BloodPressureRecord.BODY_POSITION_LYING_DOWN -> "lying_down"
        BloodPressureRecord.BODY_POSITION_RECLINING -> "reclining"
        else -> null
    }

    fun measurementLocationName(value: Int): String? = when (value) {
        BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST -> "left_wrist"
        BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_WRIST -> "right_wrist"
        BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_UPPER_ARM -> "left_upper_arm"
        BloodPressureRecord.MEASUREMENT_LOCATION_RIGHT_UPPER_ARM -> "right_upper_arm"
        else -> null
    }

    fun mealTypeName(value: Int): String? = when (value) {
        MealType.MEAL_TYPE_BREAKFAST -> "breakfast"
        MealType.MEAL_TYPE_LUNCH -> "lunch"
        MealType.MEAL_TYPE_DINNER -> "dinner"
        MealType.MEAL_TYPE_SNACK -> "snack"
        else -> null
    }
}
