package com.example.demo.repository

import com.example.demo.entity.Deposit
import com.example.demo.entity.depositMapper
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Date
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
        earlyCloseInterestPercent: BigDecimal
    ): Long = helper.insertWithReturnKeyJdbc(SqlQueries.CREATE_DEPOSIT) {
        setString(1, name)
        setInt(2, accountId)
        setBigDecimal(3, amount)
        setBigDecimal(4, annualRate)
        setDate(5, Date.valueOf(startDate))
        setDate(6, Date.valueOf(endDate))
        setBoolean(7, autoRenew)
        setBigDecimal(8, earlyCloseInterestPercent)
    }!!

    fun findAll(): List<Deposit> = helper.jdbcQueryGetList(SqlQueries.GET_DEPOSITS, {}, depositMapper)

    fun findById(id: Long): Deposit? =
        helper.jdbcQueryGetFirst(SqlQueries.GET_DEPOSIT_BY_ID, { setLong(1, id) }, depositMapper)
}
