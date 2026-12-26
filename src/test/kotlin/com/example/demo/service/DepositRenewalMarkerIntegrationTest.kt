package com.example.demo.service

import com.example.demo.IntegrationTest
import com.example.demo.entity.ClosedDeposit
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.LocalDate

class DepositRenewalMarkerIntegrationTest : IntegrationTest() {

    @Autowired
    private lateinit var depositSettlementService: DepositSettlementService

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-01-15T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("50000.00"))
    }

    @Test
    fun `should point renewed deposit to its successor`() {
        createDeposit(autoRenew = true)

        settleOn("2026-04-15")

        successors() shouldContainExactly listOf(1L to 2L)
        activeIds() shouldContainExactly listOf(2L)
        val json = closedJson().single()
        json["renewedDepositId"].isNumber shouldBe true
        json["renewedDepositId"].asLong() shouldBe 2L
    }

    @Test
    fun `should point each deposit in chain to its direct successor`() {
        createDeposit(autoRenew = true)

        settleOn("2026-08-01")

        successors() shouldContainExactly listOf(2L to 3L, 1L to 2L)
        activeIds() shouldContainExactly listOf(3L)
    }

    @Test
    fun `should keep successor after it is renewed again`() {
        createDeposit(autoRenew = true)
        settleOn("2026-04-15")

        settleOn("2026-07-15")

        successors() shouldContainExactly listOf(2L to 3L, 1L to 2L)
    }

    @Test
    fun `should keep successor after it is closed by hand`() {
        createDeposit(autoRenew = true)
        settleOn("2026-08-01")

        assertNoSuccessor(closeByHand(3))

        successors() shouldContainExactly listOf(3L to null, 2L to 3L, 1L to 2L)
        activeIds() shouldBe emptyList<Long>()
    }

    @Test
    fun `should have no successor when money is paid out on end date`() {
        createDeposit(autoRenew = false)

        settleOn("2026-04-15")

        successors() shouldContainExactly listOf(1L to null)
        assertNoSuccessor(closedJson().single())
    }

    @Test
    fun `should have no successor when deposit with renewal is closed by hand`() {
        createDeposit(autoRenew = true)

        assertNoSuccessor(closeByHand(1))

        successors() shouldContainExactly listOf(1L to null)
        assertNoSuccessor(closedJson().single())
    }

    @Test
    fun `should list every closed deposit once in unchanged order`() {
        createDeposit(autoRenew = true)
        createDeposit(autoRenew = false)
        createDeposit(autoRenew = false, endDate = "2026-04-10")
        createDeposit(autoRenew = true)

        settleOn("2026-08-01")

        // The newest closing date first, then the highest id. Deposits 5-6 continue 1, deposits 7-8 continue 4.
        successors() shouldContainExactly listOf(
            7L to 8L, 5L to 6L, 4L to 7L, 2L to null, 1L to 5L, 3L to null
        )
        activeIds() shouldContainExactly listOf(6L, 8L)
    }

    @Test
    fun `should not allow second renewal of the same deposit in database`() {
        createDeposit(autoRenew = true)
        createDeposit(autoRenew = false, endDate = "2026-12-31")
        settleOn("2026-04-15")
        successors() shouldContainExactly listOf(1L to 3L)

        shouldThrow<DuplicateKeyException> {
            jdbcTemplate.update("update deposit set renewed_from_id = 1 where id = 2")
        }

        successors() shouldContainExactly listOf(1L to 3L)
    }

    private fun createDeposit(autoRenew: Boolean, endDate: String = "2026-04-15") {
        val request = CreateDepositRequest(
            name = "Lokata",
            accountId = 1,
            amount = BigDecimal("10000.00"),
            annualRate = BigDecimal("5"),
            startDate = LocalDate.of(2026, 1, 15),
            endDate = LocalDate.parse(endDate),
            autoRenew = autoRenew
        )
        restTemplate.postForEntity("/api/deposits", request, String::class.java).statusCode shouldBe HttpStatus.OK
    }

    private fun settleOn(date: String) {
        setTime("${date}T00:00:00Z")
        depositSettlementService.settleDue()
    }

    private fun closeByHand(id: Long): JsonNode {
        val response = restTemplate.exchange("/api/deposits/$id/close", HttpMethod.POST, null, String::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return ObjectMapper().readTree(response.body!!)
    }

    private fun successors(): List<Pair<Long, Long?>> {
        val response = restTemplate.getForEntity("/api/deposits/closed", Array<ClosedDeposit>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.map { it.id to it.renewedDepositId }
    }

    private fun closedJson(): List<JsonNode> {
        val response = restTemplate.getForEntity("/api/deposits/closed", String::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return ObjectMapper().readTree(response.body!!).toList()
    }

    private fun activeIds(): List<Long> {
        val response = restTemplate.getForEntity("/api/deposits", Array<DepositDetails>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.map { it.id }
    }

    // The field must be present with null, not left out.
    private fun assertNoSuccessor(deposit: JsonNode) {
        deposit.has("renewedDepositId") shouldBe true
        deposit["renewedDepositId"].isNull shouldBe true
    }
}
