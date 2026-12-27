package foo.tomu.core.protocol

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ID = "f3K9xQ2mLp7RvT1bN8cZaw"
private const val KEY = "Qm8T0vXkJ2pLs9aB3cD4eF5gH6iJ7kL8mN9oP0qR1sT"

private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

class LinksTest {
    private val vectors = vectorFile("links.json").jsonObject

    @Test
    fun `builds the vector links`() {
        assertEquals("https://app.tomu.foo", LINK_ORIGIN)
        vectors.getValue("build").vectors("links.json build").forEachIndexed { i, v ->
            // Not assertEquals: a failure would print the key.
            assertTrue("links.json build[$i]", buildLink(v.text("docId"), v.text("key")) == v.text("link"))
        }
    }

    @Test
    fun `parses the vector links`() {
        vectors.getValue("parse").vectors("links.json parse").forEachIndexed { i, v ->
            val result = v.getValue("result")
            val expected = if (result is JsonNull) {
                null
            } else {
                ShareLink(result.jsonObject.text("docId"), result.jsonObject.text("key"))
            }
            assertEquals("links.json parse[$i]", expected, parseLink(v.text("input")))
        }
    }

    @Test
    fun `rejects a docId of 21 or 23 characters`() {
        assertNull(parseLink("$LINK_ORIGIN/share/${ID.dropLast(1)}#$KEY"))
        assertNull(parseLink("$LINK_ORIGIN/share/${ID}A#$KEY"))
    }

    // The web client reads links with the browser's URL parser, so these follow it.
    @Test
    fun `reads links like the web client's URL parser`() {
        val link = ShareLink(ID, KEY)
        val accepted = listOf(
            // Line breaks and tabs inside a wrapped link are dropped.
            "$LINK_ORIGIN/share/${ID.take(5)}\r\n${ID.drop(5)}#${KEY.take(9)}\n\t${KEY.drop(9)}",
            "\u0000$LINK_ORIGIN/share/$ID#$KEY\u001F",
            "\u00A0$LINK_ORIGIN/share/$ID#$KEY\uFEFF",
            "$LINK_ORIGIN:8443/share/$ID#$KEY",
            "$LINK_ORIGIN:/share/$ID#$KEY",
            "$LINK_ORIGIN:000065535/share/$ID#$KEY",
            "$LINK_ORIGIN/share/$ID/?a b#$KEY",
        )
        accepted.forEachIndexed { i, input -> assertEquals("accepted[$i]", link, parseLink(input)) }

        val rejected = listOf(
            "$LINK_ORIGIN:65536/share/$ID#$KEY",
            "$LINK_ORIGIN:99999999999/share/$ID#$KEY",
            "$LINK_ORIGIN./share/$ID#$KEY",
            "$LINK_ORIGIN.evil.example/share/$ID#$KEY",
            "https://app.tomu.foo@evil.example/share/$ID#$KEY",
            "$LINK_ORIGIN/SHARE/$ID#$KEY",
            "$LINK_ORIGIN/share/$ID//#$KEY",
            "$LINK_ORIGIN/share/$ID#$KEY?a",
            "$LINK_ORIGIN/share/$ID#$KEY\u2028x",
        )
        rejected.forEachIndexed { i, input -> assertNull("rejected[$i]", parseLink(input)) }
    }

    @Test
    fun `a link does not print its key`() = assertFalse(ShareLink(ID, KEY).toString().contains(KEY))
}
