package com.example.demo.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.DayOfWeek
import java.time.LocalDate

@Tag("unit")
class BusinessCalendarTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            "2026-01-01", "2026-01-06", "2026-05-01", "2027-05-03", "2025-08-15", "2027-11-01", "2026-11-11",
            "2025-12-24", "2026-12-24", "2026-12-25", "2028-12-26"
        ]
    )
    fun `should not work on fixed holiday which is not on a weekend`(holiday: LocalDate) {
        BusinessCalendar.isBusinessDay(holiday) shouldBe false
    }

    // The published dates of Easter; Corpus Christi is the Thursday 60 days later.
    @ParameterizedTest(name = "Easter {0}, Corpus Christi {1}")
    @CsvSource(
        "2024-03-31,2024-05-30",
        "2025-04-20,2025-06-19",
        "2026-04-05,2026-06-04",
        "2027-03-28,2027-05-27",
        "2028-04-16,2028-06-15",
        "2029-04-01,2029-05-31",
        "2030-04-21,2030-06-20",
        "2035-03-25,2035-05-24",
        "2038-04-25,2038-06-24" // the latest possible Easter
    )
    fun `should not work on movable holidays`(easter: LocalDate, corpusChristi: LocalDate) {
        BusinessCalendar.isBusinessDay(easter) shouldBe false
        BusinessCalendar.isBusinessDay(easter.plusDays(1)) shouldBe false
        BusinessCalendar.isBusinessDay(corpusChristi) shouldBe false

        BusinessCalendar.isBusinessDay(easter.minusDays(2)) shouldBe true // Good Friday
        BusinessCalendar.isBusinessDay(easter.plusDays(2)) shouldBe true
        BusinessCalendar.isBusinessDay(corpusChristi.minusDays(1)) shouldBe true
        BusinessCalendar.isBusinessDay(corpusChristi.plusDays(1)) shouldBe true
    }

    @ParameterizedTest
    @CsvSource(
        "2021-12-24,true",  // Friday
        "2024-12-24,true",  // Tuesday
        "2025-12-24,false", // Wednesday
        "2026-12-24,false", // Thursday
        "2027-12-24,false"  // Friday
    )
    fun `should not work on December 24 only since 2025`(date: LocalDate, businessDay: Boolean) {
        BusinessCalendar.isBusinessDay(date) shouldBe businessDay
    }

    // Holidays falling on a weekend do not free any other day.
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "2024,01-01 04-01 05-01 05-03 05-30 08-15 11-01 11-11 12-25 12-26",
        "2025,01-01 01-06 04-21 05-01 06-19 08-15 11-11 12-24 12-25 12-26",
        "2026,01-01 01-06 04-06 05-01 06-04 11-11 12-24 12-25",
        "2027,01-01 01-06 03-29 05-03 05-27 11-01 11-11 12-24"
    )
    fun `should work on every day of the year except weekends and holidays`(year: Int, freeWeekdays: String) {
        val holidays = freeWeekdays.split(" ").map { LocalDate.parse("$year-$it") }
        val days = generateSequence(LocalDate.of(year, 1, 1)) { it.plusDays(1) }.takeWhile { it.year == year }.toList()

        days.filter { it.dayOfWeek >= DayOfWeek.SATURDAY && BusinessCalendar.isBusinessDay(it) } shouldBe emptyList()
        days.filter { it.dayOfWeek < DayOfWeek.SATURDAY && !BusinessCalendar.isBusinessDay(it) } shouldBe holidays
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "2026-12-31,2026-12-31", // an ordinary working day
        "2026-12-12,2026-12-14", // Saturday
        "2026-12-13,2026-12-14", // Sunday
        "2026-01-06,2026-01-07", // Tuesday holiday
        "2027-01-01,2027-01-04", // Friday holiday before a weekend
        "2025-01-04,2025-01-07", // weekend before the Monday holiday
        "2026-05-01,2026-05-04", // Friday, then a weekend with May 3 on Sunday
        "2026-05-03,2026-05-04",
        "2027-05-01,2027-05-04", // Saturday, then May 3 on Monday
        "2026-08-15,2026-08-17", // Saturday holiday
        "2026-11-01,2026-11-02", // Sunday holiday
        "2026-11-11,2026-11-12",
        "2026-04-03,2026-04-03", // Good Friday
        "2026-04-04,2026-04-07", // Saturday before Easter
        "2026-04-05,2026-04-07",
        "2026-04-06,2026-04-07",
        "2038-04-24,2038-04-27",
        "2026-06-04,2026-06-05", // Corpus Christi
        "2027-05-27,2027-05-28",
        "2024-12-24,2024-12-24", // still a working day
        "2024-12-25,2024-12-27",
        "2025-12-24,2025-12-29", // Wednesday to Friday, then a weekend
        "2025-12-26,2025-12-29",
        "2026-12-24,2026-12-28", // Thursday, Friday, then a weekend
        "2027-12-24,2027-12-27",
        "2028-12-24,2028-12-27"  // Sunday to Tuesday
    )
    fun `should move free day to the next working day`(date: LocalDate, expected: LocalDate) {
        BusinessCalendar.nextOrSame(date) shouldBe expected
    }
}
