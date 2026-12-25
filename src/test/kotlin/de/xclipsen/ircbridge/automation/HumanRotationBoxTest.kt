package de.xclipsen.ircbridge.automation

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The miner's motion on [HumanRotation]: a loose aim boxed to a block face never leaves the box once inside (drift,
 * micro-saccades and over-/undershoot included), lands in it as a glide, and a precise aim still settles exactly. Also
 * the bounds of the curved paths and of the overshoot of long turns.
 */
class HumanRotationBoxTest {
	private var now = 0L
	private var yaw = 0.0f
	private var pitch = 0.0f
	private val fps = 60

	@BeforeTest
	fun reset() {
		HumanRotation.clear()
		HumanRotation.seed(11L)
		HumanRotation.speedFactor = 1.0
		now = 1_000_000_000L
		yaw = 0.0f
		pitch = 0.0f
	}

	@AfterTest
	fun restoreSpeed() {
		HumanRotation.speedFactor = 1.0
	}

	private fun run(seconds: Double, frame: () -> Unit = {}) {
		val frameNs = 1_000_000_000L / fps
		repeat(Math.round(seconds * fps).toInt()) {
			now += frameNs
			HumanRotation.step(yaw, pitch, now)
			yaw = HumanRotation.outYaw
			pitch = HumanRotation.outPitch
			frame()
		}
	}

	private fun inside(box: HumanRotation.AimBox): Boolean =
		yaw >= box.yawMin - 1.0E-3f && yaw <= box.yawMax + 1.0E-3f && pitch >= box.pitchMin - 1.0E-3f && pitch <= box.pitchMax + 1.0E-3f

	@Test
	fun `the drift on a boxed aim stays inside its box`() {
		for (seed in 1L..20L) {
			reset()
			HumanRotation.seed(seed)
			// A narrow box with the target near its edge, as a lazy aim near a face's edge gives.
			val box = HumanRotation.AimBox(9.0f, 13.0f, -2.0f, 1.0f)
			HumanRotation.aim(yaw, pitch, 9.3f, 0.8f, now, slack = 0.6f, box = box)
			var entered = false
			var outside = 0
			var spread = 0.0
			run(8.0) {
				if (inside(box)) entered = true else if (entered) outside++
				if (entered) spread = max(spread, hypot((yaw - 9.3f).toDouble(), (pitch - 0.8f).toDouble()))
			}
			assertTrue(entered, "seed $seed: the camera reached the box")
			assertEquals(0, outside, "seed $seed: frames outside the box after entering it")
			assertTrue(spread > 0.05, "seed $seed: the camera never rests dead-still (spread $spread°)")
			assertTrue(spread < 1.0, "seed $seed: the drift stays slight (spread $spread°)")
		}
	}

	@Test
	fun `a long boxed turn that misses stays inside the box once it got there`() {
		var misses = 0
		for (seed in 1L..30L) {
			reset()
			HumanRotation.seed(seed)
			// 70° to a target at the near edge of its box; overshoot forced, so most turns miss.
			val box = HumanRotation.AimBox(68.0f, 78.0f, -3.0f, 4.0f)
			HumanRotation.aim(yaw, pitch, 68.5f, 0.5f, now, slack = 0.6f, overshoot = true, box = box)
			var entered = false
			var outside = 0
			var furthest = 0.0
			run(3.0) {
				if (inside(box)) entered = true else if (entered) outside++
				if (entered) furthest = max(furthest, (yaw - 68.5f).toDouble())
			}
			assertTrue(entered, "seed $seed: the camera reached the box")
			assertEquals(0, outside, "seed $seed: frames outside the box after entering it")
			if (furthest > 1.0) misses++
		}
		assertTrue(misses >= 5, "overshoots into the box happen ($misses of 30)")
	}

	@Test
	fun `a precise aim ignores a box and still lands exactly`() {
		val box = HumanRotation.AimBox(40.0f, 41.0f, 0.0f, 1.0f)
		HumanRotation.aim(yaw, pitch, 55.0f, 12.0f, now, box = box)
		run(2.0)
		assertTrue(HumanRotation.settledOn(yaw, pitch), "settled")
		assertEquals(55.0f, yaw)
		assertEquals(12.0f, pitch)
	}

	@Test
	fun `a boxed target outside its box is moved into it`() {
		val box = HumanRotation.AimBox(-5.0f, 5.0f, -5.0f, 5.0f)
		HumanRotation.aim(yaw, pitch, 20.0f, 9.0f, now, slack = 0.5f, box = box)
		assertEquals(5.0f, HumanRotation.targetYaw)
		assertEquals(5.0f, HumanRotation.targetPitch)
	}

	@Test
	fun `a box across the yaw seam is unwrapped with its target`() {
		yaw = 175.0f
		val box = HumanRotation.AimBox(178.0f, -178.0f, -2.0f, 2.0f)
		HumanRotation.aim(yaw, pitch, -179.0f, 0.0f, now, slack = 0.5f, box = box)
		run(3.0)
		val wrapped = ((yaw + 540.0f) % 360.0f) - 180.0f
		assertTrue(wrapped >= 178.0f - 1.0E-3f || wrapped <= -178.0f + 1.0E-3f, "camera at $yaw ($wrapped) stays in the box across ±180°")
	}

	/** Seconds from a 4° turn's start until the camera is within a degree of it, after a slow lean of 0.1 s. */
	private fun afterLean(fresh: Boolean): Double {
		reset()
		HumanRotation.aim(yaw, pitch, 2.0f, 0.0f, now, slack = 0.6f, durationMs = 400..400, overshoot = false)
		run(0.1)
		HumanRotation.aim(yaw, pitch, 6.0f, 1.0f, now, slack = 0.6f, fresh = fresh)
		var frames = 0
		var reached = false
		run(1.5) {
			if (!reached) {
				frames++
				reached = abs(yaw - 6.0f) < 1.0f && abs(pitch - 1.0f) < 1.0f
			}
		}
		assertTrue(reached, "reached the target (fresh=$fresh)")
		return frames.toDouble() / fps
	}

	@Test
	fun `a fresh small move after a slow lean runs at the normal speed`() {
		val fresh = afterLean(fresh = true)
		val goalOnly = afterLean(fresh = false)
		assertTrue(fresh < 0.2, "a fresh 4° turn took $fresh s")
		// Without fresh, the small change only moves the goal of the slow lean.
		assertTrue(fresh < goalOnly * 0.8, "fresh $fresh s against $goalOnly s on the lean's pace")
	}

	@Test
	fun `curves and misses of long turns stay within a few degrees`() {
		var maxSide = 0.0
		var maxPast = 0.0
		for (seed in 1L..40L) {
			reset()
			HumanRotation.seed(seed)
			HumanRotation.aim(yaw, pitch, 90.0f, 0.0f, now, overshoot = true)
			run(2.0) {
				maxSide = max(maxSide, abs(pitch.toDouble()))
				maxPast = max(maxPast, yaw - 90.0)
			}
			assertTrue(HumanRotation.settledOn(yaw, pitch), "seed $seed settled")
			assertEquals(90.0f, yaw)
		}
		assertTrue(maxSide in 0.5..7.0, "the 90° turns curve, by at most a few degrees ($maxSide°)")
		assertTrue(maxPast in 0.3..5.0, "they overshoot, by at most a few degrees ($maxPast°)")
	}

	@Test
	fun `boxed medium turns now and then overshoot into the box`() {
		var misses = 0
		for (seed in 1L..40L) {
			reset()
			HumanRotation.seed(seed)
			// 30°: a precise or unboxed aim never misses there, a boxed one does in about a third of the turns.
			val box = HumanRotation.AimBox(27.0f, 36.0f, -3.0f, 3.0f)
			HumanRotation.aim(yaw, pitch, 28.0f, 0.0f, now, slack = 0.6f, box = box)
			var entered = false
			var outside = 0
			var furthest = 0.0
			run(2.0) {
				if (inside(box)) entered = true else if (entered) outside++
				if (entered) furthest = max(furthest, (yaw - 28.0f).toDouble())
			}
			assertTrue(entered, "seed $seed: the camera reached the box")
			assertEquals(0, outside, "seed $seed: frames outside the box after entering it")
			if (furthest > 1.0) misses++
		}
		assertTrue(misses in 4..24, "some boxed 30° turns overshoot ($misses of 40)")
	}

	@Test
	fun `the session tempo drifts slowly by a few percent around 1`() {
		for (seed in 1L..10L) {
			HumanRotation.seed(seed)
			var sum = 0.0
			var low = Double.MAX_VALUE
			var high = -Double.MAX_VALUE
			var steepest = 0.0
			val samples = 3600
			for (second in 0 until samples) {
				val t = 1_000_000_000L * second + 5_000_000_000L
				val tempo = HumanRotation.tempo(t)
				sum += tempo
				low = minOf(low, tempo)
				high = max(high, tempo)
				steepest = max(steepest, abs(HumanRotation.tempo(t + 1_000_000_000L) - tempo))
			}
			assertTrue(low >= 0.92 - 1.0E-9 && high <= 1.08 + 1.0E-9, "seed $seed: tempo within ±8 % ($low..$high)")
			assertTrue(high - low > 0.04, "seed $seed: the tempo changes over an hour ($low..$high)")
			assertTrue(abs(sum / samples - 1.0) < 0.02, "seed $seed: about 1 on average (${sum / samples})")
			assertTrue(steepest < 0.006, "seed $seed: nearly the same for moves a second apart ($steepest)")
		}
	}
}
