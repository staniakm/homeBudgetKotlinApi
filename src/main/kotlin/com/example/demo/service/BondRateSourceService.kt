package com.example.demo.service

import com.example.demo.entity.NbpRate
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.net.URI
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.TimeUnit

/** Values published by NBP and GUS; they are remembered only within one run. */
@Service
class BondRateSourceService(private val client: PublicDataClient) {

    // A failure is remembered too, so nothing is asked for twice.
    private var nbpRates: Result<List<NbpRate>>? = null
    private val cpiYears = mutableMapOf<Int, Result<Map<YearMonth, BigDecimal>>>()
    private var gusFailure: PublicDataException? = null
    private var lastGusRequest: Long? = null

    fun startRun() {
        nbpRates = null
        cpiYears.clear()
        gusFailure = null
    }

    fun nbpRate(date: LocalDate): BigDecimal {
        val rates = nbpRates ?: runCatching {
            NbpRateParser.parse(client.get(NBP_ARCHIVE), client.get(NBP_CURRENT))
        }.also { nbpRates = it }
        return NbpRateParser.rateOn(rates.getOrThrow(), date)
    }

    fun cpi(month: YearMonth): BigDecimal {
        // January is checked against December of the previous year.
        val previousMonth = month.minusMonths(1)
        val values = if (previousMonth.year == month.year) {
            cpiYear(month.year)
        } else {
            cpiYear(month.year) + cpiYear(previousMonth.year)
        }
        return GusCpiParser.indexFor(values, month)
    }

    // A rejected or missing year does not stop other years, but any other failed request stops all later ones.
    private fun cpiYear(year: Int): Map<YearMonth, BigDecimal> {
        cpiYears[year]?.let { return it.getOrThrow() }
        gusFailure?.let { throw it }
        val response = try {
            readGus(year)
        } catch (e: PublicDataNotFoundException) {
            cpiYears[year] = Result.failure(e)
            throw e
        } catch (e: PublicDataException) {
            gusFailure = e
            throw e
        }
        return runCatching { GusCpiParser.parse(response, year) }.also { cpiYears[year] = it }.getOrThrow()
    }

    private fun readGus(year: Int): ByteArray {
        lastGusRequest?.let {
            val wait = GUS_SPACING_NANOS - (System.nanoTime() - it)
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait)
        }
        lastGusRequest = System.nanoTime()
        return client.get(URI("$GUS_URL?id-wskaznik=${GusCpiParser.indicatorId(year)}&id-rok=$year&lang=pl"))
    }

    private companion object {
        val NBP_ARCHIVE = URI("https://static.nbp.pl/dane/stopy/stopy_procentowe_archiwum.xml")
        val NBP_CURRENT = URI("https://static.nbp.pl/dane/stopy/stopy_procentowe.xml")
        const val GUS_URL = "https://api-sdp.stat.gov.pl/api/indicators/indicator-data-indicator"

        // GUS allows 5 requests per second.
        val GUS_SPACING_NANOS = TimeUnit.MILLISECONDS.toNanos(250)
    }
}
