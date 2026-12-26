package com.example.demo.controller

import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpStatus
import java.math.BigDecimal

class BondRatesControllerTest : BondHttpTest() {

    @Test
    fun `should set rate of one period`() {
        buyMonthlyBond()

        val body = bodyOf(putRates(1, 3 to "3.75"))

        objectMapper.readTree(body)["id"].asLong() shouldBe 1L
        objectMapper.readTree(body).toString() shouldBe findBonds().single().toString()
        assertRates(1, 1 to "4.00", 3 to "3.75")
    }

    @Test
    fun `should set rates of several periods given in any order`() {
        buyMonthlyBond()

        bodyOf(putRates(1, 3 to "3.75", 2 to "3.90"))

        assertRates(1, 1 to "4.00", 2 to "3.90", 3 to "3.75")
    }

    @Test
    fun `should correct rate that was already set`() {
        buyMonthlyBond()
        bodyOf(putRates(1, 2 to "3.90", 3 to "3.75"))

        bodyOf(putRates(1, 2 to "3.80"))

        assertRates(1, 1 to "4.00", 2 to "3.80", 3 to "3.75")
    }

    @Test
    fun `should correct rate of first period`() {
        buyMonthlyBond()

        bodyOf(putRates(1, 1 to "4.25"))

        assertRates(1, 1 to "4.25")
    }

    @Test
    fun `should accept the same rates again`() {
        buyMonthlyBond()

        repeat(2) { bodyOf(putRates(1, 2 to "3.90")) }

        assertRates(1, 1 to "4.00", 2 to "3.90")
    }

    @Test
    fun `should change only rates of given bond`() {
        repeat(3) { buyMonthlyBond() }
        val before = storedData()

        bodyOf(putRates(2, 2 to "3.90"))

        assertRates(1, 1 to "4.00")
        assertRates(2, 1 to "4.00", 2 to "3.90")
        assertRates(3, 1 to "4.00")
        // Neither the bonds nor the account and its incomes change.
        storedData() - "bond_period" shouldBe before - "bond_period"
    }

    @ParameterizedTest
    @CsvSource("1, 0", "1, 1.49", "2, 1.50", "2, 100", "2, 4.1234")
    fun `should accept boundary rate`(number: Int, rate: String) {
        // The margin is 1.50 and limits every period except the first one.
        buyYearlyBond()

        bodyOf(putRates(1, number to rate))

        val period = findBonds().single()["periods"][number - 1]
        period["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal(rate)
    }

    @Test
    fun `should accept rate 0 when margin is 0`() {
        buyMonthlyBond()

        bodyOf(putRates(1, 2 to "0"))

        assertRates(1, 1 to "4.00", 2 to "0")
    }

    @Test
    fun `should accept rate of period that starts on last day of next month`() {
        // Period 11 starts on 2027-01-31 and period 12 on 2027-02-28.
        buy("ROR", 1, "4.00", "2026-03-31", margin = "0", fee = "0.50")

        bodyOf(putRates(1, 11 to "3.75"))

        assertRates(1, 1 to "4.00", 11 to "3.75")
        assertRejected(1, ratesJson(12 to "3.75"), "Rate of period 12 is not known yet")
    }

    @Test
    fun `should set and correct rate after maturity when bond is not redeemed`() {
        buyMonthlyBond()
        // The bond matured on 2027-10-15.
        setTime("2027-10-20T12:00:00Z")

        bodyOf(putRates(1, 12 to "3.75"))
        assertRates(1, 1 to "4.00", 12 to "3.75")

        bodyOf(putRates(1, 12 to "3.80"))
        assertRates(1, 1 to "4.00", 12 to "3.80")
    }

    @Test
    fun `should reject rate of period that starts on first day after next month`() {
        // Period 5 starts on 2027-02-01.
        buy("ROR", 1, "4.00", "2026-10-01", margin = "0", fee = "0.50")

        assertRejected(1, ratesJson(5 to "3.75"), "Rate of period 5 is not known yet")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{invalid-json}",
            "{}",
            """{"rates":null}""",
            """{"rates":[null]}""",
            """{"rates":[{"number":2,"annualRate":4.10},null]}""",
            """{"rates":[{"annualRate":4.10}]}""",
            """{"rates":[{"number":null,"annualRate":4.10}]}""",
            """{"rates":[{"number":2}]}""",
            """{"rates":[{"number":2,"annualRate":null}]}""",
            """{"rates":[{"number":2,"annualRate":"abc"}]}""",
            """{"rates":[{"number":2,"annualRate":4.10},{"number":1}]}"""
        ]
    )
    fun `should reject malformed request`(json: String) {
        buyYearlyBond()

        assertRejected(1, json, "Malformed request body")
    }

    // Every case uses the yearly bond bought on 2025-03-10 with margin 1.50, so period 3 starts on 2027-03-10.
    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedRates")
    fun `should reject invalid rates and keep all stored ones`(
        description: String, rates: List<Pair<Int, String>>, message: String
    ) {
        buyYearlyBond()
        bodyOf(putRates(1, 2 to "4.10"))

        assertRejected(1, ratesJson(*rates.toTypedArray()), message)
    }

    @ParameterizedTest
    @CsvSource("OTS, 1", "TOS, 1", "TOS, 2")
    fun `should reject rates of fixed rate bond`(type: String, number: Int) {
        buy(type, 1, "4.40", "2026-12-10", fee = if (type == "OTS") null else "1.00")

        assertRejected(1, ratesJson(number to "4.10"), "Rates cannot be changed for $type")
    }

    @Test
    fun `should reject rates of unknown bond`() {
        buyYearlyBond()

        assertRejected(99, ratesJson(2 to "4.10"), NO_ACTIVE_BOND)
    }

    @Test
    fun `should reject rates of redeemed bond`() {
        buyYearlyBond()
        jdbcTemplate.update(
            """insert into bond_redemption (bond_id, redemption_date, quantity, price, payout)
                values (1, '2026-12-20', 10, 101.00, 1010.00)"""
        ) shouldBe 1
        jdbcTemplate.update("update bond set closed_date = '2026-12-20' where id = 1") shouldBe 1

        assertRejected(1, ratesJson(2 to "4.10"), NO_ACTIVE_BOND)
    }

    @Test
    fun `should reject change of settled period and allow change of next one`() {
        buyMonthlyBond()
        settleFirstPeriod()

        assertRejected(1, ratesJson(1 to "4.25"), "Period 1 is already settled")
        assertRejected(1, ratesJson(2 to "3.90", 1 to "4.25"), "Period 1 is already settled")

        bodyOf(putRates(1, 2 to "3.90"))
        assertRates(1, 1 to "4.00", 2 to "3.90")
    }

    private fun buyMonthlyBond() = buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50")

    private fun buyYearlyBond() = buy("COI", 10, "6.00", "2025-03-10", margin = "1.50", fee = "2.00")

    private fun settleFirstPeriod() {
        jdbcTemplate.update(
            """update bond_period set settled_date = '2026-11-15', gross_interest = 33.00, tax = 6.27
                where bond_id = 1 and number = 1"""
        ) shouldBe 1
    }

    // Periods that are not given must have no rate.
    private fun assertRates(bondId: Long, vararg expected: Pair<Int, String>) {
        val rates = expected.toMap()
        findBonds().single { it["id"].asLong() == bondId }["periods"].forEach { period ->
            withClue("bond $bondId, $period") {
                val rate = rates[period["number"].asInt()]
                if (rate == null) {
                    period["annualRate"].isNull shouldBe true
                } else {
                    period["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal(rate)
                }
            }
        }
    }

    private fun assertRejected(id: Long, json: String, message: String) {
        val before = storedData()

        val response = putRates(id, json)

        withClue(response.body) {
            response.statusCode shouldBe HttpStatus.BAD_REQUEST
            objectMapper.readTree(response.body!!)["message"].asText() shouldBe message
        }
        storedData() shouldBe before
    }

    companion object {
        private const val NO_ACTIVE_BOND = "Bond does not exist or is already redeemed"
        private const val RATE = "Annual rate must be between 0 and 100, with up to 4 decimal places"

        private fun rejected(description: String, message: String, vararg rates: Pair<Int, String>): Arguments =
            Arguments.of(description, rates.toList(), message)

        @JvmStatic
        fun rejectedRates(): List<Arguments> = listOf(
            rejected("empty list", "At least one rate is required"),
            rejected("repeated period", "Each period can be given only once", 2 to "4.20", 2 to "4.30"),
            rejected("repeated period with the same rate", "Each period can be given only once", 2 to "4.20", 2 to "4.20"),
            rejected("negative rate", RATE, 1 to "-0.0001"),
            rejected("rate above 100", RATE, 2 to "100.0001"),
            rejected("rate with 5 decimal places", RATE, 2 to "4.12345"),
            rejected("valid rate and rate above 100", RATE, 2 to "4.20", 1 to "100.01"),
            rejected("period 0", "Period 0 does not exist", 0 to "4.20"),
            rejected("period after the last one", "Period 5 does not exist", 5 to "4.20"),
            rejected("valid rate and unknown period", "Period 5 does not exist", 2 to "4.20", 5 to "4.20"),
            rejected("rate not known yet", "Rate of period 3 is not known yet", 3 to "4.20"),
            rejected("valid rate and rate not known yet", "Rate of period 3 is not known yet", 2 to "4.20", 3 to "4.20"),
            rejected("rate below margin", "Rate of period 2 cannot be lower than the margin", 2 to "1.4999"),
            rejected(
                "valid rate and rate below margin", "Rate of period 2 cannot be lower than the margin",
                1 to "6.10", 2 to "1.49"
            )
        )
    }
}
