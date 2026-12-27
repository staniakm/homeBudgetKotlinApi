package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Bond
import com.example.demo.entity.BondRateSource
import com.example.demo.entity.BondType
import com.example.demo.repository.BondRepository
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class BondRateUpdateServiceTest {

    private val data = FakePublicData()
    private val clock = FakeClockProvider("2026-12-27T12:00:00Z")
    private val bonds = linkedMapOf<Long, Bond>()
    private val startLimits = mutableListOf<LocalDate>()
    private val settled = mutableListOf<Long>()
    private var lockFailures = emptySet<Long>()
    private var settleFailures = emptySet<Long>()

    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findIdsWithMissingRates" -> {
                val limit = call.getArgument<LocalDate>(0)
                startLimits.add(limit)
                bonds.values.filter { bond ->
                    bond.type.variableRate &&
                        bond.periods.any { it.number > 1 && it.annualRate == null && it.startDate < limit }
                }.map { it.id }
            }
            "findById" -> bonds[call.getArgument<Long>(0)]
            "findForUpdate" -> {
                val id = call.getArgument<Long>(0)
                check(id !in lockFailures) { "Database error" }
                bonds[id]
            }
            "fillRate" -> fillRate(
                call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)
            )
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val bondPayoutService = mock(BondPayoutService::class.java, Answer<Any?> { call ->
        if (call.method.name != "settle") throw AssertionError("Unexpected ${call.method.name}")
        val id = call.getArgument<Long>(0)
        settled.add(id)
        check(id !in settleFailures) { "Account does not exist" }
        null
    })

    private val service = BondRateUpdateService(
        bondRepository, BondRateSourceService(data), BondRateService(bondRepository), bondPayoutService, clock
    )

    private fun fillRate(bondId: Long, number: Int, rate: BigDecimal, source: BondRateSource): Boolean {
        val bond = bonds.getValue(bondId)
        val period = bond.periods.single { it.number == number }
        if (period.annualRate != null) return false
        bonds[bondId] = bond.copy(periods = bond.periods.map {
            if (it.number == number) it.copy(annualRate = rate, rateSource = source) else it
        })
        return true
    }

    private fun add(id: Long, type: BondType, purchaseDate: String, rates: String = "4.00", margin: String = "0") {
        bonds[id] = testBond(type, purchaseDate, rates).copy(id = id, margin = BigDecimal(margin))
    }

    private fun today(date: String) = clock.setTime("${date}T12:00:00Z")

    private fun period(id: Long, number: Int) = bonds.getValue(id).periods.single { it.number == number }

    private fun assertRate(id: Long, number: Int, rate: String, source: BondRateSource) {
        period(id, number).annualRate shouldEqualNumber rate
        period(id, number).rateSource shouldBe source
    }

    private fun assertEmpty(id: Long, number: Int) {
        period(id, number).annualRate shouldBe null
    }

    /** All months of the year with the same published value. */
    private fun flatYear(year: Int, value: String) {
        data.years[year] = gusYear(year, *(1..12).map { it to value }.toTypedArray())
    }

    @Test
    fun `should ask no source when nothing is missing`() {
        // Period 3 starts in February, so it is not looked for yet.
        add(1, BondType.ROR, "2026-12-10", "4.00;3.75")
        add(2, BondType.TOS, "2020-01-10", "4.00;4.00;4.00")

        service.updateMissing()

        data.requests shouldBe emptyList()
        settled shouldBe emptyList()
    }

    @Test
    fun `should look for periods starting at the latest next month`() {
        service.updateMissing()

        startLimits shouldBe listOf(LocalDate.of(2027, 2, 1))
    }

    @Test
    fun `should fill NBP rate with margin, asking once for two bonds of a series`() {
        add(1, BondType.ROR, "2026-12-10")
        add(2, BondType.ROR, "2026-12-10")
        add(3, BondType.DOR, "2026-12-10", margin = "0.15")

        service.updateMissing()

        assertRate(1, 2, "3.75", BondRateSource.NBP)
        assertRate(2, 2, "3.75", BondRateSource.NBP)
        assertRate(3, 2, "3.90", BondRateSource.NBP)
        data.requests shouldContainExactlyInAnyOrder listOf("NBP archive", "NBP current")
        settled shouldBe listOf(1L, 2L, 3L)
    }

    @Test
    fun `should wait three business days after the fixing day`() {
        add(1, BondType.ROR, "2026-12-10")

        today("2026-12-20")
        service.updateMissing()
        assertEmpty(1, 2)
        settled shouldBe emptyList()

        today("2026-12-21")
        service.updateMissing()
        assertRate(1, 2, "3.75", BondRateSource.NBP)
        settled shouldBe listOf(1L)
    }

    // R2: ROR0326, periods from October 2025 to February 2026.
    @Test
    fun `should fill past periods with the rate of their fixing days`() {
        add(1, BondType.ROR, "2025-03-10", "5.75;5.25;5.25;5.00;5.00;5.00;4.75")
        today("2026-02-25")

        service.updateMissing()

        listOf("4.75", "4.50", "4.25", "4.00", "4.00").forEachIndexed { index, rate ->
            assertRate(1, 8 + index, rate, BondRateSource.NBP)
        }
        data.requests.size shouldBe 2
        settled shouldBe listOf(1L)
    }

    // R3
    @Test
    fun `should fill inflation with margin from the 16th of the month before`() {
        add(1, BondType.COI, "2026-01-10", margin = "1.50")
        add(2, BondType.EDO, "2026-01-10", margin = "2.00")
        add(3, BondType.ROS, "2026-01-10", margin = "2.00")
        add(4, BondType.ROD, "2026-01-10", margin = "2.50")
        data.years[2026] = gusYear(2026, 10 to "102.8", 11 to "103.1")

        today("2026-12-15")
        service.updateMissing()
        (1L..4L).forEach { assertEmpty(it, 2) }

        today("2026-12-16")
        service.updateMissing()
        assertRate(1, 2, "4.60", BondRateSource.GUS)
        assertRate(2, 2, "5.10", BondRateSource.GUS)
        assertRate(3, 2, "5.10", BondRateSource.GUS)
        assertRate(4, 2, "5.60", BondRateSource.GUS)
        data.gusRequests shouldBe listOf("GUS 2728 2026")
    }

    // R4
    @Test
    fun `should fill all past periods in one run, counting negative inflation as zero`() {
        add(1, BondType.EDO, "2015-01-10", "3.00", margin = "1.50")
        listOf("99.4", "100.0", "102.5", "101.3", "102.6", "103.0", "107.8", "117.5", "106.6")
            .forEachIndexed { index, value -> flatYear(2015 + index, value) }
        today("2024-01-10")

        service.updateMissing()

        listOf("1.50", "1.50", "4.00", "2.80", "4.10", "4.50", "9.30", "19.00", "8.10")
            .forEachIndexed { index, rate -> assertRate(1, index + 2, rate, BondRateSource.GUS) }
        data.gusRequests shouldContainExactlyInAnyOrder (2015..2023).map { "GUS 1832 $it" }
        settled shouldBe listOf(1L)
    }

    // R5
    @Test
    fun `should fill a period starting in March only during the February before`() {
        add(1, BondType.COI, "2022-03-10", "4.00;5.00;5.00", margin = "1.00")
        data.years[2025] = gusYear(2025, 1 to "105.3")
        data.years[2024] = gusYear(2024, 12 to "104.7")
        today("2025-02-16")

        service.updateMissing()

        assertRate(1, 4, "6.30", BondRateSource.GUS)
    }

    @Test
    fun `should leave a period starting in March empty afterwards without asking`() {
        add(1, BondType.COI, "2022-03-10", "4.00;5.00;5.00", margin = "1.00")
        data.years[2025] = gusYear(2025, 1 to "104.9")
        data.years[2024] = gusYear(2024, 12 to "104.7")

        listOf("2025-03-01", "2025-03-16", "2026-02-20").forEach {
            today(it)
            service.updateMissing()
        }

        assertEmpty(1, 4)
        data.requests shouldBe emptyList()
        settled shouldBe emptyList()
    }

    // R7
    @Test
    fun `should never replace a rate entered by hand`() {
        add(1, BondType.ROR, "2026-11-10", "4.00;3.80")

        service.updateMissing()

        period(1, 2).annualRate shouldEqualNumber "3.80"
        assertRate(1, 3, "3.75", BondRateSource.NBP)
    }

    @Test
    fun `should save nothing for a wrong NBP entry`() {
        data.archive = nbpArchive("2025-12-04" to "4,00", "2026-03-05" to "35,75")
        data.current = nbpCurrent("2026-03-05", "35,75")
        add(1, BondType.ROR, "2026-01-10")
        add(2, BondType.DOR, "2026-01-10")

        service.updateMissing()

        (2..12).forEach {
            assertEmpty(1, it)
            assertEmpty(2, it)
        }
        settled shouldBe emptyList()
        data.requests.distinct().size shouldBe data.requests.size
    }

    @Test
    fun `should still fill NBP rates when GUS fails`() {
        add(1, BondType.COI, "2025-01-10")
        add(2, BondType.ROR, "2026-12-10")

        service.updateMissing()

        assertEmpty(1, 2)
        assertRate(2, 2, "3.75", BondRateSource.NBP)
        settled shouldBe listOf(2L)
    }

    @Test
    fun `should still fill inflation when NBP fails`() {
        data.archive = null
        add(1, BondType.ROR, "2026-12-10")
        add(2, BondType.COI, "2025-01-10")
        flatYear(2025, "103.0")

        service.updateMissing()

        assertEmpty(1, 2)
        assertRate(2, 2, "3.00", BondRateSource.GUS)
        data.nbpRequests.distinct().size shouldBe data.nbpRequests.size
    }

    @Test
    fun `should keep values fetched before a failure and stop asking that source`() {
        // Periods 2, 3 and 4 need November of 2015, 2016 and 2017; 2016 cannot be read.
        add(1, BondType.EDO, "2015-01-10", margin = "1.50")
        add(2, BondType.EDO, "2017-01-10", margin = "1.50")
        flatYear(2015, "102.0")
        flatYear(2017, "102.0")
        data.brokenYears[2016] = "Status 429"
        today("2018-01-10")

        service.updateMissing()

        assertRate(1, 2, "3.50", BondRateSource.GUS)
        assertEmpty(1, 3)
        data.gusRequests shouldBe listOf("GUS 1832 2015", "GUS 1832 2016")
        settled shouldBe listOf(1L)
    }

    @Test
    fun `should go on asking after a rejected value and fetch it again in the next run`() {
        add(1, BondType.COI, "2025-01-10")
        add(2, BondType.COI, "2023-01-10", "4.00;5.00")
        data.years[2025] = gusYear(2025, 10 to "103.0", 11 to "1031")
        flatYear(2024, "104.0")
        today("2026-01-10")

        service.updateMissing()

        assertEmpty(1, 2)
        assertRate(2, 3, "4.00", BondRateSource.GUS)
        settled shouldBe listOf(2L)

        data.years[2025] = gusYear(2025, 10 to "103.0", 11 to "103.1")
        service.updateMissing()

        assertRate(1, 2, "3.10", BondRateSource.GUS)
    }

    @Test
    fun `should not be stopped by a bond which cannot be saved or settled`() {
        add(1, BondType.ROR, "2026-12-10")
        add(2, BondType.ROR, "2026-12-10")
        add(3, BondType.ROR, "2026-12-10")
        lockFailures = setOf(1)
        settleFailures = setOf(2)

        service.updateMissing()

        assertEmpty(1, 2)
        assertRate(2, 2, "3.75", BondRateSource.NBP)
        assertRate(3, 2, "3.75", BondRateSource.NBP)
        settled shouldBe listOf(2L, 3L)
    }
}
