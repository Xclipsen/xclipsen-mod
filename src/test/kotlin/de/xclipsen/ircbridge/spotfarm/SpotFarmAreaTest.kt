package de.xclipsen.ircbridge.spotfarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotFarmAreaTest {
	@Test
	fun `corners are ordered and inclusive`() {
		val box = SpotFarmBox.of(5, 70, -3, 1, 64, -8)
		assertEquals(SpotFarmBox(1, 64, -8, 5, 70, -3), box)
		assertEquals(5, box.sizeX)
		assertEquals(7, box.sizeY)
		assertEquals(6, box.sizeZ)
		assertEquals("1 64 -8 -> 5 70 -3 (5x7x6)", box.describe())
	}

	@Test
	fun `a feet point is inside while it stands on one of the box's blocks`() {
		val box = SpotFarmBox.of(0, 64, 0, 2, 66, 2)
		assertTrue(box.contains(0.0, 64.0, 0.0))
		assertTrue(box.contains(2.99, 66.99, 2.99))
		assertFalse(box.contains(3.0, 64.0, 0.0))
		assertFalse(box.contains(-0.01, 64.0, 0.0))
		assertFalse(box.contains(1.0, 67.0, 1.0), "standing on top of the highest layer")
		assertFalse(box.contains(1.0, 63.9, 1.0))
	}

	@Test
	fun `a margin grows the box on every side`() {
		val box = SpotFarmBox.of(0, 64, 0, 2, 66, 2)
		assertTrue(box.contains(-0.4, 64.0, 0.0, margin = 0.5))
		assertTrue(box.contains(3.4, 64.0, 3.4, margin = 0.5))
		assertFalse(box.contains(3.6, 64.0, 0.0, margin = 0.5))
		assertTrue(box.contains(1.0, 67.4, 1.0, margin = 0.5))
	}

	@Test
	fun `distance to the box is zero inside and the gap outside`() {
		val box = SpotFarmBox.of(0, 64, 0, 2, 66, 2)
		assertEquals(0.0, box.distanceSquared(1.5, 65.0, 1.5))
		assertEquals(4.0, box.distanceSquared(5.0, 64.0, 0.0))
		assertEquals(18.0, box.distanceSquared(-1.0, 60.0, -1.0))
	}

	@Test
	fun `the travel goal is the centre of the floor`() {
		val box = SpotFarmBox.of(0, 64, 0, 3, 64, 1)
		assertEquals(2.0, box.centerX)
		assertEquals(1.0, box.centerZ)
		assertEquals(64.0, box.floorY)
		assertEquals(1.0, box.innerRadius())
	}

	@Test
	fun `an area is the union of its boxes`() {
		val area = SpotFarmArea(listOf(SpotFarmBox.of(0, 64, 0, 4, 66, 4), SpotFarmBox.of(10, 60, 10, 14, 62, 14)))
		assertTrue(area.contains(2.0, 65.0, 2.0))
		assertTrue(area.contains(12.0, 61.0, 12.0))
		assertFalse(area.contains(7.0, 64.0, 7.0), "between the boxes")
		assertEquals(0.0, area.distanceSquared(12.0, 61.0, 12.0))
		assertEquals(4.0, area.distanceSquared(7.0, 64.0, 2.0))
		assertEquals(area.boxes[1], area.travelBox(12.0, 61.0, 12.0))
		assertEquals(area.boxes[0], area.travelBox(6.0, 64.0, 2.0))
	}

	@Test
	fun `an empty area contains nothing`() {
		val area = SpotFarmArea(emptyList())
		assertTrue(area.isEmpty)
		assertFalse(area.contains(0.0, 0.0, 0.0, margin = 5.0))
		assertEquals(Double.POSITIVE_INFINITY, area.distanceSquared(0.0, 0.0, 0.0))
		assertNull(area.travelBox(0.0, 0.0, 0.0))
	}

	@Test
	fun `the hub crypt template covers the crypt but not the hub`() {
		val template = SpotFarmPresets.spot(SpotFarmPresets.Preset.CRYPT)!!
		val area = SpotFarmArea(template.boxes.map(SpotFarmBoxCorners::box))
		assertTrue(area.contains(-100.5, 50.0, -100.5), "crypt tunnels")
		assertTrue(area.contains(-90.5, 40.0, -80.5), "crypt east")
		assertTrue(area.contains(-120.5, 43.0, -130.5), "crypt west")
		assertFalse(area.contains(-2.5, 70.0, -69.5), "hub spawn")
	}
}
