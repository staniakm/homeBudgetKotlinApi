package com.example.demo.controller

import com.example.demo.service.DepositService
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired

/** Examples I1-I8 and I11 of the contract of step 6. */
class IdempotencyKeyTest : IdempotencyKeyHttpTest() {

    @Autowired
    private lateinit var depositService: DepositService

    @Test
    fun `should save deposit and take money only once when request is repeated`() {
        setBalance("5000.00")
        val first = ok(postDeposit(depositJson(), K1))
        assertBalance("4000.00")

        val repeated = ok(postDeposit(depositJson(), K1))

        repeated.toString() shouldBe first.toString()
        repeated["id"].asLong() shouldBe 1
        assertBalance("4000.00")
        count("deposit") shouldBe 1
        storedKeys() shouldBe listOf("$K1 DEPOSIT 1")
    }

    @Test
    fun `should save deposit twice when there is no key`() {
        setBalance("5000.00")

        ok(postDeposit(depositJson()))["id"].asLong() shouldBe 1
        ok(postDeposit(depositJson()))["id"].asLong() shouldBe 2

        assertBalance("3000.00")
        count("deposit") shouldBe 2
        count("request_key") shouldBe 0
    }

    @Test
    fun `should buy bond only once when request is repeated with same value of quantity`() {
        setBalance("5000.00")
        val first = ok(postBond(bondJson(), K1))
        assertBalance("4001.00")

        val repeated = ok(postBond(bondJson(quantity = "10.0"), K1))

        repeated.toString() shouldBe first.toString()
        repeated["id"].asLong() shouldBe 1
        assertBalance("4001.00")
        count("bond") shouldBe 1
        count("bond_period") shouldBe 3
        storedKeys() shouldBe listOf("$K1 BOND 1")
    }

    @Test
    fun `should redeem units only once when request is repeated`() {
        buyRedeemableBond()
        val redemption = redemptionJson("4", "100.00")
        val first = ok(postRedemption(1, redemption, K2))
        assertBalance("4401.00")

        val repeated = ok(postRedemption(1, redemption, K2))

        repeated.toString() shouldBe first.toString()
        repeated["redemptionId"].asLong() shouldBe 1
        assertBalance("4401.00")
        findBonds().single()["quantity"].asInt() shouldBe 6
        incomes() shouldBe listOf("2026-12-26 0.40 Odsetki: TOS1229")
        count("bond_redemption") shouldBe 1

        ok(postRedemption(1, redemption, K3))["redemptionId"].asLong() shouldBe 2

        assertBalance("4801.00")
        findBonds().single()["quantity"].asInt() shouldBe 2
        incomes() shouldBe List(2) { "2026-12-26 0.40 Odsetki: TOS1229" }
        storedKeys() shouldBe listOf("$K1 BOND 1", "$K2 BOND_REDEMPTION 1", "$K3 BOND_REDEMPTION 2")
        // The bond shows the units which are left now.
        ok(postBond(bondJson(), K1))["quantity"].asInt() shouldBe 2
        ok(postRedemption(1, redemption, K2))["redemptionId"].asLong() shouldBe 1
        assertBalance("4801.00")
    }

    @Test
    fun `should return redemption of all units when it is repeated`() {
        buyRedeemableBond()
        val redemption = redemptionJson("10", "100.00")
        val first = ok(postRedemption(1, redemption, K2))
        assertBalance("5001.00")

        val repeated = ok(postRedemption(1, redemption, K2))

        repeated.toString() shouldBe first.toString()
        assertBalance("5001.00")
        count("bond_redemption") shouldBe 1
        count("income") shouldBe 1
        // The purchase can be repeated too, with no units left.
        val bond = ok(postBond(bondJson(), K1))
        bond["id"].asLong() shouldBe 1
        bond["quantity"].asInt() shouldBe 0
        assertBalance("5001.00")
    }

    @Test
    fun `should reject key used for other amount`() {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))
        val before = snapshot()

        assertDifferentRequest(postDeposit(depositJson(amount = "1000.01"), K1))

        snapshot() shouldBe before
    }

    @Test
    fun `should reject key used in other endpoint`() {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))
        ok(postBond(bondJson(), K2))
        val before = snapshot()

        assertDifferentRequest(postBond(bondJson(), K1))
        assertDifferentRequest(postRedemption(1, redemptionJson("4", "100.00"), K1))
        assertDifferentRequest(postDeposit(depositJson(), K2))

        snapshot() shouldBe before
    }

    @Test
    fun `should reject key of redemption used for other bond or other content`() {
        buyRedeemableBond()
        on("2026-12-01") { ok(postBond(bondJson(), K3)) }
        setTime(TODAY)
        ok(postRedemption(1, redemptionJson("4", "100.00"), K2))
        val before = snapshot()

        assertDifferentRequest(postRedemption(2, redemptionJson("4", "100.00"), K2))
        assertDifferentRequest(postRedemption(99, redemptionJson("4", "100.00"), K2))
        assertDifferentRequest(postRedemption(1, redemptionJson("3", "100.00"), K2))
        assertDifferentRequest(postRedemption(1, redemptionJson("4", "100.01"), K2))
        assertDifferentRequest(postRedemption(1, redemptionJson("4", "100.00", "2026-12-26"), K2))

        snapshot() shouldBe before
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sameDeposits")
    fun `should treat deposit with same values as same request`(description: String, json: String) {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))

        ok(postDeposit(json, K1))["id"].asLong() shouldBe 1

        count("deposit") shouldBe 1
        assertBalance("4000.00")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("differentDeposits")
    fun `should treat deposit with other values as different request`(description: String, json: String) {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))
        val before = snapshot()

        assertDifferentRequest(postDeposit(json, K1))

        snapshot() shouldBe before
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            ""","purchaseDate":"2026-12-26"""",
            ""","deductFromAccount":true""",
            ""","margin":0"""
        ]
    )
    fun `should treat omitted bond field and given default as different requests`(field: String) {
        setBalance("5000.00")
        ok(postBond(bondJson(), K1))
        val before = snapshot()

        assertDifferentRequest(postBond(bondJson(extra = field), K1))

        snapshot() shouldBe before
    }

    @Test
    fun `should tell apart zero and omitted value but not different zeros`() {
        setBalance("5000.00")
        ok(postDeposit(depositJson(extra = ""","earlyCloseInterestPercent":0"""), K1))

        ok(postDeposit(depositJson(extra = ""","earlyCloseInterestPercent":0.00"""), K1))["id"].asLong() shouldBe 1
        assertDifferentRequest(postDeposit(depositJson(), K1))

        count("deposit") shouldBe 1
    }

    @Test
    fun `should tell apart keys which differ only in case`() {
        setBalance("5000.00")

        ok(postDeposit(depositJson(), "abcdefghijklmnop"))["id"].asLong() shouldBe 1
        ok(postDeposit(depositJson(), "ABCDEFGHIJKLMNOP"))["id"].asLong() shouldBe 2

        assertBalance("3000.00")
        count("request_key") shouldBe 2
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should not use up key when deposit fails for lack of money`(topUp: Boolean) {
        setBalance("500.00")
        assertFailure(postDeposit(depositJson(), K1), 400, NO_MONEY)
        count("request_key") shouldBe 0
        count("deposit") shouldBe 0
        assertBalance("500.00")

        if (topUp) {
            setBalance("1500.00")
            ok(postDeposit(depositJson(), K1))
            assertBalance("500.00")
        } else {
            ok(postDeposit(depositJson(amount = "400.00"), K1))
            assertBalance("100.00")
        }

        storedKeys() shouldBe listOf("$K1 DEPOSIT 1")
    }

    @Test
    fun `should not use up key when bond purchase or redemption is rejected`() {
        buyRedeemableBond()

        assertFailure(postBond(bondJson(quantity = "1000"), K2), 400, NO_MONEY)
        assertFailure(
            postRedemption(1, redemptionJson("11", "100.00"), K3), 400, "Quantity must be a whole number between 1 and 10"
        )
        assertFailure(
            postRedemption(99, redemptionJson("1", "100.00"), K3), 400, "Bond does not exist or is already redeemed"
        )

        storedKeys() shouldBe listOf("$K1 BOND 1")
        assertBalance("4001.00")
        ok(postBond(bondJson(quantity = "1"), K2))
        ok(postRedemption(1, redemptionJson("4", "100.00"), K3))
        count("request_key") shouldBe 3
    }

    @ParameterizedTest
    @ValueSource(strings = ["1e999999999", "1e2147483647", "1e-2147483647"])
    fun `should reject number with extreme exponent without keeping key`(number: String) {
        setBalance("5000.00")
        val before = snapshot()

        postDeposit(depositJson(amount = number), K1).statusCode() shouldBe 400
        postBond(bondJson(quantity = number), K2).statusCode() shouldBe 400
        postRedemption(1, redemptionJson(number, "100.00"), K3).statusCode() shouldBe 400

        snapshot() shouldBe before
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", "1", "abcdefghij12345", "\"abcdefghij123456\"", "abcdefgh ij123456", "abcdefgh.ij123456",
            "abcdefgh,ij123456", "abcdefgh+ij123456", TOO_LONG
        ]
    )
    fun `should reject key in wrong format`(key: String) {
        buyRedeemableBond()
        val before = snapshot()

        assertFailure(postDeposit(depositJson(), key), 400, BAD_KEY)
        assertFailure(postBond(bondJson(), key), 400, BAD_KEY)
        assertFailure(postRedemption(1, redemptionJson("4", "100.00"), key), 400, BAD_KEY)

        snapshot() shouldBe before
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should reject two headers`(sameKey: Boolean) {
        setBalance("5000.00")
        val before = snapshot()
        val second = if (sameKey) K1 else K2

        assertFailure(postDeposit(depositJson(), K1, second), 400, BAD_KEY)
        assertFailure(postBond(bondJson(), K1, second), 400, BAD_KEY)
        assertFailure(postRedemption(1, redemptionJson("4", "100.00"), K1, second), 400, BAD_KEY)

        snapshot() shouldBe before
    }

    @ParameterizedTest
    @ValueSource(strings = ["abcdefghij123456", "Ab-_567890123456", LONGEST])
    fun `should accept key in allowed format`(key: String) {
        setBalance("5000.00")

        ok(postDeposit(depositJson(), key))
        ok(postDeposit(depositJson(), key))

        count("deposit") shouldBe 1
        storedKeys() shouldBe listOf("$key DEPOSIT 1")
    }

    @Test
    fun `should read body before key and check key before values`() {
        assertFailure(postDeposit("{", "short"), 400, "Malformed request body")
        assertFailure(postDeposit("{", K1), 400, "Malformed request body")
        assertFailure(postDeposit(depositJson(amount = "-1"), "short"), 400, BAD_KEY)

        count("request_key") shouldBe 0
    }

    @Test
    fun `should check key before today's validation`() {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))

        // Without the key the request would be rejected because of the amount.
        assertDifferentRequest(postDeposit(depositJson(amount = "-1"), K1))
    }

    @Test
    fun `should repeat purchase without date after midnight`() {
        setBalance("5000.00")
        // 23:59 in the zone of the test clock.
        setTime("2026-12-26T21:59:00Z")
        ok(postBond(bondJson(), K1))["purchaseDate"].asText() shouldBe "2026-12-26"
        setTime("2026-12-26T22:01:00Z")

        val repeated = ok(postBond(bondJson(), K1))

        repeated["id"].asLong() shouldBe 1
        repeated["purchaseDate"].asText() shouldBe "2026-12-26"
        repeated["valuation"]["date"].asText() shouldBe "2026-12-27"
        assertBalance("4001.00")
        assertDifferentRequest(postBond(bondJson(extra = ""","purchaseDate":"2026-12-26""""), K1))
        count("bond") shouldBe 1
    }

    @Test
    fun `should repeat redemption without date on next day`() {
        buyRedeemableBond()
        val first = ok(postRedemption(1, redemptionJson("4", "100.00"), K2))
        setTime("2026-12-27T12:00:00Z")

        ok(postRedemption(1, redemptionJson("4", "100.00"), K2)).toString() shouldBe first.toString()

        first["redemptionDate"].asText() shouldBe "2026-12-26"
        assertBalance("4401.00")
    }

    @Test
    fun `should repeat requests when money is spent and account is deleted`() {
        buyRedeemableBond()
        ok(postDeposit(depositJson(), K2))
        ok(postRedemption(1, redemptionJson("4", "100.00"), K3))
        setBalance("0.00")
        testDataBuilder.accountDeleted(1)
        val before = snapshot()

        ok(postBond(bondJson(), K1))["id"].asLong() shouldBe 1
        ok(postDeposit(depositJson(), K2))["id"].asLong() shouldBe 1
        ok(postRedemption(1, redemptionJson("4", "100.00"), K3))["redemptionId"].asLong() shouldBe 1

        snapshot() shouldBe before
    }

    @Test
    fun `should repeat purchase after bond would already have matured`() {
        setBalance("5000.00")
        ok(postBond(bondJson(), K1))
        setTime("2031-01-01T12:00:00Z")

        ok(postBond(bondJson(), K1))["id"].asLong() shouldBe 1

        count("bond") shouldBe 1
    }

    @Test
    fun `should refuse to repeat purchase of deleted bond`() {
        setBalance("5000.00")
        ok(postBond(bondJson(), K1))
        delete(1).statusCode.value() shouldBe 200
        assertBalance("5000.00")
        storedKeys() shouldBe listOf("$K1 BOND 1")

        assertFailure(postBond(bondJson(), K1), 409, DELETED)
        // Different content is checked before the deletion.
        assertDifferentRequest(postBond(bondJson(quantity = "5"), K1))

        assertBalance("5000.00")
        count("bond") shouldBe 0

        ok(postBond(bondJson(), K2))["id"].asLong() shouldBe 2
        assertBalance("4001.00")
        count("bond") shouldBe 1
    }

    @Test
    fun `should return current state of deposit when automatic renewal is switched on`() {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))
        ok(send(request("PUT", "$DEPOSITS_URL/1", """{"autoRenew":true}""")))

        val repeated = ok(postDeposit(depositJson(), K1))

        repeated["id"].asLong() shouldBe 1
        repeated["autoRenew"].asBoolean() shouldBe true
        assertBalance("4000.00")
    }

    @Test
    fun `should return closed deposit without opening it again`() {
        setBalance("5000.00")
        ok(postDeposit(depositJson(), K1))
        ok(send(request("POST", "$DEPOSITS_URL/1/close", null)))
        assertBalance("5000.00")

        val repeated = ok(postDeposit(depositJson(), K1))

        repeated["id"].asLong() shouldBe 1
        repeated.has("atMaturity") shouldBe true
        assertBalance("5000.00")
        ok(send(request("GET", DEPOSITS_URL, null))).size() shouldBe 0
        count("deposit") shouldBe 1
    }

    @Test
    fun `should return original deposit instead of its renewal`() {
        setBalance("5000.00")
        val renewing = depositJson(extra = ""","autoRenew":true""")
        ok(postDeposit(renewing, K1))
        setTime("2027-06-26T12:00:00Z")
        depositService.settle(1)
        count("deposit") shouldBe 2

        val repeated = ok(postDeposit(renewing, K1))

        repeated["id"].asLong() shouldBe 1
        repeated["endDate"].asText() shouldBe "2027-06-26"
        count("deposit") shouldBe 2
        assertBalance("4000.00")
    }

    @Test
    fun `should ignore header in other endpoints`() {
        buyRedeemableBond()
        ok(postDeposit(depositJson(), K2))

        listOf("short", K1).forEach { key ->
            ok(send(request("PUT", "$DEPOSITS_URL/1", """{"autoRenew":true}""", key)))
            ok(send(request("GET", DEPOSITS_URL, null, key)))
        }
        ok(send(request("POST", "$DEPOSITS_URL/1/close", null, K2)))
        send(request("DELETE", "$BONDS_URL/1", null, "short")).statusCode() shouldBe 200

        count("request_key") shouldBe 2
        count("bond") shouldBe 0
    }

    @Test
    fun `should return remaining units when purchase is repeated after partial redemption`() {
        buyRedeemableBond()
        ok(postRedemption(1, redemptionJson("4", "100.00"), K2))

        val repeated = ok(postBond(bondJson(), K1))

        repeated["id"].asLong() shouldBe 1
        repeated["quantity"].asInt() shouldBe 6
        assertBalance("4401.00")
        count("bond") shouldBe 1
        count("bond_redemption") shouldBe 1
    }

    companion object {
        private const val NO_MONEY = "Account does not exist or has insufficient funds"
        private const val TEN = "abcdefghij"
        private const val LONGEST = TEN + TEN + TEN + TEN + TEN + TEN + TEN + TEN + TEN + TEN
        private const val TOO_LONG = LONGEST + "k"

        private fun deposit(
            amount: String = "1000.00", name: String = "Lokata", accountId: String = "1", annualRate: String = "5.00",
            endDate: String = "2027-06-26", extra: String = ""
        ) = """{"name":"$name","accountId":$accountId,"amount":$amount,"annualRate":$annualRate,"endDate":"$endDate"$extra}"""

        @JvmStatic
        fun sameDeposits(): List<Arguments> = listOf(
            Arguments.of("amount as integer", deposit(amount = "1000")),
            Arguments.of("amount with exponent", deposit(amount = "1e3")),
            Arguments.of("rate without zeros", deposit(annualRate = "5")),
            Arguments.of(
                "other order and spaces",
                """{ "endDate" : "2027-06-26", "annualRate": 5.00,
                    "amount": 1000.00, "accountId": 1, "name": "Lokata" }"""
            ),
            Arguments.of("unknown field", deposit(extra = ""","comment":"abc"""")),
            Arguments.of("explicit nulls", deposit(extra = ""","startDate":null,"autoRenew":null"""))
        )

        @JvmStatic
        fun differentDeposits(): List<Arguments> = listOf(
            Arguments.of("name in other case", deposit(name = "lokata")),
            Arguments.of("name with space", deposit(name = "Lokata ")),
            Arguments.of("other account", deposit(accountId = "2")),
            Arguments.of("other rate", deposit(annualRate = "5.0001")),
            Arguments.of("other end date", deposit(endDate = "2027-06-27")),
            Arguments.of("given start date of today", deposit(extra = ""","startDate":"2026-12-26"""")),
            Arguments.of("given default auto renew", deposit(extra = ""","autoRenew":false""")),
            Arguments.of("given default percent", deposit(extra = ""","earlyCloseInterestPercent":0""")),
            Arguments.of("given default deduction", deposit(extra = ""","deductFromAccount":true""")),
            // Would look like two fields if the values were simply joined.
            Arguments.of("name pretending other fields", deposit(name = "Lokata;accountId=1"))
        )
    }
}
