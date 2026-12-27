package com.example.demo.controller

import com.example.demo.service.BondRateUpdateService
import com.fasterxml.jackson.databind.JsonNode
import org.springframework.beans.factory.annotation.Autowired

/** Shared requests of the tests of rates fetched automatically. */
abstract class BondRateHttpTest : BondHttpTest() {

    @Autowired
    protected lateinit var bondRateUpdateService: BondRateUpdateService

    protected fun updateOn(date: String) = on(date) { bondRateUpdateService.updateMissing() }

    /** Number, rate and source of every period; a dash means an empty column. */
    protected fun rates(bondId: Long = 1): List<String> = jdbcTemplate.queryForList(
        """select concat_ws(' ', number, coalesce(to_char(annual_rate, 'FM990.00'), '-'), coalesce(rate_source, '-'))
            from bond_period where bond_id = $bondId order by number""",
        String::class.java
    ).map { it.toString() }

    protected fun rate(number: Int, bondId: Long = 1): String = rates(bondId)[number - 1]

    /** Null stands for a JSON null. */
    protected fun rateSources(bond: JsonNode): List<String?> = bond["periods"].map { period ->
        check(period.has("rateSource")) { "No rateSource in $period" }
        period["rateSource"].takeUnless { it.isNull }?.asText()
    }

    /** 100 ROR without margin, bought and recorded on 2026-10-15. Period 2 runs from 11-15 to 12-15. */
    protected fun buyMonthlyBondInOctober() {
        on("2026-10-15") { buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50") }
    }

    /** 10 COI bought on 2026-01-10, so period 2 starts in January 2027. */
    protected fun buyInflationBond(type: String = "COI", margin: String = "1.50") {
        on("2026-12-01") { buy(type, 10, "4.75", "2026-01-10", margin = margin, fee = "2.00") }
    }

    /** EDO0125 bought on 2015-01-10 and recorded on 2024-01-10, so periods 2 to 10 have no rates. */
    protected fun buyOldLongBond() {
        on("2024-01-10") { buy("EDO", 10, "3.00", "2015-01-10", margin = "1.50", fee = "2.00") }
    }

    protected companion object {
        val OLD_LONG_BOND_RATES = listOf(
            "1 3.00 -", "2 1.50 GUS", "3 1.50 GUS", "4 4.00 GUS", "5 2.80 GUS", "6 4.10 GUS", "7 4.50 GUS",
            "8 9.30 GUS", "9 19.00 GUS", "10 8.10 GUS"
        )
    }
}
