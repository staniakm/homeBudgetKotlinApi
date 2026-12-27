package com.example.demo.controller

import com.example.demo.TestHttpResponse
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BondConcurrencyTest : BondHttpTest() {

    @Value("\${local.server.port}")
    private var port: Int = 0

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should sell bond only once when simultaneous purchases have money for one`(purchases: Int) {
        testDataBuilder.account(2, BigDecimal("300.00"), "account2")

        val responses = sendAtOnce(purchases)

        responses.count { it.statusCode() == 200 } shouldBe 1
        val rejected = responses.filter { it.statusCode() != 200 }
        rejected.map { it.statusCode() } shouldBe List(purchases - 1) { 400 }
        rejected.forEach {
            objectMapper.readTree(it.body())["message"].asText() shouldBe
                "Account does not exist or has insufficient funds"
        }
        jdbcTemplate.queryForObject("select money from account where id = 2", BigDecimal::class.java)!!
            .shouldBeEqualComparingTo(BigDecimal("0.00"))
        storedData().getValue("bond").size shouldBe 1
        storedData().getValue("bond_period").size shouldBe 3
    }

    // 100 units are enough for three redemptions of 30. The other requests see the 10 units that are left.
    @Test
    fun `should not redeem more units than purchased when partial redemptions are simultaneous`() {
        buy("TOS", 100, "4.40", "2025-06-10", fee = "1.00")

        val responses = redeemWhileBondIsLocked(count = 8, quantity = 30)

        responses.count { it.statusCode() == 200 } shouldBe 3
        assertRejected(responses, 5, "Quantity must be a whole number between 1 and 10")
        // Every successful redemption pays 3150.00, of which 150.00 is profit.
        balance() shouldBeEqualComparingTo BigDecimal("49450.00")
        incomes() shouldBe List(3) { "2026-12-26 150.00 Odsetki: TOS0628" }
        storedRedemptions() shouldBe List(3) { "1 2026-12-26 30 105.00 3150.00 - -" }
        storedBonds() shouldBe listOf("100 open")
        findBonds().single()["quantity"].asInt() shouldBe 10
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should redeem all units only once when redemptions are simultaneous`(count: Int) {
        buy("TOS", 100, "4.40", "2025-06-10", fee = "1.00")

        val responses = redeemWhileBondIsLocked(count, quantity = 100)

        responses.count { it.statusCode() == 200 } shouldBe 1
        assertRejected(responses, count - 1, "Bond does not exist or is already redeemed")
        balance() shouldBeEqualComparingTo BigDecimal("50500.00")
        incomes() shouldBe listOf("2026-12-26 500.00 Odsetki: TOS0628")
        storedRedemptions() shouldBe listOf("1 2026-12-26 100 105.00 10500.00 - -")
        storedBonds() shouldBe listOf("100 2026-12-26")
    }

    @Test
    fun `should book interest once when settlements are simultaneous`() {
        buyMonthlyBondOnPurchaseDay()

        runWhileBondIsLocked({ bondSettlementService.settleDue() }, { bondSettlementService.settleDue() })

        incomes() shouldBe listOf("2026-11-12 26.73 Odsetki: ROR1027")
        settledPeriods() shouldBe listOf("1 1 2026-11-12 33.00 6.27 26.73")
        balance() shouldBeEqualComparingTo BigDecimal("40026.73")
    }

    // Both orders give the same result: a payment for 60 units, or for 100 units and then corrected.
    @Test
    fun `should book interest of remaining units when settlement and redemption are simultaneous`() {
        prepareInterestDueInDecember()

        runWhileBondIsLocked(
            { bondSettlementService.settleDue() },
            { bodyOf(redeem(1, redemptionJson("40", "99.70", "2026-12-10"))) }
        )

        incomes() shouldBe listOf("2026-12-15 16.03 Odsetki: ROR1027")
        settledPeriods() shouldBe listOf("1 2 2026-12-15 19.80 3.77 16.03")
        balance() shouldBeEqualComparingTo BigDecimal("44004.03")
    }

    @Test
    fun `should book interest with new rate when settlement and change of rate are simultaneous`() {
        prepareInterestDueInDecember()

        runWhileBondIsLocked({ bondSettlementService.settleDue() }, { bodyOf(putRates(1, 2 to "4.20")) })

        incomes() shouldBe listOf("2026-12-15 28.35 Odsetki: ROR1027")
        settledPeriods() shouldBe listOf("1 2 2026-12-15 35.00 6.65 28.35")
        balance() shouldBeEqualComparingTo BigDecimal("40028.35")
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should return money only once when deletions are simultaneous`(count: Int) {
        setBalance("5000.00")
        buy("TOS", 10, "4.40", "2026-12-26", fee = "1.00", price = "99.90")

        val responses = whileBondIsLocked { releaseWhenBlocked ->
            sendAtOnce(count, "$BONDS_URL/1", method = "DELETE") { releaseWhenBlocked(count) }
        }

        responses.count { it.statusCode() == 200 } shouldBe 1
        assertRejected(responses, count - 1, "Bond does not exist")
        balance() shouldBeEqualComparingTo BigDecimal("5000.00")
        incomes().shouldBeEmpty()
        storedBonds().shouldBeEmpty()
        storedData().getValue("bond_period").shouldBeEmpty()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should either delete or redeem bond when both are simultaneous`(deleteFirst: Boolean) {
        setBalance("5000.00")
        on("2026-12-01") { buy("TOS", 10, "4.40", "2026-12-01", fee = "1.00", price = "99.90") }
        setTime(TODAY)

        val (deletion, redemption) = runAgainstDeletion(deleteFirst) { redeem(1, redemptionJson("4", "100.00")) }

        if (deleteFirst) {
            bodyOfEmpty(deletion)
            assertError(redemption!!, "Bond does not exist or is already redeemed")
            balance() shouldBeEqualComparingTo BigDecimal("5000.00")
            storedBonds().shouldBeEmpty()
            storedRedemptions().shouldBeEmpty()
            incomes().shouldBeEmpty()
        } else {
            bodyOf(redemption!!)
            assertError(deletion, "Redeemed bond cannot be deleted")
            balance() shouldBeEqualComparingTo BigDecimal("4401.00")
            storedBonds() shouldBe listOf("10 open")
            storedRedemptions().size shouldBe 1
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should either delete or change rate of bond when both are simultaneous`(deleteFirst: Boolean) {
        buyMonthlyBondRecordedInDecember(purchaseDate = "2026-10-15")

        val (deletion, change) = runAgainstDeletion(deleteFirst) { putRates(1, 2 to "4.00") }

        if (deleteFirst) {
            bodyOfEmpty(deletion)
            assertError(change!!, "Bond does not exist")
            balance() shouldBeEqualComparingTo BigDecimal("50000.00")
            storedBonds().shouldBeEmpty()
            incomes().shouldBeEmpty()
        } else {
            bodyOf(change!!)
            assertError(deletion, "Bond with a booked payout cannot be deleted")
            balance() shouldBeEqualComparingTo BigDecimal("40026.73")
            incomes() shouldBe listOf("2026-12-15 26.73 Odsetki: ROR1027")
        }
    }

    // In the first order the settlement has the deleted bond on its list. It must still settle the other bond.
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should either delete or settle bond when both are simultaneous`(deleteFirst: Boolean) {
        setBalance("30000.00")
        on("2026-10-12") {
            repeat(2) { buy("ROR", 100, "4.00", "2026-10-12", margin = "0", fee = "0.50", price = "99.90") }
        }
        setTime("2026-11-12T12:00:00Z")

        val (deletion) = runAgainstDeletion(deleteFirst) {
            bondSettlementService.settleDue()
            null
        }

        if (deleteFirst) {
            bodyOfEmpty(deletion)
            balance() shouldBeEqualComparingTo BigDecimal("20036.73")
            storedBonds() shouldBe listOf("100 open")
            settledPeriods() shouldBe listOf("2 1 2026-11-12 33.00 6.27 26.73")
        } else {
            assertError(deletion, "Bond with a booked payout cannot be deleted")
            balance() shouldBeEqualComparingTo BigDecimal("10073.46")
            storedBonds() shouldBe listOf("100 open", "100 open")
            settledPeriods() shouldBe
                listOf("1 1 2026-11-12 33.00 6.27 26.73", "2 1 2026-11-12 33.00 6.27 26.73")
        }
    }

    private fun bodyOfEmpty(response: TestHttpResponse<String>) {
        response.statusCode shouldBe HttpStatus.OK
        response.body.orEmpty() shouldBe ""
    }

    /**
     * Runs a deletion of bond 1 and another operation while the bond is locked. The second one starts only when the
     * first one waits for the lock, so the database serves them in this order.
     */
    private fun runAgainstDeletion(
        deleteFirst: Boolean,
        other: () -> TestHttpResponse<String>?
    ): Pair<TestHttpResponse<String>, TestHttpResponse<String>?> {
        val deletion: () -> TestHttpResponse<String>? = { delete(1) }
        val actions = if (deleteFirst) listOf(deletion, other) else listOf(other, deletion)
        val executor = Executors.newFixedThreadPool(actions.size)
        val results = try {
            whileBondIsLocked { releaseWhenBlocked ->
                val futures = actions.mapIndexed { index, action ->
                    executor.submit(Callable { action() }).also {
                        if (index == 0) waitUntilBlocked(1)
                    }
                }
                releaseWhenBlocked(actions.size)
                futures.map { it.get(TIME_LIMIT.seconds, TimeUnit.SECONDS) }
            }
        } finally {
            executor.shutdownNow()
        }
        val (deleted, answer) = if (deleteFirst) results else results.reversed()
        return deleted!! to answer
    }

    /** Interest of period 2 is due since 2026-12-15 and not booked yet. */
    private fun prepareInterestDueInDecember() {
        buyMonthlyBondRecordedInDecember(purchaseDate = "2026-10-15")
        setRateInDatabase(1, 2, "4.00")
    }

    private fun assertRejected(responses: List<HttpResponse<String>>, count: Int, message: String) {
        val rejected = responses.filter { it.statusCode() != 200 }
        rejected.map { it.statusCode() } shouldBe List(count) { 400 }
        rejected.map { objectMapper.readTree(it.body())["message"].asText() } shouldBe List(count) { message }
    }

    /**
     * Keeps the bond locked until every request waits for it. All requests are then past anything they read before the
     * lock, so a number of remaining units read too early would be wrong.
     */
    private fun redeemWhileBondIsLocked(count: Int, quantity: Int): List<HttpResponse<String>> =
        whileBondIsLocked { releaseWhenBlocked ->
            sendAtOnce(count, "$BONDS_URL/1/redeem", redemptionJson(quantity.toString(), "105.00")) {
                releaseWhenBlocked(count)
            }
        }

    /** Runs the actions at once, in the same way as above. An error of any action fails the test. */
    private fun runWhileBondIsLocked(vararg actions: () -> Unit) {
        val executor = Executors.newFixedThreadPool(actions.size)
        try {
            whileBondIsLocked { releaseWhenBlocked ->
                val futures = actions.map { action -> executor.submit(Callable { action() }) }
                releaseWhenBlocked(actions.size)
                futures.forEach { it.get(TIME_LIMIT.seconds, TimeUnit.SECONDS) }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun <T> whileBondIsLocked(block: (releaseWhenBlocked: (Int) -> Unit) -> T): T =
        DriverManager.getConnection(
            postgreSQLContainer.jdbcUrl, postgreSQLContainer.username, postgreSQLContainer.password
        ).use { connection ->
            connection.autoCommit = false
            connection.createStatement().use { it.execute("select id from bond where id = 1 for update") }
            block { count ->
                waitUntilBlocked(count)
                connection.commit()
            }
        }

    private fun waitUntilBlocked(count: Int) {
        val deadline = System.nanoTime() + TIME_LIMIT.toNanos() / 2
        while (blockedSessions() < count) {
            check(System.nanoTime() < deadline) { "Only ${blockedSessions()} of $count requests wait for the bond" }
            Thread.sleep(20)
        }
    }

    private fun blockedSessions(): Int = jdbcTemplate.queryForObject(
        "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
        Int::class.javaObjectType
    )!!

    private fun sendAtOnce(
        count: Int,
        path: String = BONDS_URL,
        json: String =
            """{"accountId":2,"type":"TOS","quantity":3,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00}""",
        method: String = "POST",
        afterStart: () -> Unit = {}
    ): List<HttpResponse<String>> {
        val client = HttpClient.newBuilder().connectTimeout(TIME_LIMIT).build()
        val request = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
            .timeout(TIME_LIMIT)
            .header("Content-Type", "application/json")
            .method(
                method,
                if (method == "DELETE") HttpRequest.BodyPublishers.noBody()
                else HttpRequest.BodyPublishers.ofString(json)
            )
            .build()
        val ready = CountDownLatch(count)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(count)
        try {
            val futures = List(count) {
                executor.submit(Callable {
                    ready.countDown()
                    check(start.await(TIME_LIMIT.seconds, TimeUnit.SECONDS)) { "Requests were not started" }
                    client.send(request, HttpResponse.BodyHandlers.ofString())
                })
            }
            check(ready.await(TIME_LIMIT.seconds, TimeUnit.SECONDS)) { "Threads are not ready" }
            start.countDown()
            afterStart()
            return futures.map { it.get(2 * TIME_LIMIT.seconds, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    companion object {
        private val TIME_LIMIT: Duration = Duration.ofSeconds(30)
    }
}
