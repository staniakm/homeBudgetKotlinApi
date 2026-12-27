package com.example.demo.service

import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class BondTermTest {

    @ParameterizedTest(name = "{0}: {1} periods of {2} months, variable rate {3}")
    @CsvSource(
        "OTS,1,3,false",
        "ROR,12,1,true",
        "DOR,24,1,true",
        "TOS,3,12,false",
        "COI,4,12,true",
        "EDO,10,12,true",
        "ROS,6,12,true",
        "ROD,12,12,true"
    )
    fun `should define number and length of periods and kind of rate for each type`(
        type: BondType, periodCount: Int, monthsPerPeriod: Long, variableRate: Boolean
    ) {
        type.periodCount shouldBe periodCount
        type.monthsPerPeriod shouldBe monthsPerPeriod
        type.variableRate shouldBe variableRate
        periods(type, "2026-12-10").map { it.number } shouldBe (1..periodCount).toList()
    }

    @ParameterizedTest(name = "{0} bought {1} matures {2} as {3}")
    @CsvSource(
        // the middle of a month
        "OTS,2026-12-10,2027-03-10,OTS0327",
        "ROR,2026-12-10,2027-12-10,ROR1227",
        "DOR,2026-12-10,2028-12-10,DOR1228",
        "TOS,2026-12-10,2029-12-10,TOS1229",
        "COI,2026-12-10,2030-12-10,COI1230",
        "EDO,2026-12-10,2036-12-10,EDO1236",
        "ROS,2026-12-10,2032-12-10,ROS1232",
        "ROD,2026-12-10,2038-12-10,ROD1238",
        // February 29
        "OTS,2024-02-29,2024-05-29,OTS0524",
        "ROR,2024-02-29,2025-02-28,ROR0225",
        "DOR,2024-02-29,2026-02-28,DOR0226",
        "TOS,2024-02-29,2027-02-28,TOS0227",
        "COI,2024-02-29,2028-02-29,COI0228",
        "EDO,2024-02-29,2034-02-28,EDO0234",
        "ROS,2024-02-29,2030-02-28,ROS0230",
        "ROD,2024-02-29,2036-02-29,ROD0236",
        // month ends
        "OTS,2026-08-31,2026-11-30,OTS1126",
        "OTS,2026-11-30,2027-02-28,OTS0227",
        "OTS,2023-11-30,2024-02-29,OTS0224",
        "OTS,2026-10-31,2027-01-31,OTS0127",
        "ROR,2026-03-31,2027-03-31,ROR0327",
        "COI,2026-12-26,2030-12-26,COI1230"
    )
    fun `should calculate maturity date and series`(
        type: BondType, purchaseDate: LocalDate, maturityDate: LocalDate, series: String
    ) {
        BondTerm.maturityDate(type, purchaseDate) shouldBe maturityDate
        BondTerm.series(type, maturityDate) shouldBe series
        BondTerm.periods(type, purchaseDate, BigDecimal("4.40")).last().endDate shouldBe maturityDate
    }

    @Test
    fun `should count every ROR period end from purchase on the last day of a month`() = shouldHavePeriodEnds(
        BondType.ROR, "2026-03-31",
        "2026-04-30", "2026-05-31", "2026-06-30", "2026-07-31", "2026-08-31", "2026-09-30",
        "2026-10-31", "2026-11-30", "2026-12-31", "2027-01-31", "2027-02-28", "2027-03-31"
    )

    @Test
    fun `should count every DOR period end from purchase date across a leap year`() = shouldHavePeriodEnds(
        BondType.DOR, "2027-01-31",
        "2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31", "2027-06-30", "2027-07-31",
        "2027-08-31", "2027-09-30", "2027-10-31", "2027-11-30", "2027-12-31", "2028-01-31",
        "2028-02-29", "2028-03-31", "2028-04-30", "2028-05-31", "2028-06-30", "2028-07-31",
        "2028-08-31", "2028-09-30", "2028-10-31", "2028-11-30", "2028-12-31", "2029-01-31"
    )

    @Test
    fun `should return to February 29 in leap years for EDO bought on February 29`() = shouldHavePeriodEnds(
        BondType.EDO, "2024-02-29",
        "2025-02-28", "2026-02-28", "2027-02-28", "2028-02-29", "2029-02-28",
        "2030-02-28", "2031-02-28", "2032-02-29", "2033-02-28", "2034-02-28"
    )

    @ParameterizedTest
    @EnumSource(BondType::class)
    fun `should start each period where the previous one ended`(type: BondType) {
        listOf("2026-12-10", "2026-08-31", "2024-02-29").forEach { purchaseDate ->
            val periods = periods(type, purchaseDate)

            periods.first().startDate shouldBe LocalDate.parse(purchaseDate)
            periods.drop(1).map { it.startDate } shouldBe periods.dropLast(1).map { it.endDate }
        }
    }

    @Test
    fun `should build complete TOS periods`() {
        periods(BondType.TOS, "2026-12-10").map { it.normalized() } shouldBe listOf(
            period(1, "2026-12-10", "2027-12-10", "4.4"),
            period(2, "2027-12-10", "2028-12-10", "4.4"),
            period(3, "2028-12-10", "2029-12-10", "4.4")
        )
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["OTS", "TOS"])
    fun `should set rate in every period of fixed rate bond`(type: BondType) {
        val periodCount = if (type == BondType.OTS) 1 else 3

        rates(type) shouldBe List(periodCount) { BigDecimal("4.4") }
    }

    @ParameterizedTest
    @CsvSource("ROR,12", "DOR,24", "COI,4", "EDO,10", "ROS,6", "ROD,12")
    fun `should set rate only in first period of variable rate bond`(type: BondType, periodCount: Int) {
        rates(type) shouldBe listOf(BigDecimal("4.4")) + List(periodCount - 1) { null }
    }

    @ParameterizedTest(name = "period ending {0} is paid on {1}")
    @CsvSource(
        "2026-12-12,2026-12-14", // Saturday, example 4 of the step 3 contract
        "2026-12-14,2026-12-14", // Monday
        "2026-04-05,2026-04-07", // Easter
        "2026-12-24,2026-12-28"  // December 24-26 and Sunday
    )
    fun `should pay interest on the end of period or the next working day`(endDate: LocalDate, paymentDate: LocalDate) {
        listOf(BondType.ROR, BondType.DOR, BondType.COI).map { BondTerm.paymentDate(it, endDate) } shouldBe
            List(3) { paymentDate }
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["OTS", "TOS", "EDO", "ROS", "ROD"])
    fun `should have no payment date when interest is paid only at redemption`(type: BondType) {
        BondTerm.paymentDate(type, LocalDate.of(2026, 12, 12)) shouldBe null
        BondTerm.paymentDate(type, LocalDate.of(2026, 12, 14)) shouldBe null
    }

    @ParameterizedTest(name = "matures {0}, paid {1}")
    @CsvSource(
        "2026-12-26,2026-12-28", // Saturday and a holiday
        "2026-12-28,2026-12-28",
        "2026-12-24,2026-12-28"
    )
    fun `should pay matured bond on the next working day`(maturityDate: LocalDate, paymentDate: LocalDate) {
        BondTerm.maturityPaymentDate(maturityDate) shouldBe paymentDate
    }

    private fun shouldHavePeriodEnds(type: BondType, purchaseDate: String, vararg ends: String) {
        val expected = ends.map { LocalDate.parse(it) }

        expected.indices.map { BondTerm.periodEnd(type, LocalDate.parse(purchaseDate), it + 1) } shouldBe expected
        periods(type, purchaseDate).map { it.endDate } shouldBe expected
    }

    private fun periods(type: BondType, purchaseDate: String) =
        BondTerm.periods(type, LocalDate.parse(purchaseDate), BigDecimal("4.40"))

    private fun rates(type: BondType) = periods(type, "2026-12-10").map { it.normalized().annualRate }

    private fun period(number: Int, start: String, end: String, rate: String?) =
        BondPeriod(number, LocalDate.parse(start), LocalDate.parse(end), rate?.let { BigDecimal(it) })

    // The contract does not fix the scale of the rate, so it is ignored here.
    private fun BondPeriod.normalized() =
        copy(annualRate = annualRate?.let { BigDecimal(it.stripTrailingZeros().toPlainString()) })
}
