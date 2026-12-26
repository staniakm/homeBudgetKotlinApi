package com.example.demo.entity

import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDate

enum class BondType(val periodCount: Int, val monthsPerPeriod: Long, val variableRate: Boolean) {
    OTS(1, 3, false),
    ROR(12, 1, true),
    DOR(24, 1, true),
    TOS(3, 12, false),
    COI(4, 12, true),
    EDO(10, 12, true),
    ROS(6, 12, true),
    ROD(12, 12, true)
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
