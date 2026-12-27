package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Bond
import com.example.demo.entity.BondMaturityRedemption
import com.example.demo.entity.BondSettlement
import com.example.demo.entity.BondType
import com.example.demo.entity.RedeemedUnits
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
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

private const val NOT_FOUND_MESSAGE = "Bond does not exist"
private const val REDEEMED_MESSAGE = "Redeemed bond cannot be deleted"
private const val BOOKED_MESSAGE = "Bond with a booked payout cannot be deleted"
private const val NO_ACCOUNT_MESSAGE = "Account does not exist"

@Tag("unit")
class BondServiceDeleteTest {

    private val accountId = 1
    private val bondId = 7L
    private val clock = FakeClockProvider("2026-12-26T00:00:00Z")

    // 10 x 99.90, bought with money from the account.
    private var bond: Bond? = testBond(BondType.TOS, "2026-12-10", "4.40;4.40;4.40", quantity = 10, price = "99.90")
    private var accountExists = true
    private var earlyRedemptions = emptyList<RedeemedUnits>()
    private var maturityRedemption: BondMaturityRedemption? = null

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findForUpdate", "findById" -> bond?.takeIf { it.id == call.getArgument<Long>(0) }
            "findRedemptions" -> earlyRedemptions
            "findMaturityRedemption" -> maturityRedemption
            "delete" -> {
                bond = null
                null
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val accountRepository = mock(AccountRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "creditMoney" -> accountExists
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val bondPayoutService = mock(BondPayoutService::class.java)

    private val service = BondService(bondRepository, accountRepository, clock, bondPayoutService)

    // Money.

    // U1: 10 x 99.90 = 999.00
    @Test
    fun `should return purchase cost to account and delete bond`() {
        service.delete(bondId)

        accountCalls() shouldBe listOf(credit("999"))
        shouldHaveDeletedBond()
    }

    @ParameterizedTest(name = "{0} x {1}")
    @CsvSource(
        "1,0.01,0.01",
        "1,100.00,100",
        "100,99.90,9990",            // U7
        "1000000,100.00,100000000"
    )
    fun `should return number of bought bonds times purchase price`(quantity: Int, price: String, returned: String) {
        bond = testBond(BondType.ROR, "2026-12-10", "4.00", quantity = quantity, price = price)

        service.delete(bondId)

        accountCalls() shouldBe listOf(credit(returned))
        shouldHaveDeletedBond()
    }

    // U2.
    @Test
    fun `should delete bond without touching account when purchase took no money`() {
        bond = bond!!.copy(deductedFromAccount = false)

        service.delete(bondId)

        accountCalls() shouldBe emptyList()
        shouldHaveDeletedBond()
    }

    // U3.
    @Test
    fun `should return money only once when bond is deleted again`() {
        service.delete(bondId)

        shouldThrow<IllegalArgumentException> { service.delete(bondId) }.message shouldBe NOT_FOUND_MESSAGE

        accountCalls() shouldBe listOf(credit("999"))
        shouldHaveDeletedBond()
    }

    // Allowed deletions.

    // U7: period 1 was paid out on the day of deletion or earlier, but nothing has been booked yet.
    @ParameterizedTest(name = "bought on {0}")
    @ValueSource(strings = ["2026-11-26", "2026-10-15"])
    fun `should delete bond whose due payout is not booked yet`(purchaseDate: String) {
        bond = testBond(BondType.ROR, purchaseDate, "4.00;4.00", price = "99.90")

        service.delete(bondId)

        accountCalls() shouldBe listOf(credit("9990"))
        shouldHaveDeletedBond()
    }

    @Test
    fun `should delete bond with history periods and missing rates`() {
        bond = testBond(BondType.ROR, "2026-06-10", "4.00", price = "99.90")
            .copy(recordedDate = LocalDate.of(2026, 12, 26))

        service.delete(bondId)

        accountCalls() shouldBe listOf(credit("9990"))
        shouldHaveDeletedBond()
    }

    // U8, D2a.
    @Test
    fun `should delete bond of deleted account when there is no money to return`() {
        accountExists = false
        bond = bond!!.copy(deductedFromAccount = false)

        service.delete(bondId)

        accountCalls() shouldBe emptyList()
        shouldHaveDeletedBond()
    }

    // Refusals.

    @Test
    fun `should refuse unknown bond`() = shouldRefuse(NOT_FOUND_MESSAGE, id = 99)

    // U4: 4 of 10 redeemed; also all of them.
    @ParameterizedTest(name = "{0} redeemed")
    @ValueSource(ints = [1, 4, 10])
    fun `should refuse bond redeemed early`(redeemed: Int) {
        earlyRedemptions = listOf(RedeemedUnits(LocalDate.of(2026, 12, 20), redeemed))

        shouldRefuse(REDEEMED_MESSAGE)
    }

    @Test
    fun `should refuse bond redeemed at maturity`() {
        maturityRedemption = atMaturity()

        shouldRefuse(REDEEMED_MESSAGE)
    }

    // U5: 100 x 100 x 4% / 12 = 33.33 gross; the amounts do not matter for the refusal.
    @ParameterizedTest(name = "period {0}")
    @ValueSource(ints = [1, 2, 12])
    fun `should refuse bond with a booked period`(number: Int) {
        bond = settled(number, "33.00", "6.27", "26.73")

        shouldRefuse(BOOKED_MESSAGE)
    }

    // U6.
    @Test
    fun `should refuse bond with a period settled for zero`() {
        bond = settled(1, "0.00", "0.00", "0.00")

        shouldRefuse(BOOKED_MESSAGE)
    }

    @Test
    fun `should refuse booked bond which took no money from account`() {
        bond = settled(1, "33.00", "6.27", "26.73").copy(deductedFromAccount = false)

        shouldRefuse(BOOKED_MESSAGE)
    }

    // U8.
    @Test
    fun `should keep bond when money cannot be returned to deleted account`() {
        accountExists = false

        shouldThrow<IllegalArgumentException> { service.delete(bondId) }.message shouldBe NO_ACCOUNT_MESSAGE

        accountCalls() shouldBe listOf(credit("999"))
        bondWrites() shouldBe emptyList()
    }

    // Order of the error table: each case breaks two rules and the earlier one is reported.

    @Test
    fun `should report redemption before booked payout`() {
        bond = settled(1, "33.00", "6.27", "26.73")
        earlyRedemptions = listOf(RedeemedUnits(LocalDate.of(2026, 12, 20), 4))

        shouldRefuse(REDEEMED_MESSAGE)
    }

    @Test
    fun `should report redemption at maturity before booked payout`() {
        bond = settled(1, "33.00", "6.27", "26.73")
        maturityRedemption = atMaturity()

        shouldRefuse(REDEEMED_MESSAGE)
    }

    @Test
    fun `should report redemption before deleted account`() {
        accountExists = false
        earlyRedemptions = listOf(RedeemedUnits(LocalDate.of(2026, 12, 20), 4))

        shouldRefuse(REDEEMED_MESSAGE)
    }

    @Test
    fun `should report booked payout before deleted account`() {
        accountExists = false
        bond = settled(1, "33.00", "6.27", "26.73")

        shouldRefuse(BOOKED_MESSAGE)
    }

    // Repositories.

    @Test
    fun `should lock bond before reading anything else`() {
        service.delete(bondId)

        mockingDetails(bondRepository).invocations.minBy { it.sequenceNumber }.method.name shouldBe "findForUpdate"
    }

    @Test
    fun `should return money before deleting bond`() {
        service.delete(bondId)

        val credit = mockingDetails(accountRepository).invocations.single { it.method.name == "creditMoney" }
        val delete = mockingDetails(bondRepository).invocations.single { it.method.name == "delete" }
        (credit.sequenceNumber < delete.sequenceNumber) shouldBe true
    }

    @Test
    fun `should not settle anything when bond is deleted`() {
        service.delete(bondId)

        mockingDetails(bondPayoutService).invocations.size shouldBe 0
    }

    // Response field.

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should show whether purchase took money from account`(deducted: Boolean) {
        val details = service.withValuation(bond!!.copy(deductedFromAccount = deducted))

        details.deductedFromAccount shouldBe deducted
    }

    private fun settled(number: Int, gross: String, tax: String, net: String): Bond {
        val ror = testBond(BondType.ROR, "2025-12-10", "4.00", price = "99.90")
        val settlement = BondSettlement(
            ror.periods[number - 1].endDate, BigDecimal(gross), BigDecimal(tax), BigDecimal(net)
        )
        return ror.copy(periods = ror.periods.map { if (it.number == number) it.copy(settlement = settlement) else it })
    }

    private fun atMaturity() = BondMaturityRedemption(
        id = 1,
        date = LocalDate.of(2026, 12, 20),
        quantity = 10,
        payout = BigDecimal("1100.00"),
        grossInterest = BigDecimal("123.00"),
        tax = BigDecimal("23.00"),
        incomeId = 3
    )

    private fun shouldRefuse(message: String, id: Long = bondId) {
        shouldThrow<IllegalArgumentException> { service.delete(id) }.message shouldBe message

        accountCalls() shouldBe emptyList()
        bondWrites() shouldBe emptyList()
    }

    private fun shouldHaveDeletedBond() {
        bondWrites() shouldBe listOf(listOf("delete", bondId))
    }

    /** Every repository call except reads, as method name followed by its arguments. */
    private fun bondWrites(): List<List<Any?>> = writes(bondRepository)

    private fun accountCalls(): List<List<Any?>> = writes(accountRepository)

    // The contract does not fix the scale of the returned amount, so it is ignored here.
    private fun writes(repository: Any): List<List<Any?>> = mockingDetails(repository).invocations
        .filterNot { it.method.name.startsWith("find") }
        .sortedBy { it.sequenceNumber }
        .map { call ->
            listOf<Any?>(call.method.name) + call.arguments.map {
                if (it is BigDecimal) BigDecimal(it.stripTrailingZeros().toPlainString()) else it
            }
        }

    private fun credit(amount: String): List<Any?> = listOf("creditMoney", accountId, BigDecimal(amount))
}
