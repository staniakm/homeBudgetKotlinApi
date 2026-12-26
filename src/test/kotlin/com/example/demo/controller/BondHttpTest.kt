package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.TestHttpResponse
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal

/** Shared requests and checks of the bond tests that read raw JSON. Today is 2026-12-26. */
abstract class BondHttpTest : IntegrationTest() {

    @Autowired
    protected lateinit var jdbcTemplate: JdbcTemplate

    protected val objectMapper = ObjectMapper()

    @BeforeEach
    fun setUpAccount() {
        setTime(TODAY)
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("50000.00"))
    }

    /** Buys a bond and returns the response body. Give the margin and the fee only when the type needs them. */
    protected fun buy(
        type: String, quantity: Int, rate: String, purchaseDate: String,
        margin: String? = null, fee: String? = null, price: String = "100.00"
    ): String {
        val response = send(
            HttpMethod.POST, BONDS_URL,
            """{"accountId":1,"type":"$type","quantity":$quantity,"firstPeriodRate":$rate,"margin":$margin,
                "earlyRedemptionFee":$fee,"purchasePrice":$price,"purchaseDate":"$purchaseDate"}"""
        )
        return bodyOf(response)
    }

    protected fun putRates(id: Long, json: String): TestHttpResponse<String> =
        send(HttpMethod.PUT, "$BONDS_URL/$id/rates", json)

    protected fun putRates(id: Long, vararg rates: Pair<Int, String>): TestHttpResponse<String> =
        putRates(id, ratesJson(*rates))

    protected fun ratesJson(vararg rates: Pair<Int, String>): String =
        rates.joinToString(prefix = """{"rates":[""", postfix = "]}") { (number, rate) ->
            """{"number":$number,"annualRate":$rate}"""
        }

    /** 100 ROR bought and recorded on 2026-10-12. Period 2 ends on Saturday 2026-12-12 and is paid on 2026-12-14. */
    protected fun buyMonthlyBondOnPurchaseDay(): String {
        setTime("2026-10-12T12:00:00Z")
        return buy("ROR", 100, "4.00", "2026-10-12", margin = "0", fee = "0.50").also { setTime(TODAY) }
    }

    /** 3 TOS bought and recorded on 2025-06-10. One unit is worth 106.90 today. */
    protected fun buyYearlyBondOnPurchaseDay(): String {
        setTime("2025-06-10T12:00:00Z")
        return buy("TOS", 3, "4.40", "2025-06-10", fee = "1.00").also { setTime(TODAY) }
    }

    protected fun redeem(id: Long, json: String): TestHttpResponse<String> =
        send(HttpMethod.POST, "$BONDS_URL/$id/redeem", json)

    /** Values are raw JSON numbers. Without the date the field is not sent. */
    protected fun redemptionJson(quantity: String, price: String, date: String? = null): String {
        val dateField = if (date == null) "" else ""","redemptionDate":"$date""""
        return """{"quantity":$quantity,"price":$price$dateField}"""
    }

    protected fun assertError(response: TestHttpResponse<String>, message: String) {
        withClue(response.body) {
            response.statusCode shouldBe HttpStatus.BAD_REQUEST
            objectMapper.readTree(response.body!!)["message"].asText() shouldBe message
        }
    }

    protected fun bodyOf(response: TestHttpResponse<String>): String {
        withClue(response.body) { response.statusCode shouldBe HttpStatus.OK }
        return response.body!!
    }

    protected fun bondsBody(): String = bodyOf(restTemplate.getForEntity(BONDS_URL, String::class.java))

    protected fun findBonds(): List<JsonNode> = objectMapper.readTree(bondsBody()).toList()

    protected fun findClosed(): List<JsonNode> =
        objectMapper.readTree(bodyOf(restTemplate.getForEntity("$BONDS_URL/closed", String::class.java))).toList()

    protected fun balance(): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = 1", BigDecimal::class.java)!!

    /** Date, value and description of every income of the account. */
    protected fun incomes(): List<String> = jdbcTemplate.queryForList(
        "select concat_ws(' ', date, value, description) from income where account = 1 order by id", String::class.java
    ).map { it.toString() }

    /** Stored quantity and closing date of every bond. */
    protected fun storedBonds(): List<String> = jdbcTemplate.queryForList(
        "select concat_ws(' ', quantity, coalesce(closed_date::text, 'open')) from bond order by id", String::class.java
    ).map { it.toString() }

    /** Bond, date, quantity, price, payout, gross interest and tax of every redemption. */
    protected fun storedRedemptions(): List<String> = jdbcTemplate.queryForList(
        """select concat_ws(' ', bond_id, redemption_date, quantity, coalesce(price::text, '-'), payout,
            coalesce(gross_interest::text, '-'), coalesce(tax::text, '-')) from bond_redemption order by id""",
        String::class.java
    ).map { it.toString() }

    /** Rows of every table that a bond operation could change. */
    protected fun storedData(): Map<String, List<Map<String, Any?>>> =
        listOf("bond", "bond_period", "bond_redemption", "account", "income").associateWith { table ->
            jdbcTemplate.queryForList("select * from $table order by id")
        }

    // Every expected field must be present, also when it is null. Later steps may add fields, so others are allowed.
    protected fun assertJson(actual: JsonNode, expected: JsonNode, path: String = "bond") {
        withClue("$path in $actual") {
            actual.nodeType shouldBe expected.nodeType
            when {
                expected.isObject -> expected.fieldNames().forEach { field ->
                    withClue("$path.$field is present") { actual.has(field) shouldBe true }
                    assertJson(actual[field], expected[field], "$path.$field")
                }
                expected.isArray -> {
                    actual.size() shouldBe expected.size()
                    expected.forEachIndexed { index, item -> assertJson(actual[index], item, "$path[$index]") }
                }
                expected.isNumber -> actual.decimalValue() shouldBeEqualComparingTo expected.decimalValue()
                else -> actual.toString() shouldBe expected.toString()
            }
        }
    }

    private fun send(method: HttpMethod, url: String, json: String): TestHttpResponse<String> {
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        return restTemplate.exchange(url, method, HttpEntity(json, headers), String::class.java)
    }

    companion object {
        const val BONDS_URL = "/api/bonds"
        const val TODAY = "2026-12-26T12:00:00Z"
    }
}
