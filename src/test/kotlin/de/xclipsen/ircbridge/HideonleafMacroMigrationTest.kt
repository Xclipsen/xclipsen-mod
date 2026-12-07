package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HideonleafMacroMigrationTest {
	private fun settings(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

	@Test
	fun `the files the migration rewrites are kept once and without the IRC token`(@TempDir configDir: Path) {
		val dir = configDir.resolve("Xclipsen")
		val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
		val playerFile = dir.resolve("players").resolve("$profile.json")
		Files.createDirectories(playerFile.parent)
		Files.writeString(dir.resolve("config.json"), """{"schemaVersion": 2, "hideonleafHelperEnabled": true, "backendAuthToken": "secret-token"}""")
		Files.writeString(playerFile, """{"schemaVersion": 2, "visitorSpokenTo": ["Jacob"]}""")
		val manager = BridgeConfigManager(LoggerFactory.getLogger("hideonleaf-macro-migration-test"), configDir)

		assertTrue(manager.backupBeforeMigration(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP, profile))
		val backup = dir.resolve("backups").resolve(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP)
		val sharedBackup = settings(Files.readString(backup.resolve("config.json")))
		assertFalse(sharedBackup.has("backendAuthToken"))
		assertEquals(true, sharedBackup.get("hideonleafHelperEnabled").asBoolean)
		assertFalse(sharedBackup.has("hideonleafMacroEnabled"))
		assertEquals(Files.readString(playerFile), Files.readString(backup.resolve("players").resolve("$profile.json")))
		assertFalse(Files.exists(dir.resolve("backups").resolve("${BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP}.tmp")))

		// A later run keeps the first copy instead of overwriting it with migrated files.
		Files.writeString(dir.resolve("config.json"), """{"schemaVersion": 2, "hideonleafHelperEnabled": true, "hideonleafMacroEnabled": true}""")
		assertTrue(manager.backupBeforeMigration(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP, profile))
		assertFalse(settings(Files.readString(backup.resolve("config.json"))).has("hideonleafMacroEnabled"))
	}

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
