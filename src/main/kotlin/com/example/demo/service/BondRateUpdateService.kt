package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondRateSource
import com.example.demo.repository.BondRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.LocalDate

@Service
class BondRateUpdateService(
    private val bondRepository: BondRepository,
    private val bondRateSourceService: BondRateSourceService,
    private val bondRateService: BondRateService,
    private val bondPayoutService: BondPayoutService,
    private val clock: ClockProviderInterface
) {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    // Sources are read outside transactions, so no lock is held while waiting for them.
    fun updateMissing() {
        val today = clock.getDate()
        bondRateSourceService.startRun()
        bondRepository.findIdsWithMissingRates(BondRateRules.startLimit(today)).forEach { id ->
            try {
                val bond = bondRepository.findById(id) ?: return@forEach
                val indexes = findIndexes(bond, today)
                if (indexes.isNotEmpty() && bondRateService.fill(id, indexes) > 0) bondPayoutService.settle(id)
            } catch (e: Exception) {
                logger.error("Update of rates of bond {} failed", id, e)
            }
        }
    }

    /** Published values by period number, without the ones which cannot be read or trusted. */
    private fun findIndexes(bond: Bond, today: LocalDate): Map<Int, BigDecimal> =
        BondRateRules.periodsToFill(bond, today)
            .filter { BondRateRules.isAvailable(bond.type, it.startDate, today) }
            .mapNotNull { period ->
                try {
                    val index = if (BondRateRules.source(bond.type) == BondRateSource.NBP) {
                        bondRateSourceService.nbpRate(BondRateRules.nbpFixingDate(period.startDate))
                    } else {
                        bondRateSourceService.cpi(BondRateRules.cpiMonth(period.startDate))
                    }
                    period.number to index
                } catch (e: PublicDataException) {
                    logger.warn("No rate of period {} of bond {}: {}", period.number, bond.id, e.message)
                    null
                }
            }
            .toMap()
}
