package com.example.demo.service

import com.example.demo.entity.AccountIncomeRequest
import com.example.demo.entity.Bond
import com.example.demo.entity.BondDetails
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondRate
import com.example.demo.entity.BondType
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.RedeemBondRequest
import com.example.demo.entity.RedeemedUnits
import com.example.demo.entity.UpdateBondRatesRequest
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

private val MAX_QUANTITY = BigDecimal("1000000")
private val NOMINAL_PRICE = BigDecimal("100.00")

@Service
class BondService(
    private val bondRepository: BondRepository,
    private val accountRepository: AccountRepository,
    private val clock: ClockProviderInterface,
    private val bondPayoutService: BondPayoutService
) {

    fun findAll(): List<Bond> = bondRepository.findAll()

    fun findClosed(): List<ClosedBond> = bondRepository.findClosed().map { it.withPaymentDates() }

    /** Also a bond with no units left. */
    fun findById(id: Long): Bond? = bondRepository.findById(id)

    fun findRedemption(redemptionId: Long): ClosedBond? =
        bondRepository.findClosedByRedemptionId(redemptionId)?.withPaymentDates()

    fun withValuation(bond: Bond): BondDetails {
        val today = clock.getDate()
        return BondDetails(
            id = bond.id,
            accountId = bond.accountId,
            type = bond.type,
            series = bond.series,
            quantity = bond.quantity,
            purchasePrice = bond.purchasePrice,
            nominalValue = bond.nominalValue,
            purchaseDate = bond.purchaseDate,
            maturityDate = bond.maturityDate,
            recordedDate = bond.recordedDate,
            margin = bond.margin,
            earlyRedemptionFee = bond.earlyRedemptionFee,
            periods = bond.periods.withPaymentDates(bond.type),
            valuation = BondValuationCalculator.calculate(bond, today),
            purchasedQuantity = bond.purchasedQuantity,
            missingRates = BondSettlementRules.missingRates(bond, bondRepository.findRedemptions(bond.id), today),
            maturityPaymentDate = BondTerm.maturityPaymentDate(bond.maturityDate),
            deductedFromAccount = bond.deductedFromAccount
        )
    }

    @Transactional(transactionManager = "transactionManager")
    fun create(request: CreateBondRequest): Bond {
        val today = clock.getDate()
        val purchaseDate = request.purchaseDate ?: today
        val purchasePrice = request.purchasePrice ?: NOMINAL_PRICE
        val deductFromAccount = request.deductFromAccount ?: true
        val firstPeriodRate = request.firstPeriodRate.withPlainZero()
        val margin = request.margin?.withPlainZero()
        val earlyRedemptionFee = request.earlyRedemptionFee?.withPlainZero()

        require(request.quantity >= BigDecimal.ONE && request.quantity <= MAX_QUANTITY && request.quantity.hasMaxDecimals(0)) {
            "Quantity must be a whole number between 1 and $MAX_QUANTITY"
        }
        require(firstPeriodRate.isPercent() && firstPeriodRate.hasMaxDecimals(4)) {
            "First period rate must be between 0 and 100, with up to 4 decimal places"
        }
        validateMargin(request.type, margin)
        validateEarlyRedemptionFee(request.type, earlyRedemptionFee)
        require(purchasePrice > BigDecimal.ZERO && purchasePrice <= NOMINAL_PRICE && purchasePrice.hasMaxDecimals(2)) {
            "Purchase price must be greater than 0 and at most 100, with up to 2 decimal places"
        }
        require(purchaseDate <= today) { "Purchase date cannot be in the future" }
        val maturityDate = BondTerm.maturityDate(request.type, purchaseDate)
        require(maturityDate > today) { "Bond has already matured" }

        if (deductFromAccount) {
            require(accountRepository.withdrawAvailable(request.accountId, request.quantity * purchasePrice)) {
                "Account does not exist or has insufficient funds"
            }
        } else {
            requireNotNull(accountRepository.findById(request.accountId)) { "Account does not exist" }
        }

        val id = bondRepository.create(
            accountId = request.accountId,
            type = request.type,
            series = BondTerm.series(request.type, maturityDate),
            quantity = request.quantity.toInt(),
            purchasePrice = purchasePrice,
            purchaseDate = purchaseDate,
            maturityDate = maturityDate,
            recordedDate = today,
            margin = margin,
            earlyRedemptionFee = earlyRedemptionFee,
            deductedFromAccount = deductFromAccount,
            periods = BondTerm.periods(request.type, purchaseDate, firstPeriodRate)
        )
        return checkNotNull(bondRepository.findById(id)) { "Created bond not found" }
    }

    @Transactional(transactionManager = "transactionManager")
    fun updateRates(id: Long, request: UpdateBondRatesRequest): Bond {
        val rates = request.rates.map { it.copy(annualRate = it.annualRate.withPlainZero()) }
        require(rates.isNotEmpty()) { "At least one rate is required" }
        require(rates.distinctBy { it.number }.size == rates.size) { "Each period can be given only once" }
        require(rates.all { it.annualRate.isPercent() && it.annualRate.hasMaxDecimals(4) }) {
            "Annual rate must be between 0 and 100, with up to 4 decimal places"
        }

        val bond = requireNotNull(bondRepository.findForUpdate(id)) { "Bond does not exist" }
        validateRates(bond, rates)

        rates.forEach {
            check(bondRepository.updateRate(id, it.number, it.annualRate)) { "Rate of period ${it.number} was not saved" }
        }
        bondPayoutService.correct(id)
        return checkNotNull(bondRepository.findById(id)) { "Updated bond not found" }
    }

    @Transactional(transactionManager = "transactionManager")
    fun redeem(id: Long, request: RedeemBondRequest): ClosedBond {
        val today = clock.getDate()
        val redemptionDate = request.redemptionDate ?: today
        val requestedPrice = request.price.withPlainZero()
        val requestedQuantity = request.quantity.withPlainZero()

        require(requestedPrice > BigDecimal.ZERO && requestedPrice.hasMaxDecimals(2)) {
            "Redemption price must be positive, with up to 2 decimal places"
        }
        require(redemptionDate <= today) { "Redemption date cannot be in the future" }

        val bond = requireNotNull(bondRepository.findForUpdate(id)) { "Bond does not exist or is already redeemed" }
        // A redemption at maturity booked by the application does not count: it is corrected afterwards.
        val earlier = bondRepository.findRedemptions(id)
        val remainingQuantity = bond.purchasedQuantity - earlier.sumOf { it.quantity }
        require(remainingQuantity > 0) { "Bond does not exist or is already redeemed" }
        val remaining = remainingQuantity.toBigDecimal()
        require(requestedQuantity >= BigDecimal.ONE && requestedQuantity <= remaining && requestedQuantity.hasMaxDecimals(0)) {
            "Quantity must be a whole number between 1 and $remaining"
        }
        require(redemptionDate >= bond.recordedDate) { "Redemption date cannot be before the bond was recorded" }
        require(redemptionDate < bond.maturityDate) { "Bond has already matured" }
        val priceRange = BondRedemptionRules.priceRange(bond, redemptionDate)
        require(requestedPrice in priceRange) {
            "Redemption price must be between ${priceRange.start} and ${priceRange.endInclusive}"
        }

        // Both values are in a known range here, so converting them is safe.
        val quantity = requestedQuantity.toInt()
        val price = requestedPrice.setScale(2)
        val periods = bond.periods.withPaymentDates(bond.type)
        val redemptions = earlier + RedeemedUnits(redemptionDate, quantity)
        val closesBond = quantity == remainingQuantity
        if (closesBond) requireRatesOfUnpaidInterest(bond, periods, redemptions)

        val payout = price * quantity.toBigDecimal()
        payOut(bond, payout, cost = bond.purchasePrice * quantity.toBigDecimal(), redemptionDate)
        val redemptionId = bondRepository.createRedemption(id, redemptionDate, quantity, price, payout)
        // Also closes the bond when no units are left.
        bondPayoutService.correct(id)
        return checkNotNull(findRedemption(redemptionId)) { "Created redemption not found" }
    }

    @Transactional(transactionManager = "transactionManager")
    fun delete(id: Long) {
        val bond = requireNotNull(bondRepository.findForUpdate(id)) { "Bond does not exist" }
        require(bondRepository.findRedemptions(id).isEmpty() && bondRepository.findMaturityRedemption(id) == null) {
            "Redeemed bond cannot be deleted"
        }
        require(bond.periods.none { it.settlement != null }) { "Bond with a booked payout cannot be deleted" }

        if (bond.deductedFromAccount) {
            val cost = bond.purchasePrice * bond.purchasedQuantity.toBigDecimal()
            require(accountRepository.creditMoney(bond.accountId, cost)) { "Account does not exist" }
        }
        bondRepository.delete(id)
    }

    // A redemption which closes the bond requires the rates of all interest still to be paid.
    private fun requireRatesOfUnpaidInterest(bond: Bond, periods: List<BondPeriod>, redemptions: List<RedeemedUnits>) {
        val missing = periods.find {
            it.annualRate == null && it.paymentDate != null && it.paymentDate >= bond.recordedDate &&
                BondRedemptionRules.entitledQuantity(bond.purchasedQuantity, redemptions, it.paymentDate) > 0
        }
        require(missing == null) { "Rate of period ${missing?.number} is missing" }
    }

    /** Only the profit is an income; a loss just lowers the amount paid to the account. */
    private fun payOut(bond: Bond, payout: BigDecimal, cost: BigDecimal, date: LocalDate) {
        val netProfit = payout - cost
        require(accountRepository.creditMoney(bond.accountId, minOf(cost, payout))) { "Account does not exist" }
        if (netProfit > BigDecimal.ZERO) {
            accountRepository.addIncome(
                AccountIncomeRequest(
                    accountId = bond.accountId,
                    value = netProfit,
                    date = date,
                    incomeDescription = "Odsetki: ${bond.series}"
                )
            )
        }
    }

    private fun List<BondPeriod>.withPaymentDates(type: BondType): List<BondPeriod> =
        map { it.copy(paymentDate = BondTerm.paymentDate(type, it.endDate)) }

    private fun ClosedBond.withPaymentDates(): ClosedBond = copy(
        periods = periods.withPaymentDates(type),
        maturityPaymentDate = BondTerm.maturityPaymentDate(maturityDate)
    )

    // Each rule is checked for all rates before the next one, so the first broken rule decides about the message.
    private fun validateRates(bond: Bond, rates: List<BondRate>) {
        require(bond.type.variableRate) { "Rates cannot be changed for ${bond.type}" }

        val periods = bond.periods.associateBy { it.number }
        rates.forEach { require(it.number in periods) { "Period ${it.number} does not exist" } }

        val lastKnownMonth = YearMonth.from(clock.getDate()).plusMonths(1)
        rates.forEach {
            require(YearMonth.from(periods.getValue(it.number).startDate) <= lastKnownMonth) {
                "Rate of period ${it.number} is not known yet"
            }
        }

        val margin = checkNotNull(bond.margin) { "Variable rate bond has no margin" }
        rates.forEach {
            require(it.number == 1 || it.annualRate >= margin) {
                "Rate of period ${it.number} cannot be lower than the margin"
            }
        }
    }

    private fun validateMargin(type: BondType, margin: BigDecimal?) {
        require(margin == null || margin.isPercent() && margin.hasMaxDecimals(4)) {
            "Margin must be between 0 and 100, with up to 4 decimal places"
        }
        require(margin != null || !type.variableRate) { "Margin is required for $type" }
        require(margin == null || type.variableRate) { "Margin is not allowed for $type" }
    }

    private fun validateEarlyRedemptionFee(type: BondType, fee: BigDecimal?) {
        require(fee == null || fee.isPercent() && fee.hasMaxDecimals(2)) {
            "Early redemption fee must be between 0 and 100, with up to 2 decimal places"
        }
        require(fee != null || type == BondType.OTS) { "Early redemption fee is required for $type" }
        require(fee == null || type != BondType.OTS) { "Early redemption fee is not allowed for $type" }
    }
}
