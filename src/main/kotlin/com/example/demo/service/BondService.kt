package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondType
import com.example.demo.entity.CreateBondRequest
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

private val MAX_QUANTITY = BigDecimal("1000000")
private val NOMINAL_PRICE = BigDecimal("100.00")

@Service
class BondService(
    private val bondRepository: BondRepository,
    private val accountRepository: AccountRepository,
    private val clock: ClockProviderInterface
) {

    fun findAll(): List<Bond> = bondRepository.findAll()

    @Transactional(transactionManager = "transactionManager")
    fun create(request: CreateBondRequest): Bond {
        val today = clock.getDate()
        val purchaseDate = request.purchaseDate ?: today
        val purchasePrice = request.purchasePrice ?: NOMINAL_PRICE

        require(request.quantity >= BigDecimal.ONE && request.quantity <= MAX_QUANTITY && request.quantity.hasMaxDecimals(0)) {
            "Quantity must be a whole number between 1 and $MAX_QUANTITY"
        }
        require(request.firstPeriodRate.isPercent() && request.firstPeriodRate.hasMaxDecimals(4)) {
            "First period rate must be between 0 and 100, with up to 4 decimal places"
        }
        validateMargin(request.type, request.margin)
        validateEarlyRedemptionFee(request.type, request.earlyRedemptionFee)
        require(purchasePrice > BigDecimal.ZERO && purchasePrice <= NOMINAL_PRICE && purchasePrice.hasMaxDecimals(2)) {
            "Purchase price must be greater than 0 and at most 100, with up to 2 decimal places"
        }
        require(purchaseDate <= today) { "Purchase date cannot be in the future" }
        val maturityDate = BondTerm.maturityDate(request.type, purchaseDate)
        require(maturityDate > today) { "Bond has already matured" }

        if (request.deductFromAccount ?: true) {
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
            margin = request.margin,
            earlyRedemptionFee = request.earlyRedemptionFee,
            periods = BondTerm.periods(request.type, purchaseDate, request.firstPeriodRate)
        )
        return checkNotNull(bondRepository.findById(id)) { "Created bond not found" }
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
