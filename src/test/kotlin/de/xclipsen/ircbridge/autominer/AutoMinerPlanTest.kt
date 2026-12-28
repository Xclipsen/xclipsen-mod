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
	private val settings = AutoMinerPlan.Settings(
		fastest = true, useAbility = false, mineshaftHunting = false, wishedShaft = "titanium", gourmandFastest = false,
	)
	private val mithrilVein = AutoMinerTargets.MITHRIL_VEIN

	private fun resolve(
		settings: AutoMinerPlan.Settings,
		island: IslandType? = IslandType.DWARVEN_MINES,
		glacite: Boolean = false,
		gourmand: Boolean = false,
		vein: Set<String> = mithrilVein,
	) = AutoMinerPlan.resolve(settings, island, glacite, gourmand, vein)

	@Test
	fun `the vein is mined in the Mode with Use Pickaxe Ability`() {
		val plan = resolve(settings)
		assertEquals(AutoMinerPlan.Kind.VEIN, plan.kind)
		assertEquals(Mode.FASTEST, plan.mode)
		assertEquals(mithrilVein, plan.families)
		assertTrue(plan.fallbackFamilies.isEmpty())
		assertFalse(plan.useAbility)
		assertTrue(resolve(settings.copy(useAbility = true)).useAbility)
		assertEquals(Mode.BEST, resolve(settings.copy(fastest = false)).mode)
		assertTrue(resolve(settings, vein = setOf(ruby)).families.isEmpty(), "no gemstones outside the Glacite Tunnels")
		assertEquals(setOf(ruby), resolve(settings, glacite = true, vein = setOf(ruby)).families)
		assertTrue(resolve(settings, vein = emptySet()).families.isEmpty(), "no vein chosen yet: no targets")
	}

	@Test
	fun `Mineshaft Hunting hunts in the Glacite Tunnels with every tunnel block and no ability`() {
		val hunting = settings.copy(mineshaftHunting = true, useAbility = true)
		val plan = resolve(hunting, glacite = true)
		assertEquals(AutoMinerPlan.Kind.MINESHAFT, plan.kind)
		assertEquals(Mode.MINESHAFT, plan.mode)
		assertEquals(AutoMinerTargets.TUNNEL_FAMILIES, plan.families)
		assertEquals("titanium", plan.wishedShaft)
		assertFalse(plan.useAbility, "la: Mineshaft hunting never throws Pickobulus")
		assertTrue(plan.huntsMineshafts)
		assertTrue(plan.fallbackFamilies.isEmpty())
		val outside = resolve(hunting)
		assertEquals(AutoMinerPlan.Kind.VEIN, outside.kind, "hunting only in the tunnels: the vein elsewhere")
		assertTrue(outside.useAbility)
		assertFalse(outside.huntsMineshafts)
	}

	@Test
	fun `the vein is the crosshair's ore, else the most common in reach, Mithril with its Titanium`() {
		assertEquals(mithrilVein, AutoMinerTargets.veinOf("mithril", mapOf("umber" to 40)))
		assertEquals(mithrilVein, AutoMinerTargets.veinOf("titanium", emptyMap()), "a Titanium block belongs to a Mithril vein")
		assertEquals(setOf("umber"), AutoMinerTargets.veinOf("umber", mapOf("mithril" to 40)))
		assertEquals(setOf("tungsten"), AutoMinerTargets.veinOf(null, mapOf("mithril" to 3, "tungsten" to 7, "umber" to 5)))
		assertEquals(mithrilVein, AutoMinerTargets.veinOf(null, mapOf("mithril" to 4, "titanium" to 4, "tungsten" to 7)), "Titanium counts for the Mithril vein")
		assertEquals(setOf("glacite"), AutoMinerTargets.veinOf(null, mapOf("umber" to 5, "glacite" to 5)), "a tie goes to the first by name")
		assertEquals(null, AutoMinerTargets.veinOf(null, emptyMap()))
		assertEquals(null, AutoMinerTargets.veinOf(null, mapOf("umber" to 0)))
		assertEquals("mithril+titanium", AutoMinerTargets.veinLabel(mithrilVein))
		assertTrue(ruby in AutoMinerTargets.VEIN_FAMILIES)
		assertTrue("pure_iron" in AutoMinerTargets.VEIN_FAMILIES)
		assertTrue("obsidian" in AutoMinerTargets.VEIN_FAMILIES)
	}

	@Test
	fun `the Commission Macro mines only the commission's ore, fastest`() {
		val plan = AutoMinerPlan.commission("titanium", IslandType.DWARVEN_MINES, glacite = false, useAbility = true)
		assertEquals(AutoMinerPlan.Kind.COMMISSIONS, plan.kind)
		assertEquals(Mode.FASTEST, plan.mode)
		assertEquals(setOf("titanium"), plan.families)
		assertTrue(plan.useAbility)
		assertFalse(plan.huntsMineshafts)
		assertFalse(AutoMinerPlan.commission("titanium", IslandType.DWARVEN_MINES, glacite = false, useAbility = false).useAbility)
		assertTrue(AutoMinerPlan.commission(null, IslandType.DWARVEN_MINES, glacite = true, useAbility = true).families.isEmpty(), "no commission chosen: no targets")
		assertTrue(AutoMinerPlan.commission(ruby, IslandType.DWARVEN_MINES, glacite = false, useAbility = true).families.isEmpty(), "no gemstones outside the tunnels")
		assertEquals(setOf(ruby), AutoMinerPlan.commission(ruby, IslandType.DWARVEN_MINES, glacite = true, useAbility = true).families)
	}

	@Test
	fun `the Mithril Gourmand wins over the vein and Mineshaft Hunting on the Dwarven Mines`() {
		for (hunting in listOf(false, true)) for (glacite in listOf(false, true)) for (useAbility in listOf(false, true)) {
			val plan = resolve(settings.copy(useAbility = useAbility, mineshaftHunting = hunting), glacite = glacite, gourmand = true, vein = setOf("umber"))
			val case = "hunting=$hunting glacite=$glacite useAbility=$useAbility"
			assertEquals(AutoMinerPlan.Kind.GOURMAND, plan.kind, case)
			assertEquals(setOf("mithril"), plan.families, case)
			assertEquals(setOf("titanium"), plan.fallbackFamilies, "$case: Titanium only while no Mithril can be mined")
			assertEquals(Mode.BEST, plan.mode, case)
			// la (2026-12-20): Pickobulus during the Gourmand, whatever Use Pickaxe Ability says.
			assertTrue(plan.useAbility, "$case: the ability during the Gourmand")
			assertFalse(plan.huntsMineshafts, case)
		}
		assertEquals(Mode.FASTEST, resolve(settings.copy(gourmandFastest = true), gourmand = true).mode)
		assertEquals(AutoMinerPlan.Kind.VEIN, resolve(settings, island = IslandType.CRYSTAL_HOLLOWS, gourmand = true).kind)
	}

	@Test
	fun `the Route Miner mines the ore of its spot in the Glacite Tunnels, nothing on the way`() {
		val plan = AutoMinerPlan.route(setOf(ruby), IslandType.DWARVEN_MINES, glacite = true, useAbility = true)
		assertEquals(AutoMinerPlan.Kind.ROUTE, plan.kind)
		assertEquals(Mode.FASTEST, plan.mode)
		assertEquals(setOf(ruby), plan.families)
		assertTrue(plan.useAbility)
		assertTrue(AutoMinerPlan.route(emptySet(), IslandType.DWARVEN_MINES, glacite = true, useAbility = true).families.isEmpty())
	}

	@Test
	fun `Mineshaft Hunting is the only hunting switch`() {
		try {
			AutoMinerOptions.apply(BridgeConfig().apply { autoMinerMineshaftHunting = true; autoMinerUseAbility = true })
			assertTrue(AutoMinerOptions.planSettings().mineshaftHunting)
			AutoMinerOptions.apply(BridgeConfig())
			assertFalse(AutoMinerOptions.planSettings().mineshaftHunting)
		} finally {
			AutoMinerOptions.apply(BridgeConfig())
		}
	}
}
