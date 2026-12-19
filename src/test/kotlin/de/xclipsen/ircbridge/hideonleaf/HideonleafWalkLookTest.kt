package de.xclipsen.ircbridge.hideonleaf

import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HideonleafWalkLookTest {
	private val eye = 1.62

	private fun cells(vararg xyz: Int): List<Long> = xyz.toList().chunked(3).map { (x, y, z) -> BlockPos.asLong(x, y, z) }

	private fun degrees(rise: Double, run: Double) = Math.toDegrees(atan2(rise, run)).toFloat()

	@Test
	fun `on level ground the camera looks at the floor the look distance ahead`() {
		val path = cells(0, 64, 1, 0, 64, 2, 0, 64, 3, 0, 64, 4, 0, 64, 5)
		val pitch = HideonleafWalkLook.lookAheadPitch(path, 0, 0.5, 64.0 + eye, 0.5, 3.5)
		assertEquals(degrees(eye - HideonleafWalkLook.LOOK_POINT_HEIGHT, 3.5), pitch, 0.01f)
	}

	@Test
	fun `a path going down ahead lowers the look, and past the end the ground stays level`() {
		val down = cells(0, 64, 1, 0, 63, 2, 0, 62, 3, 0, 61, 4, 0, 61, 5)
		val level = HideonleafWalkLook.lookAheadPitch(cells(0, 64, 1, 0, 64, 2, 0, 64, 3, 0, 64, 4), 0, 0.5, 64.0 + eye, 0.5, 3.5)
		val lower = HideonleafWalkLook.lookAheadPitch(down, 0, 0.5, 64.0 + eye, 0.5, 3.5)
		// 3.5 blocks along: half way from y 62 (z 3.5) to y 61 (z 4.5).
		assertEquals(degrees(64.0 + eye - 61.5 - HideonleafWalkLook.LOOK_POINT_HEIGHT, 3.5), lower, 0.01f)
		assertTrue(lower > level)

		val short = HideonleafWalkLook.lookAheadPitch(cells(0, 64, 1), 0, 0.5, 64.0 + eye, 0.5, 4.0)
		assertEquals(degrees(eye - HideonleafWalkLook.LOOK_POINT_HEIGHT, 4.0), short, 0.01f)
	}

	@Test
	fun `the look ahead pitch stays within its bounds`() {
		val cliff = cells(0, 64, 1, 0, 50, 2)
		assertEquals(HideonleafWalkLook.MAX_PITCH, HideonleafWalkLook.lookAheadPitch(cliff, 0, 0.5, 64.0 + eye, 0.5, 3.0))
		val wall = cells(0, 64, 1, 0, 80, 2)
		assertEquals(HideonleafWalkLook.MIN_PITCH, HideonleafWalkLook.lookAheadPitch(wall, 0, 0.5, 64.0 + eye, 0.5, 3.0))
	}

	@Test
	fun `the strafe direction keeps the camera nearest the next aim`() {
		// Walking east (yaw -90) while the next teleport lies south (yaw 0): strafe left, camera south.
		assertEquals(-2, HideonleafWalkLook.strafeDirection(-90.0f, 0.0f, HideonleafWalkLook.NO_DIRECTION))
		// Straight towards it: forward.
		assertEquals(0, HideonleafWalkLook.strafeDirection(10.0f, 0.0f, HideonleafWalkLook.NO_DIRECTION))
		// Away from it: back, across the ±180° seam as well.
		assertEquals(4, HideonleafWalkLook.strafeDirection(180.0f, 0.0f, HideonleafWalkLook.NO_DIRECTION))
		assertEquals(4, HideonleafWalkLook.strafeDirection(-170.0f, 5.0f, HideonleafWalkLook.NO_DIRECTION))
		assertEquals(0, HideonleafWalkLook.strafeDirection(170.0f, -175.0f, HideonleafWalkLook.NO_DIRECTION))
	}

	@Test
	fun `the strafe direction only switches when another is clearly closer`() {
		// Camera error 25° with k = 2 against 20° with k = 3: stays.
		assertEquals(2, HideonleafWalkLook.strafeDirection(115.0f, 0.0f, 2))
		// 30° against 15°: switches.
		assertEquals(3, HideonleafWalkLook.strafeDirection(120.0f, 0.0f, 2))
	}

	@Test
	fun `the keys push along the walk direction the strafe direction leaves for them`() {
		for (camera in listOf(-170.0f, -90.0f, -33.0f, 0.0f, 12.5f, 90.0f, 179.0f)) {
			for (k in -3..4) {
				val heading = camera + k * 45.0f
				val radians = Math.toRadians(heading.toDouble())
				val keys = HideonleafIntercept.keyAxes(camera, -sin(radians), cos(radians), HideonleafWalkLook.KEY_DEADZONE)
				val offset = HideonleafWalkLook.moveOffset(keys[0], keys[1])
				assertEquals(0.0f, abs(Mth.wrapDegrees(camera + offset - heading)), 0.01f, "camera $camera, k $k")
			}
		}
	}

	@Test
	fun `the keys lead a turning camera by one tick, within bounds`() {
		assertEquals(10.0f, HideonleafWalkLook.keyYaw(10.0f, 0.0, 90.0f))
		assertEquals(30.0f, HideonleafWalkLook.keyYaw(10.0f, 400.0, 90.0f), 0.001f)
		assertEquals(-20.0f, HideonleafWalkLook.keyYaw(10.0f, -5000.0, -90.0f), 0.001f)
		assertEquals(10.0f, HideonleafWalkLook.keyYaw(10.0f, 400.0, Float.NaN))
	}

	@Test
	fun `the key lead never passes the turn left, nor leads a camera swinging away`() {
		// Easing into the target: the lead stops at it.
		assertEquals(15.0f, HideonleafWalkLook.keyYaw(10.0f, 400.0, 15.0f), 0.001f)
		// Across the ±180° seam the turn left is short.
		assertEquals(-175.0f, Mth.wrapDegrees(HideonleafWalkLook.keyYaw(175.0f, 400.0, -175.0f)), 0.001f)
		// An overshoot swinging back past the target, or a camera already on it: no lead.
		assertEquals(10.0f, HideonleafWalkLook.keyYaw(10.0f, 400.0, 0.0f))
		assertEquals(10.0f, HideonleafWalkLook.keyYaw(10.0f, -400.0, 10.0f))
	}

	@Test
	fun `the leg yaw follows the grid step and has none within one column`() {
		val from = BlockPos.asLong(0, 64, 0)
		assertEquals(0.0f, HideonleafWalkLook.legYaw(from, BlockPos.asLong(0, 64, 1)), 0.001f)
		assertEquals(90.0f, HideonleafWalkLook.legYaw(from, BlockPos.asLong(-1, 63, 0)), 0.001f)
		assertEquals(-45.0f, HideonleafWalkLook.legYaw(from, BlockPos.asLong(1, 64, 1)), 0.001f)
		assertEquals(180.0f, abs(HideonleafWalkLook.legYaw(from, BlockPos.asLong(0, 64, -1))), 0.001f)
		assertTrue(HideonleafWalkLook.legYaw(from, BlockPos.asLong(0, 65, 0)).isNaN())
	}

	@Test
	fun `the keys pick the nearest of the eight directions while the camera turns`() {
		for (relative in -180..179 step 5) {
			val camera = 30.0f
			val heading = camera + relative
			val radians = Math.toRadians(heading.toDouble())
			val keys = HideonleafIntercept.keyAxes(camera, -sin(radians), cos(radians), HideonleafWalkLook.KEY_DEADZONE)
			val offset = HideonleafWalkLook.moveOffset(keys[0], keys[1])
			assertTrue(abs(Mth.wrapDegrees(camera + offset - heading)) <= 22.5f + 0.01f, "relative $relative")
		}
	}
}
