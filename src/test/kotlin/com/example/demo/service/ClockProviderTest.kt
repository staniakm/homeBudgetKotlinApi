package com.example.demo.service

import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@Tag("unit")
class ClockProviderTest {

    private val zones = listOf("UTC", "America/New_York", "Asia/Tokyo")

    @Test
    fun `should return date shifted by requested months`() {
        val clock = clockAt("2026-07-15T10:00:00Z", "UTC")
        val today = clock.getDate()

        clock.getDateFromMonth(0) shouldBe today
        clock.getDateFromMonth(3) shouldBe today.plusMonths(3)
        clock.getDateFromMonth(-2) shouldBe today.minusMonths(2)
    }

    @ParameterizedTest(name = "{0} is {1} in Warsaw")
    @CsvSource(
        // winter, UTC+1
        "2026-12-31T22:59:59Z,2026-12-31",
        "2026-12-31T23:00:00Z,2027-01-01",
        // summer, UTC+2
        "2026-07-14T21:59:59Z,2026-07-14",
        "2026-07-14T22:00:00Z,2026-07-15"
    )
    fun `should return date in Warsaw for any zone of the clock`(instant: String, expected: LocalDate) {
        zones.map { clockAt(instant, it).getDate() } shouldBe zones.map { expected }
    }

    @ParameterizedTest
    @CsvSource(
        "2026-12-31T22:30:00Z,2027-01-01T00:30", // 23:30 in Warsaw
        "2026-07-14T21:30:00Z,2026-07-14T23:30"
    )
    fun `should return time in GMT+2 all year`(instant: String, expected: LocalDateTime) {
        zones.map { clockAt(instant, it).getTime() } shouldBe zones.map { expected }
    }

    @Test
    fun `should use current time by default`() {
        val warsaw = ZoneId.of("Europe/Warsaw")

        // Midnight may pass during the test, so the date before and the date after are both correct.
        val before = LocalDate.now(warsaw)
        val date = ClockProvider().getDate()
        val after = LocalDate.now(warsaw)

        date shouldBeIn listOf(before, after)
    }

    private fun clockAt(instant: String, zone: String) =
        ClockProvider(Clock.fixed(Instant.parse(instant), ZoneId.of(zone)))
}
