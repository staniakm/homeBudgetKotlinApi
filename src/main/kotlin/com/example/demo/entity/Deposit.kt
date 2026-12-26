package com.example.demo.entity

import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDate

data class Deposit(
    val id: Long,
    val name: String,
    val accountId: Int,
    val amount: BigDecimal,
    val annualRate: BigDecimal,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val autoRenew: Boolean,
    val earlyCloseInterestPercent: BigDecimal
)

data class CreateDepositRequest(
    val name: String,
    val accountId: Int,
    val amount: BigDecimal,
    val annualRate: BigDecimal,
    val endDate: LocalDate,
    val startDate: LocalDate? = null,
    val autoRenew: Boolean? = null,
    val earlyCloseInterestPercent: BigDecimal? = null,
    val deductFromAccount: Boolean? = null
)

data class DepositProfit(
    val grossInterest: BigDecimal,
    val tax: BigDecimal,
    val netInterest: BigDecimal,
    val payout: BigDecimal
)

data class DepositDetails(
    val id: Long,
    val name: String,
    val accountId: Int,
    val amount: BigDecimal,
    val annualRate: BigDecimal,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val autoRenew: Boolean,
    val earlyCloseInterestPercent: BigDecimal,
    val atMaturity: DepositProfit,
    val accruedInterest: BigDecimal,
    val ifClosedToday: DepositProfit,
    val lostNetInterest: BigDecimal
)

data class UpdateDepositRequest(val autoRenew: Boolean? = null)

data class CloseDepositRequest(val grossInterest: BigDecimal? = null, val tax: BigDecimal? = null)

data class ClosedDeposit(
    val id: Long,
    val name: String,
    val accountId: Int,
    val amount: BigDecimal,
    val annualRate: BigDecimal,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val closedDate: LocalDate,
    val grossInterest: BigDecimal,
    val tax: BigDecimal,
    val netInterest: BigDecimal,
    val payout: BigDecimal,
    val renewedDepositId: Long? = null
)

val closedDepositMapper: (row: ResultSet, _: Any?) -> ClosedDeposit = { row, _ ->
    ClosedDeposit(
        row.getLong("id"),
        row.getString("name") as String,
        row.getInt("account_id"),
        row.getBigDecimal("amount") as BigDecimal,
        row.getBigDecimal("annual_rate") as BigDecimal,
        row.getDate("start_date").toLocalDate() as LocalDate,
        row.getDate("end_date").toLocalDate() as LocalDate,
        row.getDate("closed_date").toLocalDate() as LocalDate,
        row.getBigDecimal("gross_interest") as BigDecimal,
        row.getBigDecimal("tax") as BigDecimal,
        row.getBigDecimal("net_interest") as BigDecimal,
        row.getBigDecimal("payout") as BigDecimal,
        row.getObject("renewed_deposit_id", Long::class.javaObjectType)
    )
}

val depositMapper: (row: ResultSet, _: Any?) -> Deposit = { row, _ ->
    Deposit(
        row.getLong("id"),
        row.getString("name") as String,
        row.getInt("account_id"),
        row.getBigDecimal("amount") as BigDecimal,
        row.getBigDecimal("annual_rate") as BigDecimal,
        row.getDate("start_date").toLocalDate() as LocalDate,
        row.getDate("end_date").toLocalDate() as LocalDate,
        row.getBoolean("auto_renew"),
        row.getBigDecimal("early_close_interest_percent") as BigDecimal
    )
}
