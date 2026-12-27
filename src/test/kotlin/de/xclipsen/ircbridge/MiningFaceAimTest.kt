package de.xclipsen.ircbridge

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The lazy aim point on a block face and the yaw/pitch box in which the crosshair stays on that face. */
class MiningFaceAimTest {
	/** The block at (0, 0, 3): its north face (-z, index 5) looks at an eye at the origin's block. */
	private val center = Vec3(0.5, 0.5, 3.5)
	private val north = 5

	private fun yawTo(eye: Vec3, point: Vec3): Double = Math.toDegrees(atan2(-(point.x - eye.x), point.z - eye.z))

	private fun pitchTo(eye: Vec3, point: Vec3): Double {
		val dx = point.x - eye.x
		val dz = point.z - eye.z
		return Math.toDegrees(atan2(-(point.y - eye.y), sqrt(dx * dx + dz * dz)))
	}

	private fun nearestPoint(eye: Vec3, look: Vec3): Vec3 {
		val uv = DoubleArray(2)
		MiningFaceAim.nearestUv(center, north, eye, look, MiningFaceAim.AIM_LIMIT, uv)
		return MiningFaceAim.facePoint(center, north, uv[0], uv[1])
	}

	@Test
	fun `the lazy point is where the look meets the face`() {
		val eye = Vec3(0.3, 0.6, 0.5)
		val look = Vec3(0.1, -0.05, 1.0).normalize()
		val uv = DoubleArray(2)
		MiningFaceAim.nearestUv(center, north, eye, look, MiningFaceAim.AIM_LIMIT, uv)
		// The ray reaches z = 3 after 2.5 blocks along z.
		val t = 2.5 / look.z
		assertEquals(eye.x + look.x * t - center.x, uv[0], 1.0E-9)
		assertEquals(eye.y + look.y * t - center.y, uv[1], 1.0E-9)
	}

	@Test
	fun `a look beside the block takes the nearest edge, kept inside the margin`() {
		val eye = Vec3(0.5, 0.5, 0.5)
		// Far to the left (-x) and a little up: the left edge, at the look's height.
		val look = Vec3(-1.0, 0.05, 1.0).normalize()
		val point = nearestPoint(eye, look)
		assertEquals(center.x - MiningFaceAim.AIM_LIMIT, point.x, 1.0E-9)
		assertEquals(center.z - MiningFaceAim.FACE_POINT_OFFSET, point.z, 1.0E-9)
		assertTrue(point.y > center.y, "the look's height (${point.y})")
		assertEquals(north, MiningFaceAim.faceOf(center, point))
	}

	@Test
	fun `a look away from the face falls back to the projection`() {
		val eye = Vec3(0.5, 0.5, 0.5)
		val point = nearestPoint(eye, Vec3(0.0, 0.0, -1.0))
		assertEquals(0.5, point.x, 1.0E-9)
		assertEquals(0.5, point.y, 1.0E-9)
	}

	@Test
	fun `faces are found from their points`() {
		val c = Vec3(10.5, 64.5, -3.5)
		for (face in 0..5) {
			val point = MiningFaceAim.facePoint(c, face, 0.2, -0.3)
			assertEquals(face, MiningFaceAim.faceOf(c, point), "face $face")
		}
	}

	@Test
	fun `every look inside the box meets the face`() {
		val cases = listOf(
			// Straight on, near and far.
			Triple(Vec3(0.5, 0.6, 1.8), north, Vec3(0.5, 0.5, 2.99)),
			Triple(Vec3(0.5, 0.6, -1.0), north, Vec3(0.5, 0.5, 2.99)),
			// Oblique: the eye off to the side and above, a lazy aim near the near edge.
			Triple(Vec3(-2.2, 2.1, 1.0), north, Vec3(0.12, 0.85, 2.99)),
			// The top face of a block below the eye.
			Triple(Vec3(1.7, 3.2, 2.2), 2, Vec3(0.75, 0.99, 3.2)),
		)
		for ((eye, face, aim) in cases) {
			val aimYaw = yawTo(eye, aim)
			val aimPitch = pitchTo(eye, aim)
			val box = DoubleArray(4)
			MiningFaceAim.box(center, face, eye, aimYaw, aimPitch, MiningFaceAim.BOX_LIMIT, box)
			assertTrue(box[0] <= 0.0 && box[1] >= 0.0 && box[2] <= 0.0 && box[3] >= 0.0, "the box holds the aim: ${box.toList()}")
			assertTrue(box[1] - box[0] > 2.0 && box[3] - box[2] > 2.0, "a useful box from $eye: ${box.toList()}")
			val direction = DoubleArray(3)
			for (i in 0..8) for (j in 0..8) {
				val yaw = aimYaw + box[0] + (box[1] - box[0]) * i / 8.0
				val pitch = aimPitch + box[2] + (box[3] - box[2]) * j / 8.0
				MiningFaceAim.direction(yaw, pitch, direction)
				assertTrue(
					MiningFaceAim.hitsFace(center, face, eye, direction[0], direction[1], direction[2], 0.5),
					"look $yaw/$pitch from $eye inside ${box.toList()} meets the face",
				)
			}
		}
	}

	@Test
	fun `a ray along a look meets the face just inside the block`() {
		val eye = Vec3(0.5, 0.5, 0.5)
		val point = MiningFaceAim.rayPoint(center, north, eye, 0.0, 0.0, 1.0)!!
		assertEquals(center.z - MiningFaceAim.FACE_POINT_OFFSET, point.z, 1.0E-9)
		assertEquals(null, MiningFaceAim.rayPoint(center, north, eye, 0.0, 0.0, -1.0))
		assertTrue(abs(point.x - 0.5) < 1.0E-9)
	}
}
