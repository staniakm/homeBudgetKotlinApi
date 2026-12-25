package com.example.demo.service

import com.example.demo.FakeClockProvider
import com.example.demo.entity.Deposit
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.DepositProfit
import com.example.demo.repository.AccountRepository
import com.example.demo.repository.DepositRepository
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.time.LocalDate

@Tag("unit")
class DepositServiceProfitTest {

    private val depositRepository = mock(DepositRepository::class.java)
    private val accountRepository = mock(AccountRepository::class.java)
    private val clock = FakeClockProvider("2026-07-01T00:00:00Z")
    private val service = DepositService(depositRepository, accountRepository, clock)

    private val deposit = Deposit(
        id = 7,
        name = "Lokata",
        accountId = 1,
        amount = BigDecimal("10000.00"),
        annualRate = BigDecimal("5"),
        startDate = LocalDate.of(2026, 1, 1),
        endDate = LocalDate.of(2027, 1, 1),
        autoRenew = true,
        earlyCloseInterestPercent = BigDecimal("0")
    )
    private val fullProfit =
        DepositProfit(BigDecimal("500.00"), BigDecimal("95.00"), BigDecimal("405.00"), BigDecimal("10405.00"))

    @Test
    fun `should calculate profit for the date from the clock without using repositories`() {
        // Contract example B: 181 of 365 days, no interest kept on early close.
        service.withProfit(deposit) shouldBe DepositDetails(
            id = 7,
            name = "Lokata",
            accountId = 1,
            amount = BigDecimal("10000.00"),
            annualRate = BigDecimal("5"),
            startDate = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2027, 1, 1),
            autoRenew = true,
            earlyCloseInterestPercent = BigDecimal("0"),
            atMaturity = fullProfit,
            accruedInterest = BigDecimal("247.95"),
            ifClosedToday = DepositProfit(
                BigDecimal("0.00"), BigDecimal("0.00"), BigDecimal("0.00"), BigDecimal("10000.00")
            ),
            lostNetInterest = BigDecimal("405.00")
        )
        verifyNoInteractions(depositRepository, accountRepository)
    }

    @Test
    fun `should recalculate profit when the clock moves to the end date`() {
        service.withProfit(deposit).accruedInterest shouldBe BigDecimal("247.95")

        clock.setTime("2027-01-01T00:00:00Z")

        val result = service.withProfit(deposit)
        result.accruedInterest shouldBe BigDecimal("500.00")
        result.ifClosedToday shouldBe fullProfit
        result.lostNetInterest shouldBe BigDecimal("0.00")
    }
}
