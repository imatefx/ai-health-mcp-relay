package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Volume
import com.imatefx.healthmcp.health.HealthType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class NutritionToolTest {
    private val tool = NutritionTool()
    private val client = fakeClient()

    private fun meal(start: Instant, name: String?, type: Int, kcal: Double?, protein: Double? = null) = NutritionRecord(
        startTime = start, startZoneOffset = OFFSET, endTime = start.plusSeconds(900), endZoneOffset = OFFSET,
        metadata = meta(),
        name = name, mealType = type,
        energy = kcal?.let { Energy.kilocalories(it) },
        protein = protein?.let { Mass.grams(it) },
        totalFat = protein?.let { Mass.grams(12.34) },
        totalCarbohydrate = protein?.let { Mass.grams(55.56) },
    )

    private fun totals(day: LocalDate): Map<AggregateMetric<*>, Any> = mapOf(
        NutritionRecord.ENERGY_TOTAL to Energy.kilocalories(1850.6 + day.dayOfMonth),
        NutritionRecord.PROTEIN_TOTAL to Mass.grams(95.25),
        NutritionRecord.TOTAL_FAT_TOTAL to Mass.grams(60.04),
        NutritionRecord.TOTAL_CARBOHYDRATE_TOTAL to Mass.grams(210.96),
        HydrationRecord.VOLUME_TOTAL to Volume.liters(2.346),
    )

    @Test
    fun mealsAndDailyTotalsAreReported() {
        client.seed(
            meal(at("2026-11-30", "08:15"), "Oats", MealType.MEAL_TYPE_BREAKFAST, 450.4, protein = 20.25),
            meal(at("2026-11-30", "16:00"), null, MealType.MEAL_TYPE_UNKNOWN, null),
        )
        val daily = DailyAggregates { day -> if (day == LocalDate.of(2026, 11, 29)) null else totals(day) to setOf(SHEALTH) }.installOn(client)
        val out = tool.run(testEnv(client), args("from" to "2026-11-29", "to" to "2026-11-30"))

        // REGRESSION: padded one day early; first-bucket quirk is reproduced by the stub.
        val req = daily.requests.single()
        assertEquals(LocalDate.of(2026, 11, 28).atStartOfDay(), req.filter.localStartTime)
        assertEquals(LocalDate.of(2026, 12, 1).atStartOfDay(), req.filter.localEndTime)
        assertTrue(HydrationRecord.VOLUME_TOTAL in req.metricSet)

        assertEquals(emptyList<String>(), out.strings("skippedMetrics"))
        val days = out.objects("days")
        // 11-29 has no data, so Health Connect returns no bucket and the day is omitted.
        assertEquals(listOf("2026-11-30"), days.map { it.str("date") })
        val d = days[0]
        assertEquals(1881.0, d.dbl("energyKcal"), 0.0)
        assertEquals(95.3, d.dbl("proteinG"), 0.0)
        assertEquals(60.0, d.dbl("fatG"), 0.0)
        assertEquals(211.0, d.dbl("carbsG"), 0.0)
        assertEquals(2.35, d.dbl("hydrationLiters"), 0.0)

        assertFalse(out.bool("mealsTruncated"))
        val meals = out.objects("meals")
        assertEquals(2, meals.size)
        val oats = meals[0]
        assertEquals("2026-11-30", oats.str("date"))
        assertEquals("2026-11-30T08:15+05:30", oats.str("time"))
        assertEquals("Oats", oats.str("name"))
        assertEquals("breakfast", oats.str("mealType"))
        assertEquals(450.0, oats.dbl("kcal"), 0.0)
        assertEquals(20.3, oats.dbl("proteinG"), 0.0)
        assertEquals(12.3, oats.dbl("fatG"), 0.0)
        assertEquals(55.6, oats.dbl("carbsG"), 0.0)
        assertEquals(SHEALTH, oats.str("source"))
        val unnamed = meals[1]
        listOf("name", "mealType", "kcal", "proteinG", "fatG", "carbsG").forEach { assertTrue(it, unnamed.isJsonNull(it)) }
    }

    /**
     * 02:00 in Asia/Kolkata on 11-30 is 20:30 UTC on 11-29: the meal's date and time must be the phone's local ones.
     * 23:40 local on 11-30 (18:10 UTC, same date) is in range too; 00:10 local on 12-01 (11-30 in UTC) is not.
     */
    @Test
    fun mealsNearMidnightAreDatedInThePhoneZoneNotUtc() {
        client.seed(
            meal(at("2026-11-30", "02:00"), "Late snack", MealType.MEAL_TYPE_SNACK, 210.0),
            meal(at("2026-11-30", "23:40"), "Night tea", MealType.MEAL_TYPE_SNACK, 40.0),
            meal(at("2026-12-01", "00:10"), "Next day", MealType.MEAL_TYPE_SNACK, 99.0),
        )
        DailyAggregates { null }.installOn(client)
        val meals = tool.run(testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30")).objects("meals")

        assertEquals(listOf("Late snack", "Night tea"), meals.map { it.str("name") })
        assertEquals(listOf("2026-11-30", "2026-11-30"), meals.map { it.str("date") })
        assertEquals("2026-11-30T02:00+05:30", meals[0].str("time"))
        assertEquals("2026-11-30T23:40+05:30", meals[1].str("time"))
    }

    @Test
    fun firstRequestedDayKeepsItsTotalsThanksToPadding() {
        DailyAggregates { totals(it) to setOf(SHEALTH) }.installOn(client)
        val days = tool.run(testEnv(client), args("from" to "2026-11-30", "to" to "2026-11-30")).objects("days")
        assertEquals(listOf("2026-11-30"), days.map { it.str("date") })
        assertEquals(1881.0, days.single().dbl("energyKcal"), 0.0)
    }

    @Test
    fun hydrationIsSkippedWithoutPermission() {
        val daily = DailyAggregates { totals(it) to emptySet() }.installOn(client)
        val out = tool.run(testEnv(client, granted = setOf(HealthType.NUTRITION)), args("from" to "2026-11-30", "to" to "2026-11-30"))
        assertEquals(listOf("hydration"), out.strings("skippedMetrics"))
        assertFalse(HydrationRecord.VOLUME_TOTAL in daily.requests.single().metricSet)
        assertTrue(out.objects("days").single().isJsonNull("hydrationLiters"))
    }

    @Test
    fun defaultIsSevenDaysAndMaxIsNinetyTwo() {
        DailyAggregates { null }.installOn(client)
        val out = tool.run(testEnv(client))
        assertEquals("2026-11-25", out.str("from"))
        assertToolError(tool, testEnv(client), args("from" to "2026-08-30", "to" to "2026-11-30"), "maximum for this tool is 92 days")
    }

    @Test
    fun missingNutritionPermissionIsAClearError() {
        assertToolError(tool, testEnv(client, granted = setOf(HealthType.HYDRATION)), args(), "Permission for nutrition data not granted")
    }
}
