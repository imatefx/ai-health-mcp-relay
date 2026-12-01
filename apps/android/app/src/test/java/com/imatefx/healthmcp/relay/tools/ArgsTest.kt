package com.imatefx.healthmcp.relay.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ArgsTest {
    private val today = LocalDate.of(2026, 12, 1)
    private val none = JsonObject(emptyMap())

    private fun args(vararg pairs: Pair<String, String>) = buildJsonObject { pairs.forEach { put(it.first, it.second) } }

    @Test
    fun defaultIsTrailingDaysEndingToday() {
        val r = Args.dateRange(none, today, 7, 92)
        assertEquals(LocalDate.of(2026, 11, 25), r.from)
        assertEquals(today, r.to)
        assertEquals(7, r.days)
        assertEquals(7, r.dates().size)
    }

    @Test
    fun defaultOfOneDayIsToday() {
        val r = Args.dateRange(none, today, 1, 7)
        assertEquals(DateRange(today, today), r)
    }

    @Test
    fun onlyToUsesDefaultSpanEndingOnTo() {
        val r = Args.dateRange(args("to" to "2026-11-10"), today, 7, 92)
        assertEquals(DateRange(LocalDate.of(2026, 11, 4), LocalDate.of(2026, 11, 10)), r)
    }

    @Test
    fun onlyFromRunsThroughToday() {
        val r = Args.dateRange(args("from" to "2026-11-01"), today, 7, 92)
        assertEquals(DateRange(LocalDate.of(2026, 11, 1), today), r)
    }

    @Test
    fun explicitRangeIsInclusiveAndMaxSpanAllowed() {
        val r = Args.dateRange(args("from" to "2026-09-01", "to" to "2026-12-01"), today, 7, 92)
        assertEquals(92, r.days)
    }

    @Test
    fun spanOverMaxIsRejected() {
        val e = assertThrows(ToolError::class.java) {
            Args.dateRange(args("from" to "2026-08-31", "to" to "2026-12-01"), today, 7, 92)
        }
        assertTrue(e.message!!.contains("maximum"))
    }

    @Test
    fun onlyFromTooFarBackIsRejected() {
        assertThrows(ToolError::class.java) { Args.dateRange(args("from" to "2025-01-01"), today, 7, 92) }
    }

    @Test
    fun fromAfterToIsRejected() {
        assertThrows(ToolError::class.java) {
            Args.dateRange(args("from" to "2026-11-10", "to" to "2026-11-09"), today, 7, 92)
        }
    }

    @Test
    fun badDateFormatIsRejected() {
        val e = assertThrows(ToolError::class.java) { Args.dateRange(args("from" to "11/10/2026"), today, 7, 92) }
        assertTrue(e.message!!.contains("YYYY-MM-DD"))
        assertThrows(ToolError::class.java) { Args.dateRange(args("to" to "2026-02-30"), today, 7, 92) }
    }

    @Test
    fun nonStringDateIsRejected() {
        val bad = JsonObject(mapOf("from" to JsonPrimitive(20261110)))
        assertThrows(ToolError::class.java) { Args.dateRange(bad, today, 7, 92) }
    }

    @Test
    fun intArgumentBoundsAndType() {
        assertEquals(100, Args.optInt(none, "limit", 100, 1, 500))
        assertEquals(5, Args.optInt(JsonObject(mapOf("limit" to JsonPrimitive(5))), "limit", 100, 1, 500))
        assertThrows(ToolError::class.java) { Args.optInt(JsonObject(mapOf("limit" to JsonPrimitive(501))), "limit", 100, 1, 500) }
        assertThrows(ToolError::class.java) { Args.optInt(JsonObject(mapOf("limit" to JsonPrimitive("5"))), "limit", 100, 1, 500) }
        assertThrows(ToolError::class.java) { Args.optInt(JsonObject(mapOf("limit" to JsonPrimitive(2.5))), "limit", 100, 1, 500) }
    }

    @Test
    fun enumArguments() {
        assertEquals("day", Args.optEnum(none, "bucket", listOf("day", "hour"), "day"))
        assertEquals("hour", Args.optEnum(args("bucket" to "hour"), "bucket", listOf("day", "hour"), "day"))
        assertThrows(ToolError::class.java) { Args.optEnum(args("bucket" to "week"), "bucket", listOf("day", "hour"), "day") }
        assertThrows(ToolError::class.java) { Args.requireEnum(none, "type", listOf("steps")) }
    }
}
