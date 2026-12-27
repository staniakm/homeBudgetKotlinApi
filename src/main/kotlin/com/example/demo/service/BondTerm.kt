package com.example.demo.service

import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val SERIES_DATE_FORMAT = DateTimeFormatter.ofPattern("MMyy")

object BondTerm {

    fun periodEnd(type: BondType, purchaseDate: LocalDate, number: Int): LocalDate =
        // Always counted from the purchase date, so that a short month does not shift the later periods.
        purchaseDate.plusMonths(number * type.monthsPerPeriod)

    fun maturityDate(type: BondType, purchaseDate: LocalDate): LocalDate =
        periodEnd(type, purchaseDate, type.periodCount)

    fun maturityPaymentDate(maturityDate: LocalDate): LocalDate = BusinessCalendar.nextOrSame(maturityDate)

    /** Null for types whose interest is not paid out separately, but together with the redemption. */
    fun paymentDate(type: BondType, endDate: LocalDate): LocalDate? =
        if (type.paysInterestOut) BusinessCalendar.nextOrSame(endDate) else null

    fun series(type: BondType, maturityDate: LocalDate): String =
        type.name + maturityDate.format(SERIES_DATE_FORMAT)

    fun periods(type: BondType, purchaseDate: LocalDate, firstPeriodRate: BigDecimal): List<BondPeriod> =
        (1..type.periodCount).map { number ->
            BondPeriod(
                number = number,
                startDate = periodEnd(type, purchaseDate, number - 1),
                endDate = periodEnd(type, purchaseDate, number),
                annualRate = firstPeriodRate.takeIf { number == 1 || !type.variableRate }
            )
        }
}
