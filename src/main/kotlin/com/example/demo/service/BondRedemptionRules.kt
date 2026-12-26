package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.RedeemedUnits
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

private val UNIT_NOMINAL = BigDecimal("100.00")
private val MIN_PRICE_FACTOR = BigDecimal("0.80")
private val MAX_PRICE_FACTOR = BigDecimal("1.20")
private val MAX_ESTIMATED_PRICE_FACTOR = BigDecimal("1.50")

object BondRedemptionRules {

    /** Bonds redeemed up to the payment day already have the interest of the period in their price. */
    fun entitledQuantity(purchasedQuantity: Int, redemptions: List<RedeemedUnits>, paymentDate: LocalDate): Int =
        purchasedQuantity - redemptions.filter { it.redemptionDate <= paymentDate }.sumOf { it.quantity }

    /** Protects against typing errors, such as the total amount given as the price of a single bond. */
    fun priceRange(bond: Bond, date: LocalDate): ClosedRange<BigDecimal> {
        val unit = BondValuationCalculator.calculate(bond.copy(quantity = 1, nominalValue = UNIT_NOMINAL), date)
        val maxFactor = if (unit.estimated) MAX_ESTIMATED_PRICE_FACTOR else MAX_PRICE_FACTOR
        val min = (unit.currentValue * MIN_PRICE_FACTOR).setScale(2, RoundingMode.UP)
        val max = (unit.currentValue * maxFactor).setScale(2, RoundingMode.DOWN)
        return min..max
    }
}
