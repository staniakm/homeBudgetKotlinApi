package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.repository.BondRepository
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import java.time.LocalDate

@Tag("unit")
class BondSettlementServiceTest {

    private var dueIds = emptyList<Long>()
    private var failures = emptyMap<Long, RuntimeException>()
    private val settled = mutableListOf<Long>()

    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findDueIds" -> dueIds.takeIf { call.getArgument<LocalDate>(0) == LocalDate.of(2026, 12, 28) }.orEmpty()
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val bondPayoutService = mock(BondPayoutService::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "settle" -> {
                val id = call.getArgument<Long>(0)
                settled.add(id)
                failures[id]?.let { throw it }
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
        null
    })

    private val service =
        BondSettlementService(bondRepository, bondPayoutService, FakeClockProvider("2026-12-28T00:00:00Z"))

    @Test
    fun `should settle nothing when no bond is due`() {
        service.settleDue()

        settled shouldBe emptyList()
    }

    @Test
    fun `should settle every bond due today even when others fail`() {
        dueIds = listOf(1, 2, 3, 4)
        failures = mapOf(
            1L to IllegalArgumentException("Account does not exist"), 3L to IllegalStateException("Database error")
        )

        service.settleDue()

        settled shouldBe listOf(1L, 2L, 3L, 4L)
    }
}
