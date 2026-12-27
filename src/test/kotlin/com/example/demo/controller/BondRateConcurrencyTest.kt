package com.example.demo.controller

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.sql.DriverManager
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Fetching of rates at the same time as changes made by the user. */
class BondRateConcurrencyTest : BondRateHttpTest() {

    @Test
    fun `should not overwrite rate entered while the source is being read`() {
        buyInflationBond()
        onFirstRequest { bodyOf(putRates(1, 2 to "5.00")) }

        updateOn("2026-12-20")

        rate(2) shouldBe "2 5.00 -"
    }

    @Test
    fun `should skip bond deleted while the source is being read`() {
        repeat(2) { buyInflationBond() }
        onFirstRequest { delete(1).statusCode shouldBe HttpStatus.OK }

        updateOn("2026-12-20")

        rates(1).shouldBeEmpty()
        rate(2, 2) shouldBe "2 4.60 GUS"
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should keep manual rate when it is saved at the same time as the fetched one`(updateFirst: Boolean) {
        buyInflationBond()
        setTime("2026-12-20T12:00:00Z")

        inOrderWhileBondIsLocked(updateFirst, { bondRateUpdateService.updateMissing() }) {
            bodyOf(putRates(1, 2 to "5.00"))
        }

        rate(2) shouldBe "2 5.00 -"
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should delete bond at the same time as its rate is fetched`(updateFirst: Boolean) {
        buyInflationBond()
        setTime("2026-12-20T12:00:00Z")

        inOrderWhileBondIsLocked(updateFirst, { bondRateUpdateService.updateMissing() }) {
            delete(1).statusCode shouldBe HttpStatus.OK
        }

        storedBonds().shouldBeEmpty()
        incomes().shouldBeEmpty()
        balance() shouldBeEqualComparingTo BigDecimal("50000.00")
    }

    private fun onFirstRequest(action: () -> Unit) {
        publicData.beforeResponse = {
            publicData.beforeResponse = {}
            action()
        }
    }

    /**
     * Locks bond 1 and starts both actions. The second one starts only when the first one waits for the lock,
     * so the database serves them in this order. An error of any action fails the test.
     */
    private fun inOrderWhileBondIsLocked(firstOneFirst: Boolean, one: () -> Unit, other: () -> Unit) {
        val actions = if (firstOneFirst) listOf(one, other) else listOf(other, one)
        val executor = Executors.newFixedThreadPool(actions.size)
        try {
            DriverManager.getConnection(
                postgreSQLContainer.jdbcUrl, postgreSQLContainer.username, postgreSQLContainer.password
            ).use { connection ->
                connection.autoCommit = false
                connection.createStatement().use { it.execute("select id from bond where id = 1 for update") }
                val futures = actions.mapIndexed { index, action ->
                    executor.submit(Callable { action() }).also { waitUntilBlocked(index + 1) }
                }
                connection.commit()
                futures.forEach { it.get(TIME_LIMIT_SECONDS, TimeUnit.SECONDS) }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun waitUntilBlocked(count: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIME_LIMIT_SECONDS / 2)
        while (blockedSessions() < count) {
            check(System.nanoTime() < deadline) { "Only ${blockedSessions()} of $count actions wait for the bond" }
            Thread.sleep(20)
        }
    }

    private fun blockedSessions(): Int = jdbcTemplate.queryForObject(
        "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
        Int::class.javaObjectType
    )!!

    private companion object {
        const val TIME_LIMIT_SECONDS = 30L
    }
}
