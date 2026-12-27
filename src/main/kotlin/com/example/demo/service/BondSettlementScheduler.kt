package com.example.demo.service

import org.springframework.context.annotation.Profile
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
@Profile("!test")
class BondSettlementScheduler(private val bondSettlementService: BondSettlementService) {

    @Scheduled(initialDelay = 5000, fixedRate = 1000 * 60 * 60 * 6)
    fun settleDueBonds() {
        bondSettlementService.settleDue()
    }
}
