package com.example.demo.controller

import com.example.demo.config.FakePublicDataClient.Companion.NBP_ARCHIVE
import com.example.demo.config.FakePublicDataClient.Companion.NBP_CURRENT
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal

/** Rates fetched from NBP and GUS. */
class BondRateUpdateTest : BondRateHttpTest() {

    @Test
    fun `should fill reference rate three business days after the fixing day and pay interest with it`() {
        on("2026-12-01") {
            buy("ROR", 100, "4.00", "2026-12-01", margin = "0", fee = "0.50")
            buy("DOR", 100, "4.15", "2026-12-01", margin = "0.15", fee = "0.70")
        }

        listOf("2026-12-18", "2026-12-20").forEach(::updateOn)
        rate(2, 1) shouldBe "2 - -"
        rate(2, 2) shouldBe "2 - -"
        publicData.requests.shouldBeEmpty()

        updateOn("2026-12-21")

        rate(2, 1) shouldBe "2 3.75 NBP"
        rate(2, 2) shouldBe "2 3.90 NBP"
        rate(3, 1) shouldBe "3 - -"
        publicData.requests shouldContainExactlyInAnyOrder listOf(NBP_ARCHIVE, NBP_CURRENT)

        settleOn("2027-02-01")

        settledPeriods() shouldContain "1 2 2027-02-01 31.00 5.89 25.11"
        settledPeriods() shouldContain "2 2 2027-02-01 33.00 6.27 26.73"
    }

    @Test
    fun `should use reference rate in force on the fixing day of each past period`() {
        on("2025-09-10") { buy("ROR", 100, "4.75", "2025-09-10", margin = "0", fee = "0.50") }

        updateOn("2026-12-26")

        rates() shouldBe listOf(
            "1 4.75 -", "2 4.75 NBP", "3 4.50 NBP", "4 4.25 NBP", "5 4.00 NBP", "6 4.00 NBP", "7 4.00 NBP",
            "8 3.75 NBP", "9 3.75 NBP", "10 3.75 NBP", "11 3.75 NBP", "12 3.75 NBP"
        )
    }

    @Test
    fun `should fill inflation rate from the sixteenth day of the month before the period`() {
        buyInflationBond("COI", "1.50")
        buyInflationBond("EDO", "2.00")
        buyInflationBond("ROS", "2.00")
        buyInflationBond("ROD", "2.50")

        updateOn("2026-12-15")

        (1L..4L).forEach { rate(2, it) shouldBe "2 - -" }
        publicData.requests.shouldBeEmpty()

        updateOn("2026-12-16")

        (1L..4L).map { rate(2, it) } shouldBe listOf("2 4.60 GUS", "2 5.10 GUS", "2 5.10 GUS", "2 5.60 GUS")
        (1L..4L).forEach { rate(3, it) shouldBe "3 - -" }
        publicData.requests shouldBe listOf("gus-2026.json")

        settleOn("2028-01-10")

        settledPeriods() shouldContain "1 2 2028-01-10 46.00 8.74 37.26"
    }

    @Test
    fun `should fill all past periods in one run and redeem with them once`() {
        buyOldLongBond()

        updateOn("2024-01-10")

        rates() shouldBe OLD_LONG_BOND_RATES
        publicData.requests.shouldBeUnique()
        balance() shouldBeEqualComparingTo BigDecimal("49000.00")

        settleOn("2025-01-10")

        storedRedemptions() shouldBe listOf("1 2025-01-10 10 - 1595.51 735.20 139.69")
        balance() shouldBeEqualComparingTo BigDecimal("50595.51")
    }

    @ParameterizedTest
    @ValueSource(strings = ["2025-02-16", "2025-02-28"])
    fun `should fill period starting in March with the value announced in February`(day: String) {
        on("2025-02-01") {
            buy("COI", 10, "4.00", "2022-03-15", margin = "1.00", fee = "2.00")
            // Its interest is paid on 2025-03-17, so the redemption would wait for this rate.
            bodyOf(putRates(1, 3 to "5.00"))
        }
        publicData.publishOnlyJanuary(2025, "105.3")

        updateOn("2025-02-15")
        rate(4) shouldBe "4 - -"

        updateOn(day)

        rates() shouldBe listOf("1 4.00 -", "2 - -", "3 5.00 -", "4 6.30 GUS")

        settleOn("2026-03-16")
        storedRedemptions() shouldBe listOf("1 2026-03-16 10 - 1051.03 63.00 11.97")
    }

    @ParameterizedTest
    @ValueSource(strings = ["2025-03-01", "2025-03-20", "2026-02-20"])
    fun `should leave period starting in March empty after February without asking GUS`(day: String) {
        on("2025-02-01") { buy("COI", 10, "4.00", "2022-03-15", margin = "1.00", fee = "2.00") }

        updateOn(day)

        rates() shouldBe listOf("1 4.00 -", "2 - -", "3 - -", "4 - -")
        publicData.requests.shouldBeEmpty()
    }

    @Test
    fun `should book late interest once with its payment day`() {
        buyMonthlyBondInOctober()
        settleOn("2026-11-16")
        val before = storedData()
        publicData.failNbp()
        listOf("2026-11-20", "2026-12-16").forEach(::updateOn)
        storedData() shouldBe before

        publicData.reset()
        repeat(2) { updateOn("2026-12-20") }

        rates().take(4) shouldBe listOf("1 4.00 -", "2 3.75 NBP", "3 3.75 NBP", "4 - -")
        incomes() shouldBe listOf("2026-11-16 26.73 Odsetki: ROR1027", "2026-12-15 25.11 Odsetki: ROR1027")
        balance() shouldBeEqualComparingTo BigDecimal("40051.84")

        updateOn("2026-12-21")

        rate(4) shouldBe "4 3.75 NBP"
        incomes().size shouldBe 2
        balance() shouldBeEqualComparingTo BigDecimal("40051.84")
    }

    @Test
    fun `should not change booked amounts`() {
        buyMonthlyBondInOctober()
        settleOn("2026-11-16")
        // A correction would now change the interest of period 1.
        setRateInDatabase(1, 1, "8.00")

        updateOn("2026-12-20")

        rate(2) shouldBe "2 3.75 NBP"
        rate(1) shouldBe "1 8.00 -"
        settledPeriods() shouldBe listOf("1 1 2026-11-16 33.00 6.27 26.73", "1 2 2026-12-15 31.00 5.89 25.11")
        balance() shouldBeEqualComparingTo BigDecimal("40051.84")
    }

    @Test
    fun `should keep rate entered by hand`() {
        buyMonthlyBondInOctober()
        on("2026-12-01") { bodyOf(putRates(1, 2 to "3.80")) }

        updateOn("2026-12-20")

        rates().take(3) shouldBe listOf("1 4.00 -", "2 3.80 -", "3 3.75 NBP")
        settledPeriods() shouldContain "1 2 2026-12-15 32.00 6.08 25.92"
        rateSources(findBonds().single()).take(4) shouldBe listOf("MANUAL", "MANUAL", "NBP", null)
    }

    @ParameterizedTest
    @CsvSource("3.75", "3.80")
    fun `should treat fetched rate changed by hand as manual`(newRate: String) {
        buyMonthlyBondInOctober()
        updateOn("2026-12-20")
        rate(2) shouldBe "2 3.75 NBP"

        val answer = objectMapper.readTree(bodyOf(putRates(1, 2 to newRate)))

        rateSources(answer).take(4) shouldBe listOf("MANUAL", "MANUAL", "NBP", null)
        rate(2) shouldBe "2 $newRate -"

        updateOn("2026-12-21")

        rate(2) shouldBe "2 $newRate -"
    }

    @Test
    fun `should show source of every rate in all answers`() {
        val fixed = objectMapper.readTree(on("2026-12-01") { buy("TOS", 1, "4.40", "2026-12-01", fee = "1.00") })
        val threeMonths = objectMapper.readTree(buy("OTS", 1, "2.00", "2026-12-01"))
        rateSources(fixed) shouldBe List(3) { "MANUAL" }
        rateSources(threeMonths) shouldBe listOf("MANUAL")
        val created = objectMapper.readTree(buy("COI", 10, "4.75", "2026-01-10", margin = "1.50", fee = "2.00"))
        rateSources(created) shouldBe listOf("MANUAL", null, null, null)

        updateOn("2026-12-26")

        val expected = listOf("MANUAL", "GUS", null, null)
        rateSources(findBonds().single { it["id"].asLong() == 3L }) shouldBe expected

        val redeemed = objectMapper.readTree(bodyOf(redeem(3, redemptionJson("10", "100.00"))))

        rateSources(redeemed) shouldBe expected
        rateSources(findClosed().single()) shouldBe expected
    }

    @ParameterizedTest
    @ValueSource(strings = ["unavailable", "html", "too high", "jump", "missing year"])
    fun `should save nothing when inflation cannot be read or trusted`(problem: String) {
        buyInflationBond()
        when (problem) {
            "unavailable" -> publicData.fail("gus-2026.json")
            "html" -> publicData.replace("gus-2026.json", "<html><body>Service unavailable</body></html>")
            "too high" -> publicData.replaceGusValue(2026, 11, "1031")
            // October is 103.5, so this is a change of 4.1 points.
            "jump" -> publicData.replaceGusValue(2026, 11, "107.6")
            else -> publicData.replace("gus-2026.json", "[]")
        }
        val before = storedData()

        updateOn("2026-12-20")

        storedData() shouldBe before
        publicData.requests shouldContain "gus-2026.json"
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "archive unavailable", "current unavailable", "html", "doctype", "current differs", "wrong entry"
        ]
    )
    fun `should save no reference rate when NBP cannot be read or trusted`(problem: String) {
        on("2025-09-10") {
            buy("ROR", 100, "4.75", "2025-09-10", margin = "0", fee = "0.50")
            buy("DOR", 100, "4.90", "2025-09-10", margin = "0.15", fee = "0.70")
        }
        val latest = Regex("""(obowiazuje_od="2026-03-05">\s*<pozycja\s+id="ref"\s+oprocentowanie=")3,75""")
        val current = Regex("""(id="ref"[^>]*?oprocentowanie=")3,75""")
        fun change(name: String, pattern: Regex, value: String) {
            val original = publicData.text(name)
            check(pattern.containsMatchIn(original)) { "Fixture $name has changed" }
            publicData.replace(name, pattern.replace(original) { it.groupValues[1] + value })
        }
        when (problem) {
            "archive unavailable" -> publicData.fail(NBP_ARCHIVE)
            "current unavailable" -> publicData.fail(NBP_CURRENT)
            "html" -> publicData.replace(NBP_ARCHIVE, "<html><body>Access denied</body></html>")
            "doctype" -> publicData.replace(
                NBP_ARCHIVE,
                publicData.text(NBP_ARCHIVE).replaceFirst(
                    "<stopy_procentowe_archiwum", "<!DOCTYPE stopy_procentowe_archiwum><stopy_procentowe_archiwum"
                )
            )
            "current differs" -> change(NBP_CURRENT, current, "3,50")
            else -> {
                change(NBP_ARCHIVE, latest, "35,75")
                change(NBP_CURRENT, current, "35,75")
            }
        }
        val before = storedData()

        updateOn("2026-12-26")

        storedData() shouldBe before
    }

    @Test
    fun `should fill reference rates when GUS is unavailable`() {
        buyMonthlyBondInOctober()
        buyInflationBond()
        publicData.fail("gus-2026.json")

        updateOn("2026-12-20")

        rate(2, 1) shouldBe "2 3.75 NBP"
        rate(2, 2) shouldBe "2 - -"
    }

    @Test
    fun `should fill inflation rates when NBP is unavailable`() {
        buyMonthlyBondInOctober()
        buyInflationBond()
        publicData.failNbp()

        updateOn("2026-12-20")

        rate(2, 1) shouldBe "2 - -"
        rate(2, 2) shouldBe "2 4.60 GUS"
    }

    @Test
    fun `should leave empty only the period whose value is rejected`() {
        buyOldLongBond()
        publicData.replaceGusValue(2021, 11, "1078")

        updateOn("2024-01-10")

        rates() shouldBe OLD_LONG_BOND_RATES.map { if (it.startsWith("8 ")) "8 - -" else it }
    }

    @Test
    fun `should keep values fetched before GUS fails and fetch the rest next time`() {
        buyOldLongBond()
        // As after too many requests: the third one fails and so would every later one.
        publicData.beforeResponse = {
            if (publicData.requests.size >= 3) publicData.fail(it)
        }

        updateOn("2024-01-10")

        // No more questions to this source after the first error.
        publicData.requests.size shouldBe 3
        val saved = rates().drop(1).filterNot { it.endsWith("- -") }
        saved.isNotEmpty() shouldBe true
        (saved.size < 9) shouldBe true
        saved.forEach { OLD_LONG_BOND_RATES shouldContain it }

        publicData.reset()
        updateOn("2024-01-10")

        rates() shouldBe OLD_LONG_BOND_RATES
    }

    @Test
    fun `should ask each source once for two bonds of one series`() {
        repeat(2) { buyMonthlyBondInOctober() }
        repeat(2) { buyInflationBond() }

        updateOn("2026-12-20")

        rate(2, 1) shouldBe "2 3.75 NBP"
        rate(2, 2) shouldBe "2 3.75 NBP"
        rate(2, 3) shouldBe "2 4.60 GUS"
        rate(2, 4) shouldBe "2 4.60 GUS"
        publicData.requests shouldContainExactlyInAnyOrder listOf(NBP_ARCHIVE, NBP_CURRENT, "gus-2026.json")
    }

    @Test
    fun `should save rates and book other bonds when account of one is deleted`() {
        testDataBuilder.account(2, BigDecimal("0.00"), "account2")
        repeat(2) { buyMonthlyBondOnPurchaseDay() }
        jdbcTemplate.update("update bond set account_id = 2 where id = 1")
        testDataBuilder.accountDeleted(2)

        updateOn("2026-12-20")

        rate(2, 1) shouldBe "2 3.75 NBP"
        rate(2, 2) shouldBe "2 3.75 NBP"
        settledPeriods() shouldBe listOf("2 1 2026-11-12 33.00 6.27 26.73", "2 2 2026-12-14 31.00 5.89 25.11")

        jdbcTemplate.update("update account set del = false where id = 2")
        settleOn("2026-12-21")

        settledPeriods().size shouldBe 4
    }

    @Test
    fun `should not use the network when there are no bonds`() {
        updateOn("2026-12-26")

        publicData.requests.shouldBeEmpty()
    }

    @Test
    fun `should not use the network when no rate is missing or can be fetched`() {
        on("2026-12-01") {
            buy("TOS", 1, "4.40", "2026-12-01", fee = "1.00")
            buy("OTS", 1, "2.00", "2026-12-01")
            // All rates which may be known are entered by hand.
            buy("ROR", 100, "4.00", "2026-12-01", margin = "0", fee = "0.50")
            bodyOf(putRates(3, 2 to "3.75"))
            // Period 2 starts in November 2027.
            buy("COI", 10, "4.75", "2026-11-10", margin = "1.50", fee = "2.00")
            // Redeemed in full, without rates of later periods.
            buy("ROR", 100, "4.00", "2026-12-01", margin = "0", fee = "0.50")
        }
        on("2026-12-10") { bodyOf(redeem(5, redemptionJson("100", "100.00"))) }
        val before = storedData()

        updateOn("2026-12-26")

        publicData.requests.shouldBeEmpty()
        storedData() shouldBe before
    }

    @Test
    fun `should not fill rate of bond redeemed in full while the source is being read`() {
        buyInflationBond()
        publicData.beforeResponse = {
            publicData.beforeResponse = {}
            bodyOf(redeem(1, redemptionJson("10", "100.00")))
        }

        updateOn("2026-12-20")

        rate(2) shouldBe "2 - -"
        storedBonds() shouldBe listOf("10 2026-12-20")
        balance() shouldBeEqualComparingTo BigDecimal("50000.00")
        incomes().shouldBeEmpty()
    }

    @Test
    fun `should book late interest only for units held on payment day after partial redemption`() {
        buyMonthlyBondInOctober()
        settleOn("2026-11-16")
        on("2026-12-20") { bodyOf(redeem(1, redemptionJson("40", "99.70", "2026-12-10"))) }

        repeat(2) { updateOn("2026-12-20") }

        rate(2) shouldBe "2 3.75 NBP"
        // 60 units: 18.60 gross, 19% rounded up is 3.54.
        incomes() shouldBe listOf("2026-11-16 26.73 Odsetki: ROR1027", "2026-12-15 15.06 Odsetki: ROR1027")
        balance() shouldBeEqualComparingTo BigDecimal("44029.79")
    }

    @Test
    fun `should keep asking GUS for other years when data of one year is rejected`() {
        repeat(2) { on("2026-01-10") { buy("COI", 10, "4.75", "2024-01-10", margin = "1.50", fee = "2.00") } }
        val entries = ObjectMapper().readTree(publicData.text("gus-2024.json").removePrefix("\uFEFF")) as ArrayNode
        entries.add(entries[0].deepCopy<ObjectNode>())
        publicData.replace("gus-2024.json", entries.toString())

        updateOn("2026-01-10")

        listOf(1L, 2L).forEach {
            rate(2, it) shouldBe "2 - -"
            rate(3, it) shouldEndWith "GUS"
        }
        publicData.requests shouldContainExactlyInAnyOrder listOf("gus-2024.json", "gus-2025.json")
    }

    @Test
    fun `should wait for final flag of January and fill March period before February ends`() {
        on("2025-02-01") {
            buy("COI", 10, "4.00", "2022-03-15", margin = "1.00", fee = "2.00")
            bodyOf(putRates(1, 3 to "5.00"))
        }
        publishJanuary2025(flag = 29)

        updateOn("2025-02-20")

        rate(4) shouldBe "4 - -"

        publishJanuary2025(flag = 36)
        updateOn("2025-02-28")

        rate(4) shouldBe "4 6.30 GUS"
    }

    private fun publishJanuary2025(flag: Int) {
        val entries = ObjectMapper().readTree(publicData.text("gus-2025.json").removePrefix("\uFEFF")) as ArrayNode
        val january = entries.first { it["id-okres"].asInt() == 247 }.deepCopy<ObjectNode>()
        january.put("wartosc", BigDecimal("105.3")).put("id-flaga", flag)
        publicData.replace("gus-2025.json", "[$january]")
    }
}
