package com.example.demo.entity

import java.math.BigDecimal
import java.time.LocalDate

/** The NBP reference rate, in percent, in force from [effectiveFrom]. */
data class NbpRate(val effectiveFrom: LocalDate, val rate: BigDecimal)
