package de.xclipsen.ircbridge.minigame.core

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CanonicalJsonTest {
	@Test
	fun sortsKeysAndDropsWhitespace() {
		val json = JsonParser.parseString("""{ "b": [3, 1.0, true, null], "a": {"z": "x", "y": -2} }""")
		assertEquals("""{"a":{"y":-2,"z":"x"},"b":[3,1,true,null]}""", CanonicalJson.stringify(json))
	}

	@Test
	fun escapesLikeJavaScript() {
		val json = jsonObjectOf("text" to "a\"b\\c\nd\u0001é<")
		assertEquals("{\"text\":\"a\\\"b\\\\c\\nd\\u0001é<\"}", CanonicalJson.stringify(json))
	}

	@Test
	fun rejectsFractions() {
		assertFailsWith<IllegalArgumentException> { CanonicalJson.stringify(JsonParser.parseString("1.5")) }
	}
}
