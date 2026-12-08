package de.offscribe.core.json

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonTest {
    @Test
    fun parsesNestedValues() {
        val v = Json.parse(""" { "status": -302, "msg": "a\"b\\c\u00e4\n", "data": {"domains": {"api": "https://api-euc1.plaud.ai"}, "l": [1, 2.5e1, true, false, null, []] } } """)
        v as Map<*, *>
        assertEquals(-302.0, v["status"])
        assertEquals("a\"b\\cä\n", v["msg"])
        val data = v["data"] as Map<*, *>
        assertEquals("https://api-euc1.plaud.ai", (data["domains"] as Map<*, *>)["api"])
        assertEquals(listOf(1.0, 25.0, true, false, null, emptyList<Any>()), data["l"])
    }

    @Test
    fun writesAndReadsBack() {
        val value = mapOf("sns" to listOf("8810ABCDEF012345"), "t" to "x\"\n\u0001", "n" to 3, "e" to emptyMap<String, Any>())
        val text = Json.write(value)
        assertEquals("""{"sns":["8810ABCDEF012345"],"t":"x\"\n\u0001","n":3,"e":{}}""", text)
        val back = Json.parse(text) as Map<*, *>
        assertEquals("x\"\n\u0001", back["t"])
    }

    @Test
    fun rejectsBrokenJson() {
        for (bad in listOf("", "{", "{\"a\" 1}", "[1,]x", "\"abc", "{\"a\":1}}", "tru", "\"\\q\"", "[" .repeat(100) + "]".repeat(100))) {
            assertFailsWith<Json.ParseException>(bad) { Json.parse(bad) }
        }
    }
}
