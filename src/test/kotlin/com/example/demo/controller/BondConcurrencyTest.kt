package com.example.demo.controller

import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Value
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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

    private fun sendAtOnce(count: Int): List<HttpResponse<String>> {
        val client = HttpClient.newBuilder().connectTimeout(TIME_LIMIT).build()
        val request = HttpRequest.newBuilder(URI("http://localhost:$port$BONDS_URL"))
            .timeout(TIME_LIMIT)
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """{"accountId":2,"type":"TOS","quantity":3,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00}"""
                )
            )
            .build()
        val ready = CountDownLatch(count)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(count)
        try {
            val futures = List(count) {
                executor.submit(Callable {
                    ready.countDown()
                    check(start.await(TIME_LIMIT.seconds, TimeUnit.SECONDS)) { "Purchases were not started" }
                    client.send(request, HttpResponse.BodyHandlers.ofString())
                })
            }
            check(ready.await(TIME_LIMIT.seconds, TimeUnit.SECONDS)) { "Threads are not ready" }
            start.countDown()
            return futures.map { it.get(2 * TIME_LIMIT.seconds, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    companion object {
        private val TIME_LIMIT: Duration = Duration.ofSeconds(30)
    }
}
