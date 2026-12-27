package com.example.demo.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.YearMonth

@Tag("unit")
class BondRateSourceServiceTest {

    private val data = FakePublicData()
    private val service = BondRateSourceService(data)

    @BeforeEach
    fun start() {
        service.startRun()
    }

    @Test
    fun `should read NBP files once in a run`() {
        service.nbpRate(LocalDate.of(2025, 9, 17)) shouldEqualNumber "4.75"
        service.nbpRate(LocalDate.of(2026, 3, 18)) shouldEqualNumber "3.75"

        data.requests shouldContainExactlyInAnyOrder listOf("NBP archive", "NBP current")
    }

    @Test
    fun `should read files again in the next run`() {
        service.nbpRate(LocalDate.of(2026, 12, 16)) shouldEqualNumber "3.75"
        data.archive = nbpArchive(*NBP_HISTORY, "2026-12-10" to "3,50")
        data.current = nbpCurrent("2026-12-10", "3,50")

        service.startRun()

        service.nbpRate(LocalDate.of(2026, 12, 16)) shouldEqualNumber "3.50"
        data.requests.size shouldBe 4
    }

    @Test
    fun `should read a year of inflation once in a run`() {
        data.years[2026] = gusYear(2026, 9 to "102.9", 10 to "102.8", 11 to "103.1")

        service.cpi(YearMonth.of(2026, 11)) shouldEqualNumber "3.1"
        service.cpi(YearMonth.of(2026, 10)) shouldEqualNumber "2.8"

        data.requests shouldBe listOf("GUS 2728 2026")
    }

    @Test
    fun `should read also the previous year for January, with its own indicator`() {
        data.years[2025] = gusYear(2025, 12 to "102.4")
        data.years[2026] = gusYear(2026, 1 to "102.2")

        service.cpi(YearMonth.of(2026, 1)) shouldEqualNumber "2.2"

        data.requests shouldContainExactlyInAnyOrder listOf("GUS 2728 2026", "GUS 1832 2025")
    }

    @Test
    fun `should use the new indicator for both years in January 2027`() {
        data.years[2026] = gusYear(2026, 12 to "103.0")
        data.years[2027] = gusYear(2027, 1 to "103.5")

        service.cpi(YearMonth.of(2027, 1)) shouldEqualNumber "3.5"

        data.requests shouldContainExactlyInAnyOrder listOf("GUS 2728 2027", "GUS 2728 2026")
    }

    @Test
    fun `should fail for a source which cannot be read and keep the other one working`() {
        shouldThrow<PublicDataException> { service.cpi(YearMonth.of(2026, 11)) }

        service.nbpRate(LocalDate.of(2026, 12, 16)) shouldEqualNumber "3.75"
    }

    @Test
    fun `should fetch other years after a year which GUS does not have, without asking for it again`() {
        data.years[2025] = gusYear(2025, 10 to "102.8", 11 to "102.5")

        shouldThrow<PublicDataException> { service.cpi(YearMonth.of(2024, 11)) }
        service.cpi(YearMonth.of(2025, 11)) shouldEqualNumber "2.5"
        shouldThrow<PublicDataException> { service.cpi(YearMonth.of(2024, 10)) }

        data.requests shouldBe listOf("GUS 1832 2024", "GUS 1832 2025")
    }

    @Test
    fun `should fetch later years after January whose previous year is missing`() {
        data.years[2026] = gusYear(2026, 1 to "102.2")
        data.years[2027] = gusYear(2027, 10 to "102.8", 11 to "103.1")

        shouldThrow<PublicDataException> { service.cpi(YearMonth.of(2026, 1)) }
        service.cpi(YearMonth.of(2027, 11)) shouldEqualNumber "3.1"

        data.requests shouldContainExactlyInAnyOrder listOf("GUS 2728 2026", "GUS 1832 2025", "GUS 2728 2027")
    }

    @ParameterizedTest
    @ValueSource(strings = ["Status 429", "Status 500", "Status 503", "Status 403", "No response in time"])
    fun `should stop asking GUS after a failure other than a missing year`(failure: String) {
        data.brokenYears[2024] = failure
        data.years[2025] = gusYear(2025, 10 to "102.8", 11 to "102.5")

        shouldThrow<PublicDataException> { service.cpi(YearMonth.of(2024, 11)) }
        shouldThrow<PublicDataException> { service.cpi(YearMonth.of(2025, 11)) }

        data.requests shouldBe listOf("GUS 1832 2024")
    }

    @Test
    fun `should not ask again for a file which failed in this run`() {
        data.archive = null

        shouldThrow<PublicDataException> { service.nbpRate(LocalDate.of(2026, 12, 16)) }
        shouldThrow<PublicDataException> { service.nbpRate(LocalDate.of(2026, 3, 18)) }

        data.requests.count { it == "NBP archive" } shouldBe 1
    }
}
