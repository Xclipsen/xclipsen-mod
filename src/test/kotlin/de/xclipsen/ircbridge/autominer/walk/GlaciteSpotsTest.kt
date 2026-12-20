package de.xclipsen.ircbridge.autominer.walk

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [GlaciteSpots]: the bundled spot list per Glacite Tunnels ore, its parser and the far-trip pick. */
class GlaciteSpotsTest {
	@Test
	fun `the bundled list has spots of every tunnels ore inside the tunnels`() {
		val all = GlaciteSpots.all()
		for (family in listOf("glacite", "umber", "tungsten", "gemstone:blue", "gemstone:brown", "gemstone:green", "gemstone:black")) {
			val spots = all[family].orEmpty()
			assertTrue(spots.size >= 10, "$family has ${spots.size} spots")
			for (spot in spots) {
				// The Glacite Tunnels start south of the Base Camp (z 208 on).
				assertTrue(BlockPos.getZ(spot.cell) >= 208, "$family spot ${BlockPos.getZ(spot.cell)} is outside the tunnels")
				assertTrue(spot.ores > 0)
			}
		}
	}

	@Test
	fun `parse reads the spots and refuses bad entries`() {
		val parsed = GlaciteSpots.parse("""{"version":1,"spots":{"umber":[[10,140,300,12],[-5,130,250,4]]}}""")
		val umber = assertNotNull(parsed["umber"])
		assertEquals(2, umber.size)
		assertEquals(BlockPos.asLong(10, 140, 300), umber[0].cell)
		assertEquals(12, umber[0].ores)
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"umber":[[1,2,3]]}}""") }
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"umber":[[1,999,3,4]]}}""") }
		assertFailsWith<IllegalArgumentException> { GlaciteSpots.parse("""{"spots":{"bad family!":[]}}""") }
	}

	@Test
	fun `best weighs ores against the way there and leaves out near and skipped spots`() {
		val umber = GlaciteSpots.spots("umber")
		val first = umber.first()
		val x = BlockPos.getX(first.cell) + 0.5
		val y = BlockPos.getY(first.cell).toDouble()
		val z = BlockPos.getZ(first.cell) + 0.5
		// Standing on the best one, it is the pick (no way to go), unless it lies within the minimum distance.
		assertEquals(first.cell, GlaciteSpots.best(listOf("umber"), x, y, z, 5.0, 10.0, 0.0) { false }?.cell)
		val away = assertNotNull(GlaciteSpots.best(listOf("umber"), x, y, z, 5.0, 10.0, 48.0) { false })
		assertTrue(away.distanceTo(x, y, z) >= 48.0)
		assertNull(GlaciteSpots.best(listOf("umber"), x, y, z, 5.0, 10.0, 0.0) { true })
		assertNull(GlaciteSpots.best(listOf("mithril"), x, y, z, 5.0, 10.0, 0.0) { false })
	}
}
