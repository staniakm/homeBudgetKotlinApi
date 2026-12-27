package com.example.demo.repository

import com.example.demo.IntegrationTest
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

class RequestKeyScriptTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Test
    fun `should give access to request keys only to roles that can update accounts`() {
        // Everything, including the roles and the dropped table, is rolled back at the end.
        DriverManager.getConnection(
            postgreSQLContainer.jdbcUrl, postgreSQLContainer.username, postgreSQLContainer.password
        ).use { connection ->
            connection.autoCommit = false
            try {
                connection.run("""create role "key-test Writer"""")
                connection.run("""create role "key-test Reader"""")
                connection.run("""grant update on public.account to "key-test Writer"""")
                connection.run("""grant select on public.account to "key-test Reader"""")
                connection.run("drop table public.request_key")

                connection.run(ClassPathResource("db/request-keys.sql").getContentAsString(Charsets.UTF_8))

                listOf("SELECT", "INSERT", "UPDATE", "DELETE").forEach { privilege ->
                    withClue(privilege) {
                        connection.canUse("key-test Writer", privilege) shouldBe true
                        connection.canUse("key-test Reader", privilege) shouldBe false
                    }
                }
            } finally {
                connection.rollback()
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["DEPOSIT", "BOND", "BOND_REDEMPTION"])
    fun `should accept key of every operation without object and set creation time`(operation: String) {
        insert(operation = operation)

        jdbcTemplate.queryForObject(
            "select count(*) from request_key where id = 1 and object_id is null and created_at is not null",
            Int::class.javaObjectType
        ) shouldBe 1
    }

    @Test
    fun `should keep object id without a foreign key`() {
        insert()

        jdbcTemplate.update("update request_key set object_id = 999999999999") shouldBe 1
    }

    @ParameterizedTest
    @ValueSource(strings = ["OTHER", "deposit", ""])
    fun `should reject unknown operation`(operation: String) {
        errorOf { insert(operation = operation) } shouldBe CHECK_VIOLATION
    }

    @Test
    fun `should reject key without required value`() {
        errorOf { insert(key = null) } shouldBe NOT_NULL_VIOLATION
        errorOf { insert(operation = null) } shouldBe NOT_NULL_VIOLATION
        errorOf { insert(hash = null) } shouldBe NOT_NULL_VIOLATION
    }

    @Test
    fun `should allow each key only once, also for another operation`() {
        insert()

        errorOf { insert(operation = "BOND") } shouldBe UNIQUE_VIOLATION
        insert(key = "ABCDEFGHIJKLMNOP")
        insert(key = "abcdefghijklmnop")
    }

    @Test
    fun `should limit length of key and content hash`() {
        insert(key = "k".repeat(100), hash = "a".repeat(64))

        errorOf { insert(key = "k".repeat(101)) } shouldBe STRING_TOO_LONG
        errorOf { insert(hash = "a".repeat(65)) } shouldBe STRING_TOO_LONG
    }

    private fun insert(key: String? = "key-0000-00000001", operation: String? = "DEPOSIT", hash: String? = "a") {
        jdbcTemplate.update(
            "insert into request_key (key, operation, content_hash) values (?, ?, ?)", key, operation, hash
        )
    }

    private fun errorOf(block: () -> Unit): String? =
        (shouldThrow<DataAccessException> { block() }.rootCause as SQLException).sqlState

    private fun Connection.run(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.canUse(role: String, privilege: String): Boolean =
        prepareStatement("select has_table_privilege(?::name, 'public.request_key', ?)").use { statement ->
            statement.setString(1, role)
            statement.setString(2, privilege)
            statement.executeQuery().use { result ->
                result.next()
                result.getBoolean(1)
            }
        }

    companion object {
        private const val STRING_TOO_LONG = "22001"
        private const val NOT_NULL_VIOLATION = "23502"
        private const val UNIQUE_VIOLATION = "23505"
        private const val CHECK_VIOLATION = "23514"
    }
}
