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
		commissionFamily: String? = null,
	) = AutoMinerPlan.resolve(settings, island, glacite, gourmand, commissionFamily)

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
	fun `Commissions mine only the commission's ore, fastest, with the ability`() {
		val settings = manual.copy(preset = AutoMinerOptions.PRESET_COMMISSIONS)
		val plan = resolve(settings, commissionFamily = "titanium")
		assertEquals(AutoMinerPlan.Kind.COMMISSIONS, plan.kind)
		assertEquals(Mode.FASTEST, plan.mode)
		assertEquals(setOf("titanium"), plan.families)
		assertTrue(plan.blockIds.isEmpty())
		assertTrue(plan.useAbility)
		assertFalse(plan.huntsMineshafts)
		assertTrue(resolve(settings).families.isEmpty(), "no commission chosen: no targets")
		assertTrue(resolve(settings, commissionFamily = ruby).families.isEmpty(), "no gemstones outside the tunnels")
		assertEquals(setOf(ruby), resolve(settings, glacite = true, commissionFamily = ruby).families)
	}

	@Test
	fun `the Mithril Gourmand wins in every preset on the Dwarven Mines`() {
		for (preset in AutoMinerOptions.PRESETS) for (glacite in listOf(false, true)) for (useAbility in listOf(false, true)) {
			val settings = manual.copy(preset = preset, useAbility = useAbility, mineshaftHunting = true)
			val plan = resolve(settings, glacite = glacite, gourmand = true, commissionFamily = "titanium")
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
		assertEquals(AutoMinerOptions.PRESET_COMMISSIONS, AutoMinerOptions.normalizePreset("COMMISSIONS"))
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, AutoMinerOptions.normalizePreset("stationary"))
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, AutoMinerOptions.normalizePreset(null))
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, BridgeConfig().autoMinerPreset)
		val config = BridgeConfig().apply { autoMinerPreset = "Commissions" }
		AutoMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.PRESET_COMMISSIONS, config.autoMinerPreset)
		assertEquals(AutoMinerOptions.PRESET_COMMISSIONS, config.copy().autoMinerPreset)
		config.autoMinerPreset = "nonsense"
		AutoMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.PRESET_CUSTOM, config.autoMinerPreset)
		assertEquals("Commissions", AutoMinerOptions.presetLabel(AutoMinerOptions.PRESET_COMMISSIONS))
	}

	@Test
	fun `the Mineshaft preset hunts mineshafts, Custom only with its toggle`() {
		try {
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerPreset = AutoMinerOptions.PRESET_MINESHAFT; autoMinerMineshaftHunting = false })
			assertTrue(AutoMinerOptions.huntsMineshafts)
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerPreset = AutoMinerOptions.PRESET_COMMISSIONS; autoMinerMineshaftHunting = true })
			assertFalse(AutoMinerOptions.huntsMineshafts)
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerPreset = AutoMinerOptions.PRESET_CUSTOM; autoMinerMineshaftHunting = true })
			assertTrue(AutoMinerOptions.huntsMineshafts)
		} finally {
			AutoMinerOptions.apply(BridgeConfig())
		}
	}
}
