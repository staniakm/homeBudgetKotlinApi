package com.example.demo.controller

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxy
import ch.qos.logback.core.read.ListAppender
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.slf4j.LoggerFactory
import org.springframework.core.MethodParameter
import org.springframework.http.HttpStatus
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.web.bind.MethodArgumentNotValidException

@Tag("unit")
class ErrorHandlerTest {

    private val logger = LoggerFactory.getLogger(ErrorHandler::class.java) as Logger
    private val appender = ListAppender<ILoggingEvent>()
    private val handler = ErrorHandler()

    private val request = MockHttpServletRequest("POST", "/api/deposits/7/close").apply {
        queryString = "token=query-secret"
        addParameter("token", "query-secret")
        addHeader("Authorization", "header-secret")
        setContent("body-secret".toByteArray())
    }

    @BeforeEach
    fun attachAppender() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun detachAppender() {
        logger.detachAppender(appender)
        appender.stop()
    }

    @Test
    fun `should log unexpected error once with method, uri and exception`() {
        val exception = IllegalStateException("Connection lost")

        handler.handleGeneric(exception, request)

        val event = errors().single()
        event.formattedMessage shouldContain "POST"
        event.formattedMessage shouldContain "/api/deposits/7/close"
        ((event.throwableProxy as ThrowableProxy).throwable === exception) shouldBe true
    }

    @Test
    fun `should not log query string, headers or body`() {
        handler.handleGeneric(IllegalStateException("Connection lost"), request)

        errors().size shouldBe 1
        appender.list.forEach {
            it.formattedMessage shouldNotContain "token"
            it.formattedMessage shouldNotContain "secret"
        }
    }

    @Test
    fun `should return generic response without exception details`() {
        val response = handler.handleGeneric(IllegalStateException("Connection lost"), request)

        response.statusCode shouldBe HttpStatus.INTERNAL_SERVER_ERROR
        val body = response.body!!
        body shouldBe ApiErrorResponse(
            code = "INTERNAL_SERVER_ERROR",
            message = "Unexpected error",
            details = null,
            timestamp = body.timestamp,
            path = "/api/deposits/7/close"
        )
    }

    @Test
    fun `should not log illegal argument as error`() {
        handler.handleIllegalArgument(IllegalArgumentException("Deposit does not exist"), request)
            .statusCode shouldBe HttpStatus.BAD_REQUEST

        errors() shouldBe emptyList()
    }

    @Test
    fun `should not log validation failure as error`() {
        val parameter = MethodParameter(String::class.java.getMethod("concat", String::class.java), 0)
        val exception = MethodArgumentNotValidException(parameter, BeanPropertyBindingResult(Any(), "request"))

        handler.handleValidation(exception, request).statusCode shouldBe HttpStatus.BAD_REQUEST

        errors() shouldBe emptyList()
    }

    @Test
    fun `should not log malformed body as error`() {
        handler.handleInvalidBody(mock(HttpMessageNotReadableException::class.java), request)
            .statusCode shouldBe HttpStatus.BAD_REQUEST

        errors() shouldBe emptyList()
    }

    private fun errors(): List<ILoggingEvent> = appender.list.filter { it.level == Level.ERROR }
}
