package com.example.demo.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate

@Tag("unit")
class BusinessCalendarShiftTest {

    @ParameterizedTest(name = "{0} - {1} = {2}")
    @CsvSource(
        "2027-01-01,10,2026-12-16", // 24 and 25 December are free
        "2026-12-15,1,2026-12-14",
        "2026-12-14,1,2026-12-11",  // Monday to Friday
        "2026-12-13,1,2026-12-11",  // from a Sunday
        "2026-12-28,1,2026-12-23",
        "2026-11-12,1,2026-11-10",
        "2027-01-04,1,2026-12-31",
        "2026-04-07,1,2026-04-03"   // Easter Monday
    )
    fun `should go back by business days without the start day`(date: LocalDate, days: Int, expected: LocalDate) {
        BusinessCalendar.minusBusinessDays(date, days) shouldBe expected
    }

    @ParameterizedTest(name = "{0} + {1} = {2}")
    @CsvSource(
        "2026-12-16,3,2026-12-21",
        "2026-12-18,1,2026-12-21",
        "2026-12-19,1,2026-12-21", // from a Saturday
        "2026-12-23,1,2026-12-28",
        "2026-12-31,1,2027-01-04",
        "2026-06-03,1,2026-06-05", // Corpus Christi
        "2028-02-28,1,2028-02-29"
    )
    fun `should go forward by business days without the start day`(date: LocalDate, days: Int, expected: LocalDate) {
        BusinessCalendar.plusBusinessDays(date, days) shouldBe expected
    }
}
