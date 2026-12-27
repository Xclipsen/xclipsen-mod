package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * The way out for a body in lava (pure; needs no trip, so a module that only stands beside lava uses it too): [aim], tick by
 * tick, for the click of the AOTV that takes the least turning onto a safe stand, and [shore] for the feet meanwhile, or when
 * there is no AOTV. One of these per fall; what the server turned down is told with [refuse].
 */
internal class LavaRescue(
	private val cells: WarpCells,
	/** Range of an instant transmission and of an etherwarp, 0 for one the player cannot do now. */
	private val transmission: Double,
	private val etherwarp: Double,
	private val nanosPerTick: Long = NANOS_PER_TICK,
) {
	/**
	 * A look and the click there: an etherwarp onto the block [target] with [sneak], else a transmission; [up] for one into the air
	 * above, to aim again from there. [landing] is the feet cell after it, [point] what the camera turns to, however the body drifts.
	 */
	class Aim(
		val yaw: Float, val pitch: Float, val landing: Long, val sneak: Boolean, val ticks: Double, val point: DoubleArray, val up: Boolean = false,
		val target: Long = landing,
	)

	private val edges = LavaEdges(cells)
	private val rays = LadderRays.of(cells)
	private val refused = LongOpenHashSet()
	/** Stands the feet get somewhere from, and those on a rock in the lava, as far as they were looked at. */
	private val roomy = LongOpenHashSet()
	private val rocks = LongOpenHashSet()
	private var upRefused = false
	private var rose = false
	/** Every look of this search, the cheapest first, and the one to try next; null before a search. */
	private var looks: List<Look>? = null
	private var next = 0
	/** What was found, the cheapest first. */
	private val aims = PriorityQueue<Found>(compareBy { it.ticks })
	private var dropped = false
	private var fromX = 0.0
	private var fromY = 0.0
	private var fromZ = 0.0

	private class Look(val yaw: Float, val pitch: Float, val sneak: Boolean, val ticks: Double)

	/** [checked]: it is known by now whether [landing] is a rock in the lava. */
	private class Found(val look: Look, val landing: Long, val ticks: Double, val checked: Boolean = false)

	/** Every look was tried from about here and there is nothing. */
	val searched: Boolean get() = aims.isEmpty() && looks?.let { next >= it.size } == true

	/**
	 * The best click for a body with its feet at ([x], [y], [z]) whose camera looks at [yaw] and [pitch], or null: not found yet
	 * (a call looks for [nanosPerTick] and the next one goes on, the least turning first), or none ([searched]). Called on
	 * every tick until the click, with the aim the camera is turning to by now as [held]: it stays at that one as long as it leads
	 * out from here ([stays]), and only a stand takes the place of the way up. Once it does not, the search begins again from here
	 * and from where the camera is by then; so does one that is over.
	 */
	fun aim(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, held: Aim? = null): Aim? {
		val start = System.nanoTime()
		val kept = held?.let { stays(x, y, z, it) }
		if (kept != null && !kept.up) return kept
		if (held != null && kept == null) looks = null
		while (true) {
			// Looks that gave nothing from where the body was may do so by now: nothing was found, or what was found is lost.
			val drift = abs(x - fromX) + abs(y - fromY) + abs(z - fromZ)
			if (if (dropped) searched || aims.isEmpty() && drift >= DRIFTED else searched && drift >= SEARCH_AGAIN) looks = null
			val looks = looks ?: fan(x, y, z, yaw, pitch)
			if (searched) return kept ?: upwards(x, y, z, yaw, pitch)
			val best = aims.peek()
			if (best == null || next < looks.size && looks[next].ticks < best.ticks) {
				consider(x, y, z, looks[next++])
			} else if (landing(x, y, z, best.look) != best.landing) {
				aims.poll()
				// The stand beside may be as good, for a body that only drifted a little.
				if (!consider(x, y, z, best.look)) dropped = true
			} else if (!best.checked) {
				// Only for the best one: looking around a stand costs as much as ten looks.
				aims.poll()
				aims.add(Found(best.look, best.landing, best.ticks + if (leadsOn(best.landing)) 0.0 else ROCK_TICKS, checked = true))
			} else {
				return aimAt(x, y, z, best)
			}
			if (!searched && System.nanoTime() - start > nanosPerTick) return kept
		}
	}

	/** [held] from where the body is now: itself, the stand the same line leads to by now, or null when there is none any more. */
	private fun stays(x: Double, y: Double, z: Double, held: Aim): Aim? {
		val point = held.point
		val eye = y + if (held.sneak) EtherwarpRays.SNEAK_EYE_HEIGHT else EtherwarpRays.STAND_EYE_HEIGHT
		// Right over the head every bit of drift would turn the camera all the way around.
		val (yaw, pitch) = if (held.up) floatArrayOf(held.yaw, held.pitch) else EtherwarpRays.rotationTo(x, eye, z, point[0], point[1], point[2])
		if (held.sneak) return held.takeIf { etherwarpTarget(x, y, z, yaw, pitch) == held.target }
		val landing = if (held.up) Transmission.landingCell(cells, x, y, z, yaw, pitch, transmission) else landing(x, y, z, yaw, pitch, sneak = false)
		if (landing == EtherwarpRays.NONE || refused.contains(landing) || held.up && !rises(y, landing)) return null
		return if (landing == held.landing) held else Aim(held.yaw, held.pitch, landing, false, held.ticks, point, held.up)
	}

	/** Puts what a click with this [look] gives into [aims]; false when it leads to no stand. */
	private fun consider(x: Double, y: Double, z: Double, look: Look): Boolean {
		val landing = landing(x, y, z, look)
		if (landing == EtherwarpRays.NONE || refused.contains(landing)) return false
		return aims.add(Found(look, landing, look.ticks + if (atEdge(landing)) EDGE_TICKS else 0.0))
	}

	private fun atEdge(landing: Long): Boolean = edges.ring(landing) == 1

	/**
	 * The aim for what was [found]. For a transmission the camera turns to the middle of the angles above and below the look that
	 * lead to a stand too, if they can not right beside the lava: at the rim of them the body bobs out of them again before the
	 * camera is there.
	 */
	private fun aimAt(x: Double, y: Double, z: Double, found: Found): Aim {
		val look = found.look
		val target = if (look.sneak) etherwarpTarget(x, y, z, look.yaw, look.pitch) else found.landing
		var pitch = look.pitch
		if (!look.sneak) {
			val edge = atEdge(target)
			fun beside(way: Int) = (1..BESIDE).takeWhile { step ->
				val landing = landing(x, y, z, look.yaw, look.pitch + way * step * BESIDE_DEGREES, sneak = false)
				landing != EtherwarpRays.NONE && !refused.contains(landing) && (edge || !atEdge(landing))
			}.size
			pitch += (beside(1) - beside(-1)) * BESIDE_DEGREES / 2
		}
		val eye = y + if (look.sneak) EtherwarpRays.SNEAK_EYE_HEIGHT else EtherwarpRays.STAND_EYE_HEIGHT
		val far = hypot(hypot(BlockPos.getX(target) + 0.5 - x, BlockPos.getZ(target) + 0.5 - z), BlockPos.getY(target) + 0.5 - eye)
		val direction = EtherwarpRays.look(look.yaw, pitch)
		val point = doubleArrayOf(x + direction[0] * far, eye + direction[1] * far, z + direction[2] * far)
		return Aim(look.yaw, look.pitch, found.landing, look.sneak, found.ticks, point, target = target)
	}

	/** From [landing] on there is more ground than a rock in the lava, where the trip would end. */
	private fun leadsOn(landing: Long): Boolean {
		if (roomy.contains(landing)) return true
		if (rocks.contains(landing)) return false
		val around = WalkSearch(cells, landing, maxNodes = ROOM).apply { runAll() }
		val room = around.settled >= ROOM
		around.forEachSettled { cell, _ -> (if (room) roomy else rocks).add(cell) }
		return room
	}

	private fun landing(x: Double, y: Double, z: Double, look: Look): Long = landing(x, y, z, look.yaw, look.pitch, look.sneak)

	/** The dry stand a click with the camera at [yaw] and [pitch] leads to from here, or [EtherwarpRays.NONE]. */
	fun landing(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, sneak: Boolean): Long {
		val landing = when {
			sneak -> etherwarpTarget(x, y, z, yaw, pitch).let { if (it == EtherwarpRays.NONE) it else EtherwarpRays.etherwarpLanding(cells, it) }
			transmission > 0.0 -> Transmission.landingCell(cells, x, y, z, yaw, pitch, transmission)
			else -> EtherwarpRays.NONE
		}
		return if (landing != EtherwarpRays.NONE && LiquidCells.kind(cells, landing) == LiquidCells.DRY) landing else EtherwarpRays.NONE
	}

	private fun etherwarpTarget(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): Long {
		if (etherwarp <= 0.0) return EtherwarpRays.NONE
		val eye = y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val look = EtherwarpRays.look(yaw, pitch)
		val target = EtherwarpRays.etherwarpTarget(rays, x, eye, z, look[0], look[1], look[2], etherwarp)
		return if (target != EtherwarpRays.NONE && EtherwarpRays.hitsRobustly(rays, x, eye, z, yaw, pitch, target, etherwarp)) target else EtherwarpRays.NONE
	}

	/** Out of the lava at least, when a transmission straight up gets high enough to aim again while the body falls. */
	private fun upwards(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): Aim? {
		if (transmission <= 0.0 || upRefused) return null
		// From up there was nothing in reach the last time: leans out from under what is above, if there is room beside it.
		if (rose) for (turn in LEAN_TURNS) up(x, y, z, Mth.wrapDegrees(yaw + turn), LEANING, maxOf(abs(turn), abs(LEANING - pitch)))?.let { return it }
		return up(x, y, z, yaw, STRAIGHT_UP, abs(STRAIGHT_UP - pitch))
	}

	private fun up(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, turn: Float): Aim? {
		val eye = EtherwarpRays.STAND_EYE_HEIGHT
		val look = EtherwarpRays.look(yaw, pitch)
		val end = Transmission.predict(cells, x, y, z, eye, look[0], look[1], look[2], transmission) ?: return null
		if (end[1] < y + MIN_RISE) return null
		val landing = BlockPos.asLong(floor(end[0]).toInt(), floor(end[1]).toInt(), floor(end[2]).toInt())
		val point = doubleArrayOf(x + look[0] * transmission, y + eye + look[1] * transmission, z + look[2] * transmission)
		return Aim(yaw, pitch, landing, false, turn / TURN_PER_TICK, point, up = true)
	}

	/** The click [aim] brought the body where it leads. */
	fun landed(aim: Aim) {
		if (aim.up) rose = true
	}

	/** The server did not take this click, or nothing came of it: the search begins again without its landing. */
	fun refuse(aim: Aim) {
		if (aim.up) upRefused = true else refused.add(aim.landing)
		looks = null
	}

	/** A new search from here: every look and what it costs to turn there, for each of the two clicks the player can do. */
	private fun fan(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): List<Look> {
		fun lavaAt(height: Double) = cells.flags(floor(x).toInt(), floor(height).toInt(), floor(z).toInt()) and WarpBlocks.LAVA != 0
		// From inside the lava only what is over it can be seen; swimming, the eye sees a low shore, and in the air all below.
		val lowest = if (lavaAt(y + EtherwarpRays.STAND_EYE_HEIGHT)) 0.0f else if (lavaAt(y)) 25.0f else 90.0f
		val found = ArrayList<Look>()
		for (step in 0 until YAWS) for (to in PITCHES) {
			if (to > lowest) continue
			val turn = Mth.wrapDegrees(step * 360.0f / YAWS)
			val ticks = maxOf(abs(turn), abs(to - pitch)) / TURN_PER_TICK
			if (transmission > 0.0) found += Look(Mth.wrapDegrees(yaw + turn), to, false, ticks)
			if (etherwarp > 0.0) found += Look(Mth.wrapDegrees(yaw + turn), to, true, ticks + SNEAK_TICKS)
		}
		found.sortBy { it.ticks }
		looks = found
		next = 0
		aims.clear()
		dropped = false
		fromX = x
		fromY = y
		fromZ = z
		return found
	}

	/**
	 * The shortest swim out of the lava for a body with its feet at ([x], [y], [z]): the lava's surface cells one after the
	 * other and the dry cell it climbs onto last ([LiquidCells.climbs]); null when there is none within [MAX_SWIM] blocks.
	 */
	fun shore(x: Double, y: Double, z: Double, physics: WalkPhysics): LongArray? {
		val start = surface(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) ?: return null
		return LiquidCells.way(start, MAX_SWIM + 1, { cells.flags(BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) and WarpBlocks.LAVA == 0 }) { cx, cy, cz, tx, tz ->
			(cy + 2 downTo cy).firstOrNull { LiquidCells.climbs(cells, cx, cy, cz, tx, it, tz, physics) }?.let { BlockPos.asLong(tx, it, tz) } ?: surface(tx, cy, tz)
		}
	}

	/** The top lava cell of the column, from a block below to [MAX_DEPTH] above [y], with room for a head over it. */
	private fun surface(x: Int, y: Int, z: Int): Long? {
		var cy = if (cells.flags(x, y, z) and WarpBlocks.LAVA != 0) y else y - 1
		if (cells.flags(x, cy, z) and WarpBlocks.LAVA == 0) return null
		while (cy < y + MAX_DEPTH && cells.flags(x, cy + 1, z) and WarpBlocks.LAVA != 0) cy++
		return if (WalkCells.passable(cells.flags(x, cy + 1, z))) BlockPos.asLong(x, cy, z) else null
	}

	companion object {
		/** 2 ms, and the look that is begun by then (up to 0.1 ms). */
		private const val NANOS_PER_TICK = 2_000_000L
		private const val YAWS = 24
		private val PITCHES = floatArrayOf(-80.0f, -60.0f, -45.0f, -30.0f, -20.0f, -10.0f, 0.0f, 10.0f, 25.0f, 45.0f, 65.0f)
		private const val STRAIGHT_UP = -90.0f
		private const val LEANING = -60.0f
		private val LEAN_TURNS = floatArrayOf(0.0f, 90.0f, -90.0f, 180.0f)

		/** So many angles above and below a look are tried for the middle of those that lead out, so far from each other. */
		private const val BESIDE = 5
		private const val BESIDE_DEGREES = 2.0f

		/** So many cells around a stand are no rock. */
		private const val ROOM = 40

		/** Degrees the camera turns in one tick of haste; what a sneak, a landing beside the lava and one on a rock in it cost in ticks. */
		private const val TURN_PER_TICK = 16.0
		private const val SNEAK_TICKS = 2.0
		private const val EDGE_TICKS = 10.0
		private const val ROCK_TICKS = 10.0

		/**
		 * How far the body is from where a search began before the next one does: after one without a result, and when the last
		 * aim is lost, where a body that has not drifted at all yet goes on with the looks that are left.
		 */
		private const val SEARCH_AGAIN = 1.0
		private const val DRIFTED = 0.25

		/** A way up of fewer blocks leaves no time to aim again; a range of 8 lifts the feet by 7.6 to 8.6. */
		private const val MIN_RISE = 7.0
		private const val MAX_SWIM = 12
		private const val MAX_DEPTH = 8

		/** A transmission from [y] to the feet cell [landing] gets the body high enough to aim again. */
		fun rises(y: Double, landing: Long): Boolean = BlockPos.getY(landing) >= y + MIN_RISE - 1.0
	}
}

/** Whether a trip goes on after a fall into lava, or the player is called (pure); lives as long as the bot, not one trip. */
internal class LavaGuard {
	enum class Verdict { GO_ON, WAIT, STOP }

	private var inside = false
	private var fellTick = NEVER
	private var again = false
	private var stoodTick = NEVER
	private var hurtTick = NEVER
	private var lastHealth = 0.0

	/** Every tick of a rescue. */
	fun inLava(tick: Long) {
		if (inside) return
		again = tick - fellTick < AGAIN_TICKS
		fellTick = tick
		inside = true
	}

	/**
	 * Every tick on a safe stand after a rescue until it is no longer [Verdict.WAIT]: for the health ([health]: the share left,
	 * 0..1) to stop falling, whatever the body burns with, but not for long, as nobody knows how much of that is still to come.
	 */
	fun stands(tick: Long, health: Double): Verdict {
		if (inside) {
			inside = false
			stoodTick = tick
			lastHealth = health
			hurtTick = tick
		}
		if (health < lastHealth) hurtTick = tick
		lastHealth = health
		return when {
			again || health < LOW_HEALTH -> Verdict.STOP
			tick - hurtTick < QUIET_TICKS && tick - stoodTick < MAX_WAIT_TICKS -> Verdict.WAIT
			else -> Verdict.GO_ON
		}
	}

	companion object {
		/** A second fall this soon after the first is the same trap: 2 minutes, where coming back takes 10 to 40 seconds. */
		const val AGAIN_TICKS = 2_400L
		/** The next fall costs up to three hits of a fifth of the health each. */
		const val LOW_HEALTH = 0.5
		/** Lava hits every 10 ticks and fire every 20: without a hit for so long there is none to come. */
		const val QUIET_TICKS = 25L
		const val MAX_WAIT_TICKS = 100L
		private const val NEVER = Long.MIN_VALUE / 2
	}
}
