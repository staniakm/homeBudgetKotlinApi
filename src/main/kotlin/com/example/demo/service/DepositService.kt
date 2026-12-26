package com.example.demo.service

import com.example.demo.entity.AccountIncomeRequest
import com.example.demo.entity.CloseDepositRequest
import com.example.demo.entity.ClosedDeposit
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.Deposit
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.UpdateDepositRequest
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.DepositRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.LocalDate

private val MAX_AMOUNT = BigDecimal("9999999999999.99")
private val MAX_PERCENT = BigDecimal("100")
private const val MAX_INCOME_DESCRIPTION_LENGTH = 100

@Service
class DepositService(
    private val depositRepository: DepositRepository,
    private val accountRepository: AccountRepository,
    private val clock: ClockProviderInterface
) {

    fun findAll(): List<Deposit> = depositRepository.findAll()

    fun findClosed(): List<ClosedDeposit> = depositRepository.findClosed()

    fun withProfit(deposit: Deposit): DepositDetails = DepositProfitCalculator.calculate(deposit, clock.getDate())

    @Transactional(transactionManager = "transactionManager")
    fun create(request: CreateDepositRequest): Deposit {
        val today = clock.getDate()
        val startDate = request.startDate ?: today
        val earlyCloseInterestPercent = request.earlyCloseInterestPercent ?: BigDecimal.ZERO

        require(request.name.isNotBlank() && request.name.length <= 100) { "Name must have 1 to 100 characters" }
        require(request.amount > BigDecimal.ZERO && request.amount <= MAX_AMOUNT && request.amount.hasMaxDecimals(2)) {
            "Amount must be positive, at most $MAX_AMOUNT, with up to 2 decimal places"
        }
        require(request.annualRate.isPercent() && request.annualRate.hasMaxDecimals(4)) {
            "Annual rate must be between 0 and 100, with up to 4 decimal places"
        }
        require(earlyCloseInterestPercent.isPercent() && earlyCloseInterestPercent.hasMaxDecimals(2)) {
            "Early close interest percent must be between 0 and 100, with up to 2 decimal places"
        }
        require(startDate <= today) { "Start date cannot be in the future" }
        // The start date is not after today, so this also puts the end date after the start date.
        require(request.endDate > today) { "End date must be in the future" }

        if (request.deductFromAccount ?: true) {
            require(accountRepository.withdrawAvailable(request.accountId, request.amount)) {
                "Account does not exist or has insufficient funds"
            }
        } else {
            requireNotNull(accountRepository.findById(request.accountId)) { "Account does not exist" }
        }

        val id = depositRepository.create(
            name = request.name,
            accountId = request.accountId,
            amount = request.amount,
            annualRate = request.annualRate,
            startDate = startDate,
            endDate = request.endDate,
            autoRenew = request.autoRenew ?: false,
            earlyCloseInterestPercent = earlyCloseInterestPercent
        )
        return checkNotNull(depositRepository.findById(id)) { "Created deposit not found" }
    }

    fun updateAutoRenew(id: Long, request: UpdateDepositRequest): Deposit {
        val autoRenew = requireNotNull(request.autoRenew) { "autoRenew is required" }
        require(depositRepository.updateAutoRenew(id, autoRenew)) { "Deposit does not exist or is already closed" }
        return checkNotNull(depositRepository.findById(id)) { "Updated deposit not found" }
    }

    @Transactional(transactionManager = "transactionManager")
    fun close(id: Long, request: CloseDepositRequest): ClosedDeposit {
        validateInterest(request)
        val today = clock.getDate()
        val deposit = requireNotNull(depositRepository.findById(id)) { "Deposit does not exist" }

        val calculated = DepositProfitCalculator.calculate(deposit, today).ifClosedToday
        val grossInterest = request.grossInterest?.setScale(2) ?: calculated.grossInterest
        val tax = request.tax?.setScale(2) ?: DepositProfitCalculator.taxOn(grossInterest)
        val netInterest = grossInterest - tax

        // The conditional updates decide; a failed one throws and rolls back the whole close.
        require(depositRepository.close(id, today, grossInterest, tax)) { "Deposit is already closed" }
        payOut(deposit, netInterest, today)

        return ClosedDeposit(
            id = deposit.id,
            name = deposit.name,
            accountId = deposit.accountId,
            amount = deposit.amount,
            annualRate = deposit.annualRate,
            startDate = deposit.startDate,
            endDate = deposit.endDate,
            closedDate = today,
            grossInterest = grossInterest,
            tax = tax,
            netInterest = netInterest,
            payout = deposit.amount + netInterest
        )
    }

    fun findDue(): List<Deposit> = depositRepository.findDue(clock.getDate())

    @Transactional(transactionManager = "transactionManager")
    fun settle(id: Long): Deposit? {
        val today = clock.getDate()
        val deposit = depositRepository.findActiveForUpdate(id)?.takeIf { it.endDate <= today } ?: return null
        val profit = DepositProfitCalculator.calculate(deposit, today).atMaturity

        require(depositRepository.close(id, deposit.endDate, profit.grossInterest, profit.tax)) { "Deposit is already closed" }
        if (!deposit.autoRenew) {
            payOut(deposit, profit.netInterest, deposit.endDate)
            return null
        }

        val renewedId = depositRepository.create(
            name = deposit.name,
            accountId = deposit.accountId,
            amount = profit.payout,
            annualRate = deposit.annualRate,
            startDate = deposit.endDate,
            endDate = DepositTerm.renewedEndDate(deposit.startDate, deposit.endDate),
            autoRenew = true,
            earlyCloseInterestPercent = deposit.earlyCloseInterestPercent,
            renewedFromId = deposit.id
        )
        return checkNotNull(depositRepository.findById(renewedId)) { "Renewed deposit not found" }
    }

    private fun payOut(deposit: Deposit, netInterest: BigDecimal, date: LocalDate) {
        require(accountRepository.creditMoney(deposit.accountId, deposit.amount)) { "Account does not exist" }
        if (netInterest > BigDecimal.ZERO) {
            accountRepository.addIncome(
                AccountIncomeRequest(
                    accountId = deposit.accountId,
                    value = netInterest,
                    date = date,
                    incomeDescription = "Odsetki: ${deposit.name}".take(MAX_INCOME_DESCRIPTION_LENGTH)
                )
            )
        }
    }

    private fun validateInterest(request: CloseDepositRequest) {
        val grossInterest = request.grossInterest
        if (grossInterest == null) {
            require(request.tax == null) { "Tax requires gross interest" }
            return
        }
        require(grossInterest >= BigDecimal.ZERO && grossInterest <= MAX_AMOUNT && grossInterest.hasMaxDecimals(2)) {
            "Gross interest must be between 0 and $MAX_AMOUNT, with up to 2 decimal places"
        }
        request.tax?.let {
            require(it >= BigDecimal.ZERO && it <= grossInterest && it.hasMaxDecimals(2)) {
                "Tax must be between 0 and the gross interest, with up to 2 decimal places"
            }
        }
    }

    private fun BigDecimal.isPercent() = this >= BigDecimal.ZERO && this <= MAX_PERCENT

    private fun BigDecimal.hasMaxDecimals(max: Int) = stripTrailingZeros().scale() <= max
}
