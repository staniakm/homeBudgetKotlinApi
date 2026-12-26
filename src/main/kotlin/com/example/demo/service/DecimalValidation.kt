package com.example.demo.service

import java.math.BigDecimal

private val MAX_PERCENT = BigDecimal("100")

internal fun BigDecimal.isPercent() = this >= BigDecimal.ZERO && this <= MAX_PERCENT

internal fun BigDecimal.hasMaxDecimals(max: Int) = stripTrailingZeros().scale() <= max

/** A zero such as 0e-999999999 passes validation, but the database driver cannot send its huge exponent. */
internal fun BigDecimal.withPlainZero(): BigDecimal = if (signum() == 0) BigDecimal.ZERO else this
