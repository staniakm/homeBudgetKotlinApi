package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Account
import com.example.demo.entity.Bond
import com.example.demo.entity.BondDetails
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondRate
import com.example.demo.entity.BondRedemption
import com.example.demo.entity.BondSettlement
import com.example.demo.entity.BondType
import com.example.demo.entity.BondValuation
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.RedeemedUnits
import com.example.demo.entity.UpdateBondRatesRequest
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
private const val UPDATED_RATE_MESSAGE = "Annual rate must be between 0 and 100, with up to 4 decimal places"
private const val DUPLICATE_MESSAGE = "Each period can be given only once"
private const val FUNDS_MESSAGE = "Account does not exist or has insufficient funds"

@Tag("unit")
class BondServiceTest {

    private val today = LocalDate.of(2026, 12, 26)
    private val accountId = 1
    private val bondId = 7L

    private var balance = BigDecimal("1000.00")
    private var accountExists = true
    private var earlyRedemptions = emptyList<RedeemedUnits>()
    private var correctionFailure: RuntimeException? = null
    private val corrections = mutableListOf<Long>()
    private val savedBonds = mutableListOf<Bond>()
    private val savedDeductions = mutableListOf<Boolean>()
    private val clock = FakeClockProvider("2026-12-26T00:00:00Z")

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "create" -> bondId.also {
                savedBonds += call.toBond()
                savedDeductions += call.getArgument<Boolean>(10)
            }
            "findById" -> savedBonds.find { it.id == call.getArgument<Long>(0) }
            "findForUpdate" -> savedBonds.find { it.id == call.getArgument<Long>(0) }
            "findRedemptions" -> earlyRedemptions
            "updateRate" -> updateSavedRate(call.getArgument(0), call.getArgument(1), call.getArgument(2))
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

    private val bondPayoutService = mock(BondPayoutService::class.java, Answer<Any?> { call ->
        if (call.method.name == "correct") {
            corrections += call.getArgument<Long>(0)
            // The rates are already saved, but the response has not been read yet.
            mockingDetails(bondRepository).invocations.last { it.method.name in setOf("updateRate", "findById") }
                .method.name shouldBe "updateRate"
            correctionFailure?.let { throw it }
        }
        null
    })

    private val service = BondService(bondRepository, accountRepository, clock, bondPayoutService)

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
            ),
            deductedFromAccount = false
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

    @ParameterizedTest
    @CsvSource("true,true", "false,false", ",true")
    fun `should save whether money was deducted from account`(deductFromAccount: Boolean?, saved: Boolean) {
        service.create(request(deductFromAccount = deductFromAccount))

        savedDeductions shouldBe listOf(saved)
    }

    // Example D of the step 2 contract.
    @Test
    fun `should add valuation for the date from the clock and copy all fields`() {
        val periods = listOf(
            period(1, "2024-08-20", "2025-08-20", "6.80"),
            period(2, "2025-08-20", "2026-08-20", "6.20"),
            period(3, "2026-08-20", "2027-08-20", "4.90"),
            period(4, "2027-08-20", "2028-08-20", null),
            period(5, "2028-08-20", "2029-08-20", null),
            period(6, "2029-08-20", "2030-08-20", null),
            period(7, "2030-08-20", "2031-08-20", null),
            period(8, "2031-08-20", "2032-08-20", null),
            period(9, "2032-08-20", "2033-08-20", null),
            period(10, "2033-08-20", "2034-08-20", null)
        )
        val edo = Bond(
            id = 9,
            accountId = 4,
            type = BondType.EDO,
            series = "EDO0834",
            quantity = 50,
            purchasePrice = BigDecimal("99.90"),
            nominalValue = BigDecimal("5000.00"),
            purchaseDate = LocalDate.of(2024, 8, 20),
            maturityDate = LocalDate.of(2034, 8, 20),
            recordedDate = LocalDate.of(2026, 12, 1),
            margin = BigDecimal("1.50"),
            earlyRedemptionFee = BigDecimal("2.00"),
            periods = periods,
            deductedFromAccount = true
        )

        service.withValuation(edo) shouldBe BondDetails(
            id = 9,
            accountId = 4,
            type = BondType.EDO,
            series = "EDO0834",
            quantity = 50,
            purchasePrice = BigDecimal("99.90"),
            nominalValue = BigDecimal("5000.00"),
            purchaseDate = LocalDate.of(2024, 8, 20),
            maturityDate = LocalDate.of(2034, 8, 20),
            recordedDate = LocalDate.of(2026, 12, 1),
            margin = BigDecimal("1.50"),
            earlyRedemptionFee = BigDecimal("2.00"),
            periods = periods,
            valuation = BondValuation(
                date = today,
                accruedInterest = BigDecimal("768.50"),
                currentValue = BigDecimal("5768.50"),
                estimated = false,
                ifRedeemedToday = BondRedemption(
                    available = true,
                    deduction = BigDecimal("100.00"),
                    grossProfit = BigDecimal("673.50"),
                    tax = BigDecimal("127.97"),
                    netProfit = BigDecimal("545.53"),
                    payout = BigDecimal("5540.53")
                )
            ),
            missingRates = emptyList(),
            maturityPaymentDate = LocalDate.of(2034, 8, 21), // the bond matures on Sunday
            deductedFromAccount = true
        )
        mockingDetails(bondRepository).invocations.filterNot { it.method.name.startsWith("find") }.size shouldBe 0
    }

    // Example 1 of the step 3 contract: 50 bought, 20 of them redeemed.
    @Test
    fun `should value only remaining bonds`() {
        val edo = bond().copy(
            type = BondType.EDO,
            quantity = 30,
            purchasePrice = BigDecimal("99.90"),
            nominalValue = BigDecimal("3000.00"),
            purchaseDate = LocalDate.of(2024, 8, 20),
            maturityDate = LocalDate.of(2034, 8, 20),
            margin = BigDecimal("1.50"),
            earlyRedemptionFee = BigDecimal("2.00"),
            periods = (1..10).map { number ->
                BondPeriod(
                    number = number,
                    startDate = LocalDate.of(2023 + number, 8, 20),
                    endDate = LocalDate.of(2024 + number, 8, 20),
                    annualRate = listOf("6.80", "6.20", "4.90").getOrNull(number - 1)?.let { BigDecimal(it) }
                )
            },
            purchasedQuantity = 50
        )

        val details = service.withValuation(edo)

        details.quantity shouldBe 30
        details.nominalValue shouldBe BigDecimal("3000.00")
        details.purchasedQuantity shouldBe 50
        details.valuation shouldBe BondValuation(
            date = today,
            accruedInterest = BigDecimal("461.10"), // 30 x 15.37
            currentValue = BigDecimal("3461.10"),
            estimated = false,
            ifRedeemedToday = BondRedemption(
                available = true,
                deduction = BigDecimal("60.00"),
                grossProfit = BigDecimal("404.10"), // 30 x (115.37 - 2.00 - 99.90)
                tax = BigDecimal("76.78"),          // 76.779
                netProfit = BigDecimal("327.32"),
                payout = BigDecimal("3324.32")
            )
        )
    }

    // Periods of the ROR bond end on the 15th day of each month.
    @Test
    fun `should add payment dates to periods of bond paying interest out`() {
        val ror = ror()

        val details = service.withValuation(ror)

        details.periods.map { it.paymentDate } shouldBe listOf(
            "2026-11-16", // Sunday
            "2026-12-15", "2027-01-15", "2027-02-15", "2027-03-15", "2027-04-15",
            "2027-05-17", // Saturday
            "2027-06-15", "2027-07-15",
            "2027-08-16", // Sunday and a holiday
            "2027-09-15", "2027-10-15"
        ).map { LocalDate.parse(it) }
        details.periods.map { it.copy(paymentDate = null) } shouldBe ror.periods
    }

    @Test
    fun `should not add payment dates to periods of bond paying interest at redemption`() {
        service.withValuation(bond()).periods shouldBe bond().periods
        bond().periods.map { it.paymentDate } shouldBe List(3) { null }
    }

    // Period 2 was paid on 2026-12-15, but its rate is missing.
    @Test
    fun `should report missing rates needed by bonds not redeemed before payment`() {
        val ror = ror().copy(recordedDate = LocalDate.of(2026, 10, 15))
        service.withValuation(ror).missingRates shouldBe listOf(2)
        service.withValuation(ror).maturityPaymentDate shouldBe LocalDate.of(2027, 10, 15)

        earlyRedemptions = listOf(RedeemedUnits(LocalDate.of(2026, 12, 15), 3))

        service.withValuation(ror).missingRates shouldBe emptyList()
    }

    @Test
    fun `should value closed bond at zero`() {
        val closed = ror().copy(quantity = 0, nominalValue = BigDecimal("0.00"))

        val valuation = service.withValuation(closed).valuation

        valuation.accruedInterest shouldBe BigDecimal("0.00")
        valuation.currentValue shouldBe BigDecimal("0.00")
        valuation.ifRedeemedToday shouldBe null
    }

    @Test
    fun `should recalculate valuation when the clock moves`() {
        // 3 x 100 at 4.40% bought on 2026-12-10: 16 days give 0.193 for one bond, a whole year 4.40
        service.withValuation(bond()).valuation.accruedInterest shouldBe BigDecimal("0.57")

        clock.setTime("2027-12-10T00:00:00Z")

        val valuation = service.withValuation(bond()).valuation
        valuation.date shouldBe LocalDate.of(2027, 12, 10)
        valuation.accruedInterest shouldBe BigDecimal("13.20")
    }

    @Test
    fun `should update rates of several periods and return updated bond`() {
        savedBonds += ror()

        val result = service.updateRates(bondId, rates(3 to "3.75", 2 to "4.10", 4 to "3.5025"))

        rateUpdates().toSet() shouldBe setOf(
            listOf(bondId, 2, BigDecimal("4.1")),
            listOf(bondId, 3, BigDecimal("3.75")),
            listOf(bondId, 4, BigDecimal("3.5025"))
        )
        rateUpdates().size shouldBe 3
        result shouldBe savedBonds.single()
        result.normalized().periods.map { it.annualRate } shouldBe
            listOf("4", "4.1", "3.75", "3.5025").map { BigDecimal(it) } + List(8) { null }
        accountWrites() shouldBe emptyList()
        corrections shouldBe listOf(bondId)
    }

    @Test
    fun `should correct rate entered earlier`() {
        savedBonds += ror()
        service.updateRates(bondId, rates(2 to "4.10"))

        val result = service.updateRates(bondId, rates(2 to "4.20"))

        result.normalized().periods[1].annualRate shouldBe BigDecimal("4.2")
    }

    // The margin is 1.50.
    @ParameterizedTest(name = "period {0}, rate {1}")
    @CsvSource(
        "1,4.25,4.25", "1,1.49,1.49", "1,0,0", "1,0.0001,0.0001", "1,99.9999,99.9999", "1,100,100", // period 1 may be below margin
        "2,1.50,1.5", "2,1.5001,1.5001", "2,100,100"
    )
    fun `should accept valid boundary rate`(number: Int, rate: String, saved: String) {
        savedBonds += ror()

        service.updateRates(bondId, rates(number to rate))

        rateUpdates() shouldBe listOf(listOf(bondId, number, BigDecimal(saved)))
    }

    @Test
    fun `should accept zero rate of later period when margin is zero`() {
        savedBonds += ror().copy(margin = BigDecimal("0"))

        service.updateRates(bondId, rates(2 to "0"))

        rateUpdates() shouldBe listOf(listOf(bondId, 2, BigDecimal("0")))
    }

    @Test
    fun `should reject empty list of rates`() {
        savedBonds += ror()

        shouldRejectRates("At least one rate is required", rates())
    }

    @Test
    fun `should reject period given twice`() {
        savedBonds += ror()

        shouldRejectRates(DUPLICATE_MESSAGE, rates(2 to "4.10", 2 to "4.20"))
        shouldRejectRates(DUPLICATE_MESSAGE, rates(2 to "4.10", 2 to "4.10"))
        shouldRejectRates(DUPLICATE_MESSAGE, rates(2 to "4.10", 3 to "3.75", 2 to "4.20"))
    }

    // Period 1, so that a negative rate does not also break the margin rule.
    @ParameterizedTest
    @ValueSource(strings = ["-0.0001", "-1", "100.0001", "101", "4.12345", "0.00001"])
    fun `should reject invalid rate`(rate: String) = shouldRejectWholeRequest(UPDATED_RATE_MESSAGE, 1, rate)

    @ParameterizedTest
    @ValueSource(ints = [-1, 0, 13, 100])
    fun `should reject period which does not exist`(number: Int) =
        shouldRejectWholeRequest("Period $number does not exist", number, "4.10")

    @ParameterizedTest
    @CsvSource("2,1.4999", "2,0", "4,1.49")
    fun `should reject rate of later period lower than margin`(number: Int, rate: String) =
        shouldRejectWholeRequest("Rate of period $number cannot be lower than the margin", number, rate)

    // Today is 2026-12-26: period 4 starts on 2027-01-15 and period 5 on 2027-02-15.
    @ParameterizedTest
    @ValueSource(ints = [5, 12])
    fun `should reject rate of period which is not known yet`(number: Int) =
        shouldRejectWholeRequest("Rate of period $number is not known yet", number, "4.10")

    @ParameterizedTest(name = "on {0} period may start until {1}")
    @CsvSource(
        "2026-12-01,2027-01-31,2027-02-01",
        "2026-12-26,2027-01-31,2027-02-01",
        "2026-12-31,2027-01-31,2027-02-01",
        "2026-11-30,2026-12-31,2027-01-01",
        "2027-01-01,2027-02-28,2027-03-01",
        "2027-01-31,2027-02-28,2027-03-01", // the next month is shorter
        "2028-01-31,2028-02-29,2028-03-01",
        "2027-02-28,2027-03-31,2027-04-01"  // the next month is longer
    )
    fun `should accept rate of period starting by the last day of next month`(
        date: LocalDate, lastAllowed: LocalDate, firstRejected: LocalDate
    ) {
        clock.setTime("${date}T00:00:00Z")
        savedBonds += coiWithSecondPeriodFrom(firstRejected)
        shouldRejectRates("Rate of period 2 is not known yet", rates(2 to "4.10"))

        savedBonds.clear()
        savedBonds += coiWithSecondPeriodFrom(lastAllowed)
        service.updateRates(bondId, rates(2 to "4.10"))

        rateUpdates() shouldBe listOf(listOf(bondId, 2, BigDecimal("4.1")))
    }

    @Test
    fun `should reject rates of unknown bond`() = shouldRejectRates("Bond does not exist", rates(2 to "4.10"))

    @Test
    fun `should accept rates of closed bond`() {
        savedBonds += ror().copy(quantity = 0, nominalValue = BigDecimal("0.00"))

        service.updateRates(bondId, rates(2 to "4.10"))

        rateUpdates() shouldBe listOf(listOf(bondId, 2, BigDecimal("4.1")))
        corrections shouldBe listOf(bondId)
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["OTS", "TOS"])
    fun `should reject rates of fixed rate bond`(type: BondType) {
        service.create(request(type = type))

        shouldRejectRates("Rates cannot be changed for $type", rates(1 to "4.10"))
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["ROR", "DOR", "COI", "EDO", "ROS", "ROD"])
    fun `should update rate of every variable rate type`(type: BondType) {
        service.create(request(type = type))

        service.updateRates(bondId, rates(1 to "4.10"))

        rateUpdates() shouldBe listOf(listOf(bondId, 1, BigDecimal("4.1")))
    }

    @Test
    fun `should accept rate of settled period`() {
        val settlement = BondSettlement(
            LocalDate.of(2026, 11, 16), BigDecimal("0.99"), BigDecimal("0.19"), BigDecimal("0.80")
        )
        savedBonds += ror().let { ror ->
            ror.copy(periods = ror.periods.map { if (it.number == 1) it.copy(settlement = settlement) else it })
        }

        service.updateRates(bondId, rates(1 to "4.20"))

        rateUpdates() shouldBe listOf(listOf(bondId, 1, BigDecimal("4.2")))
        corrections shouldBe listOf(bondId)
    }

    @Test
    fun `should fail when payouts cannot be corrected after rate change`() {
        savedBonds += ror()
        correctionFailure = IllegalArgumentException("Account does not exist")

        shouldThrow<IllegalArgumentException> { service.updateRates(bondId, rates(2 to "4.10")) }.message shouldBe
            "Account does not exist"
    }

    /** One invalid rate rejects the request also when a valid one stands before or after it. */
    private fun shouldRejectWholeRequest(message: String, number: Int, rate: String) {
        savedBonds += ror()

        shouldRejectRates(message, rates(number to rate))
        shouldRejectRates(message, rates(3 to "3.75", number to rate))
        shouldRejectRates(message, rates(number to rate, 3 to "3.75"))
    }

    private fun shouldRejectRates(message: String, request: UpdateBondRatesRequest) {
        val before = savedBonds.toList()

        shouldThrow<IllegalArgumentException> { service.updateRates(bondId, request) }.message shouldBe message

        rateUpdates() shouldBe emptyList()
        savedBonds shouldBe before
        corrections shouldBe emptyList()
    }

    private fun rateUpdates(): List<List<Any?>> = mockingDetails(bondRepository).invocations
        .filter { it.method.name == "updateRate" }
        .map { call -> call.arguments.map { if (it is BigDecimal) it.normalized() else it } }

    private fun updateSavedRate(id: Long, number: Int, rate: BigDecimal): Boolean {
        savedBonds.replaceAll { bond ->
            if (bond.id != id) bond
            else bond.copy(periods = bond.periods.map { if (it.number == number) it.copy(annualRate = rate) else it })
        }
        return true
    }

    private fun rates(vararg rates: Pair<Int, String>) =
        UpdateBondRatesRequest(rates.map { (number, rate) -> BondRate(number, BigDecimal(rate)) })

    /** Bought on 2026-10-15 with margin 1.50; only the rate of period 1 is known. */
    private fun ror(): Bond {
        val start = LocalDate.of(2026, 10, 15)
        return bond().copy(
            type = BondType.ROR,
            series = "ROR1027",
            purchaseDate = start,
            maturityDate = LocalDate.of(2027, 10, 15),
            margin = BigDecimal("1.50"),
            periods = (1..12).map { number ->
                BondPeriod(
                    number = number,
                    startDate = start.plusMonths(number - 1L),
                    endDate = start.plusMonths(number.toLong()),
                    annualRate = if (number == 1) BigDecimal("4.00") else null
                )
            }
        )
    }

    private fun coiWithSecondPeriodFrom(start: LocalDate) = bond().copy(
        type = BondType.COI,
        purchaseDate = start.minusYears(1),
        maturityDate = start.plusYears(3),
        margin = BigDecimal("1.50"),
        periods = listOf(
            BondPeriod(1, start.minusYears(1), start, BigDecimal("6.00")),
            BondPeriod(2, start, start.plusYears(1), null),
            BondPeriod(3, start.plusYears(1), start.plusYears(2), null),
            BondPeriod(4, start.plusYears(2), start.plusYears(3), null)
        )
    )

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
        ),
        deductedFromAccount = true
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
        periods = getArgument(11),
        deductedFromAccount = getArgument(10)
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
