package com.example.demo.service

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.math.BigDecimal
import java.time.YearMonth

object GusCpiParser {

    private const val JANUARY = 247
    private const val PREVIOUS_YEAR_IS_100 = 5
    private val ESTIMATE_FLAGS = setOf(29, 30, 306, 307)
    private val MIN_VALUE = BigDecimal(90)
    private val MAX_VALUE = BigDecimal(130)
    private val MAX_CHANGE = BigDecimal(4)
    private val HUNDRED = BigDecimal(100)
    // Without the second one, anything after the first value is silently ignored.
    private val mapper = ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

    // GUS changed the classification, and with it the indicator, in 2026.
    fun indicatorId(year: Int): Int = if (year < 2026) 1832 else 2728

    /** Yearly inflation by month, in percent: 3.1 for the published 103.1. */
    fun parse(json: ByteArray, year: Int): Map<YearMonth, BigDecimal> {
        val rows = try {
            mapper.readTree(json)
        } catch (e: IOException) {
            reject(year, "not JSON")
        }
        if (rows == null || !rows.isArray) reject(year, "not a list")

        val months = mutableSetOf<Int>()
        val values = mutableMapOf<YearMonth, BigDecimal>()
        rows.forEach { row ->
            if (row.number("id-wskaznik") != indicatorId(year)) reject(year, "other indicator")
            if (row.number("id-daty") != year) reject(year, "data of other year")
            if (row.number("id-sposob-prezentacji-miara") != PREVIOUS_YEAR_IS_100) reject(year, "other presentation")
            val month = row.number("id-okres")?.minus(JANUARY - 1)
            if (month == null || month !in 1..12) reject(year, "other period than a month")
            if (!months.add(month)) reject(year, "repeated month")

            // A rejected value is left out, as if the month was not published.
            val value = row.path("wartosc").takeIf { it.isNumber }?.decimalValue()
            if (value != null && value >= MIN_VALUE && value <= MAX_VALUE && value.hasMaxDecimals(1) &&
                row.number("id-flaga") !in ESTIMATE_FLAGS
            ) {
                values[YearMonth.of(year, month)] = value - HUNDRED
            }
        }
        return values
    }

    /** The value of the month, checked against the previous one. */
    fun indexFor(values: Map<YearMonth, BigDecimal>, month: YearMonth): BigDecimal {
        val value = values[month] ?: throw PublicDataException("GUS: no trusted value for $month")
        val previous = values[month.minusMonths(1)]
            ?: throw PublicDataException("GUS: no trusted value before $month")
        if ((value - previous).abs() > MAX_CHANGE) {
            throw PublicDataException("GUS: change from $previous to $value in $month is too large")
        }
        return value
    }

    private fun JsonNode.number(name: String): Int? = path(name).takeIf { it.isInt }?.intValue()

    private fun reject(year: Int, reason: String): Nothing =
        throw PublicDataException("GUS: data of $year rejected, $reason")
}
