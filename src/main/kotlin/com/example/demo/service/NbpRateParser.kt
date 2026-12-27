package com.example.demo.service

import com.example.demo.entity.NbpRate
import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.xml.parsers.DocumentBuilderFactory

object NbpRateParser {

    // Older entries are not needed, and their changes were larger than the limit.
    private val FIRST_DATE = LocalDate.of(2020, 1, 1)
    private val MIN_RATE = BigDecimal(-2)
    private val MAX_RATE = BigDecimal(25)
    private val MAX_CHANGE = BigDecimal(2)
    private val NUMBER = Regex("""-?\d+(,\d+)?""")

    /** Reference rates from the archive file, checked against the file with the current rate. */
    // One wrong entry rejects everything: without it the previous rate would silently take its place.
    fun parse(archive: ByteArray, current: ByteArray): List<NbpRate> {
        val entries = root(archive, "stopy_procentowe_archiwum").elements("pozycje")
        val dates = entries.map { date(it) }
        if (dates.zipWithNext().any { (earlier, later) -> later <= earlier }) reject("dates do not increase")

        val rates = entries.zip(dates)
            .filter { (_, date) -> date >= FIRST_DATE }
            .map { (entry, date) -> NbpRate(date, rate(referencePosition(entry))) }
        if (rates.isEmpty()) reject("no entries")
        if (rates.zipWithNext().any { (earlier, later) -> (later.rate - earlier.rate).abs() > MAX_CHANGE }) {
            reject("change of the rate is too large")
        }

        val position = referencePosition(root(current, "stopy_procentowe"))
        if (date(position) != rates.last().effectiveFrom || rate(position).compareTo(rates.last().rate) != 0) {
            reject("the archive differs from the current file")
        }
        return rates
    }

    /** The rate in force on [date]. */
    fun rateOn(rates: List<NbpRate>, date: LocalDate): BigDecimal =
        rates.lastOrNull { it.effectiveFrom <= date }?.rate ?: throw PublicDataException("NBP: no rate for $date")

    private fun root(xml: ByteArray, name: String): Element {
        val root = try {
            val factory = DocumentBuilderFactory.newInstance()
            // Without a DOCTYPE there are no entities, so no XXE and no entity expansion.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.isXIncludeAware = false
            val builder = factory.newDocumentBuilder()
            // The default one also prints errors to the console.
            builder.setErrorHandler(DefaultHandler())
            builder.parse(ByteArrayInputStream(xml)).documentElement
        } catch (e: SAXException) {
            reject("not a correct XML file")
        } catch (e: IOException) {
            reject("not a correct XML file")
        }
        if (root.tagName != name) reject("unexpected file")
        return root
    }

    private fun Element.elements(name: String): List<Element> =
        getElementsByTagName(name).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    private fun referencePosition(parent: Element): Element =
        parent.elements("pozycja").singleOrNull { it.getAttribute("id") == "ref" } ?: reject("no reference rate")

    private fun date(element: Element): LocalDate = try {
        LocalDate.parse(element.getAttribute("obowiazuje_od"))
    } catch (e: DateTimeParseException) {
        reject("unreadable date")
    }

    private fun rate(position: Element): BigDecimal {
        val text = position.getAttribute("oprocentowanie")
        if (!NUMBER.matches(text)) reject("unreadable rate '$text'")
        val rate = BigDecimal(text.replace(',', '.'))
        if (rate < MIN_RATE || rate > MAX_RATE || !rate.hasMaxDecimals(2)) reject("suspicious rate $text")
        return rate
    }

    private fun reject(reason: String): Nothing = throw PublicDataException("NBP: $reason")
}
