package com.imatefx.healthmcp.relay.tools

import androidx.health.connect.client.records.SleepSessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SleepMathTest {
    private val start = Instant.parse("2026-11-30T17:00:00Z")
    private fun at(minutes: Long): Instant = start.plusSeconds(minutes * 60)
    private fun stage(from: Long, to: Long, type: Int) = StageSpan(at(from), at(to), type)

    @Test
    fun withoutStagesAsleepEqualsInBed() {
        val b = SleepMath.breakdown(start, at(480), emptyList())
        assertEquals(480, b.inBedMinutes)
        assertEquals(480, b.asleepMinutes)
        assertFalse(b.hasStages)
    }

    @Test
    fun awakeStagesAreSubtracted() {
        val b = SleepMath.breakdown(
            start, at(480),
            listOf(
                stage(0, 15, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED),
                stage(15, 135, SleepSessionRecord.STAGE_TYPE_LIGHT),
                stage(135, 225, SleepSessionRecord.STAGE_TYPE_DEEP),
                stage(225, 235, SleepSessionRecord.STAGE_TYPE_AWAKE),
                stage(235, 300, SleepSessionRecord.STAGE_TYPE_REM),
                stage(300, 305, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED),
                stage(305, 480, SleepSessionRecord.STAGE_TYPE_LIGHT),
            ),
        )
        assertEquals(480, b.inBedMinutes)
        assertEquals(480 - 15 - 10 - 5, b.asleepMinutes)
        assertTrue(b.hasStages)
        assertEquals(295L, b.stageMinutes["light"])
        assertEquals(90L, b.stageMinutes["deep"])
        assertEquals(65L, b.stageMinutes["rem"])
        assertEquals(10L, b.stageMinutes["awake"])
        assertEquals(15L, b.stageMinutes["awake_in_bed"])
        assertEquals(5L, b.stageMinutes["out_of_bed"])
    }

    @Test
    fun stagesAreClippedToSessionBounds() {
        val b = SleepMath.breakdown(
            start, at(60),
            listOf(
                stage(-30, 10, SleepSessionRecord.STAGE_TYPE_AWAKE),
                stage(10, 90, SleepSessionRecord.STAGE_TYPE_SLEEPING),
            ),
        )
        assertEquals(60, b.inBedMinutes)
        assertEquals(50, b.asleepMinutes)
        assertEquals(10L, b.stageMinutes["awake"])
        assertEquals(50L, b.stageMinutes["sleeping"])
    }

    @Test
    fun unknownStageCountsAsAsleepAndNamedUnknown() {
        val b = SleepMath.breakdown(start, at(30), listOf(stage(0, 30, 99)))
        assertEquals(30, b.asleepMinutes)
        assertEquals(30L, b.stageMinutes["unknown"])
    }

    @Test
    fun asleepNeverNegative() {
        val b = SleepMath.breakdown(
            start, at(30),
            listOf(stage(0, 30, SleepSessionRecord.STAGE_TYPE_AWAKE), stage(0, 30, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)),
        )
        assertEquals(0, b.asleepMinutes)
    }
}
