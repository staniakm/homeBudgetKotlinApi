package com.example.demo.entity

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDate

/** [capitalized] interest is added to the capital after each period; otherwise it is paid out. */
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

    companion object {
        // By default Jackson also accepts a number, as a position in this list.
        @JvmStatic
        @JsonCreator
        fun fromName(name: String): BondType = valueOf(name)
    }
}

data class BondPeriod(
    val number: Int,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val annualRate: BigDecimal?
)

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
    val periods: List<BondPeriod>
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
    val valuation: BondValuation
)

data class BondRate(val number: Int, val annualRate: BigDecimal)

data class UpdateBondRatesRequest(
    // Without this, Jackson puts null elements into the list despite its Kotlin type.
    @param:JsonSetter(contentNulls = Nulls.FAIL) val rates: List<BondRate>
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
                row.getBigDecimal("annual_rate")
            )
        )
    )
}
