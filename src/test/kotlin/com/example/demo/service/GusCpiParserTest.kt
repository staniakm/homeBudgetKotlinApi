package com.example.demo.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.YearMonth

@Tag("unit")
class GusCpiParserTest {

    private val october = YearMonth.of(2026, 10)
    private val november = YearMonth.of(2026, 11)
    private val december = YearMonth.of(2026, 12)

    private fun parse(vararg rows: String) = GusCpiParser.parse(gusJson(*rows), 2026)

    private fun index(values: Map<YearMonth, java.math.BigDecimal>, month: YearMonth) =
        GusCpiParser.indexFor(values, month)

    @ParameterizedTest
    @CsvSource("2010,1832", "2025,1832", "2026,2728", "2027,2728")
    fun `should use the indicator of the year`(year: Int, indicator: Int) {
        GusCpiParser.indicatorId(year) shouldBe indicator
    }

    @Test
    fun `should give inflation in percent by month`() {
        // Published with five decimals, which are still one significant decimal.
        val values = parse(gusRow(2026, 10, "102.80000"), gusRow(2026, 11, "103.10000"), gusRow(2026, 12, "99.40000"))

        values.keys shouldBe setOf(october, november, december)
        values[october] shouldEqualNumber "2.8"
        values[november] shouldEqualNumber "3.1"
        values[december] shouldEqualNumber "-0.6"
        index(values, november) shouldEqualNumber "3.1"
    }

    @Test
    fun `should map periods 247 to 258 to January to December`() {
        val values = GusCpiParser.parse(gusYear(2025, *(1..12).map { it to "104.0" }.toTypedArray()), 2025)

        values.keys shouldBe (1..12).map { YearMonth.of(2025, it) }.toSet()
    }

    @ParameterizedTest
    @CsvSource("90.0,90.0,-10.0", "130.0,130.0,30.0", "103.0,107.0,7.0", "107.0,103.0,3.0", "100.0,100.0,0.0")
    fun `should accept values at the limits`(previous: String, value: String, expected: String) {
        val values = parse(gusRow(2026, 10, previous), gusRow(2026, 11, value))

        index(values, november) shouldEqualNumber expected
    }

    @ParameterizedTest
    @CsvSource(
        "90.0,89.9", "130.0,130.1", "103.0,1031", // out of range
        "103.0,103.15",                           // too precise
        "103.5,107.6", "107.6,103.5"              // change of 4.1
    )
    fun `should reject suspicious value`(previous: String, value: String) {
        val values = parse(gusRow(2026, 10, previous), gusRow(2026, 11, value))

        shouldThrow<PublicDataException> { index(values, november) }
    }

    @ParameterizedTest
    @ValueSource(ints = [29, 30, 306, 307])
    fun `should reject estimate or forecast`(flag: Int) {
        val values = parse(gusRow(2026, 10, "103.0"), gusRow(2026, 11, "103.1", flag = flag))

        shouldThrow<PublicDataException> { index(values, november) }
    }

    @Test
    fun `should reject month which is not published or has no previous month`() {
        val values = parse(gusRow(2026, 9, "103.0"), gusRow(2026, 11, "103.1"))

        shouldThrow<PublicDataException> { index(values, october) }
        shouldThrow<PublicDataException> { index(values, november) }
    }

    @Test
    fun `should check January against December of the previous year`() {
        val december2025 = GusCpiParser.parse(gusYear(2025, 12 to "103.0"), 2025)
        val january2026 = parse(gusRow(2026, 1, "102.2"))

        index(december2025 + january2026, YearMonth.of(2026, 1)) shouldEqualNumber "2.2"
        shouldThrow<PublicDataException> { index(january2026, YearMonth.of(2026, 1)) }
    }

    @Test
    fun `should reject the whole year for other indicator`() {
        shouldThrow<PublicDataException> { parse(gusRow(2026, 10, "103.0"), gusRow(2026, 11, "103.1", indicator = 1832)) }
    }

    @Test
    fun `should reject the whole year for data of other year`() {
        shouldThrow<PublicDataException> {
            parse(gusRow(2026, 10, "103.0"), gusRow(2025, 11, "103.1", indicator = 2728))
        }
    }

    @Test
    fun `should reject the whole year for other presentation`() {
        shouldThrow<PublicDataException> {
            parse(gusRow(2026, 10, "103.0"), gusRow(2026, 11, "103.1", presentation = 6))
        }
    }

    @Test
    fun `should reject the whole year for repeated month`() {
        shouldThrow<PublicDataException> { parse(gusRow(2026, 11, "103.0"), gusRow(2026, 11, "103.1")) }
    }

    @Test
    fun `should reject the whole year for text after the list`() {
        val response = gusYear(2026, 11 to "103.1") + "<html>error</html>".toByteArray()

        shouldThrow<PublicDataException> { GusCpiParser.parse(response, 2026) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "<html><body>Error</body></html>", "[{\"id-wskaznik\": 2728,", "{\"message\": \"error\"}"])
    fun `should reject content which is not the expected response`(content: String) {
        shouldThrow<PublicDataException> { GusCpiParser.parse(content.toByteArray(), 2026) }
    }
}
