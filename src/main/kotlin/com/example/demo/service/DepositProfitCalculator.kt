package com.example.demo.service

import com.example.demo.entity.Deposit
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.DepositProfit
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val TAX_RATE = BigDecimal("0.19")
private val HUNDRED = BigDecimal("100")
private val PERCENT_DAYS_IN_YEAR = BigDecimal("36500")

object DepositProfitCalculator {

    fun calculate(deposit: Deposit, today: LocalDate): DepositDetails {
        val atMaturity = profit(deposit.amount, interestUntil(deposit, deposit.endDate))
        val accruedInterest = interestUntil(deposit, minOf(today, deposit.endDate))
        val ifClosedToday = if (today < deposit.endDate) {
            profit(deposit.amount, keptInterest(accruedInterest, deposit.earlyCloseInterestPercent))
        } else {
            atMaturity
        }

        return DepositDetails(
            id = deposit.id,
            name = deposit.name,
            accountId = deposit.accountId,
            amount = deposit.amount,
            annualRate = deposit.annualRate,
            startDate = deposit.startDate,
            endDate = deposit.endDate,
            autoRenew = deposit.autoRenew,
            earlyCloseInterestPercent = deposit.earlyCloseInterestPercent,
            atMaturity = atMaturity,
            accruedInterest = accruedInterest,
            ifClosedToday = ifClosedToday,
            lostNetInterest = atMaturity.netInterest - ifClosedToday.netInterest
        )
    }

    // Tax is rounded up to a full grosz.
    fun taxOn(grossInterest: BigDecimal): BigDecimal = (grossInterest * TAX_RATE).setScale(2, RoundingMode.UP)

    private fun interestUntil(deposit: Deposit, date: LocalDate): BigDecimal {
        val days = BigDecimal.valueOf(ChronoUnit.DAYS.between(deposit.startDate, date))
        return (deposit.amount * deposit.annualRate * days).divide(PERCENT_DAYS_IN_YEAR, 2, RoundingMode.HALF_UP)
    }

    private fun keptInterest(interest: BigDecimal, percent: BigDecimal): BigDecimal =
        (interest * percent).divide(HUNDRED, 2, RoundingMode.HALF_UP)

    private fun profit(amount: BigDecimal, grossInterest: BigDecimal): DepositProfit {
        val tax = taxOn(grossInterest)
        val netInterest = grossInterest - tax
        return DepositProfit(grossInterest, tax, netInterest, payout = amount + netInterest)
    }
}
