package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.TestHttpResponse
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.Duration

/** Unusual but correct JSON values. They are sent as raw text, because a serializer would change them. */
class DepositInputControllerTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-01-10T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("1000.00"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["0e-999999999", "0e999999999"])
    fun `should treat annual rate of zero with huge exponent as zero`(zero: String) {
        assertCreated(postDeposit(annualRate = zero, earlyCloseInterestPercent = "50"))

        stored("annual_rate") shouldBeEqualComparingTo BigDecimal.ZERO
        stored("early_close_interest_percent") shouldBeEqualComparingTo BigDecimal("50")
    }

    @ParameterizedTest
    @ValueSource(strings = ["0e-999999999", "0e999999999"])
    fun `should treat kept interest of zero with huge exponent as zero`(zero: String) {
        assertCreated(postDeposit(annualRate = "5.25", earlyCloseInterestPercent = zero))

        stored("annual_rate") shouldBeEqualComparingTo BigDecimal("5.25")
        stored("early_close_interest_percent") shouldBeEqualComparingTo BigDecimal.ZERO
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "0e-999999999", "0e999999999"])
    fun `should close deposit without interest when given interest is zero`(zero: String) {
        assertClosed("""{"grossInterest":$zero}""", grossInterest = "0.00", balance = "1000.00", incomes = 0)
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "0e-999999999", "0e999999999"])
    fun `should close deposit without tax when given tax is zero`(zero: String) {
        assertClosed("""{"grossInterest":10.00,"tax":$zero}""", grossInterest = "10.00", balance = "1010.00", incomes = 1)
    }

    // Three months after the start, so that interest calculated by the application would not be zero.
    private fun assertClosed(json: String, grossInterest: String, balance: String, incomes: Int) {
        assertCreated(postDeposit(annualRate = "5.25", earlyCloseInterestPercent = "50"))
        setTime("2026-04-10T00:00:00Z")

        val response = post("/api/deposits/1/close", json)

        withClue(response.body) { response.statusCode shouldBe HttpStatus.OK }
        jdbcTemplate.queryForObject("select closed_date::text from deposit", String::class.java) shouldBe "2026-04-10"
        stored("gross_interest") shouldBeEqualComparingTo BigDecimal(grossInterest)
        stored("tax") shouldBeEqualComparingTo BigDecimal.ZERO
        assertBalance(balance)
        jdbcTemplate.queryForObject("select count(*) from income", Int::class.javaObjectType) shouldBe incomes
    }

    private fun postDeposit(annualRate: String, earlyCloseInterestPercent: String): TestHttpResponse<String> {
        val json = """{"name":"Lokata","accountId":1,"amount":400.00,"annualRate":$annualRate,
            "endDate":"2026-07-10","earlyCloseInterestPercent":$earlyCloseInterestPercent}"""
        return post("/api/deposits", json)
    }

    private fun post(url: String, json: String): TestHttpResponse<String> {
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        return assertTimeoutPreemptively(Duration.ofSeconds(10)) {
            restTemplate.exchange(url, HttpMethod.POST, HttpEntity(json, headers), String::class.java)
        }
    }

    private fun assertCreated(response: TestHttpResponse<String>) {
        withClue(response.body) { response.statusCode shouldBe HttpStatus.OK }
        assertBalance("600.00")
    }

    private fun assertBalance(expected: String) {
        jdbcTemplate.queryForObject("select money from account where id = 1", BigDecimal::class.java)!!
            .shouldBeEqualComparingTo(BigDecimal(expected))
    }

    // Fails when there is not exactly one deposit.
    private fun stored(column: String): BigDecimal =
        jdbcTemplate.queryForObject("select $column from deposit", BigDecimal::class.java)!!
}
