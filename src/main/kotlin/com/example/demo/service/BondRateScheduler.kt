package com.example.demo.service

import org.springframework.context.annotation.Profile
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
@Profile("!test")
class BondRateScheduler(private val bondRateUpdateService: BondRateUpdateService) {

    @Scheduled(initialDelay = 1000 * 60, fixedRate = 1000 * 60 * 60 * 6)
    fun updateMissingRates() {
        bondRateUpdateService.updateMissing()
    }
}
