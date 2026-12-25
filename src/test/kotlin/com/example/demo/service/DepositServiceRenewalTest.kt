package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Deposit
import com.example.demo.entity.UpdateDepositRequest
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.DepositRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.stubbing.Answer
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class DepositServiceRenewalTest {

    private val depositId = 7L

    private var deposit = deposit(autoRenew = false)
    private var active = true
    private val updates = mutableListOf<Pair<Long, Boolean>>()

    private val depositRepository = mock(DepositRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findById" -> deposit.takeIf { call.getArgument<Long>(0) == depositId }
            "updateAutoRenew" -> {
                val id = call.getArgument<Long>(0)
                val autoRenew = call.getArgument<Boolean>(1)
                updates += id to autoRenew
                val changed = active && id == depositId
                if (changed) deposit = deposit.copy(autoRenew = autoRenew)
                changed
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val accountRepository = mock(AccountRepository::class.java)
    private val service =
        DepositService(depositRepository, accountRepository, FakeClockProvider("2026-07-01T00:00:00Z"))

    @ParameterizedTest(name = "from {0} to {1}")
    @CsvSource("false,true", "true,false", "true,true", "false,false")
    fun `should switch renewal and change nothing else`(before: Boolean, after: Boolean) {
        deposit = deposit(autoRenew = before)

        service.updateAutoRenew(depositId, UpdateDepositRequest(autoRenew = after)) shouldBe deposit(autoRenew = after)

        updates shouldBe listOf(depositId to after)
        verifyNoInteractions(accountRepository)
    }

    @Test
    fun `should reject update without renewal value and write nothing`() {
        shouldThrow<IllegalArgumentException> { service.updateAutoRenew(depositId, UpdateDepositRequest()) }

        updates shouldBe emptyList()
    }

    @Test
    fun `should reject update of closed deposit`() {
        active = false

        shouldThrow<IllegalArgumentException> {
            service.updateAutoRenew(depositId, UpdateDepositRequest(autoRenew = true))
        }
    }

    @Test
    fun `should reject update of unknown deposit`() {
        shouldThrow<IllegalArgumentException> { service.updateAutoRenew(99, UpdateDepositRequest(autoRenew = true)) }
    }

    private fun deposit(autoRenew: Boolean) = Deposit(
        id = depositId,
        name = "Lokata",
        accountId = 3,
        amount = BigDecimal("10000.00"),
        annualRate = BigDecimal("5.0000"),
        startDate = LocalDate.of(2026, 1, 1),
        endDate = LocalDate.of(2027, 1, 1),
        autoRenew = autoRenew,
        earlyCloseInterestPercent = BigDecimal("50.00")
    )
}
