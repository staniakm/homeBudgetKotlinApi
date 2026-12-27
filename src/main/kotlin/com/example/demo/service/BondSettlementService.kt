package com.example.demo.service

import com.example.demo.repository.BondRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class BondSettlementService(
    private val bondRepository: BondRepository,
    private val bondPayoutService: BondPayoutService,
    private val clock: ClockProviderInterface
) {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    // Each bond is a separate transaction, so a failed one does not block the others.
    fun settleDue() {
        bondRepository.findDueIds(clock.getDate()).forEach { id ->
            try {
                bondPayoutService.settle(id)
            } catch (e: Exception) {
                logger.error("Settlement of bond {} failed", id, e)
            }
        }
    }
}
