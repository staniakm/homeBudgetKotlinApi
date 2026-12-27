package com.example.demo.service

import com.example.demo.repository.BondRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

@Service
class BondRateService(private val bondRepository: BondRepository) {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    /** [indexes] are by period number. Returns the number of saved rates. */
    @Transactional(transactionManager = "transactionManager")
    fun fill(id: Long, indexes: Map<Int, BigDecimal>): Int {
        // The source was read without a lock, so the bond may have been changed or deleted since then.
        val bond = bondRepository.findForUpdate(id) ?: return 0
        val source = BondRateRules.source(bond.type) ?: return 0
        val margin = bond.margin ?: return 0
        return indexes.count { (number, index) ->
            val rate = BondRateRules.annualRate(index, margin)
            if (rate == null) logger.warn("Rate of period {} of bond {} rejected: {} {} + {}", number, id, source, index, margin)
            rate != null && bondRepository.fillRate(id, number, rate, source)
        }
    }
}
