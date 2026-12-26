package de.xclipsen.ircbridge.effects

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.campfireSmokeFromLegacy
import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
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

class ParticleLevelsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val smokes = mapOf("minecraft:campfire_cosy_smoke" to 0, "minecraft:campfire_signal_smoke" to 0)

	private fun migrated(json: String): Pair<Boolean, Map<String, Int>> {
		val config = BridgeConfig()
		val changed = campfireSmokeFromLegacy(JsonParser.parseString(json).asJsonObject, config)
		return changed to config.effectLevels.particles.entries
	}

	@Test
	fun `the level decides how often a particle appears`() {
		assertEquals(0, ParticleManagerFeature.copies(0, 0f))
		assertEquals(1, ParticleManagerFeature.copies(100, 0f))
		assertEquals(2, ParticleManagerFeature.copies(200, 0f))
		assertEquals(1, ParticleManagerFeature.copies(30, 0.29f))
		assertEquals(0, ParticleManagerFeature.copies(30, 0.31f))
		assertEquals(2, ParticleManagerFeature.copies(150, 0.49f))
		assertEquals(1, ParticleManagerFeature.copies(150, 0.51f))
	}

	@Test
	fun `a group's level counts once for a particle that only makes others`() {
		val levels = LevelMap().also { it.groups["explosions"] = 50 }
		fun percent(id: String) = ParticleManagerFeature.percent(listOf(levels), id, "explosions")
		assertEquals(50, percent("minecraft:explosion"))
		assertEquals(100, percent("minecraft:explosion_emitter"))
		levels.entries["minecraft:explosion_emitter"] = 30
		assertEquals(30, percent("minecraft:explosion_emitter"))
		levels.entries.clear()
		levels.groups["explosions"] = 0
		assertEquals(0, percent("minecraft:explosion_emitter"))
	}

	@Test
	fun `every particle of the game has a group and every grouped one exists`() {
		val game = BuiltInRegistries.PARTICLE_TYPE.keySet().map { it.toString() }.toSet()
		assertEquals(emptySet(), game - ParticleGroups.grouped)
		assertEquals(setOf(ParticleGroups.BLOCK_HIT, ParticleGroups.BLOCK_BREAK), ParticleGroups.grouped - game)
		assertEquals("Other", ParticleGroups.groupTitle(ParticleGroups.groupOf("somemod:sparkle")))
		assertEquals("Campfire Cosy Smoke", ParticleGroups.title("minecraft:campfire_cosy_smoke"))
	}

	@Test
	fun `hidden campfire smoke becomes a level of 0`() {
		assertEquals(true to smokes, migrated("""{"foragingCleanupModuleEnabled":true,"foragingHideCampfireSmoke":true}"""))
	}

	@Test
	fun `smoke that was shown stays shown`() {
		assertEquals(true to emptyMap(), migrated("""{"foragingCleanupModuleEnabled":false,"foragingHideCampfireSmoke":true}"""))
		assertEquals(true to emptyMap(), migrated("""{"foragingCleanupModuleEnabled":true,"foragingHideCampfireSmoke":false}"""))
		assertEquals(false to emptyMap(), migrated("""{"foragingCleanupModuleEnabled":true}"""))
	}

	@Test
	fun `loading moves the switch once, keeps a backup and writes the files without it`(@TempDir configDir: Path) {
		val dir = configDir.resolve("Xclipsen")
		val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
		Files.createDirectories(dir.resolve("players"))
		val file = dir.resolve("config.json")
		Files.writeString(file, """{"schemaVersion": 2, "foragingCleanupModuleEnabled": true, "foragingHideCampfireSmoke": true}""")
		val config = BridgeConfigManager(LoggerFactory.getLogger("particle-migration-test"), configDir).load(profile)
		assertEquals(smokes, config.effectLevels.particles.entries.toMap())
		assertTrue(config.foragingCleanupModuleEnabled)
		assertFalse(Files.readString(file).contains("foragingHideCampfireSmoke"))
		assertTrue(Files.readString(dir.resolve("backups").resolve(BridgeConfigManager.CAMPFIRE_SMOKE_BACKUP).resolve("config.json")).contains("foragingHideCampfireSmoke"))

		// A level the player changes afterwards stays.
		config.effectLevels.particles.entries.clear()
		val manager = BridgeConfigManager(LoggerFactory.getLogger("particle-migration-test"), configDir)
		manager.load(profile)
		manager.save(config)
		assertTrue(BridgeConfigManager(LoggerFactory.getLogger("particle-migration-test"), configDir).load(profile).effectLevels.isEmpty())
	}
}
