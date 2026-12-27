package com.example.demo.controller

import com.example.demo.TestHttpResponse
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal

/** Changes of amounts that were already booked, caused by a late redemption or a corrected rate. */
class BondCorrectionTest : BondHttpTest() {

    @Test
    fun `should lower booked interest when redemption is entered late`() {
        settleMonthlyInterest()
        val income = incomeIds()
        setTime("2026-12-20T12:00:00Z")

        bodyOf(redeem(1, redemptionJson("40", "99.70", "2026-12-10")))

        balance() shouldBeEqualComparingTo BigDecimal("44004.03")
        incomes() shouldBe listOf("2026-12-15 16.03 Odsetki: ROR1027")
        incomeIds() shouldBe income
        settledPeriods() shouldBe listOf("1 2 2026-12-15 19.80 3.77 16.03")
        assertJson(
            findBonds().single()["periods"][1],
            """{"settlement":{"date":"2026-12-15","grossInterest":19.80,"tax":3.77,"netInterest":16.03}}"""
        )
    }

    @Test
    fun `should remove booked interest when all units were redeemed before payment day`() {
        settleMonthlyInterest()

        bodyOf(redeem(1, redemptionJson("100", "99.82", "2026-12-15")))

        balance() shouldBeEqualComparingTo BigDecimal("49982.00")
        incomes().shouldBeEmpty()
        settledPeriods().shouldBeEmpty()
        storedBonds() shouldBe listOf("100 2026-12-15")
        findClosed().single()["periods"][1]["settlement"].isNull shouldBe true
    }

    @ParameterizedTest
    @CsvSource("50111.69, 50103.01", "5.00, -3.68")
    fun `should lower redemption at maturity when earlier redemption is entered late`(before: String, after: String) {
        redeemYearlyBondAtMaturity()
        setBalance(before)

        bodyOf(redeem(1, redemptionJson("4", "109.00", "2026-12-27")))

        balance() shouldBeEqualComparingTo BigDecimal(after)
        incomes().sorted() shouldBe listOf("2026-12-27 36.00 Odsetki: TOS1226", "2026-12-28 67.01 Odsetki: TOS1226")
        storedRedemptions().sorted() shouldBe
            listOf("1 2026-12-27 4 109.00 436.00 - -", "1 2026-12-28 6 - 667.01 82.74 15.73")
        storedBonds() shouldBe listOf("10 2026-12-28")
        findBonds().shouldBeEmpty()
        assertJson(
            findClosed().first(),
            """{"quantity":6,"nominalValue":600.00,"price":null,"payout":667.01,"netProfit":67.01,
                "grossInterest":82.74,"tax":15.73}"""
        )
    }

    @Test
    fun `should withdraw redemption at maturity when all units were redeemed earlier`() {
        redeemYearlyBondAtMaturity()
        val before = storedData()
        assertError(
            redeem(1, redemptionJson("11", "109.00", "2026-12-27")),
            "Quantity must be a whole number between 1 and 10"
        )
        storedData() shouldBe before

        bodyOf(redeem(1, redemptionJson("10", "109.00", "2026-12-27")))

        balance() shouldBeEqualComparingTo BigDecimal("50090.00")
        incomes() shouldBe listOf("2026-12-27 90.00 Odsetki: TOS1226")
        storedRedemptions() shouldBe listOf("1 2026-12-27 10 109.00 1090.00 - -")
        storedBonds() shouldBe listOf("10 2026-12-27")
        findClosed().size shouldBe 1
        // The next run must not bring the withdrawn redemption back.
        val corrected = storedData()
        settleOn("2026-12-31")
        storedData() shouldBe corrected
    }

    @Test
    fun `should change redemption at maturity when rate of closed bond is corrected`() {
        buyLongBondWithoutLastRate()
        setTime("2026-12-30T12:00:00Z")
        bodyOf(putRates(1, 10 to "5.00"))
        val income = incomeIds()

        val answer = objectMapper.readTree(bodyOf(putRates(1, 10 to "6.00")))

        assertClosedAnswer(answer)
        // 12.80 more than before.
        balance() shouldBeEqualComparingTo BigDecimal("50545.61")
        incomes() shouldBe listOf("2026-12-28 545.61 Odsetki: EDO1226")
        incomeIds() shouldBe income
        storedRedemptions() shouldBe listOf("1 2026-12-28 10 - 1544.61 673.60 127.99")
    }

    @Test
    fun `should lower booked interest when rate is corrected`() {
        on("2026-11-10") { buy("DOR", 400, "4.80", "2026-11-10", margin = "0.15", fee = "0.70") }
        settleOn("2026-12-10")
        incomes() shouldBe listOf("2026-12-10 129.60 Odsetki: DOR1128")
        val income = incomeIds()

        bodyOf(putRates(1, 1 to "4.20"))

        balance() shouldBeEqualComparingTo BigDecimal("10113.40")
        incomes() shouldBe listOf("2026-12-10 113.40 Odsetki: DOR1128")
        incomeIds() shouldBe income
        settledPeriods() shouldBe listOf("1 1 2026-12-10 140.00 26.60 113.40")
    }

    @Test
    fun `should add and remove income when rate changes from zero and back`() {
        buyMonthlyBondRecordedInDecember()

        repeat(2) {
            bodyOf(putRates(1, 2 to "0"))
            incomes().shouldBeEmpty()
            settledPeriods() shouldBe listOf("1 2 2026-12-14 0.00 0.00 -")
            balance() shouldBeEqualComparingTo BigDecimal("40000.00")

            bodyOf(putRates(1, 2 to "4.00"))
            incomes() shouldBe listOf("2026-12-14 26.73 Odsetki: ROR1027")
            settledPeriods() shouldBe listOf("1 2 2026-12-14 33.00 6.27 26.73")
            balance() shouldBeEqualComparingTo BigDecimal("40026.73")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["redeem", "rates"])
    fun `should refuse correction when income was changed in database`(change: String) {
        settleMonthlyInterest()
        jdbcTemplate.update("update income set value = 30.00") shouldBe 1
        val before = storedData()

        assertError(send(change), "Income entry of ROR1027 was changed outside the application")

        storedData() shouldBe before
    }

    @ParameterizedTest
    @ValueSource(strings = ["redeem", "rates"])
    fun `should change nothing when settlement fails`(change: String) {
        buyMonthlyBondRecordedInDecember(purchaseDate = "2026-10-15")
        setRateInDatabase(1, 2, "4.00")
        val before = storedData()

        jdbcTemplate.execute("alter table bond_period add constraint test_forced_failure check (settled_date is null)")
        try {
            send(change).statusCode.is2xxSuccessful shouldBe false

            storedData() shouldBe before
        } finally {
            jdbcTemplate.execute("alter table bond_period drop constraint test_forced_failure")
        }

        // The same request works without the constraint, so nothing else caused the failure.
        bodyOf(send(change))
        settledPeriods().size shouldBe 1
    }

    @Test
    fun `should refuse rate when due interest cannot be paid to deleted account`() {
        buyMonthlyBondRecordedInDecember()
        testDataBuilder.accountDeleted(1)
        val before = storedData()

        assertError(putRates(1, 2 to "4.00"), "Account does not exist")

        storedData() shouldBe before
    }

    @Test
    fun `should correct the same income again when second late redemption is entered`() {
        settleMonthlyInterest()
        setTime("2026-12-20T12:00:00Z")
        bodyOf(redeem(1, redemptionJson("40", "99.70", "2026-12-10")))

        bodyOf(redeem(1, redemptionJson("50", "99.70", "2026-12-10")))

        // 10 units are left: 3.30 gross, 0.63 tax.
        incomes() shouldBe listOf("2026-12-15 2.67 Odsetki: ROR1027")
        settledPeriods() shouldBe listOf("1 2 2026-12-15 3.30 0.63 2.67")
        balance() shouldBeEqualComparingTo BigDecimal("48975.67")
    }

    @Test
    fun `should correct rate with units held on payment day when some were redeemed later`() {
        settleMonthlyInterest()
        bodyOf(redeem(1, redemptionJson("40", "99.70", "2026-12-20")))
        balance() shouldBeEqualComparingTo BigDecimal("44014.73")

        bodyOf(putRates(1, 2 to "4.80"))

        // All 100 units were held on 2026-12-15: 40.00 gross, 7.60 tax.
        incomes() shouldBe listOf("2026-12-15 32.40 Odsetki: ROR1027")
        settledPeriods() shouldBe listOf("1 2 2026-12-15 40.00 7.60 32.40")
        balance() shouldBeEqualComparingTo BigDecimal("44020.40")
    }

    /** Both requests change the interest of period 2. */
    private fun send(change: String): TestHttpResponse<String> =
        if (change == "redeem") redeem(1, redemptionJson("40", "99.70", "2026-12-10")) else putRates(1, 2 to "4.20")

    /** Interest of period 2 is booked: 26.73 on 2026-12-15. The balance is 40026.73. */
    private fun settleMonthlyInterest() {
        buyMonthlyBondRecordedInDecember(purchaseDate = "2026-10-15")
        on("2026-12-01") { bodyOf(putRates(1, 2 to "4.00")) }
        settleOn("2026-12-26")
        incomes() shouldBe listOf("2026-12-15 26.73 Odsetki: ROR1027")
        balance() shouldBeEqualComparingTo BigDecimal("40026.73")
    }

    /** 10 TOS redeemed automatically on 2026-12-28. The balance is 50111.69. */
    private fun redeemYearlyBondAtMaturity() {
        buyMaturingYearlyBond()
        settleOn("2026-12-28")
        storedRedemptions() shouldBe listOf("1 2026-12-28 10 - 1111.69 137.90 26.21")
        balance() shouldBeEqualComparingTo BigDecimal("50111.69")
    }

    private fun incomeIds(): List<Int> =
        jdbcTemplate.queryForList("select id from income order by id").map { (it["id"] as Number).toInt() }
}
