package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Account
import com.example.demo.entity.AccountIncomeRequest
import com.example.demo.entity.CloseDepositRequest
import com.example.demo.entity.ClosedDeposit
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
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class DepositServiceCloseTest {

    private val depositId = 7L
    private val accountId = 3

    private var deposit = deposit()
    private var refuseClose = false
    private var accountDeleted = false

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val depositRepository = mock(DepositRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findById" -> deposit.takeIf { call.getArgument<Long>(0) == depositId }
            "close" -> !refuseClose && call.getArgument<Long>(0) == depositId
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val accountRepository = mock(AccountRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findById" -> Account(accountId, "Main", BigDecimal("200.00"), 1)
                .takeIf { !accountDeleted && call.getArgument<Int>(0) == accountId }
            "creditMoney" -> !accountDeleted && call.getArgument<Int>(0) == accountId
            "addIncome" -> 1
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val clock = FakeClockProvider("2026-07-01T00:00:00Z")
    private val service = DepositService(depositRepository, accountRepository, clock)

    @Test
    fun `should close early with calculated interest and book principal and net interest separately`() {
        // Example A
        service.close(depositId, CloseDepositRequest()) shouldBe
            closed("2026-07-01", "123.98", "23.56", "100.42", "10100.42")

        shouldHaveBooked("2026-07-01", gross = "123.98", tax = "23.56", income = "100.42")
    }

    @Test
    fun `should return only principal without income when no interest is kept`() {
        // Example B
        deposit = deposit(percent = "0")

        service.close(depositId, CloseDepositRequest()) shouldBe
            closed("2026-07-01", "0.00", "0.00", "0.00", "10000.00")

        shouldHaveBooked("2026-07-01", gross = "0", tax = "0", income = null)
    }

    @Test
    fun `should return only principal when closed on the first day`() {
        clock.setTime("2026-01-01T00:00:00Z")

        service.close(depositId, CloseDepositRequest()) shouldBe
            closed("2026-01-01", "0.00", "0.00", "0.00", "10000.00")

        shouldHaveBooked("2026-01-01", gross = "0", tax = "0", income = null)
    }

    // Example E, and the same rule after the end date.
    @ParameterizedTest
    @ValueSource(strings = ["2027-01-01", "2027-01-09"])
    fun `should pay full interest on end date and later whatever the percent`(today: String) {
        deposit = deposit(percent = "0")
        clock.setTime("${today}T00:00:00Z")

        service.close(depositId, CloseDepositRequest()) shouldBe
            closed(today, "500.00", "95.00", "405.00", "10405.00")

        shouldHaveBooked(today, gross = "500", tax = "95", income = "405")
    }

    // Examples C, F and G first. Tax is rounded up: 0.02 * 19% = 0.0038 -> 0.01;
    // 9999999999999.99 * 19% = 1899999999999.9981 -> 1900000000000.00
    @ParameterizedTest(name = "gross {0}")
    @CsvSource(
        "120.00,120.00,22.80,97.20,10097.20",
        "0.01,0.01,0.01,0.00,10000.00",
        "0,0.00,0.00,0.00,10000.00",
        "0.02,0.02,0.01,0.01,10000.01",
        "120,120.00,22.80,97.20,10097.20",
        "120.000,120.00,22.80,97.20,10097.20",
        "9999999999999.99,9999999999999.99,1900000000000.00,8099999999999.99,8100000009999.99"
    )
    fun `should use given gross interest and calculate its tax`(
        given: String, gross: String, tax: String, net: String, payout: String
    ) {
        service.close(depositId, CloseDepositRequest(grossInterest = BigDecimal(given))) shouldBe
            closed("2026-07-01", gross, tax, net, payout)

        shouldHaveBooked("2026-07-01", gross, tax, income = net.takeIf { it != "0.00" })
    }

    // Example D first, then tax boundaries: none, equal to interest, and a trailing zero.
    @ParameterizedTest(name = "gross {0}, tax {1}")
    @CsvSource(
        "120.00,22.81,22.81,97.19,10097.19",
        "120.00,0,0.00,120.00,10120.00",
        "120.00,120.00,120.00,0.00,10000.00",
        "120.00,22.810,22.81,97.19,10097.19"
    )
    fun `should use given gross interest and tax`(
        gross: String, givenTax: String, tax: String, net: String, payout: String
    ) {
        service.close(depositId, request(gross, givenTax)) shouldBe closed("2026-07-01", gross, tax, net, payout)

        shouldHaveBooked("2026-07-01", gross, tax, income = net.takeIf { it != "0.00" })
    }

    @Test
    fun `should replace calculated interest with given one also after end date`() {
        clock.setTime("2027-01-09T00:00:00Z")

        service.close(depositId, request("120.00", null)) shouldBe
            closed("2027-01-09", "120.00", "22.80", "97.20", "10097.20")

        shouldHaveBooked("2027-01-09", gross = "120", tax = "22.80", income = "97.20")
    }

    // The prefix "Odsetki: " has 9 characters, so a name of 91 characters still fits in 100.
    @ParameterizedTest(name = "name of {0} characters")
    @CsvSource("91,91", "92,91", "100,91")
    fun `should cut income description to 100 characters`(nameLength: Int, keptLength: Int) {
        val name = "abcdefghij".repeat(10).take(nameLength)
        deposit = deposit(name = name)

        service.close(depositId, CloseDepositRequest()).name shouldBe name

        incomes().single().incomeDescription shouldBe "Odsetki: " + name.take(keptLength)
    }

    @ParameterizedTest(name = "gross {0}, tax {1}")
    @CsvSource(
        "-0.01,",                // negative interest
        "10000000000000.00,",    // above the maximum
        "0.001,",                // three decimal places
        "120.001,",
        "120.00,-0.01",          // negative tax
        "120.00,120.01",         // tax above interest
        "0,0.01",
        "120.00,22.801",         // three decimal places in tax
        ",0",                    // tax without interest
        ",22.80"
    )
    fun `should reject invalid interest or tax without any write`(gross: String?, tax: String?) {
        shouldThrow<IllegalArgumentException> { service.close(depositId, request(gross, tax)) }

        writes(depositRepository) shouldBe emptyList()
        writes(accountRepository) shouldBe emptyList()
    }

    @Test
    fun `should reject closing unknown deposit without booking anything`() {
        shouldThrow<IllegalArgumentException> { service.close(99, CloseDepositRequest()) }

        writes(accountRepository) shouldBe emptyList()
    }

    // Only the exception is checked below: in production the transaction rolls back earlier writes.
    @Test
    fun `should reject closing when repository refuses because deposit is already closed`() {
        refuseClose = true

        shouldThrow<IllegalArgumentException> { service.close(depositId, CloseDepositRequest()) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "50"])
    fun `should reject closing when account is deleted`(percent: String) {
        deposit = deposit(percent = percent)
        accountDeleted = true

        shouldThrow<IllegalArgumentException> { service.close(depositId, CloseDepositRequest()) }
    }

    @Test
    fun `should return closed deposits in repository order`() {
        val deposits = listOf(
            closed("2026-07-01", "120.00", "22.80", "97.20", "10097.20"),
            closed("2026-06-01", "0.00", "0.00", "0.00", "10000.00")
        )
        `when`(depositRepository.findClosed()).thenReturn(deposits)

        service.findClosed() shouldBe deposits
    }

    /** Exactly one closing, one return of the principal and at most one income, with nothing else written. */
    private fun shouldHaveBooked(date: String, gross: String, tax: String, income: String?) {
        val today = LocalDate.parse(date)

        writes(depositRepository) shouldBe
            listOf(listOf("close", depositId, today, normalized(gross), normalized(tax)))
        writes(accountRepository).filterNot { it.first() == "addIncome" } shouldBe
            listOf(listOf("creditMoney", accountId, "10000"))
        incomes().map { it.copy(value = BigDecimal(it.value.normalized())) } shouldBe listOfNotNull(
            income?.let { AccountIncomeRequest(accountId, BigDecimal(normalized(it)), today, "Odsetki: Lokata") }
        )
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

    private fun request(gross: String?, tax: String?) =
        CloseDepositRequest(gross?.let { BigDecimal(it) }, tax?.let { BigDecimal(it) })

    private fun deposit(name: String = "Lokata", percent: String = "50") = Deposit(
        id = depositId,
        name = name,
        accountId = accountId,
        amount = BigDecimal("10000.00"),
        annualRate = BigDecimal("5.0000"),
        startDate = LocalDate.of(2026, 1, 1),
        endDate = LocalDate.of(2027, 1, 1),
        autoRenew = false,
        earlyCloseInterestPercent = BigDecimal(percent)
    )

    private fun closed(date: String, gross: String, tax: String, net: String, payout: String) = ClosedDeposit(
        id = depositId,
        name = "Lokata",
        accountId = accountId,
        amount = BigDecimal("10000.00"),
        annualRate = BigDecimal("5.0000"),
        startDate = LocalDate.of(2026, 1, 1),
        endDate = LocalDate.of(2027, 1, 1),
        closedDate = LocalDate.parse(date),
        grossInterest = BigDecimal(gross),
        tax = BigDecimal(tax),
        netInterest = BigDecimal(net),
        payout = BigDecimal(payout)
    )
}
