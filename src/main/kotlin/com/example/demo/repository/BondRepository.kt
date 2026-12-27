package com.example.demo.repository

import com.example.demo.entity.Bond
import com.example.demo.entity.BondMaturityRedemption
import com.example.demo.entity.BondPayout
import com.example.demo.entity.BondPeriod
import com.example.demo.entity.BondRateSource
import com.example.demo.entity.BondType
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.RedeemedUnits
import com.example.demo.entity.bondMaturityRedemptionMapper
import com.example.demo.entity.bondWithPeriodMapper
import com.example.demo.entity.closedBondWithPeriodMapper
import com.example.demo.entity.redeemedUnitsMapper
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Date
import java.sql.Types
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
    fun findForUpdate(id: Long): Bond? =
        helper.jdbcQueryGetFirst(SqlQueries.LOCK_BOND, { setLong(1, id) }) { row, _ -> row.getLong("id") }
            ?.let { findById(it) }

    /** Bonds which may have a payout not booked yet, also closed ones. */
    fun findDueIds(today: LocalDate): List<Long> =
        helper.jdbcQueryGetList(SqlQueries.GET_DUE_BOND_IDS, {
            setDate(1, Date.valueOf(today))
            setDate(2, Date.valueOf(today))
        }) { row, _ -> row.getLong("id") }

    fun updateRate(bondId: Long, number: Int, annualRate: BigDecimal): Boolean =
        helper.updateJdbc(SqlQueries.UPDATE_BOND_RATE) {
            setBigDecimal(1, annualRate)
            setLong(2, bondId)
            setInt(3, number)
        } == 1

    /** Open bonds with a variable rate which may be fetched for a period starting before [startBefore]. */
    fun findIdsWithMissingRates(startBefore: LocalDate): List<Long> =
        helper.jdbcQueryGetList(SqlQueries.GET_BOND_IDS_WITH_MISSING_RATES, {
            setDate(1, Date.valueOf(startBefore))
        }) { row, _ -> row.getLong("id") }

    /** False when the period already has a rate or is settled. */
    fun fillRate(bondId: Long, number: Int, annualRate: BigDecimal, source: BondRateSource): Boolean =
        helper.updateJdbc(SqlQueries.FILL_BOND_RATE) {
            setBigDecimal(1, annualRate)
            setString(2, source.name)
            setLong(3, bondId)
            setInt(4, number)
        } == 1

    /** Early redemptions, without the one at maturity. */
    fun findRedemptions(bondId: Long): List<RedeemedUnits> =
        helper.jdbcQueryGetList(SqlQueries.GET_BOND_REDEMPTIONS, { setLong(1, bondId) }, redeemedUnitsMapper)

    /** Income entries of settled periods by period number; null when the net interest is 0. */
    fun findPeriodIncomeIds(bondId: Long): Map<Int, Int?> =
        helper.jdbcQueryGetList(SqlQueries.GET_BOND_PERIOD_INCOME_IDS, { setLong(1, bondId) }) { row, _ ->
            row.getInt("number") to row.getInt("income_id").takeUnless { row.wasNull() }
        }.toMap()

    /** False when the period is already settled. */
    fun settlePeriod(bondId: Long, number: Int, date: LocalDate, payout: BondPayout, incomeId: Int?): Boolean =
        helper.updateJdbc(SqlQueries.SETTLE_BOND_PERIOD) {
            setDate(1, Date.valueOf(date))
            setBigDecimal(2, payout.grossInterest)
            setBigDecimal(3, payout.tax)
            setObject(4, incomeId, Types.INTEGER)
            setLong(5, bondId)
            setInt(6, number)
        } == 1

    fun updateSettlement(bondId: Long, number: Int, payout: BondPayout, incomeId: Int?) {
        helper.updateJdbc(SqlQueries.UPDATE_BOND_SETTLEMENT) {
            setBigDecimal(1, payout.grossInterest)
            setBigDecimal(2, payout.tax)
            setObject(3, incomeId, Types.INTEGER)
            setLong(4, bondId)
            setInt(5, number)
        }
    }

    fun removeSettlement(bondId: Long, number: Int) {
        helper.updateJdbc(SqlQueries.REMOVE_BOND_SETTLEMENT) {
            setLong(1, bondId)
            setInt(2, number)
        }
    }

    /** Only the redemption booked automatically at maturity. */
    fun findMaturityRedemption(bondId: Long): BondMaturityRedemption? =
        helper.jdbcQueryGetList(
            SqlQueries.GET_BOND_MATURITY_REDEMPTION, { setLong(1, bondId) }, bondMaturityRedemptionMapper
        ).firstOrNull()

    fun createMaturityRedemption(
        bondId: Long,
        date: LocalDate,
        quantity: Int,
        received: BigDecimal,
        payout: BondPayout,
        incomeId: Int?
    ) {
        helper.updateJdbc(SqlQueries.CREATE_BOND_MATURITY_REDEMPTION) {
            setLong(1, bondId)
            setDate(2, Date.valueOf(date))
            setInt(3, quantity)
            setBigDecimal(4, received)
            setBigDecimal(5, payout.grossInterest)
            setBigDecimal(6, payout.tax)
            setObject(7, incomeId, Types.INTEGER)
        }
    }

    fun updateMaturityRedemption(id: Long, quantity: Int, received: BigDecimal, payout: BondPayout, incomeId: Int?) {
        helper.updateJdbc(SqlQueries.UPDATE_BOND_MATURITY_REDEMPTION) {
            setInt(1, quantity)
            setBigDecimal(2, received)
            setBigDecimal(3, payout.grossInterest)
            setBigDecimal(4, payout.tax)
            setObject(5, incomeId, Types.INTEGER)
            setLong(6, id)
        }
    }

    fun removeMaturityRedemption(id: Long) {
        helper.updateJdbc(SqlQueries.REMOVE_BOND_MATURITY_REDEMPTION) { setLong(1, id) }
    }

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

    /** Deletes the periods of the bond and then the bond. */
    fun delete(id: Long) {
        helper.updateJdbc(SqlQueries.DELETE_BOND_PERIODS) { setLong(1, id) }
        helper.updateJdbc(SqlQueries.DELETE_BOND) { setLong(1, id) }
    }

    /** Sets the latest redemption date when no bonds are left, and clears it otherwise. */
    fun refreshClosedDate(bondId: Long) {
        helper.updateJdbc(SqlQueries.REFRESH_BOND_CLOSED_DATE) { setLong(1, bondId) }
    }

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
