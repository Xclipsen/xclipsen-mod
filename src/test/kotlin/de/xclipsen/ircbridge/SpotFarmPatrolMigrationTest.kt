package de.xclipsen.ircbridge

import com.google.gson.JsonParser
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Look Around" became "Patrol When Idle" (decision 21): a config saved with the old field keeps its choice. */
class SpotFarmPatrolMigrationTest {
	init {
		// Loading normalizes the sound ids against the registries: bootstrap them first (an uninitialized registry would
		// fail every later test of this JVM that touches it).
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")

	private fun manager(configDir: Path, shared: String): BridgeConfigManager {
		val dir = configDir.resolve("Xclipsen")
		Files.createDirectories(dir.resolve("players"))
		Files.writeString(dir.resolve("config.json"), shared)
		Files.writeString(dir.resolve("players").resolve("$profile.json"), """{"schemaVersion": 2}""")
		return BridgeConfigManager(LoggerFactory.getLogger("spotfarm-patrol-migration-test"), configDir)
	}

	@Test
	fun `a config with Look Around off keeps patrolling off and saves the new name`(@TempDir configDir: Path) {
		val manager = manager(configDir, """{"schemaVersion": 2, "spotFarmLookAround": false}""")
		val config = manager.load(profile)
		assertFalse(config.spotFarmPatrolWhenIdle)
		manager.save(config)
		val saved = JsonParser.parseString(Files.readString(configDir.resolve("Xclipsen").resolve("config.json"))).asJsonObject
		assertEquals(false, saved.get("spotFarmPatrolWhenIdle").asBoolean)
		assertFalse(saved.has("spotFarmLookAround"))
		assertFalse(manager.load(profile).spotFarmPatrolWhenIdle, "the saved config reads back the same")
	}

	@Test
	fun `a config without either field patrols by default and the new name wins once written`(@TempDir configDir: Path) {
		assertTrue(manager(configDir.resolve("a"), """{"schemaVersion": 2}""").load(profile).spotFarmPatrolWhenIdle)
		assertTrue(manager(configDir.resolve("b"), """{"schemaVersion": 2, "spotFarmLookAround": true}""").load(profile).spotFarmPatrolWhenIdle)
		assertFalse(manager(configDir.resolve("c"), """{"schemaVersion": 2, "spotFarmPatrolWhenIdle": false}""").load(profile).spotFarmPatrolWhenIdle)
		assertTrue(BridgeConfig().copy().spotFarmPatrolWhenIdle)
		assertFalse(BridgeConfig().also { it.spotFarmPatrolWhenIdle = false }.copy().spotFarmPatrolWhenIdle, "copy() carries it")
	}
}
