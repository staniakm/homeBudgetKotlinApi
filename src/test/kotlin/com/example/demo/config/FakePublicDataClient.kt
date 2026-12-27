package com.example.demo.config

import com.example.demo.service.PublicDataClient
import com.example.demo.service.PublicDataException
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.core.io.ClassPathResource
import java.math.BigDecimal
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Serves the files of NBP and GUS from `src/test/resources/bond-rates` and never uses the network.
 * The files were downloaded from the real sources on 2026-12-27. Files are named as in that directory.
 */
class FakePublicDataClient : PublicDataClient {

    /** Names of the requested files, or the whole address when it is unknown. */
    val requests: MutableList<String> = CopyOnWriteArrayList()

    /** Runs before each answer, so a test can do something while the application waits for a source. */
    @Volatile
    var beforeResponse: (String) -> Unit = {}

    private val replaced = ConcurrentHashMap<String, ByteArray>()
    private val failing = ConcurrentHashMap.newKeySet<String>()

    override fun get(uri: URI): ByteArray {
        val name = fileName(uri.toString())
        requests += name ?: uri.toString()
        if (name == null) throw PublicDataException("Unknown address: $uri")
        beforeResponse(name)
        if (name in failing) throw PublicDataException("Source is not available: $uri")
        return replaced[name] ?: original(name) ?: throw PublicDataException("No data: $uri")
    }

    fun fail(vararg names: String) {
        failing += names
    }

    fun failNbp() = fail(NBP_ARCHIVE, NBP_CURRENT)

    fun replace(name: String, content: String) {
        replaced[name] = content.toByteArray(Charsets.UTF_8)
    }

    /** Puts another value of the index, for example 103.1, for one month. */
    fun replaceGusValue(year: Int, month: Int, value: String) = changeGus(year) { entries ->
        val entry = entries.first { it["id-okres"].asInt() == JANUARY + month - 1 } as ObjectNode
        entry.put("wartosc", BigDecimal(value))
    }

    /** Leaves only January with the given value, as the file of a year looks in February. */
    fun publishOnlyJanuary(year: Int, value: String) = changeGus(year) { entries ->
        for (index in entries.size() - 1 downTo 0) {
            if (entries[index]["id-okres"].asInt() != JANUARY) entries.remove(index)
        }
        (entries.single() as ObjectNode).put("wartosc", BigDecimal(value))
    }

    fun text(name: String): String =
        checkNotNull(original(name)) { "No fixture $name" }.toString(Charsets.UTF_8)

    fun reset() {
        requests.clear()
        replaced.clear()
        failing.clear()
        beforeResponse = {}
    }

    private fun changeGus(year: Int, change: (ArrayNode) -> Unit) {
        val name = gusFile(year)
        val entries = ObjectMapper().readTree(text(name).removePrefix("\uFEFF")) as ArrayNode
        change(entries)
        replace(name, entries.toString())
    }

    private fun original(name: String): ByteArray? =
        ClassPathResource("bond-rates/$name").takeIf { it.exists() }?.contentAsByteArray

    private fun fileName(address: String): String? {
        if (address == "$NBP_URL/stopy_procentowe_archiwum.xml") return NBP_ARCHIVE
        if (address == "$NBP_URL/stopy_procentowe.xml") return NBP_CURRENT
        val (indicator, year) = GUS_URL.matchEntire(address)?.destructured ?: return null
        // GUS changed the number of the indicator in 2026.
        val expected = if (year.toInt() >= 2026) "2728" else "1832"
        return if (indicator == expected) gusFile(year.toInt()) else null
    }

    companion object {
        const val NBP_ARCHIVE = "nbp-archive.xml"
        const val NBP_CURRENT = "nbp-current.xml"
        private const val NBP_URL = "https://static.nbp.pl/dane/stopy"
        private const val JANUARY = 247
        private val GUS_URL = Regex(
            Regex.escape("https://api-sdp.stat.gov.pl/api/indicators/indicator-data-indicator?id-wskaznik=") +
                "(\\d+)&id-rok=(\\d{4})&lang=pl"
        )

        fun gusFile(year: Int) = "gus-$year.json"
    }
}
