package com.example.demo.service

import com.example.demo.IntegrationTest
import com.example.demo.entity.Account
import com.example.demo.entity.AccountIncome
import com.example.demo.entity.AccountOperation
import com.example.demo.entity.ClosedDeposit
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.UpdateAccountDto
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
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
import java.sql.DriverManager
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DepositSettlementIntegrationTest : IntegrationTest() {

    @Autowired
    private lateinit var depositSettlementService: DepositSettlementService

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-01-15T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("10200.00"), "main")
        testDataBuilder.account(2, BigDecimal("5000.00"), "second")
    }

    @Test
    fun `should pay out capital and net interest on end date`() {
        createDeposit()
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("200.00")

        settleOn("2026-04-15")

        assertPaidOut()
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("5000.00")
    }

    @Test
    fun `should book late payout with end date and unchanged interest`() {
        createDeposit()

        settleOn("2026-04-20")

        assertPaidOut()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `should not settle deposit a day before end date`(autoRenew: Boolean) {
        createDeposit(autoRenew = autoRenew)
        val storedBefore = storedDeposits()

        settleOn("2026-04-14")

        storedDeposits() shouldBe storedBefore
        findActive() shouldHaveSize 1
        findClosed().shouldBeEmpty()
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("200.00")
        operations(1).shouldBeEmpty()
    }

    @Test
    fun `should renew deposit for the same number of months without changing account`() {
        createDeposit(autoRenew = true)

        settleOn("2026-04-15")

        assertFirstTerm(findClosed().single())
        assertActive(findActive().single(), "10099.86", "2026-04-15", "2026-07-15")
        assertAccountUntouched()
    }

    @Test
    fun `should renew deposit for the same number of days when it is not whole months`() {
        createDeposit(
            amount = "1000.00", annualRate = "7.3", startDate = "2026-01-01", endDate = "2026-01-31", autoRenew = true
        )

        settleOn("2026-01-31")

        assertClosed(findClosed().single(), "1000.00", "2026-01-31", "6.00", "1.14", "4.86", "1004.86")
        assertActive(findActive().single(), "1004.86", "2026-01-31", "2026-03-02")
    }

    @Test
    fun `should catch up all missed renewals in one run`() {
        createDeposit(autoRenew = true)

        settleOn("2026-08-01")

        val closed = findClosed()
        closed shouldHaveSize 2
        assertClosed(closed[0], "10099.86", "2026-07-15", "125.90", "23.93", "101.97", "10201.83")
        closed[0].startDate shouldBe LocalDate.of(2026, 4, 15)
        assertFirstTerm(closed[1])
        assertActive(findActive().single(), "10201.83", "2026-07-15", "2026-10-15")
        assertAccountUntouched()
    }

    @Test
    fun `should not book payout again when settlement is repeated`() {
        createDeposit()
        settleOn("2026-04-15")
        val storedAfterFirstRun = storedDeposits()

        settleOn("2026-04-15")
        settleOn("2026-08-01")

        storedDeposits() shouldBe storedAfterFirstRun
        assertPaidOut()
    }

    @Test
    fun `should not renew again when settlement is repeated`() {
        createDeposit(autoRenew = true)
        settleOn("2026-04-15")
        val storedAfterFirstRun = storedDeposits()

        settleOn("2026-04-15")
        settleOn("2026-07-14")

        storedDeposits() shouldBe storedAfterFirstRun
        storedAfterFirstRun shouldHaveSize 2
        assertAccountUntouched()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `should settle deposit once when two settlements overlap`(autoRenew: Boolean) {
        createDeposit(autoRenew = autoRenew)
        setTime("2026-04-15T00:00:00Z")
        val executor = Executors.newFixedThreadPool(2)

        try {
            // The locked row holds both runs until each has found the deposit due, so they really overlap.
            val runs = DriverManager.getConnection(
                postgreSQLContainer.jdbcUrl, postgreSQLContainer.username, postgreSQLContainer.password
            ).use { connection ->
                connection.autoCommit = false
                connection.createStatement().use { it.execute("select id from deposit where id = 1 for update") }
                val started = List(2) { executor.submit(Runnable { depositSettlementService.settleDue() }) }
                waitForBlockedRuns(2)
                connection.rollback()
                started
            }
            runs.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        if (autoRenew) {
            assertFirstTerm(findClosed().single())
            assertActive(findActive().single(), "10099.86", "2026-04-15", "2026-07-15")
            assertAccountUntouched()
        } else {
            assertPaidOut()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "50", "100"])
    fun `should pay full interest regardless of early close percent`(percent: String) {
        createDeposit(earlyCloseInterestPercent = percent)

        settleOn("2026-04-15")

        assertPaidOut()
    }

    @Test
    fun `should copy all settings to renewed deposit`() {
        setTime("2026-01-31T00:00:00Z")
        createDeposit(
            name = "Lokata na wakacje", accountId = 2, amount = "2500.50", annualRate = "4.1234",
            startDate = "2026-01-31", endDate = "2026-02-28", autoRenew = true, earlyCloseInterestPercent = "37.50"
        )

        settleOn("2026-02-28")

        assertClosed(findClosed().single(), "2500.50", "2026-02-28", "7.91", "1.51", "6.40", "2506.90")
        with(findActive().single()) {
            id shouldBe 2L
            name shouldBe "Lokata na wakacje"
            accountId shouldBe 2
            amount shouldBeEqualComparingTo BigDecimal("2506.90")
            annualRate shouldBeEqualComparingTo BigDecimal("4.1234")
            startDate shouldBe LocalDate.of(2026, 2, 28)
            endDate shouldBe LocalDate.of(2026, 3, 28)
            autoRenew shouldBe true
            earlyCloseInterestPercent shouldBeEqualComparingTo BigDecimal("37.50")
        }
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("2499.50")
        operations(2).shouldBeEmpty()
    }

    @Test
    fun `should renew deposit when renewal was switched on before end date`() {
        createDeposit(autoRenew = false)
        switchRenewal(1, true)

        settleOn("2026-04-15")

        assertFirstTerm(findClosed().single())
        assertActive(findActive().single(), "10099.86", "2026-04-15", "2026-07-15")
        assertAccountUntouched()
    }

    @Test
    fun `should pay out deposit when renewal was switched off before end date`() {
        createDeposit(autoRenew = true)
        switchRenewal(1, false)

        settleOn("2026-04-15")

        assertPaidOut()
    }

    @Test
    fun `should pay out increased amount when renewal is switched off after first renewal`() {
        createDeposit(autoRenew = true)
        settleOn("2026-04-15")
        switchRenewal(findActive().single().id, false)

        settleOn("2026-07-15")

        findActive().shouldBeEmpty()
        findClosed().map { it.closedDate } shouldContainExactly
            listOf(LocalDate.of(2026, 7, 15), LocalDate.of(2026, 4, 15))
        // 200.00 + 10099.86 + 101.97; the interest from the first term is never an income.
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10401.83")
        assertSingleIncome(1, "101.97", "2026-07-15")
    }

    @Test
    fun `should settle all due deposits and leave the others`() {
        createDeposit(amount = "10000.00")
        createDeposit(name = "Druga", accountId = 2, amount = "2000.00", annualRate = "4", endDate = "2026-04-10")
        createDeposit(name = "Trzecia", accountId = 2, amount = "1000.00", annualRate = "3.65", autoRenew = true)
        createDeposit(name = "Czwarta", accountId = 2, amount = "500.00", endDate = "2026-04-16")
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("1500.00")

        settleOn("2026-04-15")

        val closed = findClosed()
        closed.map { it.id } shouldContainExactly listOf(3L, 1L, 2L)
        assertClosed(closed[0], "1000.00", "2026-04-15", "9.00", "1.71", "7.29", "1007.29")
        assertFirstTerm(closed[1])
        assertClosed(closed[2], "2000.00", "2026-04-10", "18.63", "3.54", "15.09", "2015.09")
        val active = findActive()
        active.map { it.name } shouldContainExactly listOf("Czwarta", "Trzecia")
        active[1].amount shouldBeEqualComparingTo BigDecimal("1007.29")
        active[1].endDate shouldBe LocalDate.of(2026, 7, 15)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10299.86")
        assertSingleIncome(1, "99.86", "2026-04-15")
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("3515.09")
        assertSingleIncome(2, "15.09", "2026-04-10", description = "Odsetki: Druga")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `should not settle deposit closed by hand before end date`(autoRenew: Boolean) {
        createDeposit(autoRenew = autoRenew, earlyCloseInterestPercent = "50")
        setTime("2026-03-15T00:00:00Z")
        restTemplate.exchange("/api/deposits/1/close", HttpMethod.POST, null, String::class.java)
            .statusCode shouldBe HttpStatus.OK
        val storedAfterClose = storedDeposits()

        settleOn("2026-04-15")

        storedDeposits() shouldBe storedAfterClose
        findActive().shouldBeEmpty()
        // 59 days: 80.82 accrued, 40.41 kept, 7.68 tax, 32.73 net.
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10232.73")
        assertSingleIncome(1, "32.73", "2026-03-15")
    }

    @Test
    fun `should return only capital when rate is zero`() {
        createDeposit(annualRate = "0")

        settleOn("2026-04-15")

        findActive().shouldBeEmpty()
        assertClosed(findClosed().single(), "10000.00", "2026-04-15", "0.00", "0.00", "0.00", "10000.00")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")
        operations(1).shouldBeEmpty()
    }

    @Test
    fun `should renew with the same amount when rate is zero`() {
        createDeposit(annualRate = "0", autoRenew = true)

        settleOn("2026-04-15")

        assertClosed(findClosed().single(), "10000.00", "2026-04-15", "0.00", "0.00", "0.00", "10000.00")
        with(findActive().single()) {
            amount shouldBeEqualComparingTo BigDecimal("10000.00")
            annualRate shouldBeEqualComparingTo BigDecimal.ZERO
            endDate shouldBe LocalDate.of(2026, 7, 15)
        }
        assertAccountUntouched()
    }

    @Test
    fun `should not book income when tax takes all interest`() {
        createDeposit(amount = "100.00", annualRate = "0.1", endDate = "2026-02-15")

        settleOn("2026-02-15")

        assertClosed(findClosed().single(), "100.00", "2026-02-15", "0.01", "0.01", "0.00", "100.00")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")
        operations(1).shouldBeEmpty()
    }

    @Test
    fun `should cut income description to 100 characters`() {
        createDeposit(name = "a".repeat(100))

        settleOn("2026-04-15")

        assertSingleIncome(1, "99.86", "2026-04-15", description = "Odsetki: " + "a".repeat(91))
    }

    @Test
    fun `should not withdraw money when renewing deposit that was not deducted from account`() {
        testDataBuilder.account(3, BigDecimal("50.00"), "third")
        createDeposit(accountId = 3, autoRenew = true, deductFromAccount = false)

        settleOn("2026-04-15")

        assertFirstTerm(findClosed().single(), accountId = 3)
        assertActive(findActive().single(), "10099.86", "2026-04-15", "2026-07-15", accountId = 3)
        balanceOf(3) shouldBeEqualComparingTo BigDecimal("50.00")
        operations(3).shouldBeEmpty()
    }

    @Test
    fun `should keep deposit of deleted account active and settle the others`() {
        createDeposit(name = "Bez konta", accountId = 2, amount = "1000.00")
        createDeposit()
        testDataBuilder.accountDeleted(2)
        val storedBefore = storedDeposit(1)

        settleOn("2026-04-15")

        storedDeposit(1) shouldBe storedBefore
        findActive().map { it.name } shouldContainExactly listOf("Bez konta")
        storedBalanceOf(2) shouldBeEqualComparingTo BigDecimal("4000.00")
        operations(2).shouldBeEmpty()
        assertFirstTerm(findClosed().single(), id = 2)
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10299.86")
        assertSingleIncome(1, "99.86", "2026-04-15")
    }

    @Test
    fun `should undo close and returned capital when income cannot be booked and settle later`() {
        // The capital still fits in the balance column, the interest added after it does not.
        testDataBuilder.account(3, BigDecimal("9999999989999.99"), "third")
        createDeposit(accountId = 3, deductFromAccount = false)
        val storedBefore = storedDeposits()

        settleOn("2026-04-15")

        storedDeposits() shouldBe storedBefore
        findActive() shouldHaveSize 1
        findClosed().shouldBeEmpty()
        balanceOf(3) shouldBeEqualComparingTo BigDecimal("9999999989999.99")
        operations(3).shouldBeEmpty()

        restTemplate.put("/api/account/3", UpdateAccountDto(3, "third", BigDecimal("100.00")))
        settleOn("2026-04-20")

        findActive().shouldBeEmpty()
        assertFirstTerm(findClosed().single(), accountId = 3)
        balanceOf(3) shouldBeEqualComparingTo BigDecimal("10199.86")
        assertSingleIncome(3, "99.86", "2026-04-15")
    }

    @Test
    fun `should undo close when renewed deposit cannot be created`() {
        // The amount increased by interest does not fit in the principal column.
        createDeposit(amount = "9999999999999.99", autoRenew = true, deductFromAccount = false)
        val storedBefore = storedDeposits()

        settleOn("2026-04-15")

        storedDeposits() shouldBe storedBefore
        findActive() shouldHaveSize 1
        findClosed().shouldBeEmpty()
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")
        operations(1).shouldBeEmpty()
    }

    @Test
    fun `should keep first renewal when the next missed one fails`() {
        // The amount after the first renewal still fits in the principal column, after the second it does not.
        createDeposit(amount = "9900000000000.00", autoRenew = true, deductFromAccount = false)

        settleOn("2026-08-01")

        assertClosed(
            findClosed().single(), "9900000000000.00", "2026-04-15",
            "122054794520.55", "23190410958.91", "98864383561.64", "9998864383561.64"
        )
        assertActive(findActive().single(), "9998864383561.64", "2026-04-15", "2026-07-15")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10200.00")
        operations(1).shouldBeEmpty()
    }

    private fun createDeposit(
        name: String = "Lokata",
        accountId: Int = 1,
        amount: String = "10000.00",
        annualRate: String = "5",
        startDate: String = "2026-01-15",
        endDate: String = "2026-04-15",
        autoRenew: Boolean = false,
        earlyCloseInterestPercent: String = "0",
        deductFromAccount: Boolean = true
    ) {
        val request = CreateDepositRequest(
            name = name,
            accountId = accountId,
            amount = BigDecimal(amount),
            annualRate = BigDecimal(annualRate),
            startDate = LocalDate.parse(startDate),
            endDate = LocalDate.parse(endDate),
            autoRenew = autoRenew,
            earlyCloseInterestPercent = BigDecimal(earlyCloseInterestPercent),
            deductFromAccount = deductFromAccount
        )
        restTemplate.postForEntity("/api/deposits", request, String::class.java).statusCode shouldBe HttpStatus.OK
    }

    private fun settleOn(date: String) {
        setTime("${date}T00:00:00Z")
        depositSettlementService.settleDue()
    }

    private fun switchRenewal(id: Long, autoRenew: Boolean) {
        val headers = HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }
        val body = HttpEntity("""{"autoRenew": $autoRenew}""", headers)
        restTemplate.exchange("/api/deposits/$id", HttpMethod.PUT, body, String::class.java)
            .statusCode shouldBe HttpStatus.OK
    }

    private fun findActive(): List<DepositDetails> = getList("/api/deposits", Array<DepositDetails>::class.java)

    private fun findClosed(): List<ClosedDeposit> = getList("/api/deposits/closed", Array<ClosedDeposit>::class.java)

    private fun balanceOf(accountId: Int): BigDecimal =
        getList("/api/account/all", Array<Account>::class.java).single { it.id == accountId }.amount

    // Returns incomes from all months, also for a deleted account.
    private fun operations(accountId: Int): List<AccountOperation> =
        getList("/api/account/$accountId/operations", Array<AccountOperation>::class.java)

    private fun incomesFrom(accountId: Int, date: LocalDate): List<AccountIncome> {
        val month = ChronoUnit.MONTHS.between(YearMonth.from(currentDate()), YearMonth.from(date))
        return getList("/api/account/$accountId/income?month=$month", Array<AccountIncome>::class.java)
    }

    private fun <T : Any> getList(url: String, type: Class<Array<T>>): List<T> {
        val response = restTemplate.getForEntity(url, type)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    // Reads the table directly, because the API does not return deleted accounts.
    private fun storedBalanceOf(accountId: Int): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = ?", BigDecimal::class.java, accountId)!!

    private fun storedDeposits(): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("select * from deposit order by id")

    private fun storedDeposit(id: Long): Map<String, Any?> = storedDeposits().single { it["id"] == id }

    private fun waitForBlockedRuns(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (blockedSessions() < expected && System.nanoTime() < deadline) Thread.sleep(20)
    }

    private fun blockedSessions(): Int = jdbcTemplate.queryForObject(
        "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
        Int::class.javaObjectType
    )!!

    private fun assertPaidOut() {
        findActive().shouldBeEmpty()
        assertFirstTerm(findClosed().single())
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("10299.86")
        assertSingleIncome(1, "99.86", "2026-04-15")
    }

    private fun assertAccountUntouched() {
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("200.00")
        operations(1).shouldBeEmpty()
    }

    private fun assertSingleIncome(
        accountId: Int,
        value: String,
        bookedOn: String,
        description: String = "Odsetki: Lokata"
    ) {
        val expectedDate = LocalDate.parse(bookedOn)
        val operation = operations(accountId).single()
        operation.type shouldBe "INCOME"
        operation.value shouldBeEqualComparingTo BigDecimal(value)
        operation.date shouldBe expectedDate
        incomesFrom(accountId, expectedDate).single().description shouldBe description
    }

    private fun assertFirstTerm(deposit: ClosedDeposit, id: Long = 1, accountId: Int = 1) {
        deposit.id shouldBe id
        deposit.name shouldBe "Lokata"
        deposit.accountId shouldBe accountId
        deposit.annualRate shouldBeEqualComparingTo BigDecimal("5")
        deposit.startDate shouldBe LocalDate.of(2026, 1, 15)
        assertClosed(deposit, "10000.00", "2026-04-15", "123.29", "23.43", "99.86", "10099.86")
    }

    // A settled deposit is always closed with its own end date.
    private fun assertClosed(
        deposit: ClosedDeposit,
        amount: String,
        endDate: String,
        grossInterest: String,
        tax: String,
        netInterest: String,
        payout: String
    ) {
        deposit.amount shouldBeEqualComparingTo BigDecimal(amount)
        deposit.endDate shouldBe LocalDate.parse(endDate)
        deposit.closedDate shouldBe LocalDate.parse(endDate)
        deposit.grossInterest shouldBeEqualComparingTo BigDecimal(grossInterest)
        deposit.tax shouldBeEqualComparingTo BigDecimal(tax)
        deposit.netInterest shouldBeEqualComparingTo BigDecimal(netInterest)
        deposit.payout shouldBeEqualComparingTo BigDecimal(payout)
    }

    private fun assertActive(
        deposit: DepositDetails,
        amount: String,
        startDate: String,
        endDate: String,
        accountId: Int = 1
    ) {
        deposit.name shouldBe "Lokata"
        deposit.accountId shouldBe accountId
        deposit.amount shouldBeEqualComparingTo BigDecimal(amount)
        deposit.startDate shouldBe LocalDate.parse(startDate)
        deposit.endDate shouldBe LocalDate.parse(endDate)
        deposit.autoRenew shouldBe true
    }
}
