package com.imatefx.healthmcp.health

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import kotlin.reflect.KClass

/** Every Health Connect record type the tools read, keyed by its `type` name (used by get_raw_records). */
enum class HealthType(val wireName: String, val recordClass: KClass<out Record>) {
    STEPS("steps", StepsRecord::class),
    DISTANCE("distance", DistanceRecord::class),
    ACTIVE_CALORIES("active_calories", ActiveCaloriesBurnedRecord::class),
    TOTAL_CALORIES("total_calories", TotalCaloriesBurnedRecord::class),
    EXERCISE("exercise", ExerciseSessionRecord::class),
    SLEEP("sleep", SleepSessionRecord::class),
    HEART_RATE("heart_rate", HeartRateRecord::class),
    RESTING_HEART_RATE("resting_heart_rate", RestingHeartRateRecord::class),
    HRV_RMSSD("hrv_rmssd", HeartRateVariabilityRmssdRecord::class),
    OXYGEN_SATURATION("oxygen_saturation", OxygenSaturationRecord::class),
    BLOOD_PRESSURE("blood_pressure", BloodPressureRecord::class),
    WEIGHT("weight", WeightRecord::class),
    BODY_FAT("body_fat", BodyFatRecord::class),
    HEIGHT("height", HeightRecord::class),
    NUTRITION("nutrition", NutritionRecord::class),
    HYDRATION("hydration", HydrationRecord::class);

    val readPermission: String = HealthPermission.getReadPermission(recordClass)
}

object HealthPermissions {
    const val BACKGROUND = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    const val HISTORY = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY

    val dataPermissions: Set<String> = HealthType.entries.map { it.readPermission }.toSet()

    /** Human readable label for a permission string, for the UI. */
    fun label(permission: String): String =
        HealthType.entries.firstOrNull { it.readPermission == permission }?.wireName
            ?: when (permission) {
                BACKGROUND -> "background read"
                HISTORY -> "history read (> 30 days)"
                else -> permission.substringAfterLast('.')
            }
}
