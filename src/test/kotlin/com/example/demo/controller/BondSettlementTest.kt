package com.example.demo.controller

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

/** Automatic payment of interest and redemption at maturity. */
class BondSettlementTest : BondHttpTest() {

    @Test
    fun `should pay interest of two purchases of one series separately on payment day`() {
        setBalance("60000.00")
        on("2026-11-10") {
            buy("DOR", 400, "4.20", "2026-11-10", margin = "0.15", fee = "0.70")
            buy("DOR", 140, "4.20", "2026-11-10", margin = "0.15", fee = "0.70")
        }

        settleOn("2026-12-09")
        incomes().shouldBeEmpty()
        balance() shouldBeEqualComparingTo BigDecimal("6000.00")

        settleOn("2026-12-10")
        incomes().sorted() shouldBe
            listOf("2026-12-10 113.40 Odsetki: DOR1128", "2026-12-10 39.69 Odsetki: DOR1128")
        balance() shouldBeEqualComparingTo BigDecimal("6153.09")
        settledPeriods() shouldBe
            listOf("1 1 2026-12-10 140.00 26.60 113.40", "2 1 2026-12-10 49.00 9.31 39.69")
        assertJson(
            findBonds().first(),
            """{"id":1,"quantity":400,"missingRates":[],"maturityPaymentDate":"2028-11-10"}"""
        )
        val periods = findBonds().first()["periods"]
        assertJson(
            periods[0],
            """{"number":1,"settlement":{"date":"2026-12-10","grossInterest":140.00,"tax":26.60,"netInterest":113.40}}"""
        )
        assertJson(periods[1], """{"number":2,"settlement":null}""")
    }

    @Test
    fun `should redeem bond with discount on first working day after maturity`() {
        // Matures on Saturday 2026-12-26, so it is paid on Monday. Earlier interest was paid before it was recorded.
        on("2026-12-20") {
            buy("ROR", 100, "4.00", "2025-12-26", margin = "0", fee = "0.50", price = "99.90")
            bodyOf(putRates(1, 12 to "4.00"))
        }
        val before = storedData()

        settleOn("2026-12-27")
        storedData() shouldBe before
        findBonds().single()["maturityPaymentDate"].asText() shouldBe "2026-12-28"

        settleOn("2026-12-28")
        findBonds().shouldBeEmpty()
        balance() shouldBeEqualComparingTo BigDecimal("50034.83")
        incomes() shouldBe listOf("2026-12-28 34.83 Odsetki: ROR1226")
        storedBonds() shouldBe listOf("100 2026-12-28")
        storedRedemptions() shouldBe listOf("1 2026-12-28 100 - 10024.83 43.00 8.17")
        settledPeriods().shouldBeEmpty()
        val closed = findClosed().single()
        assertJson(
            closed,
            """{"redemptionId":1,"id":1,"quantity":100,"nominalValue":10000.00,"purchasedQuantity":100,
                "redemptionDate":"2026-12-28","price":null,"payout":10024.83,"netProfit":34.83,
                "grossInterest":43.00,"tax":8.17,"maturityDate":"2026-12-26","maturityPaymentDate":"2026-12-28"}"""
        )
        closed["periods"].last()["settlement"].isNull shouldBe true
    }

    @Test
    fun `should redeem other bond types at maturity`() {
        on("2026-12-26") {
            buy("OTS", 10, "2.00", "2026-11-01")
            buy("COI", 10, "4.00", "2022-12-28", margin = "1.50", fee = "2.00", price = "99.90")
            bodyOf(putRates(2, 4 to "5.00"))
        }

        settleOn("2027-02-01")

        findBonds().shouldBeEmpty()
        storedRedemptions().sorted() shouldBe
            listOf("1 2027-02-01 10 - 1004.05 5.00 0.95", "2 2026-12-28 10 - 1040.31 51.00 9.69")
        incomes().sorted() shouldBe listOf("2026-12-28 41.31 Odsetki: COI1226", "2027-02-01 4.05 Odsetki: OTS0227")
        balance() shouldBeEqualComparingTo BigDecimal("50045.36")
    }

    @Test
    fun `should wait for missing rate and redeem right after it is entered`() {
        buyLongBondWithoutLastRate()
        val before = storedData()

        settleOn("2026-12-30")
        storedData() shouldBe before
        assertJson(findBonds().single(), """{"id":1,"quantity":10,"missingRates":[10]}""")

        val answer = objectMapper.readTree(bodyOf(putRates(1, 10 to "5.00")))

        assertClosedAnswer(answer)
        findBonds().shouldBeEmpty()
        storedRedemptions() shouldBe listOf("1 2026-12-28 10 - 1531.81 657.80 124.99")
        incomes() shouldBe listOf("2026-12-28 532.81 Odsetki: EDO1226")
        balance() shouldBeEqualComparingTo BigDecimal("50532.81")
    }

    @Test
    fun `should not redeem before all interest due earlier is paid`() {
        // Interest of period 11 is due on 2026-11-30, because 2026-11-28 is Saturday.
        on("2026-11-20") { buy("ROR", 100, "4.00", "2025-12-28", margin = "0", fee = "0.50") }
        on("2026-12-01") { bodyOf(putRates(1, 12 to "4.00")) }

        settleOn("2026-12-28")
        incomes().shouldBeEmpty()
        findBonds().single()["missingRates"].map { it.asInt() } shouldBe listOf(11)

        bodyOf(putRates(1, 11 to "4.80"))
        settledPeriods() shouldBe listOf("1 11 2026-11-30 40.00 7.60 32.40")
        storedRedemptions() shouldBe listOf("1 2026-12-28 100 - 10026.73 33.00 6.27")
        incomes().sorted() shouldBe listOf("2026-11-30 32.40 Odsetki: ROR1226", "2026-12-28 26.73 Odsetki: ROR1226")
        balance() shouldBeEqualComparingTo BigDecimal("50059.13")
    }

    @Test
    fun `should pay interest due before full redemption of closed bond`() {
        buyMonthlyBondRecordedInDecember()
        // State left by step 3, which did not book any interest.
        setRateInDatabase(1, 2, "4.00")
        jdbcTemplate.update(
            """insert into bond_redemption (bond_id, redemption_date, quantity, price, payout)
                values (1, '2026-12-15', 100, 99.82, 9982.00)"""
        )
        jdbcTemplate.update("update bond set closed_date = '2026-12-15' where id = 1")

        repeat(2) { settleOn("2026-12-26") }

        incomes() shouldBe listOf("2026-12-14 26.73 Odsetki: ROR1027")
        settledPeriods() shouldBe listOf("1 2 2026-12-14 33.00 6.27 26.73")
        balance() shouldBeEqualComparingTo BigDecimal("40026.73")
        storedBonds() shouldBe listOf("100 2026-12-15")
        assertJson(
            findClosed().single()["periods"][1],
            """{"number":2,"settlement":{"date":"2026-12-14","grossInterest":33.00,"tax":6.27,"netInterest":26.73}}"""
        )
    }

    // Period 2 is paid on 2026-12-14. Period 1 was paid on 2026-11-16, before the bond was recorded.
    @ParameterizedTest
    @CsvSource("2026-12-14, 1, 40026.73", "2026-12-15, 0, 40000.00")
    fun `should pay only interest due on day of recording or later`(recorded: String, count: Int, balance: String) {
        on(recorded) {
            buy("ROR", 100, "4.00", "2026-10-14", margin = "0", fee = "0.50")
            bodyOf(putRates(1, 2 to "4.00"))
        }

        settleOn("2026-12-26")

        incomes() shouldBe List(count) { "2026-12-14 26.73 Odsetki: ROR1027" }
        balance() shouldBeEqualComparingTo BigDecimal(balance)
        findBonds().single()["missingRates"].size() shouldBe 0
    }

    @Test
    fun `should show all rates that hold back payments`() {
        buyMonthlyBondOnPurchaseDay()

        settleOn("2027-01-20")

        settledPeriods() shouldBe listOf("1 1 2026-11-12 33.00 6.27 26.73")
        findBonds().single()["missingRates"].map { it.asInt() } shouldBe listOf(2, 3)
    }

    @Test
    fun `should book every overdue month once and with its own date`() {
        buyMonthlyBondOnPurchaseDay()
        mapOf(2 to "4.20", 3 to "4.80", 4 to "3.60", 5 to "3.00").forEach { (number, rate) ->
            setRateInDatabase(1, number, rate)
        }

        settleOn("2027-03-20")

        val settled = storedData()
        incomes().sorted() shouldBe listOf(
            "2026-11-12 26.73 Odsetki: ROR1027",
            "2026-12-14 28.35 Odsetki: ROR1027",
            "2027-01-12 32.40 Odsetki: ROR1027",
            "2027-02-12 24.30 Odsetki: ROR1027",
            "2027-03-12 20.25 Odsetki: ROR1027"
        )
        settledPeriods() shouldBe listOf(
            "1 1 2026-11-12 33.00 6.27 26.73",
            "1 2 2026-12-14 35.00 6.65 28.35",
            "1 3 2027-01-12 40.00 7.60 32.40",
            "1 4 2027-02-12 30.00 5.70 24.30",
            "1 5 2027-03-12 25.00 4.75 20.25"
        )
        balance() shouldBeEqualComparingTo BigDecimal("40132.03")

        settleOn("2027-03-20")
        storedData() shouldBe settled
    }

    @Test
    fun `should never change booked amounts automatically`() {
        buyMonthlyBondRecordedInDecember()
        on("2026-12-26") {
            buyMaturingYearlyBond()
            bodyOf(putRates(1, 2 to "4.00"))
        }
        settleOn("2026-12-28")
        incomes().size shouldBe 2
        jdbcTemplate.update("update bond_period set annual_rate = 8.00 where annual_rate is not null")
        val before = storedData()

        settleOn("2026-12-29")

        storedData() shouldBe before
    }

    @Test
    fun `should settle other bonds when account of one is deleted and retry it later`() {
        testDataBuilder.account(2, BigDecimal("0.00"), "account2")
        repeat(2) { buyMonthlyBondOnPurchaseDay() }
        jdbcTemplate.update("update bond set account_id = 2 where id = 1")
        testDataBuilder.accountDeleted(2)

        settleOn("2026-11-12")
        settledPeriods() shouldBe listOf("2 1 2026-11-12 33.00 6.27 26.73")
        balance() shouldBeEqualComparingTo BigDecimal("30026.73")

        jdbcTemplate.update("update account set del = false where id = 2")
        settleOn("2026-11-13")
        settledPeriods() shouldBe
            listOf("1 1 2026-11-12 33.00 6.27 26.73", "2 1 2026-11-12 33.00 6.27 26.73")
        jdbcTemplate.queryForObject("select money from account where id = 2", BigDecimal::class.java)!!
            .shouldBeEqualComparingTo(BigDecimal("26.73"))
        balance() shouldBeEqualComparingTo BigDecimal("30026.73")
    }

    @Test
    fun `should show no settlement and payment day of maturity after purchase`() {
        // 2029-12-26 is a holiday.
        val created = objectMapper.readTree(buy("TOS", 1, "4.40", "2026-12-26", fee = "1.00"))

        assertJson(
            created,
            """{"missingRates":[],"maturityDate":"2029-12-26","maturityPaymentDate":"2029-12-27",
                "periods":[{"settlement":null},{"settlement":null},{"settlement":null}]}"""
        )
        findBonds().single().toString() shouldBe created.toString()
    }
}
