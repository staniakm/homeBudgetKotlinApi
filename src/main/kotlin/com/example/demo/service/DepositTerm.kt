package com.example.demo.service

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

object DepositTerm {

    fun renewedEndDate(startDate: LocalDate, endDate: LocalDate): LocalDate {
        // Counted between calendar months, so that 31 January to 28 February is one month.
        val months = ChronoUnit.MONTHS.between(YearMonth.from(startDate), YearMonth.from(endDate))
        return if (months >= 1 && startDate.plusMonths(months) == endDate) {
            endDate.plusMonths(months)
        } else {
            endDate.plusDays(ChronoUnit.DAYS.between(startDate, endDate))
        }
    }
}
