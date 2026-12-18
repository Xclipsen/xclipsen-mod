package de.xclipsen.ircbridge.freecam

import net.minecraft.core.BlockPos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FreecamGeometryTest {
	@Test
	fun `a box from two corners in any order is normalized and contains both`() {
		val a = BlockPos(10, 70, -5)
		val b = BlockPos(-2, 64, 3)
		val box = PickedBox.of(a, b)
		assertEquals(PickedBox(-2, 64, -5, 10, 70, 3), box)
		assertEquals(box, PickedBox.of(b, a))
		assertEquals(BlockPos(-2, 64, -5), box.min)
		assertEquals(BlockPos(10, 70, 3), box.max)
		assertTrue(box.contains(a.x, a.y, a.z))
		assertTrue(box.contains(b.x, b.y, b.z))
		assertFalse(box.contains(11, 70, 3))
	}

	@Test
	fun `size counts blocks inclusively and the volume is their product`() {
		val single = PickedBox.of(BlockPos(4, 4, 4), BlockPos(4, 4, 4))
		assertEquals(Triple(1, 1, 1), Triple(single.sizeX, single.sizeY, single.sizeZ))
		assertEquals(1L, single.volume)
		val box = PickedBox.of(BlockPos(0, 60, 0), BlockPos(11, 63, -8))
		assertEquals(Triple(12, 4, 9), Triple(box.sizeX, box.sizeY, box.sizeZ))
		assertEquals(432L, box.volume)
		// A world-sized box does not overflow an Int.
		val huge = PickedBox.of(BlockPos(-30_000_000, -64, -30_000_000), BlockPos(30_000_000, 319, 30_000_000))
		assertTrue(huge.volume > Int.MAX_VALUE)
	}

	@Test
	fun `the look vector follows Minecraft's yaw and pitch convention`() {
		assertVector(0.0, 0.0, 1.0, 0.0f, 0.0f)      // yaw 0: south, +Z
		assertVector(-1.0, 0.0, 0.0, 90.0f, 0.0f)    // yaw 90: west, -X
		assertVector(0.0, 0.0, -1.0, 180.0f, 0.0f)   // north
		assertVector(1.0, 0.0, 0.0, -90.0f, 0.0f)    // east
		assertVector(0.0, -1.0, 0.0, 37.0f, 90.0f)   // straight down, any yaw
		assertVector(0.0, 1.0, 0.0, 0.0f, -90.0f)    // straight up
		val x = FreecamGeometry.lookX(33.0f, 21.0f)
		val y = FreecamGeometry.lookY(21.0f)
		val z = FreecamGeometry.lookZ(33.0f, 21.0f)
		assertEquals(1.0, sqrt(x * x + y * y + z * z), 1e-9)
	}

	@Test
	fun `the air target is the block the point N blocks ahead lies in`() {
		// From 0.5, 64.5, 0.5 looking along +Z, 6 blocks ahead is 0.5, 64.5, 6.5.
		assertEquals(0, FreecamGeometry.airCoordinate(0.5, 0.0, 6))
		assertEquals(64, FreecamGeometry.airCoordinate(64.5, 0.0, 6))
		assertEquals(6, FreecamGeometry.airCoordinate(0.5, 1.0, 6))
		// Negative coordinates floor towards negative infinity, like BlockPos.containing.
		assertEquals(-6, FreecamGeometry.airCoordinate(0.5, -1.0, 6))
		assertEquals(-1, FreecamGeometry.airCoordinate(-0.2, 0.0, 6))
		// Diagonal down at 45 degrees: 10 blocks ahead drops about 7.07 blocks.
		val down = FreecamGeometry.lookY(45.0f)
		assertEquals(57, FreecamGeometry.airCoordinate(64.5, down, 10))
	}

	@Test
	fun `air distance steps stay within 1 to 64`() {
		assertEquals(FreecamGeometry.DEFAULT_AIR_DISTANCE + 3, FreecamGeometry.stepAirDistance(FreecamGeometry.DEFAULT_AIR_DISTANCE, 3))
		assertEquals(FreecamGeometry.MIN_AIR_DISTANCE, FreecamGeometry.stepAirDistance(2, -10))
		assertEquals(FreecamGeometry.MAX_AIR_DISTANCE, FreecamGeometry.stepAirDistance(60, 100))
		assertEquals(FreecamGeometry.MIN_AIR_DISTANCE, FreecamGeometry.clampAirDistance(0))
	}

	@Test
	fun `speed steps multiply by a notch factor and are clamped`() {
		val faster = FreecamGeometry.stepSpeed(FreecamGeometry.DEFAULT_SPEED, 1)
		assertEquals(FreecamGeometry.DEFAULT_SPEED * FreecamGeometry.SPEED_STEP_FACTOR, faster, 1e-12)
		assertEquals(FreecamGeometry.DEFAULT_SPEED, FreecamGeometry.stepSpeed(faster, -1), 1e-12)
		assertEquals(FreecamGeometry.MAX_SPEED, FreecamGeometry.stepSpeed(FreecamGeometry.DEFAULT_SPEED, 100))
		assertEquals(FreecamGeometry.MIN_SPEED, FreecamGeometry.stepSpeed(FreecamGeometry.DEFAULT_SPEED, -100))
		assertEquals(FreecamGeometry.DEFAULT_SPEED, FreecamGeometry.clampSpeed(Double.NaN))
		assertEquals(FreecamGeometry.MAX_SPEED, FreecamGeometry.clampSpeed(Double.POSITIVE_INFINITY))
	}

	@Test
	fun `the camera may fly as far as the render distance, within fixed bounds`() {
		assertEquals(FreecamGeometry.MIN_CAMERA_DISTANCE, FreecamGeometry.maxCameraDistance(1))
		assertEquals(160.0, FreecamGeometry.maxCameraDistance(10))
		assertEquals(FreecamGeometry.MAX_CAMERA_DISTANCE, FreecamGeometry.maxCameraDistance(32))
		assertEquals(1.0, FreecamGeometry.sphereScale(99.0, 10.0))
		assertEquals(0.5, FreecamGeometry.sphereScale(400.0, 10.0), 1e-12)
	}

	@Test
	fun `the raycast finds the first solid block along the ray`() {
		val world = FakeWorld(setOf(Triple(0, 64, 5), Triple(0, 64, 9)))
		val hit = FreecamGeometry.RayHit()
		assertTrue(FreecamGeometry.raycast(0.5, 64.5, 0.5, 0.0, 0.0, 1.0, 64.0, world, hit))
		assertEquals(Triple(0, 64, 5), Triple(hit.x, hit.y, hit.z))
		assertEquals(4.5, hit.distance, 1e-9)
	}

	@Test
	fun `the raycast walks diagonals and negative directions without skipping blocks`() {
		// A ray from 0.5, 0.5, 0.5 towards -X and -Y at 45 degrees passes the corner-touching blocks in order.
		val visited = ArrayList<Triple<Int, Int, Int>>()
		val probe = FreecamGeometry.BlockProbe { x, y, z ->
			visited += Triple(x, y, z)
			x == -3 && y == -3
		}
		val direction = 1.0 / sqrt(2.0)
		val hit = FreecamGeometry.RayHit()
		assertTrue(FreecamGeometry.raycast(0.5, 0.3, 0.5, -direction, -direction, 0.0, 64.0, probe, hit))
		assertEquals(Triple(-3, -3, 0), Triple(hit.x, hit.y, hit.z))
		// Every step moves to a face neighbour of the previous block.
		var previous = Triple(0, 0, 0)
		for (block in visited) {
			val steps = Math.abs(block.first - previous.first) + Math.abs(block.second - previous.second) + Math.abs(block.third - previous.third)
			assertEquals(1, steps, "step from $previous to $block")
			previous = block
		}
	}

	@Test
	fun `the raycast skips the camera's own block and stops at its range`() {
		val inside = FakeWorld(setOf(Triple(0, 64, 0), Triple(0, 64, 1)))
		val hit = FreecamGeometry.RayHit()
		assertTrue(FreecamGeometry.raycast(0.5, 64.5, 0.5, 0.0, 0.0, 1.0, 64.0, inside, hit))
		assertEquals(1, hit.z)
		val far = FakeWorld(setOf(Triple(0, 64, 70)))
		assertFalse(FreecamGeometry.raycast(0.5, 64.5, 0.5, 0.0, 0.0, 1.0, 64.0, far, hit))
		assertFalse(FreecamGeometry.raycast(0.5, 64.5, 0.5, 0.0, 0.0, 0.0, 64.0, far, hit))
	}

	private fun assertVector(x: Double, y: Double, z: Double, yaw: Float, pitch: Float) {
		assertEquals(x, FreecamGeometry.lookX(yaw, pitch), 1e-6, "x at yaw $yaw pitch $pitch")
		assertEquals(y, FreecamGeometry.lookY(pitch), 1e-6, "y at pitch $pitch")
		assertEquals(z, FreecamGeometry.lookZ(yaw, pitch), 1e-6, "z at yaw $yaw pitch $pitch")
	}

	private class FakeWorld(private val solid: Set<Triple<Int, Int, Int>>) : FreecamGeometry.BlockProbe {
		override fun isHit(x: Int, y: Int, z: Int): Boolean = Triple(x, y, z) in solid
	}
}
