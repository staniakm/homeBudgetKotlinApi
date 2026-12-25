package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.TestHttpResponse
import com.example.demo.entity.Account
import com.example.demo.entity.AccountOperation
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.Deposit
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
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

class DepositControllerTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-01-10T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
    }

    @Test
    fun `should return empty list when no deposits exist`() {
        findDeposits().shouldBeEmpty()
    }

    @Test
    fun `should create deposit with default values and take money from account`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val response = postDeposit(
            CreateDepositRequest(
                name = "Lokata",
                accountId = 1,
                amount = BigDecimal("400.00"),
                annualRate = BigDecimal("5.25"),
                endDate = LocalDate.of(2026, 7, 10)
            )
        )

        response.statusCode shouldBe HttpStatus.OK
        val expected = Deposit(
            id = 1,
            name = "Lokata",
            accountId = 1,
            amount = BigDecimal("400.00"),
            annualRate = BigDecimal("5.25"),
            startDate = LocalDate.of(2026, 1, 10),
            endDate = LocalDate.of(2026, 7, 10),
            autoRenew = false,
            earlyCloseInterestPercent = BigDecimal.ZERO
        )
        assertDeposit(response.body!!, expected)
        val deposits = findDeposits()
        deposits shouldHaveSize 1
        assertDeposit(deposits.first(), expected)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("600.00")
    }

    @Test
    fun `should store all values given in request`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))
        testDataBuilder.account(2, BigDecimal("500.00"))

        val response = postDeposit(
            CreateDepositRequest(
                name = "Lokata z przedłużeniem",
                accountId = 2,
                amount = BigDecimal("123.45"),
                annualRate = BigDecimal("4.1234"),
                endDate = LocalDate.of(2026, 3, 1),
                startDate = LocalDate.of(2025, 12, 1),
                autoRenew = true,
                earlyCloseInterestPercent = BigDecimal("33.33"),
                deductFromAccount = true
            )
        )

        response.statusCode shouldBe HttpStatus.OK
        val expected = Deposit(
            id = 1,
            name = "Lokata z przedłużeniem",
            accountId = 2,
            amount = BigDecimal("123.45"),
            annualRate = BigDecimal("4.1234"),
            startDate = LocalDate.of(2025, 12, 1),
            endDate = LocalDate.of(2026, 3, 1),
            autoRenew = true,
            earlyCloseInterestPercent = BigDecimal("33.33")
        )
        assertDeposit(response.body!!, expected)
        assertDeposit(findDeposits().single(), expected)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("1000.00")
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("376.55")
    }

    @Test
    fun `should create deposit for whole account balance`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val response = postDeposit(validRequest("amount" to BigDecimal("1000.00")))

        response.statusCode shouldBe HttpStatus.OK
        findDeposits() shouldHaveSize 1
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("0.00")
    }

    @Test
    fun `should reject deposit when account has not enough money`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest("amount" to BigDecimal("1000.01")))
    }

    @Test
    fun `should reject second deposit when first one used the money`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))
        postDeposit(validRequest("amount" to BigDecimal("600.00"))).statusCode shouldBe HttpStatus.OK

        postForError(validRequest("amount" to BigDecimal("600.00"))) shouldBe HttpStatus.BAD_REQUEST

        findDeposits() shouldHaveSize 1
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("400.00")
    }

    @Test
    fun `should not change balance when deposit is not deducted from account`() {
        testDataBuilder.account(1, BigDecimal("100.00"))

        val response = postDeposit(
            validRequest(
                "amount" to BigDecimal("5000.00"),
                "deductFromAccount" to false,
                "startDate" to "2025-12-01"
            )
        )

        response.statusCode shouldBe HttpStatus.OK
        with(findDeposits().single()) {
            amount shouldBeEqualComparingTo BigDecimal("5000.00")
            startDate shouldBe LocalDate.of(2025, 12, 1)
        }
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("100.00")
    }

    @Test
    fun `should not create income or invoice for deposit`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postDeposit(validRequest()).statusCode shouldBe HttpStatus.OK

        val operations = restTemplate.getForEntity("/api/account/1/operations", Array<AccountOperation>::class.java)
        operations.statusCode shouldBe HttpStatus.OK
        operations.body!!.toList().shouldBeEmpty()
        countRows("income") shouldBe 0
        countRows("invoice") shouldBe 0
    }

    @Test
    fun `should list deposits ordered by end date and then by id`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))
        listOf(
            "late" to "2026-12-01",
            "same day first" to "2026-06-01",
            "early" to "2026-02-01",
            "same day second" to "2026-06-01"
        ).forEach { (name, endDate) ->
            postDeposit(validRequest("name" to name, "endDate" to endDate, "amount" to 10))
                .statusCode shouldBe HttpStatus.OK
        }

        val deposits = findDeposits()

        deposits.map { it.name } shouldContainExactly listOf("early", "same day first", "same day second", "late")
        deposits.map { it.id } shouldContainExactly listOf(3L, 2L, 4L, 1L)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("960.00")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptedBoundaryValues")
    fun `should accept boundary value`(description: String, overrides: Map<String, Any?>) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postDeposit(validRequest(*overrides.toList().toTypedArray())).statusCode shouldBe HttpStatus.OK

        findDeposits() shouldHaveSize 1
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedValues")
    fun `should reject invalid value`(description: String, overrides: Map<String, Any?>) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest(*overrides.toList().toTypedArray()))
    }

    @ParameterizedTest
    @ValueSource(strings = ["name", "accountId", "amount", "annualRate", "endDate"])
    fun `should reject request without required field`(field: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest() - field)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{invalid-json}",
            """{"name":"Lokata","accountId":1,"amount":"abc","annualRate":5.25,"endDate":"2026-07-10"}""",
            """{"name":"Lokata","accountId":1,"amount":400.00,"annualRate":5.25,"endDate":"not-a-date"}"""
        ]
    )
    fun `should reject malformed json`(json: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON

        val response = restTemplate.exchange(
            DEPOSITS_URL, HttpMethod.POST, HttpEntity(json, headers), String::class.java
        )

        response.statusCode shouldBe HttpStatus.BAD_REQUEST
        assertNothingChanged()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should reject deposit for missing account`(deductFromAccount: Boolean) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest("accountId" to 99, "deductFromAccount" to deductFromAccount))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should reject deposit for deleted account`(deductFromAccount: Boolean) {
        testDataBuilder.deletedAccount(1, BigDecimal("1000.00"))

        assertRejected(validRequest("deductFromAccount" to deductFromAccount))
    }

    private fun validRequest(vararg overrides: Pair<String, Any?>): Map<String, Any?> = mapOf(
        "name" to "Lokata",
        "accountId" to 1,
        "amount" to BigDecimal("400.00"),
        "annualRate" to BigDecimal("5.25"),
        "endDate" to "2026-07-10"
    ) + overrides

    private fun postDeposit(request: Any): TestHttpResponse<Deposit> =
        restTemplate.postForEntity(DEPOSITS_URL, request, Deposit::class.java)

    private fun postForError(request: Any) =
        restTemplate.postForEntity(DEPOSITS_URL, request, String::class.java).statusCode

    private fun findDeposits(): List<Deposit> {
        val response = restTemplate.getForEntity(DEPOSITS_URL, Array<Deposit>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    private fun balanceOf(accountId: Int): BigDecimal =
        restTemplate.getForEntity("/api/account/all", Array<Account>::class.java).body!!.first { it.id == accountId }.amount

    // Reads the table directly, because the API does not return deleted accounts.
    private fun storedBalance(accountId: Int): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = ?", BigDecimal::class.java, accountId)!!

    private fun countRows(table: String): Int =
        jdbcTemplate.queryForObject("select count(*) from $table", Int::class.javaObjectType)!!

    private fun assertRejected(request: Map<String, Any?>) {
        postForError(request) shouldBe HttpStatus.BAD_REQUEST
        assertNothingChanged()
    }

    private fun assertNothingChanged() {
        findDeposits().shouldBeEmpty()
        storedBalance(1) shouldBeEqualComparingTo BigDecimal("1000.00")
    }

    // The contract does not promise the scale of decimal values, so they are compared by value.
    private fun assertDeposit(actual: Deposit, expected: Deposit) {
        actual.id shouldBe expected.id
        actual.name shouldBe expected.name
        actual.accountId shouldBe expected.accountId
        actual.amount shouldBeEqualComparingTo expected.amount
        actual.annualRate shouldBeEqualComparingTo expected.annualRate
        actual.startDate shouldBe expected.startDate
        actual.endDate shouldBe expected.endDate
        actual.autoRenew shouldBe expected.autoRenew
        actual.earlyCloseInterestPercent shouldBeEqualComparingTo expected.earlyCloseInterestPercent
    }

    companion object {
        private const val DEPOSITS_URL = "/api/deposits"

        private fun case(description: String, vararg overrides: Pair<String, Any?>): Arguments =
            Arguments.of(description, mapOf(*overrides))

        @JvmStatic
        fun acceptedBoundaryValues(): List<Arguments> = listOf(
            case("name of 100 characters", "name" to "a".repeat(100)),
            case("smallest amount", "amount" to BigDecimal("0.01")),
            case("amount with trailing zeros", "amount" to BigDecimal("10.000")),
            case("largest amount", "amount" to BigDecimal("9999999999999.99"), "deductFromAccount" to false),
            case("rate 0", "annualRate" to 0),
            case("rate 100", "annualRate" to 100),
            case("rate with trailing zeros", "annualRate" to BigDecimal("5.25000")),
            case("kept interest 0", "earlyCloseInterestPercent" to 0),
            case("kept interest 100", "earlyCloseInterestPercent" to 100),
            case("kept interest with trailing zeros", "earlyCloseInterestPercent" to BigDecimal("50.000")),
            case("start today", "startDate" to "2026-01-10"),
            case("end tomorrow", "endDate" to "2026-01-11")
        )

        @JvmStatic
        fun rejectedValues(): List<Arguments> = listOf(
            case("empty name", "name" to ""),
            case("blank name", "name" to "   "),
            case("name of 101 characters", "name" to "a".repeat(101)),
            case("amount 0", "amount" to 0),
            case("negative amount", "amount" to BigDecimal("-0.01")),
            case("amount with 3 decimal places", "amount" to BigDecimal("10.001")),
            case("too large amount", "amount" to BigDecimal("10000000000000.00"), "deductFromAccount" to false),
            case("negative rate", "annualRate" to BigDecimal("-0.0001")),
            case("rate above 100", "annualRate" to BigDecimal("100.0001")),
            case("rate with 5 decimal places", "annualRate" to BigDecimal("5.12345")),
            case("negative kept interest", "earlyCloseInterestPercent" to BigDecimal("-0.01")),
            case("kept interest above 100", "earlyCloseInterestPercent" to BigDecimal("100.01")),
            case("kept interest with 3 decimal places", "earlyCloseInterestPercent" to BigDecimal("50.001")),
            case("start tomorrow", "startDate" to "2026-01-11"),
            case("end today", "startDate" to "2025-01-10", "endDate" to "2026-01-10"),
            case("end in the past", "startDate" to "2025-01-10", "endDate" to "2025-07-10"),
            case("end same as start", "startDate" to "2026-01-10", "endDate" to "2026-01-10"),
            case("end before start", "startDate" to "2026-01-10", "endDate" to "2026-01-09")
        )
    }
}
