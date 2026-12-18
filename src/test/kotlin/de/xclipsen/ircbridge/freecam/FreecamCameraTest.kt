package de.xclipsen.ircbridge.freecam

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FreecamCameraTest {
	private fun cameraAt(yaw: Float = 0.0f, pitch: Float = 0.0f) = FreecamCamera().apply {
		reset(0.0, 64.0, 0.0, yaw, pitch)
		speed = 0.5
	}

	private fun FreecamCamera.fly(ticks: Int, forward: Float = 0.0f, strafe: Float = 0.0f, vertical: Float = 0.0f, boost: Boolean = false) {
		repeat(ticks) { tick(forward, strafe, vertical, boost, 0.0, 64.0, 0.0, 1_000.0) }
	}

	@Test
	fun `flying forward eases in to the set speed along the yaw`() {
		val camera = cameraAt(yaw = 0.0f)
		camera.fly(1, forward = 1.0f)
		// Half of the gap to 0.5 blocks per tick in the first tick.
		assertEquals(0.25, camera.z, 1e-9)
		camera.fly(30, forward = 1.0f)
		assertEquals(0.5, camera.currentSpeed(), 1e-6)
		assertEquals(0.0, camera.x, 1e-9)
		assertEquals(64.0, camera.y, 1e-9)
	}

	@Test
	fun `forward and strafe follow the yaw like the player's movement`() {
		// Yaw 90 looks west (-X); left of that is south (+Z).
		val forward = cameraAt(yaw = 90.0f).apply { fly(40, forward = 1.0f) }
		assertTrue(forward.x < -10.0 && kotlin.math.abs(forward.z) < 1e-6, "forward went to ${forward.x}, ${forward.z}")
		val left = cameraAt(yaw = 90.0f).apply { fly(40, strafe = 1.0f) }
		assertTrue(left.z > 10.0 && kotlin.math.abs(left.x) < 1e-6, "left went to ${left.x}, ${left.z}")
	}

	@Test
	fun `looking down does not dive and diagonals are not faster`() {
		val camera = cameraAt(yaw = 0.0f, pitch = 80.0f)
		camera.fly(40, forward = 1.0f)
		assertEquals(64.0, camera.y, 1e-9)
		val diagonal = cameraAt().apply { fly(40, forward = 1.0f, strafe = 1.0f) }
		assertEquals(0.5, diagonal.currentSpeed(), 1e-6)
	}

	@Test
	fun `vertical input climbs and sinks and boost triples the speed`() {
		val up = cameraAt().apply { fly(40, vertical = 1.0f) }
		assertTrue(up.y > 64.0 + 10.0)
		val down = cameraAt().apply { fly(40, vertical = -1.0f) }
		assertTrue(down.y < 64.0 - 10.0)
		val boosted = cameraAt().apply { fly(40, forward = 1.0f, boost = true) }
		assertEquals(0.5 * FreecamCamera.BOOST_FACTOR, boosted.currentSpeed(), 1e-6)
	}

	@Test
	fun `releasing the keys stops smoothly and fully`() {
		val camera = cameraAt()
		camera.fly(40, forward = 1.0f)
		val before = camera.z
		camera.fly(1)
		assertEquals(0.25, camera.z - before, 1e-6)
		camera.fly(40)
		assertEquals(0.0, camera.currentSpeed())
	}

	@Test
	fun `the camera stays within the sphere around the anchor`() {
		val camera = cameraAt()
		repeat(400) { camera.tick(1.0f, 0.0f, 0.5f, true, 0.0, 64.0, 0.0, 32.0) }
		val dx = camera.x
		val dy = camera.y - 64.0
		val dz = camera.z
		assertEquals(32.0, sqrt(dx * dx + dy * dy + dz * dz), 1e-6)
	}

	@Test
	fun `render positions interpolate between the last two ticks`() {
		val camera = cameraAt()
		camera.fly(10, forward = 1.0f)
		val start = camera.z
		camera.fly(1, forward = 1.0f)
		val end = camera.z
		assertEquals(start, camera.renderZ(0.0f), 1e-9)
		assertEquals((start + end) / 2.0, camera.renderZ(0.5f), 1e-9)
		assertEquals(end, camera.renderZ(1.0f), 1e-9)
		camera.hold()
		assertEquals(end, camera.renderZ(0.0f), 1e-9)
		assertEquals(0.0, camera.currentSpeed())
	}

	@Test
	fun `mouse look turns like Entity turn and clamps the pitch`() {
		val camera = cameraAt()
		camera.turn(100.0, 0.0)
		assertEquals(15.0f, camera.yaw, 1e-5f)
		camera.turn(0.0, 1_000.0)
		assertEquals(90.0f, camera.pitch)
		camera.turn(0.0, -2_000.0)
		assertEquals(-90.0f, camera.pitch)
	}

	@Test
	fun `the speed setter clamps`() {
		val camera = FreecamCamera()
		camera.speed = 100.0
		assertEquals(FreecamGeometry.MAX_SPEED, camera.speed)
		camera.speed = 0.0
		assertEquals(FreecamGeometry.MIN_SPEED, camera.speed)
	}
}
