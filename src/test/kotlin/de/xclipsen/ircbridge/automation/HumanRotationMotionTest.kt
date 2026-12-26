package de.xclipsen.ircbridge.automation

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The camera pursuit: continuous speed through retargets (no restart from rest, no spike), the speed cap, precise aims
 * that land exactly, the same motion at any frame rate, and the look speed factor.
 */
class HumanRotationMotionTest {
	private var now = 0L
	private var yaw = 0.0f
	private var pitch = 0.0f
	private var fps = 144
	/** Camera velocity (deg/s, yaw and pitch) over the last frame. */
	private var lastVelocityYaw = 0.0
	private var lastVelocityPitch = 0.0
	private var maxSpeed = 0.0
	/** Largest frame-to-frame change of the camera velocity (deg/s), from [trackFrom] seconds on. */
	private var maxVelocityChange = 0.0
	private var trackFrom = 0.0
	private var elapsed = 0.0

	@BeforeTest
	fun reset() {
		HumanRotation.clear()
		HumanRotation.seed(7L)
		HumanRotation.speedFactor = 1.0
		now = 1_000_000_000L
		yaw = 0.0f
		pitch = 0.0f
		fps = 144
		lastVelocityYaw = 0.0
		lastVelocityPitch = 0.0
		maxSpeed = 0.0
		maxVelocityChange = 0.0
		trackFrom = 0.0
		elapsed = 0.0
	}

	private fun aim(targetYaw: Float, targetPitch: Float, track: Boolean = false, slack: Float = 0.0f, overshoot: Boolean? = null) =
		HumanRotation.aim(yaw, pitch, targetYaw, targetPitch, now, track = track, slack = slack, overshoot = overshoot)

	private fun run(seconds: Double, until: () -> Boolean = { false }) {
		val frameNs = 1_000_000_000L / fps
		val dt = frameNs / 1.0E9
		repeat(Math.round(seconds * fps).toInt().coerceAtLeast(1)) {
			now += frameNs
			elapsed += dt
			HumanRotation.step(yaw, pitch, now)
			val velocityYaw = (HumanRotation.outYaw - yaw) / dt
			val velocityPitch = (HumanRotation.outPitch - pitch) / dt
			yaw = HumanRotation.outYaw
			pitch = HumanRotation.outPitch
			maxSpeed = maxOf(maxSpeed, hypot(velocityYaw, velocityPitch))
			if (elapsed > trackFrom) {
				maxVelocityChange = maxOf(maxVelocityChange, hypot(velocityYaw - lastVelocityYaw, velocityPitch - lastVelocityPitch))
			}
			lastVelocityYaw = velocityYaw
			lastVelocityPitch = velocityPitch
			if (until()) return
		}
	}

	@AfterTest
	fun restoreSpeed() {
		HumanRotation.speedFactor = 1.0
	}

	private fun settled() = HumanRotation.settledOn(yaw, pitch)

	@Test
	fun `a precise turn ends exactly on the target in a human time`() {
		aim(90.0f, 20.0f, overshoot = false)
		val start = elapsed
		run(2.0) { settled() }
		assertTrue(settled(), "settled")
		assertEquals(90.0f, yaw)
		assertEquals(20.0f, pitch)
		val took = elapsed - start
		assertTrue(took in 0.25..0.65, "a 92° turn took $took s")
		assertTrue(maxSpeed <= 900.0 + 1.0E-6, "peak speed $maxSpeed deg/s")
	}

	@Test
	fun `the time of a turn is known before it begins`() {
		for (degrees in listOf(10.0f, 45.0f, 90.0f, 160.0f)) {
			reset()
			val expected = HumanRotation.ticksFor(degrees.toDouble(), pace = 1.0f)
			aim(degrees, 0.0f, overshoot = false)
			val start = elapsed
			run(2.0) { settled() }
			val took = (elapsed - start) * 20.0
			assertTrue(abs(took - expected) < 2.5, "$degrees degrees took $took ticks, not $expected")
		}
	}

	/** The clock time (ns) of the slowest or the fastest session tempo within an hour. */
	private fun tempoExtreme(fastest: Boolean): Long {
		var best = 1_000_000_000L
		var bestTempo = HumanRotation.tempo(best)
		for (second in 2..3600) {
			val t = 1_000_000_000L * second
			val tempo = HumanRotation.tempo(t)
			if (if (fastest) tempo > bestTempo else tempo < bestTempo) {
				best = t
				bestTempo = tempo
			}
		}
		return best
	}

	@Test
	fun `precise and timed turns land exactly at the slowest and the fastest session tempo`() {
		val took = DoubleArray(2)
		for ((i, fastest) in listOf(false, true).withIndex()) {
			reset()
			now = tempoExtreme(fastest)
			val tempo = HumanRotation.tempo(now)
			aim(90.0f, 20.0f, overshoot = false)
			val start = elapsed
			run(2.0) { settled() }
			assertTrue(settled(), "settled at tempo $tempo")
			assertEquals(90.0f, yaw)
			assertEquals(20.0f, pitch)
			took[i] = elapsed - start
			// A timed snappy correction, as the etherwarp assist's after a missed click check.
			HumanRotation.aim(yaw, pitch, 93.0f, 19.0f, now, durationMs = 25..40, overshoot = false, snappy = true)
			run(1.0) { settled() }
			assertTrue(settled(), "the correction settled at tempo $tempo")
			assertEquals(93.0f, yaw)
			assertEquals(19.0f, pitch)
		}
		assertTrue(took[0] > took[1], "the slow tempo turns slower (${took[0]} s against ${took[1]} s)")
		assertTrue(took[0] < took[1] * 1.3, "but only by a few percent (${took[0]} s against ${took[1]} s)")
		assertTrue(took[0] in 0.25..0.7, "a 92° turn at the slowest tempo took ${took[0]} s")
	}

	@Test
	fun `a small correction is quick`() {
		aim(5.0f, -2.0f)
		run(1.0) { settled() }
		assertTrue(settled())
		assertTrue(elapsed < 0.3, "a 5° correction took $elapsed s")
	}

	@Test
	fun `a retarget mid-move keeps the speed continuous`() {
		aim(60.0f, 10.0f, overshoot = false)
		run(0.08)
		val before = hypot(lastVelocityYaw, lastVelocityPitch)
		assertTrue(before > 100.0, "turning at $before deg/s before the retarget")
		// A new target to the other side: the camera has to brake and turn around, not stop dead.
		aim(-20.0f, -15.0f)
		run(1.0 / fps)
		val after = hypot(lastVelocityYaw, lastVelocityPitch)
		assertTrue(abs(after - before) < 120.0, "speed $before -> $after deg/s across the retarget frame")
		run(2.0) { settled() }
		assertTrue(settled())
		assertEquals(-20.0f, yaw)
		// The acceleration cap (16000 deg/s², 111 deg/s per frame at 144 fps) holds through the whole turn.
		assertTrue(maxVelocityChange < 120.0, "largest frame-to-frame velocity change $maxVelocityChange deg/s")
	}

	@Test
	fun `a 150 degree retarget mid-move stays below the speed cap`() {
		aim(90.0f, 0.0f)
		run(0.1)
		aim(-60.0f, 30.0f)
		run(2.0) { settled() }
		assertTrue(settled())
		assertTrue(maxSpeed <= 900.0 + 1.0E-6, "peak speed $maxSpeed deg/s")
		assertTrue(maxVelocityChange < 120.0, "largest frame-to-frame velocity change $maxVelocityChange deg/s")
	}

	@Test
	fun `a precise settle that starts while moving ends exactly on a shifted target`() {
		aim(40.0f, 5.0f, overshoot = false)
		run(1.0) { HumanRotation.isSettling }
		assertTrue(HumanRotation.isSettling, "the settle started")
		assertTrue(HumanRotation.speed > 1.0, "still moving when the settle starts (${HumanRotation.speed} deg/s)")
		// Shifted a little during the settle (a moving aim), several times.
		repeat(3) { i ->
			aim(40.3f + i * 0.2f, 5.2f)
			run(0.01)
		}
		run(1.0) { settled() }
		assertTrue(settled())
		assertEquals(40.7f, yaw)
		assertEquals(5.2f, pitch)
		assertTrue(maxVelocityChange < 120.0, "largest frame-to-frame velocity change $maxVelocityChange deg/s")
	}

	@Test
	fun `targets shifted every tick move the camera without speed spikes`() {
		// A walk-like aim: the target moves 1.2 degrees every 50 ms tick (24 deg/s) for a second.
		trackFrom = 0.3
		var targetYaw = 0.0f
		aim(targetYaw, 0.0f, track = true, slack = HumanRotation.WALK_SLACK)
		var maxBaseChange = 0.0
		var lastBase = HumanRotation.speed
		repeat(20) {
			targetYaw += 1.2f
			aim(targetYaw, 0.0f, track = true, slack = HumanRotation.WALK_SLACK)
			repeat(7) {
				run(1.0 / fps)
				if (elapsed > 0.3) maxBaseChange = maxOf(maxBaseChange, abs(HumanRotation.speed - lastBase))
				lastBase = HumanRotation.speed
			}
		}
		// A fresh eased move per tick jumped from rest to about 30 deg/s at every tick; the pursuit only bends its speed.
		assertTrue(maxBaseChange < 8.0, "largest frame-to-frame base speed change $maxBaseChange deg/s")
		assertTrue(HumanRotation.speed in 10.0..45.0, "follows at ${HumanRotation.speed} deg/s")
	}

	@Test
	fun `a precise aim shifted every tick still settles once it stops shifting`() {
		var targetYaw = 10.0f
		aim(targetYaw, 0.0f, track = true)
		repeat(10) {
			targetYaw += 0.4f
			aim(targetYaw, 0.0f, track = true)
			run(0.05)
		}
		run(0.5) { settled() }
		assertTrue(settled())
		assertEquals(targetYaw, yaw)
	}

	@Test
	fun `the motion barely depends on the frame rate`() {
		fps = 30
		aim(70.0f, -10.0f, overshoot = false)
		run(0.2)
		val slowYaw = yaw
		reset()
		fps = 240
		aim(70.0f, -10.0f, overshoot = false)
		run(0.2)
		assertEquals(yaw.toDouble(), slowYaw.toDouble(), 0.5)
	}

	@Test
	fun `a turn at 5 fps takes the same real time as at 144 fps`() {
		aim(90.0f, 20.0f, overshoot = false)
		run(2.0) { settled() }
		val fast = elapsed
		reset()
		fps = 5
		aim(90.0f, 20.0f, overshoot = false)
		run(2.0) { settled() }
		assertTrue(settled(), "settled at 5 fps")
		assertEquals(90.0f, yaw)
		// Two 200 ms frames of rounding at most (the turn's end and the settle each wait for a frame): before, each frame
		// counted only 50 ms and the turn took about four times as long.
		assertTrue(elapsed <= fast + 0.4 + 1.0E-9, "5 fps took $elapsed s, 144 fps $fast s")
	}

	@Test
	fun `ticks step the rotation only when no frame did for a tick`() {
		aim(40.0f, 0.0f)
		run(0.01)
		assertTrue(!HumanRotation.needsTickStep(now + 49_000_000L), "a frame stepped it within the tick")
		assertTrue(HumanRotation.needsTickStep(now + 50_000_000L), "no frame for a whole tick")
		HumanRotation.clear()
		assertTrue(!HumanRotation.needsTickStep(now + 1_000_000_000L), "inactive")
	}

	@Test
	fun `loosening a running move keeps it going`() {
		aim(60.0f, 0.0f, overshoot = false)
		run(0.08)
		val before = hypot(lastVelocityYaw, lastVelocityPitch)
		HumanRotation.aim(yaw, pitch, 60.0f, 0.0f, now, slack = HumanRotation.IDLE_SLACK)
		run(1.0 / fps)
		val after = hypot(lastVelocityYaw, lastVelocityPitch)
		assertTrue(abs(after - before) < 120.0, "speed $before -> $after deg/s when the aim became loose")
	}

	@Test
	fun `the look speed scales the turn time and the turn still lands exactly`() {
		val factors = doubleArrayOf(0.5, 1.0, 1.5)
		val took = DoubleArray(factors.size)
		for ((index, factor) in factors.withIndex()) {
			reset()
			HumanRotation.speedFactor = factor
			aim(90.0f, 20.0f, overshoot = false)
			run(4.0) { settled() }
			assertTrue(settled(), "settled at look speed $factor")
			assertEquals(90.0f, yaw)
			assertEquals(20.0f, pitch)
			assertTrue(maxSpeed <= 900.0 * factor + 1.0E-6, "peak speed $maxSpeed deg/s at look speed $factor")
			took[index] = elapsed
		}
		assertTrue(took[0] / took[1] in 1.8..2.2, "half speed took ${took[0]} s against ${took[1]} s")
		assertTrue(took[1] / took[2] in 1.35..1.65, "1.5x speed took ${took[2]} s against ${took[1]} s")
	}

	@Test
	fun `a precise settle onto a shifted target lands exactly at any look speed`() {
		for (factor in doubleArrayOf(0.5, 1.5)) {
			reset()
			HumanRotation.speedFactor = factor
			aim(40.0f, 5.0f, overshoot = false)
			run(2.0) { HumanRotation.isSettling }
			assertTrue(HumanRotation.isSettling, "the settle started at look speed $factor")
			repeat(3) { i ->
				aim(40.3f + i * 0.2f, 5.2f)
				run(0.01 / factor)
			}
			run(2.0) { settled() }
			assertTrue(settled(), "settled at look speed $factor")
			assertEquals(40.7f, yaw)
			assertEquals(5.2f, pitch)
		}
	}

	@Test
	fun `an invalid look speed falls back to the normal speed`() {
		HumanRotation.speedFactor = Double.NaN
		assertEquals(1.0, HumanRotation.speedFactor)
		HumanRotation.speedFactor = 100.0
		assertEquals(2.0, HumanRotation.speedFactor)
	}

	@Test
	fun `a look speed set during a move applies to that move as if set before it`() {
		HumanRotation.speedFactor = 2.0
		aim(90.0f, 20.0f, overshoot = false)
		run(0.06)
		val setBeforeYaw = yaw
		val setBeforePitch = pitch
		reset()
		aim(90.0f, 20.0f, overshoot = false)
		HumanRotation.speedFactor = 2.0
		run(0.06)
		assertEquals(setBeforeYaw, yaw)
		assertEquals(setBeforePitch, pitch)
		assertTrue(abs(90.0f - yaw) > 1.0f, "still turning at $yaw: the comparison is mid-move")
	}

	@Test
	fun `setting the same look speed again changes nothing`() {
		aim(90.0f, 20.0f, overshoot = false)
		run(14.0 / fps)
		val straightYaw = yaw
		val straightPitch = pitch
		reset()
		aim(90.0f, 20.0f, overshoot = false)
		run(7.0 / fps)
		HumanRotation.speedFactor = 1.0
		run(7.0 / fps)
		assertEquals(straightYaw, yaw)
		assertEquals(straightPitch, pitch)
	}
}
