package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigCategory
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.settings.ButtonSetting
import de.xclipsen.ircbridge.settings.DropdownSetting
import de.xclipsen.ircbridge.settings.ModuleSettingsRegistry
import de.xclipsen.ircbridge.settings.Setting
import de.xclipsen.ircbridge.settings.SettingsSearchIndex
import de.xclipsen.ircbridge.settings.SliderSetting
import de.xclipsen.ircbridge.settings.SoundSetting
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.ToggleSetting
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The Spot Farming module as declared for the ClickGUI in `settings/SkyBlockSettings.kt`. */
class SpotFarmSettingsTest {
	init {
		// The registry builds every module's settings; some read block classes, which need a bootstrapped registry.
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val module = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.SPOT_FARMING))
	private val sound = module.settings.filterIsInstance<SoundSetting>().single()

	/** Every slider of the module, the alert sound's volume and pitch included. */
	private val sliders: List<SliderSetting> = module.settings.filterIsInstance<SliderSetting>() + sound.volume + sound.pitch

	private fun slider(label: String): SliderSetting = sliders.single { it.label == label }

	private fun setting(label: String): Setting = module.settings.single { it.label == label }

	@Test
	fun `the module declares every option of the classic panel and the slayer in four tabs`() {
		assertEquals(ConfigCategory.SKYBLOCK, ConfigSection.SPOT_FARMING.category)
		val config = BridgeConfig()
		assertFalse(ConfigSection.SPOT_FARMING.isEnabled(config), "off by default")
		ConfigSection.SPOT_FARMING.toggle(config)
		assertTrue(config.spotFarmEnabled, "the module switch is spotFarmEnabled")
		assertTrue(module.usesTabs)
		// The slayer closes the Combat tab: five tabs would cut the labels short in the detail column.
		assertEquals(listOf("Farming", "Combat", "Behaviour", "Safety"), module.groups.map { it.label })
		assertEquals(
			listOf(
				"Open editor", "Auto Warp to Spot Island", "Return to Spot", "Patrol When Idle", "Teleport Shortcuts", "Teleport From", "Mana Reserve",
				"Profit HUD", "Sell Offer Prices", "Show Area, Target, Path",
				"Weapon Slot", "Click", "Required Item", "Min CPS", "Max CPS", "Attack Range", "Skip Others' Mobs",
				"Revenant Slayer", "Quest Tier", "Miniboss Weapon", "Minimum Purse",
				"Look Speed", "Variation", "Random Breaks", "Break Interval Min", "Break Interval Max", "Break Length Min", "Break Length Max",
				"Max Runtime", "Kill Limit", "Lobby Hop When Crowded", "Crowd Size", "Crowd Time", "Stop on Nearby Player", "Nearby For",
				"Failsafe Alert", "Alert Sound", "Play Sound",
			),
			module.settings.map { it.label },
		)
		assertIs<ButtonSetting>(setting("Open editor"))
		assertIs<ButtonSetting>(setting("Play Sound"))
		assertIs<DropdownSetting<*>>(setting("Click"))
		assertEquals(13, module.settings.count { it is ToggleSetting })
		assertEquals(22, sliders.size, "20 sliders plus the alert's volume and pitch")
		val requiredItem = assertIs<TextSetting>(setting("Required Item"))
		assertEquals(SpotFarmOptions.MAX_REQUIRED_ITEM_LENGTH, requiredItem.maxLength)
		assertEquals("any item", requiredItem.placeholder)
	}

	@Test
	fun `every slider reads the defaults on its steps and keeps them through normalization`() {
		val config = BridgeConfig()
		for (slider in sliders) {
			val value = slider.get(config)
			assertTrue(value in slider.min..slider.max, "${slider.label} default $value in ${slider.min}..${slider.max}")
			assertEquals(value, slider.snap(value), 1e-9, "${slider.label} default $value is on a step")
			slider.set(config, value)
		}
		val normalized = config.copy().also(SpotFarmOptions::clampValues)
		for (slider in sliders) assertEquals(slider.get(normalized), slider.get(config), 1e-9, "${slider.label} survives normalization")
		assertEquals(3.0, slider("Attack Range").get(config), 1e-9)
		assertEquals(1.0, sound.volume.get(config), 1e-9)
	}

	@Test
	fun `values snap to the step and the ends of the range stay reachable`() {
		val breakLength = slider("Break Length Min")
		assertEquals(1.0, breakLength.snap(2.0), "the minimum of a stepped range")
		assertEquals(5.0, breakLength.snap(3.0))
		assertEquals(SpotFarmOptions.MAX_BREAK_SECONDS.toDouble(), breakLength.snap(9_999.0))
		val mana = slider("Mana Reserve")
		assertEquals(150.0, mana.snap(170.0))
		assertEquals(0.0, mana.valueAt(0.0))
		assertEquals(SpotFarmOptions.MAX_MANA_RESERVE.toDouble(), mana.valueAt(1.0))
		assertEquals(sound.pitch.min, sound.pitch.valueAt(-1.0), "progress is clamped")
		assertEquals(SpotFarmOptions.MAX_TELEPORT_MIN_DISTANCE.toDouble(), slider("Teleport From").valueAt(2.0))
	}

	@Test
	fun `arrow keys step and stop at the ends`() {
		val config = BridgeConfig()
		val mana = slider("Mana Reserve")
		mana.stepBy(config, 1)
		assertEquals(50, config.spotFarmManaReserve)
		mana.stepBy(config, -1)
		mana.stepBy(config, -1)
		assertEquals(0, config.spotFarmManaReserve)
		slider("Attack Range").stepBy(config, 1)
		assertEquals(3.1, config.spotFarmAttackRange, "stored to one decimal")
		config.spotFarmWeaponSlot = 9
		slider("Weapon Slot").stepBy(config, 1)
		assertEquals(9, config.spotFarmWeaponSlot)
		sound.pitch.setProgress(config, (0.35 - SoundSetting.MIN_PITCH) / (SoundSetting.MAX_PITCH - SoundSetting.MIN_PITCH))
		assertEquals(0.35f, config.spotFarmFailsafeAlertSoundPitch)
	}

	@Test
	fun `paired minimum and maximum sliders push each other`() {
		val config = BridgeConfig()
		slider("Min CPS").set(config, 15.0)
		assertEquals(15, config.spotFarmMinCps)
		assertEquals(15, config.spotFarmMaxCps)
		slider("Max CPS").set(config, 4.0)
		assertEquals(4, config.spotFarmMinCps)
		slider("Break Interval Max").set(config, 10.0)
		assertEquals(10, config.spotFarmBreakEveryMinMinutes)
		slider("Break Length Min").set(config, 300.0)
		assertEquals(300, config.spotFarmBreakMaxSeconds)
	}

	@Test
	fun `options follow the switches they belong to`() {
		val config = BridgeConfig()
		assertTrue(slider("Teleport From").isEnabled(config), "Teleport Shortcuts is on by default")
		config.spotFarmTeleports = false
		assertFalse(slider("Teleport From").isEnabled(config))
		assertFalse(slider("Mana Reserve").isEnabled(config))
		assertFalse(slider("Crowd Size").isEnabled(config), "Lobby Hop is off by default")
		assertFalse(slider("Crowd Time").isEnabled(config))
		assertFalse(slider("Nearby For").isEnabled(config), "Stop on Nearby Player is off by default")
		assertTrue(slider("Break Interval Min").isEnabled(config), "Random Breaks is on by default")
		config.spotFarmBreaksEnabled = false
		assertFalse(slider("Break Length Max").isEnabled(config))
		assertTrue(setting("Play Sound").isEnabled(config))
		config.spotFarmFailsafeAlertEnabled = false
		assertFalse(sound.isEnabled(config))
		assertFalse(sound.volume.isEnabled(config))
		assertFalse(setting("Play Sound").isEnabled(config))
		assertTrue(setting("Sell Offer Prices").isEnabled(config))
		config.spotFarmHudEnabled = false
		assertFalse(setting("Sell Offer Prices").isEnabled(config))
		assertTrue(slider("Weapon Slot").isEnabled(config))
		assertTrue(slider("Attack Range").isEnabled(config))
	}

	@Test
	fun `values read with their unit`() {
		val config = BridgeConfig()
		fun text(label: String, value: Double): String = slider(label).valueText(config, value)
		assertEquals("Slot 1", text("Weapon Slot", 1.0))
		assertEquals("None", text("Mana Reserve", 0.0))
		assertEquals("250 mana", text("Mana Reserve", 250.0))
		assertEquals("Off", text("Kill Limit", 0.0))
		assertEquals("10 blocks", text("Teleport From", 10.0))
		assertEquals("4.5 (melee 3.0)", text("Attack Range", 4.5), "a left click reaches 3 blocks")
		assertEquals("3.0 blocks", text("Attack Range", 3.0))
		val range = slider("Attack Range")
		val leftClickKey = range.formatKey(config)
		config.spotFarmAttackMode = SpotFarmAttackMode.RIGHT_CLICK
		assertNotEquals(leftClickKey, range.formatKey(config), "the label is formatted again when the click changes")
		assertEquals("4.5 blocks", text("Attack Range", 4.5))
		assertEquals("0.35", sound.pitch.valueText(config, 0.35))
		assertEquals("1 player", text("Crowd Size", 1.0))
		assertEquals("3 players", text("Crowd Size", 3.0))
		assertEquals("90 min", text("Max Runtime", 90.0))
	}

	@Test
	fun `the click cycles its modes and the required item is cleaned on save`() {
		val config = BridgeConfig()
		val click = assertIs<DropdownSetting<*>>(setting("Click"))
		config.spotFarmAttackMode = null
		assertEquals(SpotFarmAttackMode.LEFT_CLICK, click.get(config), "a config without the field reads as left click")
		click.cycle(config, 1)
		assertEquals(SpotFarmAttackMode.RIGHT_CLICK, config.spotFarmAttackMode)
		click.cycle(config, 1)
		assertEquals(SpotFarmAttackMode.LEFT_CLICK, config.spotFarmAttackMode)
		assertIs<TextSetting>(setting("Required Item")).set(config, "  Aspect of the \u0007Dragons  ")
		SpotFarmOptions.clampValues(config)
		assertEquals("Aspect of the Dragons", config.spotFarmRequiredItem)
	}

	@Test
	fun `the settings search finds the options with their tab`() {
		val section = ConfigSection.SPOT_FARMING
		val index = SettingsSearchIndex(listOf(SettingsSearchIndex.Module(section, section.label, section.description, SettingsSearchIndex.entriesOf(module))))
		assertEquals(listOf("Farming › Teleport From"), index.filter("teleport from").single().settings.map { it.path })
		assertEquals(listOf("Safety › Alert Sound"), index.filter("alert sound").single().settings.map { it.path })
		assertEquals(listOf("Farming › Open editor"), index.filter("freecam").single().settings.map { it.path }, "the editor is found by what it edits")
		assertTrue(index.filter("spot farming").single().moduleMatches)
	}
}
