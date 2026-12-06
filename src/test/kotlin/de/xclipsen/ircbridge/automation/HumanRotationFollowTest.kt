package de.xclipsen.ircbridge.automation

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The follow pursuit's smooth-damp step: settles without overshoot, keeps its speed continuous, frame-rate independent. */
class HumanRotationFollowTest {
	private fun run(from: Double, target: (Double) -> Double, smooth: Double, fps: Int, seconds: Double, each: (Double, Double, Double) -> Unit = { _, _, _ -> }): Double {
		val velocity = DoubleArray(1)
		val dt = 1.0 / fps
		var position = from
		var time = 0.0
		while (time < seconds - 1.0E-9) {
			time += dt
			position = HumanRotation.smoothDamp(position, target(time), velocity, 0, smooth, dt)
			each(time, position, velocity[0])
		}
		return position
	}

	@Test
	fun `a step settles on the target without overshoot`() {
		var previous = 0.0
		val end = run(0.0, { 6.0 }, 0.065, 144, 1.0) { _, position, _ ->
			assertTrue(position >= previous - 1.0E-12, "moves monotonically")
			assertTrue(position <= 6.0 + 1.0E-9, "no overshoot")
			previous = position
		}
		assertEquals(6.0, end, 1.0E-3)
	}

	@Test
	fun `the speed stays continuous when the target moves in tick-sized steps`() {
		// The aim jumps 0.5 degrees every 50 ms tick; the camera speed must not jump with it frame to frame.
		var lastVelocity = 0.0
		var maxChange = 0.0
		run(0.0, { time -> 0.5 * kotlin.math.floor(time / 0.05) }, 0.065, 144, 1.0) { time, _, velocity ->
			if (time > 0.1) maxChange = maxOf(maxChange, abs(velocity - lastVelocity))
			lastVelocity = velocity
		}
		// Average speed is 10 deg/s. A fresh ease-out move per tick (the old fight look) jumped from rest to about
		// 30 deg/s at every tick; the pursuit only bends its speed by a fraction of the average.
		assertTrue(maxChange < 5.0, "largest frame-to-frame speed change $maxChange deg/s")
	}

	@Test
	fun `the result barely depends on the frame rate`() {
		val slow = run(0.0, { 10.0 }, 0.065, 30, 0.1)
		val fast = run(0.0, { 10.0 }, 0.065, 240, 0.1)
		assertEquals(fast, slow, 0.3)
	}
}
