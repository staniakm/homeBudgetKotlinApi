package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondSettlement
import com.example.demo.entity.BondType
import com.example.demo.entity.RedeemedUnits
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class BondSettlementRulesTest {

    /**
     * Period 1 is paid on Thursday 2026-11-12, period 2 ends on Saturday 2026-12-12 and is paid on Monday 2026-12-14,
     * period 3 is paid on 2027-01-12, and the bond matures on Tuesday 2027-10-12. Only the first rate is known.
     */
    private val ror = testBond(BondType.ROR, "2026-10-12", "4.00")

    /** Matures on Saturday 2026-12-26, paid on Monday 2026-12-28. */
    private val maturingRor = testBond(BondType.ROR, "2025-12-26", "4.00")

    /** Matures on Sunday 2034-08-20, paid on Monday 2034-08-21. */
    private val edo = testBond(BondType.EDO, "2024-08-20", "6.80;5;5;5;5;5;5;5;5")

    @ParameterizedTest(name = "on {0}: {1}")
    @CsvSource(
        "2026-11-11,", "2026-11-12,1", "2026-12-13,1", "2026-12-14,1 2",
        "2027-10-12,1 2 3 4 5 6 7 8 9 10 11", // interest for the last period is paid with the bond
        "2028-01-01,1 2 3 4 5 6 7 8 9 10 11"
    )
    fun `should make interest due on payment day`(today: String, expected: String?) {
        duePeriods(ror, today) shouldBe numbers(expected)
    }

    @ParameterizedTest(name = "recorded on {0}: {1}")
    @CsvSource("2026-11-12,1 2", "2026-11-13,2", "2026-12-13,2", "2026-12-14,2", "2026-12-15,")
    fun `should not make interest paid before bond was recorded due`(recordedDate: LocalDate, expected: String?) {
        duePeriods(ror.copy(recordedDate = recordedDate), "2026-12-26") shouldBe numbers(expected)
    }

    @Test
    fun `should make interest due only when some bonds are entitled to it`() {
        duePeriods(ror, "2026-12-26", "2026-12-14" to 60, "2026-12-10" to 40) shouldBe listOf(1)
        duePeriods(ror, "2026-12-26", "2026-12-14" to 99) shouldBe listOf(1, 2)
        duePeriods(ror, "2026-12-26", "2026-12-15" to 100) shouldBe listOf(1, 2)
    }

    @Test
    fun `should count bonds from purchased quantity`() {
        val closed = ror.copy(quantity = 0, nominalValue = BigDecimal("0.00"))
        duePeriods(closed, "2026-12-26", "2026-12-15" to 100) shouldBe listOf(1, 2)
        missingRates(closed, "2026-12-26", "2026-12-15" to 100) shouldBe listOf(2)

        isMaturityDue(maturingRor.copy(quantity = 0), "2026-12-28") shouldBe true
        isMaturityDue(maturingRor.copy(quantity = 60), "2026-12-28", "2026-12-10" to 100) shouldBe false
    }

    @Test
    fun `should return settled periods too`() {
        val settlement = BondSettlement(
            LocalDate.of(2026, 11, 12), BigDecimal("33.00"), BigDecimal("6.27"), BigDecimal("26.73")
        )
        val settled = ror.copy(periods = ror.periods.map { if (it.number == 1) it.copy(settlement = settlement) else it })

        duePeriods(settled, "2026-12-26") shouldBe listOf(1, 2)
    }

    @ParameterizedTest
    @EnumSource(BondType::class, names = ["OTS", "TOS", "EDO", "ROS", "ROD"])
    fun `should have no due periods when bond pays interest only at redemption`(type: BondType) {
        duePeriods(testBond(type, "2020-08-20", "4;4;4"), "2040-01-01") shouldBe emptyList()
    }

    @ParameterizedTest
    @CsvSource("2026-12-26,false", "2026-12-27,false", "2026-12-28,true", "2026-12-29,true")
    fun `should make redemption due on the first working day since maturity`(today: String, due: Boolean) {
        isMaturityDue(maturingRor, today) shouldBe due
    }

    @Test
    fun `should make redemption due only for bonds left after early redemptions`() {
        isMaturityDue(maturingRor, "2026-12-28", "2026-05-04" to 60, "2026-12-10" to 39) shouldBe true
        isMaturityDue(maturingRor, "2026-12-28", "2026-05-04" to 60, "2026-12-10" to 40) shouldBe false
    }

    @ParameterizedTest(name = "on {0}: {1}")
    @CsvSource("2026-12-13,", "2026-12-14,2", "2027-01-11,2", "2027-01-12,2 3")
    fun `should report missing rates of due interest`(today: String, expected: String?) {
        missingRates(ror, today) shouldBe numbers(expected)
    }

    @Test
    fun `should not report rate which no bond or payout needs`() {
        missingRates(ror, "2026-12-26", "2026-12-14" to 100) shouldBe emptyList()
        missingRates(ror.copy(recordedDate = LocalDate.of(2026, 12, 15)), "2026-12-26") shouldBe emptyList()
        missingRates(testBond(BondType.ROR, "2026-10-12", "4.00;0"), "2026-12-26") shouldBe emptyList()
    }

    @Test
    fun `should report missing rate of last period only when redemption is due`() {
        val recordedLate = maturingRor.copy(recordedDate = LocalDate.of(2026, 12, 1))
        missingRates(recordedLate, "2026-12-27") shouldBe emptyList()
        missingRates(recordedLate, "2026-12-28") shouldBe listOf(12)
        missingRates(recordedLate, "2026-12-28", "2026-12-10" to 100) shouldBe emptyList()

        missingRates(maturingRor, "2026-12-27") shouldBe (2..11).toList()
        missingRates(maturingRor, "2026-12-28") shouldBe (2..12).toList()
    }

    @Test
    fun `should report missing rates of capitalizing bond only when redemption is due`() {
        missingRates(edo, "2034-08-20") shouldBe emptyList()
        missingRates(edo, "2034-08-21") shouldBe listOf(10)
        missingRates(edo, "2034-08-21", "2030-01-10" to 100) shouldBe emptyList()
        // All periods count, also those which ended before the bond was recorded.
        val recordedLate =
            testBond(BondType.EDO, "2024-08-20", "6.80;-;5;-").copy(recordedDate = LocalDate.of(2030, 1, 10))
        missingRates(recordedLate, "2034-08-21") shouldBe listOf(2, 4, 5, 6, 7, 8, 9, 10)
    }

    private fun duePeriods(bond: Bond, today: String, vararg redemptions: Pair<String, Int>) =
        BondSettlementRules.duePeriods(bond, units(redemptions), LocalDate.parse(today)).map { it.number }

    private fun isMaturityDue(bond: Bond, today: String, vararg redemptions: Pair<String, Int>) =
        BondSettlementRules.isMaturityDue(bond, units(redemptions), LocalDate.parse(today))

    private fun missingRates(bond: Bond, today: String, vararg redemptions: Pair<String, Int>) =
        BondSettlementRules.missingRates(bond, units(redemptions), LocalDate.parse(today))

    private fun units(redemptions: Array<out Pair<String, Int>>) =
        redemptions.map { (date, quantity) -> RedeemedUnits(LocalDate.parse(date), quantity) }

    private fun numbers(text: String?) = text?.split(" ")?.map { it.toInt() } ?: emptyList()
}
