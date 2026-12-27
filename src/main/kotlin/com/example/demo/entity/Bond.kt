package com.example.demo.entity

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDate

/** [capitalized] interest is added to the capital after each period. */
enum class BondType(
    val periodCount: Int,
    val monthsPerPeriod: Long,
    val variableRate: Boolean,
    val capitalized: Boolean
) {
    OTS(1, 3, false, false),
    ROR(12, 1, true, false),
    DOR(24, 1, true, false),
    TOS(3, 12, false, true),
    COI(4, 12, true, false),
    EDO(10, 12, true, true),
    ROS(6, 12, true, true),
    ROD(12, 12, true, true);

    /** Interest is paid after each period, separately from the redemption. OTS pays it only when it is redeemed. */
    val paysInterestOut: Boolean get() = !capitalized && this != OTS

    companion object {
        // By default Jackson also accepts a number, as a position in this list.
        @JvmStatic
        @JsonCreator
        fun fromName(name: String): BondType = valueOf(name)
    }
}

/** Where the rate of a period comes from. */
enum class BondRateSource { MANUAL, NBP, GUS }

/** Booked interest of one period. */
data class BondSettlement(
    val date: LocalDate,
    val grossInterest: BigDecimal,
    val tax: BigDecimal,
    val netInterest: BigDecimal
)

data class BondPayout(val grossInterest: BigDecimal, val tax: BigDecimal, val netInterest: BigDecimal)

/** Booked redemption at maturity; [payout] is the purchase cost and the net interest. */
data class BondMaturityRedemption(
    val id: Long,
    val date: LocalDate,
    val quantity: Int,
    val payout: BigDecimal,
    val grossInterest: BigDecimal,
    val tax: BigDecimal,
    val incomeId: Int?
)

data class BondPeriod(
    val number: Int,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val annualRate: BigDecimal?,
    /** The day when interest of the period is paid; only for types which pay it out separately. */
    val paymentDate: LocalDate? = null,
    val settlement: BondSettlement? = null,
    /** Empty when the rate is not known. */
    val rateSource: BondRateSource? = null
)

/** [quantity] and [nominalValue] cover only the bonds not redeemed yet. */
data class Bond(
    val id: Long,
    val accountId: Int,
    val type: BondType,
    val series: String,
    val quantity: Int,
    val purchasePrice: BigDecimal,
    val nominalValue: BigDecimal,
    val purchaseDate: LocalDate,
    val maturityDate: LocalDate,
    val recordedDate: LocalDate,
    val margin: BigDecimal?,
    val earlyRedemptionFee: BigDecimal?,
    val periods: List<BondPeriod>,
    val purchasedQuantity: Int = quantity,
    /** Whether the purchase took money from the account. */
    val deductedFromAccount: Boolean
)

data class CreateBondRequest(
    val accountId: Int,
    val type: BondType,
    // Not an Int, so that a fractional quantity is rejected instead of being truncated.
    val quantity: BigDecimal,
    val firstPeriodRate: BigDecimal,
    val margin: BigDecimal? = null,
    val earlyRedemptionFee: BigDecimal? = null,
    val purchasePrice: BigDecimal? = null,
    val purchaseDate: LocalDate? = null,
    val deductFromAccount: Boolean? = null
)

data class BondRedemption(
    val available: Boolean,
    val deduction: BigDecimal,
    val grossProfit: BigDecimal,
    val tax: BigDecimal,
    val netProfit: BigDecimal,
    val payout: BigDecimal
)

data class BondValuation(
    val date: LocalDate,
    val accruedInterest: BigDecimal,
    val currentValue: BigDecimal,
    val estimated: Boolean,
    val ifRedeemedToday: BondRedemption?
)

data class BondDetails(
    val id: Long,
    val accountId: Int,
    val type: BondType,
    val series: String,
    val quantity: Int,
    val purchasePrice: BigDecimal,
    val nominalValue: BigDecimal,
    val purchaseDate: LocalDate,
    val maturityDate: LocalDate,
    val recordedDate: LocalDate,
    val margin: BigDecimal?,
    val earlyRedemptionFee: BigDecimal?,
    val periods: List<BondPeriod>,
    val valuation: BondValuation,
    val purchasedQuantity: Int = quantity,
    /** Numbers of periods whose missing rate holds back a payout that is already due. */
    val missingRates: List<Int>,
    val maturityPaymentDate: LocalDate,
    val deductedFromAccount: Boolean
)

data class BondRate(val number: Int, val annualRate: BigDecimal)

data class UpdateBondRatesRequest(
    // Without this, Jackson puts null elements into the list despite its Kotlin type.
    @param:JsonSetter(contentNulls = Nulls.FAIL) val rates: List<BondRate>
)

data class RedeemBondRequest(
    // Not an Int, so that a fractional quantity is rejected instead of being truncated.
    val quantity: BigDecimal,
    val price: BigDecimal,
    val redemptionDate: LocalDate? = null
)

data class RedeemedUnits(val redemptionDate: LocalDate, val quantity: Int)

/** One redemption; [quantity] and [nominalValue] cover only the bonds redeemed by it. */
data class ClosedBond(
    val redemptionId: Long,
    val id: Long,
    val accountId: Int,
    val type: BondType,
    val series: String,
    val quantity: Int,
    val nominalValue: BigDecimal,
    val purchasedQuantity: Int,
    val purchasePrice: BigDecimal,
    val purchaseDate: LocalDate,
    val maturityDate: LocalDate,
    val recordedDate: LocalDate,
    val margin: BigDecimal?,
    val earlyRedemptionFee: BigDecimal?,
    val periods: List<BondPeriod>,
    val redemptionDate: LocalDate,
    val price: BigDecimal?,
    val payout: BigDecimal,
    val netProfit: BigDecimal,
    val grossInterest: BigDecimal?,
    val tax: BigDecimal?,
    val maturityPaymentDate: LocalDate? = null
)

/** Maps one row of a bond joined with its periods, so the bond holds only the period of that row. */
val bondWithPeriodMapper: (row: ResultSet, _: Any?) -> Bond = { row, _ ->
    Bond(
        row.getLong("id"),
        row.getInt("account_id"),
        BondType.valueOf(row.getString("type")),
        row.getString("series") as String,
        row.getInt("quantity"),
        row.getBigDecimal("purchase_price") as BigDecimal,
        row.getBigDecimal("nominal_value") as BigDecimal,
        row.getDate("purchase_date").toLocalDate() as LocalDate,
        row.getDate("maturity_date").toLocalDate() as LocalDate,
        row.getDate("recorded_date").toLocalDate() as LocalDate,
        row.getBigDecimal("margin"),
        row.getBigDecimal("early_redemption_fee"),
        listOf(
            BondPeriod(
                row.getInt("number"),
                row.getDate("start_date").toLocalDate() as LocalDate,
                row.getDate("end_date").toLocalDate() as LocalDate,
                row.getBigDecimal("annual_rate"),
                rateSource = row.getBigDecimal("annual_rate")?.let {
                    row.getString("rate_source")?.let(BondRateSource::valueOf) ?: BondRateSource.MANUAL
                },
                settlement = row.getDate("settled_date")?.let {
                    val gross = row.getBigDecimal("period_gross_interest")
                    val tax = row.getBigDecimal("period_tax")
                    BondSettlement(it.toLocalDate(), gross, tax, gross - tax)
                }
            )
        ),
        row.getInt("purchased_quantity"),
        row.getBoolean("deducted_from_account")
    )
}

/** Maps one row of a redemption joined with the periods of its bond, like [bondWithPeriodMapper]. */
val closedBondWithPeriodMapper: (row: ResultSet, _: Any?) -> ClosedBond = { row, index ->
    val bond = bondWithPeriodMapper(row, index)
    ClosedBond(
        redemptionId = row.getLong("redemption_id"),
        id = bond.id,
        accountId = bond.accountId,
        type = bond.type,
        series = bond.series,
        quantity = bond.quantity,
        nominalValue = bond.nominalValue,
        purchasedQuantity = bond.purchasedQuantity,
        purchasePrice = bond.purchasePrice,
        purchaseDate = bond.purchaseDate,
        maturityDate = bond.maturityDate,
        recordedDate = bond.recordedDate,
        margin = bond.margin,
        earlyRedemptionFee = bond.earlyRedemptionFee,
        periods = bond.periods,
        redemptionDate = row.getDate("redemption_date").toLocalDate() as LocalDate,
        price = row.getBigDecimal("price"),
        payout = row.getBigDecimal("payout") as BigDecimal,
        netProfit = row.getBigDecimal("net_profit") as BigDecimal,
        grossInterest = row.getBigDecimal("gross_interest"),
        tax = row.getBigDecimal("tax")
    )
}

val bondMaturityRedemptionMapper: (row: ResultSet, _: Any?) -> BondMaturityRedemption = { row, _ ->
    BondMaturityRedemption(
        row.getLong("id"),
        row.getDate("redemption_date").toLocalDate() as LocalDate,
        row.getInt("quantity"),
        row.getBigDecimal("payout") as BigDecimal,
        row.getBigDecimal("gross_interest") as BigDecimal,
        row.getBigDecimal("tax") as BigDecimal,
        row.getInt("income_id").takeUnless { row.wasNull() }
    )
}

val redeemedUnitsMapper: (row: ResultSet, _: Any?) -> RedeemedUnits = { row, _ ->
    RedeemedUnits(row.getDate("redemption_date").toLocalDate() as LocalDate, row.getInt("quantity"))
}
