package com.example.demo.repository

import com.example.demo.IntegrationTest
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.LocalDate

class BondScriptTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Test
    fun `should give access to bonds only to roles that can update accounts`() {
        // Everything, including the roles and the dropped tables, is rolled back at the end.
        inRolledBackTransaction { connection ->
            connection.run("""create role "bond-test Writer"""")
            connection.run("""create role "bond-test Reader"""")
            connection.run("""grant update on public.account to "bond-test Writer"""")
            connection.run("""grant select on public.account to "bond-test Reader"""")
            connection.run("drop table public.bond_redemption, public.bond_period, public.bond cascade")

            connection.run(ClassPathResource("db/bonds.sql").getContentAsString(Charsets.UTF_8))

            listOf("public.bond", "public.bond_period", "public.bond_redemption").forEach { table ->
                listOf("SELECT", "INSERT", "UPDATE", "DELETE").forEach { privilege ->
                    withClue("$privilege on $table") {
                        connection.canUse("bond-test Writer", table, privilege) shouldBe true
                        connection.canUse("bond-test Reader", table, privilege) shouldBe false
                    }
                }
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validBonds")
    fun `should accept valid bond`(description: String, overrides: Map<String, Any?>) {
        createAccount()

        insert("bond", BOND + overrides)

        countRows("bond") shouldBe 1
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidBonds")
    fun `should reject bond that breaks a check`(description: String, overrides: Map<String, Any?>) {
        createAccount()

        errorOf { insert("bond", BOND + overrides) } shouldBe CHECK_VIOLATION

        countRows("bond") shouldBe 0
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "account_id", "type", "series", "quantity", "purchase_price", "purchase_date", "maturity_date", "recorded_date",
            "deducted_from_account"
        ]
    )
    fun `should reject bond without required value`(column: String) {
        createAccount()

        errorOf { insert("bond", BOND + (column to null)) } shouldBe NOT_NULL_VIOLATION
    }

    @Test
    fun `should have no default for deduction from account`() {
        createAccount()

        errorOf { insert("bond", BOND - "deducted_from_account") } shouldBe NOT_NULL_VIOLATION
    }

    @Test
    fun `should reject bond of unknown account`() {
        createAccount()

        errorOf { insert("bond", BOND + ("account_id" to 99)) } shouldBe FOREIGN_KEY_VIOLATION
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validPeriods")
    fun `should accept valid period`(description: String, overrides: Map<String, Any?>) {
        createAccount()
        insert("bond", BOND)

        insert("bond_period", PERIOD + overrides)

        countRows("bond_period") shouldBe 1
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidPeriods")
    fun `should reject period that breaks a check`(description: String, overrides: Map<String, Any?>) {
        createAccount()
        insert("bond", BOND)

        errorOf { insert("bond_period", PERIOD + overrides) } shouldBe CHECK_VIOLATION

        countRows("bond_period") shouldBe 0
    }

    @ParameterizedTest
    @ValueSource(strings = ["bond_id", "number", "start_date", "end_date"])
    fun `should reject period without required value`(column: String) {
        createAccount()
        insert("bond", BOND)

        errorOf { insert("bond_period", PERIOD + (column to null)) } shouldBe NOT_NULL_VIOLATION
    }

    @Test
    fun `should reject period of unknown bond`() {
        createAccount()
        insert("bond", BOND)

        errorOf { insert("bond_period", PERIOD + ("bond_id" to 99)) } shouldBe FOREIGN_KEY_VIOLATION
    }

    @Test
    fun `should allow period number only once for each bond`() {
        createAccount()
        repeat(2) { insert("bond", BOND) }
        insert("bond_period", PERIOD)

        errorOf { insert("bond_period", PERIOD) } shouldBe UNIQUE_VIOLATION
        insert("bond_period", PERIOD + ("number" to 2))
        insert("bond_period", PERIOD + ("bond_id" to 2))

        countRows("bond_period") shouldBe 3
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validRedemptions")
    fun `should accept valid redemption`(description: String, overrides: Map<String, Any?>) {
        createAccount()
        insert("bond", BOND)

        insert("bond_redemption", REDEMPTION + overrides)

        countRows("bond_redemption") shouldBe 1
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRedemptions")
    fun `should reject redemption that breaks a check`(description: String, overrides: Map<String, Any?>) {
        createAccount()
        insert("bond", BOND)

        errorOf { insert("bond_redemption", REDEMPTION + overrides) } shouldBe CHECK_VIOLATION

        countRows("bond_redemption") shouldBe 0
    }

    @ParameterizedTest
    @ValueSource(strings = ["bond_id", "redemption_date", "quantity", "payout"])
    fun `should reject redemption without required value`(column: String) {
        createAccount()
        insert("bond", BOND)

        errorOf { insert("bond_redemption", REDEMPTION + (column to null)) } shouldBe NOT_NULL_VIOLATION
    }

    @Test
    fun `should reject redemption of unknown bond`() {
        createAccount()
        insert("bond", BOND)

        errorOf { insert("bond_redemption", REDEMPTION + ("bond_id" to 99)) } shouldBe FOREIGN_KEY_VIOLATION
    }

    @Test
    fun `should allow only one redemption at maturity for each bond`() {
        createAccount()
        repeat(2) { insert("bond", BOND) }
        val atMaturity = REDEMPTION + matured(10, BigDecimal("1.90"))
        insert("bond_redemption", atMaturity)
        insert("bond_redemption", REDEMPTION)
        insert("bond_redemption", atMaturity + ("bond_id" to 2))

        errorOf { insert("bond_redemption", atMaturity) } shouldBe UNIQUE_VIOLATION
    }

    @Test
    fun `should accept only existing income and keep it from being deleted`() {
        createAccount()
        insert("bond", BOND)
        val period = PERIOD + settled(10, BigDecimal("1.90"))
        val redemption = REDEMPTION + matured(10, BigDecimal("1.90"))

        errorOf { insert("bond_period", period + ("income_id" to 99)) } shouldBe FOREIGN_KEY_VIOLATION
        errorOf { insert("bond_redemption", redemption + ("income_id" to 99)) } shouldBe FOREIGN_KEY_VIOLATION

        testDataBuilder.incomeWithId(2, 1, BigDecimal("8.10"), LocalDate.of(2027, 12, 10))
        insert("bond_period", period + ("income_id" to 1))
        insert("bond_redemption", redemption + ("income_id" to 2))
        listOf(1, 2).forEach { id ->
            errorOf { jdbcTemplate.update("delete from income where id = $id") } shouldBe FOREIGN_KEY_VIOLATION
        }
    }

    @Test
    fun `should allow several redemptions of one bond on one day`() {
        createAccount()
        insert("bond", BOND)

        repeat(2) { insert("bond_redemption", REDEMPTION) }

        countRows("bond_redemption") shouldBe 2
    }

    @Test
    fun `should keep amounts of redemption only in its own table`() {
        jdbcTemplate.queryForList(
            """select column_name::text from information_schema.columns where table_schema = 'public'
                and table_name = 'bond' and column_name in ('payout', 'gross_interest', 'tax')""",
            String::class.java
        ).size shouldBe 0
    }

    private fun createAccount() {
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("1000.00"))
        testDataBuilder.incomeWithId(1, 1, BigDecimal("8.10"), LocalDate.of(2027, 1, 10))
    }

    private fun insert(table: String, row: Map<String, Any?>) {
        val values = row.values.joinToString { value ->
            when (value) {
                null -> "null"
                is String -> "'$value'"
                else -> value.toString()
            }
        }
        jdbcTemplate.update("insert into $table (${row.keys.joinToString()}) values ($values)")
    }

    private fun errorOf(block: () -> Unit): String? =
        (shouldThrow<DataAccessException> { block() }.rootCause as SQLException).sqlState

    private fun countRows(table: String): Int =
        jdbcTemplate.queryForObject("select count(*) from $table", Int::class.javaObjectType)!!

    private fun inRolledBackTransaction(block: (Connection) -> Unit) {
        DriverManager.getConnection(
            postgreSQLContainer.jdbcUrl,
            postgreSQLContainer.username,
            postgreSQLContainer.password
        ).use { connection ->
            connection.autoCommit = false
            try {
                block(connection)
            } finally {
                connection.rollback()
            }
        }
    }

    private fun Connection.run(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.canUse(role: String, table: String, privilege: String): Boolean =
        prepareStatement("select has_table_privilege(?::name, ?, ?)").use { statement ->
            statement.setString(1, role)
            statement.setString(2, table)
            statement.setString(3, privilege)
            statement.executeQuery().use { result ->
                result.next()
                result.getBoolean(1)
            }
        }

    companion object {
        private const val NOT_NULL_VIOLATION = "23502"
        private const val FOREIGN_KEY_VIOLATION = "23503"
        private const val UNIQUE_VIOLATION = "23505"
        private const val CHECK_VIOLATION = "23514"

        private val VARIABLE_RATE_TYPES = listOf("ROR", "DOR", "COI", "EDO", "ROS", "ROD")

        // A valid TOS bond, not closed. Its first id is 1.
        private val BOND = mapOf<String, Any?>(
            "account_id" to 1,
            "type" to "TOS",
            "series" to "TOS1229",
            "quantity" to 3,
            "purchase_price" to BigDecimal("100.00"),
            "purchase_date" to "2026-12-10",
            "maturity_date" to "2029-12-10",
            "margin" to null,
            "early_redemption_fee" to BigDecimal("1.00"),
            "recorded_date" to "2026-12-26",
            "deducted_from_account" to true,
            "closed_date" to null
        )

        // A valid early redemption of 2 units.
        private val REDEMPTION = mapOf<String, Any?>(
            "bond_id" to 1,
            "redemption_date" to "2027-01-10",
            "quantity" to 2,
            "price" to BigDecimal("101.00"),
            "payout" to BigDecimal("202.00"),
            "gross_interest" to null,
            "tax" to null
        )

        // A valid period, not settled.
        private val PERIOD = mapOf<String, Any?>(
            "bond_id" to 1,
            "number" to 1,
            "start_date" to "2026-12-10",
            "end_date" to "2027-12-10",
            "annual_rate" to BigDecimal("4.40"),
            "settled_date" to null,
            "gross_interest" to null,
            "tax" to null
        )

        private fun case(description: String, vararg overrides: Pair<String, Any?>): Arguments =
            Arguments.of(description, mapOf(*overrides))

        // Redemption at maturity has the interest and the tax instead of the price.
        private fun matured(grossInterest: Any?, tax: Any?): Array<Pair<String, Any?>> = arrayOf(
            "price" to null, "gross_interest" to grossInterest, "tax" to tax
        )

        private fun settled(grossInterest: Any?, tax: Any?): Array<Pair<String, Any?>> = arrayOf(
            "settled_date" to "2027-12-10", "gross_interest" to grossInterest, "tax" to tax
        )

        @JvmStatic
        fun validBonds(): List<Arguments> = VARIABLE_RATE_TYPES.map { type ->
            case("$type with margin and fee", "type" to type, "margin" to BigDecimal("1.50"))
        } + listOf(
            case("TOS with fee and without margin"),
            case("OTS without margin and fee", "type" to "OTS", "early_redemption_fee" to null),
            case("quantity 1", "quantity" to 1),
            case("price 0.01", "purchase_price" to BigDecimal("0.01")),
            case("price 99.90", "purchase_price" to BigDecimal("99.90")),
            case("deducted from account", "deducted_from_account" to true),
            case("not deducted from account", "deducted_from_account" to false),
            case("maturity one day after purchase", "maturity_date" to "2026-12-11"),
            case("recorded on purchase date", "recorded_date" to "2026-12-10"),
            case("margin 0", "type" to "COI", "margin" to 0),
            case("margin 100", "type" to "COI", "margin" to 100),
            case("fee 0", "early_redemption_fee" to 0),
            case("fee 100", "early_redemption_fee" to 100),
            case("closed", "closed_date" to "2027-01-10")
        )

        @JvmStatic
        fun invalidBonds(): List<Arguments> = VARIABLE_RATE_TYPES.flatMap { type ->
            listOf(
                case("$type without margin", "type" to type, "margin" to null),
                case("$type without fee", "type" to type, "margin" to 1, "early_redemption_fee" to null)
            )
        } + listOf(
            case("unknown type", "type" to "XYZ"),
            case("type in lower case", "type" to "tos"),
            case("TOS with margin", "margin" to 1),
            case("TOS with margin 0", "margin" to 0),
            case("TOS without fee", "early_redemption_fee" to null),
            case("OTS with margin", "type" to "OTS", "margin" to 1, "early_redemption_fee" to null),
            case("OTS with fee", "type" to "OTS", "early_redemption_fee" to 1),
            case("OTS with fee 0", "type" to "OTS", "early_redemption_fee" to 0),
            case("quantity 0", "quantity" to 0),
            case("negative quantity", "quantity" to -1),
            case("price 0", "purchase_price" to 0),
            case("negative price", "purchase_price" to BigDecimal("-0.01")),
            case("price above 100", "purchase_price" to BigDecimal("100.01")),
            case("maturity on purchase date", "maturity_date" to "2026-12-10"),
            case("maturity before purchase", "maturity_date" to "2026-12-09"),
            case("negative margin", "type" to "COI", "margin" to BigDecimal("-0.0001")),
            case("margin above 100", "type" to "COI", "margin" to BigDecimal("100.0001")),
            case("negative fee", "early_redemption_fee" to BigDecimal("-0.01")),
            case("fee above 100", "early_redemption_fee" to BigDecimal("100.01")),
            case("recorded before purchase", "recorded_date" to "2026-12-09")
        )

        @JvmStatic
        fun validRedemptions(): List<Arguments> = listOf(
            case("early, with price"),
            case("quantity 1", "quantity" to 1),
            case("price 0.01", "price" to BigDecimal("0.01")),
            case("payout 0", "payout" to 0),
            case("at maturity, with interest and tax", *matured(10, BigDecimal("1.90"))),
            case("at maturity, with interest 0 and tax 0", *matured(0, 0)),
            case("at maturity, with tax equal to interest", *matured(1, 1)),
            case("at maturity, with income", *matured(10, BigDecimal("1.90")), "income_id" to 1)
        )

        @JvmStatic
        fun invalidRedemptions(): List<Arguments> = listOf(
            case("quantity 0", "quantity" to 0),
            case("negative quantity", "quantity" to -1),
            case("price 0", "price" to 0),
            case("negative price", "price" to BigDecimal("-0.01")),
            case("negative payout", "payout" to BigDecimal("-0.01")),
            case("negative interest", *matured(BigDecimal("-0.01"), 1)),
            case("negative tax", *matured(10, BigDecimal("-0.01"))),
            case("interest without tax", *matured(10, null)),
            case("tax without interest", "tax" to 1),
            case("price together with interest and tax", "gross_interest" to 10, "tax" to 1),
            case("neither price nor interest", "price" to null),
            case("tax above interest", *matured(1, BigDecimal("1.01"))),
            case("early, with income", "income_id" to 1)
        )

        @JvmStatic
        fun validPeriods(): List<Arguments> = listOf(
            case("not settled, with rate"),
            case("not settled, without rate", "annual_rate" to null),
            case("rate 0", "annual_rate" to 0),
            case("rate 100", "annual_rate" to 100),
            case("one day long", "end_date" to "2026-12-11"),
            case("settled", *settled(10, BigDecimal("1.90"))),
            case("settled with interest 0 and tax 0", *settled(0, 0)),
            case("settled with tax equal to interest", *settled(1, 1)),
            case("settled, with income", *settled(10, BigDecimal("1.90")), "income_id" to 1),
            case("rate from NBP", "rate_source" to "NBP"),
            case("rate from GUS", "rate_source" to "GUS")
        )

        @JvmStatic
        fun invalidPeriods(): List<Arguments> = listOf(
            case("number 0", "number" to 0),
            case("negative number", "number" to -1),
            case("end on start date", "end_date" to "2026-12-10"),
            case("end before start", "end_date" to "2026-12-09"),
            case("negative rate", "annual_rate" to BigDecimal("-0.0001")),
            case("rate above 100", "annual_rate" to BigDecimal("100.0001")),
            case("only settled date", *settled(null, null)),
            case("only interest", "gross_interest" to 10),
            case("only tax", "tax" to 1),
            case("settled without tax", *settled(10, null)),
            case("settled without interest", *settled(null, 1)),
            case("interest and tax without settled date", "gross_interest" to 10, "tax" to 1),
            case("settled without rate", "annual_rate" to null, *settled(10, 1)),
            case("negative tax", *settled(10, BigDecimal("-0.01"))),
            case("negative interest and tax", *settled(-1, -1)),
            case("tax above interest", *settled(1, BigDecimal("1.01"))),
            case("not settled, with income", "income_id" to 1),
            case("unknown source of rate", "rate_source" to "XYZ"),
            case("source of rate in lower case", "rate_source" to "nbp"),
            case("manual rate stored as a source", "rate_source" to "MAN"),
            case("source without rate", "annual_rate" to null, "rate_source" to "GUS")
        )
    }
}
