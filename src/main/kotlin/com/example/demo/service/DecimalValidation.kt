package com.example.demo.service

import java.math.BigDecimal

private val MAX_PERCENT = BigDecimal("100")

internal fun BigDecimal.isPercent() = this >= BigDecimal.ZERO && this <= MAX_PERCENT

internal fun BigDecimal.hasMaxDecimals(max: Int) = stripTrailingZeros().scale() <= max
