package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.TestHttpResponse
import com.example.demo.entity.Account
import com.example.demo.entity.AccountOperation
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal

class BondControllerTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-12-26T12:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
    }

    @Test
    fun `should return empty list when no bonds exist`() {
        val response = restTemplate.getForEntity(BONDS_URL, String::class.java)

        response.statusCode shouldBe HttpStatus.OK
        assertJson(response.body!!, "[]")
    }

    @Test
    fun `should buy fixed rate bond and take money from account`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val response = postBond(
            """{"accountId":1,"type":"TOS","quantity":3,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00,
                "purchaseDate":"2026-12-10"}"""
        )

        response.statusCode shouldBe HttpStatus.OK
        val expected = """
            {"id":1,"accountId":1,"type":"TOS","series":"TOS1229","quantity":3,"purchasePrice":100.00,"nominalValue":300.00,
             "purchaseDate":"2026-12-10","maturityDate":"2029-12-10","recordedDate":"2026-12-26",
             "margin":null,"earlyRedemptionFee":1.00,"periods":[
              {"number":1,"startDate":"2026-12-10","endDate":"2027-12-10","annualRate":4.40},
              {"number":2,"startDate":"2027-12-10","endDate":"2028-12-10","annualRate":4.40},
              {"number":3,"startDate":"2028-12-10","endDate":"2029-12-10","annualRate":4.40}]}"""
        assertJson(response.body!!, expected)
        assertJson(bondsBody(), "[$expected]")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("700.00")
    }

    @Test
    fun `should record variable rate bond without taking money from account`() {
        testDataBuilder.account(1, BigDecimal("50.00"))

        val response = postBond(
            """{"accountId":1,"type":"COI","quantity":10,"firstPeriodRate":4.75,"margin":1.50,
                "earlyRedemptionFee":2.00,"deductFromAccount":false}"""
        )

        response.statusCode shouldBe HttpStatus.OK
        val expected = """
            {"id":1,"accountId":1,"type":"COI","series":"COI1230","quantity":10,"purchasePrice":100.00,"nominalValue":1000.00,
             "purchaseDate":"2026-12-26","maturityDate":"2030-12-26","recordedDate":"2026-12-26",
             "margin":1.50,"earlyRedemptionFee":2.00,"periods":[
              {"number":1,"startDate":"2026-12-26","endDate":"2027-12-26","annualRate":4.75},
              {"number":2,"startDate":"2027-12-26","endDate":"2028-12-26","annualRate":null},
              {"number":3,"startDate":"2028-12-26","endDate":"2029-12-26","annualRate":null},
              {"number":4,"startDate":"2029-12-26","endDate":"2030-12-26","annualRate":null}]}"""
        assertJson(response.body!!, expected)
        assertJson(bondsBody(), "[$expected]")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("50.00")
    }

    @ParameterizedTest
    @CsvSource(
        "OTS, OTS0327, 2027-03-26, 1",
        "ROR, ROR1227, 2027-12-26, 12",
        "DOR, DOR1228, 2028-12-26, 24",
        "TOS, TOS1229, 2029-12-26, 3",
        "COI, COI1230, 2030-12-26, 4",
        "EDO, EDO1236, 2036-12-26, 10",
        "ROS, ROS1232, 2032-12-26, 6",
        "ROD, ROD1238, 2038-12-26, 12"
    )
    fun `should buy every bond type with its own term and rates`(
        type: String, series: String, maturityDate: String, periodCount: Int
    ) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postBond(validRequest(type)).statusCode shouldBe HttpStatus.OK

        val bond = findBonds().single()
        bond["type"].asText() shouldBe type
        bond["series"].asText() shouldBe series
        bond["purchaseDate"].asText() shouldBe "2026-12-26"
        bond["maturityDate"].asText() shouldBe maturityDate
        bond["margin"].isNull shouldBe (type in FIXED_RATE_TYPES)
        bond["earlyRedemptionFee"].isNull shouldBe (type == "OTS")
        val periods = bond["periods"].toList()
        periods.map { it["number"].asInt() } shouldContainExactly (1..periodCount).toList()
        periods.first()["startDate"].asText() shouldBe "2026-12-26"
        periods.last()["endDate"].asText() shouldBe maturityDate
        periods.zipWithNext().forEach { (previous, next) -> next["startDate"].asText() shouldBe previous["endDate"].asText() }
        periods.first()["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal("4.40")
        periods.drop(1).forEach { period ->
            if (type in FIXED_RATE_TYPES) {
                period["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal("4.40")
            } else {
                period["annualRate"].isNull shouldBe true
            }
        }
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("700.00")
    }

    @Test
    fun `should count monthly periods from purchase on last day of month`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postBond(validRequest("ROR", "purchaseDate" to "2026-03-31")).statusCode shouldBe HttpStatus.OK

        val bond = findBonds().single()
        bond["series"].asText() shouldBe "ROR0327"
        bond["maturityDate"].asText() shouldBe "2027-03-31"
        val ends = listOf(
            "2026-04-30", "2026-05-31", "2026-06-30", "2026-07-31", "2026-08-31", "2026-09-30",
            "2026-10-31", "2026-11-30", "2026-12-31", "2027-01-31", "2027-02-28", "2027-03-31"
        )
        bond["periods"].map { it["endDate"].asText() } shouldContainExactly ends
        bond["periods"].map { it["startDate"].asText() } shouldContainExactly listOf("2026-03-31") + ends.dropLast(1)
    }

    @Test
    fun `should shorten term of bond bought on last day of month`() {
        setTime("2026-08-31T12:00:00Z")
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postBond(validRequest("OTS")).statusCode shouldBe HttpStatus.OK

        val bond = findBonds().single()
        bond["series"].asText() shouldBe "OTS1126"
        bond["maturityDate"].asText() shouldBe "2026-11-30"
        bond["periods"].single()["endDate"].asText() shouldBe "2026-11-30"
    }

    @ParameterizedTest
    @CsvSource("true, 700.00", "false, 1000.00")
    fun `should record bond bought in the past`(deductFromAccount: Boolean, expectedBalance: BigDecimal) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postBond(
            validRequest("EDO", "purchaseDate" to "2024-02-29", "deductFromAccount" to deductFromAccount)
        ).statusCode shouldBe HttpStatus.OK

        val bond = findBonds().single()
        bond["series"].asText() shouldBe "EDO0234"
        bond["purchaseDate"].asText() shouldBe "2024-02-29"
        bond["recordedDate"].asText() shouldBe "2026-12-26"
        bond["maturityDate"].asText() shouldBe "2034-02-28"
        val periods = bond["periods"].toList()
        periods[0]["endDate"].asText() shouldBe "2025-02-28"
        periods[3]["endDate"].asText() shouldBe "2028-02-29"
        periods[9]["endDate"].asText() shouldBe "2034-02-28"
        balanceOf(1) shouldBeEqualComparingTo expectedBalance
    }

    @Test
    fun `should use default values when optional fields are missing`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val response = postBond("""{"accountId":1,"type":"OTS","quantity":3,"firstPeriodRate":2.5}""")

        assertBoughtTodayWithDefaults(response)
    }

    @Test
    fun `should use default values when optional fields are null`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val response = postBond(
            """{"accountId":1,"type":"OTS","quantity":3,"firstPeriodRate":2.5,"margin":null,
                "earlyRedemptionFee":null,"purchasePrice":null,"purchaseDate":null,"deductFromAccount":null}"""
        )

        assertBoughtTodayWithDefaults(response)
    }

    @Test
    fun `should buy bonds for whole account balance`() {
        testDataBuilder.account(1, BigDecimal("300.00"))

        postBond(validRequest("TOS")).statusCode shouldBe HttpStatus.OK

        findBonds().size shouldBe 1
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("0.00")
    }

    @Test
    fun `should reject bond when one grosz is missing on account`() {
        testDataBuilder.account(1, BigDecimal("299.99"))

        assertRejected(validRequest("TOS"), NO_ACCOUNT_OR_FUNDS, balance = "299.99")
    }

    @Test
    fun `should reject second bond when first one used the money`() {
        testDataBuilder.account(1, BigDecimal("500.00"))
        postBond(validRequest("TOS")).statusCode shouldBe HttpStatus.OK

        assertError(postBond(validRequest("TOS")), NO_ACCOUNT_OR_FUNDS)

        findBonds().size shouldBe 1
        countRows("bond_period") shouldBe 3
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("200.00")
    }

    @Test
    fun `should exchange bonds for lower price and keep full nominal value`() {
        testDataBuilder.account(1, BigDecimal("5000.00"))

        val response = postBond(
            """{"accountId":1,"type":"TOS","quantity":50,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00,
                "purchasePrice":99.90}"""
        )

        response.statusCode shouldBe HttpStatus.OK
        val expected = """{"id":1,"quantity":50,"purchasePrice":99.90,"nominalValue":5000.00}"""
        assertJson(response.body!!, expected)
        assertJson(bondsBody(), "[$expected]")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("5.00")
    }

    @Test
    fun `should buy bonds at lower price for whole account balance`() {
        testDataBuilder.account(1, BigDecimal("299.70"))

        postBond(validRequest("TOS", "purchasePrice" to BigDecimal("99.90"))).statusCode shouldBe HttpStatus.OK

        findBonds().size shouldBe 1
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("0.00")
    }

    @Test
    fun `should reject bond at lower price when one grosz is missing on account`() {
        testDataBuilder.account(1, BigDecimal("299.69"))

        assertRejected(
            validRequest("TOS", "purchasePrice" to BigDecimal("99.90")), NO_ACCOUNT_OR_FUNDS, balance = "299.69"
        )
    }

    @Test
    fun `should only store price when bond is not deducted from account`() {
        testDataBuilder.account(1, BigDecimal("50.00"))

        postBond(
            validRequest("TOS", "purchasePrice" to BigDecimal("99.90"), "deductFromAccount" to false)
        ).statusCode shouldBe HttpStatus.OK

        val bond = findBonds().single()
        bond["purchasePrice"].decimalValue() shouldBeEqualComparingTo BigDecimal("99.90")
        bond["nominalValue"].decimalValue() shouldBeEqualComparingTo BigDecimal("300.00")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("50.00")
    }

    @ParameterizedTest
    @CsvSource("true, true", "false, false", "null, true", "missing, true")
    fun `should store if bond was deducted from account`(deductFromAccount: String, expected: Boolean) {
        testDataBuilder.account(1, BigDecimal("1000.00"))
        val request = if (deductFromAccount == "missing") {
            validRequest("TOS")
        } else {
            validRequest("TOS", "deductFromAccount" to deductFromAccount.toBooleanStrictOrNull())
        }

        postBond(request).statusCode shouldBe HttpStatus.OK

        jdbcTemplate.queryForList("select deducted_from_account from bond", Boolean::class.javaObjectType)
            .toList() shouldBe listOf(expected)
    }

    @Test
    fun `should take money only from selected account`() {
        testDataBuilder.account(1, BigDecimal("1000.00"), "account1")
        testDataBuilder.account(2, BigDecimal("500.00"), "account2")

        postBond(validRequest("TOS", "accountId" to 2)).statusCode shouldBe HttpStatus.OK

        findBonds().single()["accountId"].asInt() shouldBe 2
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("1000.00")
        balanceOf(2) shouldBeEqualComparingTo BigDecimal("200.00")
    }

    @Test
    fun `should not create income or invoice for bond`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postBond(validRequest("TOS")).statusCode shouldBe HttpStatus.OK

        val operations = restTemplate.getForEntity("/api/account/1/operations", Array<AccountOperation>::class.java)
        operations.statusCode shouldBe HttpStatus.OK
        operations.body!!.toList().shouldBeEmpty()
        countRows("income") shouldBe 0
        countRows("invoice") shouldBe 0
    }

    @Test
    fun `should list bonds ordered by maturity date and then by id`() {
        testDataBuilder.account(1, BigDecimal("2000.00"))
        listOf("TOS", "ROR", "OTS", "ROR").forEach { postBond(validRequest(it)).statusCode shouldBe HttpStatus.OK }
        // Rewriting the row moves it in the table, so the order cannot come from the order of inserts.
        jdbcTemplate.update("update bond set quantity = quantity where id = 2")

        val bonds = findBonds()

        bonds.map { it["id"].asLong() } shouldContainExactly listOf(3L, 2L, 4L, 1L)
        bonds.map { it["maturityDate"].asText() } shouldContainExactly
            listOf("2027-03-26", "2027-12-26", "2027-12-26", "2029-12-26")
    }

    @Test
    fun `should keep periods of several bonds separate and in order`() {
        testDataBuilder.account(1, BigDecimal("2000.00"))
        postBond(validRequest("TOS", "firstPeriodRate" to BigDecimal("4.10"))).statusCode shouldBe HttpStatus.OK
        postBond(validRequest("TOS", "firstPeriodRate" to BigDecimal("4.20"))).statusCode shouldBe HttpStatus.OK
        postBond(validRequest("ROR", "firstPeriodRate" to BigDecimal("4.30"))).statusCode shouldBe HttpStatus.OK
        // Rewriting the rows moves them in the table, so the order cannot come from the order of inserts.
        jdbcTemplate.update("update bond_period set number = number where number = 1")

        val periodsById = findBonds().associate { it["id"].asLong() to it["periods"].toList() }

        periodsById.keys shouldBe setOf(1L, 2L, 3L)
        periodsById.getValue(1).map { it["number"].asInt() } shouldContainExactly listOf(1, 2, 3)
        periodsById.getValue(2).map { it["number"].asInt() } shouldContainExactly listOf(1, 2, 3)
        periodsById.getValue(3).map { it["number"].asInt() } shouldContainExactly (1..12).toList()
        periodsById.getValue(1).forEach { it["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal("4.10") }
        periodsById.getValue(2).forEach { it["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal("4.20") }
        periodsById.getValue(3).first()["annualRate"].decimalValue() shouldBeEqualComparingTo BigDecimal("4.30")
    }

    @Test
    fun `should not list closed bond`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))
        repeat(2) { postBond(validRequest("TOS")).statusCode shouldBe HttpStatus.OK }

        jdbcTemplate.update(
            """insert into bond_redemption (bond_id, redemption_date, quantity, price, payout)
                values (1, '2026-12-26', 3, 100.00, 300.00)"""
        ) shouldBe 1
        jdbcTemplate.update("update bond set closed_date = '2026-12-26' where id = 1") shouldBe 1

        findBonds().map { it["id"].asLong() } shouldContainExactly listOf(2L)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptedBoundaryValues")
    fun `should accept boundary value`(
        description: String, type: String, field: String, value: Any, expectedInList: Any
    ) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        postBond(validRequest(type, field to value, "deductFromAccount" to false)).statusCode shouldBe HttpStatus.OK

        val bond = findBonds().single()
        val stored = if (field == "firstPeriodRate") bond["periods"].first()["annualRate"] else bond[field]
        if (expectedInList is BigDecimal) {
            stored.decimalValue() shouldBeEqualComparingTo expectedInList
        } else {
            stored.asText() shouldBe expectedInList
        }
    }

    @Test
    fun `should calculate nominal value of largest purchase`() {
        testDataBuilder.account(1, BigDecimal("100000000.00"))

        postBond(validRequest("TOS", "quantity" to 1000000)).statusCode shouldBe HttpStatus.OK

        findBonds().single()["nominalValue"].decimalValue() shouldBeEqualComparingTo BigDecimal("100000000.00")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("0.00")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedValues")
    fun `should reject invalid value`(
        description: String, type: String, overrides: Map<String, Any?>, message: String
    ) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest(type, *overrides.toList().toTypedArray()), message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["accountId", "type", "quantity", "firstPeriodRate"])
    fun `should reject request without required field`(field: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest("TOS") - field, MALFORMED)
    }

    @ParameterizedTest
    @ValueSource(strings = ["accountId", "type", "quantity", "firstPeriodRate"])
    fun `should reject request with null in required field`(field: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest("TOS", field to null), MALFORMED)
    }

    @ParameterizedTest
    @ValueSource(strings = ["ROR", "DOR", "COI", "EDO", "ROS", "ROD"])
    fun `should require margin for variable rate bond`(type: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest(type) - "margin", "Margin is required for $type")
        assertRejected(validRequest(type, "margin" to null), "Margin is required for $type")
    }

    @ParameterizedTest
    @ValueSource(strings = ["OTS", "TOS"])
    fun `should not allow margin for fixed rate bond`(type: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest(type, "margin" to BigDecimal("1.50")), "Margin is not allowed for $type")
        assertRejected(validRequest(type, "margin" to 0), "Margin is not allowed for $type")
    }

    @ParameterizedTest
    @ValueSource(strings = ["ROR", "DOR", "TOS", "COI", "EDO", "ROS", "ROD"])
    fun `should require early redemption fee`(type: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val message = "Early redemption fee is required for $type"
        assertRejected(validRequest(type) - "earlyRedemptionFee", message)
        assertRejected(validRequest(type, "earlyRedemptionFee" to null), message)
    }

    @Test
    fun `should not allow early redemption fee for OTS`() {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        val message = "Early redemption fee is not allowed for OTS"
        assertRejected(validRequest("OTS", "earlyRedemptionFee" to BigDecimal("1.00")), message)
        assertRejected(validRequest("OTS", "earlyRedemptionFee" to 0), message)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `should reject bond bought in the future`(deductFromAccount: Boolean) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(
            validRequest("TOS", "purchaseDate" to "2026-12-27", "deductFromAccount" to deductFromAccount),
            "Purchase date cannot be in the future"
        )
    }

    @ParameterizedTest
    @CsvSource(
        "OTS, 2026-09-26, true",
        "OTS, 2026-09-26, false",
        "OTS, 2026-01-10, false",
        "ROR, 2025-12-26, false",
        "TOS, 2020-01-01, false"
    )
    fun `should reject bond that matures today or earlier`(
        type: String, purchaseDate: String, deductFromAccount: Boolean
    ) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(
            validRequest(type, "purchaseDate" to purchaseDate, "deductFromAccount" to deductFromAccount),
            "Bond has already matured"
        )
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = ["true | $NO_ACCOUNT_OR_FUNDS", "false | $NO_ACCOUNT"])
    fun `should reject bond for unknown account`(deductFromAccount: Boolean, message: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertRejected(validRequest("TOS", "accountId" to 99, "deductFromAccount" to deductFromAccount), message)
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = ["true | $NO_ACCOUNT_OR_FUNDS", "false | $NO_ACCOUNT"])
    fun `should reject bond for deleted account`(deductFromAccount: Boolean, message: String) {
        testDataBuilder.deletedAccount(1, BigDecimal("1000.00"))

        assertRejected(validRequest("TOS", "deductFromAccount" to deductFromAccount), message)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{invalid-json}",
            """{"accountId":1,"type":"TOS","quantity":"abc","firstPeriodRate":4.40,"earlyRedemptionFee":1.00}""",
            """{"accountId":1,"type":"TOS","quantity":3,"firstPeriodRate":4.40,"earlyRedemptionFee":1.00,
                "purchaseDate":"not-a-date"}"""
        ]
    )
    fun `should reject malformed json`(json: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        assertError(postBond(json), MALFORMED)
        assertNothingChanged("1000.00")
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "bond cannot be saved, bond, quantity <> 3",
        "last period cannot be saved, bond_period, number < 3"
    )
    fun `should give money back when saving fails`(description: String, table: String, condition: String) {
        testDataBuilder.account(1, BigDecimal("1000.00"))

        jdbcTemplate.execute("alter table $table add constraint test_forced_failure check ($condition)")
        try {
            postBond(validRequest("TOS")).statusCode.is2xxSuccessful shouldBe false

            assertNothingChanged("1000.00")
        } finally {
            jdbcTemplate.execute("alter table $table drop constraint test_forced_failure")
        }

        // The same purchase works without the constraint, so nothing else caused the failure.
        postBond(validRequest("TOS")).statusCode shouldBe HttpStatus.OK
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("700.00")
    }

    // Three bonds, so 300.00. Has the margin and the fee only when the type needs them.
    private fun validRequest(type: String, vararg overrides: Pair<String, Any?>): Map<String, Any?> = buildMap {
        put("accountId", 1)
        put("type", type)
        put("quantity", 3)
        put("firstPeriodRate", BigDecimal("4.40"))
        if (type !in FIXED_RATE_TYPES) put("margin", BigDecimal("1.50"))
        if (type != "OTS") put("earlyRedemptionFee", BigDecimal("1.00"))
        putAll(overrides)
    }

    private fun postBond(request: Map<String, Any?>): TestHttpResponse<String> =
        postBond(objectMapper.writeValueAsString(request))

    private fun postBond(json: String): TestHttpResponse<String> {
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_JSON
        return restTemplate.exchange(BONDS_URL, HttpMethod.POST, HttpEntity(json, headers), String::class.java)
    }

    private fun bondsBody(): String {
        val response = restTemplate.getForEntity(BONDS_URL, String::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!
    }

    private fun findBonds(): List<JsonNode> = objectMapper.readTree(bondsBody()).toList()

    private fun balanceOf(accountId: Int): BigDecimal =
        restTemplate.getForEntity("/api/account/all", Array<Account>::class.java).body!!.first { it.id == accountId }.amount

    // Reads the table directly, because the API does not return deleted accounts.
    private fun storedBalance(accountId: Int): BigDecimal =
        jdbcTemplate.queryForObject("select money from account where id = ?", BigDecimal::class.java, accountId)!!

    private fun countRows(table: String): Int =
        jdbcTemplate.queryForObject("select count(*) from $table", Int::class.javaObjectType)!!

    private fun assertBoughtTodayWithDefaults(response: TestHttpResponse<String>) {
        response.statusCode shouldBe HttpStatus.OK
        val expected = """
            {"id":1,"accountId":1,"type":"OTS","series":"OTS0327","quantity":3,"purchasePrice":100.00,"nominalValue":300.00,
             "purchaseDate":"2026-12-26","maturityDate":"2027-03-26","recordedDate":"2026-12-26",
             "margin":null,"earlyRedemptionFee":null,"periods":[
              {"number":1,"startDate":"2026-12-26","endDate":"2027-03-26","annualRate":2.5}]}"""
        assertJson(response.body!!, expected)
        assertJson(bondsBody(), "[$expected]")
        balanceOf(1) shouldBeEqualComparingTo BigDecimal("700.00")
    }

    private fun assertRejected(request: Map<String, Any?>, message: String, balance: String = "1000.00") {
        assertError(postBond(request), message)
        assertNothingChanged(balance)
    }

    private fun assertError(response: TestHttpResponse<String>, message: String) {
        withClue(response.body) {
            response.statusCode shouldBe HttpStatus.BAD_REQUEST
            objectMapper.readTree(response.body!!)["message"].asText() shouldBe message
        }
    }

    private fun assertNothingChanged(balance: String) {
        countRows("bond") shouldBe 0
        countRows("bond_period") shouldBe 0
        storedBalance(1) shouldBeEqualComparingTo BigDecimal(balance)
    }

    private fun assertJson(actual: String, expected: String) =
        assertJson(objectMapper.readTree(actual), objectMapper.readTree(expected), "$")

    // Every expected field must be present, also when it is null. Additional fields are allowed, because the contract
    // lets later steps add them. It does not promise the scale of decimal values, so they are compared by value.
    private fun assertJson(actual: JsonNode, expected: JsonNode, path: String) {
        withClue("$path in $actual") {
            actual.nodeType shouldBe expected.nodeType
            when {
                expected.isObject -> expected.fieldNames().forEach { field ->
                    withClue("$path.$field is present") { actual.has(field) shouldBe true }
                    assertJson(actual[field], expected[field], "$path.$field")
                }
                expected.isArray -> {
                    actual.size() shouldBe expected.size()
                    expected.forEachIndexed { index, item -> assertJson(actual[index], item, "$path[$index]") }
                }
                expected.isNumber -> {
                    if (expected.isIntegralNumber) actual.isIntegralNumber shouldBe true
                    actual.decimalValue() shouldBeEqualComparingTo expected.decimalValue()
                }
                else -> actual.toString() shouldBe expected.toString()
            }
        }
    }

    companion object {
        private const val BONDS_URL = "/api/bonds"
        private const val MALFORMED = "Malformed request body"
        private const val NO_ACCOUNT_OR_FUNDS = "Account does not exist or has insufficient funds"
        private const val NO_ACCOUNT = "Account does not exist"
        private const val QUANTITY = "Quantity must be a whole number between 1 and 1000000"
        private const val RATE = "First period rate must be between 0 and 100, with up to 4 decimal places"
        private const val MARGIN = "Margin must be between 0 and 100, with up to 4 decimal places"
        private const val FEE = "Early redemption fee must be between 0 and 100, with up to 2 decimal places"
        private const val PRICE =
            "Purchase price must be greater than 0 and at most 100, with up to 2 decimal places"

        private val FIXED_RATE_TYPES = setOf("OTS", "TOS")
        private val objectMapper = ObjectMapper()

        private fun rejected(
            description: String, type: String, message: String, vararg overrides: Pair<String, Any?>
        ): Arguments = Arguments.of(description, type, mapOf(*overrides), message)

        private fun accepted(description: String, type: String, field: String, value: String): Arguments =
            Arguments.of(description, type, field, BigDecimal(value), BigDecimal(value))

        @JvmStatic
        fun acceptedBoundaryValues(): List<Arguments> = listOf(
            accepted("quantity 1", "TOS", "quantity", "1"),
            accepted("quantity 1000000", "TOS", "quantity", "1000000"),
            accepted("rate 0", "TOS", "firstPeriodRate", "0"),
            accepted("rate 100", "TOS", "firstPeriodRate", "100"),
            accepted("rate with 4 decimal places", "TOS", "firstPeriodRate", "4.1234"),
            accepted("margin 0", "COI", "margin", "0"),
            accepted("margin 100", "COI", "margin", "100"),
            accepted("margin with 4 decimal places", "COI", "margin", "1.2345"),
            accepted("fee 0", "TOS", "earlyRedemptionFee", "0"),
            accepted("fee 100", "TOS", "earlyRedemptionFee", "100"),
            accepted("fee with 2 decimal places", "TOS", "earlyRedemptionFee", "0.75"),
            accepted("price 0.01", "TOS", "purchasePrice", "0.01"),
            accepted("price 100", "TOS", "purchasePrice", "100"),
            Arguments.of("purchase today", "TOS", "purchaseDate", "2026-12-26", "2026-12-26"),
            Arguments.of("maturity tomorrow", "OTS", "purchaseDate", "2026-09-27", "2026-09-27")
        )

        @JvmStatic
        fun rejectedValues(): List<Arguments> = listOf(
            rejected("unknown type", "TOS", MALFORMED, "type" to "XYZ"),
            rejected("type in lower case", "TOS", MALFORMED, "type" to "tos"),
            rejected("quantity 0", "TOS", QUANTITY, "quantity" to 0),
            rejected("negative quantity", "TOS", QUANTITY, "quantity" to -1),
            rejected("fractional quantity", "TOS", QUANTITY, "quantity" to BigDecimal("1.5")),
            rejected("too large quantity", "TOS", QUANTITY, "quantity" to 1000001, "deductFromAccount" to false),
            rejected(
                "quantity above int range", "TOS", QUANTITY, "quantity" to 4294967297L, "deductFromAccount" to false
            ),
            rejected("negative rate", "TOS", RATE, "firstPeriodRate" to BigDecimal("-0.0001")),
            rejected("rate above 100", "TOS", RATE, "firstPeriodRate" to BigDecimal("100.0001")),
            rejected("rate with 5 decimal places", "TOS", RATE, "firstPeriodRate" to BigDecimal("4.12345")),
            rejected("negative margin", "COI", MARGIN, "margin" to BigDecimal("-0.0001")),
            rejected("margin above 100", "COI", MARGIN, "margin" to BigDecimal("100.0001")),
            rejected("margin with 5 decimal places", "COI", MARGIN, "margin" to BigDecimal("1.12345")),
            rejected("negative fee", "TOS", FEE, "earlyRedemptionFee" to BigDecimal("-0.01")),
            rejected("fee above 100", "TOS", FEE, "earlyRedemptionFee" to BigDecimal("100.01")),
            rejected("fee with 3 decimal places", "TOS", FEE, "earlyRedemptionFee" to BigDecimal("1.001")),
            rejected("price 0", "TOS", PRICE, "purchasePrice" to 0),
            rejected("negative price", "TOS", PRICE, "purchasePrice" to BigDecimal("-0.01")),
            rejected("price above 100", "TOS", PRICE, "purchasePrice" to BigDecimal("100.01")),
            rejected("price with 3 decimal places", "TOS", PRICE, "purchasePrice" to BigDecimal("99.901")),
            rejected(
                "price 0 without deduction", "TOS", PRICE, "purchasePrice" to 0, "deductFromAccount" to false
            )
        )
    }
}
