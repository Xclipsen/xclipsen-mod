package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting.Mode
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoMinerPlanTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val ruby = HypixelOres.GEMSTONE_PREFIX + "red"
	private val manual = AutoMinerPlan.Settings(
		fastest = true, families = setOf("mithril", ruby), blockIds = setOf("minecraft:clay"), useAbility = false,
		mineshaftHunting = false, wishedShaft = "titanium", gourmandFastest = false,
	)

	private fun resolve(
		settings: AutoMinerPlan.Settings,
		island: IslandType? = IslandType.DWARVEN_MINES,
		glacite: Boolean = false,
		gourmand: Boolean = false,
	) = AutoMinerPlan.resolve(settings, island, glacite, gourmand)

	@Test
	fun `Custom keeps the manual settings`() {
		val plan = resolve(manual)
		assertEquals(AutoMinerPlan.Kind.CUSTOM, plan.kind)
		assertEquals(Mode.FASTEST, plan.mode)
		assertEquals(setOf("mithril"), plan.families, "no gemstones outside the Glacite Tunnels")
		assertEquals(setOf("minecraft:clay"), plan.blockIds)
		assertFalse(plan.useAbility)
		assertEquals(setOf("mithril", ruby), resolve(manual, glacite = true).families)
		val hunting = resolve(manual.copy(mineshaftHunting = true), glacite = true)
		assertEquals(AutoMinerPlan.Kind.MINESHAFT, hunting.kind)
		assertEquals("titanium", hunting.wishedShaft)
		assertEquals(AutoMinerPlan.Kind.CUSTOM, resolve(manual.copy(mineshaftHunting = true)).kind, "hunting only in the tunnels")
	}

	@Test
	fun `Mineshaft hunts with every tunnel block and no ability, whatever the manual settings`() {
		val plan = resolve(manual.copy(preset = AutoMinerOptions.PRESET_MINESHAFT, useAbility = true), glacite = true)
		assertEquals(AutoMinerPlan.Kind.MINESHAFT, plan.kind)
		assertEquals(Mode.MINESHAFT, plan.mode)
		assertEquals(AutoMinerTargets.TUNNEL_FAMILIES, plan.families)
		assertTrue(plan.blockIds.isEmpty())
		assertEquals("titanium", plan.wishedShaft)
		assertFalse(plan.useAbility)
		assertTrue(plan.huntsMineshafts)
	}

	@Test
	fun `the Commission Macro mines only the commission's ore, fastest`() {
		val plan = AutoMinerPlan.commission("titanium", IslandType.DWARVEN_MINES, glacite = false, useAbility = true)
		assertEquals(AutoMinerPlan.Kind.COMMISSIONS, plan.kind)
		assertEquals(Mode.FASTEST, plan.mode)
		assertEquals(setOf("titanium"), plan.families)
		assertTrue(plan.blockIds.isEmpty())
		assertTrue(plan.useAbility)
		assertFalse(plan.huntsMineshafts)
		assertFalse(AutoMinerPlan.commission("titanium", IslandType.DWARVEN_MINES, glacite = false, useAbility = false).useAbility)
		assertTrue(AutoMinerPlan.commission(null, IslandType.DWARVEN_MINES, glacite = true, useAbility = true).families.isEmpty(), "no commission chosen: no targets")
		assertTrue(AutoMinerPlan.commission(ruby, IslandType.DWARVEN_MINES, glacite = false, useAbility = true).families.isEmpty(), "no gemstones outside the tunnels")
		assertEquals(setOf(ruby), AutoMinerPlan.commission(ruby, IslandType.DWARVEN_MINES, glacite = true, useAbility = true).families)
	}

	@Test
	fun `the Mithril Gourmand wins in every preset on the Dwarven Mines`() {
		for (preset in AutoMinerOptions.PRESETS) for (glacite in listOf(false, true)) for (useAbility in listOf(false, true)) {
			val settings = manual.copy(preset = preset, useAbility = useAbility, mineshaftHunting = true)
			val plan = resolve(settings, glacite = glacite, gourmand = true)
			val case = "$preset glacite=$glacite useAbility=$useAbility"
			assertEquals(AutoMinerPlan.Kind.GOURMAND, plan.kind, case)
			assertEquals(setOf("mithril"), plan.families, case)
			assertEquals(setOf("titanium"), plan.fallbackFamilies, "$case: Titanium only while no Mithril can be mined")
			assertEquals(Mode.BEST, plan.mode, case)
			// la (2026-12-20): Pickobulus during the Gourmand, whatever the preset and Use Pickaxe Ability.
			assertTrue(plan.useAbility, "$case: the ability during the Gourmand")
			assertFalse(plan.huntsMineshafts, case)
		}
		assertEquals(Mode.FASTEST, resolve(manual.copy(gourmandFastest = true), gourmand = true).mode)
		assertEquals(AutoMinerPlan.Kind.CUSTOM, resolve(manual, island = IslandType.CRYSTAL_HOLLOWS, gourmand = true).kind)
		// Mineshaft hunting keeps the ability off once the Gourmand is over, and has no fallback.
		val hunting = resolve(manual.copy(preset = AutoMinerOptions.PRESET_MINESHAFT, useAbility = true), glacite = true)
		assertFalse(hunting.useAbility)
		assertTrue(hunting.fallbackFamilies.isEmpty())
	}

	@Test
	fun `presets are normalized and stored`() {
		assertEquals(AutoMinerOptions.PRESET_MINESHAFT, AutoMinerOptions.normalizePreset(" Mineshaft "))
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, AutoMinerOptions.normalizePreset("COMMISSIONS"), "the old Commissions preset is the Commission Macro now")
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, AutoMinerOptions.normalizePreset("stationary"))
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, AutoMinerOptions.normalizePreset(null))
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, BridgeConfig().autoMinerPreset)
		val config = BridgeConfig().apply { autoMinerPreset = "Mineshaft" }
		AutoMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.PRESET_MINESHAFT, config.autoMinerPreset)
		assertEquals(AutoMinerOptions.PRESET_MINESHAFT, config.copy().autoMinerPreset)
		config.autoMinerPreset = AutoMinerOptions.LEGACY_PRESET_COMMISSIONS
		AutoMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, config.autoMinerPreset)
		assertEquals("Mineshaft", AutoMinerOptions.presetLabel(AutoMinerOptions.PRESET_MINESHAFT))
	}

	@Test
	fun `the Mineshaft preset hunts mineshafts, Custom only with its toggle`() {
		try {
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerPreset = AutoMinerOptions.PRESET_MINESHAFT; autoMinerMineshaftHunting = false })
			assertTrue(AutoMinerOptions.huntsMineshafts)
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerPreset = AutoMinerOptions.PRESET_CUSTOM; autoMinerMineshaftHunting = false })
			assertFalse(AutoMinerOptions.huntsMineshafts)
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerPreset = AutoMinerOptions.PRESET_CUSTOM; autoMinerMineshaftHunting = true })
			assertTrue(AutoMinerOptions.huntsMineshafts)
		} finally {
			AutoMinerOptions.apply(BridgeConfig())
		}
	}
}
