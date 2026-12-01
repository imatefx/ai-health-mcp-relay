package com.imatefx.healthmcp.relay.tools

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/** Inclusive range of local calendar dates. */
data class DateRange(val from: LocalDate, val to: LocalDate) {
    val days: Long get() = ChronoUnit.DAYS.between(from, to) + 1

    /** Start of [from] in [zone]. */
    fun startInstant(zone: ZoneId): Instant = from.atStartOfDay(zone).toInstant()

    /** Start of the day after [to] in [zone] (exclusive end). */
    fun endInstant(zone: ZoneId): Instant = to.plusDays(1).atStartOfDay(zone).toInstant()

    /**
     * Local-time start for `aggregateGroupByPeriod`, padded one day early. Health Connect leaves records
     * that begin exactly at the filter start out of the first bucket (seen on a Galaxy S23 with Samsung
     * Health's whole-day step records), so callers query from the previous day and discard that bucket.
     */
    fun paddedStartLocal(): LocalDateTime = from.minusDays(1).atStartOfDay()
    fun endLocal(): LocalDateTime = to.plusDays(1).atStartOfDay()

    fun dates(): List<LocalDate> = (0L until days).map { from.plusDays(it) }

    operator fun contains(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)
}

/** Argument parsing shared by all tools. Every violation throws [ToolError]. */
object Args {

    /**
     * Resolves optional `from`/`to` (local `YYYY-MM-DD`, inclusive):
     *  - neither: the [defaultDays] days ending [today];
     *  - only `to`: the [defaultDays] days ending `to`;
     *  - only `from`: `from` through [today] (or just `from` if it is in the future);
     * then rejects `from > to` and spans longer than [maxDays].
     */
    fun dateRange(args: JsonObject, today: LocalDate, defaultDays: Long, maxDays: Long): DateRange {
        val from = optDate(args, "from")
        val to = optDate(args, "to")
        val range = when {
            from == null && to == null -> DateRange(today.minusDays(defaultDays - 1), today)
            from == null -> DateRange(to!!.minusDays(defaultDays - 1), to)
            to == null -> DateRange(from, if (from.isAfter(today)) from else today)
            else -> DateRange(from, to)
        }
        if (range.from.isAfter(range.to)) {
            throw ToolError("'from' (${range.from}) must not be after 'to' (${range.to})")
        }
        if (range.days > maxDays) {
            throw ToolError("Range ${range.from}..${range.to} is ${range.days} days; the maximum for this tool is $maxDays days")
        }
        return range
    }

    fun optDate(args: JsonObject, key: String): LocalDate? {
        val raw = optString(args, key) ?: return null
        return try {
            LocalDate.parse(raw)
        } catch (e: DateTimeParseException) {
            throw ToolError("'$key' must be a date in YYYY-MM-DD format, got '$raw'")
        }
    }

    fun optString(args: JsonObject, key: String): String? {
        val value = args[key] ?: return null
        if (value is JsonNull) return null
        if (value !is JsonPrimitive || !value.isString) throw ToolError("'$key' must be a string")
        return value.content
    }

    fun optInt(args: JsonObject, key: String, default: Int, min: Int, max: Int): Int {
        val value = args[key]
        if (value == null || value is JsonNull) return default
        val number = (value as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            ?: throw ToolError("'$key' must be an integer")
        if (number < min || number > max) throw ToolError("'$key' must be between $min and $max, got $number")
        return number.toInt()
    }

    fun optEnum(args: JsonObject, key: String, allowed: List<String>, default: String): String {
        val value = optString(args, key) ?: return default
        if (value !in allowed) throw ToolError("'$key' must be one of ${allowed.joinToString()}, got '$value'")
        return value
    }

    fun requireEnum(args: JsonObject, key: String, allowed: List<String>): String {
        val value = optString(args, key) ?: throw ToolError("'$key' is required (one of ${allowed.joinToString()})")
        if (value !in allowed) throw ToolError("'$key' must be one of ${allowed.joinToString()}, got '$value'")
        return value
    }
}
