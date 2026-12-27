package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Account
import com.example.demo.entity.AccountIncomeRequest
import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondSettlement
import com.example.demo.entity.BondType
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.RedeemBondRequest
import com.example.demo.entity.RedeemedUnits
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate

private const val PRICE_FORMAT_MESSAGE = "Redemption price must be positive, with up to 2 decimal places"
private const val FUTURE_MESSAGE = "Redemption date cannot be in the future"
private const val NOT_ACTIVE_MESSAGE = "Bond does not exist or is already redeemed"
private const val NOT_RECORDED_MESSAGE = "Redemption date cannot be before the bond was recorded"
private const val MATURED_MESSAGE = "Bond has already matured"
private const val MISSING_RATE_MESSAGE = "Rate of period 2 is missing"
private const val NO_ACCOUNT_MESSAGE = "Account does not exist"

/** The repositories remember the redemptions, so each test may redeem several times. */
@Tag("unit")
class BondServiceRedeemTest {

    private val accountId = 1
    private val bondId = 7L
    private val clock = FakeClockProvider("2026-12-26T00:00:00Z")

    private var bond = edo()
    private var accountExists = true
    private var redeemedAtMaturity = false
    private var correctionFailure: RuntimeException? = null
    private val corrections = mutableListOf<Long>()
    private val redemptions = mutableListOf<ClosedBond>()

    // Answers are used instead of any(), which returns null and breaks non-null Kotlin parameters.
    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findForUpdate" -> remainingBond().takeIf { call.getArgument<Long>(0) == bondId }
            "findRedemptions" -> redemptions.map { RedeemedUnits(it.redemptionDate, it.quantity) }
            "createRedemption" -> saveRedemption(
                call.getArgument(1), call.getArgument(2), call.getArgument(3), call.getArgument(4)
            )
            "findClosed" -> redemptions.toList()
            "findClosedByRedemptionId" -> redemptions.find { it.redemptionId == call.getArgument<Long>(0) }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val accountRepository = mock(AccountRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findById" -> Account(accountId, "Main", BigDecimal("0.00"), 1).takeIf { accountExists }
            "creditMoney" -> accountExists
            "addIncome" -> 1
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val bondPayoutService = mock(BondPayoutService::class.java, Answer<Any?> { call ->
        if (call.method.name == "correct") {
            corrections += call.getArgument<Long>(0)
            // The redemption is already saved, but the response has not been read yet.
            mockingDetails(bondRepository).invocations.last { it.method.name in redemptionCalls }.method.name shouldBe
                "createRedemption"
            correctionFailure?.let { throw it }
        }
        null
    })

    private val redemptionCalls = setOf("createRedemption", "findClosedByRedemptionId")

    private val service = BondService(bondRepository, accountRepository, clock, bondPayoutService)

    // Money.

    @Test
    fun `should return cost and record profit as income when part of bonds is redeemed`() {
        // Example 1: 20 x 110.81 = 2216.20, cost 20 x 99.90 = 1998.00
        val result = redeem("20", "110.81")

        shouldHaveSaved("2026-12-26", 20, "110.81", "2216.2")
        accountCalls() shouldBe listOf(credit("1998"), income("218.2", "2026-12-26", "Odsetki: EDO0834"))
        result.maturityPaymentDate shouldBe LocalDate.of(2034, 8, 21) // the bond matures on Sunday
        result.copy(maturityPaymentDate = null) shouldBe redemptions.single()
        corrections shouldBe listOf(bondId)
    }

    @Test
    fun `should refuse further redemption when the rest is redeemed`() {
        // Example 2: 30 x 110.90 = 3327.00, cost 30 x 99.90 = 2997.00
        redeem("20", "110.81")
        redeem("30", "110.90")

        redemptions.map { it.quantity } shouldBe listOf(20, 30)
        accountCalls() shouldBe listOf(
            credit("1998"), income("218.2", "2026-12-26", "Odsetki: EDO0834"),
            credit("2997"), income("330", "2026-12-26", "Odsetki: EDO0834")
        )
        shouldRefuse(NOT_ACTIVE_MESSAGE, "1", "110.90")
    }

    @Test
    fun `should credit only payout and record no income for loss`() {
        // Example 3: 40 x 99.62 = 3984.80, cost 4000.00
        bond = bond(BondType.ROR, "2026-10-15", "4.00", quantity = 100)

        redeem("40", "99.62")

        shouldHaveSaved("2026-12-26", 40, "99.62", "3984.8")
        accountCalls() shouldBe listOf(credit("3984.8"))
    }

    // Bought for 99.90 each, 20 redeemed: cost 1998.00.
    @ParameterizedTest(name = "redeemed for {0}")
    @CsvSource(
        "99.89,1997.8,", // loss of 0.20
        "99.90,1998,",   // exactly zero
        "99.91,1998,0.2",
        "100.00,1998,2"  // the discount alone
    )
    fun `should record income only above purchase price`(price: String, credited: String, profit: String?) {
        redeem("20", price)

        accountCalls() shouldBe
            listOfNotNull(credit(credited), profit?.let { income(it, "2026-12-26", "Odsetki: EDO0834") })
    }

    @Test
    fun `should credit nominal price without income when bond is redeemed for the price it was bought for`() {
        bond = bond(BondType.EDO, "2024-08-20", "6.80;6.20;4.90", quantity = 50)

        redeem("20", "100.00")

        accountCalls() shouldBe listOf(credit("2000"))
    }

    @Test
    fun `should book income on redemption date`() {
        redeem("20", "110.81", "2026-12-15")

        shouldHaveSaved("2026-12-15", 20, "110.81", "2216.2")
        accountCalls() shouldBe listOf(credit("1998"), income("218.2", "2026-12-15", "Odsetki: EDO0834"))
    }

    @ParameterizedTest(name = "{0} x {1}")
    @CsvSource("20.0,110.810", "2E+1,110.8100", "20.000,1108.1E-1")
    fun `should accept other notation of the same numbers`(quantity: String, price: String) {
        redeem(quantity, price)

        shouldHaveSaved("2026-12-26", 20, "110.81", "2216.2")
        accountCalls() shouldBe listOf(credit("1998"), income("218.2", "2026-12-26", "Odsetki: EDO0834"))
    }

    // Price.

    @ParameterizedTest
    @ValueSource(
        strings = [
            "0", "0.00", "-0.01", "-110.81", "110.811", "0.001",
            "0e-999999999", "0e999999999", "1e-999999999", "-1e999999999", "-1e-999999999"
        ]
    )
    fun `should refuse price which is not positive or has more than 2 decimals`(price: String) =
        shouldRefuse(PRICE_FORMAT_MESSAGE, "20", price)

    // 115.37: 92.296 and 138.444, for any number of bonds.
    @ParameterizedTest
    @ValueSource(strings = ["0.01", "92.29", "138.45", "2216.20", "1e999999999"])
    fun `should refuse price far from bond value`(price: String) {
        shouldRefuse("Redemption price must be between 92.30 and 138.44", "20", price)
        shouldRefuse("Redemption price must be between 92.30 and 138.44", "50", price)
    }

    @ParameterizedTest
    @ValueSource(strings = ["92.30", "138.44"])
    fun `should accept boundary price`(price: String) {
        redeem("20", price)

        redemptions.single().price!!.normalized() shouldBe BigDecimal(price).normalized()
    }

    @Test
    fun `should compare price with bond value on redemption date`() {
        // 113.42 on 2026-08-20: 90.736 and 136.104
        shouldRefuse("Redemption price must be between 90.74 and 136.10", "20", "90.73", "2026-08-20")
        redeem("20", "90.74", "2026-08-20")
    }

    @Test
    fun `should allow higher price when bond value is estimated`() {
        // 100.12: 80.096 and 150.18
        bond = bond(BondType.ROR, "2026-10-15", "4.00", quantity = 100)
        shouldRefuse("Redemption price must be between 80.10 and 150.18", "2", "199.24")
        shouldRefuse("Redemption price must be between 80.10 and 150.18", "2", "150.19")
        redeem("2", "150.18")

        bond = bond(BondType.ROR, "2026-10-15", "4.00;4.00;4.00", quantity = 100)
        shouldRefuse("Redemption price must be between 80.10 and 120.14", "2", "199.24")
        shouldRefuse("Redemption price must be between 80.10 and 120.14", "2", "120.15")
    }

    // Quantity.

    @ParameterizedTest
    @ValueSource(
        strings = [
            "0", "-1", "51", "1.5", "0.5", "49.9", "2147483648", "4294967297",
            "0e-999999999", "0e999999999", "1e999999999", "1e-999999999", "-1e999999999"
        ]
    )
    fun `should refuse invalid quantity`(quantity: String) =
        shouldRefuse("Quantity must be a whole number between 1 and 50", quantity, "110.81")

    @Test
    fun `should limit quantity to remaining bonds`() {
        redeem("20", "110.81")

        shouldRefuse("Quantity must be a whole number between 1 and 30", "31", "110.90")
        redeem("29", "110.90")
        shouldRefuse("Quantity must be a whole number between 1 and 1", "2", "110.90")
        redeem("1", "110.90")

        redemptions.map { it.quantity } shouldBe listOf(20, 29, 1)
    }

    // K2: the remaining bonds have already been redeemed at maturity by the application.
    @Test
    fun `should ignore automatic redemption at maturity when limiting quantity`() {
        bond = bond(BondType.TOS, "2025-06-10", "4.40;4.40;4.40", quantity = 10)
        clock.setTime("2028-07-01T00:00:00Z")
        redeemedAtMaturity = true

        shouldRefuse("Quantity must be a whole number between 1 and 10", "11", "109.00", "2028-05-10")
        redeem("4", "109.00", "2028-05-10")
        accountCalls() shouldBe listOf(credit("400"), income("36", "2028-05-10", "Odsetki: TOS0628"))

        shouldRefuse("Quantity must be a whole number between 1 and 6", "7", "109.00", "2028-05-10")
        redeem("6", "109.00", "2028-05-10")
        shouldRefuse(NOT_ACTIVE_MESSAGE, "1", "109.00", "2028-05-10")
    }

    // Dates.

    @Test
    fun `should refuse redemption date of tomorrow`() =
        shouldRefuse(FUTURE_MESSAGE, "20", "110.81", "2026-12-27")

    @Test
    fun `should accept redemption only since the day bond was recorded`() {
        bond = edo().copy(recordedDate = LocalDate.of(2026, 12, 1))

        shouldRefuse(NOT_RECORDED_MESSAGE, "20", "110.81", "2026-11-30")
        redeem("20", "110.81", "2026-12-01")

        redemptions.single().redemptionDate shouldBe LocalDate.of(2026, 12, 1)
    }

    @Test
    fun `should accept redemption only before maturity day`() {
        bond = bond(BondType.TOS, "2025-06-10", "4.40;4.40;4.40", quantity = 10)
        clock.setTime("2028-07-01T00:00:00Z")

        shouldRefuse(MATURED_MESSAGE, "4", "109.00", "2028-06-10")
        shouldRefuse(MATURED_MESSAGE, "4", "109.00", "2028-06-11")
        shouldRefuse(MATURED_MESSAGE, "4", "109.00")
        redeem("4", "109.00", "2028-06-09")

        accountCalls() shouldBe listOf(credit("400"), income("36", "2028-06-09", "Odsetki: TOS0628"))
    }

    // Order of the error table: each request breaks two rules and the earlier one is reported.

    @Test
    fun `should report price format before future date`() =
        shouldRefuse(PRICE_FORMAT_MESSAGE, "20", "0", "2026-12-27")

    @Test
    fun `should report future date before unknown bond`() =
        shouldRefuse(FUTURE_MESSAGE, "20", "110.81", "2026-12-27", id = 99)

    @Test
    fun `should report unknown bond before quantity`() =
        shouldRefuse(NOT_ACTIVE_MESSAGE, "0", "110.81", id = 99)

    @Test
    fun `should report quantity before date earlier than recorded`() =
        shouldRefuse("Quantity must be a whole number between 1 and 50", "51", "110.81", "2024-08-19")

    @Test
    fun `should report date earlier than recorded before price range`() =
        shouldRefuse(NOT_RECORDED_MESSAGE, "20", "500.00", "2024-08-19")

    @Test
    fun `should report maturity before price range`() {
        clock.setTime("2034-09-01T00:00:00Z")

        shouldRefuse(MATURED_MESSAGE, "20", "500.00", "2034-08-20")
    }

    @Test
    fun `should report price range before missing rate`() {
        // Estimated value on 2026-12-15: 100 x (1 + 4% x 3 / (31 x 12)) = 100.03, so 80.024 and 150.045
        bond = rorFromExample4("4.00")

        shouldRefuse("Redemption price must be between 80.03 and 150.04", "100", "199.24", "2026-12-15")
    }

    @Test
    fun `should report missing rate before deleted account`() {
        bond = rorFromExample4("4.00")
        accountExists = false

        shouldRefuse(MISSING_RATE_MESSAGE, "100", "99.82", "2026-12-15")
    }

    // Periods.

    // Period 2 ends on Saturday 2026-12-12 and is paid on Monday 2026-12-14.
    @Test
    fun `should accept redemption before payment date of settled period`() {
        val settlement = BondSettlement(
            LocalDate.of(2026, 12, 14), BigDecimal("33.00"), BigDecimal("6.27"), BigDecimal("26.73")
        )
        bond = rorFromExample4("4.00;4.00;4.00").let { ror ->
            ror.copy(periods = ror.periods.map { if (it.number == 2) it.copy(settlement = settlement) else it })
        }

        val result = redeem("40", "99.82", "2026-12-12")

        result.periods[1].settlement shouldBe settlement
        corrections shouldBe listOf(bondId)
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["ROR", "DOR"])
    fun `should require rate only when closing redemption leaves unpaid interest`(type: BondType) {
        // Example 6
        bond = rorFromExample4("4.00", type)
        shouldRefuse(MISSING_RATE_MESSAGE, "100", "99.82", "2026-12-15")

        redeem("40", "99.82", "2026-12-15")
        shouldRefuse(MISSING_RATE_MESSAGE, "60", "99.82", "2026-12-14")
    }

    @Test
    fun `should close bond without rate when it was redeemed on payment date`() {
        // Example 6: the price already contains the interest for period 2
        bond = rorFromExample4("4.00")

        redeem("100", "99.82", "2026-12-14")

        // 100 x 99.82
        accountCalls() shouldBe listOf(credit("9982"))
    }

    @Test
    fun `should require rate for bonds of an earlier redemption`() {
        // Example 7
        bond = rorFromExample4("4.00")
        redeem("40", "99.82", "2026-12-15")
        shouldRefuse(MISSING_RATE_MESSAGE, "60", "99.82", "2026-11-05")

        bond = rorFromExample4("4.00;4.00")
        redeem("60", "99.82", "2026-11-05")

        redemptions.map { it.quantity } shouldBe listOf(40, 60)
    }

    @Test
    fun `should require rate of finished period when COI is closed`() {
        // Period 2 ended on Thursday 2026-08-20.
        bond = bond(BondType.COI, "2024-08-20", "6.00", quantity = 10)

        shouldRefuse(MISSING_RATE_MESSAGE, "10", "100.00", "2026-12-20")
        shouldRefuse(MISSING_RATE_MESSAGE, "10", "100.00", "2026-08-21")
        redeem("10", "100.00", "2026-08-20")

        redemptions.single().quantity shouldBe 10
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["EDO", "ROS", "ROD"])
    fun `should not require rates when bond pays all interest at redemption`(type: BondType) {
        bond = bond(type, "2024-08-20", "6.00", quantity = 10)

        redeem("10", "110.00", "2026-12-20")

        redemptions.single().quantity shouldBe 10
    }

    // Period 4 ends on Saturday 2026-12-12 and is paid on Monday 2026-12-14.
    @Test
    fun `should require rate of period paid on the day bond was recorded`() {
        bond = bond(BondType.ROR, "2026-08-12", "4.00", quantity = 100).copy(recordedDate = LocalDate.of(2026, 12, 14))

        shouldRefuse("Rate of period 4 is missing", "100", "99.82", "2026-12-20")
    }

    @Test
    fun `should not require rates of periods paid before bond was recorded`() {
        bond = bond(BondType.ROR, "2026-08-12", "4.00", quantity = 100).copy(recordedDate = LocalDate.of(2026, 12, 15))

        redeem("100", "99.82", "2026-12-20")

        redemptions.single().quantity shouldBe 100
    }

    // Repositories.

    @Test
    fun `should refuse redemption when account was deleted`() {
        accountExists = false

        shouldThrow<IllegalArgumentException> { redeem("20", "110.81") }.message shouldBe NO_ACCOUNT_MESSAGE
        shouldThrow<IllegalArgumentException> { redeem("20", "99.00") }.message shouldBe NO_ACCOUNT_MESSAGE

        accountCalls().filter { it.first() == "addIncome" } shouldBe emptyList()
        corrections shouldBe emptyList()
    }

    @Test
    fun `should fail when payouts cannot be corrected`() {
        correctionFailure = IllegalArgumentException("Income entry of EDO0834 was changed outside the application")

        shouldThrow<IllegalArgumentException> { redeem("20", "110.81") }.message shouldBe
            "Income entry of EDO0834 was changed outside the application"
    }

    @Test
    fun `should lock bond before reading anything else`() {
        redeem("20", "110.81")

        mockingDetails(bondRepository).invocations.first().method.name shouldBe "findForUpdate"
    }

    @Test
    fun `should return redemption with payment dates of periods`() {
        bond = rorFromExample4("4.00;4.00")

        val result = redeem("40", "99.82", "2026-12-14")

        result.periods.map { it.paymentDate } shouldBe paymentDatesFromExample4
        result.maturityPaymentDate shouldBe LocalDate.of(2027, 10, 12)
        result.copy(periods = bond.periods, maturityPaymentDate = null) shouldBe redemptions.single()
    }

    @Test
    fun `should list redemptions in repository order with payment dates of periods`() {
        redeem("20", "110.81")
        bond = rorFromExample4("4.00;4.00")
        redeem("40", "99.82", "2026-12-14")
        redemptions.reverse()

        val result = service.findClosed()

        result.map { it.redemptionId } shouldBe listOf(2L, 1L)
        result[0].periods.map { it.paymentDate } shouldBe paymentDatesFromExample4
        result[1].periods.map { it.paymentDate } shouldBe List(10) { null }
        result.map { it.maturityPaymentDate } shouldBe listOf(LocalDate.of(2027, 10, 12), LocalDate.of(2034, 8, 21))
        result.map { closed ->
            closed.copy(periods = closed.periods.map { it.copy(paymentDate = null) }, maturityPaymentDate = null)
        } shouldBe redemptions
    }

    @Test
    fun `should return empty list when nothing was redeemed`() {
        service.findClosed() shouldBe emptyList()
    }

    // Weekends: 2026-12-12, 2027-06-12 (Saturdays) and 2027-09-12 (Sunday).
    private val paymentDatesFromExample4 = listOf(
        "2026-11-12", "2026-12-14", "2027-01-12", "2027-02-12", "2027-03-12", "2027-04-12",
        "2027-05-12", "2027-06-14", "2027-07-12", "2027-08-12", "2027-09-13", "2027-10-12"
    ).map { LocalDate.parse(it) }

    private fun redeem(quantity: String, price: String, date: String? = null, id: Long = bondId): ClosedBond =
        // Numbers with a huge exponent must not be expanded, which would take minutes or all memory.
        assertTimeoutPreemptively<ClosedBond>(Duration.ofSeconds(10)) {
            service.redeem(
                id, RedeemBondRequest(BigDecimal(quantity), BigDecimal(price), date?.let { LocalDate.parse(it) })
            )
        }

    private fun shouldRefuse(message: String, quantity: String, price: String, date: String? = null, id: Long = bondId) {
        val bondWrites = bondWrites()
        val accountCalls = accountCalls()
        val correctionsBefore = corrections.toList()

        shouldThrow<IllegalArgumentException> { redeem(quantity, price, date, id) }.message shouldBe message

        bondWrites() shouldBe bondWrites
        accountCalls() shouldBe accountCalls
        corrections shouldBe correctionsBefore
    }

    private fun shouldHaveSaved(date: String, quantity: Int, price: String, payout: String) {
        bondWrites() shouldBe listOf(
            listOf("createRedemption", bondId, LocalDate.parse(date), quantity, BigDecimal(price), BigDecimal(payout))
        )
    }

    /** Every repository call except reads, as method name followed by its arguments. */
    private fun bondWrites(): List<List<Any?>> = writes(bondRepository)

    private fun accountCalls(): List<List<Any?>> = writes(accountRepository)

    private fun writes(repository: Any): List<List<Any?>> = mockingDetails(repository).invocations
        .filterNot { it.method.name.startsWith("find") || it.method.name.startsWith("get") }
        .map { call -> listOf<Any?>(call.method.name) + call.arguments.map { it.normalized() } }

    private fun credit(amount: String): List<Any?> = listOf("creditMoney", accountId, BigDecimal(amount))

    private fun income(amount: String, date: String, description: String): List<Any?> =
        listOf("addIncome", AccountIncomeRequest(accountId, BigDecimal(amount), LocalDate.parse(date), description))

    // The contract does not fix the scale of values passed to the repositories, so it is ignored here.
    private fun Any?.normalized(): Any? = when (this) {
        is BigDecimal -> BigDecimal(stripTrailingZeros().toPlainString())
        is AccountIncomeRequest -> copy(value = BigDecimal(value.stripTrailingZeros().toPlainString()))
        else -> this
    }

    private fun remainingBond(): Bond {
        val remaining = if (redeemedAtMaturity) 0 else bond.purchasedQuantity - redemptions.sumOf { it.quantity }
        return bond.copy(quantity = remaining, nominalValue = BigDecimal("${remaining * 100}.00"))
    }

    private fun saveRedemption(date: LocalDate, quantity: Int, price: BigDecimal, payout: BigDecimal): Long {
        val redemptionId = redemptions.size + 1L
        redemptions += ClosedBond(
            redemptionId = redemptionId,
            id = bondId,
            accountId = accountId,
            type = bond.type,
            series = bond.series,
            quantity = quantity,
            nominalValue = BigDecimal("${quantity * 100}.00"),
            purchasedQuantity = bond.purchasedQuantity,
            purchasePrice = bond.purchasePrice,
            purchaseDate = bond.purchaseDate,
            maturityDate = bond.maturityDate,
            recordedDate = bond.recordedDate,
            margin = bond.margin,
            earlyRedemptionFee = bond.earlyRedemptionFee,
            periods = bond.periods,
            redemptionDate = date,
            price = price,
            payout = payout,
            netProfit = payout - bond.purchasePrice * BigDecimal(quantity),
            grossInterest = null,
            tax = null
        )
        return redemptionId
    }

    /** Example D of the step 2 contract, worth 115.37 each on 2026-12-26. */
    private fun edo() = bond(BondType.EDO, "2024-08-20", "6.80;6.20;4.90", quantity = 50, price = "99.90")

    private fun rorFromExample4(rates: String, type: BondType = BondType.ROR) =
        bond(type, "2026-10-12", rates, quantity = 100)

    /** Rates are written as "4.00;-;3.75", "-" or nothing when not entered yet. */
    private fun bond(
        type: BondType, purchaseDate: String, rates: String, quantity: Int, price: String = "100.00"
    ): Bond {
        val start = LocalDate.parse(purchaseDate)
        val knownRates = rates.split(";").map { rate -> rate.takeIf { it != "-" }?.let { BigDecimal(it) } }
        val periods = (1..type.periodCount).map { number ->
            BondPeriod(
                number = number,
                startDate = start.plusMonths((number - 1) * type.monthsPerPeriod),
                endDate = start.plusMonths(number * type.monthsPerPeriod),
                annualRate = knownRates.getOrNull(number - 1)
            )
        }
        val maturityDate = periods.last().endDate
        return Bond(
            id = 7,
            accountId = 1,
            type = type,
            series = "%s%02d%02d".format(type, maturityDate.monthValue, maturityDate.year % 100),
            quantity = quantity,
            purchasePrice = BigDecimal(price),
            nominalValue = BigDecimal("${quantity * 100}.00"),
            purchaseDate = start,
            maturityDate = maturityDate,
            recordedDate = start,
            margin = if (type.variableRate) BigDecimal("1.50") else null,
            earlyRedemptionFee = if (type == BondType.OTS) null else BigDecimal("0.50"),
            periods = periods,
            purchasedQuantity = quantity,
            deductedFromAccount = true
        )
    }
}
