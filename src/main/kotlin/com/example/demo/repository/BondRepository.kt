package com.example.demo.repository

import com.example.demo.entity.Bond
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondType
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.RedeemedUnits
import com.example.demo.entity.bondWithPeriodMapper
import com.example.demo.entity.closedBondWithPeriodMapper
import com.example.demo.entity.redeemedUnitsMapper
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

    // The bond is read only after the lock is taken: a statement that waited for the lock
    // would not see redemptions saved by the transaction it waited for.
    fun findActiveForUpdate(id: Long): Bond? =
        helper.jdbcQueryGetFirst(SqlQueries.LOCK_ACTIVE_BOND, { setLong(1, id) }) { row, _ -> row.getLong("id") }
            ?.let { findById(it) }

    fun updateRate(bondId: Long, number: Int, annualRate: BigDecimal): Boolean =
        helper.updateJdbc(SqlQueries.UPDATE_BOND_RATE) {
            setBigDecimal(1, annualRate)
            setLong(2, bondId)
            setInt(3, number)
        } == 1

    fun findRedemptions(bondId: Long): List<RedeemedUnits> =
        helper.jdbcQueryGetList(SqlQueries.GET_BOND_REDEMPTIONS, { setLong(1, bondId) }, redeemedUnitsMapper)

    fun findSettledPeriodNumbers(bondId: Long): Set<Int> =
        helper.jdbcQueryGetList(SqlQueries.GET_SETTLED_BOND_PERIODS, { setLong(1, bondId) }) { row, _ -> row.getInt("number") }.toSet()

    fun createRedemption(
        bondId: Long,
        redemptionDate: LocalDate,
        quantity: Int,
        price: BigDecimal,
        payout: BigDecimal
    ): Long = helper.insertWithReturnKeyJdbc(SqlQueries.CREATE_BOND_REDEMPTION) {
        setLong(1, bondId)
        setDate(2, Date.valueOf(redemptionDate))
        setInt(3, quantity)
        setBigDecimal(4, price)
        setBigDecimal(5, payout)
    }!!

    fun close(bondId: Long, closedDate: LocalDate): Boolean =
        helper.updateJdbc(SqlQueries.CLOSE_BOND) {
            setDate(1, Date.valueOf(closedDate))
            setLong(2, bondId)
        } == 1

    fun findClosed(): List<ClosedBond> =
        helper.jdbcQueryGetList(SqlQueries.GET_CLOSED_BONDS, {}, closedBondWithPeriodMapper).mergeClosedPeriods()

    fun findClosedByRedemptionId(id: Long): ClosedBond? =
        helper.jdbcQueryGetList(SqlQueries.GET_CLOSED_BOND_BY_REDEMPTION_ID, { setLong(1, id) }, closedBondWithPeriodMapper)
            .mergeClosedPeriods().firstOrNull()

    // Keeps the order of the query, both for bonds and for their periods.
    private fun List<Bond>.mergePeriods(): List<Bond> =
        groupBy { it.id }.values.map { rows -> rows.first().copy(periods = rows.flatMap { it.periods }) }

    private fun List<ClosedBond>.mergeClosedPeriods(): List<ClosedBond> =
        groupBy { it.redemptionId }.values.map { rows -> rows.first().copy(periods = rows.flatMap { it.periods }) }
}
