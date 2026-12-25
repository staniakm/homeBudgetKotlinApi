package com.example.demo.service

import com.example.demo.entity.Deposit
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.DepositProfit
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.time.LocalDate

/** BigDecimal equality includes scale, so every comparison here also checks the scale of calculated amounts. */
@Tag("unit")
class DepositProfitCalculatorTest {

    @Test
    fun `should calculate profit in the middle of the period with half of interest kept`() {
        // Example A, 181 of 365 days: 500 * 181 / 365 = 247.945 -> 247.95; 247.95 * 50% = 123.975 -> 123.98
        // tax: 123.98 * 19% = 23.5562 -> 23.56 (rounded up); 123.98 - 23.56 = 100.42; 405.00 - 100.42 = 304.58
        calculate(deposit(percent = "50"), "2026-07-01").shouldHaveProfits(
            atMaturity = profit("500.00", "95.00", "405.00", "10405.00"),
            accruedInterest = "247.95",
            ifClosedToday = profit("123.98", "23.56", "100.42", "10100.42"),
            lostNetInterest = "304.58"
        )
    }

    @Test
    fun `should return only principal on early close when no interest is kept`() {
        // Example B
        calculate(deposit(percent = "0"), "2026-07-01").shouldHaveProfits(
            atMaturity = profit("500.00", "95.00", "405.00", "10405.00"),
            accruedInterest = "247.95",
            ifClosedToday = profit("0.00", "0.00", "0.00", "10000.00"),
            lostNetInterest = "405.00"
        )
    }

    @Test
    fun `should have no accrued interest on the first day`() {
        // Example C, 0 of 181 days: 21 * 181 / 365 = 10.413 -> 10.41; tax 1.9779 -> 1.98
        val deposit = deposit("400.00", "5.25", "2026-01-10", "2026-07-10", "100")

        calculate(deposit, "2026-01-10").shouldHaveProfits(
            atMaturity = profit("10.41", "1.98", "8.43", "408.43"),
            accruedInterest = "0.00",
            ifClosedToday = profit("0.00", "0.00", "0.00", "400.00"),
            lostNetInterest = "8.43"
        )
    }

    @Test
    fun `should count leap day and keep 365 day year`() {
        // Example D, 90 of 91 days: 47.5 * 91 / 365 = 11.842 -> 11.84; 47.5 * 90 / 365 = 11.712 -> 11.71
        // tax: 2.2496 -> 2.25; 2.2249 -> 2.23 (rounded up)
        val deposit = deposit("1000.00", "4.75", "2027-12-01", "2028-03-01", "100")

        calculate(deposit, "2028-02-29").shouldHaveProfits(
            atMaturity = profit("11.84", "2.25", "9.59", "1009.59"),
            accruedInterest = "11.71",
            ifClosedToday = profit("11.71", "2.23", "9.48", "1009.48"),
            lostNetInterest = "0.11"
        )
    }

    @Test
    fun `should count 366 days for a full leap year`() {
        // 500 * 366 / 365 = 501.369 -> 501.37; tax 95.2603 -> 95.27; 501.37 - 95.27 = 406.10
        val deposit = deposit(start = "2028-01-01", end = "2029-01-01", percent = "0")

        calculate(deposit, "2028-01-01").atMaturity shouldBe profit("501.37", "95.27", "406.10", "10406.10")
    }

    // Examples E and F, and the same rule for other percents.
    @ParameterizedTest(name = "percent {0}, today {1}")
    @CsvSource(
        "0,2027-01-01", "50,2027-01-01", "100,2027-01-01",
        "0,2027-01-09", "50,2027-01-09", "100,2027-01-09"
    )
    fun `should pay full profit on end date and later whatever the percent`(percent: String, today: String) {
        val full = profit("500.00", "95.00", "405.00", "10405.00")

        calculate(deposit(percent = percent), today).shouldHaveProfits(
            atMaturity = full,
            accruedInterest = "500.00",
            ifClosedToday = full,
            lostNetInterest = "0.00"
        )
    }

    @Test
    fun `should tax one grosz of interest with one grosz`() {
        // Example G, 182 of 183 days: 0.01 * 183 / 365 = 0.00501 -> 0.01; 0.01 * 182 / 365 = 0.00498 -> 0.00
        val deposit = deposit("1.00", "1", "2026-01-01", "2026-07-03", "100")

        calculate(deposit, "2026-07-02").shouldHaveProfits(
            atMaturity = profit("0.01", "0.01", "0.00", "1.00"),
            accruedInterest = "0.00",
            ifClosedToday = profit("0.00", "0.00", "0.00", "1.00"),
            lostNetInterest = "0.00"
        )
    }

    // Example H; the amount without decimals checks that the payout still has scale 2.
    @ParameterizedTest
    @ValueSource(strings = ["1000.00", "1000"])
    fun `should return zeros with scale 2 for zero rate`(amount: String) {
        val none = profit("0.00", "0.00", "0.00", "1000.00")

        calculate(deposit(amount = amount, rate = "0", percent = "100"), "2026-07-01").shouldHaveProfits(
            atMaturity = none,
            accruedInterest = "0.00",
            ifClosedToday = none,
            lostNetInterest = "0.00"
        )
    }

    @Test
    fun `should calculate fractional rate and percent`() {
        // Example I, 76 of 183 days: a year gives 41.15159; * 183 / 365 = 20.632 -> 20.63; * 76 / 365 = 8.568 -> 8.57
        // 8.57 * 33.33% = 2.856 -> 2.86; tax: 3.9197 -> 3.92; 0.5434 -> 0.55 (rounded up)
        val deposit = deposit("1234.56", "3.3333", "2026-03-31", "2026-09-30", "33.33")

        calculate(deposit, "2026-06-15").shouldHaveProfits(
            atMaturity = profit("20.63", "3.92", "16.71", "1251.27"),
            accruedInterest = "8.57",
            ifClosedToday = profit("2.86", "0.55", "2.31", "1236.87"),
            lostNetInterest = "14.40"
        )
    }

    @Test
    fun `should round half of a grosz of interest up`() {
        // 365.00 at 0.5% gives 1.825 a year, exactly 0.005 a day.
        // 5 days: 0.025 -> 0.03, tax 0.0057 -> 0.01; 1 day: 0.005 -> 0.01, tax 0.0019 -> 0.01
        val deposit = deposit("365.00", "0.5", "2026-01-01", "2026-01-06", "100")

        calculate(deposit, "2026-01-02").shouldHaveProfits(
            atMaturity = profit("0.03", "0.01", "0.02", "365.02"),
            accruedInterest = "0.01",
            ifClosedToday = profit("0.01", "0.01", "0.00", "365.00"),
            lostNetInterest = "0.02"
        )
    }

    @Test
    fun `should accrue one day of interest on the day after start`() {
        // 500 * 1 / 365 = 1.369 -> 1.37; tax 0.2603 -> 0.27; 1.37 - 0.27 = 1.10; 405.00 - 1.10 = 403.90
        calculate(deposit(percent = "100"), "2026-01-02").shouldHaveProfits(
            atMaturity = profit("500.00", "95.00", "405.00", "10405.00"),
            accruedInterest = "1.37",
            ifClosedToday = profit("1.37", "0.27", "1.10", "10001.10"),
            lostNetInterest = "403.90"
        )
    }

    @Test
    fun `should still apply early close rules on the day before the end`() {
        // 500 * 364 / 365 = 498.630 -> 498.63
        // 100%: tax 94.7397 -> 94.74; 498.63 - 94.74 = 403.89; 405.00 - 403.89 = 1.11
        val allKept = calculate(deposit(percent = "100"), "2026-12-31")
        allKept.accruedInterest shouldBe BigDecimal("498.63")
        allKept.ifClosedToday shouldBe profit("498.63", "94.74", "403.89", "10403.89")
        allKept.lostNetInterest shouldBe BigDecimal("1.11")

        val nothingKept = calculate(deposit(percent = "0"), "2026-12-31")
        nothingKept.accruedInterest shouldBe BigDecimal("498.63")
        nothingKept.ifClosedToday shouldBe profit("0.00", "0.00", "0.00", "10000.00")
        nothingKept.lostNetInterest shouldBe BigDecimal("405.00")
    }

    @Test
    fun `should not lose precision for the highest amount and rate`() {
        // 365 days at 100%: interest = amount; tax 1899999999999.9981 -> 1900000000000.00
        val deposit = deposit(amount = "9999999999999.99", rate = "100", percent = "0")

        calculate(deposit, "2026-01-01").atMaturity shouldBe
            profit("9999999999999.99", "1900000000000.00", "8099999999999.99", "18099999999999.98")
    }

    @Test
    fun `should copy deposit fields unchanged`() {
        val deposit = Deposit(
            id = 42,
            name = "Lokata",
            accountId = 3,
            amount = BigDecimal("400.0"),
            annualRate = BigDecimal("5.2500"),
            startDate = LocalDate.of(2026, 1, 10),
            endDate = LocalDate.of(2026, 7, 10),
            autoRenew = true,
            earlyCloseInterestPercent = BigDecimal("50")
        )

        val details = calculate(deposit, "2026-02-01")

        Deposit(
            id = details.id,
            name = details.name,
            accountId = details.accountId,
            amount = details.amount,
            annualRate = details.annualRate,
            startDate = details.startDate,
            endDate = details.endDate,
            autoRenew = details.autoRenew,
            earlyCloseInterestPercent = details.earlyCloseInterestPercent
        ) shouldBe deposit
    }

    private fun calculate(deposit: Deposit, today: String) =
        DepositProfitCalculator.calculate(deposit, LocalDate.parse(today))

    private fun DepositDetails.shouldHaveProfits(
        atMaturity: DepositProfit,
        accruedInterest: String,
        ifClosedToday: DepositProfit,
        lostNetInterest: String
    ) {
        this.atMaturity shouldBe atMaturity
        this.accruedInterest shouldBe BigDecimal(accruedInterest)
        this.ifClosedToday shouldBe ifClosedToday
        this.lostNetInterest shouldBe BigDecimal(lostNetInterest)
    }

    private fun profit(gross: String, tax: String, net: String, payout: String) =
        DepositProfit(BigDecimal(gross), BigDecimal(tax), BigDecimal(net), BigDecimal(payout))

    /** By default 10000.00 at 5% for 365 days, which gives 500.00 of interest. */
    private fun deposit(
        amount: String = "10000.00",
        rate: String = "5",
        start: String = "2026-01-01",
        end: String = "2027-01-01",
        percent: String
    ) = Deposit(
        id = 1,
        name = "Lokata",
        accountId = 1,
        amount = BigDecimal(amount),
        annualRate = BigDecimal(rate),
        startDate = LocalDate.parse(start),
        endDate = LocalDate.parse(end),
        autoRenew = false,
        earlyCloseInterestPercent = BigDecimal(percent)
    )
}
