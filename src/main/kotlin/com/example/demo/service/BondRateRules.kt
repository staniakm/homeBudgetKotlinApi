package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondRateSource
import com.example.demo.entity.BondType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth

/** Which rates are fetched automatically, when and how they are calculated. */
object BondRateRules {

    private const val FIXING_DAYS_BEFORE_MONTH = 10
    private const val DAYS_AFTER_FIXING = 3
    private const val CPI_PUBLICATION_DAY = 16
    private val MAX_RATE = BigDecimal(100)

    /** Null for types whose rates are all known at purchase. */
    fun source(type: BondType): BondRateSource? = when {
        !type.variableRate -> null
        type == BondType.ROR || type == BondType.DOR -> BondRateSource.NBP
        else -> BondRateSource.GUS
    }

    /** Periods without a rate, starting at the latest next month; the first one is entered at purchase. */
    fun periodsToFill(bond: Bond, today: LocalDate): List<BondPeriod> {
        if (source(bond.type) == null) return emptyList()
        val startBefore = startLimit(today)
        return bond.periods.filter { it.number > 1 && it.annualRate == null && it.startDate < startBefore }
    }

    /** Rates are looked for only for periods starting before this day. */
    fun startLimit(today: LocalDate): LocalDate = YearMonth.from(today).plusMonths(2).atDay(1)

    /** The day whose NBP reference rate applies to a period starting on [startDate]. */
    fun nbpFixingDate(startDate: LocalDate): LocalDate =
        BusinessCalendar.minusBusinessDays(startDate.withDayOfMonth(1), FIXING_DAYS_BEFORE_MONTH)

    /** The month whose inflation applies to a period starting on [startDate]. */
    fun cpiMonth(startDate: LocalDate): YearMonth = YearMonth.from(startDate).minusMonths(2)

    fun isAvailable(type: BondType, startDate: LocalDate, today: LocalDate): Boolean = when (source(type)) {
        null -> false
        // Later than the fixing day, so that a file not yet updated by NBP is not read.
        BondRateSource.NBP -> today >= BusinessCalendar.plusBusinessDays(nbpFixingDate(startDate), DAYS_AFTER_FIXING)
        else -> {
            val announcement = YearMonth.from(startDate).minusMonths(1)
            // The value for January is revised in March, and the issuer keeps the one from February.
            today >= announcement.atDay(CPI_PUBLICATION_DAY) &&
                (startDate.month != Month.MARCH || today <= announcement.atEndOfMonth())
        }
    }

    /** [index] is in percent. Null when the result is rejected. */
    fun annualRate(index: BigDecimal, margin: BigDecimal): BigDecimal? =
        (index.max(BigDecimal.ZERO) + margin).takeIf { it <= MAX_RATE && it.hasMaxDecimals(4) }
}
