package com.example.demo.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate

@Tag("unit")
class DepositTermTest {

    // Example D first.
    @ParameterizedTest(name = "{0} - {1} renews to {2}")
    @CsvSource(
        "2026-01-15,2026-04-15,2026-07-15",
        "2026-01-31,2026-02-28,2026-03-28",
        "2026-01-15,2027-01-15,2028-01-15",
        "2024-02-29,2025-02-28,2026-02-28",
        "2026-01-15,2026-02-15,2026-03-15",    // the shortest whole number of months
        "2026-01-30,2026-02-28,2026-03-28",    // January 29, 30 and 31 plus a month is February 28
        "2024-01-31,2024-02-29,2024-03-29",    // the same in a leap year
        "2025-12-31,2026-02-28,2026-04-28",    // 2 months, over the end of a year
        "2026-01-31,2026-03-31,2026-05-31",
        "2025-08-31,2025-11-30,2026-02-28",    // 3 months, the new end is cut to a shorter month
        "2023-02-28,2024-02-28,2025-02-28",
        "2024-02-29,2028-02-29,2032-02-29",
        "2026-01-15,2036-01-15,2046-01-15"
    )
    fun `should renew for the same number of months when term is whole months`(start: String, end: String, renewed: String) {
        renewedEnd(start, end) shouldBe LocalDate.parse(renewed)
    }

    // Example D first.
    @ParameterizedTest(name = "{0} - {1} renews to {2}")
    @CsvSource(
        "2026-01-01,2026-01-31,2026-03-02",    // 30 days
        "2026-03-01,2026-03-08,2026-03-15",    // 7 days
        "2026-03-01,2026-03-02,2026-03-03",    // 1 day
        "2026-12-31,2027-01-01,2027-01-02",
        "2026-01-15,2026-04-14,2026-07-12",    // 89 days, one less than 3 months
        "2026-01-15,2026-04-16,2026-07-16",    // 91 days, one more than 3 months
        "2026-02-28,2026-03-31,2026-05-01",    // 31 days: last day to last day is not a whole month
        "2026-04-30,2026-05-31,2026-07-01",    // 31 days
        "2024-01-31,2024-02-28,2024-03-27",    // 28 days: in a leap year a month would end on February 29
        "2023-02-28,2024-02-29,2025-03-01"     // 366 days: 12 months would end on February 28
    )
    fun `should renew for the same number of days when term is not whole months`(start: String, end: String, renewed: String) {
        renewedEnd(start, end) shouldBe LocalDate.parse(renewed)
    }

    private fun renewedEnd(start: String, end: String) =
        DepositTerm.renewedEndDate(LocalDate.parse(start), LocalDate.parse(end))
}
