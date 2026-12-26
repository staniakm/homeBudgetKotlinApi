package com.example.demo.controller

import com.example.demo.TestHttpResponse
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal

class BondRedemptionErrorTest : BondHttpTest() {

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{invalid-json}",
            "{}",
            """{"price":99.62}""",
            """{"quantity":null,"price":99.62}""",
            """{"quantity":40}""",
            """{"quantity":40,"price":null}""",
            """{"quantity":"abc","price":99.62}""",
            """{"quantity":40,"price":"abc"}""",
            """{"quantity":40,"price":99.62,"redemptionDate":"not-a-date"}"""
        ]
    )
    fun `should reject malformed request`(json: String) {
        buyMonthlyBond()

        assertRejected("Malformed request body") { redeem(1, json) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "0e-999999999", "-0.01", "99.621"])
    fun `should reject price that is not positive or has too many decimal places`(price: String) {
        buyMonthlyBond()

        assertRejected("Redemption price must be positive, with up to 2 decimal places") { redeem("40", price) }
    }

    @Test
    fun `should reject redemption in the future`() {
        buyMonthlyBond()

        assertRejected("Redemption date cannot be in the future") { redeem("40", "99.62", "2026-12-27") }
    }

    @Test
    fun `should reject redemption of unknown bond`() {
        buyMonthlyBond()

        assertRejected(NO_ACTIVE_BOND) { redeem(99, redemptionJson("40", "99.62")) }
    }

    @Test
    fun `should reject redemption when all units are redeemed`() {
        buyMonthlyBond()
        bodyOf(redeem("100", "99.62"))

        assertRejected(NO_ACTIVE_BOND) { redeem("1", "99.62") }
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "-1", "1.5", "101", "4294967297", "1e999999999", "1e-999999999"])
    fun `should reject quantity outside of purchased units`(quantity: String) {
        buyMonthlyBond()

        assertRejected("Quantity must be a whole number between 1 and 100") { redeem(quantity, "99.62") }
    }

    @Test
    fun `should reject quantity above remaining units`() {
        buy("EDO", 50, "6.80", "2024-08-20", margin = "2.00", fee = "2.00", price = "99.90")
        bodyOf(putRates(1, 2 to "6.20", 3 to "4.90"))
        bodyOf(redeem("20", "110.81"))

        assertRejected("Quantity must be a whole number between 1 and 30") { redeem("31", "110.90") }

        bodyOf(redeem("30", "110.90"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["2026-12-25", "2026-11-01", "2026-10-01"])
    fun `should reject redemption before the bond was recorded`(date: String) {
        buyMonthlyBond()

        assertRejected("Redemption date cannot be before the bond was recorded") { redeem("40", "99.62", date) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["2027-02-01", "2027-02-05"])
    fun `should reject redemption on maturity day or later`(date: String) {
        buyQuarterlyBondAndMoveAfterMaturity()

        assertRejected("Bond has already matured") { redeem("5", "100.00", date) }
    }

    // The unit is worth 100.12. 199.24 is the price of two units entered as the price of one.
    @ParameterizedTest
    @CsvSource(
        "true, 80.09, 120.14", "true, 120.15, 120.14", "true, 199.24, 120.14",
        "false, 80.09, 150.18", "false, 150.19, 150.18", "false, 199.24, 150.18"
    )
    fun `should reject price far from value`(rateKnown: Boolean, price: String, maximum: String) {
        buyMonthlyBond()
        if (rateKnown) bodyOf(putRates(1, 3 to "4.00"))

        assertRejected("Redemption price must be between 80.10 and $maximum") { redeem("2", price) }
    }

    @Test
    fun `should reject redemption not later than payment of settled period`() {
        buyMonthlyBondOnPurchaseDay()
        jdbcTemplate.update(
            """update bond_period set annual_rate = 4.00, settled_date = '2026-12-14', gross_interest = 33.00, tax = 6.27
                where number = 2"""
        ) shouldBe 1

        assertRejected("Period 2 is already settled") { redeem("40", "99.82", "2026-12-14") }

        bodyOf(redeem("40", "99.82", "2026-12-15"))
    }

    @Test
    fun `should reject closing of bond when rate of due period is missing`() {
        buyMonthlyBondOnPurchaseDay()

        assertRejected("Rate of period 2 is missing") { redeem("100", "99.82", "2026-12-15") }

        bodyOf(redeem("40", "99.82", "2026-12-15"))
        assertRejected("Rate of period 2 is missing") { redeem("60", "99.82", "2026-12-15") }
    }

    @Test
    fun `should require rate of period paid on the day the bond was recorded`() {
        setTime("2026-12-14T12:00:00Z")
        buy("ROR", 100, "4.00", "2026-10-14", margin = "0", fee = "0.50")
        setTime(TODAY)

        assertRejected("Rate of period 2 is missing") { redeem("100", "99.82", "2026-12-15") }
    }

    @ParameterizedTest
    @ValueSource(strings = ["40", "100"])
    fun `should reject redemption to deleted account`(quantity: String) {
        buyMonthlyBond()
        testDataBuilder.accountDeleted(1)

        assertRejected("Account does not exist") { redeem(quantity, "99.62") }
    }

    // Every request breaks two rules. The one checked first decides.
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "1  | 40  | 0      | 2026-12-27 | Redemption price must be positive, with up to 2 decimal places",
            "99 | 40  | 99.62  | 2026-12-27 | Redemption date cannot be in the future",
            "99 | 0   | 99.62  | 2026-12-26 | $NO_ACTIVE_BOND",
            "1  | 101 | 99.62  | 2026-12-25 | Quantity must be a whole number between 1 and 100",
            "1  | 40  | 500.00 | 2026-12-25 | Redemption date cannot be before the bond was recorded"
        ]
    )
    fun `should report the first broken rule`(id: Long, quantity: String, price: String, date: String, message: String) {
        buyMonthlyBond()

        assertRejected(message) { redeem(id, redemptionJson(quantity, price, date)) }
    }

    @Test
    fun `should report maturity before price`() {
        buyQuarterlyBondAndMoveAfterMaturity()

        assertRejected("Bond has already matured") { redeem("5", "500.00", "2027-02-01") }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "income cannot be saved, income, value < 0",
        "redemption cannot be saved, bond_redemption, quantity > 1000",
        "bond cannot be closed, bond, closed_date is null"
    )
    fun `should change nothing when saving fails`(description: String, table: String, condition: String) {
        buyYearlyBondOnPurchaseDay()
        val before = storedData()

        jdbcTemplate.execute("alter table $table add constraint test_forced_failure check ($condition)")
        try {
            redeem("3", "105.00").statusCode.is2xxSuccessful shouldBe false

            storedData() shouldBe before
        } finally {
            jdbcTemplate.execute("alter table $table drop constraint test_forced_failure")
        }

        // The same redemption works without the constraint, so nothing else caused the failure.
        bodyOf(redeem("3", "105.00"))
        balance() shouldBeEqualComparingTo BigDecimal("50015.00")
        findClosed() shouldHaveSize 1
    }

    /** 100 ROR bought on 2026-10-15 and recorded today. */
    private fun buyMonthlyBond() = buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50")

    /** 10 OTS that mature on 2027-02-01. */
    private fun buyQuarterlyBondAndMoveAfterMaturity() {
        buy("OTS", 10, "2.00", "2026-11-01")
        setTime("2027-02-10T12:00:00Z")
    }

    private fun redeem(quantity: String, price: String, date: String? = null): TestHttpResponse<String> =
        redeem(1, redemptionJson(quantity, price, date))

    private fun assertRejected(message: String, request: () -> TestHttpResponse<String>) {
        val before = storedData()

        assertError(request(), message)

        storedData() shouldBe before
    }

    companion object {
        private const val NO_ACTIVE_BOND = "Bond does not exist or is already redeemed"
    }
}
