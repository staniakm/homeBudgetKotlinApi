package com.example.demo.controller

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Failures of the database, which give status 500, and work without the table of keys. */
class IdempotencyKeyRollbackTest : IdempotencyKeyHttpTest() {

    @ParameterizedTest(name = "{1} on {0}")
    @CsvSource("deposit, insert", "request_key, update")
    fun `should keep neither deposit nor key when saving fails`(table: String, event: String) {
        setBalance("5000.00")
        val before = snapshot()

        whileFailing(table, event) {
            assertFailure(postDeposit(depositJson(), K1), 500, UNEXPECTED)
        }

        snapshot() shouldBe before
        ok(postDeposit(depositJson(), K1))
        assertBalance("4000.00")
        count("deposit") shouldBe 1
        count("request_key") shouldBe 1
    }

    @ParameterizedTest(name = "{1} on {0}")
    @CsvSource("bond_period, insert", "request_key, update")
    fun `should keep neither bond nor key when saving fails`(table: String, event: String) {
        setBalance("5000.00")
        val before = snapshot()

        whileFailing(table, event) {
            assertFailure(postBond(bondJson(), K1), 500, UNEXPECTED)
        }

        snapshot() shouldBe before
        ok(postBond(bondJson(), K1))
        assertBalance("4001.00")
        count("bond") shouldBe 1
        count("request_key") shouldBe 1
    }

    @ParameterizedTest(name = "{1} on {0}")
    @CsvSource("bond_redemption, insert", "request_key, update")
    fun `should keep neither redemption nor key when saving fails`(table: String, event: String) {
        buyRedeemableBond()
        val before = snapshot()

        whileFailing(table, event) {
            assertFailure(postRedemption(1, redemptionJson("4", "100.00"), K2), 500, UNEXPECTED)
        }

        snapshot() shouldBe before
        ok(postRedemption(1, redemptionJson("4", "100.00"), K2))
        assertBalance("4401.00")
        count("bond_redemption") shouldBe 1
        count("request_key") shouldBe 2
    }

    @Test
    fun `should roll back when id of saved object cannot be stored`() {
        setBalance("5000.00")
        val before = snapshot()

        // The update changes no row, without any error of the database.
        whileFailing("request_key", "update", "return null;") {
            postDeposit(depositJson(), K1).statusCode() shouldBe 500
        }

        snapshot() shouldBe before
    }

    @Test
    fun `should work without key when table of keys does not exist`() {
        setBalance("5000.00")

        withoutTableOfKeys {
            ok(postDeposit(depositJson()))
            on("2026-12-01") { ok(postBond(bondJson())) }
            setTime(TODAY)
            ok(postRedemption(1, redemptionJson("4", "100.00")))
        }

        assertBalance("3401.00")
        count("deposit") shouldBe 1
        count("bond") shouldBe 1
        count("bond_redemption") shouldBe 1
        count("request_key") shouldBe 0
    }

    @Test
    fun `should save nothing with key when table of keys does not exist`() {
        setBalance("5000.00")
        on("2026-12-01") { ok(postBond(bondJson())) }
        setTime(TODAY)
        val before = storedData()

        withoutTableOfKeys {
            assertFailure(postDeposit(depositJson(), K1), 500, UNEXPECTED)
            assertFailure(postBond(bondJson(), K2), 500, UNEXPECTED)
            assertFailure(postRedemption(1, redemptionJson("4", "100.00"), K3), 500, UNEXPECTED)
        }

        storedData() shouldBe before
        count("deposit") shouldBe 0
    }

    private fun whileFailing(
        table: String, event: String, body: String = "raise exception ''forced failure'';", block: () -> Unit
    ) {
        jdbcTemplate.execute(
            "create function fail_for_test() returns trigger language plpgsql as 'begin $body end'"
        )
        try {
            jdbcTemplate.execute(
                "create trigger fail_for_test before $event on $table for each row execute function fail_for_test()"
            )
            block()
        } finally {
            jdbcTemplate.execute("drop function fail_for_test() cascade")
        }
    }

    private fun withoutTableOfKeys(block: () -> Unit) {
        jdbcTemplate.execute("alter table request_key rename to request_key_hidden")
        try {
            block()
        } finally {
            jdbcTemplate.execute("alter table request_key_hidden rename to request_key")
        }
    }

    companion object {
        private const val UNEXPECTED = "Unexpected error"
    }
}
