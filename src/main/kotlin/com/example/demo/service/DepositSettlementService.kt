package com.example.demo.service

import com.example.demo.entity.Deposit
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class DepositSettlementService(
    private val depositService: DepositService,
    private val clock: ClockProviderInterface
) {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    fun settleDue() {
        depositService.findDue().forEach(::settleWithRenewals)
    }

    private fun settleWithRenewals(deposit: Deposit) {
        val today = clock.getDate()
        var due: Deposit? = deposit
        while (due != null) {
            val id = due.id
            due = try {
                depositService.settle(id)?.takeIf { it.endDate <= today }
            } catch (e: Exception) {
                logger.error("Settlement of deposit {} failed", id, e)
                null
            }
        }
    }
}
