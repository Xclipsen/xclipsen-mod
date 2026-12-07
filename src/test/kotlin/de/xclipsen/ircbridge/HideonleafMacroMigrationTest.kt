package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HideonleafMacroMigrationTest {
	private fun settings(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

	@Test
	fun `an older config with the helper on keeps the macro available`() {
		assertEquals(true, hideonleafMacroEnabledFromLegacy(settings("""{"schemaVersion": 2, "hideonleafHelperEnabled": true}""")))
	}

	@Test
	fun `an older config with the helper off starts with the macro off`() {
		assertEquals(false, hideonleafMacroEnabledFromLegacy(settings("""{"schemaVersion": 2, "hideonleafHelperEnabled": false}""")))
	}

	@Test
	fun `a config without either toggle or with a broken helper value starts with the macro off`() {
		assertEquals(false, hideonleafMacroEnabledFromLegacy(settings("""{"schemaVersion": 2}""")))
		assertEquals(false, hideonleafMacroEnabledFromLegacy(settings("""{"hideonleafHelperEnabled": {"on": true}}""")))
	}

	@Test
	fun `a config that already has the macro toggle is left alone`() {
		assertNull(hideonleafMacroEnabledFromLegacy(settings("""{"hideonleafHelperEnabled": true, "hideonleafMacroEnabled": false}""")))
		assertNull(hideonleafMacroEnabledFromLegacy(settings("""{"hideonleafHelperEnabled": false, "hideonleafMacroEnabled": true}""")))
	}
}
