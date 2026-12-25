package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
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
import java.time.LocalDate

class DepositRenewalControllerTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-07-01T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("30000.00"))
        createDeposit("Lokata")
        createDeposit("Inna lokata")
    }

    @Test
    fun `should switch renewal on and off only for selected deposit`() {
        val before = findDeposits()

        listOf(true, false).forEach { renewal ->
            val response = restTemplate.exchange(
                "/api/deposits/1", HttpMethod.PUT, jsonBody("""{"autoRenew": $renewal}"""), DepositDetails::class.java
            )

            response.statusCode shouldBe HttpStatus.OK
            // Comparing whole objects shows that nothing else changed, including the calculated profit.
            findDeposits() shouldBe listOf(before[0].copy(autoRenew = renewal), before[1])
            with(response.body!!) {
                id shouldBe 1L
                name shouldBe "Lokata"
                autoRenew shouldBe renewal
                ifClosedToday shouldBe before[0].ifClosedToday
                atMaturity shouldBe before[0].atMaturity
            }
        }
        balance() shouldBeEqualComparingTo BigDecimal("10000.00")
    }

    @Test
    fun `should accept the same renewal setting again`() {
        repeat(2) { updateForStatus(1, """{"autoRenew": true}""") shouldBe HttpStatus.OK }

        findDeposits().first { it.id == 1L }.autoRenew shouldBe true
    }

    @ParameterizedTest
    @ValueSource(strings = ["{}", """{"autoRenew": null}""", "{invalid-json}"])
    fun `should reject request without renewal setting`(body: String) {
        assertUpdateRejected(1, body)
    }

    @Test
    fun `should reject change of unknown deposit`() {
        assertUpdateRejected(99, """{"autoRenew": true}""")
    }

    @Test
    fun `should reject change of closed deposit`() {
        restTemplate.exchange("/api/deposits/1/close", HttpMethod.POST, null, String::class.java)
            .statusCode shouldBe HttpStatus.OK

        assertUpdateRejected(1, """{"autoRenew": true}""")
    }

    private fun createDeposit(name: String) {
        val request = CreateDepositRequest(
            name = name,
            accountId = 1,
            amount = BigDecimal("10000.00"),
            annualRate = BigDecimal("5"),
            startDate = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2027, 1, 1),
            earlyCloseInterestPercent = BigDecimal("50")
        )
        restTemplate.postForEntity("/api/deposits", request, String::class.java).statusCode shouldBe HttpStatus.OK
    }

    private fun assertUpdateRejected(id: Long, body: String) {
        val storedBefore = storedDeposits()
        val balanceBefore = balance()

        updateForStatus(id, body) shouldBe HttpStatus.BAD_REQUEST

        storedDeposits() shouldBe storedBefore
        balance() shouldBe balanceBefore
    }

    private fun updateForStatus(id: Long, body: String) =
        restTemplate.exchange("/api/deposits/$id", HttpMethod.PUT, jsonBody(body), String::class.java).statusCode

    private fun jsonBody(body: String): HttpEntity<String> =
        HttpEntity(body, HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON })

    private fun findDeposits(): List<DepositDetails> {
        val response = restTemplate.getForEntity("/api/deposits", Array<DepositDetails>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    private fun balance(): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = 1", BigDecimal::class.java)!!

    private fun storedDeposits(): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("select * from deposit order by id")
}
