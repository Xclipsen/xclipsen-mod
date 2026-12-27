package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.TravelKeys
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs

/**
 * The bursts in which a sneaking player shifts along a line while mining (pure, a step per tick). The movement keys go down
 * once the crosshair has moved ahead of the feet, after a longer stand a little is enough, after a long one nothing is
 * needed, or little ore is left in reach. They go up again when the feet have caught up, too much ore would be left behind
 * or the burst has lasted long enough ([tick]). Which keys is read from the look: W, A, D or W with a side key, whatever
 * leads along the way, never S ([steer]). Every threshold is drawn anew per burst.
 */
internal class SneakStride(private val random: Random = Random()) {
	/** Keys now: 1 forward; 1 left, -1 right; both 0 between bursts. */
	var forward = 0
		private set
	var left = 0
		private set
	/** A burst runs. */
	var going = false
		private set
	var bursts = 0
		private set

	private var now = 0L
	private var held = 0
	private var pauseUntil = 0L
	/** With little ore in reach the next burst comes this early. */
	private var scarceUntil = 0L
	/** How far the crosshair is ahead of the feet, smoothed. */
	var lead = 0.0
		private set
	private var pressAt = 0.0
	private var releaseAt = 0.0
	/** The lead with which the burst ends: [releaseAt], or lower when it began with little. */
	private var enough = 0.0
	/** The burst leaves ore behind: the feet had stood long enough for it. */
	private var leaves = false
	private var longest = 0
	private var wrongTicks = 0
	/** The keys of the pair before, held on for a tick or two while the new one goes down. */
	private var oldForward = 0
	private var oldLeft = 0
	private var overlapUntil = 0L

	init {
		draw()
	}

	/**
	 * One tick. The crosshair's block is [ahead] blocks further along than the feet (NaN: no block), [inReach] blocks of ore are
	 * in reach, [behind] of them would be left behind, and the feet have [room] blocks to go. True while the keys are to be
	 * down ([steer] says which).
	 */
	fun tick(ahead: Double, inReach: Int, behind: Int, room: Double): Boolean {
		now++
		lead += LEAD_SHARE * ((if (ahead.isNaN()) NOTHING_AHEAD else ahead) - lead)
		val scarce = inReach < ENOUGH_ORE
		// Where enough lies ahead, what stays behind is no loss: it is still there on the way back.
		val plenty = inReach - behind >= PLENTY_AHEAD
		if (going) {
			held++
			if (held < MIN_HELD) return true
			val caughtUp = !scarce && (lead < enough || behind >= MANY_BEHIND && !plenty && !leaves)
			if (caughtUp || room <= 0.0 || held >= longest) release(scarce)
		} else {
			val patience = ((now - pauseUntil) / PATIENCE_TICKS).coerceIn(0.0, 1.0)
			// Ore grows back beside the feet as fast as they mine it: without this they would never leave it.
			val stood = now - pauseUntil >= LONG_STAND
			val wanted = stood || now >= pauseUntil && lead > pressAt - PATIENCE_LEAD * patience && (behind <= FEW_BEHIND || plenty)
			if (room >= MIN_ROOM && (wanted || scarce && now >= scarceUntil)) {
				going = true
				enough = minOf(releaseAt, lead - MIN_CATCH_UP)
				leaves = stood
				held = 0
				bursts++
			}
		}
		return going
	}

	/** A tick of a burst that has to go on whatever the crosshair does: the body is between two floors. */
	fun hold() {
		now++
		held++
	}

	/** Before a step: a burst that is already long ends here, true, and the next one, a moment later, takes the step. */
	fun breathe(): Boolean {
		if (!going || held < LONG_BEFORE_STEP) return false
		release(scarce = true)
		return true
	}

	/** Keys up for the next [ticks] at least (the end of the line, a shove, a throw). */
	fun rest(ticks: Int) {
		release(false)
		pauseUntil = now + ticks
		scarceUntil = pauseUntil
	}

	/** Ticks of rest at the end of the line before the way back. */
	fun turnTicks(): Int = between(MIN_TURN_TICKS, MAX_TURN_TICKS)

	/**
	 * The keys that lead along ([dx], [dz]) for a camera at [yaw]. A pair stays down until it has been clearly wrong for some
	 * ticks, and rolls into the next one; [exact], at a step, it changes at once. False with the keys up when the way leads
	 * behind the look: no player walks there.
	 */
	fun steer(yaw: Float, dx: Double, dz: Double, exact: Boolean = false): Boolean {
		val wanted = EtherwarpRays.yawOf(dx, dz)
		var best = 0
		for (at in KEYS.indices) if (off(yaw, KEYS[at], wanted) < off(yaw, KEYS[best], wanted)) best = at
		val pressed = current
		if (off(yaw, KEYS[best], wanted) > BEHIND_DEGREES) {
			// The look swings past: what was just pressed goes on for its few ticks.
			if (pressed >= 0 && !exact && ++pressedTicks < MIN_HELD) return true
			up()
			return false
		}
		pressedTicks = if (pressed < 0) 1 else pressedTicks + 1
		if (pressed < 0 || exact) {
			current = best
			wrongTicks = 0
			overlapUntil = 0L
		} else if (best != pressed) {
			wrongTicks = if (off(yaw, KEYS[pressed], wanted) > KEEP_DEGREES) wrongTicks + 1 else 0
			if (wrongTicks >= WRONG_TICKS) {
				oldForward = KEYS[pressed][0]
				oldLeft = KEYS[pressed][1]
				overlapUntil = now + between(1, 2)
				current = best
				wrongTicks = 0
			}
		} else {
			wrongTicks = 0
		}
		forward = KEYS[current][0]
		left = KEYS[current][1]
		if (now < overlapUntil) {
			forward = maxOf(forward, oldForward)
			if (left == 0) left = oldLeft
		}
		return true
	}

	/** Another pair than [steer]'s, the one nearest to the way ([dx], [dz]) that [fits]; without any the burst ends, false. */
	fun reroute(yaw: Float, dx: Double, dz: Double, fits: () -> Boolean): Boolean {
		val wanted = EtherwarpRays.yawOf(dx, dz)
		val tried = current
		overlapUntil = 0L
		wrongTicks = 0
		for (at in KEYS.indices.sortedBy { off(yaw, KEYS[it], wanted) }) {
			if (at == tried || off(yaw, KEYS[at], wanted) > REROUTE_DEGREES) continue
			current = at
			forward = KEYS[at][0]
			left = KEYS[at][1]
			if (fits()) return true
		}
		release(scarce = true)
		return false
	}

	/** The pair that is down, an index of [KEYS], or -1, and for how many ticks some pair has been. */
	private var current = -1
	private var pressedTicks = 0

	private fun off(yaw: Float, keys: IntArray, wanted: Float): Float = abs(Mth.wrapDegrees(TravelKeys.keyDirection(yaw, keys[0], keys[1]) - wanted))

	private fun release(scarce: Boolean) {
		if (going) {
			pauseUntil = now + between(MIN_PAUSE, MAX_PAUSE)
			scarceUntil = now + between(MIN_SCARCE_PAUSE, MAX_SCARCE_PAUSE)
			if (scarce) pauseUntil = scarceUntil
			draw()
		}
		going = false
		up()
	}

	private fun up() {
		current = -1
		forward = 0
		left = 0
		overlapUntil = 0L
	}

	private fun draw() {
		pressAt = between(MIN_PRESS, MAX_PRESS)
		releaseAt = between(MIN_RELEASE, MAX_RELEASE)
		longest = between(MIN_LONGEST, MAX_LONGEST)
	}

	private fun between(min: Double, max: Double): Double = min + random.nextDouble() * (max - min)
	private fun between(min: Int, max: Int): Int = min + random.nextInt(max - min + 1)

	private companion object {
		/** W, W+A, A, W+D, D as forward and left. */
		val KEYS = arrayOf(intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(1, -1), intArrayOf(0, -1))

		/** The crosshair jumps from block to block; the feet follow its average of about five ticks. */
		const val LEAD_SHARE = 0.18
		/** Without a block the eyes look this far (blocks) ahead for the next one. */
		const val NOTHING_AHEAD = 3.5

		// Blocks between crosshair and feet at which a burst begins and ends, ticks it lasts and ticks to the next one: la's own
		// bursts are 0.1 to 0.7 s long, 0.6 to 1.75 s apart and cover 1 to 4 blocks.
		const val MIN_PRESS = 1.0
		const val MAX_PRESS = 1.9
		const val MIN_RELEASE = -0.2
		const val MAX_RELEASE = 0.6
		/** After this many ticks beyond the pause a burst begins with this much less lead. */
		const val PATIENCE_TICKS = 24.0
		const val PATIENCE_LEAD = 1.8
		/** After this many ticks beyond the pause the feet go on whatever they leave behind. */
		const val LONG_STAND = 36L
		/** A burst takes the feet at least this much closer to (or past) the crosshair. */
		const val MIN_CATCH_UP = 1.0
		const val MIN_HELD = 4
		const val MIN_LONGEST = 8
		const val MAX_LONGEST = 16
		/** The way over a step takes another 6 to 10 ticks. */
		const val LONG_BEFORE_STEP = 8
		const val MIN_PAUSE = 8
		const val MAX_PAUSE = 34
		const val MIN_SCARCE_PAUSE = 4
		const val MAX_SCARCE_PAUSE = 7
		const val MIN_TURN_TICKS = 3
		const val MAX_TURN_TICKS = 12

		/** Fewer blocks in reach than this and the feet go on whatever the crosshair does. */
		const val ENOUGH_ORE = 4
		/** No burst begins with more ore than this about to be left behind, and one ends with this much. */
		const val FEW_BEHIND = 3
		const val MANY_BEHIND = 6
		/** Unless this many blocks in reach lie ahead. */
		const val PLENTY_AHEAD = 6
		/** No burst for less way than this. */
		const val MIN_ROOM = 0.5

		/** A pair this far off the way, for this many ticks, makes room for a better one. */
		const val KEEP_DEGREES = 40.0f
		const val WRONG_TICKS = 3
		/** The nearest key still leads this far off the way: it lies behind the player. */
		const val BEHIND_DEGREES = 50.0f
		/** Around a corner of the line a pair may lead this far off the way. */
		const val REROUTE_DEGREES = 100.0f
	}
}
