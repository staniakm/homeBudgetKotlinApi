package com.example.demo.controller

import com.example.demo.IntegrationTest
import com.example.demo.entity.Account
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.DepositProfit
import com.fasterxml.jackson.databind.ObjectMapper
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.LocalDate

class DepositProfitControllerTest : IntegrationTest() {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @BeforeEach
    fun setUp() {
        setTime("2026-07-01T00:00:00Z")
        testDataBuilder.accountOwner(1, "owner1")
        testDataBuilder.account(1, BigDecimal("50000.00"))
    }

    @Test
    fun `should return profit next to deposit data when deposit is created`() {
        val created = createDeposit(yearlyDeposit(earlyCloseInterestPercent = "50"))

        assertDepositData(created)
        assertHalfOfInterestKept(created)
    }

    @Test
    fun `should return profit next to deposit data on list`() {
        createDeposit(yearlyDeposit(earlyCloseInterestPercent = "50"))

        val listed = findDeposits().single()

        assertDepositData(listed)
        assertHalfOfInterestKept(listed)
    }

    @Test
    fun `should show no profit from early close on the first day`() {
        setTime("2026-01-10T00:00:00Z")

        val created = createDeposit(
            CreateDepositRequest(
                name = "Lokata",
                accountId = 1,
                amount = BigDecimal("400.00"),
                annualRate = BigDecimal("5.25"),
                endDate = LocalDate.of(2026, 7, 10),
                earlyCloseInterestPercent = BigDecimal("100")
            )
        )

        listOf(created, findDeposits().single()).forEach {
            it.startDate shouldBe LocalDate.of(2026, 1, 10)
            it.atMaturity shouldBe profit("10.41", "1.98", "8.43", "408.43")
            it.accruedInterest shouldBe BigDecimal("0.00")
            it.ifClosedToday shouldBe profit("0.00", "0.00", "0.00", "400.00")
            it.lostNetInterest shouldBe BigDecimal("8.43")
        }
    }

    @Test
    fun `should calculate profit again when time passes`() {
        createDeposit(yearlyDeposit(earlyCloseInterestPercent = "0"))

        with(findDeposits().single()) {
            atMaturity shouldBe YEARLY_MATURITY
            accruedInterest shouldBe BigDecimal("247.95")
            ifClosedToday shouldBe profit("0.00", "0.00", "0.00", "10000.00")
            lostNetInterest shouldBe BigDecimal("405.00")
        }

        setTime("2027-01-01T00:00:00Z")
        assertFullInterest(findDeposits().single())
    }

    @Test
    fun `should stop adding interest after end date`() {
        createDeposit(yearlyDeposit(earlyCloseInterestPercent = "0"))

        setTime("2027-01-09T00:00:00Z")

        assertFullInterest(findDeposits().single())
    }

    @Test
    fun `should calculate profit separately for each deposit`() {
        createDeposit(yearlyDeposit(name = "half", earlyCloseInterestPercent = "50"))
        createDeposit(yearlyDeposit(name = "nothing", earlyCloseInterestPercent = "0"))
        createDeposit(
            CreateDepositRequest(
                name = "no interest",
                accountId = 1,
                amount = BigDecimal("1000.00"),
                annualRate = BigDecimal.ZERO,
                startDate = LocalDate.of(2026, 1, 1),
                endDate = LocalDate.of(2027, 1, 1),
                earlyCloseInterestPercent = BigDecimal("100")
            )
        )

        val deposits = findDeposits()

        deposits.map { it.name } shouldContainExactly listOf("half", "nothing", "no interest")
        assertHalfOfInterestKept(deposits[0])
        with(deposits[1]) {
            atMaturity shouldBe YEARLY_MATURITY
            ifClosedToday shouldBe profit("0.00", "0.00", "0.00", "10000.00")
            lostNetInterest shouldBe BigDecimal("405.00")
        }
        with(deposits[2]) {
            atMaturity shouldBe profit("0.00", "0.00", "0.00", "1000.00")
            accruedInterest shouldBe BigDecimal("0.00")
            ifClosedToday shouldBe profit("0.00", "0.00", "0.00", "1000.00")
            lostNetInterest shouldBe BigDecimal("0.00")
        }
    }

    @Test
    fun `should not change balance or stored deposit when list is read`() {
        createDeposit(yearlyDeposit(earlyCloseInterestPercent = "50"))
        val storedBefore = storedDeposits()
        balance() shouldBeEqualComparingTo BigDecimal("40000.00")

        findDeposits()
        setTime("2027-01-09T00:00:00Z")
        findDeposits()
        findDeposits()

        balance() shouldBeEqualComparingTo BigDecimal("40000.00")
        storedDeposits() shouldBe storedBefore
    }

    @Test
    fun `should use agreed field names in json`() {
        createDeposit(yearlyDeposit(earlyCloseInterestPercent = "50"))

        val response = restTemplate.getForEntity(DEPOSITS_URL, String::class.java)

        response.statusCode shouldBe HttpStatus.OK
        val deposit = ObjectMapper().readTree(response.body!!).single()
        deposit.fieldNames().asSequence().toList() shouldContainExactlyInAnyOrder listOf(
            "id", "name", "accountId", "amount", "annualRate", "startDate", "endDate", "autoRenew",
            "earlyCloseInterestPercent", "atMaturity", "accruedInterest", "ifClosedToday", "lostNetInterest"
        )
        listOf("atMaturity", "ifClosedToday").forEach {
            deposit.get(it).fieldNames().asSequence().toList() shouldContainExactlyInAnyOrder
                listOf("grossInterest", "tax", "netInterest", "payout")
        }
    }

    private fun yearlyDeposit(earlyCloseInterestPercent: String, name: String = "Lokata") = CreateDepositRequest(
        name = name,
        accountId = 1,
        amount = BigDecimal("10000.00"),
        annualRate = BigDecimal("5"),
        startDate = LocalDate.of(2026, 1, 1),
        endDate = LocalDate.of(2027, 1, 1),
        earlyCloseInterestPercent = BigDecimal(earlyCloseInterestPercent)
    )

    private fun createDeposit(request: CreateDepositRequest): DepositDetails {
        val response = restTemplate.postForEntity(DEPOSITS_URL, request, DepositDetails::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!
    }

    private fun findDeposits(): List<DepositDetails> {
        val response = restTemplate.getForEntity(DEPOSITS_URL, Array<DepositDetails>::class.java)
        response.statusCode shouldBe HttpStatus.OK
        return response.body!!.toList()
    }

    private fun balance(): BigDecimal =
        restTemplate.getForEntity("/api/account/all", Array<Account>::class.java).body!!.single().amount

    private fun storedDeposits(): List<Map<String, Any?>> =
        jdbcTemplate.queryForList("select * from deposit order by id")

    // The scale of fields copied from the deposit is not promised, so they are compared by value.
    private fun assertDepositData(deposit: DepositDetails) {
        deposit.id shouldBe 1L
        deposit.name shouldBe "Lokata"
        deposit.accountId shouldBe 1
        deposit.amount shouldBeEqualComparingTo BigDecimal("10000.00")
        deposit.annualRate shouldBeEqualComparingTo BigDecimal("5")
        deposit.startDate shouldBe LocalDate.of(2026, 1, 1)
        deposit.endDate shouldBe LocalDate.of(2027, 1, 1)
        deposit.autoRenew shouldBe false
        deposit.earlyCloseInterestPercent shouldBeEqualComparingTo BigDecimal("50")
    }

    private fun assertHalfOfInterestKept(deposit: DepositDetails) {
        deposit.atMaturity shouldBe YEARLY_MATURITY
        deposit.accruedInterest shouldBe BigDecimal("247.95")
        deposit.ifClosedToday shouldBe profit("123.98", "23.56", "100.42", "10100.42")
        deposit.lostNetInterest shouldBe BigDecimal("304.58")
    }

    private fun assertFullInterest(deposit: DepositDetails) {
        deposit.atMaturity shouldBe YEARLY_MATURITY
        deposit.accruedInterest shouldBe BigDecimal("500.00")
        deposit.ifClosedToday shouldBe YEARLY_MATURITY
        deposit.lostNetInterest shouldBe BigDecimal("0.00")
    }

    companion object {
        private const val DEPOSITS_URL = "/api/deposits"
        private val YEARLY_MATURITY = profit("500.00", "95.00", "405.00", "10405.00")

        private fun profit(grossInterest: String, tax: String, netInterest: String, payout: String) = DepositProfit(
            grossInterest = BigDecimal(grossInterest),
            tax = BigDecimal(tax),
            netInterest = BigDecimal(netInterest),
            payout = BigDecimal(payout)
        )
    }
}
