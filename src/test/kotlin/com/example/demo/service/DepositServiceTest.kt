package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Account
import com.example.demo.entity.CreateDepositRequest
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
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class DepositServiceTest {

    private val today = LocalDate.of(2026, 1, 10)
    private val accountId = 1
    private val depositId = 7L

    private var balance = BigDecimal("1000.00")
    private var accountExists = true
    private var refuseWithdrawal = false
    private val savedDeposits = mutableListOf<Deposit>()

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val depositRepository = mock(DepositRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "create" -> depositId.also { savedDeposits += call.toDeposit() }
            "findById" -> savedDeposits.find { it.id == call.getArgument<Long>(0) }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val accountRepository = mock(AccountRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findById" -> account().takeIf { accountExists && call.getArgument<Int>(0) == accountId }
            "findAllAccounts" -> if (accountExists) listOf(account()) else emptyList()
            "withdrawAvailable" -> accountExists && !refuseWithdrawal &&
                call.getArgument<Int>(0) == accountId && call.getArgument<BigDecimal>(1) <= balance
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val service =
        DepositService(depositRepository, accountRepository, FakeClockProvider("2026-01-10T00:00:00Z"))

    @Test
    fun `should return deposits in repository order`() {
        val deposits = listOf(deposit(id = 5), deposit(id = 2))
        `when`(depositRepository.findAll()).thenReturn(deposits)

        service.findAll() shouldBe deposits
    }

    @Test
    fun `should create deposit with defaults and withdraw amount from account`() {
        val result = service.create(
            CreateDepositRequest(
                name = "Lokata",
                accountId = accountId,
                amount = BigDecimal("400.00"),
                annualRate = BigDecimal("5.25"),
                endDate = LocalDate.of(2026, 7, 10)
            )
        )

        val expected = deposit(startDate = today, autoRenew = false, earlyCloseInterestPercent = "0")
        savedDeposits.map { it.normalized() } shouldBe listOf(expected.normalized())
        result.normalized() shouldBe expected.normalized()
        shouldHaveWithdrawnOnly("400.00")
    }

    @Test
    fun `should keep explicitly provided values`() {
        val result = service.create(
            request(
                startDate = LocalDate.of(2025, 12, 1),
                autoRenew = true,
                earlyCloseInterestPercent = "50.25",
                deductFromAccount = true
            )
        )

        val expected = deposit(
            startDate = LocalDate.of(2025, 12, 1),
            autoRenew = true,
            earlyCloseInterestPercent = "50.25"
        )
        savedDeposits.map { it.normalized() } shouldBe listOf(expected.normalized())
        result.normalized() shouldBe expected.normalized()
        shouldHaveWithdrawnOnly("400.00")
    }

    @Test
    fun `should accept deposit using whole account balance`() {
        service.create(request(amount = "1000.00"))

        savedDeposits.size shouldBe 1
        shouldHaveWithdrawnOnly("1000.00")
    }

    @Test
    fun `should not save deposit when amount exceeds balance by one grosz`() {
        shouldThrow<IllegalArgumentException> { service.create(request(amount = "1000.01")) }

        savedDeposits shouldBe emptyList()
    }

    @Test
    fun `should not save deposit when withdrawal is refused despite sufficient balance read earlier`() {
        refuseWithdrawal = true

        shouldThrow<IllegalArgumentException> { service.create(request()) }

        savedDeposits shouldBe emptyList()
    }

    @Test
    fun `should not touch balance when amount is not deducted`() {
        balance = BigDecimal("100.00")

        service.create(
            request(amount = "5000.00", startDate = LocalDate.of(2025, 12, 1), deductFromAccount = false)
        )

        savedDeposits.single().amount.normalized() shouldBe "5000"
        accountWrites() shouldBe emptyList()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should reject deposit when account does not exist`(deductFromAccount: Boolean) {
        accountExists = false

        shouldThrow<IllegalArgumentException> { service.create(request(deductFromAccount = deductFromAccount)) }

        savedDeposits shouldBe emptyList()
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "   ", "\t"])
    fun `should reject blank name`(name: String) = shouldRejectWithoutWrites(request(name = name))

    @Test
    fun `should reject name longer than 100 characters`() =
        shouldRejectWithoutWrites(request(name = "a".repeat(101)))

    @Test
    fun `should accept name of 100 characters`() {
        service.create(request(name = "a".repeat(100)))

        savedDeposits.single().name shouldBe "a".repeat(100)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["0", "0.00", "-0.01", "-400.00", "0.001", "10.001", "9999999999999.991", "10000000000000.00"]
    )
    fun `should reject invalid amount`(amount: String) {
        balance = BigDecimal("99999999999999.00")

        shouldRejectWithoutWrites(request(amount = amount))
    }

    @ParameterizedTest
    @CsvSource("0.01,0.01", "10.000,10", "1E+3,1000", "9999999999999.99,9999999999999.99")
    fun `should accept valid boundary amount`(amount: String, expected: String) {
        balance = BigDecimal("9999999999999.99")

        service.create(request(amount = amount))

        savedDeposits.single().amount.normalized() shouldBe expected
        shouldHaveWithdrawnOnly(expected)
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.0001", "-1", "100.0001", "101", "5.25125"])
    fun `should reject invalid annual rate`(rate: String) = shouldRejectWithoutWrites(request(annualRate = rate))

    @ParameterizedTest
    @CsvSource("0,0", "0.0001,0.0001", "5.25120,5.2512", "99.9999,99.9999", "100.0000,100")
    fun `should accept valid boundary annual rate`(rate: String, expected: String) {
        service.create(request(annualRate = rate))

        savedDeposits.single().annualRate.normalized() shouldBe expected
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.01", "-1", "100.01", "101", "33.333"])
    fun `should reject invalid early close interest percent`(percent: String) =
        shouldRejectWithoutWrites(request(earlyCloseInterestPercent = percent))

    @ParameterizedTest
    @CsvSource("0,0", "0.01,0.01", "33.330,33.33", "99.99,99.99", "100.00,100")
    fun `should accept valid boundary early close interest percent`(percent: String, expected: String) {
        service.create(request(earlyCloseInterestPercent = percent))

        savedDeposits.single().earlyCloseInterestPercent.normalized() shouldBe expected
    }

    // Today is 2026-01-10.
    @ParameterizedTest(name = "start {0}, end {1}")
    @CsvSource(
        "2026-01-11,2026-07-10", // starts tomorrow
        "2026-01-10,2026-01-10", // ends on the start day
        "2026-01-10,2026-01-09", // ends before start
        "2025-01-10,2026-01-10", // ends today
        "2025-01-10,2026-01-09", // ended yesterday
        "2025-01-10,2025-01-10"  // both in the past, same day
    )
    fun `should reject invalid dates`(startDate: LocalDate, endDate: LocalDate) =
        shouldRejectWithoutWrites(request(startDate = startDate, endDate = endDate))

    @Test
    fun `should reject deposit ending today when start date is defaulted`() =
        shouldRejectWithoutWrites(request(startDate = null, endDate = today))

    @ParameterizedTest(name = "start {0}, end {1}")
    @CsvSource(
        "2026-01-10,2026-01-11", // one day, starts today
        "2026-01-09,2026-01-11", // started yesterday, ends tomorrow
        "2024-02-29,2028-02-29"  // leap days
    )
    fun `should accept valid boundary dates`(startDate: LocalDate, endDate: LocalDate) {
        service.create(request(startDate = startDate, endDate = endDate))

        savedDeposits.single().startDate shouldBe startDate
        savedDeposits.single().endDate shouldBe endDate
    }

    @Test
    fun `should validate request also when amount is not deducted`() =
        shouldRejectWithoutWrites(request(amount = "0", deductFromAccount = false))

    private fun shouldRejectWithoutWrites(request: CreateDepositRequest) {
        shouldThrow<IllegalArgumentException> { service.create(request) }

        savedDeposits shouldBe emptyList()
        accountWrites() shouldBe emptyList()
    }

    private fun shouldHaveWithdrawnOnly(amount: String) {
        accountWrites() shouldBe
            listOf(listOf("withdrawAvailable", accountId, BigDecimal(amount).normalized()))
    }

    /** Every account repository call except reads, as method name followed by its arguments. */
    private fun accountWrites(): List<List<Any?>> = mockingDetails(accountRepository).invocations
        .filterNot { it.method.name.startsWith("find") || it.method.name.startsWith("get") }
        .map { call ->
            listOf<Any?>(call.method.name) + call.arguments.map { if (it is BigDecimal) it.normalized() else it }
        }

    private fun account() = Account(accountId, "Main", balance, 1)

    private fun request(
        name: String = "Lokata",
        amount: String = "400.00",
        annualRate: String = "5.25",
        endDate: LocalDate = LocalDate.of(2026, 7, 10),
        startDate: LocalDate? = null,
        autoRenew: Boolean? = null,
        earlyCloseInterestPercent: String? = null,
        deductFromAccount: Boolean? = null
    ) = CreateDepositRequest(
        name = name,
        accountId = accountId,
        amount = BigDecimal(amount),
        annualRate = BigDecimal(annualRate),
        endDate = endDate,
        startDate = startDate,
        autoRenew = autoRenew,
        earlyCloseInterestPercent = earlyCloseInterestPercent?.let { BigDecimal(it) },
        deductFromAccount = deductFromAccount
    )

    private fun deposit(
        id: Long = depositId,
        startDate: LocalDate = today,
        autoRenew: Boolean = false,
        earlyCloseInterestPercent: String = "0"
    ) = Deposit(
        id = id,
        name = "Lokata",
        accountId = accountId,
        amount = BigDecimal("400.00"),
        annualRate = BigDecimal("5.25"),
        startDate = startDate,
        endDate = LocalDate.of(2026, 7, 10),
        autoRenew = autoRenew,
        earlyCloseInterestPercent = BigDecimal(earlyCloseInterestPercent)
    )

    private fun InvocationOnMock.toDeposit() = Deposit(
        id = depositId,
        name = getArgument(0),
        accountId = getArgument(1),
        amount = getArgument(2),
        annualRate = getArgument(3),
        startDate = getArgument(4),
        endDate = getArgument(5),
        autoRenew = getArgument(6),
        earlyCloseInterestPercent = getArgument(7)
    )

    // The contract does not fix the scale of values passed to the repository, so it is ignored here.
    private fun BigDecimal.normalized(): String = stripTrailingZeros().toPlainString()

    private fun Deposit.normalized() = copy(
        amount = BigDecimal(amount.normalized()),
        annualRate = BigDecimal(annualRate.normalized()),
        earlyCloseInterestPercent = BigDecimal(earlyCloseInterestPercent.normalized())
    )
}
