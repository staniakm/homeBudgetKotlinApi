package com.example.demo.service

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay

/**
 * Polish business days: every day except Saturdays, Sundays and public holidays.
 * Holidays: act on public holidays (Dz.U. 2025 poz. 296); 24 December is free from 2025 (Dz.U. 2024 poz. 1965).
 */
object BusinessCalendar {

    private val FIXED_HOLIDAYS = setOf(
        MonthDay.of(1, 1),
        MonthDay.of(1, 6),
        MonthDay.of(5, 1),
        MonthDay.of(5, 3),
        MonthDay.of(8, 15),
        MonthDay.of(11, 1),
        MonthDay.of(11, 11),
        MonthDay.of(12, 25),
        MonthDay.of(12, 26)
    )
    private val CHRISTMAS_EVE = MonthDay.of(12, 24)
    private const val FIRST_FREE_CHRISTMAS_EVE = 2025

    fun isBusinessDay(date: LocalDate): Boolean =
        date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY && !isHoliday(date)

    fun nextOrSame(date: LocalDate): LocalDate = generateSequence(date) { it.plusDays(1) }.first(::isBusinessDay)

    /** The [days]th business day before [date], which itself is not counted. */
    fun minusBusinessDays(date: LocalDate, days: Int): LocalDate = businessDays(date, days, step = -1)

    /** The [days]th business day after [date], which itself is not counted. */
    fun plusBusinessDays(date: LocalDate, days: Int): LocalDate = businessDays(date, days, step = 1)

    private fun businessDays(date: LocalDate, days: Int, step: Long): LocalDate =
        generateSequence(date.plusDays(step)) { it.plusDays(step) }.filter(::isBusinessDay).elementAt(days - 1)

    // Easter Sunday and Pentecost are always Sundays, so they need no check here.
    private fun isHoliday(date: LocalDate): Boolean {
        val day = MonthDay.from(date)
        val easter = easterSunday(date.year)
        return day in FIXED_HOLIDAYS ||
            day == CHRISTMAS_EVE && date.year >= FIRST_FREE_CHRISTMAS_EVE ||
            date == easter.plusDays(1) || // Easter Monday
            date == easter.plusDays(60) // Corpus Christi
    }

    // The anonymous Gregorian algorithm (Meeus/Jones/Butcher).
    private fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
        val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val monthAndDay = h + l - 7 * m + 114
        return LocalDate.of(year, monthAndDay / 31, monthAndDay % 31 + 1)
    }
}
