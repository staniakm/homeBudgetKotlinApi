package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Account
import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import com.example.demo.entity.CreateBondRequest
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

private const val QUANTITY_MESSAGE = "Quantity must be a whole number between 1 and 1000000"
private const val RATE_MESSAGE = "First period rate must be between 0 and 100, with up to 4 decimal places"
private const val MARGIN_MESSAGE = "Margin must be between 0 and 100, with up to 4 decimal places"
private const val FEE_MESSAGE = "Early redemption fee must be between 0 and 100, with up to 2 decimal places"
private const val PRICE_MESSAGE =
    "Purchase price must be greater than 0 and at most 100, with up to 2 decimal places"
private const val MATURED_MESSAGE = "Bond has already matured"
private const val FUNDS_MESSAGE = "Account does not exist or has insufficient funds"

@Tag("unit")
class BondServiceTest {

    private val today = LocalDate.of(2026, 12, 26)
    private val accountId = 1
    private val bondId = 7L

    private var balance = BigDecimal("1000.00")
    private var accountExists = true
    private val savedBonds = mutableListOf<Bond>()

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "create" -> bondId.also { savedBonds += call.toBond() }
            "findById" -> savedBonds.find { it.id == call.getArgument<Long>(0) }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val accountRepository = mock(AccountRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findById" -> account().takeIf { accountExists && call.getArgument<Int>(0) == accountId }
            "findAllAccounts" -> if (accountExists) listOf(account()) else emptyList()
            "withdrawAvailable" -> withdraw(call.getArgument(0), call.getArgument(1))
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val service = BondService(bondRepository, accountRepository, FakeClockProvider("2026-12-26T00:00:00Z"))

    @Test
    fun `should return bonds in repository order`() {
        val bonds = listOf(bond(id = 5), bond(id = 2))
        `when`(bondRepository.findAll()).thenReturn(bonds)

        service.findAll() shouldBe bonds
    }

    @Test
    fun `should buy TOS bond and withdraw its nominal value`() {
        val result = service.create(
            CreateBondRequest(
                accountId = accountId,
                type = BondType.TOS,
                quantity = BigDecimal("3"),
                firstPeriodRate = BigDecimal("4.40"),
                earlyRedemptionFee = BigDecimal("1.00"),
                purchaseDate = LocalDate.of(2026, 12, 10)
            )
        )

        savedBonds.single().normalized() shouldBe bond()
        result shouldBe savedBonds.single()
        shouldHaveWithdrawnOnly("300")
        balance shouldBe BigDecimal("700.00")
    }

    @Test
    fun `should add COI bond bought today without withdrawing money`() {
        balance = BigDecimal("50.00")

        val result = service.create(
            CreateBondRequest(
                accountId = accountId,
                type = BondType.COI,
                quantity = BigDecimal("10"),
                firstPeriodRate = BigDecimal("4.75"),
                margin = BigDecimal("1.50"),
                earlyRedemptionFee = BigDecimal("2.00"),
                deductFromAccount = false
            )
        )

        savedBonds.single().normalized() shouldBe Bond(
            id = bondId,
            accountId = accountId,
            type = BondType.COI,
            series = "COI1230",
            quantity = 10,
            purchasePrice = BigDecimal("100"),
            nominalValue = BigDecimal("1000.00"),
            purchaseDate = today,
            maturityDate = LocalDate.of(2030, 12, 26),
            recordedDate = today,
            margin = BigDecimal("1.5"),
            earlyRedemptionFee = BigDecimal("2"),
            periods = listOf(
                period(1, "2026-12-26", "2027-12-26", "4.75"),
                period(2, "2027-12-26", "2028-12-26", null),
                period(3, "2028-12-26", "2029-12-26", null),
                period(4, "2029-12-26", "2030-12-26", null)
            )
        )
        result shouldBe savedBonds.single()
        accountWrites() shouldBe emptyList()
    }

    @Test
    fun `should use today and withdraw money when optional fields are missing`() {
        service.create(
            CreateBondRequest(
                accountId = accountId,
                type = BondType.OTS,
                quantity = BigDecimal("2"),
                firstPeriodRate = BigDecimal("2.50")
            )
        )

        val saved = savedBonds.single()
        saved.purchaseDate shouldBe today
        saved.maturityDate shouldBe LocalDate.of(2027, 3, 26)
        saved.series shouldBe "OTS0327"
        saved.recordedDate shouldBe today
        saved.normalized().purchasePrice shouldBe BigDecimal("100")
        saved.margin shouldBe null
        saved.earlyRedemptionFee shouldBe null
        shouldHaveWithdrawnOnly("200")
    }

    @ParameterizedTest
    @EnumSource(BondType::class)
    fun `should accept every type with its required fields`(type: BondType) {
        service.create(request(type = type))

        savedBonds.single().type shouldBe type
        shouldHaveWithdrawnOnly("300")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should record past purchase with today as recorded date`(deductFromAccount: Boolean) {
        service.create(request(purchaseDate = LocalDate.of(2025, 5, 31), deductFromAccount = deductFromAccount))

        savedBonds.single().purchaseDate shouldBe LocalDate.of(2025, 5, 31)
        savedBonds.single().recordedDate shouldBe today
        balance shouldBe BigDecimal(if (deductFromAccount) "700.00" else "1000.00")
    }

    // 3 bonds cost 300.00.
    @Test
    fun `should accept purchase using whole account balance`() {
        balance = BigDecimal("300.00")

        service.create(request())

        savedBonds.size shouldBe 1
        balance shouldBe BigDecimal("0.00")
    }

    @Test
    fun `should reject purchase when one grosz is missing`() {
        balance = BigDecimal("299.99")

        shouldFailWith(request(), FUNDS_MESSAGE)

        balance shouldBe BigDecimal("299.99")
    }

    @ParameterizedTest
    @CsvSource("true,$FUNDS_MESSAGE", "false,Account does not exist")
    fun `should reject bond when account does not exist`(deductFromAccount: Boolean, message: String) {
        accountExists = false

        shouldFailWith(request(deductFromAccount = deductFromAccount), message)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["0", "-1", "-3", "1000001", "1.5", "0.5", "0.9999", "999999.5", "1000000.5", "2147483648", "4294967299"]
    )
    fun `should reject invalid quantity`(quantity: String) =
        shouldRejectWithoutWrites(request(quantity = quantity), QUANTITY_MESSAGE)

    @ParameterizedTest(name = "quantity {0} withdraws {2}")
    @CsvSource("1,1,100", "2,2,200", "3.0,3,300", "1E+3,1000,100000", "999999,999999,99999900", "1000000,1000000,100000000")
    fun `should accept valid quantity and withdraw 100 for each bond by default`(quantity: String, saved: Int, withdrawn: String) {
        balance = BigDecimal("100000000.00")

        service.create(request(quantity = quantity))

        savedBonds.single().quantity shouldBe saved
        shouldHaveWithdrawnOnly(withdrawn)
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.0001", "-1", "100.0001", "101", "4.12345", "0.00001"])
    fun `should reject invalid first period rate`(rate: String) =
        shouldRejectWithoutWrites(request(firstPeriodRate = rate), RATE_MESSAGE)

    @ParameterizedTest
    @CsvSource("0,0", "0.0001,0.0001", "4.1234,4.1234", "99.9999,99.9999", "100,100")
    fun `should accept valid boundary first period rate`(rate: String, expected: String) {
        service.create(request(firstPeriodRate = rate))

        savedBonds.single().normalized().periods.map { it.annualRate } shouldBe List(3) { BigDecimal(expected) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.0001", "-1", "100.0001", "101", "1.12345", "0.00001"])
    fun `should reject invalid margin`(margin: String) =
        shouldRejectWithoutWrites(request(type = BondType.EDO, margin = margin), MARGIN_MESSAGE)

    @ParameterizedTest
    @CsvSource("0,0", "0.0001,0.0001", "1.1234,1.1234", "99.9999,99.9999", "100,100")
    fun `should accept valid boundary margin`(margin: String, expected: String) {
        service.create(request(type = BondType.EDO, margin = margin))

        savedBonds.single().normalized().margin shouldBe BigDecimal(expected)
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["ROR", "DOR", "COI", "EDO", "ROS", "ROD"])
    fun `should accept zero margin for variable rate bond`(type: BondType) {
        service.create(request(type = type, margin = "0"))

        savedBonds.single().normalized().margin shouldBe BigDecimal("0")
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["ROR", "DOR", "COI", "EDO", "ROS", "ROD"])
    fun `should require margin for variable rate bond`(type: BondType) =
        shouldRejectWithoutWrites(request(type = type, margin = null), "Margin is required for $type")

    @ParameterizedTest
    @CsvSource("OTS,1.50", "OTS,0", "TOS,1.50", "TOS,0")
    fun `should not allow margin for fixed rate bond`(type: BondType, margin: String) =
        shouldRejectWithoutWrites(request(type = type, margin = margin), "Margin is not allowed for $type")

    @ParameterizedTest
    @ValueSource(strings = ["-0.01", "-1", "100.01", "101", "1.005", "0.001"])
    fun `should reject invalid early redemption fee`(fee: String) =
        shouldRejectWithoutWrites(request(earlyRedemptionFee = fee), FEE_MESSAGE)

    @ParameterizedTest
    @CsvSource("0,0", "0.01,0.01", "0.70,0.7", "99.99,99.99", "100.00,100")
    fun `should accept valid boundary early redemption fee`(fee: String, expected: String) {
        service.create(request(earlyRedemptionFee = fee))

        savedBonds.single().normalized().earlyRedemptionFee shouldBe BigDecimal(expected)
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["ROR", "DOR", "TOS", "COI", "EDO", "ROS", "ROD"])
    fun `should require early redemption fee for every type except OTS`(type: BondType) =
        shouldRejectWithoutWrites(
            request(type = type, earlyRedemptionFee = null),
            "Early redemption fee is required for $type"
        )

    @ParameterizedTest
    @ValueSource(strings = ["1.00", "0"])
    fun `should not allow early redemption fee for OTS`(fee: String) =
        shouldRejectWithoutWrites(
            request(type = BondType.OTS, earlyRedemptionFee = fee),
            "Early redemption fee is not allowed for OTS"
        )

    @Test
    fun `should withdraw purchase price instead of nominal value`() {
        balance = BigDecimal("5000.00")

        service.create(request(quantity = "50", purchasePrice = "99.90"))

        savedBonds.single().normalized().purchasePrice shouldBe BigDecimal("99.9")
        shouldHaveWithdrawnOnly("4995") // 50 x 99.90
        balance shouldBe BigDecimal("5.00")
    }

    // 3 x 99.90 = 299.70
    @Test
    fun `should accept discounted purchase using whole account balance`() {
        balance = BigDecimal("299.70")

        service.create(request(purchasePrice = "99.90"))

        savedBonds.size shouldBe 1
        balance shouldBe BigDecimal("0.00")
    }

    @Test
    fun `should reject discounted purchase when one grosz is missing`() {
        balance = BigDecimal("299.69")

        shouldFailWith(request(purchasePrice = "99.90"), FUNDS_MESSAGE)

        balance shouldBe BigDecimal("299.69")
    }

    @Test
    fun `should only store purchase price when money is not deducted`() {
        service.create(request(purchasePrice = "99.90", deductFromAccount = false))

        savedBonds.single().normalized().purchasePrice shouldBe BigDecimal("99.9")
        accountWrites() shouldBe emptyList()
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "0.00", "-0.01", "-1", "-99.90", "100.01", "101", "99.905", "0.001"])
    fun `should reject invalid purchase price`(price: String) =
        shouldRejectWithoutWrites(request(purchasePrice = price), PRICE_MESSAGE)

    @ParameterizedTest(name = "3 bonds at {0} cost {2}")
    @CsvSource("0.01,0.01,0.03", "99.99,99.99,299.97", "100,100,300", "100.00,100,300")
    fun `should accept valid boundary purchase price`(price: String, saved: String, withdrawn: String) {
        service.create(request(purchasePrice = price))

        savedBonds.single().normalized().purchasePrice shouldBe BigDecimal(saved)
        shouldHaveWithdrawnOnly(withdrawn)
    }

    @Test
    fun `should reject purchase date of tomorrow`() =
        shouldRejectWithoutWrites(
            request(purchaseDate = LocalDate.of(2026, 12, 27)),
            "Purchase date cannot be in the future"
        )

    // Today is 2026-12-26.
    @ParameterizedTest(name = "{0} bought {1}")
    @CsvSource(
        "OTS,2026-09-25", // matured yesterday
        "OTS,2026-09-26", // matures today
        "ROR,2025-12-25",
        "ROR,2025-12-26",
        "TOS,2023-12-25",
        "TOS,2023-12-26",
        "ROD,2014-12-26"
    )
    fun `should reject bond which matured yesterday or matures today`(type: BondType, purchaseDate: LocalDate) =
        shouldRejectWithoutWrites(request(type = type, purchaseDate = purchaseDate), MATURED_MESSAGE)

    @ParameterizedTest(name = "{0} bought {1}")
    @CsvSource("OTS,2026-09-27", "ROR,2025-12-27", "TOS,2023-12-27", "ROD,2014-12-27")
    fun `should accept bond which matures tomorrow`(type: BondType, purchaseDate: LocalDate) {
        service.create(request(type = type, purchaseDate = purchaseDate))

        savedBonds.single().maturityDate shouldBe LocalDate.of(2026, 12, 27)
    }

    /** The request itself is invalid, so it is rejected the same way whether or not money is to be withdrawn. */
    private fun shouldRejectWithoutWrites(request: CreateBondRequest, message: String) {
        balance = BigDecimal("999999999999.00")

        listOf(true, false).forEach { deductFromAccount ->
            shouldFailWith(request.copy(deductFromAccount = deductFromAccount), message)
        }

        balance shouldBe BigDecimal("999999999999.00")
        accountWrites() shouldBe emptyList()
    }

    private fun shouldFailWith(request: CreateBondRequest, message: String) {
        shouldThrow<IllegalArgumentException> { service.create(request) }.message shouldBe message

        savedBonds shouldBe emptyList()
    }

    private fun shouldHaveWithdrawnOnly(amount: String) {
        accountWrites() shouldBe listOf(listOf("withdrawAvailable", accountId, BigDecimal(amount)))
    }

    /** Every account repository call except reads, as method name followed by its arguments. */
    private fun accountWrites(): List<List<Any?>> = mockingDetails(accountRepository).invocations
        .filterNot { it.method.name.startsWith("find") || it.method.name.startsWith("get") }
        .map { call ->
            listOf<Any?>(call.method.name) + call.arguments.map { if (it is BigDecimal) it.normalized() else it }
        }

    private fun withdraw(id: Int, amount: BigDecimal): Boolean {
        val accepted = accountExists && id == accountId && amount <= balance
        if (accepted) balance = (balance - amount).setScale(2)
        return accepted
    }

    private fun account() = Account(accountId, "Main", balance, 1)

    /** Three bonds with all fields the type requires and none it forbids. */
    private fun request(
        type: BondType = BondType.TOS,
        quantity: String = "3",
        firstPeriodRate: String = "4.40",
        margin: String? = if (type == BondType.OTS || type == BondType.TOS) null else "1.50",
        earlyRedemptionFee: String? = if (type == BondType.OTS) null else "1.00",
        purchasePrice: String? = null,
        purchaseDate: LocalDate? = null,
        deductFromAccount: Boolean? = null
    ) = CreateBondRequest(
        accountId = accountId,
        type = type,
        quantity = BigDecimal(quantity),
        firstPeriodRate = BigDecimal(firstPeriodRate),
        margin = margin?.let { BigDecimal(it) },
        earlyRedemptionFee = earlyRedemptionFee?.let { BigDecimal(it) },
        purchasePrice = purchasePrice?.let { BigDecimal(it) },
        purchaseDate = purchaseDate,
        deductFromAccount = deductFromAccount
    )

    /** The TOS bond from the first example of the contract. */
    private fun bond(id: Long = bondId) = Bond(
        id = id,
        accountId = accountId,
        type = BondType.TOS,
        series = "TOS1229",
        quantity = 3,
        purchasePrice = BigDecimal("100"),
        nominalValue = BigDecimal("300.00"),
        purchaseDate = LocalDate.of(2026, 12, 10),
        maturityDate = LocalDate.of(2029, 12, 10),
        recordedDate = today,
        margin = null,
        earlyRedemptionFee = BigDecimal("1"),
        periods = listOf(
            period(1, "2026-12-10", "2027-12-10", "4.4"),
            period(2, "2027-12-10", "2028-12-10", "4.4"),
            period(3, "2028-12-10", "2029-12-10", "4.4")
        )
    )

    private fun period(number: Int, start: String, end: String, rate: String?) =
        BondPeriod(number, LocalDate.parse(start), LocalDate.parse(end), rate?.let { BigDecimal(it) })

    // The nominal value is not passed to the repository; a real one derives it from the quantity.
    private fun InvocationOnMock.toBond() = Bond(
        id = bondId,
        accountId = getArgument(0),
        type = getArgument(1),
        series = getArgument(2),
        quantity = getArgument(3),
        purchasePrice = getArgument(4),
        nominalValue = BigDecimal("${getArgument<Int>(3)}00.00"),
        purchaseDate = getArgument(5),
        maturityDate = getArgument(6),
        recordedDate = getArgument(7),
        margin = getArgument(8),
        earlyRedemptionFee = getArgument(9),
        periods = getArgument(10)
    )

    // The contract does not fix the scale of values passed to the repository, so it is ignored here.
    private fun BigDecimal.normalized() = BigDecimal(stripTrailingZeros().toPlainString())

    private fun Bond.normalized() = copy(
        purchasePrice = purchasePrice.normalized(),
        margin = margin?.normalized(),
        earlyRedemptionFee = earlyRedemptionFee?.normalized(),
        periods = periods.map { it.copy(annualRate = it.annualRate?.normalized()) }
    )
}
