package com.example.demo.repository

import com.example.demo.IntegrationTest
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import java.sql.Connection
import java.sql.DriverManager

class DepositScriptTest : IntegrationTest() {

    @Test
    fun `should give access to deposits only to roles that can update accounts`() {
        // Everything, including the roles and the dropped table, is rolled back at the end.
        inRolledBackTransaction { connection ->
            connection.run("""create role "deposit-test Writer"""")
            connection.run("""create role "deposit-test Reader"""")
            connection.run("""grant update on public.account to "deposit-test Writer"""")
            connection.run("""grant select on public.account to "deposit-test Reader"""")
            connection.run("drop table public.deposit cascade")

            connection.run(ClassPathResource("db/deposits.sql").getContentAsString(Charsets.UTF_8))

            listOf("SELECT", "INSERT", "UPDATE", "DELETE").forEach { privilege ->
                connection.canUseDeposits("deposit-test Writer", privilege) shouldBe true
                connection.canUseDeposits("deposit-test Reader", privilege) shouldBe false
            }
        }
    }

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

    private fun Connection.canUseDeposits(role: String, privilege: String): Boolean =
        prepareStatement("select has_table_privilege(?::name, 'public.deposit', ?)").use { statement ->
            statement.setString(1, role)
            statement.setString(2, privilege)
            statement.executeQuery().use { result ->
                result.next()
                result.getBoolean(1)
            }
        }
}
