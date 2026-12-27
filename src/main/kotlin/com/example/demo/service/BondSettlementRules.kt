package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.RedeemedUnits
import java.time.LocalDate

/** Which payouts are due. Units are counted from the purchased quantity and the early redemptions only. */
object BondSettlementRules {

    /** The last period is not included, because its interest is paid with the redemption at maturity. */
    fun duePeriods(bond: Bond, earlyRedemptions: List<RedeemedUnits>, today: LocalDate): List<BondPeriod> =
        bond.periods.dropLast(1).filter { period ->
            val paymentDate = BondTerm.paymentDate(bond.type, period.endDate)
            paymentDate != null && paymentDate <= today && paymentDate >= bond.recordedDate &&
                BondRedemptionRules.entitledQuantity(bond.purchasedQuantity, earlyRedemptions, paymentDate) > 0
        }

    fun isMaturityDue(bond: Bond, earlyRedemptions: List<RedeemedUnits>, today: LocalDate): Boolean =
        BondTerm.maturityPaymentDate(bond.maturityDate) <= today &&
            bond.purchasedQuantity > earlyRedemptions.sumOf { it.quantity }

    /** Numbers of periods whose missing rate holds back a payout that is already due. */
    fun missingRates(bond: Bond, earlyRedemptions: List<RedeemedUnits>, today: LocalDate): List<Int> {
        val neededAtMaturity = when {
            !isMaturityDue(bond, earlyRedemptions, today) -> emptyList()
            bond.type.capitalized -> bond.periods
            else -> listOf(bond.periods.last())
        }
        return (duePeriods(bond, earlyRedemptions, today) + neededAtMaturity)
            .filter { it.annualRate == null }
            .map { it.number }
            .distinct()
            .sorted()
    }
}
