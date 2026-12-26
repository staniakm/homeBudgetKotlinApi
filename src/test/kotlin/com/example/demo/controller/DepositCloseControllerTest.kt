package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.TestHttpResponse
import com.example.demo.entity.AccountIncome
import com.example.demo.entity.AccountOperation
import com.example.demo.entity.ClosedDeposit
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import com.fasterxml.jackson.databind.ObjectMapper
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.sql.DriverManager
import java.time.LocalDate
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DepositCloseControllerTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-07-01T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("10200.00"))
        testDataBuilder.account(2, BigDecimal("50.00"))
    }

    @Test
    fun `should close deposit without request body and book money with interest`() {
        createDeposit()
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("200.00")

        val response = closeDeposit(1, null)

        response.statusCode shouldBe HttpStatus.OK
        assertClosedDeposit(response.body!!, "123.98", "23.56", "100.42", "10100.42")
        assertClosedDeposit(findClosed().single(), "123.98", "23.56", "100.42", "10100.42")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10300.42")
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("50.00")
        assertSingleIncome("100.42")
    }

    @Test
    fun `should book only interest as account operation`() {
        createDeposit()

        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK

        val operations = restTemplate.getForEntity("/api/account/1/operations", Array<AccountOperation>::class.java).body!!
        operations.map { it.type } shouldContainExactly listOf("INCOME")
        operations.single().value shouldBeEqualComparingTo BigDecimal("100.42")
    }

    @Test
    fun `should close deposit without income when no interest is kept`() {
        createDeposit(earlyCloseInterestPercent = "0")

        val response = closeDeposit(1, "{}")

        response.statusCode shouldBe HttpStatus.OK
        assertClosedDeposit(response.body!!, "0.00", "0.00", "0.00", "10000.00")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")
        incomes().shouldBeEmpty()
    }

    @Test
    fun `should calculate tax for given interest`() {
        createDeposit()

        val response = closeDeposit(1, """{"grossInterest": 120}""")

        response.statusCode shouldBe HttpStatus.OK
        assertClosedDeposit(response.body!!, "120.00", "22.80", "97.20", "10097.20")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10297.20")
        assertSingleIncome("97.20")
    }

    @Test
    fun `should use given interest and tax`() {
        createDeposit()

        val response = closeDeposit(1, """{"grossInterest": 120.00, "tax": 22.81}""")

        response.statusCode shouldBe HttpStatus.OK
        assertClosedDeposit(response.body!!, "120.00", "22.81", "97.19", "10097.19")
        assertClosedDeposit(findClosed().single(), "120.00", "22.81", "97.19", "10097.19")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10297.19")
        assertSingleIncome("97.19")
    }

    @Test
    fun `should pay full interest on end date`() {
        createDeposit(earlyCloseInterestPercent = "0")
        setTime("2027-01-01T00:00:00Z")
        val endDate = LocalDate.of(2027, 1, 1)

        val response = closeDeposit(1, null)

        response.statusCode shouldBe HttpStatus.OK
        assertClosedDeposit(response.body!!, "500.00", "95.00", "405.00", "10405.00", closedDate = endDate)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10605.00")
        assertSingleIncome("405.00", bookedOn = endDate)
    }

    @Test
    fun `should not book income when tax takes all interest`() {
        createDeposit()

        val response = closeDeposit(1, """{"grossInterest": 0.01}""")

        response.statusCode shouldBe HttpStatus.OK
        assertClosedDeposit(response.body!!, "0.01", "0.01", "0.00", "10000.00")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")
        incomes().shouldBeEmpty()
    }

    @Test
    fun `should return money also for deposit that was not deducted from account`() {
        createDeposit(deductFromAccount = false)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")

        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK

        balanceOf(1) shouldBeEqualComparingTo BigDecimal("20300.42")
    }

    @Test
    fun `should cut income description to 100 characters`() {
        createDeposit(name = "a".repeat(100))

        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK

        incomes().single().description shouldBe "Odsetki: " + "a".repeat(91)
        findClosed().single().name shouldBe "a".repeat(100)
    }

    @Test
    fun `should move only closed deposit from active list to closed list`() {
        createDeposit(name = "first", amount = "100.00")
        createDeposit(name = "second", amount = "100.00")
        findClosed().shouldBeEmpty()

        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK

        findActive().map { it.name } shouldContainExactly listOf("second")
        findClosed().map { it.name } shouldContainExactly listOf("first")
    }

    @Test
    fun `should list closed deposits from the newest closing date and then by highest id`() {
        repeat(4) { createDeposit(name = "deposit ${it + 1}", amount = "100.00") }

        closeDeposit(3, null).statusCode shouldBe HttpStatus.OK
        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK
        setTime("2026-07-02T00:00:00Z")
        closeDeposit(2, null).statusCode shouldBe HttpStatus.OK

        findClosed().map { it.id } shouldContainExactly listOf(2L, 3L, 1L)
        findActive().map { it.id } shouldContainExactly listOf(4L)
    }

    @Test
    fun `should reject closing the same deposit again`() {
        createDeposit()
        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK
        val storedAfterFirstClose = storedDeposits()

        setTime("2026-07-02T00:00:00Z")
        closeForStatus(1, null) shouldBe HttpStatus.BAD_REQUEST
        closeForStatus(1, """{"grossInterest": 120.00}""") shouldBe HttpStatus.BAD_REQUEST

        storedDeposits() shouldBe storedAfterFirstClose
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10300.42")
        incomes() shouldHaveSize 1
    }

    @Test
    fun `should book money once when deposit is closed twice at the same time`() {
        createDeposit()
        val executor = Executors.newFixedThreadPool(2)

        try {
            // The locked row holds both requests at the point of writing, so they really overlap.
            val requests = DriverManager.getConnection(
                postgreSQLContainer.jdbcUrl, postgreSQLContainer.username, postgreSQLContainer.password
            ).use { connection ->
                connection.autoCommit = false
                connection.createStatement().use { it.execute("select id from deposit where id = 1 for update") }
                val started = List(2) { executor.submit(Callable { closeForStatus(1, null).value() }) }
                waitForBlockedRequests(2)
                connection.rollback()
                started
            }

            requests.map { it.get(30, TimeUnit.SECONDS) } shouldContainExactlyInAnyOrder listOf(200, 400)
        } finally {
            executor.shutdownNow()
        }

        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10300.42")
        assertSingleIncome("100.42")
        findClosed() shouldHaveSize 1
    }

    @Test
    fun `should keep deposit active when its account is deleted`() {
        createDeposit()
        testDataBuilder.accountDeleted(1)

        assertCloseRejected(null)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"grossInterest": -0.01}""",
            """{"grossInterest": 10.001}""",
            """{"grossInterest": 10000000000000.00}""",
            """{"grossInterest": 10.00, "tax": -0.01}""",
            """{"grossInterest": 10.00, "tax": 10.01}""",
            """{"grossInterest": 10.00, "tax": 1.001}""",
            """{"tax": 1.00}""",
            """{"grossInterest": "abc"}""",
            "{invalid-json}"
        ]
    )
    fun `should reject invalid close request`(body: String) {
        createDeposit()

        assertCloseRejected(body)
    }

    @Test
    fun `should reject closing unknown deposit`() {
        createDeposit()

        assertCloseRejected(null, id = 99)
    }

    @Test
    fun `should not allow partly closed deposit in database`() {
        createDeposit()

        listOf(
            "closed_date = '2026-07-01'",
            "gross_interest = 1.00, tax = 0.19",
            "closed_date = '2026-07-01', gross_interest = 1.00",
            "closed_date = '2026-07-01', gross_interest = 1.00, tax = 1.01"
        ).forEach { values ->
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update("update deposit set $values where id = 1")
            }
        }
    }

    @Test
    fun `should use agreed field names in json`() {
        createDeposit()
        closeDeposit(1, null).statusCode shouldBe HttpStatus.OK

        val response = restTemplate.getForEntity("/api/deposits/closed", String::class.java)

        response.statusCode shouldBe HttpStatus.OK
        val deposit = ObjectMapper().readTree(response.body!!).single()
        deposit.fieldNames().asSequence().toList() shouldContainExactlyInAnyOrder listOf(
            "id", "name", "accountId", "amount", "annualRate", "startDate", "endDate",
            "closedDate", "grossInterest", "tax", "netInterest", "payout", "renewedDepositId"
        )
    }

    private fun createDeposit(
        name: String = "Lokata",
        amount: String = "10000.00",
        earlyCloseInterestPercent: String = "50",
        deductFromAccount: Boolean = true
    ) {
        val request = CreateDepositRequest(
            name = name,
            accountId = 1,
            amount = BigDecimal(amount),
            annualRate = BigDecimal("5"),
            startDate = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2027, 1, 1),
            earlyCloseInterestPercent = BigDecimal(earlyCloseInterestPercent),
            deductFromAccount = deductFromAccount
        )
        restTemplate.postForEntity("/api/deposits", request, String::class.java).statusCode shouldBe HttpStatus.OK
    }

    private fun closeDeposit(id: Long, body: String?): TestHttpResponse<ClosedDeposit> =
        restTemplate.exchange("/api/deposits/$id/close", HttpMethod.POST, jsonBody(body), ClosedDeposit::class.java)

    private fun closeForStatus(id: Long, body: String?) =
        restTemplate.exchange("/api/deposits/$id/close", HttpMethod.POST, jsonBody(body), String::class.java).statusCode

    private fun jsonBody(body: String?): HttpEntity<String>? = body?.let {
        HttpEntity(it, HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON })
    }

    private fun findActive(): List<DepositDetails> {
        val response = restTemplate.getForEntity("/api/deposits", Array<DepositDetails>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    private fun findClosed(): List<ClosedDeposit> {
        val response = restTemplate.getForEntity("/api/deposits/closed", Array<ClosedDeposit>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    private fun incomes(): List<AccountIncome> {
        val response = restTemplate.getForEntity("/api/account/1/income?month=0", Array<AccountIncome>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    // Reads the table directly, because the API does not return deleted accounts.
    private fun balanceOf(accountId: Int): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = ?", BigDecimal::class.java, accountId)!!

    private fun storedDeposits(): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("select * from deposit order by id")

    private fun waitForBlockedRequests(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (blockedSessions() < expected && System.nanoTime() < deadline) Thread.sleep(20)
    }

    private fun blockedSessions(): Int = jdbcTemplate.queryForObject(
        "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
        Int::class.javaObjectType
    )!!

    private fun assertCloseRejected(body: String?, id: Long = 1) {
        val storedBefore = storedDeposits()

        closeForStatus(id, body) shouldBe HttpStatus.BAD_REQUEST

        storedDeposits() shouldBe storedBefore
        findActive() shouldHaveSize 1
        findClosed().shouldBeEmpty()
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("200.00")
        jdbcTemplate.queryForObject("select count(*) from income", Int::class.javaObjectType) shouldBe 0
    }

    private fun assertSingleIncome(value: String, bookedOn: LocalDate = LocalDate.of(2026, 7, 1)) {
        with(incomes().single()) {
            income shouldBeEqualComparingTo BigDecimal(value)
            date shouldBe bookedOn
            description shouldBe "Odsetki: Lokata"
        }
    }

    private fun assertClosedDeposit(
        deposit: ClosedDeposit,
        grossInterest: String,
        tax: String,
        netInterest: String,
        payout: String,
        closedDate: LocalDate = LocalDate.of(2026, 7, 1)
    ) {
        deposit.id shouldBe 1L
        deposit.name shouldBe "Lokata"
        deposit.accountId shouldBe 1
        deposit.amount shouldBeEqualComparingTo BigDecimal("10000.00")
        deposit.annualRate shouldBeEqualComparingTo BigDecimal("5")
        deposit.startDate shouldBe LocalDate.of(2026, 1, 1)
        deposit.endDate shouldBe LocalDate.of(2027, 1, 1)
        deposit.closedDate shouldBe closedDate
        deposit.grossInterest shouldBe BigDecimal(grossInterest)
        deposit.tax shouldBe BigDecimal(tax)
        deposit.netInterest shouldBe BigDecimal(netInterest)
        deposit.payout shouldBe BigDecimal(payout)
    }
}
