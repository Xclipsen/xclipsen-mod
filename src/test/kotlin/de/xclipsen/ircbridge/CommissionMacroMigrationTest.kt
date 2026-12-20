package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CommissionMacroMigrationTest {
	private fun settings(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

	/** The config as the load reads it from [json]: the stored Auto Miner fields, the rest defaults. */
	private fun loaded(json: String): BridgeConfig = BridgeConfig().apply {
		val stored = settings(json)
		stored.get("autoMinerModuleEnabled")?.let { autoMinerModuleEnabled = it.asBoolean }
		stored.get("autoMinerPreset")?.let { autoMinerPreset = it.asString }
		stored.get("autoMinerLookSpeedPercent")?.let { autoMinerLookSpeedPercent = it.asInt }
		stored.get("autoMinerMaxRuntimeMinutes")?.let { autoMinerMaxRuntimeMinutes = it.asInt }
		stored.get("autoMinerFailsafePlayerRadius")?.let { autoMinerFailsafePlayerRadius = it.asInt }
		stored.get("autoMinerStartProfileId")?.let { autoMinerStartProfileId = it.asString }
		stored.get("autoMinerStatusHudEnabled")?.let { autoMinerStatusHudEnabled = it.asBoolean }
	}

	@Test
	fun `the Commissions preset moves into the Commission Macro with its tuning`() {
		val json = """{"autoMinerModuleEnabled": true, "autoMinerPreset": "commissions", "autoMinerPigeonClaim": false,
			"autoMinerWalkToOre": true, "autoMinerLookSpeedPercent": 140, "autoMinerMaxRuntimeMinutes": 90,
			"autoMinerFailsafePlayerRadius": 24, "autoMinerStartProfileId": "mining", "autoMinerStatusHudEnabled": false}"""
		val config = loaded(json)

		assertTrue(commissionMacroFromLegacy(settings(json), config))

		assertTrue(config.commissionMacroModuleEnabled)
		assertEquals("mining", config.commissionMacroStartProfileId)
		assertFalse(config.commissionMacroPigeonClaim)
		assertEquals(140, config.commissionMacroLookSpeedPercent)
		assertEquals(90, config.commissionMacroMaxRuntimeMinutes)
		assertEquals(24, config.commissionMacroFailsafePlayerRadius)
		assertFalse(config.commissionMacroStatusHudEnabled)
		// The Auto Miner keeps its own copy and falls back to its default preset.
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, config.autoMinerPreset)
		assertEquals(140, config.autoMinerLookSpeedPercent)
	}

	@Test
	fun `another preset copies the tuning but leaves the new module off`() {
		val json = """{"autoMinerModuleEnabled": true, "autoMinerPreset": "mineshaft", "autoMinerLookSpeedPercent": 80}"""
		val config = loaded(json)

		assertTrue(commissionMacroFromLegacy(settings(json), config))

		assertFalse(config.commissionMacroModuleEnabled)
		assertTrue(config.commissionMacroPigeonClaim)
		assertEquals(80, config.commissionMacroLookSpeedPercent)
		assertEquals(AutoMinerOptions.PRESET_MINESHAFT, config.autoMinerPreset)
	}

	@Test
	fun `migrated and fresh configs stay as they are`() {
		val migrated = """{"autoMinerModuleEnabled": true, "autoMinerPreset": "commissions", "commissionMacroModuleEnabled": false}"""
		val config = loaded(migrated)
		assertFalse(commissionMacroFromLegacy(settings(migrated), config))
		assertFalse(config.commissionMacroModuleEnabled)

		val fresh = BridgeConfig()
		assertFalse(commissionMacroFromLegacy(settings("""{"hideonleafHelperEnabled": true}"""), fresh))
		assertEquals(BridgeConfig().commissionMacroLookSpeedPercent, fresh.commissionMacroLookSpeedPercent)
	}
}
