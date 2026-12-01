package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong
import kotlin.reflect.KClass

/** Records read from Health Connect, with [truncated] set when [limit] stopped paging early. */
class ReadResult<T : Record>(val records: List<T>, val truncated: Boolean)

/** Pages through `readRecords` (pageToken) and stops as soon as [limit] records are collected. */
suspend fun <T : Record> HealthConnectClient.readAll(
    type: KClass<T>,
    start: Instant,
    end: Instant,
    limit: Int = DEFAULT_READ_LIMIT,
    ascending: Boolean = true,
): ReadResult<T> {
    val out = mutableListOf<T>()
    var pageToken: String? = null
    do {
        val response = readRecords(
            ReadRecordsRequest(
                recordType = type,
                timeRangeFilter = TimeRangeFilter.between(start, end),
                ascendingOrder = ascending,
                pageSize = minOf(PAGE_SIZE, limit - out.size + 1),
                pageToken = pageToken,
            )
        )
        out += response.records
        pageToken = response.pageToken?.takeIf { it.isNotEmpty() }
    } while (pageToken != null && out.size <= limit)
    val truncated = out.size > limit
    return ReadResult(if (truncated) out.subList(0, limit).toList() else out, truncated)
}

private const val PAGE_SIZE = 1000

/** Default cap on records read by one tool call; keeps results well under the ~512 KiB budget. */
const val DEFAULT_READ_LIMIT = 2000

/** Output formatting shared by the tools. */
object Fmt {
    private val LOCAL_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mmxxx")
    private val HOUR_LABEL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:00")

    /** Local wall-clock time with offset, minute precision, e.g. `2026-11-30T23:10+05:30`. */
    fun local(instant: Instant, zone: ZoneId): String = LOCAL_MINUTE.format(instant.atZone(zone))

    /** Local hour bucket label, e.g. `2026-11-30T23:00`. */
    fun hour(instant: Instant, zone: ZoneId): String = HOUR_LABEL.format(instant.atZone(zone))

    fun minutes(start: Instant, end: Instant): Long = ChronoUnit.MINUTES.between(start, end)

    /** Rounds to [decimals] places to keep the JSON compact. */
    fun round(value: Double, decimals: Int = 2): Double {
        var factor = 1.0
        repeat(decimals) { factor *= 10 }
        return (value * factor).roundToLong() / factor
    }
}
