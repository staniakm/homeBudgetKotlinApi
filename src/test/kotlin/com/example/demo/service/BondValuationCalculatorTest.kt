package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondRedemption
import com.example.demo.entity.BondType
import com.example.demo.entity.BondValuation
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.time.LocalDate

/** Rates are written as "4.00;-;3.75": one for each period from the first, "-" or nothing when not entered yet. */
@Tag("unit")
class BondValuationCalculatorTest {

    private val today = LocalDate.of(2026, 12, 26)

    // Examples A-D of the contract with their variants.

    @Test
    fun `should value TOS bond`() {
        // 104.40 x (1 + 4.40% x 199 / 365) = 106.904 -> 106.90
        val bond = bond(BondType.TOS, "2025-06-10", "4.40;4.40;4.40", quantity = 3, fee = "1.00")

        shouldBeWorth(
            bond, accrued = "20.70", current = "320.70", estimated = false,
            deduction = "3.00", gross = "17.70", tax = "3.37", net = "14.33", payout = "314.33"
        )
    }

    @Test
    fun `should estimate ROR bond with missing rate of current period`() {
        // 100 x (1 + 4.00% x 11 / (31 x 12)) = 100.118 -> 100.12
        val bond = bond(BondType.ROR, "2026-10-15", "4.00", quantity = 100, fee = "0.50")

        shouldBeWorth(
            bond, accrued = "12.00", current = "10012.00", estimated = true,
            deduction = "50.00", gross = "-38.00", tax = "0.00", net = "-38.00", payout = "9962.00"
        )
    }

    @Test
    fun `should not estimate ROR bond when only a finished period has no rate`() {
        // 100 x (1 + 3.75% x 11 / (31 x 12)) = 100.111 -> 100.11
        val bond = bond(BondType.ROR, "2026-10-15", "4.00;-;3.75", quantity = 100, fee = "0.50")

        shouldBeWorth(
            bond, accrued = "11.00", current = "10011.00", estimated = false,
            deduction = "50.00", gross = "-39.00", tax = "0.00", net = "-39.00", payout = "9961.00"
        )
    }

    @Test
    fun `should value COI bond without interest paid out for finished period`() {
        // 100 x (1 + 4.10% x 291 / 365) = 103.269 -> 103.27
        val bond = bond(BondType.COI, "2025-03-10", "6.00;4.10", quantity = 10, fee = "2.00")

        shouldBeWorth(
            bond, accrued = "32.70", current = "1032.70", estimated = false,
            deduction = "20.00", gross = "12.70", tax = "2.42", net = "10.28", payout = "1010.28"
        )
    }

    @Test
    fun `should estimate COI bond with missing rate of current period`() {
        // 100 x (1 + 6.00% x 291 / 365) = 104.784 -> 104.78
        val bond = bond(BondType.COI, "2025-03-10", "6.00", quantity = 10, fee = "2.00")

        shouldBeWorth(
            bond, accrued = "47.80", current = "1047.80", estimated = true,
            deduction = "20.00", gross = "27.80", tax = "5.29", net = "22.51", payout = "1022.51"
        )
    }

    @Test
    fun `should value EDO bond bought at a discount`() {
        // 100 x 1.068 x 1.062 x (1 + 4.90% x 128 / 365) = 115.371 -> 115.37
        // gross profit: 768.50 interest - 100.00 fee + 50 x 0.10 discount
        val bond =
            bond(BondType.EDO, "2024-08-20", "6.80;6.20;4.90", quantity = 50, price = "99.90", fee = "2.00")

        shouldBeWorth(
            bond, accrued = "768.50", current = "5768.50", estimated = false,
            deduction = "100.00", gross = "673.50", tax = "127.97", net = "545.53", payout = "5540.53"
        )
    }

    @Test
    fun `should estimate EDO bond with missing rate of current period`() {
        // 100 x 1.068 x 1.062 x (1 + 6.20% x 128 / 365) = 115.888 -> 115.89
        val bond = bond(BondType.EDO, "2024-08-20", "6.80;6.20", quantity = 50, price = "99.90", fee = "2.00")

        shouldBeWorth(
            bond, accrued = "794.50", current = "5794.50", estimated = true,
            deduction = "100.00", gross = "699.50", tax = "132.91", net = "566.59", payout = "5561.59"
        )
    }

    @Test
    fun `should limit COI fee to interest in first period`() {
        // 100 x (1 + 4.75% x 16 / 365) = 100.208 -> 100.21
        val bond = bond(BondType.COI, "2026-12-10", "4.75", quantity = 10, fee = "2.00")

        shouldBeWorth(
            bond, accrued = "2.10", current = "1002.10", estimated = false,
            deduction = "2.10", gross = "0.00", tax = "0.00", net = "0.00", payout = "1000.00"
        )
    }

    @Test
    fun `should limit ROR fee to interest in first period`() {
        // 100 x (1 + 4.00% x 25 / (31 x 12)) = 100.269 -> 100.27
        val bond = bond(BondType.ROR, "2026-12-01", "4.00", quantity = 100, fee = "0.50")

        shouldBeWorth(
            bond, accrued = "27.00", current = "10027.00", estimated = false,
            deduction = "27.00", gross = "0.00", tax = "0.00", net = "0.00", payout = "10000.00"
        )
    }

    @Test
    fun `should lose all interest when OTS bond is redeemed early`() {
        // 100 x (1 + 2.00% x 55 / (92 x 4)) = 100.299 -> 100.30
        val bond = bond(BondType.OTS, "2026-11-01", "2.00", quantity = 10)

        shouldBeWorth(
            bond, accrued = "3.00", current = "1003.00", estimated = false,
            deduction = "3.00", gross = "0.00", tax = "0.00", net = "0.00", payout = "1000.00"
        )
    }

    // Interest of one bond on chosen days.

    @ParameterizedTest(name = "{0} on {3}")
    @CsvSource(
        // the only period: 92 days, 0.50 at its end
        "OTS,2026-11-01,2.00,2026-11-01,0.00", // purchase day
        "OTS,2026-11-01,2.00,2026-11-02,0.01", // 0.0054
        "OTS,2026-11-01,2.00,2027-01-31,0.49", // 91 days: 0.4946
        // period 1: 31 days, 4% / 12; period 2: 30 days, 12% / 12
        "ROR,2026-10-15,4.00;12.00,2026-10-15,0.00",
        "ROR,2026-10-15,4.00;12.00,2026-10-16,0.01", // 0.0108
        "ROR,2026-10-15,4.00;12.00,2026-11-14,0.32", // 30 of 31 days: 0.3226
        "ROR,2026-10-15,4.00;12.00,2026-11-15,0.00", // period 1 has been paid out
        "ROR,2026-10-15,4.00;12.00,2026-11-16,0.03", // 1 of 30 days: 0.0333
        "ROR,2026-10-15,4.00;12.00,2026-12-14,0.97", // 29 of 30 days: 0.9667
        "DOR,2026-10-15,4.00;12.00,2026-10-15,0.00",
        "DOR,2026-10-15,4.00;12.00,2026-10-16,0.01",
        "DOR,2026-10-15,4.00;12.00,2026-11-14,0.32",
        "DOR,2026-10-15,4.00;12.00,2026-11-15,0.00",
        "DOR,2026-10-15,4.00;12.00,2026-11-16,0.03",
        "DOR,2026-10-15,4.00;12.00,2026-12-14,0.97",
        "COI,2025-03-10,6.00;4.10,2025-03-10,0.00",
        "COI,2025-03-10,6.00;4.10,2025-03-11,0.02", // 0.0164
        "COI,2025-03-10,6.00;4.10,2026-03-09,5.98", // 364 days: 5.9836
        "COI,2025-03-10,6.00;4.10,2026-03-10,0.00", // period 1 has been paid out
        "COI,2025-03-10,6.00;4.10,2026-03-11,0.01", // 0.0112
        "COI,2025-03-10,6.00;4.10,2027-03-09,4.09", // 4.0888
        // capitalized: 104.40, then 108.9936 -> 108.99
        "TOS,2025-06-10,4.40;4.40;4.40,2025-06-10,0.00",
        "TOS,2025-06-10,4.40;4.40;4.40,2025-06-11,0.01", // 0.0121
        "TOS,2025-06-10,4.40;4.40;4.40,2026-06-09,4.39", // 4.3879
        "TOS,2025-06-10,4.40;4.40;4.40,2026-06-10,4.40",
        "TOS,2025-06-10,4.40;4.40;4.40,2026-06-11,4.41", // 4.4126
        "TOS,2025-06-10,4.40;4.40;4.40,2027-06-09,8.98", // 8.9810
        "TOS,2025-06-10,4.40;4.40;4.40,2027-06-10,8.99",
        // capitalized: 106.80, then 113.4216
        "EDO,2024-08-20,6.80;6.20;4.90,2024-08-20,0.00",
        "EDO,2024-08-20,6.80;6.20;4.90,2024-08-21,0.02",  // 0.0186
        "EDO,2024-08-20,6.80;6.20;4.90,2025-08-19,6.78",  // 6.7814
        "EDO,2024-08-20,6.80;6.20;4.90,2025-08-20,6.80",
        "EDO,2024-08-20,6.80;6.20;4.90,2025-08-21,6.82",  // 6.8181
        "EDO,2024-08-20,6.80;6.20;4.90,2026-08-19,13.40", // 13.4035
        "EDO,2024-08-20,6.80;6.20;4.90,2026-08-20,13.42",
        "ROS,2024-08-20,6.80;6.20;4.90,2024-08-20,0.00",
        "ROS,2024-08-20,6.80;6.20;4.90,2025-08-19,6.78",
        "ROS,2024-08-20,6.80;6.20;4.90,2025-08-20,6.80",
        "ROS,2024-08-20,6.80;6.20;4.90,2025-08-21,6.82",
        "ROS,2024-08-20,6.80;6.20;4.90,2026-08-20,13.42",
        "ROD,2024-08-20,6.80;6.20;4.90,2024-08-20,0.00",
        "ROD,2024-08-20,6.80;6.20;4.90,2025-08-19,6.78",
        "ROD,2024-08-20,6.80;6.20;4.90,2025-08-20,6.80",
        "ROD,2024-08-20,6.80;6.20;4.90,2025-08-21,6.82",
        "ROD,2024-08-20,6.80;6.20;4.90,2026-08-20,13.42"
    )
    fun `should accrue interest from first to last day of a period`(
        type: BondType, purchaseDate: String, rates: String, date: LocalDate, accrued: BigDecimal
    ) {
        val valuation = BondValuationCalculator.calculate(bond(type, purchaseDate, rates), date)

        valuation.accruedInterest shouldBe accrued
        valuation.estimated shouldBe false
    }

    @ParameterizedTest(name = "{0} bought {1}: {4} days in period")
    @CsvSource(
        "OTS,2027-12-10,20.00,2028-02-20,91,3.96", // 5% x 72 / 91 = 3.956
        "OTS,2026-12-10,20.00,2027-02-20,90,4.00", // 5% x 72 / 90
        "ROR,2028-02-10,12.00,2028-02-25,29,0.52", // 1% x 15 / 29 = 0.517
        "ROR,2027-02-10,12.00,2027-02-25,28,0.54", // 1% x 15 / 28 = 0.536
        "DOR,2028-02-10,12.00,2028-02-25,29,0.52",
        "DOR,2027-02-10,12.00,2027-02-25,28,0.54",
        // 183 days: exactly a half of 366, but 5.0137 for 365
        "COI,2027-03-10,10.00,2027-09-09,366,5.00",
        "COI,2028-03-10,10.00,2028-09-09,365,5.01",
        "TOS,2027-03-10,10.00;10.00;10.00,2027-09-09,366,5.00",
        "TOS,2028-03-10,10.00;10.00;10.00,2028-09-09,365,5.01",
        "EDO,2027-03-10,10.00,2027-09-09,366,5.00",
        "EDO,2028-03-10,10.00,2028-09-09,365,5.01",
        "ROS,2027-03-10,10.00,2027-09-09,366,5.00",
        "ROS,2028-03-10,10.00,2028-09-09,365,5.01",
        "ROD,2027-03-10,10.00,2027-09-09,366,5.00",
        "ROD,2028-03-10,10.00,2028-09-09,365,5.01"
    )
    fun `should use real number of days in period`(
        type: BondType, purchaseDate: String, rates: String, date: LocalDate, days: Int, accrued: BigDecimal
    ) {
        BondValuationCalculator.calculate(bond(type, purchaseDate, rates), date).accruedInterest shouldBe accrued
    }

    // Rounding.

    @Test
    fun `should round value of one bond half up before multiplying by quantity`() {
        // 100 x (1 + 4.025% x 73 / 365) = 100.805 exactly -> 100.81; rounding only the total would give 8.05
        val bond = bond(BondType.COI, "2026-03-10", "4.025", quantity = 10)

        BondValuationCalculator.calculate(bond, LocalDate.of(2026, 5, 22)).accruedInterest shouldBe BigDecimal("8.10")
    }

    // Two finished years at 3.25%: 100 x 1.0325 x 1.0325 = 106.605625. Then 5 of 366 days:
    // TOS before maturity rounds it first:  106.61     x (1 + 0.0325 x 5 / 366) = 106.61     + 0.047334 = 106.657334 -> 106.66
    // the others do not:                   106.605625 x (1 + 0.0325 x 5 / 366) = 106.605625 + 0.047332 = 106.652957 -> 106.65
    @ParameterizedTest
    @CsvSource("TOS,6.66", "EDO,6.65", "ROS,6.65", "ROD,6.65")
    fun `should round capital after finished periods before maturity only for TOS`(type: BondType, accrued: BigDecimal) {
        val bond = bond(type, "2025-06-10", "3.25;3.25;3.25")

        BondValuationCalculator.calculate(bond, LocalDate.of(2027, 6, 15)).accruedInterest shouldBe accrued
    }

    // First day of period 3, so the value is the capital itself.
    // 3.325%:  100 x 1.03325^2  = 106.760556 -> 106.76; yearly: 103.325  -> 103.33, x 1.03325  = 106.7657 -> 106.77
    // 3.1375%: 100 x 1.031375^2 = 106.373439 -> 106.37; yearly: 103.1375 -> 103.14, x 1.031375 = 106.3760 -> 106.38
    @ParameterizedTest
    @CsvSource("3.325,6.76", "3.1375,6.37")
    fun `should round TOS capital once instead of after each period`(rate: String, accrued: BigDecimal) {
        val bond = bond(BondType.TOS, "2025-06-10", "$rate;$rate;$rate")

        BondValuationCalculator.calculate(bond, LocalDate.of(2027, 6, 10)).accruedInterest shouldBe accrued
    }

    // Period 3 has 366 days, 365 of them have passed. The capital is rounded:
    // 5.90%: 100 x 1.059^2 = 112.1481 -> 112.15; 112.15 x (1 + 5.90% x 365 / 366) = 118.7488 -> 118.75
    // 6.20%: 100 x 1.062^2 = 112.7844 -> 112.78; 112.78 x (1 + 6.20% x 365 / 366) = 119.7533 -> 119.75
    //        (119.7579 -> 119.76 if the capital was not rounded)
    // 4.40%: 100 x 1.044^2 = 108.9936 -> 108.99; 108.99 x (1 + 4.40% x 365 / 366) = 113.7725 -> 113.77
    @ParameterizedTest(name = "{1} at {0}%")
    @CsvSource(
        "5.90,1,18.75,118.75", "5.90,100,1875.00,11875.00",
        "6.20,1,19.75,119.75", "6.20,100,1975.00,11975.00",
        "4.40,1,13.77,113.77", "4.40,100,1377.00,11377.00"
    )
    fun `should use rounded capital of TOS on the day before maturity`(
        rate: String, quantity: Int, accrued: BigDecimal, current: BigDecimal
    ) {
        val bond = bond(BondType.TOS, "2025-06-10", "$rate;$rate;$rate", quantity = quantity)

        val valuation = BondValuationCalculator.calculate(bond, LocalDate.of(2028, 6, 9))

        valuation.accruedInterest shouldBe accrued
        valuation.currentValue shouldBe current
    }

    // At maturity only the final value of one bond is rounded, and then multiplied by the quantity:
    // 5.90%: 100 x 1.059^3 = 118.7648 -> 118.76 (118.77 from the rounded capital 112.15)
    // 6.20%: 100 x 1.062^3 = 119.7770 -> 119.78 (119.77 from the rounded capital 112.78)
    // 4.40%: 100 x 1.044^3 = 113.7893 -> 113.79
    @ParameterizedTest(name = "{1} at {0}%")
    @CsvSource(
        "5.90,1,18.76,118.76", "5.90,100,1876.00,11876.00", // not 11876.48
        "6.20,1,19.78,119.78", "6.20,100,1978.00,11978.00", // not 11977.70
        "4.40,1,13.79,113.79", "4.40,100,1379.00,11379.00"  // not 11378.93
    )
    fun `should round value of TOS only once from maturity day`(
        rate: String, quantity: Int, accrued: BigDecimal, current: BigDecimal
    ) {
        val bond = bond(BondType.TOS, "2025-06-10", "$rate;$rate;$rate", quantity = quantity)

        listOf("2028-06-10", "2028-06-11", "2029-06-10").forEach { date ->
            val valuation = BondValuationCalculator.calculate(bond, LocalDate.parse(date))

            valuation.accruedInterest shouldBe accrued
            valuation.currentValue shouldBe current
        }
    }

    // Fee.

    // 0.1% a year gives less interest than the 2.00 fee, also in later periods.
    @ParameterizedTest(name = "{0} on {1}")
    @CsvSource(
        "TOS,2026-06-18,1.30", "TOS,2027-06-18,2.30", // 100.127 -> 100.13 and 100.227 -> 100.23
        "EDO,2026-06-18,1.30", "EDO,2027-06-18,2.30",
        "ROS,2026-06-18,1.30", "ROS,2027-06-18,2.30",
        "ROD,2026-06-18,1.30", "ROD,2027-06-18,2.30"
    )
    fun `should never pay less than nominal value for capitalizing bond`(
        type: BondType, date: LocalDate, interest: String
    ) {
        val bond = bond(type, "2025-03-10", "0.10;0.10;0.10", quantity = 10, fee = "2.00")

        shouldBeWorth(
            bond, date, accrued = interest, current = "100$interest", estimated = false,
            deduction = interest, gross = "0.00", tax = "0.00", net = "0.00", payout = "1000.00"
        )
    }

    @ParameterizedTest(name = "{0} on {3}")
    @CsvSource(
        // 100 bonds, 4% / 12, fee 0.50 each
        "ROR,2026-10-15,4.00;4.00,2026-11-14,100,0.50,32.00,32.00,0.00,0.00,10000.00",  // last day of period 1
        "ROR,2026-10-15,4.00;4.00,2026-11-15,100,0.50,0.00,50.00,-50.00,0.00,9950.00",  // first day of period 2
        "ROR,2026-10-15,4.00;4.00,2026-11-25,100,0.50,11.00,50.00,-39.00,0.00,9961.00", // 10 of 30 days: 0.111
        "DOR,2026-10-15,4.00;4.00,2026-11-14,100,0.50,32.00,32.00,0.00,0.00,10000.00",
        "DOR,2026-10-15,4.00;4.00,2026-11-15,100,0.50,0.00,50.00,-50.00,0.00,9950.00",
        "DOR,2026-10-15,4.00;4.00,2026-11-25,100,0.50,11.00,50.00,-39.00,0.00,9961.00",
        // 10 bonds, fee 2.00 each
        "COI,2025-03-10,6.00;4.10,2025-04-10,10,2.00,5.10,5.10,0.00,0.00,1000.00",      // 31 days: 0.510
        "COI,2025-03-10,6.00;4.10,2026-03-09,10,2.00,59.80,20.00,39.80,7.57,1032.23",   // tax 7.562
        "COI,2025-03-10,6.00;4.10,2026-03-10,10,2.00,0.00,20.00,-20.00,0.00,980.00",
        "COI,2025-03-10,6.00;4.10,2026-04-10,10,2.00,3.50,20.00,-16.50,0.00,983.50"     // 31 days: 0.348
    )
    fun `should charge full fee from second period of bond paying interest out`(
        type: BondType, purchaseDate: String, rates: String, date: LocalDate, quantity: Int, fee: String,
        accrued: BigDecimal, deduction: BigDecimal, gross: BigDecimal, tax: BigDecimal, payout: BigDecimal
    ) {
        val valuation =
            BondValuationCalculator.calculate(bond(type, purchaseDate, rates, quantity = quantity, fee = fee), date)

        valuation.accruedInterest shouldBe accrued
        val redemption = checkNotNull(valuation.ifRedeemedToday)
        redemption.deduction shouldBe deduction
        redemption.grossProfit shouldBe gross
        redemption.tax shouldBe tax
        redemption.payout shouldBe payout
    }

    @Test
    fun `should deduct nothing when bond has no interest`() {
        val bond = bond(BondType.TOS, "2025-06-10", "0;0;0", quantity = 3, fee = "1.00")

        shouldBeWorth(
            bond, accrued = "0.00", current = "300.00", estimated = false,
            deduction = "0.00", gross = "0.00", tax = "0.00", net = "0.00", payout = "300.00"
        )
    }

    // Later periods, each with its own rate.

    // 100 bonds with a fee of 0.70 each. Rates: periods 1-12 and 15-23 4%, period 13 3%, period 14 6%, period 24 12%.
    @ParameterizedTest(name = "on {0}")
    @CsvSource(
        "2027-10-25,8.00,10008.00,-62.00,0.00,-62.00,9938.00,true",   // period 13: 3% / 12 x 10 / 31 = 0.081
        "2027-12-05,33.00,10033.00,-37.00,0.00,-37.00,9963.00,true",  // period 14: 6% / 12 x 20 / 30 = 0.333
        "2028-10-14,97.00,10097.00,27.00,5.13,21.87,10021.87,false"   // period 24: 12% / 12 x 29 / 30 = 0.967
    )
    fun `should value DOR bond in its second year`(
        date: LocalDate, accrued: String, current: String,
        gross: String, tax: String, net: String, payout: String, available: Boolean
    ) {
        val rates = List(12) { "4.00" } + listOf("3.00", "6.00") + List(9) { "4.00" } + "12.00"
        val bond = bond(BondType.DOR, "2026-10-15", rates.joinToString(";"), quantity = 100, fee = "0.70")

        shouldBeWorth(
            bond, date, accrued = accrued, current = current, estimated = false,
            deduction = "70.00", gross = gross, tax = tax, net = net, payout = payout, available = available
        )
    }

    // 10 bonds with a fee of 2.00 each, on day 143 of the last period.
    // ROS: 1.068 x 1.062 x 1.049 x 1.051 x 1.043 = 1.30424230
    //      130.424230 x (1 + 3.90% x 143 / 365) = 132.417 -> 132.42
    // ROD: 1.30424230 x 1.039 x 1.055 x 1.032 x 1.0475 x 1.026 x 1.0605 = 1.68158201
    //      168.158201 x (1 + 5.35% x 143 / 366) = 171.673 -> 171.67
    @ParameterizedTest(name = "{0} on {2}")
    @CsvSource(
        "ROS,6.80;6.20;4.90;5.10;4.30;3.90,2030-01-10,324.20,1324.20,304.20,57.80,246.40,1246.40",
        "ROD,6.80;6.20;4.90;5.10;4.30;3.90;5.50;3.20;4.75;2.60;6.05;5.35,2036-01-10,716.70,1716.70,696.70,132.38,564.32,1564.32"
    )
    fun `should capitalize different rates until the last period`(
        type: BondType, rates: String, date: LocalDate, accrued: String, current: String,
        gross: String, tax: String, net: String, payout: String
    ) {
        val bond = bond(type, "2024-08-20", rates, quantity = 10, fee = "2.00")

        shouldBeWorth(
            bond, date, accrued = accrued, current = current, estimated = false,
            deduction = "20.00", gross = gross, tax = tax, net = net, payout = payout
        )
    }

    @ParameterizedTest(name = "{0} on {2}")
    @CsvSource(
        // 130.424230 x 1.039 = 135.511
        "ROS,6.80;6.20;4.90;5.10;4.30;3.90,2030-08-20,355.10,1355.10",
        // 168.158201 x 1.0535 = 177.1547
        "ROD,6.80;6.20;4.90;5.10;4.30;3.90;5.50;3.20;4.75;2.60;6.05;5.35,2036-08-20,771.50,1771.50"
    )
    fun `should capitalize different rates of all periods on maturity day`(
        type: BondType, rates: String, date: LocalDate, accrued: BigDecimal, current: BigDecimal
    ) {
        BondValuationCalculator.calculate(bond(type, "2024-08-20", rates, quantity = 10), date) shouldBe BondValuation(
            date = date,
            accruedInterest = accrued,
            currentValue = current,
            estimated = false,
            ifRedeemedToday = null
        )
    }

    @Test
    fun `should not lose precision for the highest possible value`() {
        // 100 x 2^12 = 409600.00 for one bond
        val rates = List(12) { "100" }.joinToString(";")
        val bond = bond(BondType.ROD, "2024-08-20", rates, quantity = 1_000_000)

        val valuation = BondValuationCalculator.calculate(bond, LocalDate.of(2036, 8, 20))

        valuation.accruedInterest shouldBe BigDecimal("409500000000.00")
        valuation.currentValue shouldBe BigDecimal("409600000000.00")
    }

    // Discount and tax. On the purchase day there is no interest, so the profit is the discount alone.
    @ParameterizedTest(name = "{0} x {1}: profit {2}, tax {3}")
    @CsvSource(
        "3,100.00,0.00,0.00,0.00,300.00",
        "1,99.99,0.01,0.01,0.00,99.99",     // 0.0019
        "3,99.99,0.03,0.01,0.02,299.99",    // 0.0057; 0.03 if rounded for each bond
        "10,99.90,1.00,0.19,0.81,999.81",   // exact, not rounded up to 0.20
        "50,99.90,5.00,0.95,4.05,4999.05"   // 1.00 if rounded for each bond
    )
    fun `should tax discount and round tax up on the total`(
        quantity: Int, price: String, gross: String, tax: String, net: String, payout: String
    ) {
        val bond =
            bond(BondType.TOS, "2026-12-26", "4.40;4.40;4.40", quantity = quantity, price = price, fee = "1.00")

        shouldBeWorth(
            bond, accrued = "0.00", current = "${quantity * 100}.00", estimated = false,
            deduction = "0.00", gross = gross, tax = tax, net = net, payout = payout, available = false
        )
    }

    @Test
    fun `should tax discount of OTS bond although its interest is lost`() {
        val bond = bond(BondType.OTS, "2026-11-01", "2.00", quantity = 10, price = "99.90")

        shouldBeWorth(
            bond, accrued = "3.00", current = "1003.00", estimated = false,
            deduction = "3.00", gross = "1.00", tax = "0.19", net = "0.81", payout = "999.81"
        )
    }

    // First day of period 2: no interest and the full fee of 2.00, so one bond pays 98.00 before tax.
    @ParameterizedTest(name = "bought for {0}")
    @CsvSource(
        "97.50,5.00,0.95,4.05,979.05",
        "98.00,0.00,0.00,0.00,980.00",
        "98.01,-0.10,0.00,-0.10,980.00"
    )
    fun `should tax only profit left after fee`(price: String, gross: String, tax: String, net: String, payout: String) {
        val bond = bond(BondType.COI, "2025-03-10", "6.00;4.10", quantity = 10, price = price, fee = "2.00")

        shouldBeWorth(
            bond, LocalDate.of(2026, 3, 10), accrued = "0.00", current = "1000.00", estimated = false,
            deduction = "20.00", gross = gross, tax = tax, net = net, payout = payout
        )
    }

    // Missing rates. On 2026-12-26 the bonds are in period 3.
    @ParameterizedTest(name = "{0} with rates {2}")
    @CsvSource(
        // Only the current period matters: 11 of 31 days at 12% / 12 = 0.355.
        "ROR,2026-10-15,4.00;-;12.00,0.35,false",
        "ROR,2026-10-15,4.00;12.00,0.35,true",         // period 2 is nearer than period 1
        "ROR,2026-10-15,4.00;12.00;-;50.00,0.35,true", // a later rate is not used
        "DOR,2026-10-15,4.00;-;12.00,0.35,false",
        "DOR,2026-10-15,4.00;12.00,0.35,true",
        "DOR,2026-10-15,4.00;12.00;-;50.00,0.35,true",
        "COI,2024-08-20,6.00;-;4.90,1.72,false",       // 4.90% x 128 / 365 = 1.718
        "COI,2024-08-20,6.00;8.00,2.81,true",          // 8.00% x 128 / 365 = 2.805
        "COI,2024-08-20,6.00;8.00;-;50.00,2.81,true",
        // The current and all earlier periods matter.
        "EDO,2024-08-20,6.80;6.20;4.90,15.37,false",
        "EDO,2024-08-20,6.80;-;4.90,16.02,true",       // 100 x 1.068 x 1.068 x (1 + 4.90% x 128 / 365) = 116.022
        "EDO,2024-08-20,6.80;6.20,15.89,true",         // 115.888
        "EDO,2024-08-20,6.80;6.20;-;50.00,15.89,true",
        "EDO,2024-08-20,6.80,16.78,true",              // 100 x 1.068 x 1.068 x (1 + 6.80% x 128 / 365) = 116.782
        "ROS,2024-08-20,6.80;6.20;4.90,15.37,false",
        "ROS,2024-08-20,6.80;-;4.90,16.02,true",
        "ROS,2024-08-20,6.80;6.20,15.89,true",
        "ROS,2024-08-20,6.80;6.20;-;50.00,15.89,true",
        "ROS,2024-08-20,6.80,16.78,true",
        "ROD,2024-08-20,6.80;6.20;4.90,15.37,false",
        "ROD,2024-08-20,6.80;-;4.90,16.02,true",
        "ROD,2024-08-20,6.80;6.20,15.89,true",
        "ROD,2024-08-20,6.80;6.20;-;50.00,15.89,true",
        "ROD,2024-08-20,6.80,16.78,true"
    )
    fun `should use nearest earlier rate only when a needed one is missing`(
        type: BondType, purchaseDate: String, rates: String, accrued: BigDecimal, estimated: Boolean
    ) {
        val valuation = BondValuationCalculator.calculate(bond(type, purchaseDate, rates), today)

        valuation.accruedInterest shouldBe accrued
        valuation.estimated shouldBe estimated
    }

    // The missing rate does not change the value on the first day of its period yet.
    @ParameterizedTest(name = "{0} on {3}")
    @CsvSource(
        "ROR,2026-10-15,4.00;12.00,2026-12-15,0.00",
        "DOR,2026-10-15,4.00;12.00,2026-12-15,0.00",
        "COI,2025-03-10,6.00,2026-03-10,0.00",
        "EDO,2024-08-20,6.80;6.20,2026-08-20,13.42", // 100 x 1.068 x 1.062 = 113.4216
        "ROS,2024-08-20,6.80;6.20,2026-08-20,13.42",
        "ROD,2024-08-20,6.80;6.20,2026-08-20,13.42"
    )
    fun `should be estimated from first day of period without rate`(
        type: BondType, purchaseDate: String, rates: String, firstDay: LocalDate, accrued: BigDecimal
    ) {
        val bond = bond(type, purchaseDate, rates)

        BondValuationCalculator.calculate(bond, firstDay.minusDays(1)).estimated shouldBe false
        val valuation = BondValuationCalculator.calculate(bond, firstDay)
        valuation.estimated shouldBe true
        valuation.accruedInterest shouldBe accrued
    }

    @Test
    fun `should leave missing rates of the bond empty after estimation`() {
        val bond = bond(BondType.EDO, "2024-08-20", "6.80")

        BondValuationCalculator.calculate(bond, today).estimated shouldBe true

        bond shouldBe bond(BondType.EDO, "2024-08-20", "6.80")
        bond.periods.map { it.annualRate } shouldBe listOf(BigDecimal("6.80")) + List(9) { null }
    }

    // Maturity.

    @ParameterizedTest(name = "{0} matures {3}")
    @CsvSource(
        "OTS,2026-11-01,2.00,2027-02-01,0.50",
        "ROR,2026-10-15,12;12;12;12;12;12;12;12;12;12;12;3,2027-10-15,0.25",
        "DOR,2026-10-15,12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;12;3,2028-10-15,0.25",
        "TOS,2025-06-10,4.40;4.40;4.40,2028-06-10,13.79",      // 1.044^3 = 1.137893
        "COI,2025-03-10,6.00;6.00;6.00;4.10,2029-03-10,4.10",
        "EDO,2024-08-20,5;5;5;5;5;5;5;5;5;5,2034-08-20,62.89", // 1.05^10 = 1.628895
        "ROS,2024-08-20,5;5;5;5;5;5,2030-08-20,34.01",         // 1.05^6 = 1.340096
        "ROD,2024-08-20,5;5;5;5;5;5;5;5;5;5;5;5,2036-08-20,79.59" // 1.05^12 = 1.795856
    )
    fun `should freeze value with full last period from maturity day`(
        type: BondType, purchaseDate: String, rates: String, maturityDate: LocalDate, accrued: BigDecimal
    ) {
        val bond = bond(type, purchaseDate, rates)

        listOf(0L, 1L, 400L).forEach { daysLater ->
            val valuation = BondValuationCalculator.calculate(bond, maturityDate.plusDays(daysLater))

            valuation.date shouldBe maturityDate.plusDays(daysLater)
            valuation.accruedInterest shouldBe accrued
            valuation.currentValue shouldBe BigDecimal("100.00") + accrued
            valuation.estimated shouldBe false
            valuation.ifRedeemedToday shouldBe null
        }
    }

    @Test
    fun `should still show unavailable redemption on the day before maturity`() {
        // 100 x (1 + 3% x 29 / (30 x 12)) = 100.242 -> 100.24
        val bond =
            bond(BondType.ROR, "2026-10-15", "12;12;12;12;12;12;12;12;12;12;12;3", quantity = 100, fee = "0.50")

        shouldBeWorth(
            bond, LocalDate.of(2027, 10, 14), accrued = "24.00", current = "10024.00", estimated = false,
            deduction = "50.00", gross = "-26.00", tax = "0.00", net = "-26.00", payout = "9974.00", available = false
        )
    }

    // Dates: purchase, purchase + 7 days, purchase + 8 days, maturity - 20 days, maturity - 19 days.
    @ParameterizedTest(name = "{0} bought {1}")
    @CsvSource(
        "OTS,2026-11-01,2026-11-08,2026-11-09,2027-01-12,2027-01-13",
        "ROR,2026-10-15,2026-10-22,2026-10-23,2027-09-25,2027-09-26",
        "DOR,2026-10-15,2026-10-22,2026-10-23,2028-09-25,2028-09-26",
        "TOS,2025-06-10,2025-06-17,2025-06-18,2028-05-21,2028-05-22",
        "COI,2025-03-10,2025-03-17,2025-03-18,2029-02-18,2029-02-19",
        "EDO,2024-08-20,2024-08-27,2024-08-28,2034-07-31,2034-08-01",
        "ROS,2024-08-20,2024-08-27,2024-08-28,2030-07-31,2030-08-01",
        "ROD,2026-12-10,2026-12-17,2026-12-18,2038-11-20,2038-11-21"
    )
    fun `should allow redemption only between 8 days after purchase and 20 days before maturity`(
        type: BondType, purchaseDate: LocalDate,
        tooEarly: LocalDate, first: LocalDate, last: LocalDate, tooLate: LocalDate
    ) {
        val bond = bond(type, purchaseDate.toString(), if (type == BondType.TOS) "4;4;4" else "4")

        listOf(purchaseDate, tooEarly, first, last, tooLate).map {
            checkNotNull(BondValuationCalculator.calculate(bond, it).ifRedeemedToday).available
        } shouldBe listOf(false, false, true, true, false)
    }

    @ParameterizedTest
    @EnumSource(BondType::class)
    fun `should keep amounts consistent on every day of bond life`(type: BondType) {
        val bond = bond(
            type, "2024-08-20", if (type == BondType.TOS) "4.35;4.35;4.35" else "4.35",
            quantity = 7, price = "99.90", fee = if (type == BondType.OTS) null else "0.70"
        )
        val cost = BigDecimal("699.30") // 7 x 99.90

        generateSequence(bond.purchaseDate) { it.plusDays(1) }.takeWhile { it < bond.maturityDate }.forEach { date ->
            val valuation = BondValuationCalculator.calculate(bond, date)
            val redemption = checkNotNull(valuation.ifRedeemedToday)

            valuation.date shouldBe date
            valuation.currentValue shouldBe BigDecimal("700.00") + valuation.accruedInterest
            redemption.grossProfit shouldBe valuation.currentValue - redemption.deduction - cost
            redemption.netProfit shouldBe redemption.grossProfit - redemption.tax
            redemption.payout shouldBe cost + redemption.netProfit
        }
    }

    private fun shouldBeWorth(
        bond: Bond, date: LocalDate = today, accrued: String, current: String, estimated: Boolean,
        deduction: String, gross: String, tax: String, net: String, payout: String, available: Boolean = true
    ) {
        BondValuationCalculator.calculate(bond, date) shouldBe BondValuation(
            date = date,
            accruedInterest = BigDecimal(accrued),
            currentValue = BigDecimal(current),
            estimated = estimated,
            ifRedeemedToday = BondRedemption(
                available = available,
                deduction = BigDecimal(deduction),
                grossProfit = BigDecimal(gross),
                tax = BigDecimal(tax),
                netProfit = BigDecimal(net),
                payout = BigDecimal(payout)
            )
        )
    }

    private fun bond(
        type: BondType,
        purchaseDate: String,
        rates: String,
        quantity: Int = 1,
        price: String = "100.00",
        fee: String? = if (type == BondType.OTS) null else "0.00"
    ): Bond {
        val start = LocalDate.parse(purchaseDate)
        val knownRates = rates.split(";").map { rate -> rate.takeIf { it != "-" }?.let { BigDecimal(it) } }
        val periods = (1..type.periodCount).map { number ->
            BondPeriod(
                number = number,
                startDate = start.plusMonths((number - 1) * type.monthsPerPeriod),
                endDate = start.plusMonths(number * type.monthsPerPeriod),
                annualRate = knownRates.getOrNull(number - 1)
            )
        }
        return Bond(
            id = 7,
            accountId = 1,
            type = type,
            series = "${type}0000",
            quantity = quantity,
            purchasePrice = BigDecimal(price),
            nominalValue = BigDecimal("${quantity * 100}.00"),
            purchaseDate = start,
            maturityDate = periods.last().endDate,
            recordedDate = start,
            margin = if (type.variableRate) BigDecimal("1.50") else null,
            earlyRedemptionFee = fee?.let { BigDecimal(it) },
            periods = periods,
            deductedFromAccount = true
        )
    }
}
