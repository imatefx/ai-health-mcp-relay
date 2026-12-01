package com.imatefx.healthmcp.e2e

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Result of one tool call, whichever path ran it (in-process registry or MCP through the relay). */
data class ToolText(val text: String, val isError: Boolean)

/**
 * Exact-value assertions on the [SeedData] dataset. Both e2e paths run the same checks, so a value that is right
 * in-process but mangled on the way through the relay (or vice versa) fails.
 */
class SeededExpectations(private val seed: SeedData, private val appPackage: String, private val call: (String, JsonObject) -> ToolText) {
    private val d = seed.day.toString()
    private val p = seed.prev.toString()

    private fun json(tool: String, args: JsonObject): JsonObject {
        val r = call(tool, args)
        assertFalse("$tool $args returned isError: ${r.text}", r.isError)
        return Json.parseToJsonElement(r.text).jsonObject
    }

    private fun range(from: LocalDate, to: LocalDate, vararg extra: Pair<String, String>) = buildJsonObject {
        put("from", from.toString())
        put("to", to.toString())
        extra.forEach { (k, v) -> put(k, v) }
    }

    fun overview(expectedToday: LocalDate, allWireNames: List<String>) {
        val o = json("get_health_overview", JsonObject(emptyMap()))
        assertEquals("available", o.str("healthConnect"))
        assertEquals(seed.zone.id, o.str("timezone"))
        assertEquals(expectedToday.toString(), o.str("today"))
        assertEquals(allWireNames.toSet(), o.strings("granted").toSet())
        assertEquals(emptyList<String>(), o.strings("missing"))
    }

    /**
     * Exact values for D alone. The whole-day steps record starts exactly at local midnight; on Samsung phones
     * Health Connect leaves it out of the first aggregate bucket unless the tool pads its start. The emulator's
     * platform Health Connect may not have that quirk, so a pass here does NOT prove the padding: that contract is
     * locked by the JVM DailySummariesToolTest. What this does prove on a real Health Connect: values per local
     * day, the D 02:00 walk counted on D (not on its UTC day P), and P's data (padding bucket) not leaking into D.
     */
    fun dailySummarySingleDay() {
        val o = json("get_daily_summaries", range(seed.day, seed.day))
        assertEquals(emptyList<String>(), o.strings("skippedMetrics"))
        val day = o.objects("days").single()
        assertEquals(d, day.str("date"))
        assertEquals("whole-day steps record starting at local midnight", 5000L, day.long("steps"))
        assertEquals(5.0, day.dbl("distanceKm"), 0.0)
        assertEquals("45 min run + 30 min walk at D 02:00 local (P in UTC)", 75L, day.long("exerciseMinutes"))
        // Night 2 has no awake stages and its stages cover the session, so every definition of sleep time is 480.
        assertEquals(480L, day.long("sleepMinutes"))
        assertEquals(50L, day.long("heartRateMin"))
        assertEquals(100L, day.long("heartRateAvg"))
        assertEquals(170L, day.long("heartRateMax"))
        assertEquals("500 kcal lunch", 500.0, day.dbl("foodEnergyKcal"), 0.0)
        listOf("activeKcal", "restingHeartRateAvg", "hydrationLiters").forEach {
            assertTrue("$it should be null without data: $day", day.isJsonNull(it))
        }
        assertEquals(listOf(appPackage), day.strings("dataOrigins"))
    }

    fun dailySummaryTwoDays() {
        val o = json("get_daily_summaries", range(seed.prev, seed.day))
        val days = o.objects("days")
        assertEquals(listOf(p, d), days.map { it.str("date") })
        val (prev, day) = days
        assertEquals(3000L, prev.long("steps"))
        assertEquals(5000L, day.long("steps"))
        // Each day keeps its own values: nothing of D lands on P (the walk is on P only in UTC) and vice versa.
        assertTrue("the D 02:00 walk must not be counted on P: $prev", prev.isJsonNull("exerciseMinutes"))
        assertEquals(listOf(80L, 80L, 80L), listOf(prev.long("heartRateMin"), prev.long("heartRateAvg"), prev.long("heartRateMax")))
        assertTrue("no food on P: $prev", prev.isJsonNull("foodEnergyKcal"))
        assertEquals(75L, day.long("exerciseMinutes"))
        assertEquals(listOf(50L, 100L, 170L), listOf(day.long("heartRateMin"), day.long("heartRateAvg"), day.long("heartRateMax")))
        // Night 1 is 420 min in bed with 30 min awake/awake_in_bed. Health Connect's SLEEP_DURATION_TOTAL is
        // documented only as "total sleep session duration"; accept both readings, nothing else.
        assertTrue("night 1 sleepMinutes: ${prev["sleepMinutes"]}", prev.long("sleepMinutes") in setOf(390L, 420L))
        assertEquals(480L, day.long("sleepMinutes"))
    }

    fun sleepSessions() {
        val o = json("get_sleep_sessions", range(seed.prev, seed.day))
        assertFalse(o.bool("truncated"))
        val sessions = o.objects("sessions").sortedBy { it.str("start") }
        assertEquals(2, sessions.size)
        val (n1, n2) = sessions

        assertEquals(p, n1.str("date"))
        assertEquals(seed.local(seed.night1Start), n1.str("start"))
        assertEquals(seed.local(seed.night1End), n1.str("end"))
        assertEquals(420L, n1.long("inBedMinutes"))
        assertEquals("in bed minus awake and awake_in_bed", 390L, n1.long("asleepMinutes"))
        assertTrue(n1.bool("stagesRecorded"))
        assertEquals(
            mapOf("awake" to 15L, "light" to 210L, "deep" to 90L, "rem" to 90L, "awake_in_bed" to 15L),
            n1.obj("stageMinutes").mapValues { it.value.jsonPrimitive.long },
        )
        assertFalse("title" in n1)
        assertEquals(appPackage, n1.str("source"))

        assertEquals("dated by the local date it ends on", d, n2.str("date"))
        assertEquals(seed.local(seed.night2Start), n2.str("start"))
        assertEquals(480L, n2.long("inBedMinutes"))
        assertEquals(480L, n2.long("asleepMinutes"))
        assertEquals(
            mapOf("light" to 300L, "deep" to 90L, "rem" to 90L),
            n2.obj("stageMinutes").mapValues { it.value.jsonPrimitive.long },
        )
        assertEquals("E2E night", n2.str("title"))
    }

    /**
     * D..D by day: Health Connect is asked from P (padding), and P has 80 bpm samples, so exactly one row (D, with
     * D's min 50, not P's 80) proves the padding bucket is dropped on a real Health Connect.
     */
    fun heartRateByDay() {
        val o = json("get_heart_rate", range(seed.day, seed.day))
        assertEquals("day", o.str("bucket"))
        val rows = o.objects("heartRate")
        assertEquals("exactly one daily row for D..D: $rows", 1, rows.size)
        val row = rows.single()
        assertEquals(d, row.str("date"))
        assertEquals(listOf(50L, 100L, 170L), listOf(row.long("min"), row.long("avg"), row.long("max")))
        assertEquals(emptyList<JsonObject>(), o.objects("daily"))
    }

    /**
     * D..D by hour: the request is padded one hour back to P 23:00, where the P 23:30 sample (80 bpm) lives, so
     * the rows must be D's hours only. The D 00:00 samples are in the first requested hour; whether the emulator
     * would drop them without the padding is not known (Samsung-specific quirk), so the padding itself is locked
     * by the JVM HeartRateToolTest, not here.
     */
    fun heartRateByHour() {
        val o = json("get_heart_rate", range(seed.day, seed.day, "bucket" to "hour"))
        val rows = o.objects("heartRate").map { listOf(it.str("hour"), it.long("min"), it.long("avg"), it.long("max")) }
        assertEquals(
            listOf(
                listOf("${d}T00:00", 50L, 60L, 70L),
                listOf("${d}T12:00", 60L, 90L, 120L),
                listOf("${d}T18:00", 140L, 155L, 170L),
            ),
            rows,
        )
    }

    fun exerciseSessions() {
        val o = json("get_exercise_sessions", range(seed.day, seed.day))
        assertFalse(o.bool("truncated"))
        assertFalse("aggregateError" in o)
        val sessions = o.objects("sessions")
        assertEquals("newest first", listOf("E2E run", "E2E early walk"), sessions.map { it.str("title") })
        val (s, walk) = sessions
        assertEquals(d, s.str("date"))
        assertEquals(56L, s.long("exerciseType"))
        assertEquals("running", s.str("exerciseTypeName"))
        assertEquals("E2E run", s.str("title"))
        assertEquals(seed.local(seed.runStart), s.str("start"))
        assertEquals(seed.local(seed.runEnd), s.str("end"))
        assertEquals(45L, s.long("durationMinutes"))
        assertEquals(appPackage, s.str("source"))
        assertEquals(5.0, s.dbl("distanceKm"), 0.0)
        assertEquals(155L, s.long("heartRateAvg"))
        assertEquals(170L, s.long("heartRateMax"))
        assertFalse("no active calories were seeded", "activeKcal" in s)

        // D 02:00-02:30 local is P 20:30-21:00 UTC: dated and ranged by local day, it belongs to D.
        assertEquals(d, walk.str("date"))
        assertEquals(79L, walk.long("exerciseType"))
        assertEquals("walking", walk.str("exerciseTypeName"))
        assertEquals(seed.local(seed.walkStart), walk.str("start"))
        assertEquals(seed.local(seed.walkEnd), walk.str("end"))
        assertEquals("${d}T02:00+05:30", walk.str("start"))
        assertEquals(30L, walk.long("durationMinutes"))
        assertEquals(appPackage, walk.str("source"))
        listOf("distanceKm", "activeKcal", "heartRateAvg", "heartRateMax").forEach {
            assertFalse("nothing was recorded during the walk, so no $it: $walk", it in walk)
        }

        // ...and not to P, which is where a UTC range would put it.
        val p = json("get_exercise_sessions", range(seed.prev, seed.prev))
        assertEquals(emptyList<JsonObject>(), p.objects("sessions"))
    }

    fun bodyMeasurements() {
        val o = json("get_body_measurements", range(seed.day, seed.day))
        assertEquals(emptyList<String>(), o.strings("skipped"))
        val w = o.objects("weight").single()
        assertEquals(seed.local(seed.weighIn), w.str("time"))
        assertEquals("D 01:00 local (P 19:30 UTC)", "${d}T01:00+05:30", w.str("time"))
        assertEquals(72.5, w.dbl("kg"), 0.0)
        assertEquals(appPackage, w.str("source"))
        assertFalse(o.bool("weightTruncated"))
        assertEquals(emptyList<JsonObject>(), o.objects("bodyFat"))
        assertEquals(emptyList<JsonObject>(), o.objects("height"))

        val p = json("get_body_measurements", range(seed.prev, seed.prev))
        assertEquals("the D 01:00 weigh-in is on P only in UTC", emptyList<JsonObject>(), p.objects("weight"))
    }

    fun vitals() {
        val v = json("get_vitals", range(seed.day, seed.day))
        assertEquals(emptyList<String>(), v.strings("skipped"))
        assertFalse(v.bool("oxygenSaturationTruncated"))
        assertFalse(v.bool("bloodPressureTruncated"))

        val spo2 = v.objects("oxygenSaturation").single()
        assertEquals(seed.local(seed.spo2Time), spo2.str("time"))
        assertEquals(97.5, spo2.dbl("percent"), 0.0)
        assertEquals(appPackage, spo2.str("source"))

        val bp = v.objects("bloodPressure").single()
        assertEquals(seed.local(seed.bloodPressureTime), bp.str("time"))
        assertEquals(120.0, bp.dbl("systolic"), 0.0)
        assertEquals(80.0, bp.dbl("diastolic"), 0.0)
        assertEquals("sitting_down", bp.str("bodyPosition"))
        assertEquals("left_upper_arm", bp.str("measurementLocation"))
        assertEquals(appPackage, bp.str("source"))

        val p = json("get_vitals", range(seed.prev, seed.prev))
        assertEquals(emptyList<JsonObject>(), p.objects("oxygenSaturation"))
        assertEquals(emptyList<JsonObject>(), p.objects("bloodPressure"))
    }

    fun nutrition() {
        val n = json("get_nutrition", range(seed.day, seed.day))
        assertEquals("hydration is permitted", emptyList<String>(), n.strings("skippedMetrics"))
        val total = n.objects("days").single()
        assertEquals(d, total.str("date"))
        assertEquals(500.0, total.dbl("energyKcal"), 0.0)
        assertEquals(30.0, total.dbl("proteinG"), 0.0)
        assertEquals(20.0, total.dbl("fatG"), 0.0)
        assertEquals(50.0, total.dbl("carbsG"), 0.0)
        assertTrue("no hydration was seeded: $total", total.isJsonNull("hydrationLiters"))

        assertFalse(n.bool("mealsTruncated"))
        val meal = n.objects("meals").single()
        assertEquals(d, meal.str("date"))
        assertEquals(seed.local(seed.lunchStart), meal.str("time"))
        assertEquals("E2E lunch", meal.str("name"))
        assertEquals("lunch", meal.str("mealType"))
        assertEquals(500.0, meal.dbl("kcal"), 0.0)
        assertEquals(30.0, meal.dbl("proteinG"), 0.0)
        assertEquals(20.0, meal.dbl("fatG"), 0.0)
        assertEquals(50.0, meal.dbl("carbsG"), 0.0)
        assertEquals(appPackage, meal.str("source"))

        val p = json("get_nutrition", range(seed.prev, seed.prev))
        assertEquals(emptyList<JsonObject>(), p.objects("meals"))
        // NutritionTool omits a date when Health Connect returns no bucket for it, and platform Health
        // Connect may return either no bucket or an all-null one for an empty day, so 0 or 1 row is valid.
        // What must never happen is D's lunch leaking into P (a padding or dating bug): any row must be
        // dated P and carry no food or water at all.
        val pDays = p.objects("days")
        assertTrue("at most one row for a one-day range: $pDays", pDays.size <= 1)
        pDays.forEach { row ->
            assertEquals(seed.prev.toString(), row.str("date"))
            for (metric in listOf("energyKcal", "proteinG", "fatG", "carbsG", "hydrationLiters")) {
                assertTrue("no $metric on P: $row", row.isJsonNull(metric))
            }
        }
    }

    fun rawSteps() {
        val o = json("get_raw_records", range(seed.day, seed.day, "type" to "steps"))
        assertEquals(1L, o.long("count"))
        assertFalse(o.bool("truncated"))
        val r = o.objects("records").single()
        assertEquals("steps", r.str("type"))
        assertEquals(appPackage, r.str("source"))
        assertEquals(seed.wholeDayStepsStart.truncatedTo(ChronoUnit.MILLIS).toString(), r.str("start"))
        assertEquals(5000L, r.obj("data").long("count"))
        assertNotNull(r["id"])
    }

    fun errorsAreToolErrors() {
        val bad = call("get_sleep_sessions", range(seed.day, seed.prev))
        assertTrue(bad.isError)
        assertTrue(bad.text, bad.text.contains("must not be after"))
    }
}

// --- JSON accessors -------------------------------------------------------------------------------------------

fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content
fun JsonObject.long(key: String): Long = this[key]!!.jsonPrimitive.long
fun JsonObject.dbl(key: String): Double = this[key]!!.jsonPrimitive.content.toDouble()
fun JsonObject.bool(key: String): Boolean = this[key]!!.jsonPrimitive.content.toBooleanStrict()
fun JsonObject.isJsonNull(key: String): Boolean = key in this && this[key] is JsonNull
fun JsonObject.objects(key: String): List<JsonObject> = this[key]!!.jsonArray.map { it.jsonObject }
fun JsonObject.strings(key: String): List<String> = (this[key] as JsonArray).map { (it as JsonPrimitive).content }
fun JsonObject.obj(key: String): JsonObject = this[key]!!.jsonObject
