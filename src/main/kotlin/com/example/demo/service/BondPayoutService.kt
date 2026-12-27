package com.example.demo.service

import com.example.demo.entity.AccountIncomeRequest
import com.example.demo.entity.Bond
import com.example.demo.entity.BondMaturityRedemption
import com.example.demo.entity.BondPayout
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondSettlement
import com.example.demo.entity.RedeemedUnits
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.BondRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.LocalDate

/** Books automatic payouts of one bond: interest of periods and the redemption at maturity. */
@Service
class BondPayoutService(
    private val bondRepository: BondRepository,
    private val accountRepository: AccountRepository,
    private val clock: ClockProviderInterface
) {

    /** Only adds missing payouts. */
    @Transactional(transactionManager = "transactionManager")
    fun settle(id: Long): Unit = process(id, correct = false)

    /** Adds missing payouts and changes the booked ones which no longer match the redemptions or rates. */
    @Transactional(transactionManager = "transactionManager")
    fun correct(id: Long): Unit = process(id, correct = true)

    private fun process(id: Long, correct: Boolean) {
        // Locks the bond, so everything is read after the lock.
        val bond = requireNotNull(bondRepository.findForUpdate(id)) { "Bond does not exist" }
        val redemptions = bondRepository.findRedemptions(id)
        val today = clock.getDate()

        processPeriods(bond, redemptions, today, correct)
        processMaturity(bond, redemptions, today, correct)
        bondRepository.refreshClosedDate(id)
    }

    private fun processPeriods(bond: Bond, redemptions: List<RedeemedUnits>, today: LocalDate, correct: Boolean) {
        val due = BondSettlementRules.duePeriods(bond, redemptions, today).map { it.number }.toSet()
        val incomeIds = bondRepository.findPeriodIncomeIds(bond.id)
        bond.periods.forEach { period ->
            val booked = period.settlement
            if (booked != null) {
                if (correct) correctPeriod(bond, period, booked, incomeIds[period.number], redemptions)
            } else if (period.number in due && period.annualRate != null) {
                bookPeriod(bond, period, redemptions)
            }
        }
    }

    private fun bookPeriod(bond: Bond, period: BondPeriod, redemptions: List<RedeemedUnits>) {
        val date = checkNotNull(BondTerm.paymentDate(bond.type, period.endDate)) { "Period has no payment day" }
        val quantity = BondRedemptionRules.entitledQuantity(bond.purchasedQuantity, redemptions, date)
        val payout = periodPayout(bond, period, quantity)
        val incomeId = changeIncome(bond, null, BigDecimal.ZERO, payout.netInterest, date)
        check(bondRepository.settlePeriod(bond.id, period.number, date, payout, incomeId)) {
            "Period ${period.number} is already settled"
        }
        changeBalance(bond, payout.netInterest)
    }

    private fun correctPeriod(
        bond: Bond,
        period: BondPeriod,
        booked: BondSettlement,
        incomeId: Int?,
        redemptions: List<RedeemedUnits>
    ) {
        val quantity = BondRedemptionRules.entitledQuantity(bond.purchasedQuantity, redemptions, booked.date)
        val payout = if (quantity > 0) periodPayout(bond, period, quantity) else null
        if (payout != null && payout.grossInterest.isSame(booked.grossInterest) && payout.tax.isSame(booked.tax)) return

        val net = payout?.netInterest ?: BigDecimal.ZERO
        val newIncomeId = changeIncome(bond, incomeId, booked.netInterest, net, booked.date)
        if (payout != null) {
            bondRepository.updateSettlement(bond.id, period.number, payout, newIncomeId)
        } else {
            bondRepository.removeSettlement(bond.id, period.number)
        }
        removeUnusedIncome(incomeId, newIncomeId)
        changeBalance(bond, net - booked.netInterest)
    }

    private fun periodPayout(bond: Bond, period: BondPeriod, quantity: Int): BondPayout =
        BondPayoutCalculator.periodInterest(
            bond.type,
            checkNotNull(period.annualRate) { "Rate of period ${period.number} is missing" },
            quantity
        )

    private fun processMaturity(bond: Bond, redemptions: List<RedeemedUnits>, today: LocalDate, correct: Boolean) {
        val remaining = bond.purchasedQuantity - redemptions.sumOf { it.quantity }
        val booked = bondRepository.findMaturityRedemption(bond.id)
        if (booked != null) {
            if (correct) correctMaturity(bond, booked, remaining)
        } else if (BondSettlementRules.isMaturityDue(bond, redemptions, today) &&
            // Waits also for the rates of interest due earlier.
            BondSettlementRules.missingRates(bond, redemptions, today).isEmpty()
        ) {
            bookMaturity(bond, remaining)
        }
    }

    private fun bookMaturity(bond: Bond, quantity: Int) {
        val date = BondTerm.maturityPaymentDate(bond.maturityDate)
        val payout = BondPayoutCalculator.maturity(bond, quantity)
        val received = cost(bond, quantity) + payout.netInterest
        val incomeId = changeIncome(bond, null, BigDecimal.ZERO, payout.netInterest, date)
        bondRepository.createMaturityRedemption(bond.id, date, quantity, received, payout, incomeId)
        changeBalance(bond, received)
    }

    private fun correctMaturity(bond: Bond, booked: BondMaturityRedemption, quantity: Int) {
        val payout = if (quantity > 0) BondPayoutCalculator.maturity(bond, quantity) else null
        if (payout != null && quantity == booked.quantity &&
            payout.grossInterest.isSame(booked.grossInterest) && payout.tax.isSame(booked.tax)
        ) return

        val net = payout?.netInterest ?: BigDecimal.ZERO
        val received = if (payout != null) cost(bond, quantity) + net else BigDecimal.ZERO
        val newIncomeId = changeIncome(bond, booked.incomeId, booked.grossInterest - booked.tax, net, booked.date)
        if (payout != null) {
            bondRepository.updateMaturityRedemption(booked.id, quantity, received, payout, newIncomeId)
        } else {
            bondRepository.removeMaturityRedemption(booked.id)
        }
        removeUnusedIncome(booked.incomeId, newIncomeId)
        changeBalance(bond, received - booked.payout)
    }

    private fun cost(bond: Bond, quantity: Int): BigDecimal = bond.purchasePrice * quantity.toBigDecimal()

    /**
     * Creates or updates the income entry, without changing the balance. Returns the id of the entry to refer to,
     * or null when there is no net interest. An entry which is no longer needed has to be removed afterwards.
     */
    private fun changeIncome(bond: Bond, incomeId: Int?, bookedNet: BigDecimal, net: BigDecimal, date: LocalDate): Int? {
        val entryValue = incomeId?.let { accountRepository.findIncomeValue(it) } ?: BigDecimal.ZERO
        require(entryValue.isSame(bookedNet)) { "Income entry of ${bond.series} was changed outside the application" }
        return when {
            net.signum() == 0 -> null
            incomeId == null -> accountRepository.createIncome(
                AccountIncomeRequest(bond.accountId, net, date, "Odsetki: ${bond.series}")
            )
            else -> incomeId.also { accountRepository.updateIncomeValue(it, net) }
        }
    }

    // Only after the reference to the entry is cleared.
    private fun removeUnusedIncome(oldId: Int?, newId: Int?) {
        if (oldId != null && newId == null) accountRepository.deleteIncome(oldId)
    }

    /** A correction may take the balance below zero. */
    private fun changeBalance(bond: Bond, difference: BigDecimal) {
        if (difference.signum() == 0) return
        require(accountRepository.creditMoney(bond.accountId, difference)) { "Account does not exist" }
    }

    private fun BigDecimal.isSame(other: BigDecimal): Boolean = compareTo(other) == 0
}
