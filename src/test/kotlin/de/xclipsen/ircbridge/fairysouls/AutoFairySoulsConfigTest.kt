package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.ConfigCategory
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.settings.ModuleSettingsRegistry
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The config fields of Auto Fairy Souls and its settings (`settings/SkyBlockSettings.kt`). */
class AutoFairySoulsConfigTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val account = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")

	private fun manager(directory: Path) = BridgeConfigManager(LoggerFactory.getLogger("auto-fairy-souls-config-test"), directory)

	private fun changed() = BridgeConfig().apply {
		autoFairySoulsModuleEnabled = true
		autoFairySoulsStartLoadoutSlot = 2
		autoFairySoulsShowLeftOut = false
		autoFairySoulsHudEnabled = false
		autoFairySoulsBreaksEnabled = false
		autoFairySoulsAlarmSoundId = "minecraft:block.note_block.bell"
		autoFairySoulsAlarmSoundVolume = 1.5f
		autoFairySoulsAlarmSoundPitch = 0.5f
	}

	private val names = BridgeConfig::class.java.fields.filter { it.name.startsWith("autoFairySouls") }

	private fun fields(config: BridgeConfig): Map<String, Any?> = names.associate { it.name to it.get(config) }

	@Test
	fun `the module is off by default, with breaks, HUD and marks on`() {
		val config = BridgeConfig()
		assertFalse(ConfigSection.AUTO_FAIRY_SOULS.isEnabled(config))
		assertEquals(ConfigCategory.SKYBLOCK, ConfigSection.AUTO_FAIRY_SOULS.category)
		assertTrue(config.autoFairySoulsBreaksEnabled && config.autoFairySoulsHudEnabled && config.autoFairySoulsShowLeftOut)
		ConfigSection.AUTO_FAIRY_SOULS.toggle(config)
		assertTrue(config.autoFairySoulsModuleEnabled)
	}

	@Test
	fun `a copy keeps every field`() {
		val config = changed().apply { autoFairySoulsStartProfileId = "hub" }
		for ((name, value) in fields(BridgeConfig())) assertTrue(fields(config)[name] != value, "$name is not changed here: add it")
		assertEquals(fields(config), fields(config.copy()))
	}

	@Test
	fun `everything comes back from the file, for every account`(@TempDir directory: Path) {
		val manager = manager(directory)
		val config = manager.load(account)
		val wanted = changed()
		names.forEach { it.set(config, it.get(wanted)) }
		manager.save(config)
		assertEquals(fields(wanted), fields(manager(directory).load(UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435466"))))
	}

	@Test
	fun `normalisation brings every value into range`(@TempDir directory: Path) {
		val normal = manager(directory).normalize(
			BridgeConfig().apply {
				autoFairySoulsStartProfileId = "deleted"
				autoFairySoulsStartLoadoutSlot = 99
				autoFairySoulsAlarmSoundId = " block.anvil.land "
				autoFairySoulsAlarmSoundVolume = Float.NaN
				autoFairySoulsAlarmSoundPitch = 9.0f
			},
		)
		assertEquals("", normal.autoFairySoulsStartProfileId)
		assertEquals(0, normal.autoFairySoulsStartLoadoutSlot)
		assertEquals("minecraft:block.anvil.land", normal.autoFairySoulsAlarmSoundId)
		assertEquals(1.0f, normal.autoFairySoulsAlarmSoundVolume)
		assertEquals(2.0f, normal.autoFairySoulsAlarmSoundPitch)
	}

	@Test
	fun `the settings are declared`() {
		val labels = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.AUTO_FAIRY_SOULS)).settings.map { it.label }
		assertTrue(labels.containsAll(listOf("Show Left Out Souls", "HUD", "Random Breaks", "Alarm Sound")), "$labels")
	}
}
