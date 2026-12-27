package com.evan.listapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class PlanTest {
    private val rounds = listOf(
        RoundDefinition("block1", "学习时段一", "08:00", "08:50", "安排学习", "完成后记录")
    )

    @Test
    fun statusUsesRoundTimeAndBeijingZone() {
        val current = ZonedDateTime.parse("2026-12-27T08:25:00+08:00[Asia/Shanghai]")
        assertEquals("学习时段一 · 还剩 25分0秒", Plan.statusText(current, rounds))
    }

    @Test
    fun dayIndexIsLimitedToTenDayPlan() {
        val start = LocalDate.parse("2026-12-26")
        assertEquals(1, Plan.dayIndex(start, start))
        assertEquals(10, Plan.dayIndex(start, start.plusDays(9)))
        assertNull(Plan.dayIndex(start, start.plusDays(10)))
    }

    @Test
    fun reviewDatesUseConfiguredIntervals() {
        val today = LocalDate.parse("2026-12-27")
        assertEquals(listOf(1, 3, 7, 15, 30), Plan.reviewDates(today).map { it.first })
        assertEquals(LocalDate.parse("2026-12-26"), Plan.reviewDates(today).first().second)
    }
}
