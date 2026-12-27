package com.example.demo.controller

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class BondValuationControllerTest : BondHttpTest() {

    @Test
    fun `should value fixed rate bond with yearly capitalization`() {
        buy("TOS", 3, "4.40", "2025-06-10", fee = "1.00")

        assertValuation(
            bondsBody(), accruedInterest = "20.70", currentValue = "320.70", estimated = false,
            deduction = "3.00", grossProfit = "17.70", tax = "3.37", netProfit = "14.33", payout = "314.33"
        )
    }

    @Test
    fun `should estimate monthly bond and show loss when fee is higher than interest`() {
        buyMonthlyBond()

        assertValuation(
            bondsBody(), accruedInterest = "12.00", currentValue = "10012.00", estimated = true,
            deduction = "50.00", grossProfit = "-38.00", tax = "0.00", netProfit = "-38.00", payout = "9962.00"
        )
        findBonds().single()["periods"].drop(1).forEach { it["annualRate"].isNull shouldBe true }
    }

    @Test
    fun `should not estimate monthly bond when only rate of finished period is missing`() {
        buyMonthlyBond()

        val updated = bodyOf(putRates(1, 3 to "3.75"))

        listOf(updated, bondsBody()).forEach { body ->
            assertValuation(
                body, accruedInterest = "11.00", currentValue = "10011.00", estimated = false,
                deduction = "50.00", grossProfit = "-39.00", tax = "0.00", netProfit = "-39.00", payout = "9961.00"
            )
        }
        findBonds().single()["periods"][1]["annualRate"].isNull shouldBe true
    }

    @Test
    fun `should value yearly bond that pays interest out`() {
        buyYearlyBond()

        // The rate of period 2 is not known yet, so the rate of period 1 is used.
        assertValuation(
            bondsBody(), accruedInterest = "47.80", currentValue = "1047.80", estimated = true,
            deduction = "20.00", grossProfit = "27.80", tax = "5.29", netProfit = "22.51", payout = "1022.51"
        )

        bodyOf(putRates(1, 2 to "4.10"))

        assertValuation(
            bondsBody(), accruedInterest = "32.70", currentValue = "1032.70", estimated = false,
            deduction = "20.00", grossProfit = "12.70", tax = "2.42", netProfit = "10.28", payout = "1010.28"
        )
    }

    @Test
    fun `should value bond with capitalization bought below nominal value`() {
        buy("EDO", 50, "6.80", "2024-08-20", margin = "2.00", fee = "2.00", price = "99.90")

        bodyOf(putRates(1, 2 to "6.20"))

        assertValuation(
            bondsBody(), accruedInterest = "794.50", currentValue = "5794.50", estimated = true,
            deduction = "100.00", grossProfit = "699.50", tax = "132.91", netProfit = "566.59", payout = "5561.59"
        )

        bodyOf(putRates(1, 3 to "4.90"))

        assertValuation(
            bondsBody(), accruedInterest = "768.50", currentValue = "5768.50", estimated = false,
            deduction = "100.00", grossProfit = "673.50", tax = "127.97", netProfit = "545.53", payout = "5540.53"
        )
    }

    @Test
    fun `should limit fee to interest of first period`() {
        val yearly = buy("COI", 10, "4.75", "2026-12-10", margin = "1.50", fee = "2.00")
        val monthly = buy("ROR", 100, "4.00", "2026-12-01", margin = "0", fee = "0.50")

        assertValuation(
            yearly, accruedInterest = "2.10", currentValue = "1002.10", estimated = false,
            deduction = "2.10", grossProfit = "0.00", tax = "0.00", netProfit = "0.00", payout = "1000.00"
        )
        assertValuation(
            monthly, accruedInterest = "27.00", currentValue = "10027.00", estimated = false,
            deduction = "27.00", grossProfit = "0.00", tax = "0.00", netProfit = "0.00", payout = "10000.00"
        )
    }

    @Test
    fun `should show that OTS loses interest when redeemed early`() {
        buy("OTS", 10, "2.00", "2026-11-01")

        assertValuation(
            bondsBody(), accruedInterest = "3.00", currentValue = "1003.00", estimated = false,
            deduction = "3.00", grossProfit = "0.00", tax = "0.00", netProfit = "0.00", payout = "1000.00"
        )
    }

    @Test
    fun `should show no interest and no redemption on purchase day`() {
        val created = buy("TOS", 3, "4.40", "2026-12-26", fee = "1.00")

        assertValuation(
            created, accruedInterest = "0.00", currentValue = "300.00", estimated = false, available = false,
            deduction = "0.00", grossProfit = "0.00", tax = "0.00", netProfit = "0.00", payout = "300.00"
        )
    }

    @Test
    fun `should return the same complete bond after purchase, in list and after change of rate`() {
        val created = objectMapper.readTree(buyYearlyBond())

        assertJson(
            created,
            yearlyBondJson(
                secondRate = "null",
                valuation = """{"date":"2026-12-26","accruedInterest":47.80,"currentValue":1047.80,"estimated":true,
                    "ifRedeemedToday":{"available":true,"deduction":20.00,"grossProfit":27.80,"tax":5.29,
                    "netProfit":22.51,"payout":1022.51}}"""
            )
        )
        findBonds().single().toString() shouldBe created.toString()

        val updated = objectMapper.readTree(bodyOf(putRates(1, 2 to "4.10")))

        assertJson(
            updated,
            yearlyBondJson(
                secondRate = "4.10",
                valuation = """{"date":"2026-12-26","accruedInterest":32.70,"currentValue":1032.70,"estimated":false,
                    "ifRedeemedToday":{"available":true,"deduction":20.00,"grossProfit":12.70,"tax":2.42,
                    "netProfit":10.28,"payout":1010.28}}"""
            )
        )
        findBonds().single().toString() shouldBe updated.toString()
        listOf(created, updated).forEach { it["deductedFromAccount"].toString() shouldBe "true" }
    }

    @Test
    fun `should value every bond of list separately`() {
        buy("TOS", 3, "4.40", "2025-06-10", fee = "1.00")
        buyMonthlyBond()

        val valuations = findBonds().associate { it["type"].asText() to it["valuation"] }

        valuations.keys shouldBe setOf("TOS", "ROR")
        assertJson(
            valuations.getValue("TOS"),
            objectMapper.readTree("""{"currentValue":320.70,"estimated":false,"ifRedeemedToday":{"payout":314.33}}""")
        )
        assertJson(
            valuations.getValue("ROR"),
            objectMapper.readTree("""{"currentValue":10012.00,"estimated":true,"ifRedeemedToday":{"payout":9962.00}}""")
        )
    }

    // Allowed from 8 days after purchase up to 20 days before maturity. OTS runs for 3 months.
    @ParameterizedTest
    @CsvSource("2026-12-18, true", "2026-12-19, false", "2026-10-15, true", "2026-10-14, false")
    fun `should show if redemption is possible today`(purchaseDate: String, available: Boolean) {
        buy("OTS", 10, "2.00", purchaseDate)

        findBonds().single()["valuation"]["ifRedeemedToday"]["available"].booleanValue() shouldBe available
    }

    @Test
    fun `should value bond on the day of request`() {
        buy("OTS", 10, "2.00", "2026-11-01")
        setTime("2027-01-31T12:00:00Z")

        // 91 of 92 days: 0.49 for one bond.
        val body = bondsBody()

        objectMapper.readTree(body).single()["valuation"]["date"].asText() shouldBe "2027-01-31"
        assertValuation(
            body, accruedInterest = "4.90", currentValue = "1004.90", estimated = false, available = false,
            deduction = "4.90", grossProfit = "0.00", tax = "0.00", netProfit = "0.00", payout = "1000.00"
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["2027-02-01", "2027-03-15"])
    fun `should keep matured bond on list with full interest and without early redemption`(today: String) {
        buy("OTS", 10, "2.00", "2026-11-01")
        buy("TOS", 3, "4.40", "2024-01-10", fee = "1.00")
        setTime("${today}T12:00:00Z")

        val bonds = findBonds()

        bonds.map { it["type"].asText() } shouldContainExactly listOf("TOS", "OTS")
        bonds.forEach { it["valuation"]["date"].asText() shouldBe today }
        // The capital of TOS is rounded every year: 104.40, 108.99, 113.79.
        assertJson(
            bonds[0]["valuation"],
            objectMapper.readTree(
                """{"accruedInterest":41.37,"currentValue":341.37,"estimated":false,"ifRedeemedToday":null}"""
            )
        )
        assertJson(
            bonds[1]["valuation"],
            objectMapper.readTree(
                """{"accruedInterest":5.00,"currentValue":1005.00,"estimated":false,"ifRedeemedToday":null}"""
            )
        )
    }

    @Test
    fun `should not change any stored data when bonds are valued`() {
        buy("OTS", 10, "2.00", "2026-11-01")
        buyMonthlyBond()
        buyYearlyBond()
        val before = storedData()

        listOf("2026-12-26", "2027-01-20", "2027-02-01", "2030-01-01").forEach { today ->
            setTime("${today}T12:00:00Z")
            repeat(2) { findBonds().size shouldBe 3 }
        }

        storedData() shouldBe before
    }

    private fun buyMonthlyBond() = buy("ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50")

    private fun buyYearlyBond() = buy("COI", 10, "6.00", "2025-03-10", margin = "1.50", fee = "2.00")

    private fun yearlyBondJson(secondRate: String, valuation: String) = objectMapper.readTree(
        """{"id":1,"accountId":1,"type":"COI","series":"COI0329","quantity":10,"purchasePrice":100.00,
            "nominalValue":1000.00,"purchaseDate":"2025-03-10","maturityDate":"2029-03-10",
            "recordedDate":"2026-12-26","margin":1.50,"earlyRedemptionFee":2.00,"periods":[
             {"number":1,"startDate":"2025-03-10","endDate":"2026-03-10","annualRate":6.00},
             {"number":2,"startDate":"2026-03-10","endDate":"2027-03-10","annualRate":$secondRate},
             {"number":3,"startDate":"2027-03-10","endDate":"2028-03-10","annualRate":null},
             {"number":4,"startDate":"2028-03-10","endDate":"2029-03-10","annualRate":null}],
            "valuation":$valuation}"""
    )

    // Compares the raw text of the only bond in the body, because the contract promises exactly 2 decimal places.
    private fun assertValuation(
        body: String, accruedInterest: String, currentValue: String, estimated: Boolean, available: Boolean = true,
        deduction: String, grossProfit: String, tax: String, netProfit: String, payout: String
    ) {
        val expected = mapOf(
            "accruedInterest" to accruedInterest,
            "currentValue" to currentValue,
            "estimated" to estimated.toString(),
            "available" to available.toString(),
            "deduction" to deduction,
            "grossProfit" to grossProfit,
            "tax" to tax,
            "netProfit" to netProfit,
            "payout" to payout
        )
        withClue(body) {
            expected.mapValues { (field, _) ->
                Regex("\"$field\"\\s*:\\s*([^,}\\s]+)").find(body)?.groupValues?.get(1)
            } shouldBe expected
        }
    }
}
