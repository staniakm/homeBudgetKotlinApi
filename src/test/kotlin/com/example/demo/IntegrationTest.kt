package com.example.demo

import com.example.demo.config.FakePublicDataClient
import com.example.demo.config.TestConfig
import com.example.demo.fixtures.TestDataBuilder
import com.example.demo.fixtures.TestDataFixtures
import com.example.demo.fixtures.TestDatabaseCleanup
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import org.springframework.http.HttpEntity
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatusCode
import java.time.LocalDate
import java.util.logging.Logger

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = [TestConfig::class])
@AutoConfigureRestTestClient
@Testcontainers
@ActiveProfiles("test")
abstract class IntegrationTest : TestDataFixtures() {

    val testDataBuilder = TestDataBuilder(this)

    @Autowired
    private lateinit var client: JdbcTemplate

    @Autowired
    lateinit var restTemplate: RestTestClient

    @Autowired
    lateinit var clockProvider: FakeClockProvider

    @Autowired
    lateinit var publicData: FakePublicDataClient

    protected fun <T : Any> RestTestClient.getForEntity(url: String, responseType: Class<T>): TestHttpResponse<T> =
        executeRequest(url, HttpMethod.GET, null, responseType)

    protected fun <T : Any> RestTestClient.postForEntity(
        url: String,
        request: Any,
        responseType: Class<T>
    ): TestHttpResponse<T> = executeRequest(url, HttpMethod.POST, HttpEntity(request), responseType)

    protected fun RestTestClient.put(url: String, request: Any) {
        executeRequest(url, HttpMethod.PUT, HttpEntity(request), Void::class.java)
    }

    protected fun <T : Any> RestTestClient.exchange(
        url: String,
        method: HttpMethod,
        request: HttpEntity<*>?,
        responseType: Class<T>
    ): TestHttpResponse<T> = executeRequest(url, method, request, responseType)

    private fun <T : Any> RestTestClient.executeRequest(
        url: String,
        httpMethod: HttpMethod,
        request: HttpEntity<*>?,
        responseType: Class<T>
    ): TestHttpResponse<T> {
        val requestSpec = this.method(httpMethod).uri(url)
        request?.let { entity -> requestSpec.headers { it.addAll(entity.headers) } }
        val responseSpec = if (request?.body != null) {
            requestSpec.body(request.body!!).exchange()
        } else {
            requestSpec.exchange()
        }
        val result = responseSpec.returnResult(responseType)
        return TestHttpResponse(result.status, result.responseBody)
    }

    @AfterEach
    internal fun tearDown() {
        TestDatabaseCleanup.tables.forEach { tableName ->
            client.update("truncate $tableName CASCADE; alter sequence ${tableName}_id_seq restart with 1;")
        }
        clockProvider.resetTime()
        publicData.reset()
    }


    companion object {
        @JvmStatic
        val postgreSQLContainer = PostgreSQLContainer(DockerImageName.parse("postgres:15-alpine"))
            .withDatabaseName("test")
            .withUsername("user")
            .withPassword("password")
            .withInitScripts("schema.sql", "db/deposits.sql", "db/bonds.sql", "db/request-keys.sql")

        @BeforeAll
        @JvmStatic
        fun beforeAll() {
            postgreSQLContainer.start()
        }

        @DynamicPropertySource
        @JvmStatic
        fun registerDynamicProperties(registry: DynamicPropertyRegistry) {

            val jdbcUrl: String = postgreSQLContainer.getJdbcUrl()
            registry.add("spring.liquibase.url") { jdbcUrl }
            registry.add("spring.liquibase.user", postgreSQLContainer::getUsername)
            registry.add("spring.liquibase.password", postgreSQLContainer::getPassword)

            registry.add("spring.datasource.url") {
                java.lang.String.format(
                    "jdbc:postgresql://%s:%d/%s",
                    postgreSQLContainer.host,
                    postgreSQLContainer.firstMappedPort,
                    postgreSQLContainer.databaseName
                )
            }
            registry.add("spring.datasource.username", postgreSQLContainer::getUsername)
            registry.add("spring.datasource.password", postgreSQLContainer::getPassword)
            registry.add("spring.datasource.driver-class-name") { "org.postgresql.Driver" }

        }
    }

    override fun executeInsert(query: String) {
        Logger.getLogger("[TEST LOGGER]").info("Executing query: $query")
        client.update(query)
    }

    override fun currentDate(): LocalDate = clockProvider.getDate()

    override fun setTime(timestamp: String) {
        clockProvider.setTime(timestamp)
    }
}

data class TestHttpResponse<T>(val statusCode: HttpStatusCode, val body: T?)
