package com.hhst.youtubelite.ui

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class TranslationResourcesTest {
    private val resources = File("src/main/res").takeIf(File::isDirectory) ?: File("app/src/main/res")
    private val format = Regex("%(?:(\\d+)\\$)?[-#+ 0,(<]*\\d*(?:\\.\\d+)?([a-zA-Z%])")

    private fun elements(file: File, tag: String): List<Element> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private val locales get() = elements(File(resources, "xml/locales_config.xml"), "locale")
        .map { it.getAttribute("android:name") }

    private fun catalog(locale: String, type: String): Map<String, Element> {
        val qualifiers = when (locale) {
            "en" -> listOf("")
            "zh-Hans" -> listOf("zh", "zh-CN", "zh-Hans")
            "zh-Hant" -> listOf("zh-Hant", "zh-TW")
            else -> listOf(locale)
        }
        val directories = resources.listFiles()!!.filter { it.isDirectory && it.name.startsWith("values") }
        return qualifiers.fold(emptyMap<String, Element>()) { inherited, qualifier ->
            val entries = directories.filter { directory ->
                val tag = directory.name.removePrefix("values").removePrefix("-")
                    .removePrefix("b+").replace('+', '-').replace("-r", "-")
                (if (tag.isEmpty()) "" else Locale.forLanguageTag(tag).toLanguageTag()) == qualifier
            }.flatMap { directory ->
                directory.listFiles()!!.filter { it.extension == "xml" }.flatMap { elements(it, type) }
            }
            val names = entries.map { it.getAttribute("name") }
            assertEquals("Duplicate $type keys in $locale/$qualifier", names.size, names.toSet().size)
            inherited + entries.associateBy { it.getAttribute("name") }
        }
    }

    @Test fun everyExistingLocaleContainsTheCompleteMessageCatalog() {
        val expected = catalog("en", "string").values
            .filter { it.getAttribute("translatable") != "false" }.map { it.getAttribute("name") }.toSet()
        val basePlurals = catalog("en", "plurals").values
        val expectedPlurals = basePlurals.map { it.getAttribute("name") }.toSet()
        val pluralArguments = basePlurals.associate { plural ->
            val items = plural.getElementsByTagName("item")
            val fallback = (0 until items.length).map { items.item(it) as Element }
                .single { it.getAttribute("quantity") == "other" }
            plural.getAttribute("name") to format.findAll(fallback.textContent).map { it.value }.toList()
        }
        assertTrue("No translated resources found", locales.any { it != "en" })
        for (locale in locales) {
            val entries = catalog(locale, "string")
            assertEquals("Missing translations in $locale", emptySet<String>(), expected - entries.keys)
            for ((name, entry) in entries) assertFalse("Empty $locale/$name", entry.textContent.isBlank())
            val plurals = catalog(locale, "plurals")
            assertEquals("Incomplete plurals in $locale", expectedPlurals, plurals.keys)
            for (plural in plurals.values) {
                val items = plural.getElementsByTagName("item")
                val quantities = (0 until items.length).map { (items.item(it) as Element).getAttribute("quantity") }
                assertTrue("Missing plural fallback in $locale", "other" in quantities)
                assertEquals("Duplicate plural quantities in $locale", quantities.size, quantities.toSet().size)
                for (index in 0 until items.length) {
                    val item = items.item(index) as Element
                    assertFalse("Empty plural in $locale/${plural.getAttribute("name")}", item.textContent.isBlank())
                    val arguments = format.findAll(item.textContent).map { it.value }.toList()
                    val naturalNumber = item.getAttribute("quantity") in listOf("one", "two") && arguments.isEmpty()
                    assertTrue("Invalid plural argument in $locale",
                        naturalNumber || arguments == pluralArguments.getValue(plural.getAttribute("name")))
                    String.format(Locale.forLanguageTag(locale), item.textContent, 12)
                }
            }
        }
    }

    @Test fun translatedFormatArgumentsMatchAndRenderInTheirLocale() {
        val base = catalog("en", "string")
        for (tag in locales) {
            val locale = Locale.forLanguageTag(tag)
            for (entry in catalog(tag, "string").values) {
                val key = entry.getAttribute("name")
                val original = base[key] ?: continue
                if (original.getAttribute("formatted") == "false") continue
                val sourceFormats = format.findAll(original.textContent).map { it.value }.toList().groupingBy { it }.eachCount()
                val translatedFormats = format.findAll(entry.textContent).map { it.value }.toList().groupingBy { it }.eachCount()
                assertEquals("Changed arguments in $tag/$key", sourceFormats, translatedFormats)
                val matches = format.findAll(entry.textContent).filter { it.groupValues[2] !in listOf("%", "n") }.toList()
                if (matches.isEmpty()) continue
                val arguments = mutableMapOf<Int, Any>()
                matches.forEachIndexed { index, match ->
                    val position = match.groupValues[1].toIntOrNull()?.minus(1) ?: index
                    arguments[position] = when (match.groupValues[2].lowercase()) {
                        "d", "o", "x" -> 12
                        "e", "f", "g", "a" -> 1.5
                        "c" -> 'A'
                        "b" -> true
                        else -> "Example"
                    }
                }
                val values = Array(arguments.keys.max() + 1) { arguments[it] ?: "Example" }
                try { String.format(locale, entry.textContent, *values) }
                catch (error: Exception) { throw AssertionError("Cannot format $tag/$key", error) }
            }
        }
    }
}
