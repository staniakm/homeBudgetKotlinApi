package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import java.math.BigDecimal
import java.time.LocalDate

/**
 * A bond recorded on its purchase day.
 * Rates are written as "4.00;-;3.75": one for each period from the first, "-" or nothing when not entered yet.
 */
internal fun testBond(
    type: BondType, purchaseDate: String, rates: String, quantity: Int = 100, price: String = "100.00"
): Bond {
    val start = LocalDate.parse(purchaseDate)
    val knownRates = rates.split(";").map { rate -> rate.takeIf { it != "-" }?.let { BigDecimal(it) } }
    val periods = (1..type.periodCount).map { number ->
        BondPeriod(
            number = number,
            startDate = start.plusMonths((number - 1) * type.monthsPerPeriod),
            endDate = start.plusMonths(number * type.monthsPerPeriod),
            annualRate = knownRates.getOrNull(number - 1)
        )
    }
    return Bond(
        id = 7,
        accountId = 1,
        type = type,
        series = "${type}0000",
        quantity = quantity,
        purchasePrice = BigDecimal(price),
        nominalValue = BigDecimal("${quantity * 100}.00"),
        purchaseDate = start,
        maturityDate = periods.last().endDate,
        recordedDate = start,
        margin = if (type.variableRate) BigDecimal("0") else null,
        earlyRedemptionFee = if (type == BondType.OTS) null else BigDecimal("0.50"),
        periods = periods,
        purchasedQuantity = quantity,
        deductedFromAccount = true
    )
}
