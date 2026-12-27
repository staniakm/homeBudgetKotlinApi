package com.example.demo.service

import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.RedeemBondRequest
import java.math.BigDecimal
import java.security.MessageDigest

/**
 * SHA-256 of the fields given in a request, used to recognise a repeated one.
 *
 * The result is 64 lowercase hexadecimal characters of SHA-256 over the UTF-8 bytes of the canonical text.
 * The text has one entry `name=length:value;` per given field, with nothing before, between or after the entries.
 * `length` is the number of UTF-8 bytes of `value`, in decimal. A field which is null has no entry.
 *
 * Fields and their order:
 * - deposit: name, accountId, amount, annualRate, endDate, startDate, autoRenew, earlyCloseInterestPercent,
 *   deductFromAccount
 * - bond: accountId, type, quantity, firstPeriodRate, margin, earlyRedemptionFee, purchasePrice, purchaseDate,
 *   deductFromAccount
 * - redemption: bondId, quantity, price, redemptionDate
 *
 * Values:
 * - text: unchanged; type: its name, e.g. `TOS`; accountId and bondId: decimal
 * - date: `yyyy-MM-dd`; logical value: `true` or `false`
 * - decimal number: `<integer>e<exponent>`, meaning integer * 10^exponent, where the integer has no trailing
 *   zeros and both parts have a minus sign only when negative; every zero is `0e0`.
 *   E.g. 10.0 is `1e1`, 99.90 is `999e-1`, 5 is `5e0`.
 *
 * E.g. a redemption of 4 bonds at 100.00 from bond 7, without a date, is
 * `bondId=1:7;quantity=3:4e0;price=3:1e2;`.
 *
 * Saved hashes are kept forever, so this format must not change.
 */
object RequestContent {

    fun hash(request: CreateDepositRequest): String = sha256(
        "name" to request.name,
        "accountId" to request.accountId,
        "amount" to request.amount,
        "annualRate" to request.annualRate,
        "endDate" to request.endDate,
        "startDate" to request.startDate,
        "autoRenew" to request.autoRenew,
        "earlyCloseInterestPercent" to request.earlyCloseInterestPercent,
        "deductFromAccount" to request.deductFromAccount
    )

    fun hash(request: CreateBondRequest): String = sha256(
        "accountId" to request.accountId,
        "type" to request.type,
        "quantity" to request.quantity,
        "firstPeriodRate" to request.firstPeriodRate,
        "margin" to request.margin,
        "earlyRedemptionFee" to request.earlyRedemptionFee,
        "purchasePrice" to request.purchasePrice,
        "purchaseDate" to request.purchaseDate,
        "deductFromAccount" to request.deductFromAccount
    )

    fun hash(bondId: Long, request: RedeemBondRequest): String = sha256(
        "bondId" to bondId,
        "quantity" to request.quantity,
        "price" to request.price,
        "redemptionDate" to request.redemptionDate
    )

    private fun sha256(vararg fields: Pair<String, Any?>): String {
        val text = fields.joinToString("") { (name, value) ->
            if (value == null) return@joinToString ""
            val written = if (value is BigDecimal) canonical(value) else value.toString()
            "$name=${written.toByteArray().size}:$written;"
        }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    // Neither stripTrailingZeros, which overflows for extreme exponents, nor toPlainString,
    // which would build a text of billions of characters.
    private fun canonical(number: BigDecimal): String {
        if (number.signum() == 0) return "0e0"
        val digits = number.unscaledValue().toString()
        val stripped = digits.trimEnd('0')
        val exponent = digits.length - stripped.length - number.scale().toLong()
        return "${stripped}e$exponent"
    }
}
