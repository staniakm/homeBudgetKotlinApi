package com.example.demo.service

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.Executors

/** Only a server on localhost is called. */
@Tag("unit")
class HttpPublicDataClientTest {

    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val client = HttpPublicDataClient()

    @BeforeEach
    fun start() {
        server.executor = executor
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun uri(path: String) = URI("http", null, server.address.hostString, server.address.port, path, null, null)

    private fun serve(path: String, status: Int, body: ByteArray, headers: (HttpExchange) -> Unit = {}) {
        server.createContext(path) { exchange ->
            headers(exchange)
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            // The client may close the connection before reading a body which is too large.
            runCatching { exchange.responseBody.use { it.write(body) } }
            exchange.close()
        }
    }

    @Test
    fun `should return the body unchanged`() {
        val body = xmlBytes("<a>ą</a>")
        serve("/file", 200, body)

        client.get(uri("/file")).toList() shouldBe body.toList()
    }

    @ParameterizedTest
    @ValueSource(ints = [201, 204, 403, 429, 500, 503])
    fun `should fail for a status other than 200`(status: Int) {
        serve("/file", status, if (status == 204) ByteArray(0) else "[]".toByteArray())

        val failure = shouldThrow<PublicDataException> { client.get(uri("/file")) }

        // Only 404 means that just this address has no data.
        (failure is PublicDataNotFoundException) shouldBe false
    }

    @Test
    fun `should report missing data for status 404`() {
        serve("/file", 404, "[]".toByteArray())

        shouldThrow<PublicDataNotFoundException> { client.get(uri("/file")) }
    }

    @Test
    fun `should not follow a redirect`() {
        var followed = false
        serve("/target", 200, "data".toByteArray()) { followed = true }
        serve("/file", 302, ByteArray(0)) { it.responseHeaders.add("Location", uri("/target").toString()) }

        shouldThrow<PublicDataException> { client.get(uri("/file")) }

        followed shouldBe false
    }

    @Test
    fun `should accept a body below 1 MB and reject a larger one`() {
        serve("/small", 200, ByteArray(900_000))
        serve("/large", 200, ByteArray(1_100_000))

        client.get(uri("/small")).size shouldBe 900_000
        shouldThrow<PublicDataException> { client.get(uri("/large")) }
    }

    @Test
    fun `should not send cookies back`() {
        val cookies = mutableListOf<String?>()
        serve("/file", 200, "data".toByteArray()) {
            cookies.add(it.requestHeaders.getFirst("Cookie"))
            it.responseHeaders.add("Set-Cookie", "session=1")
        }

        client.get(uri("/file"))
        client.get(uri("/file"))

        cookies shouldBe listOf(null, null)
    }

    @Test
    fun `should fail when the server cannot be reached`() {
        val address = uri("/file")
        server.stop(0)

        shouldThrow<PublicDataException> { client.get(address) }
    }

    /** A length of 0 means a chunked answer, without Content-Length. */
    private fun serveZeros(path: String, size: Int, declaredLength: Long = size.toLong()) {
        server.createContext(path) { exchange ->
            exchange.sendResponseHeaders(200, declaredLength)
            runCatching { exchange.responseBody.use { it.write(ByteArray(size)) } }
            exchange.close()
        }
    }

    @Test
    fun `should accept exactly 1 MB and reject one byte more`() {
        serveZeros("/limit", 1_048_576)
        serveZeros("/over", 1_048_577)

        client.get(uri("/limit")).size shouldBe 1_048_576
        shouldThrow<PublicDataException> { client.get(uri("/over")) }
    }

    @Test
    fun `should reject too large body sent without its length`() {
        serveZeros("/chunked", 1_100_000, declaredLength = 0)

        shouldThrow<PublicDataException> { client.get(uri("/chunked")) }
    }

    @Test
    fun `should give up on body which arrives too slowly`() {
        server.createContext("/slow") { exchange ->
            exchange.sendResponseHeaders(200, 100)
            runCatching {
                repeat(40) {
                    exchange.responseBody.write(0)
                    exchange.responseBody.flush()
                    Thread.sleep(500)
                }
            }
            exchange.close()
        }
        val start = System.nanoTime()

        shouldThrow<PublicDataException> { client.get(uri("/slow")) }

        (System.nanoTime() - start) / 1_000_000 shouldBeLessThan 15_000L
    }
}
