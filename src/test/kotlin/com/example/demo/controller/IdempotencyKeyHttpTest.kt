package com.example.demo.controller

import com.fasterxml.jackson.databind.JsonNode
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Value
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Shared requests and checks of the tests of the `Idempotency-Key` header. The requests are sent by the Java client,
 * which can send an empty header and the same header twice. Today is 2026-12-26.
 */
abstract class IdempotencyKeyHttpTest : BondHttpTest() {

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(TIME_LIMIT).build()

    protected fun request(
        method: String, path: String, json: String?, vararg keys: String
    ): HttpRequest {
        val builder = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
            .timeout(TIME_LIMIT)
            .header("Content-Type", "application/json")
            .method(
                method,
                if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json)
            )
        keys.forEach { builder.header(HEADER, it) }
        return builder.build()
    }

    protected fun send(request: HttpRequest): HttpResponse<String> =
        client.send(request, HttpResponse.BodyHandlers.ofString())

    protected fun post(path: String, json: String, vararg keys: String): HttpResponse<String> =
        send(request("POST", path, json, *keys))

    protected fun postDeposit(json: String, vararg keys: String) = post(DEPOSITS_URL, json, *keys)

    protected fun postBond(json: String, vararg keys: String) = post(BONDS_URL, json, *keys)

    protected fun postRedemption(bondId: Long, json: String, vararg keys: String) =
        post("$BONDS_URL/$bondId/redeem", json, *keys)

    protected fun ok(response: HttpResponse<String>): JsonNode {
        withClue(response.body()) { response.statusCode() shouldBe 200 }
        return objectMapper.readTree(response.body())
    }

    protected fun assertFailure(response: HttpResponse<String>, status: Int, message: String) {
        withClue(response.body()) {
            response.statusCode() shouldBe status
            val error = objectMapper.readTree(response.body())
            error["message"].asText() shouldBe message
            error["code"].asText() shouldBe mapOf(400 to "BAD_REQUEST", 409 to "CONFLICT", 500 to "INTERNAL_SERVER_ERROR")
                .getValue(status)
        }
    }

    protected fun assertDifferentRequest(response: HttpResponse<String>) =
        assertFailure(response, 409, DIFFERENT_REQUEST)

    protected fun assertBalance(expected: String) = balance() shouldBeEqualComparingTo BigDecimal(expected)

    protected fun count(table: String): Int =
        jdbcTemplate.queryForObject("select count(*) from $table", Int::class.javaObjectType)!!

    /** Key, operation and id of the saved object of every stored key. */
    protected fun storedKeys(): List<String> = jdbcTemplate.queryForList(
        "select concat_ws(' ', key, operation, object_id) from request_key order by id", String::class.java
    ).map { it.toString() }

    /** Rows of every table that one of the three operations could change. */
    protected fun snapshot(): Map<String, List<Map<String, Any?>>> =
        storedData() + listOf("deposit", "request_key").associateWith {
            jdbcTemplate.queryForList("select * from $it order by id")
        }

    protected fun depositJson(
        amount: String = "1000.00", name: String = "Lokata", endDate: String = "2027-06-26", extra: String = ""
    ) = """{"name":"$name","accountId":1,"amount":$amount,"annualRate":5.00,"endDate":"$endDate"$extra}"""

    /** 10 TOS at 99.90, so 999.00, bought today. */
    protected fun bondJson(quantity: String = "10", extra: String = "") =
        """{"accountId":1,"type":"TOS","quantity":$quantity,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00,
            "purchasePrice":99.90$extra}"""

    /** 10 TOS bought on 2026-12-01 with [K1], so they can be redeemed today. The balance is 4001.00 afterwards. */
    protected fun buyRedeemableBond() {
        setBalance("5000.00")
        on("2026-12-01") { ok(postBond(bondJson(), K1)) }
        setTime(TODAY)
    }

    companion object {
        const val HEADER = "Idempotency-Key"
        const val DEPOSITS_URL = "/api/deposits"
        const val K1 = "11111111-aaaa-4bbb-8ccc-000000000001"
        const val K2 = "22222222-aaaa-4bbb-8ccc-000000000002"
        const val K3 = "33333333-aaaa-4bbb-8ccc-000000000003"
        const val BAD_KEY = "Idempotency-Key must have 16 to 100 letters, digits, hyphens or underscores"
        const val DIFFERENT_REQUEST = "Idempotency-Key was already used for a different request"
        const val DELETED = "The item saved with this Idempotency-Key was deleted"
        val TIME_LIMIT: Duration = Duration.ofSeconds(30)
    }
}
