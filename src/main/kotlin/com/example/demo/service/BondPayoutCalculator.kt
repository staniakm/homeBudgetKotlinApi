package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPayout
import com.example.demo.entity.BondType
import java.math.BigDecimal
import java.math.RoundingMode

private val UNIT_NOMINAL = BigDecimal("100.00")
private val MONTHS_IN_YEAR = BigDecimal("12")

/** Tax is counted from the whole payout of one purchase, not from a single bond. */
object BondPayoutCalculator {

    fun periodInterest(type: BondType, annualRate: BigDecimal, quantity: Int): BondPayout {
        // The nominal value is 100, so a percent of it equals the rate. One bond is rounded half up to 0.01.
        val unitInterest = (annualRate * type.monthsPerPeriod.toBigDecimal())
            .divide(MONTHS_IN_YEAR, 2, RoundingMode.HALF_UP)
        return payout(unitInterest * quantity.toBigDecimal())
    }

    /** The gross interest includes the discount of the purchase price. All needed rates must be known. */
    fun maturity(bond: Bond, quantity: Int): BondPayout {
        val oneBond = bond.copy(quantity = 1, nominalValue = UNIT_NOMINAL)
        val unitValue = BondValuationCalculator.calculate(oneBond, bond.maturityDate).currentValue
        return payout((unitValue - bond.purchasePrice) * quantity.toBigDecimal())
    }

    private fun payout(gross: BigDecimal): BondPayout {
        val grossInterest = gross.setScale(2)
        val tax = DepositProfitCalculator.taxOn(grossInterest)
        return BondPayout(grossInterest, tax, grossInterest - tax)
    }
}
