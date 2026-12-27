package com.example.demo.controller

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Examples I9 and I10. A row is kept locked until every request waits: the first one for that row, the others for the
 * key of the first one. So they really run at the same time.
 */
class IdempotencyKeyConcurrencyTest : IdempotencyKeyHttpTest() {

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should buy bond only once when simultaneous requests have the same key`(count: Int) {
        setBalance("1500.00")

        val responses = sendWhileLocked(LOCK_ACCOUNT, List(count) { request("POST", BONDS_URL, bondJson(), K1) })

        responses.map { ok(it)["id"].asLong() } shouldBe List(count) { 1L }
        assertBalance("501.00")
        this.count("bond") shouldBe 1
        this.count("bond_period") shouldBe 3
        storedKeys() shouldBe listOf("$K1 BOND 1")
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should reject all simultaneous requests without keeping key when money is missing`(count: Int) {
        setBalance("500.00")

        val responses = sendWhileLocked(LOCK_ACCOUNT_TABLE, List(count) { request("POST", BONDS_URL, bondJson(), K1) })

        responses.forEach { assertFailure(it, 400, "Account does not exist or has insufficient funds") }
        assertBalance("500.00")
        this.count("bond") shouldBe 0
        this.count("request_key") shouldBe 0
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should open deposit only once when simultaneous requests have the same key`(count: Int) {
        setBalance("1500.00")

        val responses =
            sendWhileLocked(LOCK_ACCOUNT, List(count) { request("POST", DEPOSITS_URL, depositJson(), K1) })

        responses.map { ok(it)["id"].asLong() } shouldBe List(count) { 1L }
        assertBalance("500.00")
        this.count("deposit") shouldBe 1
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 8])
    fun `should redeem units only once when simultaneous requests have the same key`(count: Int) {
        buyRedeemableBond()

        val responses = sendWhileLocked(
            LOCK_BOND, List(count) { request("POST", "$BONDS_URL/1/redeem", redemptionJson("4", "100.00"), K2) }
        )

        responses.map { ok(it)["redemptionId"].asLong() } shouldBe List(count) { 1L }
        assertBalance("4401.00")
        this.count("bond_redemption") shouldBe 1
        this.count("income") shouldBe 1
    }

    @Test
    fun `should accept one of two simultaneous requests with the same key and different content`() {
        setBalance("5000.00")

        val responses = sendWhileLocked(
            LOCK_ACCOUNT,
            listOf("10", "5").map { request("POST", BONDS_URL, bondJson(quantity = it), K1) }
        )

        val (accepted, rejected) = responses.partition { it.statusCode() == 200 }
        rejected.forEach(::assertDifferentRequest)
        val quantity = ok(accepted.single())["quantity"].asInt()
        assertBalance(mapOf(10 to "4001.00", 5 to "4500.50").getValue(quantity))
        count("bond") shouldBe 1
        count("request_key") shouldBe 1
    }

    @Test
    fun `should run waiting request when the first one with its key fails`() {
        setBalance("500.00")

        val responses = whileLocked(LOCK_ACCOUNT_TABLE) { executor, release ->
            val failing = executor.submitRequest(request("POST", DEPOSITS_URL, depositJson(), K1))
            waitUntilBlocked(1)
            val waiting = executor.submitRequest(request("POST", DEPOSITS_URL, depositJson(amount = "400.00"), K1))
            waitUntilBlocked(2)
            release()
            listOf(failing, waiting).map { it.await() }
        }

        responses.map { it.statusCode() } shouldBe listOf(400, 200)
        assertBalance("100.00")
        count("deposit") shouldBe 1
        storedKeys().size shouldBe 1
    }

    @Test
    fun `should repeat purchase without waiting for locks while bond is being deleted`() {
        buyRedeemableBond()

        val deletion = whileLocked(LOCK_BOND) { executor, release ->
            val deletion = executor.submitRequest(request("DELETE", "$BONDS_URL/1", null))
            waitUntilBlocked(1)
            // The deletion has not happened yet, and the repeated request reads without locks.
            ok(postBond(bondJson(), K1))["id"].asLong() shouldBe 1
            release()
            deletion.await()
        }

        deletion.statusCode() shouldBe 200
        assertFailure(postBond(bondJson(), K1), 409, DELETED)
        assertBalance("5000.00")
        count("bond") shouldBe 0
    }

    @Test
    fun `should never save bond again when deletion and repeated request are simultaneous`() {
        buyRedeemableBond()

        val responses = whileLocked(LOCK_BOND) { executor, release ->
            val deletion = executor.submitRequest(request("DELETE", "$BONDS_URL/1", null))
            val repeated = List(4) { executor.submitRequest(request("POST", BONDS_URL, bondJson(), K1)) }
            waitUntilBlocked(1)
            release()
            (listOf(deletion) + repeated).map { it.await() }
        }

        responses.first().statusCode() shouldBe 200
        responses.drop(1).forEach {
            if (it.statusCode() == 200) ok(it)["id"].asLong() shouldBe 1 else assertFailure(it, 409, DELETED)
        }
        assertBalance("5000.00")
        count("bond") shouldBe 0
    }

    private fun sendWhileLocked(lock: String, requests: List<HttpRequest>): List<HttpResponse<String>> =
        whileLocked(lock) { executor, release ->
            val futures = requests.map { executor.submitRequest(it) }
            waitUntilBlocked(requests.size)
            release()
            futures.map { it.await() }
        }

    private fun <T> whileLocked(lock: String, block: (ExecutorService, release: () -> Unit) -> T): T {
        val executor = Executors.newFixedThreadPool(8)
        try {
            return DriverManager.getConnection(
                postgreSQLContainer.jdbcUrl, postgreSQLContainer.username, postgreSQLContainer.password
            ).use { connection ->
                connection.autoCommit = false
                connection.createStatement().use { it.execute(lock) }
                block(executor) { connection.commit() }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun ExecutorService.submitRequest(request: HttpRequest): Future<HttpResponse<String>> =
        submit(Callable { send(request) })

    private fun Future<HttpResponse<String>>.await(): HttpResponse<String> =
        get(2 * TIME_LIMIT.seconds, TimeUnit.SECONDS)

    private fun waitUntilBlocked(count: Int) {
        val deadline = System.nanoTime() + TIME_LIMIT.toNanos() / 2
        while (blockedSessions() < count) {
            check(System.nanoTime() < deadline) { "Only ${blockedSessions()} of $count requests wait" }
            Thread.sleep(20)
        }
    }

    private fun blockedSessions(): Int = jdbcTemplate.queryForObject(
        "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
        Int::class.javaObjectType
    )!!

    companion object {
        private const val LOCK_ACCOUNT = "select id from account where id = 1 for update"
        // An update which matches no row does not wait for a row lock, but it does wait for this one.
        private const val LOCK_ACCOUNT_TABLE = "lock table account in exclusive mode"
        private const val LOCK_BOND = "select id from bond where id = 1 for update"
    }
}
