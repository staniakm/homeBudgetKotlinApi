package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.BondRateSource
import com.example.demo.entity.BondType
import com.example.demo.repository.BondRepository
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import java.math.BigDecimal

@Tag("unit")
class BondRateServiceTest {

    private var bond: Bond? = null
    private var taken = emptySet<Int>()
    private val calls = mutableListOf<String>()
    private val saved = mutableMapOf<Int, Pair<BigDecimal, BondRateSource>>()

    private val bondRepository = mock(BondRepository::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "findForUpdate" -> {
                calls.add("lock")
                bond
            }
            "fillRate" -> {
                calls.add("fill")
                val number = call.getArgument<Int>(1)
                call.getArgument<Long>(0) shouldBe 7L
                (number !in taken).also {
                    if (it) saved[number] = call.getArgument<BigDecimal>(2) to call.getArgument<BondRateSource>(3)
                }
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    private val service = BondRateService(bondRepository)

    private fun bondWithMargin(type: BondType, margin: String, rates: String = "4.00") =
        testBond(type, "2025-01-10", rates).copy(margin = BigDecimal(margin))

    private fun indexes(vararg values: Pair<Int, String>) = values.associate { it.first to BigDecimal(it.second) }

    @Test
    fun `should save inflation with margin after locking the bond`() {
        bond = bondWithMargin(BondType.EDO, "1.50")

        service.fill(7, indexes(2 to "3.1", 3 to "-0.6")) shouldBe 2

        saved.keys shouldBe setOf(2, 3)
        saved.getValue(2).first shouldEqualNumber "4.60"
        saved.getValue(3).first shouldEqualNumber "1.50"
        saved.values.map { it.second } shouldBe listOf(BondRateSource.GUS, BondRateSource.GUS)
        calls.first() shouldBe "lock"
    }

    @Test
    fun `should save NBP rate with margin`() {
        bond = bondWithMargin(BondType.DOR, "0.15")

        service.fill(7, indexes(2 to "3.75")) shouldBe 1

        saved.getValue(2).first shouldEqualNumber "3.90"
        saved.getValue(2).second shouldBe BondRateSource.NBP
    }

    @Test
    fun `should not count a period which already has a rate`() {
        bond = bondWithMargin(BondType.ROR, "0")
        taken = setOf(2)

        service.fill(7, indexes(2 to "3.75", 3 to "3.75")) shouldBe 1

        saved.keys shouldBe setOf(3)
    }

    @Test
    fun `should not save a rejected rate`() {
        bond = bondWithMargin(BondType.COI, "2.00")

        service.fill(7, indexes(2 to "99", 3 to "3.1")) shouldBe 1

        saved.keys shouldBe setOf(3)
    }

    @Test
    fun `should save nothing for a bond which does not exist`() {
        service.fill(7, indexes(2 to "3.75")) shouldBe 0

        saved.keys shouldBe emptySet()
    }
}
