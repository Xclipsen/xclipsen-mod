package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.CommissionTracker
import de.xclipsen.ircbridge.HypixelOres
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AutoMinerCommissionsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private fun commission(name: String, percent: Double, done: Boolean = false) =
		CommissionTracker.Commission(
			name, percent, done, null, null,
			Regex("^(Royal Mines|Upper Mines|Lava Springs) ").find(name)?.groupValues?.get(1),
			CommissionTracker.miningFamily(name),
		)

	private val everywhere: (String) -> Boolean = { true }
	private val noGemstones: (String) -> Boolean = { !it.startsWith(HypixelOres.GEMSTONE_PREFIX) }

	@Test
	fun `the most advanced commission with its ore in reach wins`() {
		val list = listOf(commission("Mithril Miner", 20.0), commission("Titanium Everywhere", 60.0), commission("Goblin Slayer", 90.0))
		val both = AutoMinerCommissions.choose(list, "Upper Mines", everywhere, setOf("mithril", "titanium"))
		assertEquals("Titanium Everywhere", assertIs<AutoMinerCommissions.Choice.Work>(both).commission.name)
		val mithrilOnly = AutoMinerCommissions.choose(list, "Upper Mines", everywhere, setOf("mithril"))
		assertEquals("mithril", assertIs<AutoMinerCommissions.Choice.Work>(mithrilOnly).family)
	}

	@Test
	fun `a tie keeps the commission being worked on`() {
		val list = listOf(commission("Mithril Miner", 50.0), commission("Titanium Everywhere", 50.0))
		val choice = AutoMinerCommissions.choose(list, "", everywhere, setOf("mithril", "titanium"), current = "Titanium Everywhere")
		assertEquals("Titanium Everywhere", assertIs<AutoMinerCommissions.Choice.Work>(choice).commission.name)
		val fresh = AutoMinerCommissions.choose(list, "", everywhere, setOf("mithril", "titanium"))
		assertEquals("Mithril Miner", assertIs<AutoMinerCommissions.Choice.Work>(fresh).commission.name)
	}

	@Test
	fun `a zone commission counts only in its zone`() {
		val list = listOf(commission("Royal Mines Titanium", 80.0), commission("Mithril Miner", 10.0))
		val inZone = AutoMinerCommissions.choose(list, "Royal Mines", everywhere, setOf("mithril", "titanium"))
		assertEquals("Royal Mines Titanium", assertIs<AutoMinerCommissions.Choice.Work>(inZone).commission.name)
		val elsewhere = AutoMinerCommissions.choose(list, "Upper Mines", everywhere, setOf("mithril", "titanium"))
		assertEquals("Mithril Miner", assertIs<AutoMinerCommissions.Choice.Work>(elsewhere).commission.name)
		// Only open in another zone: wait (mouse free) for the player to walk there.
		val onlyZone = listOf(commission("Royal Mines Titanium", 80.0))
		val away = AutoMinerCommissions.choose(onlyZone, "Upper Mines", everywhere, setOf("titanium"))
		assertEquals("Royal Mines Titanium", assertIs<AutoMinerCommissions.Choice.Wait>(away).open.single().name)
		assertNull(AutoMinerCommissions.stopReason(onlyZone, "Upper Mines", everywhere))
	}

	@Test
	fun `open commissions without their ore in reach wait`() {
		val list = listOf(commission("Mithril Miner", 20.0), commission("Umber Collector", 30.0))
		val choice = AutoMinerCommissions.choose(list, "", everywhere, setOf("titanium"))
		assertEquals(2, assertIs<AutoMinerCommissions.Choice.Wait>(choice).open.size)
	}

	@Test
	fun `with Walk to Ore, in reach still wins, else the most advanced open commission with a spot is walked to`() {
		val list = listOf(commission("Glacite Collector", 20.0), commission("Umber Collector", 30.0), commission("Tungsten Collector", 30.0))
		val inReach = AutoMinerCommissions.choose(list, "", everywhere, setOf("glacite"), walkable = everywhere)
		assertEquals("Glacite Collector", assertIs<AutoMinerCommissions.Choice.Work>(inReach).commission.name)
		val none = AutoMinerCommissions.choose(list, "", everywhere, emptySet(), walkable = everywhere)
		assertEquals("Umber Collector", assertIs<AutoMinerCommissions.Choice.Work>(none).commission.name)
		val keeps = AutoMinerCommissions.choose(list, "", everywhere, emptySet(), current = "Tungsten Collector", walkable = everywhere)
		assertEquals("Tungsten Collector", assertIs<AutoMinerCommissions.Choice.Work>(keeps).commission.name)
		// No spot found for Umber and Tungsten lately: the walk goes to Glacite instead.
		val noSpot = AutoMinerCommissions.choose(list, "", everywhere, emptySet(), walkable = { it == "glacite" })
		assertEquals("Glacite Collector", assertIs<AutoMinerCommissions.Choice.Work>(noSpot).commission.name)
		assertIs<AutoMinerCommissions.Choice.Wait>(AutoMinerCommissions.choose(list, "", everywhere, emptySet(), walkable = { false }))
	}

	@Test
	fun `fastest first orders by the ticks left, keeps the current one on a near tie, unknown ones last`() {
		val list = listOf(commission("Glacite Collector", 80.0), commission("Umber Collector", 30.0), commission("Tungsten Collector", 50.0))
		// Glacite is far ahead but slow (a far spot); Tungsten is the fastest to finish.
		val ticks = mapOf("Glacite Collector" to 9_000.0, "Umber Collector" to 12_000.0, "Tungsten Collector" to 6_000.0)
		val fastest = AutoMinerCommissions.choose(list, "", everywhere, emptySet(), walkable = everywhere, ticksLeft = { ticks[it.name] })
		assertEquals("Tungsten Collector", assertIs<AutoMinerCommissions.Choice.Work>(fastest).commission.name)
		// In reach still comes first, the fastest among those.
		val reach = AutoMinerCommissions.choose(list, "", everywhere, setOf("glacite", "umber"), walkable = everywhere, ticksLeft = { ticks[it.name] })
		assertEquals("Glacite Collector", assertIs<AutoMinerCommissions.Choice.Work>(reach).commission.name)
		// Within 10 % the commission being worked on stays.
		val near = mapOf("Glacite Collector" to 6_500.0, "Umber Collector" to 12_000.0, "Tungsten Collector" to 6_000.0)
		val kept = AutoMinerCommissions.choose(list, "", everywhere, emptySet(), current = "Glacite Collector", walkable = everywhere, ticksLeft = { near[it.name] })
		assertEquals("Glacite Collector", assertIs<AutoMinerCommissions.Choice.Work>(kept).commission.name)
		// No estimate at all: the most advanced, as before.
		val unknown = AutoMinerCommissions.choose(list, "", everywhere, emptySet(), walkable = everywhere, ticksLeft = { null })
		assertEquals("Glacite Collector", assertIs<AutoMinerCommissions.Choice.Work>(unknown).commission.name)
	}

	@Test
	fun `done commissions are skipped, and all done stops with the claim hint`() {
		val list = listOf(commission("Mithril Miner", 100.0), commission("Titanium Everywhere", 40.0, done = true), commission("Goblin Slayer", 10.0))
		val choice = AutoMinerCommissions.choose(list, "", everywhere, setOf("mithril", "titanium"))
		assertEquals(AutoMinerCommissions.ALL_DONE, assertIs<AutoMinerCommissions.Choice.Stop>(choice).reason)
		assertEquals(AutoMinerCommissions.ALL_DONE, AutoMinerCommissions.stopReason(list, "", everywhere))
	}

	@Test
	fun `no mining commission at all is nothing to work on, gemstones where none grow wait`() {
		val slayers = listOf(commission("Goblin Slayer", 10.0), commission("Hard Stone Miner", 50.0))
		assertEquals(AutoMinerCommissions.NONE_HERE, AutoMinerCommissions.stopReason(slayers, "", everywhere))
		assertEquals(AutoMinerCommissions.NONE_HERE, AutoMinerCommissions.stopReason(emptyList(), "", everywhere))
		// Gemstones where none grow (the Dwarven Mines): wait for the walk into the Glacite Tunnels, never mine them here.
		val gems = listOf(commission("Ruby Gemstone Collector", 10.0))
		assertNull(AutoMinerCommissions.stopReason(gems, "", noGemstones))
		assertIs<AutoMinerCommissions.Choice.Wait>(AutoMinerCommissions.choose(gems, "", noGemstones, setOf("gemstone:red")))
		assertNull(AutoMinerCommissions.stopReason(gems, "", everywhere))
	}

	@Test
	fun `no Pickobulus past a commission's end`() {
		val titanium = CommissionTracker.Commission("Titanium Everywhere", 80.0, false, 10, null, null, "titanium")
		// 2 left, the throw breaks 3: held back for the next commission.
		assertNotNull(AutoMinerCommissions.pickobulusWaste(titanium, 3))
		assertNull(AutoMinerCommissions.pickobulusWaste(titanium, 2))
		val gems = CommissionTracker.Commission("Aquamarine Gemstone Collector", 25.0, false, 2000, null, null, "gemstone:light_blue")
		assertNull(AutoMinerCommissions.pickobulusWaste(gems, 12))
		// Amount unknown: only the percentage tells.
		assertNull(AutoMinerCommissions.pickobulusWaste(commission("Mithril Miner", 60.0), 10))
		assertNotNull(AutoMinerCommissions.pickobulusWaste(commission("Mithril Miner", 95.0), 10))
	}
}
