package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondDetails
import com.example.demo.entity.BondRate
import com.example.demo.entity.BondType
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.UpdateBondRatesRequest
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.YearMonth

private val MAX_QUANTITY = BigDecimal("1000000")
private val NOMINAL_PRICE = BigDecimal("100.00")

@Service
class BondService(
    private val bondRepository: BondRepository,
    private val accountRepository: AccountRepository,
    private val clock: ClockProviderInterface
) {

    fun findAll(): List<Bond> = bondRepository.findAll()

    fun withValuation(bond: Bond): BondDetails = BondDetails(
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
        periods = bond.periods,
        valuation = BondValuationCalculator.calculate(bond, clock.getDate())
    )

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

        val bond = requireNotNull(bondRepository.findActiveForUpdate(id)) { "Bond does not exist or is already redeemed" }
        validateRates(bond, rates)

        // A failed update throws and rolls back the rates saved before it.
        rates.forEach {
            require(bondRepository.updateRate(id, it.number, it.annualRate)) { "Period ${it.number} is already settled" }
        }
        return checkNotNull(bondRepository.findById(id)) { "Updated bond not found" }
    }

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
