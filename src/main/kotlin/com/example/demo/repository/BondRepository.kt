package com.example.demo.repository

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import com.example.demo.entity.bondWithPeriodMapper
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Date
import java.time.LocalDate

@Repository
class BondRepository(private val helper: RepositoryHelper) {

    fun create(
        accountId: Int,
        type: BondType,
        series: String,
        quantity: Int,
        purchasePrice: BigDecimal,
        purchaseDate: LocalDate,
        maturityDate: LocalDate,
        recordedDate: LocalDate,
        margin: BigDecimal?,
        earlyRedemptionFee: BigDecimal?,
        deductedFromAccount: Boolean,
        periods: List<BondPeriod>
    ): Long {
        val id = helper.insertWithReturnKeyJdbc(SqlQueries.CREATE_BOND) {
            setInt(1, accountId)
            setString(2, type.name)
            setString(3, series)
            setInt(4, quantity)
            setBigDecimal(5, purchasePrice)
            setDate(6, Date.valueOf(purchaseDate))
            setDate(7, Date.valueOf(maturityDate))
            setDate(8, Date.valueOf(recordedDate))
            setBigDecimal(9, margin)
            setBigDecimal(10, earlyRedemptionFee)
            setBoolean(11, deductedFromAccount)
        }!!
        helper.batchCreateBondPeriods(id, periods)
        return id
    }

    fun findAll(): List<Bond> =
        helper.jdbcQueryGetList(SqlQueries.GET_BONDS, {}, bondWithPeriodMapper).mergePeriods()

    fun findById(id: Long): Bond? =
        helper.jdbcQueryGetList(SqlQueries.GET_BOND_BY_ID, { setLong(1, id) }, bondWithPeriodMapper).mergePeriods().firstOrNull()

    fun findActiveForUpdate(id: Long): Bond? =
        helper.jdbcQueryGetList(SqlQueries.GET_ACTIVE_BOND_FOR_UPDATE, { setLong(1, id) }, bondWithPeriodMapper)
            .mergePeriods().firstOrNull()

    fun updateRate(bondId: Long, number: Int, annualRate: BigDecimal): Boolean =
        helper.updateJdbc(SqlQueries.UPDATE_BOND_RATE) {
            setBigDecimal(1, annualRate)
            setLong(2, bondId)
            setInt(3, number)
        } == 1

    // Keeps the order of the query, both for bonds and for their periods.
    private fun List<Bond>.mergePeriods(): List<Bond> =
        groupBy { it.id }.values.map { rows -> rows.first().copy(periods = rows.flatMap { it.periods }) }
}
