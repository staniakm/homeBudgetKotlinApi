package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Deposit
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class DepositSettlementServiceTest {

    private var due = emptyList<Deposit>()
    private var renewals = emptyMap<Long, Deposit>()
    private var failures = emptyMap<Long, RuntimeException>()
    private val settled = mutableListOf<Long>()

    private val depositService = mock(DepositService::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findDue" -> due
            "settle" -> {
                val id = call.getArgument<Long>(0)
                settled.add(id)
                failures[id]?.let { throw it }
                renewals[id]
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val clock = FakeClockProvider("2026-08-01T00:00:00Z")
    private val service = DepositSettlementService(depositService, clock)

    @Test
    fun `should settle nothing when no deposit is due`() {
        service.settleDue()

        settled shouldBe emptyList<Long>()
    }

    @Test
    fun `should settle every due deposit once when none is renewed`() {
        due = listOf(deposit(1, "2026-04-15"), deposit(2, "2026-07-31"), deposit(3, "2026-08-01"))

        service.settleDue()

        settled shouldBe listOf(1L, 2L, 3L)
    }

    // Terms end on 2026-04-15, 2026-07-15, 2026-10-15 and 2027-01-15. Example C is the run on 2026-08-01.
    @ParameterizedTest(name = "on {0} settles {1}")
    @CsvSource(
        "2026-08-01,1 10",
        "2026-04-15,1",
        "2026-07-14,1",
        "2026-07-15,1 10",
        "2026-07-16,1 10",
        "2026-10-14,1 10",
        "2026-10-15,1 10 11"
    )
    fun `should settle renewals until one is not due yet`(today: String, expected: String) {
        clock.setTime("${today}T00:00:00Z")
        due = listOf(deposit(1, "2026-04-15"))
        renewals = mapOf(
            1L to deposit(10, "2026-07-15"),
            10L to deposit(11, "2026-10-15"),
            11L to deposit(12, "2027-01-15")
        )

        service.settleDue()

        settled shouldBe expected.split(" ").map { it.toLong() }
    }

    @Test
    fun `should stop when due renewal is settled without another renewal`() {
        due = listOf(deposit(1, "2026-04-15"))
        renewals = mapOf(1L to deposit(10, "2026-07-15"))

        service.settleDue()

        settled shouldBe listOf(1L, 10L)
    }

    @Test
    fun `should follow renewals of every due deposit`() {
        due = listOf(deposit(1, "2026-04-15"), deposit(2, "2026-05-15"))
        renewals = mapOf(1L to deposit(10, "2026-07-15"), 2L to deposit(20, "2026-06-15"))

        service.settleDue()

        settled.sorted() shouldBe listOf(1L, 2L, 10L, 20L)
    }

    // Example F, with the failing deposit in each position; a failed one is not tried again in the same run.
    @ParameterizedTest(name = "deposit {0} fails")
    @CsvSource("1", "2", "3")
    fun `should settle other deposits when one fails`(failing: Long) {
        due = listOf(deposit(1, "2026-04-15"), deposit(2, "2026-05-15"), deposit(3, "2026-06-15"))
        failures = mapOf(failing to IllegalArgumentException("Account does not exist"))

        service.settleDue()

        settled shouldBe listOf(1L, 2L, 3L)
    }

    @Test
    fun `should settle other deposits after unexpected errors`() {
        due = listOf(deposit(1, "2026-04-15"), deposit(2, "2026-05-15"), deposit(3, "2026-06-15"))
        failures = mapOf(1L to IllegalStateException("Database error"), 2L to RuntimeException("Unknown"))

        service.settleDue()

        settled shouldBe listOf(1L, 2L, 3L)
    }

    @Test
    fun `should settle other deposits when renewal fails`() {
        due = listOf(deposit(1, "2026-01-15"), deposit(2, "2026-05-15"))
        renewals = mapOf(1L to deposit(10, "2026-04-15"), 10L to deposit(11, "2026-07-15"))
        failures = mapOf(10L to IllegalArgumentException("Account does not exist"))

        service.settleDue()

        settled shouldBe listOf(1L, 10L, 2L)
    }

    private fun deposit(id: Long, endDate: String) = Deposit(
        id = id,
        name = "Lokata $id",
        accountId = 3,
        amount = BigDecimal("10000.00"),
        annualRate = BigDecimal("5.0000"),
        startDate = LocalDate.parse(endDate).minusMonths(3),
        endDate = LocalDate.parse(endDate),
        autoRenew = true,
        earlyCloseInterestPercent = BigDecimal("0.00")
    )
}
