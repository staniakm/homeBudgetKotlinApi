package com.example.demo.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate

@Tag("unit")
class NbpRateParserTest {

    private fun parse(vararg entries: Pair<String, String>, current: ByteArray? = null) =
        NbpRateParser.parse(
            nbpArchive(*entries), current ?: nbpCurrent(entries.last().first, entries.last().second)
        )

    private fun assertRejected(vararg entries: Pair<String, String>) {
        shouldThrow<PublicDataException> { parse(*entries) }
    }

    @Test
    fun `should read rates with decimal comma from files with byte order mark`() {
        val rates = parse("2025-12-04" to "4,00", "2026-03-05" to "3,75")

        rates.map { it.effectiveFrom } shouldBe listOf(LocalDate.of(2025, 12, 4), LocalDate.of(2026, 3, 5))
        rates[0].rate shouldEqualNumber "4.00"
        rates[1].rate shouldEqualNumber "3.75"
    }

    @Test
    fun `should take only entries since 2020 and ignore large changes before`() {
        val rates = parse("1998-02-26" to "24,00", "2015-03-05" to "1,50", "2020-01-01" to "1,50", "2020-03-18" to "1,00")

        rates.map { it.effectiveFrom } shouldBe listOf(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 18))
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "2025-12-04,4.00", // the day a rate comes into force
        "2026-03-04,4.00",
        "2026-03-05,3.75",
        "2030-01-01,3.75"
    )
    fun `should give the rate in force on the day`(date: LocalDate, expected: String) {
        val rates = parse("2025-12-04" to "4,00", "2026-03-05" to "3,75")

        NbpRateParser.rateOn(rates, date) shouldEqualNumber expected
    }

    @Test
    fun `should reject a day before the first taken entry`() {
        val rates = parse("2015-03-05" to "1,50", "2020-03-18" to "1,00")

        shouldThrow<PublicDataException> { NbpRateParser.rateOn(rates, LocalDate.of(2020, 3, 17)) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["25,00", "-2,00", "0,00", "0,1"])
    fun `should accept rate within limits`(rate: String) {
        parse("2025-01-01" to rate).single().rate shouldEqualNumber rate.replace(',', '.')
    }

    @ParameterizedTest
    @ValueSource(strings = ["25,01", "-2,01", "375", "3,755", "abc", ""])
    fun `should reject the whole source for one wrong value`(rate: String) {
        assertRejected("2025-01-01" to rate, "2025-02-01" to "3,75")
        assertRejected("2025-01-01" to rate)
    }

    @Test
    fun `should accept change of 2 percentage points`() {
        parse("2025-01-01" to "3,00", "2025-02-01" to "5,00", "2025-03-01" to "3,00").size shouldBe 3
    }

    @ParameterizedTest
    @ValueSource(strings = ["5,01", "0,99", "35,75"])
    fun `should reject the whole source for a change over 2 percentage points`(rate: String) {
        assertRejected("2025-01-01" to "3,00", "2025-02-01" to rate, "2025-03-01" to "3,00")
    }

    @ParameterizedTest
    @CsvSource(
        "2025-01-01,2025-01-01",
        "2025-02-01,2025-01-01"
    )
    fun `should reject dates which do not increase`(first: String, second: String) {
        assertRejected(first to "4,00", second to "3,75")
    }

    @Test
    fun `should reject unreadable date`() {
        shouldThrow<PublicDataException> {
            parse("05.03.2026" to "3,75", current = nbpCurrent("2026-03-05", "3,75"))
        }
    }

    @ParameterizedTest
    @CsvSource(
        "2026-03-05,'4,00'", // other rate
        "2026-04-09,'3,75'", // other day
        "2026-04-09,'3,50'"  // the archive is behind
    )
    fun `should reject archive whose last entry differs from the current file`(date: String, rate: String) {
        shouldThrow<PublicDataException> {
            parse("2025-12-04" to "4,00", "2026-03-05" to "3,75", current = nbpCurrent(date, rate))
        }
    }

    @Test
    fun `should reject doctype`() {
        val archive = String(nbpArchive("2026-03-05" to "3,75"), Charsets.UTF_8)
            .replace("<stopy_procentowe_archiwum ", "<!DOCTYPE stopy_procentowe_archiwum>\n<stopy_procentowe_archiwum ")

        shouldThrow<PublicDataException> {
            NbpRateParser.parse(archive.toByteArray(), nbpCurrent("2026-03-05", "3,75"))
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "<html><body>Error</body></html>", "<stopy_procentowe_archiwum><pozycje", "not xml"])
    fun `should reject content which is not the expected file`(content: String) {
        val good = nbpCurrent("2026-03-05", "3,75")

        shouldThrow<PublicDataException> { NbpRateParser.parse(content.toByteArray(), good) }
        shouldThrow<PublicDataException> {
            NbpRateParser.parse(nbpArchive("2026-03-05" to "3,75"), content.toByteArray())
        }
    }

    @Test
    fun `should reject file without the reference rate`() {
        val archive = nbpArchive("2025-12-04" to "4,00", "2026-03-05" to "3,75")
        val current = nbpCurrent("2026-03-05", "3,75")
        fun withoutRef(bytes: ByteArray) = String(bytes, Charsets.UTF_8).replace("\"ref\"", "\"xyz\"").toByteArray()

        shouldThrow<PublicDataException> { NbpRateParser.parse(withoutRef(archive), current) }
        shouldThrow<PublicDataException> { NbpRateParser.parse(archive, withoutRef(current)) }
    }
}
