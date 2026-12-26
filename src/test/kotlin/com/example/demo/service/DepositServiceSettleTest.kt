package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.AccountIncomeRequest
import com.example.demo.entity.Deposit
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.DepositRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class DepositServiceSettleTest {

    private val depositId = 7L
    private val renewedId = 8L
    private val accountId = 3

    private var deposit = deposit()
    private var closed = false
    private var refuseClose = false
    private var accountDeleted = false

    // What the database returns for the new deposit. Its values are checked through the arguments of create.
    private val renewed = deposit(name = "Renewed").copy(id = renewedId)

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val depositRepository = mock(DepositRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findActiveForUpdate" -> deposit.takeIf { !closed && call.getArgument<Long>(0) == depositId }
            "findById" -> renewed.takeIf { call.getArgument<Long>(0) == renewedId }
            "findDue" -> if (call.getArgument<LocalDate>(0) == LocalDate.of(2026, 4, 20)) listOf(deposit, renewed) else emptyList<Deposit>()
            "close" -> {
                val accepted = !refuseClose && !closed && call.getArgument<Long>(0) == depositId
                closed = closed || accepted
                accepted
            }
            "create" -> renewedId
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val accountRepository = mock(AccountRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "creditMoney" -> !accountDeleted && call.getArgument<Int>(0) == accountId
            "addIncome" -> 1
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val clock = FakeClockProvider("2026-04-15T00:00:00Z")
    private val service = DepositService(depositRepository, accountRepository, clock)

    // Example A: the amounts and dates do not depend on how late the settlement runs.
    @ParameterizedTest
    @ValueSource(strings = ["2026-04-15", "2026-04-20", "2027-04-15"])
    fun `should return principal and net interest dated on end date when not renewed`(today: String) {
        clock.setTime("${today}T00:00:00Z")

        service.settle(depositId) shouldBe null

        shouldHavePaidOut("10000", "2026-04-15", gross = "123.29", tax = "23.43", income = "99.86")
    }

    // Example B, also run late: one call settles one term only.
    @ParameterizedTest
    @ValueSource(strings = ["2026-04-15", "2026-08-01"])
    fun `should open new deposit increased by net interest without touching account when renewed`(today: String) {
        deposit = deposit(autoRenew = true)
        clock.setTime("${today}T00:00:00Z")

        service.settle(depositId) shouldBe renewed

        shouldHaveRenewed("2026-04-15", gross = "123.29", tax = "23.43", newAmount = "10099.86", newEnd = "2026-07-15")
    }

    // Example C, second term: 10099.86 * 5% * 91 / 365 = 125.9024; tax 23.921 -> 23.93
    @Test
    fun `should compound interest in second term`() {
        deposit = deposit(amount = "10099.86", start = "2026-04-15", end = "2026-07-15", autoRenew = true)
        clock.setTime("2026-08-01T00:00:00Z")

        service.settle(depositId) shouldBe renewed

        shouldHaveRenewed("2026-07-15", gross = "125.90", tax = "23.93", newAmount = "10201.83", newEnd = "2026-10-15")
    }

    // 10000 * 5% * 7 / 365 = 9.589 -> 9.59; tax 1.8221 -> 1.83; net 7.76
    @Test
    fun `should renew for the same number of days when term is not whole months`() {
        deposit = deposit(start = "2026-03-01", end = "2026-03-08", autoRenew = true)

        service.settle(depositId) shouldBe renewed

        shouldHaveRenewed("2026-03-08", gross = "9.59", tax = "1.83", newAmount = "10007.76", newEnd = "2026-03-15")
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "100"])
    fun `should pay full interest whatever the early close percent`(percent: String) {
        deposit = deposit(percent = percent)

        service.settle(depositId) shouldBe null

        shouldHavePaidOut("10000", "2026-04-15", gross = "123.29", tax = "23.43", income = "99.86")
    }

    // 10000 * 100% * 90 / 365 = 2465.7534; tax 468.4925 -> 468.50
    // 10000 * 5% * 366 / 365 = 501.3699 (leap year); tax 95.2603 -> 95.27
    // 2 * 1% * 365 / 365 = 0.02; tax 0.0038 -> 0.01
    @ParameterizedTest(name = "{0} at {1}%, {2} - {3}")
    @CsvSource(
        "10000.00,100,2026-01-15,2026-04-15,2465.75,468.50,1997.25",
        "10000.00,5,2024-01-15,2025-01-15,501.37,95.27,406.10",
        "2.00,1,2025-04-15,2026-04-15,0.02,0.01,0.01"
    )
    fun `should calculate interest and tax for whole term`(
        amount: String, rate: String, start: String, end: String, gross: String, tax: String, net: String
    ) {
        deposit = deposit(amount = amount, rate = rate, start = start, end = end)

        service.settle(depositId) shouldBe null

        shouldHavePaidOut(amount, end, gross, tax, income = net)
    }

    // Example E, then interest taken entirely by the tax: 1 * 1% * 365 / 365 = 0.01; tax 0.0019 -> 0.01
    @ParameterizedTest(name = "{0} at {1}%")
    @CsvSource("10000.00,0,0,0", "1.00,1,0.01,0.01")
    fun `should return only principal without income when net interest is zero`(
        amount: String, rate: String, gross: String, tax: String
    ) {
        deposit = deposit(amount = amount, rate = rate, start = "2025-04-15")

        service.settle(depositId) shouldBe null

        shouldHavePaidOut(amount, "2026-04-15", gross, tax, income = null)
    }

    @ParameterizedTest(name = "{0} at {1}%")
    @CsvSource("10000.00,0,0,0", "1.00,1,0.01,0.01")
    fun `should renew with unchanged amount when net interest is zero`(
        amount: String, rate: String, gross: String, tax: String
    ) {
        deposit = deposit(amount = amount, rate = rate, start = "2025-04-15", autoRenew = true)

        service.settle(depositId) shouldBe renewed

        shouldHaveRenewed("2026-04-15", gross, tax, newAmount = amount, newEnd = "2027-04-15")
    }

    // The prefix "Odsetki: " has 9 characters, so a name of 91 characters still fits in 100.
    @ParameterizedTest(name = "name of {0} characters")
    @CsvSource("91,91", "92,91", "100,91")
    fun `should cut income description to 100 characters`(nameLength: Int, keptLength: Int) {
        val name = longName(nameLength)
        deposit = deposit(name = name)

        service.settle(depositId)

        incomes().single().incomeDescription shouldBe "Odsetki: " + name.take(keptLength)
    }

    @Test
    fun `should keep full long name when renewed`() {
        deposit = deposit(name = longName(100), autoRenew = true)

        service.settle(depositId) shouldBe renewed

        shouldHaveRenewed("2026-04-15", gross = "123.29", tax = "23.43", newAmount = "10099.86", newEnd = "2026-07-15")
    }

    @ParameterizedTest(name = "auto renew {0}")
    @ValueSource(booleans = [false, true])
    fun `should do nothing on the day before end date`(autoRenew: Boolean) {
        deposit = deposit(autoRenew = autoRenew)
        clock.setTime("2026-04-14T00:00:00Z")

        service.settle(depositId) shouldBe null

        shouldHaveWrittenNothing()
    }

    @Test
    fun `should do nothing for missing deposit`() {
        service.settle(99) shouldBe null

        shouldHaveWrittenNothing()
    }

    @ParameterizedTest(name = "auto renew {0}")
    @ValueSource(booleans = [false, true])
    fun `should do nothing for closed deposit`(autoRenew: Boolean) {
        deposit = deposit(autoRenew = autoRenew)
        closed = true

        service.settle(depositId) shouldBe null

        shouldHaveWrittenNothing()
    }

    @Test
    fun `should book nothing when settled again`() {
        service.settle(depositId)

        service.settle(depositId) shouldBe null

        shouldHavePaidOut("10000", "2026-04-15", gross = "123.29", tax = "23.43", income = "99.86")
    }

    @ParameterizedTest(name = "auto renew {0}")
    @ValueSource(booleans = [false, true])
    fun `should fail without booking anything when repository refuses to close`(autoRenew: Boolean) {
        deposit = deposit(autoRenew = autoRenew)
        refuseClose = true

        shouldThrow<IllegalArgumentException> { service.settle(depositId) }

        writes(depositRepository).map { it.first() } shouldBe listOf("close")
        writes(accountRepository) shouldBe emptyList()
    }

    // The closing itself is undone by the transaction, which is not visible here.
    @ParameterizedTest(name = "rate {0}")
    @ValueSource(strings = ["0", "5"])
    fun `should fail without income when account cannot be credited`(rate: String) {
        deposit = deposit(rate = rate)
        accountDeleted = true

        shouldThrow<IllegalArgumentException> { service.settle(depositId) }

        incomes() shouldBe emptyList()
    }

    @Test
    fun `should find deposits due on current date`() {
        clock.setTime("2026-04-20T00:00:00Z")

        service.findDue() shouldBe listOf(deposit, renewed)

        shouldHaveWrittenNothing()
    }

    /** Exactly one closing, one return of the principal and at most one income, with nothing else written. */
    private fun shouldHavePaidOut(amount: String, date: String, gross: String, tax: String, income: String?) {
        val endDate = LocalDate.parse(date)

        writes(depositRepository) shouldBe
            listOf(listOf("close", depositId, endDate, normalized(gross), normalized(tax)))
        writes(accountRepository).filterNot { it.first() == "addIncome" } shouldBe
            listOf(listOf("creditMoney", accountId, normalized(amount)))
        incomes().map { it.copy(value = BigDecimal(it.value.normalized())) } shouldBe listOfNotNull(
            income?.let { AccountIncomeRequest(accountId, BigDecimal(normalized(it)), endDate, "Odsetki: Lokata") }
        )
    }

    /** Exactly one closing and one new deposit on the same conditions, linked to the old one, with the account untouched. */
    private fun shouldHaveRenewed(date: String, gross: String, tax: String, newAmount: String, newEnd: String) {
        val endDate = LocalDate.parse(date)

        writes(depositRepository) shouldBe listOf(
            listOf("close", depositId, endDate, normalized(gross), normalized(tax)),
            listOf(
                "create", deposit.name, accountId, normalized(newAmount), deposit.annualRate.normalized(),
                endDate, LocalDate.parse(newEnd), true, deposit.earlyCloseInterestPercent.normalized(),
                depositId
            )
        )
        writes(accountRepository) shouldBe emptyList()
    }

    private fun shouldHaveWrittenNothing() {
        writes(depositRepository) shouldBe emptyList()
        writes(accountRepository) shouldBe emptyList()
    }

    private fun incomes(): List<AccountIncomeRequest> = mockingDetails(accountRepository).invocations
        .filter { it.method.name == "addIncome" }
        .map { it.getArgument<AccountIncomeRequest>(0) }

    /** Every repository call except reads, as method name followed by its arguments. */
    private fun writes(repository: Any): List<List<Any?>> = mockingDetails(repository).invocations
        .filterNot { it.method.name.startsWith("find") || it.method.name.startsWith("get") }
        .map { call ->
            listOf<Any?>(call.method.name) + call.arguments.map { if (it is BigDecimal) it.normalized() else it }
        }

    // The contract does not fix the scale of values passed to repositories, so it is ignored for them.
    private fun BigDecimal.normalized(): String = stripTrailingZeros().toPlainString()

    private fun normalized(value: String): String = BigDecimal(value).normalized()

    private fun longName(length: Int): String = "abcdefghij".repeat(10).take(length)

    private fun deposit(
        name: String = "Lokata",
        amount: String = "10000.00",
        rate: String = "5.0000",
        start: String = "2026-01-15",
        end: String = "2026-04-15",
        autoRenew: Boolean = false,
        percent: String = "50"
    ) = Deposit(
        id = depositId,
        name = name,
        accountId = accountId,
        amount = BigDecimal(amount),
        annualRate = BigDecimal(rate),
        startDate = LocalDate.parse(start),
        endDate = LocalDate.parse(end),
        autoRenew = autoRenew,
        earlyCloseInterestPercent = BigDecimal(percent)
    )
}
