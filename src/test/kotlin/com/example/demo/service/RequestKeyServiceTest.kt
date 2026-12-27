package com.example.demo.service

import com.example.demo.entity.BondType
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.Deposit
import com.example.demo.entity.RedeemBondRequest
import com.example.demo.entity.RequestOperation
import com.example.demo.entity.SavedRequest
import com.example.demo.repository.RequestKeyRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

private const val KEY = "0f8b6c1e-2a47-4d19-9c3b-7e5a1d204f6a"
private const val FORMAT_MESSAGE = "Idempotency-Key must have 16 to 100 letters, digits, hyphens or underscores"
private const val DIFFERENT_MESSAGE = "Idempotency-Key was already used for a different request"
private const val DELETED_MESSAGE = "The item saved with this Idempotency-Key was deleted"

@Tag("unit")
class RequestKeyServiceTest {

    private val depositRequest = CreateDepositRequest(
        name = "Lokata",
        accountId = 1,
        amount = BigDecimal("1000.00"),
        annualRate = BigDecimal("5"),
        endDate = LocalDate.of(2027, 12, 26)
    )
    private val bondRequest = CreateBondRequest(
        accountId = 1,
        type = BondType.TOS,
        quantity = BigDecimal("10"),
        firstPeriodRate = BigDecimal("4.40"),
        earlyRedemptionFee = BigDecimal("1.00"),
        purchasePrice = BigDecimal("99.90")
    )
    private val redeemRequest = RedeemBondRequest(quantity = BigDecimal("4"), price = BigDecimal("100.00"))
    private val bondId = 7L

    private val deposit = Deposit(
        11, "Lokata", 1, BigDecimal("1000.00"), BigDecimal("5"), LocalDate.of(2026, 12, 26),
        LocalDate.of(2027, 12, 26), false, BigDecimal("0")
    )
    private val bond = testBond(BondType.TOS, "2026-12-10", "4.40;4.40;4.40", quantity = 10, price = "99.90")
    private val closedBond = ClosedBond(
        redemptionId = 31,
        id = bondId,
        accountId = 1,
        type = bond.type,
        series = bond.series,
        quantity = 4,
        nominalValue = BigDecimal("400.00"),
        purchasedQuantity = 10,
        purchasePrice = bond.purchasePrice,
        purchaseDate = bond.purchaseDate,
        maturityDate = bond.maturityDate,
        recordedDate = bond.recordedDate,
        margin = null,
        earlyRedemptionFee = bond.earlyRedemptionFee,
        periods = bond.periods,
        redemptionDate = LocalDate.of(2026, 12, 26),
        price = BigDecimal("100.00"),
        payout = BigDecimal("400.00"),
        netProfit = BigDecimal("0.40"),
        grossInterest = null,
        tax = null
    )

    private var reserved = true
    private var saved: SavedRequest? = null
    private var completed = true
    private var itemExists = true
    private var failure: RuntimeException? = null

    // All calls of the three mocks, in order: method name and arguments.
    private val calls = mutableListOf<List<Any?>>()

    private fun <T> recording(type: Class<T>, answer: (String) -> Any?): T = mock(type, Answer<Any?> { call ->
        calls.add(listOf<Any?>(call.method.name) + call.arguments)
        answer(call.method.name) ?: if (call.method.name.startsWith("find")) null else RETURNS_DEFAULTS.answer(call)
    })

    private val requestKeyRepository = recording(RequestKeyRepository::class.java) {
        when (it) {
            "reserve" -> reserved
            "find" -> saved
            "complete" -> completed
            else -> null
        }
    }

    private val depositService = recording(DepositService::class.java) {
        when (it) {
            "create" -> failure?.let { error -> throw error } ?: deposit
            "findById" -> deposit.takeIf { itemExists }
            else -> null
        }
    }

    private val bondService = recording(BondService::class.java) {
        when (it) {
            "create" -> failure?.let { error -> throw error } ?: bond
            "redeem" -> failure?.let { error -> throw error } ?: closedBond
            "findById" -> bond.takeIf { itemExists }
            "findRedemption" -> closedBond.takeIf { itemExists }
            else -> null
        }
    }

    private val service = RequestKeyService(requestKeyRepository, depositService, bondService)

    /** One of the three protected operations with the calls and results expected for it. */
    private inner class Case(
        val run: (String?) -> Any,
        val hash: () -> String,
        val write: List<Any?>,
        val read: List<Any?>,
        val result: Any,
        val objectId: Long
    )

    private fun case(operation: RequestOperation) = when (operation) {
        RequestOperation.DEPOSIT -> Case(
            { service.createDeposit(it, depositRequest) }, { RequestContent.hash(depositRequest) },
            listOf("create", depositRequest), listOf("findById", 11L), deposit, 11
        )
        RequestOperation.BOND -> Case(
            { service.createBond(it, bondRequest) }, { RequestContent.hash(bondRequest) },
            listOf("create", bondRequest), listOf("findById", bond.id), bond, bond.id
        )
        RequestOperation.BOND_REDEMPTION -> Case(
            { service.redeemBond(it, bondId, redeemRequest) }, { RequestContent.hash(bondId, redeemRequest) },
            listOf("redeem", bondId, redeemRequest), listOf("findRedemption", 31L), closedBond, 31
        )
    }

    private fun savedBefore(operation: RequestOperation, hash: String = case(operation).hash()) {
        reserved = false
        saved = SavedRequest(operation, hash, case(operation).objectId)
    }

    // Without a key.

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should only run the operation when there is no key`(operation: RequestOperation) {
        val case = case(operation)

        case.run(null) shouldBe case.result

        calls shouldBe listOf(case.write)
    }

    // First request.

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should reserve the key, run the operation and save the object id`(operation: RequestOperation) {
        val case = case(operation)

        case.run(KEY) shouldBe case.result

        calls shouldBe listOf(
            listOf("reserve", KEY, operation, case.hash()),
            case.write,
            listOf("complete", KEY, case.objectId)
        )
    }

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should fail when the object id cannot be saved`(operation: RequestOperation) {
        completed = false

        shouldThrow<RuntimeException> { case(operation).run(KEY) }
    }

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should pass on the refusal of the operation and save no object id`(operation: RequestOperation) {
        val case = case(operation)
        val refusal = IllegalArgumentException("Account does not exist or has insufficient funds")
        failure = refusal

        shouldThrow<IllegalArgumentException> { case.run(KEY) } shouldBe refusal

        calls shouldBe listOf(listOf("reserve", KEY, operation, case.hash()), case.write)
    }

    // Repeated request.

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should return the saved object without running the operation again`(operation: RequestOperation) {
        val case = case(operation)
        savedBefore(operation)

        case.run(KEY) shouldBe case.result

        calls shouldBe listOf(listOf("reserve", KEY, operation, case.hash()), listOf("find", KEY), case.read)
    }

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should refuse a key used with different content`(operation: RequestOperation) {
        savedBefore(operation, hash = "0".repeat(64))

        shouldConflict(operation, DIFFERENT_MESSAGE)
    }

    // The hash is made equal on purpose, so that only the operation differs.
    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should refuse a key used for another operation`(operation: RequestOperation) {
        val other = RequestOperation.entries[(operation.ordinal + 1) % RequestOperation.entries.size]
        reserved = false
        saved = SavedRequest(other, case(operation).hash(), case(operation).objectId)

        shouldConflict(operation, DIFFERENT_MESSAGE)
    }

    @Test
    fun `should refuse a redemption key used for another bond`() {
        savedBefore(RequestOperation.BOND_REDEMPTION)

        shouldThrow<RequestKeyConflictException> { service.redeemBond(KEY, 8L, redeemRequest) }
            .message shouldBe DIFFERENT_MESSAGE

        calls.map { it.first() } shouldBe listOf("reserve", "find")
    }

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should refuse when the saved object was deleted`(operation: RequestOperation) {
        val case = case(operation)
        savedBefore(operation)
        itemExists = false

        shouldThrow<RequestKeyConflictException> { case.run(KEY) }.message shouldBe DELETED_MESSAGE

        calls shouldBe listOf(listOf("reserve", KEY, operation, case.hash()), listOf("find", KEY), case.read)
    }

    @ParameterizedTest
    @EnumSource(RequestOperation::class)
    fun `should report different content before a deleted object`(operation: RequestOperation) {
        savedBefore(operation, hash = "0".repeat(64))
        itemExists = false

        shouldConflict(operation, DIFFERENT_MESSAGE)
    }

    // Key format.

    @ParameterizedTest
    @MethodSource("validKeys")
    fun `should accept a key of allowed length and characters unchanged`(key: String) {
        service.createDeposit(key, depositRequest)

        calls.first() shouldBe listOf(
            "reserve", key, RequestOperation.DEPOSIT, RequestContent.hash(depositRequest)
        )
        calls.last() shouldBe listOf("complete", key, 11L)
    }

    @ParameterizedTest
    @MethodSource("invalidKeys")
    fun `should refuse a badly formed key before touching anything`(key: String) {
        RequestOperation.entries.forEach { operation ->
            shouldThrow<IllegalArgumentException> { case(operation).run(key) }.message shouldBe FORMAT_MESSAGE
        }

        calls shouldBe emptyList()
    }

    private fun shouldConflict(operation: RequestOperation, message: String) {
        shouldThrow<RequestKeyConflictException> { case(operation).run(KEY) }.message shouldBe message

        calls.map { it.first() } shouldBe listOf("reserve", "find")
    }

    companion object {
        @JvmStatic
        fun validKeys() = listOf(
            "a".repeat(16), "Z".repeat(100), "abcDEF0123456789", "________________", "----------------", KEY,
            KEY.uppercase()
        )

        @JvmStatic
        fun invalidKeys() = listOf(
            "", " ", "1", "a".repeat(15), "a".repeat(101), "\"$KEY\"", "$KEY, $KEY", "$KEY,$KEY", "$KEY ",
            " $KEY", "$KEY\n", "abcdefgh ijklmnop", "abcdefgh.ijklmnop", "zażółćgęśląjaźńab"
        )
    }
}
