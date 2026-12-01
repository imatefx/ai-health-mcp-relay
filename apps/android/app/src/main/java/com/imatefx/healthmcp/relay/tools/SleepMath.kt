package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.SleepSessionRecord
import com.imatefx.healthmcp.health.RecordMapper
import java.time.Duration
import java.time.Instant

/** A sleep stage span (Health Connect `SleepSessionRecord.STAGE_TYPE_*`). */
data class StageSpan(val start: Instant, val end: Instant, val stage: Int)

data class SleepBreakdown(
    val inBedMinutes: Long,
    val asleepMinutes: Long,
    /** Minutes per contract stage name (`deep`, `rem`, …); empty when no stages were recorded. */
    val stageMinutes: Map<String, Long>,
) {
    val hasStages: Boolean get() = stageMinutes.isNotEmpty()
}

/** Pure sleep arithmetic, unit tested. */
object SleepMath {
    private val NOT_ASLEEP = setOf(
        SleepSessionRecord.STAGE_TYPE_AWAKE,
        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED,
    )

    /**
     * inBed = session end - start. When stages exist, asleep = inBed minus time in awake / awake_in_bed /
     * out_of_bed stages; without stages, asleep = inBed. Stages are clipped to the session bounds.
     */
    fun breakdown(start: Instant, end: Instant, stages: List<StageSpan>): SleepBreakdown {
        val inBed = Duration.between(start, end).coerceAtLeast(Duration.ZERO)
        val perStageSeconds = linkedMapOf<String, Long>()
        var awakeSeconds = 0L
        for (s in stages) {
            val clippedStart = maxOf(s.start, start)
            val clippedEnd = minOf(s.end, end)
            if (!clippedEnd.isAfter(clippedStart)) continue
            val seconds = Duration.between(clippedStart, clippedEnd).seconds
            val name = RecordMapper.sleepStageName(s.stage)
            perStageSeconds[name] = (perStageSeconds[name] ?: 0L) + seconds
            if (s.stage in NOT_ASLEEP) awakeSeconds += seconds
        }
        val asleepSeconds = if (stages.isEmpty()) inBed.seconds else (inBed.seconds - awakeSeconds).coerceAtLeast(0)
        return SleepBreakdown(
            inBedMinutes = inBed.seconds / 60,
            asleepMinutes = asleepSeconds / 60,
            stageMinutes = perStageSeconds.mapValues { it.value / 60 },
        )
    }
}
