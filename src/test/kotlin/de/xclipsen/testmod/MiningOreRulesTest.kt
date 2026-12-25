package de.xclipsen.testmod

import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the fake Dwarven Mines lets a player mine and how long it takes (HypixelOres' pure overloads). */
class MiningOreRulesTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val grayWool = Blocks.WOOL.pick(DyeColor.GRAY)
	private val lightBlueWool = Blocks.WOOL.pick(DyeColor.LIGHT_BLUE)
	private val cyanTerracotta = Blocks.DYED_TERRACOTTA.pick(DyeColor.CYAN)

	@Test
	fun `zones and areas by z`() {
		assertEquals("", MiningOreRules.zoneAt(175))
		assertEquals(MiningOreRules.ZONE_BASE_CAMP, MiningOreRules.zoneAt(176))
		assertEquals(MiningOreRules.ZONE_BASE_CAMP, MiningOreRules.zoneAt(207))
		assertEquals(MiningOreRules.ZONE_GLACITE, MiningOreRules.zoneAt(208))
		assertEquals(MiningOreRules.AREA, MiningOreRules.areaAt(300, glaciteAreaInTab = false))
		assertEquals(MiningOreRules.ZONE_GLACITE, MiningOreRules.areaAt(300, glaciteAreaInTab = true))
		assertEquals(MiningOreRules.AREA, MiningOreRules.areaAt(0, glaciteAreaInTab = true))
	}

	@Test
	fun `Mithril and Titanium break everywhere, Glacite ores only in the tunnels`() {
		assertEquals("mithril", MiningOreRules.mineableFamily(grayWool, 0))
		assertEquals("mithril", MiningOreRules.mineableFamily(cyanTerracotta, 300))
		assertEquals("mithril", MiningOreRules.mineableFamily(Blocks.DARK_PRISMARINE, 0))
		assertEquals("titanium", MiningOreRules.mineableFamily(Blocks.POLISHED_DIORITE, 0))
		assertNull(MiningOreRules.mineableFamily(Blocks.PACKED_ICE, 0))
		assertEquals("glacite", MiningOreRules.mineableFamily(Blocks.PACKED_ICE, 300))
		assertEquals("tungsten", MiningOreRules.mineableFamily(Blocks.CLAY, 300))
		assertEquals("umber", MiningOreRules.mineableFamily(Blocks.TERRACOTTA, 300))
		assertNull(MiningOreRules.mineableFamily(Blocks.STONE, 0))
		assertNull(MiningOreRules.mineableFamily(Blocks.INFESTED_STONE, 300))
		assertNull(MiningOreRules.mineableFamily(Blocks.BEDROCK, 0))
		assertNull(MiningOreRules.mineableFamily(Blocks.COAL_ORE, 0))
		// Decoration glass in the Dwarven Mines is no gemstone; in the tunnels it is.
		assertNull(MiningOreRules.mineableFamily(Blocks.STAINED_GLASS.pick(DyeColor.BLUE), 0))
		assertEquals("gemstone:blue", MiningOreRules.mineableFamily(Blocks.STAINED_GLASS.pick(DyeColor.BLUE), 300))
	}

	@Test
	fun `Glacite and gemstones leave air, everything else bedrock`() {
		val glass = Blocks.STAINED_GLASS.pick(DyeColor.BLUE)
		val pane = Blocks.STAINED_GLASS_PANE.pick(DyeColor.RED)
		for (block in listOf(Blocks.PACKED_ICE, glass, pane)) {
			val family = assertNotNull(MiningOreRules.mineableFamily(block, 300))
			assertEquals(Blocks.AIR, MiningOreRules.leftover(family), family)
			assertEquals(MiningOreRules.Regrowth.GLACITE_GEMS, MiningOreRules.regrowth(family), family)
		}
		for (block in listOf(grayWool, Blocks.DARK_PRISMARINE, Blocks.POLISHED_DIORITE, Blocks.TERRACOTTA, Blocks.SMOOTH_RED_SANDSTONE, Blocks.CLAY)) {
			val family = assertNotNull(MiningOreRules.mineableFamily(block, 300))
			assertEquals(Blocks.BEDROCK, MiningOreRules.leftover(family), family)
		}
		assertEquals(MiningOreRules.Regrowth.MITHRIL, MiningOreRules.regrowth("mithril"))
		assertEquals(MiningOreRules.Regrowth.MITHRIL, MiningOreRules.regrowth("titanium"))
		assertEquals(MiningOreRules.Regrowth.UMBER_TUNGSTEN, MiningOreRules.regrowth("umber"))
		assertEquals(MiningOreRules.Regrowth.UMBER_TUNGSTEN, MiningOreRules.regrowth("tungsten"))
	}

	@Test
	fun `an ore grows back only over its own leftover`() {
		assertTrue(MiningOreRules.isMinedOut(Blocks.AIR, Blocks.PACKED_ICE, 300))
		assertTrue(MiningOreRules.isMinedOut(Blocks.BEDROCK, grayWool, 0))
		assertFalse(MiningOreRules.isMinedOut(Blocks.BEDROCK, Blocks.PACKED_ICE, 300))
		assertFalse(MiningOreRules.isMinedOut(Blocks.AIR, grayWool, 0))
		// Somebody placed a block there meanwhile, or it already grew back.
		assertFalse(MiningOreRules.isMinedOut(Blocks.GLASS, Blocks.PACKED_ICE, 300))
		assertFalse(MiningOreRules.isMinedOut(Blocks.PACKED_ICE, Blocks.PACKED_ICE, 300))
		assertFalse(MiningOreRules.isMinedOut(Blocks.AIR, Blocks.STONE, 300))
	}

	@Test
	fun `Mithril tiers for the powder value`() {
		assertEquals(MiningStats.Tier.GRAY, MiningOreRules.mithrilTier(grayWool))
		assertEquals(MiningStats.Tier.GRAY, MiningOreRules.mithrilTier(cyanTerracotta))
		assertEquals(MiningStats.Tier.PRISMARINE, MiningOreRules.mithrilTier(Blocks.PRISMARINE_BRICKS))
		assertEquals(MiningStats.Tier.LIGHT_BLUE, MiningOreRules.mithrilTier(lightBlueWool))
		assertNull(MiningOreRules.mithrilTier(Blocks.POLISHED_DIORITE))
	}

	@Test
	fun `mining ticks follow strength and Mining Speed`() {
		assertEquals(5, MiningOreRules.miningTicks(grayWool, 0, 10, 3000))
		assertEquals(8, MiningOreRules.miningTicks(Blocks.PRISMARINE, 0, 10, 3000))
		assertEquals(15, MiningOreRules.miningTicks(lightBlueWool, 0, 10, 3000))
		assertEquals(20, MiningOreRules.miningTicks(Blocks.POLISHED_DIORITE, 0, 10, 3000))
		assertEquals(56, MiningOreRules.miningTicks(Blocks.CLAY, 300, 10, 3000))
		// Instant above 60× the strength; never under four ticks otherwise.
		assertEquals(1, MiningOreRules.miningTicks(grayWool, 0, 10, 30_001))
		assertEquals(4, MiningOreRules.miningTicks(grayWool, 0, 10, 30_000))
	}

	@Test
	fun `a tool without enough Breaking Power mines nothing`() {
		assertEquals(5, MiningOreRules.miningTicks(grayWool, 0, 4, 3000))
		assertNull(MiningOreRules.miningTicks(Blocks.POLISHED_DIORITE, 0, 4, 3000))
		assertNull(MiningOreRules.miningTicks(Blocks.PACKED_ICE, 300, 8, 3000))
		assertNull(MiningOreRules.miningTicks(grayWool, 0, null, 3000))
	}
}
