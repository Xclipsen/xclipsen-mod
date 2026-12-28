package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory

class CommissionMacroMigrationTest {
	/** The config's sounds are checked against the game's registry. */
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private fun settings(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

	/** The config as the load reads it from [json]: the stored Auto Miner fields, the rest defaults. */
	private fun loaded(json: String): BridgeConfig = BridgeConfig().apply {
		val stored = settings(json)
		stored.get("autoMinerModuleEnabled")?.let { autoMinerModuleEnabled = it.asBoolean }
		stored.get("autoMinerLookSpeedPercent")?.let { autoMinerLookSpeedPercent = it.asInt }
		stored.get("autoMinerMaxRuntimeMinutes")?.let { autoMinerMaxRuntimeMinutes = it.asInt }
		stored.get("autoMinerStartProfileId")?.let { autoMinerStartProfileId = it.asString }
		stored.get("autoMinerStatusHudEnabled")?.let { autoMinerStatusHudEnabled = it.asBoolean }
	}

	@Test
	fun `the Commissions preset moves into the Commission Macro with its tuning`() {
		val json = """{"autoMinerModuleEnabled": true, "autoMinerPreset": "commissions", "autoMinerPigeonClaim": false,
			"autoMinerWalkToOre": true, "autoMinerLookSpeedPercent": 140, "autoMinerMaxRuntimeMinutes": 90,
			"autoMinerStartProfileId": "mining", "autoMinerStatusHudEnabled": false}"""
		val config = loaded(json)

		assertTrue(commissionMacroFromLegacy(settings(json), config))

		assertTrue(config.commissionMacroModuleEnabled)
		assertEquals("mining", config.commissionMacroStartProfileId)
		assertFalse(config.commissionMacroPigeonClaim)
		assertEquals(140, config.commissionMacroLookSpeedPercent)
		assertEquals(90, config.commissionMacroMaxRuntimeMinutes)
		assertFalse(config.commissionMacroStatusHudEnabled)
		// The Auto Miner keeps its own copy and, its Preset gone, works a vein.
		assertTrue(autoMinerVeinFromLegacy(settings(json), config))
		assertFalse(config.autoMinerMineshaftHunting)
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
		// The Mineshaft preset is Mineshaft Hunting now.
		assertTrue(autoMinerVeinFromLegacy(settings(json), config))
		assertTrue(config.autoMinerMineshaftHunting)
	}

	@Test
	fun `the old Targets and Custom Blocks are dropped and a vein config stays as it is`() {
		val targets = """{"autoMinerModuleEnabled": true, "autoMinerTargets": ["umber"], "autoMinerBlockIds": "minecraft:clay"}"""
		val config = loaded(targets)
		assertTrue(autoMinerVeinFromLegacy(settings(targets), config), "rewritten without them, after a backup")
		assertFalse(config.autoMinerMineshaftHunting)

		val vein = """{"autoMinerModuleEnabled": true, "autoMinerMineshaftHunting": false, "commissionMacroModuleEnabled": false}"""
		assertFalse(autoMinerVeinFromLegacy(settings(vein), loaded(vein)))
		assertFalse(autoMinerVeinFromLegacy(settings("{}"), BridgeConfig()))
	}

	@Test
	fun `a config with the removed Player Nearby failsafe still loads`(@TempDir configDir: Path) {
		val file = configDir.resolve("Xclipsen").resolve("config.json")
		Files.createDirectories(file.parent)
		Files.writeString(
			file,
			"""{"autoMinerModuleEnabled": true, "autoMinerFailsafePlayerNearby": true, "autoMinerFailsafePlayerRadius": 24,
				"autoMinerLookSpeedPercent": 140, "commissionMacroModuleEnabled": true, "commissionMacroFailsafePlayerNearby": false,
				"commissionMacroFailsafePlayerRadius": 8, "commissionMacroMaxRuntimeMinutes": 90}""",
		)
		val config = BridgeConfigManager(LoggerFactory.getLogger("commission-macro-migration-test"), configDir)
			.load(UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465"))
		assertTrue(config.autoMinerModuleEnabled)
		assertEquals(140, config.autoMinerLookSpeedPercent)
		assertTrue(config.commissionMacroModuleEnabled)
		assertEquals(90, config.commissionMacroMaxRuntimeMinutes)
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
