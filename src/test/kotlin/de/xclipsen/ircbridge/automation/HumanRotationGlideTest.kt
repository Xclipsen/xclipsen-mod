package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.MiningFaceAim
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [HumanRotation.glide]: the camera on a point that slides over a block's face, also while the eye moves past it. */
class HumanRotationGlideTest {
	private var now = 0L
	private var yaw = 0.0f
	private var pitch = 0.0f
	private val center = Vec3(0.5, 101.5, 3.5)
	private val face = 5

	@BeforeTest
	fun reset() {
		HumanRotation.clear()
		HumanRotation.seed(5L)
		HumanRotation.speedFactor = 1.0
		now = 1_000_000_000L
		yaw = 0.0f
		pitch = 0.0f
	}

	@AfterTest
	fun clear() = HumanRotation.clear()

	/** Six frames of a tick; the summed turn in degrees. */
	private fun tick(): Double {
		var turned = 0.0
		repeat(6) {
			now += 8_333_333L
			HumanRotation.step(yaw, pitch, now)
			turned += hypot((HumanRotation.outYaw - yaw).toDouble(), (HumanRotation.outPitch - pitch).toDouble())
			yaw = HumanRotation.outYaw
			pitch = HumanRotation.outPitch
		}
		return turned
	}

	private fun box(eye: Vec3, point: Vec3): HumanRotation.AimBox {
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		val offsets = DoubleArray(4)
		MiningFaceAim.box(center, face, eye, rotation[0].toDouble(), rotation[1].toDouble(), MiningFaceAim.BOX_LIMIT, offsets)
		return HumanRotation.AimBox(
			(rotation[0] + offsets[0]).toFloat(), (rotation[0] + offsets[1]).toFloat(), (rotation[1] + offsets[2]).toFloat(), (rotation[1] + offsets[3]).toFloat(),
		)
	}

	private fun onBlock(eye: Vec3): Boolean {
		val look = DoubleArray(3)
		MiningFaceAim.direction(yaw.toDouble(), pitch.toDouble(), look)
		return MiningFaceAim.hitsFace(center, face, eye, look[0], look[1], look[2], 0.5)
	}

	/** Ticks off the block of an eye that passes it at [speed] blocks per tick, aimed [ahead] or not. */
	private fun missedInPassing(speed: Double, ahead: Boolean): Int {
		reset()
		var eye = Vec3(-0.8, 101.6, 0.5)
		val point = MiningFaceAim.facePoint(center, face, 0.1, 0.0)
		var rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		HumanRotation.aim(yaw, pitch, rotation[0], rotation[1], now, slack = 0.4f, pace = 1.4f, overshoot = false, box = box(eye, point), fresh = true)
		repeat(8) { tick() }
		var missed = 0
		repeat((2.6 / speed).toInt()) {
			eye = eye.add(speed, 0.0, 0.0)
			rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
			val lead = if (ahead) HumanRotation.lagSeconds * 20.0 - 0.5 else 0.0
			val later = EtherwarpRays.rotationTo(eye.x + speed * lead, eye.y, eye.z, point.x, point.y, point.z)
			HumanRotation.glide(yaw, pitch, rotation[0], rotation[1], later[0] - rotation[0], later[1] - rotation[1], 0.4f, box(eye, point), now)
			tick()
			if (!onBlock(eye)) missed++
		}
		return missed
	}

	@Test
	fun `an eye that moves past the block keeps the crosshair on it`() {
		for (speed in listOf(0.07, 0.16, 0.26, 0.36)) assertEquals(0, missedInPassing(speed, ahead = true), "at $speed blocks per tick")
	}

	@Test
	fun `a sliding goal is no new move and the camera never stands`() {
		val eye = Vec3(0.5, 101.6, 0.5)
		var point = MiningFaceAim.facePoint(center, face, -0.35, 0.0)
		val rotation = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
		HumanRotation.aim(yaw, pitch, rotation[0], rotation[1], now, slack = 0.4f, pace = 1.4f, overshoot = false, box = box(eye, point), fresh = true)
		repeat(6) { tick() }
		val lag = HumanRotation.lagSeconds
		repeat(14) { at ->
			point = MiningFaceAim.facePoint(center, face, -0.35 + 0.05 * (at + 1), 0.0)
			val next = EtherwarpRays.rotationTo(eye.x, eye.y, eye.z, point.x, point.y, point.z)
			HumanRotation.glide(yaw, pitch, next[0], next[1], 0.0f, 0.0f, 0.4f, box(eye, point), now)
			val turned = tick()
			assertTrue(onBlock(eye))
			// 0.05 blocks a tick three blocks away are about a degree a tick.
			if (at > 1) assertTrue(turned in 0.4..2.2, "tick $at turned $turned degrees")
		}
		assertEquals(lag, HumanRotation.lagSeconds)
	}
}
