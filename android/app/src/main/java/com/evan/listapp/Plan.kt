package com.evan.listapp

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

data class RoundDefinition(
    val key: String,
    val title: String,
    val start: String,
    val end: String,
    val task: String,
    val standard: String,
    val kind: String = ""
) {
    val minutes: Long
        get() = ChronoUnit.MINUTES.between(LocalTime.parse(start), LocalTime.parse(end))
}

object Plan {
    val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")
    val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")
    val EBBINGHAUS_DAYS = listOf(1, 3, 7, 15, 30)

    fun nowBeijing(): ZonedDateTime = ZonedDateTime.now(BEIJING)

    fun nowTokyo(): ZonedDateTime = ZonedDateTime.now(TOKYO)

    fun roundAt(moment: ZonedDateTime, rounds: List<RoundDefinition>): RoundDefinition? {
        val time = moment.withZoneSameInstant(BEIJING).toLocalTime()
        return rounds.firstOrNull {
            !time.isBefore(LocalTime.parse(it.start)) && time.isBefore(LocalTime.parse(it.end))
        }
    }

    fun nextRound(moment: ZonedDateTime, rounds: List<RoundDefinition>): RoundDefinition? {
        val time = moment.withZoneSameInstant(BEIJING).toLocalTime()
        return rounds.firstOrNull { LocalTime.parse(it.start).isAfter(time) }
    }

    fun fmtDuration(seconds: Long): String {
        val safe = maxOf(0L, seconds)
        val hours = safe / 3600
        val minutes = safe % 3600 / 60
        val remainingSeconds = safe % 60
        return when {
            hours > 0 -> "${hours}小时${minutes}分"
            minutes > 0 -> "${minutes}分${remainingSeconds}秒"
            else -> "${remainingSeconds}秒"
        }
    }

    fun statusText(moment: ZonedDateTime, rounds: List<RoundDefinition>): String {
        val beijing = moment.withZoneSameInstant(BEIJING)
        val current = roundAt(beijing, rounds)
        if (current != null) {
            val end = beijing.toLocalDate().atTime(LocalTime.parse(current.end)).atZone(BEIJING)
            return "${current.title} · 还剩 ${fmtDuration(ChronoUnit.SECONDS.between(beijing, end))}"
        }
        val next = nextRound(beijing, rounds)
        if (next != null) {
            val start = beijing.toLocalDate().atTime(LocalTime.parse(next.start)).atZone(BEIJING)
            return "下一轮 ${next.title} ${next.start} · 还有 ${fmtDuration(ChronoUnit.SECONDS.between(beijing, start))}"
        }
        return "今日安排已结束"
    }

    fun verdict(done: Int): String = when {
        done >= 6 -> "6轮拉满"
        done >= 5 -> "5轮优秀"
        done >= 4 -> "4轮达标"
        else -> "还差 ${4 - done} 轮达标"
    }

    fun dayIndex(start: LocalDate, date: LocalDate): Int? {
        val delta = ChronoUnit.DAYS.between(start, date).toInt()
        return if (delta in 0 until 10) delta + 1 else null
    }

    fun reviewDates(today: LocalDate): List<Pair<Int, LocalDate>> =
        EBBINGHAUS_DAYS.map { it to today.minusDays(it.toLong()) }
}
