package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.ConfigCategory
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.settings.ButtonSetting
import de.xclipsen.ircbridge.settings.ModuleSettingsRegistry
import de.xclipsen.ircbridge.settings.SettingsSearchIndex
import de.xclipsen.ircbridge.settings.SliderSetting
import de.xclipsen.ircbridge.settings.SoundSetting
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Mob Killing's config fields and its settings as the ClickGUI shows them (`settings/SkyBlockSettings.kt`). */
class MobKillingConfigTest {
	init {
		// The registry builds every module's settings; some read block classes, which need the game's registries.
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")

	private fun manager(directory: Path) = BridgeConfigManager(LoggerFactory.getLogger("mob-killing-config-test"), directory)

	/** Every field of the module away from its default. */
	private fun changed() = BridgeConfig().apply {
		mobKillingModuleEnabled = true
		mobKillingRules = mutableListOf(MobKillingRule.named("Thrall", priority = 7).also { it.weaponSlot = 3 }, MobKillingRule.named("Fledgling").also { it.enabled = false })
		mobKillingStartLoadoutSlot = 2
		mobKillingWeaponSlot = 4
		mobKillingHealSlot = 6
		mobKillingHealBelowPercent = 35
		mobKillingBlowgunSlot = 7
		mobKillingWarpWithHealMana = true
		mobKillingWitherImpact = false
		mobKillingBreaksEnabled = false
		mobKillingSlayerEnabled = true
		mobKillingSlayerTier = 5
		mobKillingBossWeaponSlot = 2
		mobKillingMinibossWeaponSlot = 3
		mobKillingSlayerMinPurse = 500_000
		mobKillingHudEnabled = false
		mobKillingAlarmSoundId = "minecraft:block.note_block.bell"
		mobKillingAlarmSoundVolume = 1.5f
		mobKillingAlarmSoundPitch = 0.5f
	}

	/** The module's fields by name; the rules as text. */
	private fun fields(config: BridgeConfig): Map<String, Any?> = BridgeConfig::class.java.fields.filter { it.name.startsWith("mobKilling") }.associate { field ->
		field.name to if (field.name == "mobKillingRules") {
			config.mobKillingRules.map { listOf(it.id, it.enabled, it.name, it.matchMode(), it.entityTypeId, it.armorFilter(), it.armorItemFilter, it.priority, it.weaponSlot) }
		} else {
			field.get(config)
		}
	}

	@Test
	fun `the module is off by default, with its breaks and without a heal item`() {
		val config = BridgeConfig()
		assertFalse(ConfigSection.MOB_KILLING.isEnabled(config))
		assertEquals(ConfigCategory.SKYBLOCK, ConfigSection.MOB_KILLING.category)
		assertTrue(config.mobKillingRules.isEmpty())
		assertEquals(1, config.mobKillingWeaponSlot)
		assertEquals(0, config.mobKillingHealSlot)
		assertEquals(50, config.mobKillingHealBelowPercent)
		assertEquals(0, config.mobKillingBlowgunSlot)
		assertFalse(config.mobKillingWarpWithHealMana)
		assertTrue(config.mobKillingWitherImpact)
		assertTrue(config.mobKillingBreaksEnabled)
		assertFalse(config.mobKillingSlayerEnabled)
		assertEquals(4, config.mobKillingSlayerTier)
		assertEquals(listOf(0, 0, 0), listOf(config.mobKillingBossWeaponSlot, config.mobKillingMinibossWeaponSlot, config.mobKillingSlayerMinPurse))
		ConfigSection.MOB_KILLING.toggle(config)
		assertTrue(config.mobKillingModuleEnabled)
	}

	@Test
	fun `a copy keeps every field and owns its list`() {
		val config = changed().apply { mobKillingStartProfileId = "rift" }
		for ((name, value) in fields(BridgeConfig())) assertTrue(fields(config)[name] != value, "$name is not changed here: add it")
		val copy = config.copy()
		assertEquals(fields(config), fields(copy))
		copy.mobKillingRules[0].priority = 1
		copy.mobKillingRules.removeAt(1)
		assertEquals(7, config.mobKillingRules[0].priority)
		assertEquals(2, config.mobKillingRules.size)
	}

	@Test
	fun `everything comes back from the file, for every account`(@TempDir directory: Path) {
		val manager = manager(directory)
		val config = manager.load(profile)
		val wanted = changed()
		BridgeConfig::class.java.fields.filter { it.name.startsWith("mobKilling") }.forEach { it.set(config, it.get(wanted)) }
		manager.save(config)
		assertEquals(fields(wanted), fields(manager(directory).load(profile)))
		assertEquals(fields(wanted), fields(manager(directory).load(UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435466"))), "a setting, not one account's progress")
	}

	@Test
	fun `normalisation brings every value into range`(@TempDir directory: Path) {
		val config = BridgeConfig().apply {
			mobKillingRules = mutableListOf(MobKillingRule.named("  Thrall ", priority = 99))
			mobKillingStartProfileId = "deleted"
			mobKillingStartLoadoutSlot = 99
			mobKillingWeaponSlot = 0
			mobKillingHealSlot = 12
			mobKillingHealBelowPercent = 100
			mobKillingBlowgunSlot = 10
			mobKillingSlayerTier = 6
			mobKillingBossWeaponSlot = -1
			mobKillingMinibossWeaponSlot = 10
			mobKillingSlayerMinPurse = -5
			mobKillingAlarmSoundId = " block.anvil.land "
			mobKillingAlarmSoundVolume = Float.NaN
			mobKillingAlarmSoundPitch = 9.0f
		}
		val normal = manager(directory).normalize(config)
		assertEquals("Thrall" to MobKillingRule.MAX_PRIORITY, normal.mobKillingRules.single().let { it.name to it.priority })
		assertEquals("", normal.mobKillingStartProfileId)
		assertEquals(0, normal.mobKillingStartLoadoutSlot)
		assertEquals(1, normal.mobKillingWeaponSlot)
		assertEquals(9, normal.mobKillingHealSlot)
		assertEquals(90, normal.mobKillingHealBelowPercent)
		assertEquals(9, normal.mobKillingBlowgunSlot)
		assertEquals(5, normal.mobKillingSlayerTier)
		assertEquals(listOf(0, 9, 0), listOf(normal.mobKillingBossWeaponSlot, normal.mobKillingMinibossWeaponSlot, normal.mobKillingSlayerMinPurse))
		assertEquals("minecraft:block.anvil.land", normal.mobKillingAlarmSoundId)
		assertEquals(1.0f, normal.mobKillingAlarmSoundVolume)
		assertEquals(2.0f, normal.mobKillingAlarmSoundPitch)
	}

	private val module = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.MOB_KILLING))
	private val sliders = module.settings.filterIsInstance<SliderSetting>()

	private fun setting(label: String) = module.settings.single { it.label == label }

	@Test
	fun `the settings of the module`() {
		assertTrue(module.usesTabs)
		assertEquals(listOf("Mobs", "Slayer", "Healing", "Safety"), module.groups.map { it.label })
		assertEquals(
			listOf(
				"Open Mob List", "Weapon", "Wither Impact", "Blowgun", "Start/Stop Key", "Profile on Start", "Loadout on Start", "HUD",
				"Revenant Slayer", "Quest Tier", "Boss Weapon", "Miniboss Weapon", "Minimum Purse",
				"Heal Item", "Heal Below", "Warp With Heal Mana", "Random Breaks", "Alarm Sound",
			),
			module.settings.map { it.label },
		)
		assertIs<ButtonSetting>(setting("Open Mob List"))
		assertIs<SoundSetting>(setting("Alarm Sound"))
	}

	@Test
	fun `the sliders cover what the config allows`(@TempDir directory: Path) {
		val manager = manager(directory)
		assertEquals(listOf("Weapon", "Blowgun", "Quest Tier", "Boss Weapon", "Miniboss Weapon", "Minimum Purse", "Heal Item", "Heal Below"), sliders.map { it.label })
		for (slider in sliders) for (value in listOf(slider.min, slider.max)) {
			val config = BridgeConfig()
			slider.set(config, value)
			assertEquals(value, slider.get(manager.normalize(config)), 1e-9, "${slider.label} at $value")
		}
		val config = BridgeConfig()
		fun text(label: String, value: Double) = sliders.single { it.label == label }.format(value)
		assertEquals("Slot 1", text("Weapon", 1.0))
		assertEquals("None", text("Heal Item", 0.0))
		assertEquals("Slot 6", text("Heal Item", 6.0))
		assertEquals("35 %", text("Heal Below", 35.0))
		assertFalse(setting("Heal Below").isEnabled(config), "without a heal item there is no share")
		assertFalse(setting("Warp With Heal Mana").isEnabled(config), "nor mana for it")
		config.mobKillingHealSlot = 6
		assertTrue(setting("Heal Below").isEnabled(config))
		assertEquals("None", text("Blowgun", 0.0))
		assertFalse(setting("Blowgun").isEnabled(config), "only for Puffs")
		MobTemplate.RIFT_PUFFS.addTo(config.mobKillingRules)
		assertTrue(setting("Blowgun").isEnabled(config))
		assertEquals("Tier IV", text("Quest Tier", 4.0))
		assertEquals("Weapon", text("Boss Weapon", 0.0))
		assertEquals("Slot 3", text("Miniboss Weapon", 3.0))
		assertEquals(listOf("None", "500k coins", "2.5M coins"), listOf(0.0, 500_000.0, 2_500_000.0).map { text("Minimum Purse", it) })
		assertFalse(setting("Quest Tier").isEnabled(config), "only with the slayer")
		config.mobKillingSlayerEnabled = true
		assertTrue(setting("Quest Tier").isEnabled(config))
	}

	@Test
	fun `the search finds the module and its options`() {
		val section = ConfigSection.MOB_KILLING
		val index = SettingsSearchIndex(listOf(SettingsSearchIndex.Module(section, section.label, section.description, SettingsSearchIndex.entriesOf(module))))
		assertTrue(index.filter("mob killing").single().moduleMatches)
		assertTrue(index.filter("splatter").single().moduleMatches)
		assertTrue(index.filter("maddox").single().moduleMatches)
		assertEquals(listOf("Healing › Heal Item"), index.filter("wand").single().settings.map { it.path })
	}
}
