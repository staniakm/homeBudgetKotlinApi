package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondRedemption
import com.example.demo.entity.BondType
import com.example.demo.entity.BondValuation
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val UNIT_NOMINAL = BigDecimal("100.00")
private const val PERCENT_MONTHS_IN_YEAR = 1200L

// Redemption is possible after 7 full days from the purchase and at least 20 days before maturity.
private const val FIRST_REDEMPTION_DAY = 8L
private const val LAST_REDEMPTION_DAYS_BEFORE_MATURITY = 20L

object BondValuationCalculator {

    fun calculate(bond: Bond, today: LocalDate): BondValuation {
        // A bond that is past its maturity but not redeemed yet earns nothing more.
        val valuedOn = minOf(today, bond.maturityDate)
        val current = bond.periods.last { it.startDate <= valuedOn }
        val finished = bond.periods.filter { it.number < current.number }
        val neededPeriods = if (bond.type.capitalized) finished + current else listOf(current)

        val unitInterest = unitValue(bond, finished, current, valuedOn) - UNIT_NOMINAL
        val accruedInterest = total(unitInterest, bond.quantity)

        return BondValuation(
            date = today,
            accruedInterest = accruedInterest,
            currentValue = bond.nominalValue + accruedInterest,
            estimated = neededPeriods.any { it.annualRate == null },
            ifRedeemedToday = if (today < bond.maturityDate && bond.quantity > 0) redemption(bond, current, unitInterest, today) else null
        )
    }

    /** Value of one bond. The only division is the last step, so only the TOS capital is ever rounded before it. */
    private fun unitValue(bond: Bond, finished: List<BondPeriod>, current: BondPeriod, date: LocalDate): BigDecimal {
        val capital = if (bond.type.capitalized) capitalAfter(bond, finished, date) else UNIT_NOMINAL
        val days = ChronoUnit.DAYS.between(current.startDate, date)
        val daysInPeriod = ChronoUnit.DAYS.between(current.startDate, current.endDate)

        val divisor = BigDecimal.valueOf(daysInPeriod * PERCENT_MONTHS_IN_YEAR)
        val growth = bond.rateOf(current) * BigDecimal.valueOf(days * bond.type.monthsPerPeriod)
        return (capital * (divisor + growth)).divide(divisor, 2, RoundingMode.HALF_UP)
    }

    private fun capitalAfter(bond: Bond, finished: List<BondPeriod>, date: LocalDate): BigDecimal {
        val capital = finished.fold(UNIT_NOMINAL) { capital, period ->
            capital * (BigDecimal.ONE + bond.rateOf(period).movePointLeft(2))
        }
        // The terms of TOS bonds round the capital once, and only for a valuation before maturity.
        val rounded = bond.type == BondType.TOS && date < bond.maturityDate
        return if (rounded) capital.setScale(2, RoundingMode.HALF_UP) else capital
    }

    /** A missing rate is estimated with the nearest earlier one; the first period always has a rate. */
    private fun Bond.rateOf(period: BondPeriod): BigDecimal =
        periods.filter { it.number <= period.number }.mapNotNull { it.annualRate }.last()

    private fun redemption(bond: Bond, current: BondPeriod, unitInterest: BigDecimal, today: LocalDate): BondRedemption {
        val deduction = total(unitDeduction(bond, current, unitInterest), bond.quantity)
        val cost = total(bond.purchasePrice, bond.quantity)
        val grossProfit = bond.nominalValue + total(unitInterest, bond.quantity) - deduction - cost
        val tax = DepositProfitCalculator.taxOn(grossProfit.max(BigDecimal.ZERO))
        val netProfit = grossProfit - tax

        return BondRedemption(
            available = today >= bond.purchaseDate.plusDays(FIRST_REDEMPTION_DAY) &&
                today <= bond.maturityDate.minusDays(LAST_REDEMPTION_DAYS_BEFORE_MATURITY),
            deduction = deduction,
            grossProfit = grossProfit,
            tax = tax,
            netProfit = netProfit,
            payout = cost + netProfit
        )
    }

    private fun unitDeduction(bond: Bond, current: BondPeriod, unitInterest: BigDecimal): BigDecimal {
        // Only OTS has no fee: it loses the whole interest instead.
        val fee = bond.earlyRedemptionFee ?: return unitInterest
        // Once some interest has been paid out, the fee may also reduce the nominal value.
        val limitedToInterest = bond.type.capitalized || current.number == 1
        return if (limitedToInterest) fee.min(unitInterest) else fee
    }

    private fun total(unitAmount: BigDecimal, quantity: Int): BigDecimal =
        (unitAmount * quantity.toBigDecimal()).setScale(2)
}
