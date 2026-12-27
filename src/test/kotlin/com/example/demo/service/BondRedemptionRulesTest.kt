package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import com.example.demo.entity.RedeemedUnits
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class BondRedemptionRulesTest {

    private val paymentDate = LocalDate.of(2026, 12, 14)

    @Test
    fun `should entitle all bought bonds when none was redeemed`() {
        entitled() shouldBe 100
    }

    @ParameterizedTest(name = "40 redeemed on {0}")
    @CsvSource("2026-10-12,60", "2026-12-13,60", "2026-12-14,60", "2026-12-15,100", "2027-01-20,100")
    fun `should not entitle bonds redeemed until the payment date`(redemptionDate: String, expected: Int) {
        entitled(redemptionDate to 40) shouldBe expected
    }

    @Test
    fun `should count several redemptions in any order`() {
        val before = "2026-12-10" to 10
        val onPaymentDate = "2026-12-14" to 20
        val after = "2026-12-15" to 30

        // 100 - 10 - 20
        entitled(before, onPaymentDate, after) shouldBe 70
        entitled(before, after, onPaymentDate) shouldBe 70
        entitled(onPaymentDate, before, after) shouldBe 70
        entitled(onPaymentDate, after, before) shouldBe 70
        entitled(after, before, onPaymentDate) shouldBe 70
        entitled(after, onPaymentDate, before) shouldBe 70
    }

    @Test
    fun `should count each of equal redemptions`() {
        entitled("2026-12-14" to 20, "2026-12-14" to 20) shouldBe 60
    }

    @Test
    fun `should entitle no bonds when all were redeemed until the payment date`() {
        entitled("2026-12-14" to 60, "2026-11-05" to 40) shouldBe 0
    }

    @Test
    fun `should entitle all bonds when all were redeemed after the payment date`() {
        entitled("2026-12-15" to 60, "2026-12-16" to 40) shouldBe 100
    }

    @ParameterizedTest(name = "{0} with rates {2} on {3}")
    @CsvSource(
        // Example 5: 100.12 x 0.8 = 80.096 and x 1.2 = 120.144, estimated x 1.5 = 150.18
        "ROR,2026-10-15,4.00;-;4.00,2026-12-26,80.10,120.14",
        "ROR,2026-10-15,4.00,2026-12-26,80.10,150.18",
        // 115.37: 92.296 and 138.444
        "EDO,2024-08-20,6.80;6.20;4.90,2026-12-26,92.30,138.44",
        // 115.89 estimated: 92.712 and 173.835
        "EDO,2024-08-20,6.80;6.20,2026-12-26,92.72,173.83",
        // exactly 100.00 on the purchase day
        "EDO,2024-08-20,6.80,2024-08-20,80.00,120.00",
        // 100.01 (1 day at 4% / 12): 80.008 and 120.012
        "ROR,2026-10-15,4.00,2026-10-16,80.01,120.01",
        // the day decides: 113.42 on 2026-08-20 gives 90.736 and 136.104
        "EDO,2024-08-20,6.80;6.20;4.90,2026-08-20,90.74,136.10",
        // 100.30: 80.24 and 120.36, nothing to round
        "OTS,2026-11-01,2.00,2026-12-26,80.24,120.36"
    )
    fun `should round price range inwards`(
        type: BondType, purchaseDate: String, rates: String, date: LocalDate, min: BigDecimal, max: BigDecimal
    ) {
        listOf(1, 2, 100, 1_000_000).forEach { quantity ->
            val range = BondRedemptionRules.priceRange(bond(type, purchaseDate, rates, quantity), date)

            range.start shouldBe min
            range.endInclusive shouldBe max
        }
    }

    // Example 5: 199.24 is the amount for two bonds.
    @ParameterizedTest
    @CsvSource("4.00;-;4.00", "4.00")
    fun `should not contain the total price of two bonds`(rates: String) {
        val range = BondRedemptionRules.priceRange(
            bond(BondType.ROR, "2026-10-15", rates, quantity = 2), LocalDate.of(2026, 12, 26)
        )

        (BigDecimal("199.24") in range) shouldBe false
        (BigDecimal("99.62") in range) shouldBe true
    }

    private fun entitled(vararg redemptions: Pair<String, Int>) = BondRedemptionRules.entitledQuantity(
        purchasedQuantity = 100,
        redemptions = redemptions.map { (date, quantity) -> RedeemedUnits(LocalDate.parse(date), quantity) },
        paymentDate = paymentDate
    )

    /** Rates are written as "4.00;-;3.75", "-" or nothing when not entered yet. */
    private fun bond(type: BondType, purchaseDate: String, rates: String, quantity: Int): Bond {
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
            purchasePrice = BigDecimal("99.90"),
            nominalValue = BigDecimal("${quantity * 100}.00"),
            purchaseDate = start,
            maturityDate = periods.last().endDate,
            recordedDate = start,
            margin = if (type.variableRate) BigDecimal("1.50") else null,
            earlyRedemptionFee = if (type == BondType.OTS) null else BigDecimal("2.00"),
            periods = periods,
            deductedFromAccount = true
        )
    }
}
