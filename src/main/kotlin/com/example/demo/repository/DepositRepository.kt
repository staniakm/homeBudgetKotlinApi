package com.example.demo.repository

import com.example.demo.entity.ClosedDeposit
import com.example.demo.entity.Deposit
import com.example.demo.entity.closedDepositMapper
import com.example.demo.entity.depositMapper
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Date
import java.sql.Types
import java.time.LocalDate

@Repository
class DepositRepository(private val helper: RepositoryHelper) {

    fun create(
        name: String,
        accountId: Int,
        amount: BigDecimal,
        annualRate: BigDecimal,
        startDate: LocalDate,
        endDate: LocalDate,
        autoRenew: Boolean,
        earlyCloseInterestPercent: BigDecimal,
        renewedFromId: Long? = null
    ): Long = helper.insertWithReturnKeyJdbc(SqlQueries.CREATE_DEPOSIT) {
        setString(1, name)
        setInt(2, accountId)
        setBigDecimal(3, amount)
        setBigDecimal(4, annualRate)
        setDate(5, Date.valueOf(startDate))
        setDate(6, Date.valueOf(endDate))
        setBoolean(7, autoRenew)
        setBigDecimal(8, earlyCloseInterestPercent)
        setObject(9, renewedFromId, Types.BIGINT)
    }!!

    fun findAll(): List<Deposit> = helper.jdbcQueryGetList(SqlQueries.GET_DEPOSITS, {}, depositMapper)

    fun findById(id: Long): Deposit? =
        helper.jdbcQueryGetFirst(SqlQueries.GET_DEPOSIT_BY_ID, { setLong(1, id) }, depositMapper)

    fun findDue(date: LocalDate): List<Deposit> =
        helper.jdbcQueryGetList(SqlQueries.GET_DUE_DEPOSITS, { setDate(1, Date.valueOf(date)) }, depositMapper)

    fun findActiveForUpdate(id: Long): Deposit? =
        helper.jdbcQueryGetFirst(SqlQueries.GET_ACTIVE_DEPOSIT_FOR_UPDATE, { setLong(1, id) }, depositMapper)

    fun findClosed(): List<ClosedDeposit> =
        helper.jdbcQueryGetList(SqlQueries.GET_CLOSED_DEPOSITS, {}, closedDepositMapper)

    fun updateAutoRenew(id: Long, autoRenew: Boolean): Boolean =
        helper.updateJdbc(SqlQueries.UPDATE_DEPOSIT_AUTO_RENEW) {
            setBoolean(1, autoRenew)
            setLong(2, id)
        } == 1

    fun close(id: Long, closedDate: LocalDate, grossInterest: BigDecimal, tax: BigDecimal): Boolean =
        helper.updateJdbc(SqlQueries.CLOSE_DEPOSIT) {
            setDate(1, Date.valueOf(closedDate))
            setBigDecimal(2, grossInterest)
            setBigDecimal(3, tax)
            setLong(4, id)
        } == 1
}
