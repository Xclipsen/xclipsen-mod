package de.xclipsen.ircbridge.autominer.walk

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [GlaciteSpots]: the bundled spot list per Glacite Tunnels ore, its parser and the far-trip pick. */
class GlaciteSpotsTest {
	@Test
	fun `the bundled list has spots of every tunnels ore inside the tunnels`() {
		val list = GlaciteSpots.list()
		assertEquals(ORES, list.spots.keys.toList())
		for ((family, spots) in list.spots) {
			assertTrue(spots.size >= 9, "$family has ${spots.size} spots")
			assertEquals(spots.size, spots.distinctBy { it.cell }.size, "$family has a spot twice")
			assertEquals(spots.sortedByDescending { it.blocks }, spots, "$family: best first")
			for (spot in spots) {
				// The Glacite Tunnels start south of the Base Camp (z 208 on) and end below the houses (y 176 on).
				assertTrue(BlockPos.getZ(spot.cell) >= 208 && BlockPos.getY(spot.cell) in 100..175, "$family spot ${BlockPos.of(spot.cell)} is outside the tunnels")
				assertTrue(spot.blocks >= 8, "$family spot ${BlockPos.of(spot.cell)} has ${spot.blocks} blocks")
			}
		}
	}

	@Test
	fun `ways lead from every bundled spot to every other`() {
		val list = GlaciteSpots.list()
		val spots = list.spots.values.flatten()
		assertEquals(spots.indices.toList(), spots.map { it.index })
		val walk = list.walkFrom(spots.first())
		assertEquals(spots.size, walk.size)
		// The tunnels are about 200 blocks wide and 250 long.
		assertTrue(walk.all { it < 700 }, "longest way ${walk.max()}")
	}

	@Test
	fun `parse reads the spots and ways and refuses bad entries`() {
		val parsed = GlaciteSpots.parse("""{"spots":{"umber":[[10,140,300,12],[-5,130,250,4]],"glacite":[[0,120,260,90]]},"ways":[[0,1,60],[1,2,15],[0,2,80]]}""")
		val umber = assertNotNull(parsed.spots["umber"])
		assertEquals(2, umber.size)
		assertEquals(BlockPos.asLong(10, 140, 300), umber[0].cell)
		assertEquals(12, umber[0].blocks)
		val glacite = parsed.spots.getValue("glacite").single()
		// The own way (80) is longer than the one over the second spot, in both directions.
		assertContentEquals(doubleArrayOf(0.0, 60.0, 75.0), parsed.walkFrom(umber[0]))
		assertContentEquals(doubleArrayOf(75.0, 15.0, 0.0), parsed.walkFrom(glacite))
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"umber":[[1,2,3]]},"ways":[]}""") }
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"umber":[[1,999,3,4]]},"ways":[]}""") }
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"bad family!":[]},"ways":[]}""") }
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"umber":[[1,130,300,4]]},"ways":[[0,1,5]]}""") }
	}

	@Test
	fun `best weighs ores against the way there and leaves out near and skipped spots`() {
		val list = GlaciteSpots.list()
		val first = list.spots.getValue("umber").first()
		val x = BlockPos.getX(first.cell) + 0.5
		val y = BlockPos.getY(first.cell).toDouble()
		val z = BlockPos.getZ(first.cell) + 0.5
		// Standing on the best one, it is the pick (no way to go), unless it lies within the minimum distance.
		val here = assertNotNull(list.best(listOf("umber"), x, y, z, 5.0, 10.0, 0.0) { false })
		assertEquals(first.cell, here.spot.cell)
		assertEquals(0.0, here.way)
		val away = assertNotNull(list.best(listOf("umber"), x, y, z, 5.0, 10.0, 48.0) { false })
		assertTrue(away.spot.distanceTo(x, y, z) >= 48.0)
		assertNull(list.best(listOf("umber"), x, y, z, 5.0, 10.0, 0.0) { true })
		assertNull(list.best(listOf("mithril"), x, y, z, 5.0, 10.0, 0.0) { false })
	}

	@Test
	fun `best takes the shorter way, not the shorter distance`() {
		// Glacite nearby; one Umber spot 30 blocks off behind a wall (300 to walk), the other 60 off on an open way.
		val list = GlaciteSpots.parse("""{"spots":{"glacite":[[0,130,300,50]],"umber":[[30,130,300,50],[-60,130,300,50]]},"ways":[[0,1,300],[0,2,70]]}""")
		val pick = assertNotNull(list.best(listOf("umber"), 0.5, 130.0, 310.5, 5.0, 10.0, 0.0) { false })
		assertEquals(BlockPos.asLong(-60, 130, 300), pick.spot.cell)
		assertEquals(10 * 1.4 + 70, pick.way, 1e-9)
	}

	@Test
	fun `the way to a place leads over the listed spots`() {
		// As above: 30 blocks off behind a wall, 300 to walk.
		val list = GlaciteSpots.parse("""{"spots":{"glacite":[[0,130,300,50]],"umber":[[30,130,300,50]]},"ways":[[0,1,300]]}""")
		assertEquals(300.0, list.way(0.5, 130.0, 300.5, BlockPos.asLong(30, 130, 300)), 1e-9)
		// A place of the player's own, 5 blocks beside the listed one, from 10 beside the first.
		assertEquals((10 + 5) * 1.4 + 300, list.way(0.5, 130.0, 310.5, BlockPos.asLong(35, 130, 300)), 1e-9)
	}

	private companion object {
		val ORES = listOf("glacite", "umber", "tungsten") +
			listOf("blue", "brown", "green", "black", "red", "lime", "light_blue", "orange", "purple", "yellow").map { "gemstone:$it" }
	}
}
