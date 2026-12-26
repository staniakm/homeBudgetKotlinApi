package com.example.demo.controller

import com.fasterxml.jackson.databind.JsonNode
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

class BondRedemptionControllerTest : BondHttpTest() {

    @Test
    fun `should return empty list when nothing was redeemed`() {
        buyExchangedBond()

        findClosed().shouldBeEmpty()
    }

    @Test
    fun `should redeem part of units and book profit as income`() {
        buyExchangedBond()
        balance() shouldBeEqualComparingTo BigDecimal("45005.00")

        val redeemed = redeemUnits(1, quantity = 20, price = "110.81")

        assertJson(
            redeemed,
            """{"redemptionId":1,"id":1,"accountId":1,"type":"EDO","series":"EDO0834","quantity":20,
                "nominalValue":2000.00,"purchasedQuantity":50,"purchasePrice":99.90,"redemptionDate":"2026-12-26",
                "price":110.81,"payout":2216.20,"netProfit":218.20,"grossInterest":null,"tax":null}"""
        )
        balance() shouldBeEqualComparingTo BigDecimal("47221.20")
        incomes() shouldBe listOf("2026-12-26 218.20 Odsetki: EDO0834")
        assertJson(
            findBonds().single(),
            """{"id":1,"quantity":30,"nominalValue":3000.00,"purchasedQuantity":50,"purchasePrice":99.90,
                "valuation":{"currentValue":3461.10,"accruedInterest":461.10,"estimated":false,"ifRedeemedToday":{
                 "deduction":60.00,"grossProfit":404.10,"tax":76.78,"netProfit":327.32,"payout":3324.32}}}"""
        )
        // The table keeps the number of units bought.
        storedBonds() shouldBe listOf("50 open")
        storedRedemptions() shouldBe listOf("1 2026-12-26 20 110.81 2216.20 - -")
    }

    @Test
    fun `should remove bond from active list when second redemption takes the rest`() {
        buyExchangedBond()
        redeemUnits(1, quantity = 20, price = "110.81")

        val last = redeemUnits(1, quantity = 30, price = "110.90")

        assertJson(last, """{"redemptionId":2,"id":1,"quantity":30,"payout":3327.00,"netProfit":330.00}""")
        findBonds().shouldBeEmpty()
        findClosed().map { it["redemptionId"].asLong() } shouldContainExactly listOf(2L, 1L)
        findClosed().map { it["id"].asLong() } shouldContainExactly listOf(1L, 1L)
        balance() shouldBeEqualComparingTo BigDecimal("50548.20")
        incomes() shouldBe listOf("2026-12-26 218.20 Odsetki: EDO0834", "2026-12-26 330.00 Odsetki: EDO0834")
        storedBonds() shouldBe listOf("50 2026-12-26")
        storedRedemptions() shouldBe
            listOf("1 2026-12-26 20 110.81 2216.20 - -", "1 2026-12-26 30 110.90 3327.00 - -")
        assertError(putRates(1, 3 to "4.90"), "Bond does not exist or is already redeemed")
    }

    @Test
    fun `should redeem with loss without booking income`() {
        buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50")

        val redeemed = redeemUnits(1, quantity = 40, price = "99.62")

        assertJson(redeemed, """{"quantity":40,"price":99.62,"payout":3984.80,"netProfit":-15.20,"tax":null}""")
        balance() shouldBeEqualComparingTo BigDecimal("43984.80")
        incomes().shouldBeEmpty()
        // 100.12 for each of 60 units, with the fee of 0.50.
        assertJson(
            findBonds().single(),
            """{"quantity":60,"nominalValue":6000.00,"purchasedQuantity":100,"valuation":{"accruedInterest":7.20,
                "currentValue":6007.20,"ifRedeemedToday":{"deduction":30.00,"grossProfit":-22.80,"tax":0.00,
                "netProfit":-22.80,"payout":5977.20}}}"""
        )
    }

    @ParameterizedTest
    @CsvSource("2026-12-14", "2026-12-15")
    fun `should redeem part of monthly bond around payment day`(redemptionDate: String) {
        buyMonthlyBondOnPurchaseDay()

        val redeemed = redeemUnits(1, quantity = 40, price = "99.82", date = redemptionDate)

        assertJson(
            redeemed, """{"redemptionDate":"$redemptionDate","quantity":40,"payout":3992.80,"netProfit":-7.20}"""
        )
        balance() shouldBeEqualComparingTo BigDecimal("43992.80")
        incomes().shouldBeEmpty()
        findBonds().single()["quantity"].asInt() shouldBe 60
        storedRedemptions() shouldBe listOf("1 $redemptionDate 40 99.82 3992.80 - -")
    }

    @Test
    fun `should close bond without rate of period paid on redemption day`() {
        buyMonthlyBondOnPurchaseDay()

        redeemUnits(1, quantity = 100, price = "99.82", date = "2026-12-14")

        findBonds().shouldBeEmpty()
        storedBonds() shouldBe listOf("100 2026-12-14")
    }

    @Test
    fun `should close bond without rates of periods paid before it was recorded`() {
        // Recorded on 2026-12-26. The interest of period 2 was paid on 2026-12-15.
        buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50")

        redeemUnits(1, quantity = 100, price = "99.62")

        findBonds().shouldBeEmpty()
        storedBonds() shouldBe listOf("100 2026-12-26")
    }

    @Test
    fun `should close bond with the latest redemption date when it was not entered last`() {
        buyMonthlyBondOnPurchaseDay()
        redeemUnits(1, quantity = 40, price = "99.82", date = "2026-12-15")

        assertRejected("Rate of period 2 is missing", 60, "99.90", "2026-11-05")
        bodyOf(putRates(1, 2 to "4.00"))
        redeemUnits(1, quantity = 60, price = "99.90", date = "2026-11-05")

        findBonds().shouldBeEmpty()
        storedBonds() shouldBe listOf("100 2026-12-15")
        findClosed().map { it["redemptionDate"].asText() } shouldContainExactly listOf("2026-12-15", "2026-11-05")
    }

    @Test
    fun `should book income on redemption date and not on day of entering it`() {
        buyYearlyBondOnPurchaseDay()

        redeemUnits(1, quantity = 2, price = "101.50", date = "2025-12-10")

        incomes() shouldBe listOf("2025-12-10 3.00 Odsetki: TOS0628")
        balance() shouldBeEqualComparingTo BigDecimal("49903.00")
    }

    @Test
    fun `should not book income when payout equals cost`() {
        buy("OTS", 10, "2.00", "2026-11-01")
        setTime("2027-02-10T12:00:00Z")

        // The last day before maturity on 2027-02-01.
        val redeemed = redeemUnits(1, quantity = 10, price = "100.00", date = "2027-01-31")

        redeemed["netProfit"].decimalValue() shouldBeEqualComparingTo BigDecimal.ZERO
        balance() shouldBeEqualComparingTo BigDecimal("50000.00")
        incomes().shouldBeEmpty()
    }

    @Test
    fun `should use today when redemption date is null`() {
        buyExchangedBond()

        val body = bodyOf(redeem(1, """{"quantity":1,"price":110.81,"redemptionDate":null}"""))

        objectMapper.readTree(body)["redemptionDate"].asText() shouldBe "2026-12-26"
    }

    // The unit is worth 100.12. The limits are 80% rounded up, and 120% or, for an estimate, 150% rounded down.
    @ParameterizedTest
    @CsvSource("true, 80.10", "true, 120.14", "false, 80.10", "false, 150.18")
    fun `should accept price on the limit`(rateKnown: Boolean, price: String) {
        buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50")
        if (rateKnown) bodyOf(putRates(1, 3 to "4.00"))

        redeemUnits(1, quantity = 1, price = price)

        findBonds().single()["quantity"].asInt() shouldBe 99
    }

    @Test
    fun `should check price against value on redemption date`() {
        // Worth 102.21 on 2025-12-10 (183 of 365 days) and 106.90 today.
        buyYearlyBondOnPurchaseDay()

        assertRejected("Redemption price must be between 81.77 and 122.65", 1, "122.66", "2025-12-10")
        redeemUnits(1, quantity = 1, price = "122.65", date = "2025-12-10")
        assertRejected("Redemption price must be between 85.52 and 128.28", 1, "128.29", "2026-12-26")
    }

    @Test
    fun `should return the same complete element after redemption and in closed list`() {
        buy("COI", 10, "6.00", "2025-03-10", margin = "1.50", fee = "2.00")

        val redeemed = redeemUnits(1, quantity = 4, price = "101.00")

        assertJson(
            redeemed,
            """{"redemptionId":1,"id":1,"accountId":1,"type":"COI","series":"COI0329","quantity":4,
                "nominalValue":400.00,"purchasedQuantity":10,"purchasePrice":100.00,"purchaseDate":"2025-03-10",
                "maturityDate":"2029-03-10","recordedDate":"2026-12-26","margin":1.50,"earlyRedemptionFee":2.00,
                "periods":[
                 {"number":1,"startDate":"2025-03-10","endDate":"2026-03-10","annualRate":6.00,"paymentDate":"2026-03-10"},
                 {"number":2,"startDate":"2026-03-10","endDate":"2027-03-10","annualRate":null,"paymentDate":"2027-03-10"},
                 {"number":3,"startDate":"2027-03-10","endDate":"2028-03-10","annualRate":null,"paymentDate":"2028-03-10"},
                 {"number":4,"startDate":"2028-03-10","endDate":"2029-03-10","annualRate":null,"paymentDate":"2029-03-12"}],
                "redemptionDate":"2026-12-26","price":101.00,"payout":404.00,"netProfit":4.00,
                "grossInterest":null,"tax":null}"""
        )
        findClosed().single().toString() shouldBe redeemed.toString()
    }

    @Test
    fun `should list redemptions of all bonds from the latest`() {
        buyMonthlyBondOnPurchaseDay()
        buyMonthlyBondOnPurchaseDay()
        redeemUnits(1, quantity = 1, price = "99.81", date = "2026-12-14")
        redeemUnits(2, quantity = 2, price = "99.82", date = "2026-12-20")
        redeemUnits(2, quantity = 3, price = "99.83", date = "2026-12-14")
        redeemUnits(1, quantity = 4, price = "99.84", date = "2026-12-10")
        // Rewriting the row moves it in the table, so the order cannot come from the order of inserts.
        jdbcTemplate.update("update bond_redemption set quantity = quantity where id = 3")

        val closed = findClosed()

        closed.map { it["redemptionId"].asLong() } shouldContainExactly listOf(2L, 3L, 1L, 4L)
        closed.map { it["id"].asLong() } shouldContainExactly listOf(2L, 2L, 1L, 1L)
        closed.map { it["quantity"].asInt() } shouldContainExactly listOf(2, 3, 1, 4)
        closed.forEach { element -> element["periods"].map { it["number"].asInt() } shouldBe (1..12).toList() }
    }

    @Test
    fun `should count remaining units of every bond after several redemptions`() {
        repeat(2) { buyExchangedBond() }
        repeat(2) { redeemUnits(2, quantity = 10, price = "110.81") }

        val bonds = findBonds().associateBy { it["id"].asLong() }

        assertJson(bonds.getValue(1), """{"quantity":50,"nominalValue":5000.00,"purchasedQuantity":50}""")
        assertJson(bonds.getValue(2), """{"quantity":30,"nominalValue":3000.00,"purchasedQuantity":50}""")
        bonds.values.forEach { bond -> bond["periods"].map { it["number"].asInt() } shouldBe (1..10).toList() }
    }

    @Test
    fun `should return purchased and remaining units after purchase and after change of rate`() {
        val created = objectMapper.readTree(buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50"))
        assertJson(created, """{"quantity":100,"nominalValue":10000.00,"purchasedQuantity":100}""")
        redeemUnits(1, quantity = 40, price = "99.62")

        val updated = objectMapper.readTree(bodyOf(putRates(1, 3 to "3.75")))

        // 100.11 for each of 60 units.
        assertJson(
            updated,
            """{"quantity":60,"nominalValue":6000.00,"purchasedQuantity":100,
                "valuation":{"accruedInterest":6.60,"currentValue":6006.60,"estimated":false}}"""
        )
        findBonds().single().toString() shouldBe updated.toString()
    }

    @Test
    fun `should show working day of interest payment for monthly bond`() {
        val created = objectMapper.readTree(buyMonthlyBondOnPurchaseDay())

        // Three periods end on Saturday or Sunday.
        val expectedDates = listOf(
            "2026-11-12", "2026-12-14", "2027-01-12", "2027-02-12", "2027-03-12", "2027-04-12",
            "2027-05-12", "2027-06-14", "2027-07-12", "2027-08-12", "2027-09-13", "2027-10-12"
        )
        val redeemed = redeemUnits(1, quantity = 1, price = "99.82")
        val updated = objectMapper.readTree(bodyOf(putRates(1, 2 to "4.00")))
        listOf(created, redeemed, updated, findBonds().single(), findClosed().single()).forEach {
            paymentDates(it) shouldBe expectedDates
        }
    }

    @Test
    fun `should move interest payment after public holidays`() {
        // COI ends on Christmas every year. The first period of DOR ends on 11 November.
        buy("COI", 1, "6.00", "2026-12-25", margin = "1.50", fee = "2.00")
        buy("DOR", 1, "4.00", "2026-10-11", margin = "0.15", fee = "0.70")

        val bonds = findBonds().associateBy { it["type"].asText() }

        paymentDates(bonds.getValue("COI")) shouldBe listOf("2027-12-27", "2028-12-27", "2029-12-27", "2030-12-27")
        paymentDates(bonds.getValue("DOR")).take(2) shouldBe listOf("2026-11-12", "2026-12-11")
    }

    @ParameterizedTest
    @CsvSource("OTS, , ", "TOS, , 1.00", "EDO, 2.00, 2.00", "ROS, 2.00, 2.00", "ROD, 2.00, 2.00")
    fun `should have no payment days for bond that pays interest at the end`(type: String, margin: String?, fee: String?) {
        buy(type, 2, "4.40", "2026-12-10", margin = margin, fee = fee)

        val redeemed = redeemUnits(1, quantity = 1, price = "100.00")

        listOf(redeemed, findBonds().single()).forEach { bond ->
            bond["periods"].forEach { period ->
                period.has("paymentDate") shouldBe true
                period["paymentDate"].isNull shouldBe true
            }
        }
    }

    /** Example D of step 2: 50 EDO bought for 99.90. One unit is worth 115.37 today. */
    private fun buyExchangedBond() {
        val id = objectMapper.readTree(
            buy("EDO", 50, "6.80", "2024-08-20", margin = "2.00", fee = "2.00", price = "99.90")
        )["id"].asLong()
        bodyOf(putRates(id, 2 to "6.20", 3 to "4.90"))
    }

    private fun redeemUnits(id: Long, quantity: Int, price: String, date: String? = null): JsonNode =
        objectMapper.readTree(bodyOf(redeem(id, redemptionJson(quantity.toString(), price, date))))

    private fun assertRejected(message: String, quantity: Int, price: String, date: String) {
        val before = storedData()

        assertError(redeem(1, redemptionJson(quantity.toString(), price, date)), message)

        storedData() shouldBe before
    }

    private fun paymentDates(bond: JsonNode): List<String> = bond["periods"].map { it["paymentDate"].asText() }

    private fun assertJson(actual: JsonNode, expected: String) = assertJson(actual, objectMapper.readTree(expected))
}
