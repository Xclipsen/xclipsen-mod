package de.xclipsen.ircbridge.automation.travel.bench

import de.xclipsen.ircbridge.automation.HumanRotation
import kotlin.math.abs
import kotlin.math.floor

/**
 * Hypixel timings the benchmark replays routes with (all in client ticks). They model what the bot does (see
 * `HideonleafBot`: aim, settle, click, teleport wait, walking) with Hypixel's numbers where they were measured
 * (docs/hideonleaf-planner.md, "Timing model"), independent of any planner's own cost model: old and new planner
 * routes are timed by the same yardstick.
 */
internal class BenchTiming(
	/** Click to the landing being seen (position packet): Hypixel mean 4.8 t, n=41 (2026-12-05). */
	val teleportLatency: Double = 4.8,
	/** After the position packet the feet are on the ground (and at rest) with the next player tick. */
	val groundTicks: Double = 1.0,
	/** The camera starts turning to the next hop this long after a teleport click (bot PRETURN_DELAY_TICKS). */
	val preTurnDelay: Double = 2.0,
	/**
	 * From the camera settling to the click: half a tick until the tick check sees it, the settle ticks beyond the first
	 * (etherwarp 1, transmission 2) and the human extra (+1 at 25 %, +2 at 7 %: 0.39 on average).
	 */
	val etherClickTicks: Double = 0.5 + 0.0 + 0.39,
	val aotvClickTicks: Double = 0.5 + 1.0 + 0.39,
	/** Sneak pressed for an etherwarp that does not follow another one (sent with the next movement packet). */
	val sneakTicks: Double = 1.0,
	/** Hypixel movement speed attribute (Speed 350); the sim preset uses 0.4. */
	val movementSpeed: Double = 0.35,
	/** Ticks lost per jumped-up block and per dropped block while walking (air control, landing). */
	val jumpTicks: Double = 2.0,
	val dropTicksPerBlock: Double = 0.5,
	/** Mana: max and regeneration per tick (Hypixel action bar: 1,362 max, +38/s). */
	val maxMana: Double = 1362.0,
	val manaRegenPerTick: Double = 1.9,
	/** SELECT waits a tick before it plans; the plan reaches the client thread mid-tick and acts on the next one. */
	val selectTicks: Double = 1.0,
	val callbackTicks: Double = 0.5,
	/** One failing aim attempt (the bot tries [MAX_AIM_ATTEMPTS] times, a tick each, before it replans). */
	val aimAttemptTicks: Double = 1.0,
	/** Stepping back into the planned cell with sneaking WASD after a landing off its centre (correctIntoFromCell). */
	val correctTicksPerBlock: Double = 8.0,
	val correctBaseTicks: Double = 4.0,
) {
	/** Ground blocks per tick sprinting (bot GROUND_BLOCKS_PER_SPEED): attribute × 1.3 × 0.98 / (1 - 0.546). */
	val sprintBlocksPerTick: Double
		get() = movementSpeed * SPRINT * INPUT / (1.0 - GROUND_DRAG)

	/** Ticks until a precise camera turn of [degrees] has settled (measured on [HumanRotation], see [turnTable]). */
	fun turnTicks(degrees: Double): Double {
		val angle = abs(degrees).coerceAtMost(TURN_ANGLES.last())
		if (angle < 1.0E-3) return 0.0
		var index = 0
		while (index < TURN_ANGLES.size - 2 && TURN_ANGLES[index + 1] < angle) index++
		val low = TURN_ANGLES[index]
		val high = TURN_ANGLES[index + 1]
		val fraction = ((angle - low) / (high - low)).coerceIn(0.0, 1.0)
		return turnTable[index] + (turnTable[index + 1] - turnTable[index]) * fraction
	}

	/** Ticks a fall of [blocks] takes (gravity 0.08 b/t², drag 0.98), at least one tick for any drop. */
	fun fallTicks(blocks: Double): Double {
		if (blocks <= 1.0E-3) return 0.0
		var velocity = 0.0
		var fallen = 0.0
		var ticks = 0
		while (fallen < blocks && ticks < 200) {
			velocity = (velocity + 0.08) * 0.98
			fallen += velocity
			ticks++
		}
		return ticks.toDouble()
	}

	/**
	 * One walk run of [length] blocks along the planned cells, the bot's way (tickWalk): sprint while more than 3
	 * blocks are left, release forward to brake when the coast would reach the last cell, done within the arrival
	 * radius. Returns the ticks until the last cell counts as reached and the ticks the feet then need to come to rest
	 * (a teleport click needs them at rest; the camera can turn meanwhile).
	 */
	fun walk(length: Double): DoubleArray {
		val walkAcceleration = movementSpeed * INPUT
		var travelled = 0.0
		var velocity = 0.0
		var ticks = 0
		while (ticks < 400) {
			val remaining = length - travelled
			if (remaining < maxOf(0.4, velocity * 0.6)) break
			val braking = remaining < velocity * BRAKING_FACTOR + 0.2
			val acceleration = if (braking) 0.0 else walkAcceleration * if (remaining > 3.0) SPRINT else 1.0
			val step = velocity + acceleration
			travelled += step
			velocity = step * GROUND_DRAG
			ticks++
		}
		var rest = 0
		while (velocity >= REST_MOTION && rest < 100) {
			velocity *= GROUND_DRAG
			rest++
		}
		return doubleArrayOf(ticks.toDouble(), rest.toDouble())
	}

	companion object {
		val TURN_ANGLES = doubleArrayOf(0.0, 0.1, 0.25, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 30.0, 45.0, 60.0, 90.0, 120.0, 150.0, 180.0)
		const val MAX_AIM_ATTEMPTS = 3
		private const val SPRINT = 1.3
		private const val INPUT = 0.98
		private const val GROUND_DRAG = 0.6 * 0.91
		private const val BRAKING_FACTOR = 1.3
		private const val REST_MOTION = 0.003

		/** Mean ticks to a precise settle per [TURN_ANGLES] entry, measured once per JVM on the real pursuit. */
		val turnTable: DoubleArray by lazy { measureTurns() }

		private fun measureTurns(): DoubleArray {
			val fps = 60
			val frameNs = 1_000_000_000L / fps
			val samples = 24
			return DoubleArray(TURN_ANGLES.size) { index ->
				val angle = TURN_ANGLES[index]
				if (angle == 0.0) return@DoubleArray 0.0
				var total = 0.0
				for (sample in 0 until samples) {
					HumanRotation.clear()
					HumanRotation.seed(1_000L + sample)
					var now = 1_000_000_000L
					// Mostly yaw, some pitch, like hop-to-hop turns.
					val share = (sample % 4) / 6.0
					val targetYaw = (angle * (1.0 - share)).toFloat()
					val targetPitch = (angle * share).coerceAtMost(80.0).toFloat()
					var yaw = 0.0f
					var pitch = 0.0f
					HumanRotation.aim(yaw, pitch, targetYaw, targetPitch, now)
					var frames = 0
					while (frames < fps * 3) {
						now += frameNs
						frames++
						HumanRotation.step(yaw, pitch, now)
						yaw = HumanRotation.outYaw
						pitch = HumanRotation.outPitch
						// Exactly on the (unwrapped) target: a 180° yaw turn ends at -180.
						if (HumanRotation.settledOn(yaw, pitch)) break
					}
					total += frames.toDouble() / fps * 20.0
				}
				HumanRotation.clear()
				floor(total / samples * 100.0) / 100.0
			}
		}
	}
}
