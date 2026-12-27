package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.MiningFaceAim
import net.minecraft.world.phys.Vec3
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The camera's way over a block's face: it stays on the face, goes towards the next block, and never stops or jumps. */
class FaceGlideTest {
	private val center = Vec3(0.5, 101.5, 5.5)
	private val eye = Vec3(0.5, 101.5, 2.0)

	private fun glide(seed: Long, u: Double, v: Double): FaceGlide =
		FaceGlide(Random(seed)).apply { enter(center, MiningFaceAim.facePoint(center, NORTH, u, v)) }

	private fun assertOnFace(point: Vec3) {
		assertEquals(center.z - MiningFaceAim.FACE_POINT_OFFSET, point.z, 1.0E-9)
		assertTrue(abs(point.x - center.x) <= MiningFaceAim.AIM_LIMIT + 1.0E-9 && abs(point.y - center.y) <= MiningFaceAim.AIM_LIMIT + 1.0E-9, "$point")
	}

	@Test
	fun `it stays at the entry until the dig runs, then ends on the next block's side in time`() {
		for (seed in 1L..50L) {
			val glide = glide(seed, -0.3, 0.1)
			val entry = checkNotNull(glide.point)
			glide.head(eye, Vec3(2.5, 101.5, 5.5), 5)
			assertEquals(entry, glide.point)
			repeat(5) { glide.advance()?.let(::assertOnFace) }
			// 55 to 100 % of the way from -0.3 to the edge at 0.4.
			assertTrue(checkNotNull(glide.point).x - center.x >= 0.08, "seed $seed: ${glide.point}")
		}
	}

	@Test
	fun `it never stands still and never jumps, also when the break is late and the next block changes`() {
		for (seed in 1L..50L) {
			val glide = glide(seed, 0.35, -0.2)
			var before = checkNotNull(glide.point)
			glide.head(eye, Vec3(2.5, 101.5, 5.5), 4)
			repeat(60) { tick ->
				if (tick == 2) glide.head(eye, Vec3(-1.5, 103.5, 5.5), 2)
				if (tick == 9) glide.head(eye, null, 4)
				val point = checkNotNull(glide.advance())
				assertOnFace(point)
				val way = point.distanceTo(before)
				assertTrue(way < 0.21, "seed $seed: jumped $way at $tick")
				before = point
			}
			// Three blocks of face wandered over in the three seconds: about ten degrees per second and more.
			var walked = 0.0
			repeat(60) {
				val point = checkNotNull(glide.advance())
				walked += point.distanceTo(before)
				before = point
			}
			assertTrue(walked > 0.9, "seed $seed: only $walked blocks")
		}
	}

	@Test
	fun `a camera already on the next block's side goes over the face instead of stopping`() {
		for (seed in 1L..50L) {
			val glide = glide(seed, 0.4, 0.0)
			val entry = checkNotNull(glide.point)
			glide.head(eye, Vec3(3.5, 101.5, 5.5), 5)
			repeat(5) { glide.advance()?.let(::assertOnFace) }
			assertTrue(checkNotNull(glide.point).distanceTo(entry) >= 0.19, "seed $seed: ${glide.point}")
		}
	}

	private companion object {
		/** The face towards smaller z: the eye looks along +z. */
		const val NORTH = 5
	}
}
