package com.example.demo.controller

import com.example.demo.TestHttpResponse
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.LocalDate

/** Deletion of a bond that was added by mistake. */
class BondDeleteTest : BondHttpTest() {

    @Test
    fun `should show if purchase was deducted from account`() {
        val deducted = objectMapper.readTree(buyMonthly(purchaseDate = "2026-12-26"))
        val notDeducted = objectMapper.readTree(buyTos(deductFromAccount = false))

        val afterRates = objectMapper.readTree(bodyOf(putRates(1, 2 to "4.00")))

        listOf(deducted, afterRates, findBonds().single { it["id"].asInt() == 1 }).forEach {
            it["deductedFromAccount"].toString() shouldBe "true"
        }
        listOf(notDeducted, findBonds().single { it["id"].asInt() == 2 }).forEach {
            it["deductedFromAccount"].toString() shouldBe "false"
        }
    }

    @Test
    fun `should delete bond with periods and return purchase price without income`() {
        setBalance("5000.00")
        testDataBuilder.income(1, BigDecimal("12.00"), LocalDate.of(2026, 12, 1))
        buyTos()
        balance() shouldBeEqualComparingTo BigDecimal("4001.00")
        val incomesBefore = storedData()["income"]

        assertDeleted(delete(1))

        balance() shouldBeEqualComparingTo BigDecimal("5000.00")
        storedData()["income"] shouldBe incomesBefore
        assertNoBondRows()
        findBonds().shouldBeEmpty()
        findClosed().shouldBeEmpty()
    }

    @Test
    fun `should delete bond without changing balance when purchase was not deducted`() {
        setBalance("5000.00")
        buyTos(deductFromAccount = false)
        balance() shouldBeEqualComparingTo BigDecimal("5000.00")

        assertDeleted(delete(1))

        balance() shouldBeEqualComparingTo BigDecimal("5000.00")
        incomes().shouldBeEmpty()
        assertNoBondRows()
        findBonds().shouldBeEmpty()
    }

    @Test
    fun `should delete only chosen bond and return money to its account without settling others`() {
        testDataBuilder.account(2, BigDecimal("1000.00"), "account2")
        // Interest of the first bond is due on 2026-11-12 and is not booked.
        on("2026-10-12") { buyMonthly() }
        setTime(TODAY)
        setRateInDatabase(1, 2, "4.00")
        buy("TOS", 3, "4.40", "2026-12-26", fee = "1.00", price = "99.90", accountId = 2)
        val before = storedData()

        assertDeleted(delete(2))

        val after = storedData()
        after["bond"] shouldBe before.getValue("bond").take(1)
        after["bond_period"] shouldBe before.getValue("bond_period").filter { (it["bond_id"] as Number).toLong() == 1L }
        after["income"] shouldBe before["income"]
        balance() shouldBeEqualComparingTo BigDecimal("40010.00")
        balanceOfSecondAccount() shouldBeEqualComparingTo BigDecimal("1000.00")
    }

    @Test
    fun `should return money only once when bond is deleted again`() {
        setBalance("5000.00")
        buyTos()
        assertDeleted(delete(1))
        val before = storedData()

        assertError(delete(1), MISSING)

        storedData() shouldBe before
        balance() shouldBeEqualComparingTo BigDecimal("5000.00")
    }

    @Test
    fun `should reject deletion of unknown bond`() {
        buyTos()
        val before = storedData()

        assertError(delete(99), MISSING)

        storedData() shouldBe before
    }

    @Test
    fun `should not find deleted bond in rate change and redemption`() {
        buyMonthly(purchaseDate = "2026-12-01")
        assertDeleted(delete(1))
        val before = storedData()

        assertError(putRates(1, 2 to "4.00"), MISSING)
        assertError(
            redeem(1, redemptionJson("1", "100.00")),
            "Bond does not exist or is already redeemed"
        )

        storedData() shouldBe before
    }

    @ParameterizedTest
    @ValueSource(ints = [4, 10])
    fun `should not delete redeemed bond`(units: Int) {
        setBalance("5000.00")
        on("2026-12-01") { buyTos(purchaseDate = "2026-12-01") }
        setTime(TODAY)
        bodyOf(redeem(1, redemptionJson(units.toString(), "100.00")))
        balance() shouldBeEqualComparingTo BigDecimal(if (units == 4) "4401.00" else "5001.00")

        assertRefused(REDEEMED)
    }

    @Test
    fun `should not delete bond redeemed at maturity`() {
        buyMaturingYearlyBond()
        settleOn("2026-12-28")
        balance() shouldBeEqualComparingTo BigDecimal("50111.69")

        assertRefused(REDEEMED)
    }

    @Test
    fun `should not delete bond with booked interest`() {
        setBalance("20000.00")
        on("2026-10-12") { buyMonthly() }
        balance() shouldBeEqualComparingTo BigDecimal("10010.00")
        settleOn("2026-11-12")
        setTime(TODAY)
        incomes() shouldBe listOf("2026-11-12 26.73 Odsetki: ROR1027")
        balance() shouldBeEqualComparingTo BigDecimal("10036.73")

        assertRefused(BOOKED)
    }

    @Test
    fun `should not delete bond with period settled with zero amount`() {
        setBalance("20000.00")
        on("2026-12-01") { buyMonthly() }
        setTime(TODAY)
        bodyOf(putRates(1, 2 to "0"))
        settledPeriods() shouldBe listOf("1 2 2026-12-14 0.00 0.00 -")
        incomes().shouldBeEmpty()
        balance() shouldBeEqualComparingTo BigDecimal("10010.00")

        assertRefused(BOOKED)
    }

    @Test
    fun `should delete bond on payment day before interest is booked and book nothing later`() {
        setBalance("20000.00")
        on("2026-10-12") { buyMonthly() }
        setTime("2026-11-12T12:00:00Z")

        assertDeleted(delete(1))
        bondSettlementService.settleDue()

        balance() shouldBeEqualComparingTo BigDecimal("20000.00")
        incomes().shouldBeEmpty()
        assertNoBondRows()
    }

    @Test
    fun `should delete bond with history period and missing rate of due period`() {
        on("2026-12-01") { buyMonthly() }
        setTime(TODAY)
        findBonds().single()["missingRates"].map { it.asInt() } shouldBe listOf(2)

        assertDeleted(delete(1))

        balance() shouldBeEqualComparingTo BigDecimal("50000.00")
        incomes().shouldBeEmpty()
        assertNoBondRows()
    }

    @Test
    fun `should delete matured bond that was not redeemed yet`() {
        buyMaturingYearlyBond()
        setTime("2026-12-28T12:00:00Z")

        assertDeleted(delete(1))
        bondSettlementService.settleDue()

        balance() shouldBeEqualComparingTo BigDecimal("50000.00")
        incomes().shouldBeEmpty()
        storedRedemptions().shouldBeEmpty()
        assertNoBondRows()
    }

    @Test
    fun `should delete matured bond that waits for missing rate`() {
        buyLongBondWithoutLastRate()
        setTime("2026-12-30T12:00:00Z")

        assertDeleted(delete(1))

        balance() shouldBeEqualComparingTo BigDecimal("50000.00")
        incomes().shouldBeEmpty()
        assertNoBondRows()
    }

    @Test
    fun `should not delete bond when money cannot be returned to deleted account`() {
        setBalance("5000.00")
        buyTos()
        testDataBuilder.accountDeleted(1)

        assertRefused("Account does not exist")
        storedData().getValue("bond_period").size shouldBe 3
    }

    @Test
    fun `should delete bond of deleted account when there is nothing to return`() {
        setBalance("5000.00")
        buyTos(deductFromAccount = false)
        testDataBuilder.accountDeleted(1)

        assertDeleted(delete(1))

        balance() shouldBeEqualComparingTo BigDecimal("5000.00")
        assertNoBondRows()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should report redemption before booked payout and deleted account`(deductFromAccount: Boolean) {
        on("2026-12-01") {
            buy(
                "ROR", 100, "4.00", "2026-10-15", margin = "0", fee = "0.50", deductFromAccount = deductFromAccount
            )
            bodyOf(putRates(1, 2 to "4.00"))
        }
        settleOn("2026-12-26")
        bodyOf(redeem(1, redemptionJson("40", "99.70", "2026-12-10")))
        settledPeriods().size shouldBe 1
        testDataBuilder.accountDeleted(1)

        assertRefused(REDEEMED)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should report booked payout before deleted account`(deductFromAccount: Boolean) {
        on("2026-10-12") {
            buy(
                "ROR", 100, "4.00", "2026-10-12", margin = "0", fee = "0.50", deductFromAccount = deductFromAccount
            )
        }
        settleOn("2026-11-12")
        testDataBuilder.accountDeleted(1)

        assertRefused(BOOKED)
    }

    @Test
    fun `should report redemption before deleted account`() {
        on("2026-12-01") { buyTos(purchaseDate = "2026-12-01") }
        setTime(TODAY)
        bodyOf(redeem(1, redemptionJson("4", "100.00")))
        testDataBuilder.accountDeleted(1)

        assertRefused(REDEEMED)
    }

    @Test
    fun `should change nothing when deletion of bond fails`() {
        setBalance("5000.00")
        buyTos()
        val before = storedData()

        jdbcTemplate.execute(
            "create function test_forced_failure() returns trigger language plpgsql as " +
                "'begin raise exception ''forced failure''; end'"
        )
        try {
            jdbcTemplate.execute(
                "create trigger test_forced_failure before delete on bond " +
                    "for each row execute function test_forced_failure()"
            )

            delete(1).statusCode.is2xxSuccessful shouldBe false

            storedData() shouldBe before
        } finally {
            jdbcTemplate.execute("drop function test_forced_failure() cascade")
        }

        // The same request works without the trigger, so nothing else caused the failure.
        assertDeleted(delete(1))
        balance() shouldBeEqualComparingTo BigDecimal("5000.00")
    }

    @Test
    fun `should return purchase price to account with negative balance`() {
        buy("TOS", 10, "4.40", "2026-12-26", fee = "1.00", price = "99.90")
        setBalance("-1500.00")

        delete(1).statusCode.value() shouldBe 200

        balance() shouldBeEqualComparingTo BigDecimal("-501.00")
        storedBonds() shouldBe emptyList()
    }

    /** 10 TOS for 99.90, so 999.00 leaves the account when it is deducted. */
    private fun buyTos(purchaseDate: String = "2026-12-26", deductFromAccount: Boolean? = null) = buy(
        "TOS", 10, "4.40", purchaseDate, fee = "1.00", price = "99.90", deductFromAccount = deductFromAccount
    )

    /** 100 ROR for 99.90, so 9990.00 leaves the account. */
    private fun buyMonthly(purchaseDate: String = "2026-10-12") =
        buy("ROR", 100, "4.00", purchaseDate, margin = "0", fee = "0.50", price = "99.90")

    private fun assertDeleted(response: TestHttpResponse<String>) {
        withClue(response.body) { response.statusCode shouldBe HttpStatus.OK }
        response.body.orEmpty() shouldBe ""
    }

    private fun assertRefused(message: String) {
        val before = storedData()

        assertError(delete(1), message)

        storedData() shouldBe before
    }

    private fun assertNoBondRows() {
        storedData().getValue("bond").shouldBeEmpty()
        storedData().getValue("bond_period").shouldBeEmpty()
    }

    private fun balanceOfSecondAccount(): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = 2", BigDecimal::class.java)!!

    private companion object {
        const val MISSING = "Bond does not exist"
        const val REDEEMED = "Redeemed bond cannot be deleted"
        const val BOOKED = "Bond with a booked payout cannot be deleted"
    }
}
