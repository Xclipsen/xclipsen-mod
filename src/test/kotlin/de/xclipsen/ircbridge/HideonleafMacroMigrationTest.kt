package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
	fun `a failed backup reports it, leaves no staging folder and works on the next try`(@TempDir configDir: Path) {
		val dir = configDir.resolve("Xclipsen")
		val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
		Files.createDirectories(dir.resolve("players"))
		Files.writeString(dir.resolve("config.json"), """{"schemaVersion": 2, "hideonleafHelperEnabled": true}""")
		// A file where the backups folder belongs makes the copy fail.
		Files.writeString(dir.resolve("backups"), "")
		val manager = BridgeConfigManager(LoggerFactory.getLogger("hideonleaf-macro-migration-test"), configDir)

		assertFalse(manager.backupBeforeMigration(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP, profile))

		Files.delete(dir.resolve("backups"))
		assertTrue(manager.backupBeforeMigration(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP, profile))
		val backup = dir.resolve("backups").resolve(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP)
		assertEquals(true, settings(Files.readString(backup.resolve("config.json"))).get("hideonleafHelperEnabled").asBoolean)
		assertFalse(Files.exists(dir.resolve("backups").resolve("${BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP}.tmp")))
	}

	@Test
	fun `a staging folder left by an earlier attempt does not end up in the backup`(@TempDir configDir: Path) {
		val dir = configDir.resolve("Xclipsen")
		val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
		Files.createDirectories(dir.resolve("players"))
		Files.writeString(dir.resolve("config.json"), """{"schemaVersion": 2}""")
		val staleFile = dir.resolve("backups").resolve("${BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP}.tmp").resolve("players").resolve("other.json")
		Files.createDirectories(staleFile.parent)
		Files.writeString(staleFile, "{}")
		val manager = BridgeConfigManager(LoggerFactory.getLogger("hideonleaf-macro-migration-test"), configDir)

		assertTrue(manager.backupBeforeMigration(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP, profile))
		val backup = dir.resolve("backups").resolve(BridgeConfigManager.HIDEONLEAF_MACRO_BACKUP)
		assertFalse(Files.exists(backup.resolve("players").resolve("other.json")))
		assertTrue(Files.exists(backup.resolve("config.json")))
	}

	@Test
	fun `a write error inside the JSON writer is the IOException every caller handles`() {
		val diskFull = object : Writer() {
			override fun write(cbuf: CharArray, off: Int, len: Int): Unit = throw IOException("No space left on device")
			override fun flush() {}
			override fun close() {}
		}
		val error = assertFailsWith<IOException> { BridgeConfigManager.writeJson(diskFull, settings("""{"schemaVersion": 2}""")) }
		assertEquals("No space left on device", error.message)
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
