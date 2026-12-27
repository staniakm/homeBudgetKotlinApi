package com.example.demo.service

import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@Component
@Profile("!test")
class HttpPublicDataClient : PublicDataClient {

    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    override fun get(uri: URI): ByteArray {
        val request = HttpRequest.newBuilder(uri).GET().build()
        val body = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_BODY_BYTES)
        val pending = client.sendAsync(request, body)
        val response = try {
            // The timeout of a request would not cover reading the body.
            pending.get(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            pending.cancel(true)
            throw PublicDataException("No response in time from $uri")
        } catch (e: ExecutionException) {
            throw PublicDataException("Cannot read $uri: ${e.cause}")
        } catch (e: InterruptedException) {
            pending.cancel(true)
            Thread.currentThread().interrupt()
            throw PublicDataException("Reading of $uri was interrupted")
        }
        if (response.statusCode() == 404) throw PublicDataNotFoundException("Status 404 from $uri")
        if (response.statusCode() != 200) throw PublicDataException("Status ${response.statusCode()} from $uri")
        return response.body()
    }

    private companion object {
        const val RESPONSE_TIMEOUT_SECONDS = 10L
        const val MAX_BODY_BYTES = 1024L * 1024
    }
}
