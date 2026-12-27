package com.example.demo.service

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.net.URI

// Small copies of the public files and API responses, in their real formats.

internal const val NBP_ARCHIVE_URL = "https://static.nbp.pl/dane/stopy/stopy_procentowe_archiwum.xml"
internal const val NBP_CURRENT_URL = "https://static.nbp.pl/dane/stopy/stopy_procentowe.xml"

private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

internal fun xmlBytes(xml: String): ByteArray = BOM + xml.toByteArray(Charsets.UTF_8)

/** [entries] are pairs of the day a rate comes into force and the rate with a decimal comma. */
internal fun nbpArchive(vararg entries: Pair<String, String>): ByteArray {
    val positions = entries.joinToString("\n") { (date, rate) ->
        """
        <pozycje
            obowiazuje_od="$date">
            <pozycja
                id="ref"
                oprocentowanie="$rate" />
            <pozycja
                id="lom"
                oprocentowanie="27,00" />
        </pozycje>
        """
    }
    return xmlBytes(
        """<?xml version="1.0" encoding="utf-8"?>
<stopy_procentowe_archiwum xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" data_publikacji="2015-03-04">
$positions
</stopy_procentowe_archiwum>"""
    )
}

internal fun nbpCurrent(date: String, rate: String): ByteArray = xmlBytes(
    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<stopy_procentowe data_publikacji="$date">
    <tabela id="stoproc" naglowek="Stopa procentowa:" header="NBP base rates:">
        <pozycja
            id="ref"
            nazwa="Stopa referencyjna"
            oprocentowanie="$rate"
            trend = "spadek"
            obowiazuje_od="$date" />
        <pozycja id="lom" nazwa="Stopa lombardowa" oprocentowanie="4,25" obowiazuje_od="$date" />
    </tabela>
</stopy_procentowe>"""
)

/** The reference rate since May 2025. */
internal val NBP_HISTORY = arrayOf(
    "2025-05-08" to "5,25",
    "2025-07-03" to "5,00",
    "2025-09-04" to "4,75",
    "2025-10-09" to "4,50",
    "2025-11-06" to "4,25",
    "2025-12-04" to "4,00",
    "2026-03-05" to "3,75"
)

internal fun gusRow(
    year: Int,
    month: Int,
    value: String,
    indicator: Int = if (year < 2026) 1832 else 2728,
    presentation: Int = 5,
    flag: Int = 36
): String = """
  {
    "id-wskaznik": $indicator,
    "id-przekroj": 739,
    "id-wymiar-1": 2,
    "id-pozycja-1": 33617,
    "id-okres": ${246 + month},
    "id-sposob-prezentacji-miara": $presentation,
    "id-daty": $year,
    "id-brak-wartosci": 253,
    "id-tajnosci": 43,
    "id-flaga": $flag,
    "wartosc": $value,
    "precyzja": 1
  }"""

internal fun gusJson(vararg rows: String): ByteArray = rows.joinToString(",", "[", "\n]").toByteArray()

/** [values] are by month number, as published: 103.1 means 3.1%. */
internal fun gusYear(year: Int, vararg values: Pair<Int, String>): ByteArray =
    gusJson(*values.map { (month, value) -> gusRow(year, month, value) }.toTypedArray())

/** Serves prepared files and remembers what was asked for. Anything else is a failed source. */
internal class FakePublicData : PublicDataClient {
    var archive: ByteArray? = nbpArchive(*NBP_HISTORY)
    var current: ByteArray? = nbpCurrent("2026-03-05", "3,75")
    val years = mutableMapOf<Int, ByteArray>()
    /** Years whose request fails with a status other than 404; a year not prepared at all is a 404. */
    val brokenYears = mutableMapOf<Int, String>()
    val requests = mutableListOf<String>()

    val gusRequests: List<String> get() = requests.filter { it.startsWith("GUS") }
    val nbpRequests: List<String> get() = requests.filter { it.startsWith("NBP") }

    override fun get(uri: URI): ByteArray = when (uri.toString()) {
        NBP_ARCHIVE_URL -> {
            requests.add("NBP archive")
            archive ?: throw PublicDataException("Status 500")
        }
        NBP_CURRENT_URL -> {
            requests.add("NBP current")
            current ?: throw PublicDataException("Status 500")
        }
        else -> gus(uri)
    }

    private fun gus(uri: URI): ByteArray {
        check(uri.scheme == "https" && uri.host == "api-sdp.stat.gov.pl" &&
            uri.path == "/api/indicators/indicator-data-indicator") { "Unknown address $uri" }
        val query = uri.query.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        check(query.keys == setOf("id-wskaznik", "id-rok", "lang") && query["lang"] == "pl") { "Unknown query $uri" }
        val year = query.getValue("id-rok").toInt()
        val indicator = query.getValue("id-wskaznik").toInt()
        requests.add("GUS $indicator $year")
        brokenYears[year]?.let { throw PublicDataException(it) }
        return years[year]?.takeIf { indicator == if (year < 2026) 1832 else 2728 }
            ?: throw PublicDataNotFoundException("Status 404")
    }
}

/** Compares numbers without their scale, which the contract does not fix. */
internal infix fun BigDecimal?.shouldEqualNumber(expected: String) {
    this?.stripTrailingZeros() shouldBe BigDecimal(expected).stripTrailingZeros()
}
