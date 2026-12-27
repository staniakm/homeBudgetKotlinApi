package com.example.demo.service

import com.example.demo.entity.BondPayout
import com.example.demo.entity.BondType
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

@Tag("unit")
class BondPayoutCalculatorTest {

    @ParameterizedTest(name = "{0} {1}% x {2}")
    @CsvSource(
        // The amounts for 140 and 400 bonds are confirmed by real monthly payouts.
        "DOR,4.20,400,140.00,26.60,113.40",
        "DOR,4.20,140,49.00,9.31,39.69",
        "DOR,4.80,400,160.00,30.40,129.60",
        "ROR,4.00,100,33.00,6.27,26.73", // 0.3333 -> 0.33 for one bond
        "ROR,4.00,60,19.80,3.77,16.03",  // tax 3.762
        "COI,5.00,10,50.00,9.50,40.50",
        "COI,4.025,10,40.30,7.66,32.64", // 4.025 -> 4.03 for one bond, tax 7.657
        "ROR,0,100,0.00,0.00,0.00",
        "ROR,0.12,1,0.01,0.01,0.00"      // tax 0.0019 takes all interest
    )
    fun `should calculate interest of one period`(
        type: BondType, rate: BigDecimal, quantity: Int, gross: BigDecimal, tax: BigDecimal, net: BigDecimal
    ) {
        BondPayoutCalculator.periodInterest(type, rate, quantity) shouldBe BondPayout(gross, tax, net)
    }

    @ParameterizedTest(name = "{0} {1} x {2} bought for {3}")
    @CsvSource(
        // Only the last coupon of 0.33 is paid, taxed together with the discount of 0.10.
        "ROR,12;12;12;12;12;12;12;12;12;12;12;4,100,99.90,43.00,8.17,34.83",
        "COI,6;6;6;5,10,99.90,51.00,9.69,41.31",
        "ROR,4;4;4;4;4;4;4;4;4;4;4;0,100,100.00,0.00,0.00,0.00",
        "OTS,0,100,99.90,10.00,1.90,8.10", // the discount alone
        "OTS,2.00,10,100.00,5.00,0.95,4.05",
        // 100 x 1.068 x 1.05^9 = 165.68 and 100 x 1.068 x 1.05^8 x 1.06 = 167.26
        "EDO,6.80;5;5;5;5;5;5;5;5;5,10,99.90,657.80,124.99,532.81",
        "EDO,6.80;5;5;5;5;5;5;5;5;6,10,99.90,673.60,127.99,545.61",
        // 100 x 1.044^3 = 113.79
        "TOS,4.40;4.40;4.40,10,100.00,137.90,26.21,111.69",
        "TOS,4.40;4.40;4.40,6,100.00,82.74,15.73,67.01",
        // Rounded once: 100 x 1.059^3 = 118.7648 and 100 x 1.062^3 = 119.7770
        "TOS,5.90;5.90;5.90,1,100.00,18.76,3.57,15.19",
        "TOS,6.20;6.20;6.20,100,100.00,1978.00,375.82,1602.18"
    )
    fun `should calculate payout at maturity`(
        type: BondType, rates: String, quantity: Int, price: String, gross: BigDecimal, tax: BigDecimal, net: BigDecimal
    ) {
        // The given quantity counts, not the one of the bond.
        val bond = testBond(type, "2024-08-20", rates, quantity = 777, price = price)

        BondPayoutCalculator.maturity(bond, quantity) shouldBe BondPayout(gross, tax, net)
    }
}
