package com.example.demo.controller

import com.example.demo.TestHttpResponse
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import java.math.BigDecimal
import java.time.Duration

/** Unusual but correct JSON values. They are sent as raw text, because a serializer would change them. */
class BondInputControllerTest : BondHttpTest() {

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("fieldsAcceptingZero")
    fun `should treat zero with huge exponent as zero when buying bond`(field: String, zero: String) {
        val response = post(bondJson(field to zero))

        bodyOf(response)
        val bond = findBonds().single()
        val value = if (field == "firstPeriodRate") bond["periods"].first()["annualRate"] else bond[field]
        value.decimalValue() shouldBeEqualComparingTo BigDecimal.ZERO
        storedValue(field) shouldBeEqualComparingTo BigDecimal.ZERO
        // One bond at 100.00.
        balance() shouldBeEqualComparingTo BigDecimal("49900.00")
    }

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("rejectedNumbers")
    fun `should reject number with huge exponent when buying bond`(field: String, number: String, message: String) {
        assertRejected(message) { post(bondJson(field to number)) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["0e-999999999", "0e999999999"])
    fun `should treat zero with huge exponent as zero when setting rate`(zero: String) {
        bodyOf(post(bondJson()))

        bodyOf(assertTimeoutPreemptively(TIME_LIMIT) { putRates(1, 1 to zero) })

        findBonds().single()["periods"].first()["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal.ZERO
        storedValue("firstPeriodRate") shouldBeEqualComparingTo BigDecimal.ZERO
    }

    @ParameterizedTest
    @ValueSource(strings = ["0e-999999999", "0e999999999"])
    fun `should compare zero with huge exponent with margin when setting rate`(zero: String) {
        // Period 2 of a yearly bond bought on 2025-03-10 has already started.
        bodyOf(post(bondJson("purchaseDate" to "\"2025-03-10\"")))

        assertRejected("Rate of period 2 cannot be lower than the margin") { putRates(1, 2 to zero) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["1e999999999", "-1e999999999", "1e-999999999"])
    fun `should reject number with huge exponent when setting rate`(number: String) {
        bodyOf(post(bondJson()))

        assertRejected("Annual rate must be between 0 and 100, with up to 4 decimal places") {
            putRates(1, 1 to number)
        }
    }

    // As a position in the list of types, 0 would be OTS, 3 would be TOS and 8 would be past the last one.
    @ParameterizedTest
    @ValueSource(strings = ["0", "3", "8", "\"3\""])
    fun `should reject number given as bond type`(type: String) {
        assertRejected("Malformed request body") { post(fixedRateBondJson(type)) }
    }

    @Test
    fun `should accept name given as bond type`() {
        bodyOf(post(fixedRateBondJson("\"TOS\"")))

        findBonds().single()["type"].asText() shouldBe "TOS"
    }

    // One yearly bond with a margin. Values are raw JSON.
    private fun bondJson(vararg overrides: Pair<String, String>): String = (
        mapOf(
            "accountId" to "1",
            "type" to "\"COI\"",
            "quantity" to "1",
            "firstPeriodRate" to "4.75",
            "margin" to "1.50",
            "earlyRedemptionFee" to "2.00",
            "purchasePrice" to "100.00"
        ) + overrides
        ).entries.joinToString(prefix = "{", postfix = "}") { (name, value) -> "\"$name\":$value" }

    private fun fixedRateBondJson(type: String): String =
        """{"accountId":1,"type":$type,"quantity":1,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00}"""

    private fun post(json: String): TestHttpResponse<String> {
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        return assertTimeoutPreemptively(TIME_LIMIT) {
            restTemplate.exchange(BONDS_URL, HttpMethod.POST, HttpEntity(json, headers), String::class.java)
        }
    }

    private fun assertRejected(message: String, request: () -> TestHttpResponse<String>) {
        val before = storedData()

        val response = assertTimeoutPreemptively(TIME_LIMIT) { request() }

        withClue(response.body) {
            response.statusCode shouldBe HttpStatus.BAD_REQUEST
            objectMapper.readTree(response.body!!)["message"].asText() shouldBe message
        }
        storedData() shouldBe before
    }

    private fun storedValue(field: String): BigDecimal {
        val query = when (field) {
            "firstPeriodRate" -> "select annual_rate from bond_period where number = 1"
            "margin" -> "select margin from bond"
            else -> "select early_redemption_fee from bond"
        }
        return jdbcTemplate.queryForObject(query, BigDecimal::class.java)!!
    }

    private fun balance(): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = 1", BigDecimal::class.java)!!

    companion object {
        private val TIME_LIMIT: Duration = Duration.ofSeconds(10)
        private val ZEROS = listOf("0e-999999999", "0e999999999")
        private val HUGE_AND_TINY = listOf("1e999999999", "-1e999999999", "1e-999999999")

        private const val QUANTITY = "Quantity must be a whole number between 1 and 1000000"
        private const val PRICE = "Purchase price must be greater than 0 and at most 100, with up to 2 decimal places"

        private val MESSAGES = mapOf(
            "quantity" to QUANTITY,
            "firstPeriodRate" to "First period rate must be between 0 and 100, with up to 4 decimal places",
            "margin" to "Margin must be between 0 and 100, with up to 4 decimal places",
            "earlyRedemptionFee" to "Early redemption fee must be between 0 and 100, with up to 2 decimal places",
            "purchasePrice" to PRICE
        )

        @JvmStatic
        fun fieldsAcceptingZero(): List<Arguments> =
            listOf("firstPeriodRate", "margin", "earlyRedemptionFee").flatMap { field ->
                ZEROS.map { zero -> Arguments.of(field, zero) }
            }

        @JvmStatic
        fun rejectedNumbers(): List<Arguments> =
            ZEROS.flatMap { listOf(Arguments.of("quantity", it, QUANTITY), Arguments.of("purchasePrice", it, PRICE)) } +
                MESSAGES.flatMap { (field, message) -> HUGE_AND_TINY.map { Arguments.of(field, it, message) } }
    }
}
