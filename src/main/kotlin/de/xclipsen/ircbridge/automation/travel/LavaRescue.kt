package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.floor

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
) {
	/** A look and the click there; [sneak] for an etherwarp, [up] for a transmission into the air above, to aim again from there. */
	class Aim(val yaw: Float, val pitch: Float, val landing: Long, val sneak: Boolean, val ticks: Double, val up: Boolean = false)

	private val edges = LavaEdges(cells)
	private val refused = LongOpenHashSet()
	private var upRefused = false
	private var looks: List<Look>? = null
	private var next = 0
	private var best: Aim? = null

	private class Look(val yaw: Float, val pitch: Float, val ticks: Double)

	/** Every look was tried: an [aim] that is null now stays null from here. */
	val searched: Boolean get() = looks?.let { next >= it.size } == true

	/**
	 * The best click for a body with its feet at ([x], [y], [z]) whose camera looks at [yaw] and [pitch], or null: not found yet
	 * (a call looks for [NANOS_PER_TICK] and the next one goes on, the least turning first), or none ([searched]). Called on
	 * every tick until the click: a body that drifted off the line of its aim gets another one.
	 */
	fun aim(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): Aim? {
		val looks = looks ?: fan(x, y, z, yaw, pitch).also { looks = it }
		val start = System.nanoTime()
		while (next < looks.size) {
			val look = looks[next++]
			if (look.ticks >= price) next = looks.size
			consider(x, y, z, look, false)
			consider(x, y, z, look, true)
			if (System.nanoTime() - start > NANOS_PER_TICK) break
		}
		if (!searched) return null
		val found = best ?: return upwards(x, y, z, yaw, pitch)
		if (landing(x, y, z, found.yaw, found.pitch, found.sneak) == found.landing) return found
		restart()
		return null
	}

	private val price: Double get() = best?.ticks ?: Double.MAX_VALUE

	private fun consider(x: Double, y: Double, z: Double, look: Look, sneak: Boolean) {
		var ticks = look.ticks + if (sneak) SNEAK_TICKS else 0.0
		if (ticks >= price) return
		val landing = landing(x, y, z, look.yaw, look.pitch, sneak)
		if (landing == EtherwarpRays.NONE || refused.contains(landing)) return
		if (edges.ring(landing) == 1) ticks += EDGE_TICKS
		if (ticks < price) best = Aim(look.yaw, look.pitch, landing, sneak, ticks)
	}

	/** The dry stand a click with the camera at [yaw] and [pitch] leads to from here, or [EtherwarpRays.NONE]. */
	fun landing(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, sneak: Boolean): Long {
		val landing = when {
			sneak -> etherwarpLanding(x, y, z, yaw, pitch)
			transmission > 0.0 -> Transmission.landingCell(cells, x, y, z, yaw, pitch, transmission)
			else -> EtherwarpRays.NONE
		}
		return if (landing != EtherwarpRays.NONE && LiquidCells.kind(cells, landing) == LiquidCells.DRY) landing else EtherwarpRays.NONE
	}

	private fun etherwarpLanding(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): Long {
		if (etherwarp <= 0.0) return EtherwarpRays.NONE
		val eye = y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val look = EtherwarpRays.look(yaw, pitch)
		val target = EtherwarpRays.etherwarpTarget(cells, x, eye, z, look[0], look[1], look[2], etherwarp)
		if (target == EtherwarpRays.NONE || !EtherwarpRays.hitsRobustly(cells, x, eye, z, yaw, pitch, target, etherwarp)) return EtherwarpRays.NONE
		return EtherwarpRays.etherwarpLanding(cells, target)
	}

	/** Out of the lava at least, when a transmission straight up gets high enough to aim again while the body falls. */
	private fun upwards(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): Aim? {
		if (transmission <= 0.0 || upRefused) return null
		val end = Transmission.predict(cells, x, y, z, EtherwarpRays.STAND_EYE_HEIGHT, 0.0, 1.0, 0.0, transmission) ?: return null
		val landing = BlockPos.asLong(floor(end[0]).toInt(), floor(end[1]).toInt(), floor(end[2]).toInt())
		if (end[1] < y + MIN_RISE) return null
		return Aim(yaw, STRAIGHT_UP, landing, false, abs(STRAIGHT_UP - pitch) / TURN_PER_TICK, up = true)
	}

	/** The body is somewhere else, after a warp [Aim.up] for one: the search begins again. */
	fun restart() {
		looks = null
		next = 0
		best = null
	}

	/** The server did not take this click, or nothing came of it: the search begins again without its landing. */
	fun refuse(aim: Aim) {
		if (aim.up) upRefused = true else refused.add(aim.landing)
		restart()
	}

	private fun fan(x: Double, y: Double, z: Double, yaw: Float, pitch: Float): List<Look> {
		if (transmission <= 0.0 && etherwarp <= 0.0) return emptyList()
		val inLava = cells.flags(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) and WarpBlocks.LAVA != 0
		val pitches = if (inLava) PITCHES else PITCHES + PITCHES_DOWN
		val looks = ArrayList<Look>(YAWS * pitches.size)
		for (step in 0 until YAWS) for (to in pitches) {
			val turn = step * 360.0f / YAWS
			looks += Look(Mth.wrapDegrees(yaw + turn), to, maxOf(abs(Mth.wrapDegrees(turn)), abs(to - pitch)) / TURN_PER_TICK)
		}
		looks.sortBy { it.ticks }
		return looks
	}

	/**
	 * The shortest swim out of the lava for a body with its feet at ([x], [y], [z]): the lava's surface cells one after the
	 * other and the dry cell it climbs onto last ([LiquidCells.climbs]); null when there is none within [MAX_SWIM] blocks.
	 */
	fun shore(x: Double, y: Double, z: Double, physics: WalkPhysics): LongArray? {
		val start = surface(floor(x).toInt(), floor(y).toInt(), floor(z).toInt()) ?: return null
		val from = Long2LongOpenHashMap()
		from.put(start, start)
		var row = listOf(start)
		repeat(MAX_SWIM) {
			val further = ArrayList<Long>()
			for (cell in row) {
				val cx = BlockPos.getX(cell)
				val cy = BlockPos.getY(cell)
				val cz = BlockPos.getZ(cell)
				for (direction in 0 until 4) {
					val tx = cx + WalkCells.DIRECTIONS_X[direction]
					val tz = cz + WalkCells.DIRECTIONS_Z[direction]
					for (ty in cy + 2 downTo cy) if (LiquidCells.climbs(cells, cx, cy, cz, tx, ty, tz, physics)) return way(from, start, cell, BlockPos.asLong(tx, ty, tz))
					val side = surface(tx, cy, tz) ?: continue
					if (from.containsKey(side)) continue
					from.put(side, cell)
					further += side
				}
			}
			row = further
		}
		return null
	}

	private fun way(from: Long2LongOpenHashMap, start: Long, last: Long, shore: Long): LongArray {
		val way = arrayListOf(shore, last)
		while (way.last() != start) way += from.get(way.last())
		return way.reversed().toLongArray()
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
		private val PITCHES = floatArrayOf(-80.0f, -60.0f, -45.0f, -30.0f, -20.0f, -10.0f, 0.0f)
		/** From the air over the lava as well, after a warp [Aim.up] or as it falls. */
		private val PITCHES_DOWN = floatArrayOf(10.0f, 25.0f, 45.0f, 65.0f)
		private const val STRAIGHT_UP = -90.0f

		/** Degrees the camera turns in one tick of haste; what a sneak and a landing beside the lava cost in ticks. */
		private const val TURN_PER_TICK = 16.0
		private const val SNEAK_TICKS = 2.0
		private const val EDGE_TICKS = 10.0

		/** A way up of fewer blocks leaves no time to aim again. */
		private const val MIN_RISE = 8.0
		private const val MAX_SWIM = 12
		private const val MAX_DEPTH = 8
	}
}

/** Whether a trip goes on after a fall into lava, or the player is called (pure); lives as long as the bot, not one trip. */
internal class LavaGuard {
	enum class Verdict { GO_ON, WAIT, STOP }

	private var inside = false
	private var fellTick = NEVER
	private var again = false
	private var stoodTick = NEVER

	/**
	 * Every tick of a rescue: true when the player is called at once, because it takes too long, or [refusals] clicks were
	 * turned down and the bank is further than a short swim ([toShore] blocks of lava, [NO_SHORE] without one in reach).
	 * The rescue goes on all the same.
	 */
	fun inLava(tick: Long, refusals: Int, toShore: Int): Boolean {
		if (!inside) {
			again = tick - fellTick < AGAIN_TICKS
			fellTick = tick
			inside = true
		}
		return tick - fellTick >= MAX_RESCUE_TICKS || refusals >= MAX_REFUSALS && toShore > SHORE_NEAR
	}

	/** Every tick on a safe stand after a rescue until it is no longer [Verdict.WAIT]; [health] is the share left (0..1). */
	fun stands(tick: Long, health: Double): Verdict {
		if (inside) {
			inside = false
			stoodTick = tick
		}
		return when {
			again || health < LOW_HEALTH -> Verdict.STOP
			health < ENOUGH_HEALTH && tick - stoodTick < MAX_WAIT_TICKS -> Verdict.WAIT
			else -> Verdict.GO_ON
		}
	}

	/** Another world or a new life: the falls before no longer count. */
	fun reset() {
		inside = false
		fellTick = NEVER
	}

	companion object {
		/** A second fall this soon after the first is the same trap: 2 minutes, where coming back takes 10 to 40 seconds. */
		const val AGAIN_TICKS = 2_400L
		/** The next fall costs up to three hits of a fifth of the health each. */
		const val LOW_HEALTH = 0.5
		const val ENOUGH_HEALTH = 0.8
		const val MAX_WAIT_TICKS = 300L
		const val MAX_RESCUE_TICKS = 60L
		const val MAX_REFUSALS = 2
		const val SHORE_NEAR = 3
		const val NO_SHORE = Int.MAX_VALUE
		private const val NEVER = Long.MIN_VALUE / 2
	}
}
