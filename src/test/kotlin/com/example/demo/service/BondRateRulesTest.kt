package com.example.demo.service

import com.example.demo.entity.BondRateSource
import com.example.demo.entity.BondType
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

@Tag("unit")
class BondRateRulesTest {

    @ParameterizedTest
    @CsvSource("ROR,NBP", "DOR,NBP", "COI,GUS", "EDO,GUS", "ROS,GUS", "ROD,GUS")
    fun `should choose source by type`(type: BondType, source: BondRateSource) {
        BondRateRules.source(type) shouldBe source
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["OTS", "TOS"])
    fun `should have no source for fixed rate`(type: BondType) {
        BondRateRules.source(type) shouldBe null
    }

    @Test
    fun `should fill past periods and periods starting at the latest next month`() {
        // Periods start on the 10th: number 2 in November 2026, number 4 in January, number 5 in February 2027.
        val bond = testBond(BondType.ROR, "2026-10-10", "4.00")

        val numbers = BondRateRules.periodsToFill(bond, LocalDate.of(2026, 12, 27)).map { it.number }

        numbers shouldBe listOf(2, 3, 4)
    }

    @Test
    fun `should include a period starting on the last day of next month`() {
        val bond = testBond(BondType.ROR, "2026-12-31", "4.00")

        BondRateRules.periodsToFill(bond, LocalDate.of(2026, 12, 1)).map { it.number } shouldBe listOf(2)
    }

    @Test
    fun `should not fill the first period nor periods with a rate`() {
        val bond = testBond(BondType.ROR, "2026-09-10", "-;3.80;-;4.00")

        BondRateRules.periodsToFill(bond, LocalDate.of(2026, 12, 27)).map { it.number } shouldBe listOf(3, 5)
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["OTS", "TOS"])
    fun `should fill nothing for fixed rate`(type: BondType) {
        val bond = testBond(type, "2020-01-10", "-")

        BondRateRules.periodsToFill(bond, LocalDate.of(2026, 12, 27)) shouldBe emptyList()
    }

    // R1 and R2: the 10th business day before the first day of the month.
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "2027-01-01,2026-12-16",
        "2027-01-31,2026-12-16",
        "2025-10-10,2025-09-17",
        "2025-11-10,2025-10-20",
        "2025-12-10,2025-11-17",
        "2026-01-10,2025-12-15",
        "2026-02-10,2026-01-19",
        "2026-03-10,2026-02-16",
        "2026-04-10,2026-03-18"
    )
    fun `should take NBP rate of the tenth business day before the month`(start: LocalDate, expected: LocalDate) {
        BondRateRules.nbpFixingDate(start) shouldBe expected
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "2027-01-01,2026-11", "2027-01-31,2026-11", "2027-02-10,2026-12", "2025-03-10,2025-01", "2026-12-15,2026-10"
    )
    fun `should take inflation of two months before`(start: LocalDate, month: String) {
        BondRateRules.cpiMonth(start) shouldBe YearMonth.parse(month)
    }

    @ParameterizedTest(name = "{0} start {1}, today {2} -> {3}")
    @CsvSource(
        // R1: fixing on 16 December, three business days later is the 21st.
        "ROR,2027-01-10,2026-12-16,false",
        "ROR,2027-01-10,2026-12-18,false",
        "ROR,2027-01-10,2026-12-20,false",
        "ROR,2027-01-10,2026-12-21,true",
        "DOR,2027-01-01,2026-12-20,false",
        "DOR,2027-01-01,2026-12-21,true",
        "DOR,2027-01-01,2029-01-01,true",
        // Inflation: from the 16th of the month before.
        "COI,2027-01-01,2026-12-15,false",
        "COI,2027-01-01,2026-12-16,true",
        "EDO,2027-01-31,2026-12-15,false",
        "EDO,2027-01-31,2026-12-16,true",
        "ROS,2027-01-10,2026-12-16,true",
        "ROD,2027-01-10,2026-12-15,false",
        "ROD,2016-01-10,2026-12-27,true",
        "COI,2025-02-10,2026-12-27,true",
        "COI,2025-04-10,2026-12-27,true",
        // Periods starting in March: only from 16 to the end of February of the same year.
        "COI,2025-03-10,2025-02-15,false",
        "COI,2025-03-10,2025-02-16,true",
        "COI,2025-03-10,2025-02-28,true",
        "COI,2025-03-10,2025-03-01,false",
        "COI,2025-03-10,2025-03-16,false",
        "COI,2025-03-10,2026-02-20,false",
        "EDO,2027-03-01,2027-02-28,true",
        "EDO,2027-03-01,2027-03-01,false",
        "ROS,2028-03-10,2028-02-29,true",
        "ROD,2028-03-10,2028-03-01,false",
        // The March limit does not apply to NBP.
        "ROR,2025-03-10,2026-12-27,true"
    )
    fun `should allow a rate only when the value is surely published`(
        type: BondType, start: LocalDate, today: LocalDate, available: Boolean
    ) {
        BondRateRules.isAvailable(type, start, today) shouldBe available
    }

    @ParameterizedTest(name = "{0} + {1} = {2}")
    @CsvSource(
        "3.75,0,3.75",
        "3.75,0.15,3.90",
        "3.1,1.50,4.60",
        "3.1,2.00,5.10",
        "3.1,2.50,5.60",
        "-0.6,1.50,1.50",
        "0.0,1.50,1.50",
        "-0.5,0,0",
        "3.10000,1.50,4.60",
        "98,2,100",
        "1.2345,0,1.2345"
    )
    fun `should add margin to the value which is not below zero`(index: String, margin: String, rate: String) {
        BondRateRules.annualRate(BigDecimal(index), BigDecimal(margin)) shouldEqualNumber rate
    }

    @ParameterizedTest
    @CsvSource("98.01,2", "101,0", "1.23456,0", "1,0.00001")
    fun `should reject rate over 100 percent or with more than 4 decimals`(index: String, margin: String) {
        BondRateRules.annualRate(BigDecimal(index), BigDecimal(margin)) shouldBe null
    }
}
