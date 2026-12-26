package foo.tomu.core.protocol

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryTextTest {
    @Test
    fun `cleans the vector texts`() {
        vectorFile("clean-text.json").vectors("clean-text.json").forEachIndexed { i, v ->
            val input = v.getValue("input").jsonPrimitive.content
            val output = v.getValue("output").jsonPrimitive.content
            // Not assertEquals: a failure would print the text.
            assertTrue("clean-text.json[$i]", cleanMultiline(input) == output)
        }
    }

    // Kotlin's own trim() differs from JavaScript's: it takes U+001C and leaves U+FEFF.
    @Test
    fun `jsTrim strips exactly the JavaScript whitespace`() {
        val spaces = "\t\n\u000B\u000C\r \u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007" +
            "\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF"
        assertEquals("a b", jsTrim("${spaces}a b$spaces"))
        assertEquals("", jsTrim(spaces))
        for (c in listOf('\u0000', '\u001C', '\u001F', '\u0085', '\u180E', '\u200B')) {
            assertEquals("U+%04X".format(c.code), "${c}a$c", jsTrim("${c}a$c"))
        }
    }
}
