package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.imatefx.healthmcp.health.HealthType
import com.imatefx.healthmcp.health.RecordMapper
import com.imatefx.healthmcp.relay.tools.Schemas.dateRangeProps
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Period

class NutritionTool : HealthTool {
    override val name = "get_nutrition"
    override val title = "Nutrition"
    override val description =
        "Logged meals (local time, name, mealType, kcal, protein/fat/carbs grams, source app) plus per-day totals " +
            "of energy, protein, fat, carbs and hydration from the aggregate API (de-duplicated across apps; use " +
            "the totals rather than summing meals). Default last 7 days, max 92. At most $DEFAULT_READ_LIMIT meals."
    override val inputSchema: JsonObject = Schemas.obj { dateRangeProps(DEFAULT_DAYS, MAX_DAYS) }

    override suspend fun invoke(args: JsonObject, env: ToolEnv): JsonElement {
        val range = Args.dateRange(args, env.today, DEFAULT_DAYS, MAX_DAYS)
        val client = env.requireClient()
        env.require(HealthType.NUTRITION)
        val zone = env.timezone

        val meals = client.readAll(NutritionRecord::class, range.startInstant(zone), range.endInstant(zone))
        val metrics = buildSet<AggregateMetric<*>> {
            add(NutritionRecord.ENERGY_TOTAL)
            add(NutritionRecord.PROTEIN_TOTAL)
            add(NutritionRecord.TOTAL_FAT_TOTAL)
            add(NutritionRecord.TOTAL_CARBOHYDRATE_TOTAL)
            if (env.has(HealthType.HYDRATION)) add(HydrationRecord.VOLUME_TOTAL)
        }
        val totals = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = metrics,
                timeRangeFilter = TimeRangeFilter.between(range.paddedStartLocal(), range.endLocal()),
                timeRangeSlicer = Period.ofDays(1),
            )
        ).associate { it.startTime.toLocalDate() to it.result }

        return buildJsonObject {
            put("from", range.from.toString())
            put("to", range.to.toString())
            put("timezone", zone.id)
            putJsonArray("skippedMetrics") { if (!env.has(HealthType.HYDRATION)) add(HealthType.HYDRATION.wireName) }
            putJsonArray("days") {
                range.dates().forEach { day ->
                    val r = totals[day] ?: return@forEach
                    addJsonObject {
                        put("date", day.toString())
                        put("energyKcal", r[NutritionRecord.ENERGY_TOTAL]?.inKilocalories?.let { Fmt.round(it, 0) })
                        put("proteinG", r[NutritionRecord.PROTEIN_TOTAL]?.inGrams?.let { Fmt.round(it, 1) })
                        put("fatG", r[NutritionRecord.TOTAL_FAT_TOTAL]?.inGrams?.let { Fmt.round(it, 1) })
                        put("carbsG", r[NutritionRecord.TOTAL_CARBOHYDRATE_TOTAL]?.inGrams?.let { Fmt.round(it, 1) })
                        put("hydrationLiters", r[HydrationRecord.VOLUME_TOTAL]?.inLiters?.let { Fmt.round(it) })
                    }
                }
            }
            put("mealsTruncated", meals.truncated)
            putJsonArray("meals") {
                meals.records.forEach { m ->
                    addJsonObject {
                        put("date", m.startTime.atZone(zone).toLocalDate().toString())
                        put("time", Fmt.local(m.startTime, zone))
                        put("name", m.name)
                        put("mealType", RecordMapper.mealTypeName(m.mealType))
                        put("kcal", m.energy?.inKilocalories?.let { Fmt.round(it, 0) })
                        put("proteinG", m.protein?.inGrams?.let { Fmt.round(it, 1) })
                        put("fatG", m.totalFat?.inGrams?.let { Fmt.round(it, 1) })
                        put("carbsG", m.totalCarbohydrate?.inGrams?.let { Fmt.round(it, 1) })
                        put("source", m.metadata.dataOrigin.packageName)
                    }
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_DAYS = 7L
        const val MAX_DAYS = 92L
    }
}
