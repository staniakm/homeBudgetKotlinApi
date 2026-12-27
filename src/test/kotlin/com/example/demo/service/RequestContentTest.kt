package com.example.demo.service

import com.example.demo.entity.BondType
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.RedeemBondRequest
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.time.LocalDate

private val SHA_256_HEX = Regex("[0-9a-fA-F]{64}")

@Tag("unit")
class RequestContentTest {

    private fun number(value: String) = BigDecimal(value)

    private fun date(value: String) = LocalDate.parse(value)

    private fun deposit() = CreateDepositRequest(
        name = "Lokata roczna",
        accountId = 1,
        amount = number("1000"),
        annualRate = number("5"),
        endDate = date("2027-12-26")
    )

    private fun fullDeposit() = deposit().copy(
        startDate = date("2026-12-26"),
        autoRenew = false,
        earlyCloseInterestPercent = number("0"),
        deductFromAccount = true
    )

    private fun bond() = CreateBondRequest(
        accountId = 1,
        type = BondType.TOS,
        quantity = number("10"),
        firstPeriodRate = number("4.4")
    )

    private fun fullBond() = bond().copy(
        margin = number("1.5"),
        earlyRedemptionFee = number("1"),
        purchasePrice = number("100"),
        purchaseDate = date("2026-12-26"),
        deductFromAccount = true
    )

    private fun redemption() = RedeemBondRequest(quantity = number("10"), price = number("100"))

    // Format and stability.

    @Test
    fun `should return 64 hexadecimal characters for every request type`() {
        RequestContent.hash(deposit()) shouldMatch SHA_256_HEX
        RequestContent.hash(bond()) shouldMatch SHA_256_HEX
        RequestContent.hash(7L, redemption()) shouldMatch SHA_256_HEX
    }

    @Test
    fun `should return the same hash for separately built equal requests`() {
        RequestContent.hash(fullDeposit()) shouldBe RequestContent.hash(fullDeposit())
        RequestContent.hash(fullBond()) shouldBe RequestContent.hash(fullBond())
        RequestContent.hash(7L, redemption()) shouldBe RequestContent.hash(7L, redemption())
    }

    // Pinned hashes, computed with sha256sum from the documented canonical text, not with hash().

    // name=14:Lokata Żółw (14 UTF-8 bytes, 11 characters);accountId=1:1;amount=3:1e3;annualRate=6:525e-2;
    // endDate=10:2027-12-26;startDate=10:2026-12-26;autoRenew=5:false;earlyCloseInterestPercent=3:0e0;
    // deductFromAccount=4:true;
    @Test
    fun `should keep the pinned hash of a deposit request`() {
        val request = CreateDepositRequest(
            name = "Lokata Żółw",
            accountId = 1,
            amount = number("1000.00"),
            annualRate = number("5.25"),
            endDate = date("2027-12-26"),
            startDate = date("2026-12-26"),
            autoRenew = false,
            earlyCloseInterestPercent = number("0.00"),
            deductFromAccount = true
        )

        RequestContent.hash(request) shouldBe "992fe400c4ef5fc64ed1f93ec2cb96d2f75df5cd7d58ab3d7b29a75e58406b29"
    }

    // accountId=1:1;type=3:TOS;quantity=3:1e1;firstPeriodRate=5:44e-1;earlyRedemptionFee=3:1e0;purchasePrice=6:999e-1;
    @Test
    fun `should keep the pinned hash of a bond request`() {
        val request = bond().copy(
            quantity = number("10.0"),
            firstPeriodRate = number("4.40"),
            earlyRedemptionFee = number("1.00"),
            purchasePrice = number("99.90")
        )

        RequestContent.hash(request) shouldBe "91e52025361878723b4233c1c717f0d9f74f36adab679257766f8921bb029234"
    }

    // bondId=1:7;quantity=3:4e0;price=3:1e2;
    @Test
    fun `should keep the pinned hash of a redemption request`() {
        val request = RedeemBondRequest(quantity = number("4"), price = number("100.00"))

        RequestContent.hash(7L, request) shouldBe "77b8699453516d61d5bba7800073183c6bcf1c17e918961e0018bfe571ef43ff"
    }

    // Numbers are compared by value.

    @ParameterizedTest
    @ValueSource(strings = ["10.0", "10.00", "1e1", "1.0E+1", "100e-1"])
    fun `should treat equal numbers written differently as the same content`(written: String) {
        val value = number(written)
        val ten = number("10")
        val depositTen = fullDeposit().copy(amount = ten, annualRate = ten, earlyCloseInterestPercent = ten)
        val bondTen = fullBond().copy(
            quantity = ten, firstPeriodRate = ten, margin = ten, earlyRedemptionFee = ten, purchasePrice = ten
        )

        RequestContent.hash(
            fullDeposit().copy(amount = value, annualRate = value, earlyCloseInterestPercent = value)
        ) shouldBe RequestContent.hash(depositTen)
        RequestContent.hash(
            fullBond().copy(
                quantity = value, firstPeriodRate = value, margin = value, earlyRedemptionFee = value,
                purchasePrice = value
            )
        ) shouldBe RequestContent.hash(bondTen)
        RequestContent.hash(7L, RedeemBondRequest(value, value)) shouldBe
            RequestContent.hash(7L, RedeemBondRequest(ten, ten))
    }

    @ParameterizedTest
    @ValueSource(strings = ["0.00", "0.0000", "0e5", "0e-999999999", "0e2147483647", "0e-2147483647"])
    fun `should treat every zero as the same content`(written: String) {
        RequestContent.hash(deposit().copy(annualRate = number(written))) shouldBe
            RequestContent.hash(deposit().copy(annualRate = number("0")))
        RequestContent.hash(bond().copy(margin = number(written))) shouldBe
            RequestContent.hash(bond().copy(margin = number("0")))
        RequestContent.hash(7L, redemption().copy(price = number(written))) shouldBe
            RequestContent.hash(7L, redemption().copy(price = number("0")))
    }

    // 100e2147483647 cannot drop its trailing zeros without overflowing the scale.
    @ParameterizedTest
    @ValueSource(strings = ["1e2147483647", "1e-2147483647", "100e2147483647", "-1e2147483647", "1e999999999"])
    fun `should hash numbers with an extreme exponent without an exception`(written: String) {
        val value = number(written)

        RequestContent.hash(deposit().copy(amount = value)) shouldMatch SHA_256_HEX
        RequestContent.hash(bond().copy(quantity = value)) shouldMatch SHA_256_HEX
        RequestContent.hash(7L, redemption().copy(price = value)) shouldMatch SHA_256_HEX
    }

    @Test
    fun `should distinguish numbers with different extreme exponents`() {
        val hashes = listOf("1e2147483647", "1e2147483646", "1e-2147483647", "-1e2147483647", "1")
            .map { RequestContent.hash(deposit().copy(amount = number(it))) }

        hashes.distinct().size shouldBe hashes.size
    }

    // Every field changes the content.

    @Test
    fun `should distinguish every field of a deposit request`() {
        val base = fullDeposit()
        val variants = listOf(
            base,
            base.copy(name = "Lokata"),
            base.copy(accountId = 2),
            base.copy(amount = number("1000.01")),
            base.copy(annualRate = number("5.0001")),
            base.copy(endDate = date("2027-12-27")),
            base.copy(startDate = date("2026-12-25")),
            base.copy(autoRenew = true),
            base.copy(earlyCloseInterestPercent = number("0.01")),
            base.copy(deductFromAccount = false)
        )

        variants.map { RequestContent.hash(it) }.distinct().size shouldBe variants.size
    }

    @Test
    fun `should distinguish every field of a bond request`() {
        val base = fullBond()
        val variants = listOf(
            base,
            base.copy(accountId = 2),
            base.copy(type = BondType.EDO),
            base.copy(quantity = number("5")),
            base.copy(firstPeriodRate = number("4.41")),
            base.copy(margin = number("1.51")),
            base.copy(earlyRedemptionFee = number("2")),
            base.copy(purchasePrice = number("99.9")),
            base.copy(purchaseDate = date("2026-12-25")),
            base.copy(deductFromAccount = false)
        )

        variants.map { RequestContent.hash(it) }.distinct().size shouldBe variants.size
    }

    @Test
    fun `should distinguish every field of a redemption and the redeemed bond`() {
        val base = redemption().copy(redemptionDate = date("2026-12-26"))
        val hashes = listOf(
            RequestContent.hash(7L, base),
            RequestContent.hash(8L, base),
            RequestContent.hash(7L, base.copy(quantity = number("4"))),
            RequestContent.hash(7L, base.copy(price = number("100.01"))),
            RequestContent.hash(7L, base.copy(redemptionDate = date("2026-12-27")))
        )

        hashes.distinct().size shouldBe hashes.size
    }

    @Test
    fun `should distinguish values swapped between fields`() {
        RequestContent.hash(deposit().copy(amount = number("5"), annualRate = number("10"))) shouldNotBe
            RequestContent.hash(deposit().copy(amount = number("10"), annualRate = number("5")))
        RequestContent.hash(bond().copy(margin = number("1"))) shouldNotBe
            RequestContent.hash(bond().copy(earlyRedemptionFee = number("1")))
        RequestContent.hash(10L, RedeemBondRequest(number("4"), number("100"))) shouldNotBe
            RequestContent.hash(4L, RedeemBondRequest(number("10"), number("100")))
    }

    // An omitted field differs from a given one, also from the default value.

    @Test
    fun `should distinguish omitted deposit fields from given defaults`() {
        val base = deposit()
        val variants = listOf(
            base,
            base.copy(startDate = date("2026-12-26")),
            base.copy(autoRenew = false),
            base.copy(earlyCloseInterestPercent = number("0")),
            base.copy(deductFromAccount = true)
        )

        variants.map { RequestContent.hash(it) }.distinct().size shouldBe variants.size
    }

    @Test
    fun `should distinguish omitted bond fields from given defaults`() {
        val base = bond()
        val variants = listOf(
            base,
            base.copy(margin = number("0")),
            base.copy(earlyRedemptionFee = number("0")),
            base.copy(purchasePrice = number("100")),
            base.copy(purchaseDate = date("2026-12-26")),
            base.copy(deductFromAccount = true)
        )

        variants.map { RequestContent.hash(it) }.distinct().size shouldBe variants.size
    }

    @Test
    fun `should distinguish omitted redemption date from a given one`() {
        RequestContent.hash(7L, redemption()) shouldNotBe
            RequestContent.hash(7L, redemption().copy(redemptionDate = date("2026-12-26")))
    }

    // Deposit name.

    @ParameterizedTest
    @ValueSource(strings = ["lokata roczna", "Lokata roczna ", " Lokata roczna", "Lokata  roczna", "Lokata roczną"])
    fun `should compare deposit name character by character`(name: String) {
        RequestContent.hash(deposit().copy(name = name)) shouldNotBe RequestContent.hash(deposit())
    }

    // Tries the usual separators, with the injected text both after and before the real name.
    @ParameterizedTest
    @ValueSource(strings = ["\n", "\r\n", ";", ",", "&", "|", "\t", "\u0000", " ", "", "\",\"", "';'"])
    fun `should not let deposit name imitate another field`(separator: String) {
        val optionalFields = listOf(
            "startDate=2026-12-26" to deposit().copy(startDate = date("2026-12-26")),
            "autoRenew=true" to deposit().copy(autoRenew = true),
            "earlyCloseInterestPercent=50" to deposit().copy(earlyCloseInterestPercent = number("50")),
            "deductFromAccount=false" to deposit().copy(deductFromAccount = false)
        )

        optionalFields.forEach { (text, withField) ->
            val named = withField.copy(name = "A")
            listOf("A$separator$text", "$text${separator}A").forEach { imitation ->
                RequestContent.hash(deposit().copy(name = imitation)) shouldNotBe RequestContent.hash(named)
            }
        }
    }
}
