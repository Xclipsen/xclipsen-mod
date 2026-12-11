package de.xclipsen.ircbridge.spotfarm

import java.util.Locale
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Which hotbar slot hits the own Revenant boss hardest (decision 31): the candidate weapons take turns for
 * [hitsPerWindow] landed hits each, the boss's health drop between two nametag readings counts for the weapon in hand
 * (its regeneration added back), a reading that shows the boss healed (a TNT hit heals 500k) is thrown away with its
 * hits, and once every candidate had its window the one with the most damage per hit stays for the run. Pure.
 */
internal class SpotFarmBossWeapons(private val hitsPerWindow: Int = HITS_PER_WINDOW) {
	private var candidates = IntArray(0)
	private var index = 0
	private val damage = DoubleArray(9)
	private val hits = IntArray(9)
	private var lastHealth = Double.NaN
	private var lastMs = 0L
	private var hitsSinceReading = 0
	private var regenPerSecond = 0.0

	/** The chosen slot (0..8), or -1 while measuring. */
	var chosen = -1
		private set

	/** Starts measuring [slots] (0..8, in order) unless a slot is chosen already; one candidate is chosen at once. */
	fun begin(slots: IntArray, regenPerSecond: Double) {
		this.regenPerSecond = regenPerSecond.coerceAtLeast(0.0)
		lastHealth = Double.NaN
		hitsSinceReading = 0
		if (chosen >= 0 && chosen in slots) return
		val distinct = slots.distinct().filter { it in 0..8 }.toIntArray()
		candidates = distinct
		index = 0
		damage.fill(0.0)
		hits.fill(0)
		chosen = if (distinct.size <= 1) distinct.firstOrNull() ?: -1 else -1
	}

	/** The slot to hit with now. */
	fun slot(fallback: Int): Int = when {
		chosen >= 0 -> chosen
		candidates.isEmpty() -> fallback
		else -> candidates[index.coerceAtMost(candidates.size - 1)]
	}

	/** A hit of ours landed on the boss. */
	fun onHit() {
		hitsSinceReading++
	}

	/** A health reading of the boss's nametag at [nowMs]. */
	fun onHealth(health: Double, nowMs: Long) {
		if (!health.isFinite()) return
		val previous = lastHealth
		val seconds = (nowMs - lastMs).coerceAtLeast(0L) / 1000.0
		lastHealth = health
		lastMs = nowMs
		if (previous.isNaN() || chosen >= 0 || candidates.isEmpty()) {
			hitsSinceReading = 0
			return
		}
		val regen = regenPerSecond * seconds
		val drop = previous - health + regen
		val slot = candidates[index]
		if (health > previous + regen + HEAL_TOLERANCE * previous) {
			// Healed (a TNT hit, a heal ability): the segment says nothing about our damage.
			hitsSinceReading = 0
			return
		}
		if (hitsSinceReading > 0) {
			damage[slot] += drop.coerceAtLeast(0.0)
			hits[slot] += hitsSinceReading
		}
		hitsSinceReading = 0
		if (hits[slot] < hitsPerWindow) return
		index++
		if (index < candidates.size) return
		chosen = candidates.maxByOrNull { damage[it] / hits[it].coerceAtLeast(1) } ?: candidates[0]
	}

	/** Damage per hit measured for [slot], or null before a hit of it counted. */
	fun damagePerHit(slot: Int): Double? = if (slot in 0..8 && hits[slot] > 0) damage[slot] / hits[slot] else null

	fun reset() {
		candidates = IntArray(0)
		index = 0
		damage.fill(0.0)
		hits.fill(0)
		lastHealth = Double.NaN
		hitsSinceReading = 0
		chosen = -1
	}

	fun statusText(): String = buildString {
		if (candidates.isEmpty() && chosen < 0) return "not measured"
		append(if (chosen >= 0) "slot ${chosen + 1} chosen" else "measuring slot ${slot(0) + 1}")
		val measured = candidates.filter { hits[it] > 0 }
		if (measured.isNotEmpty()) {
			append(" (")
			append(measured.joinToString(", ") { String.format(Locale.ROOT, "slot %d %.0f/hit over %d hits", it + 1, damage[it] / hits[it], hits[it]) })
			append(')')
		}
	}

	companion object {
		const val HITS_PER_WINDOW = 10
		/** Readings round (1.2M): a rise within this share of the health is no heal. */
		const val HEAL_TOLERANCE = 0.01
	}
}

/**
 * The T5 boss's dodges (decision 30): step off the blocks of a TNT circle the shortest safe way, and leave the
 * Thermonuclear blast ([FLEE_RADIUS] around the boss, its lightning strikes within 7 blocks) until it went off. Pure:
 * the marked columns and the step check come in as functions; keys are [SpotFarmSpacing] bits.
 */
internal object SpotFarmSlayerDodge {
	/** Thermonuclear's lightning strikes within 7 blocks of the boss: 2 more for the boss's moves. */
	const val FLEE_RADIUS = 9.0
	/** The player's box half-width: every corner must stand clear of the marks. */
	const val HALF_WIDTH = 0.3
	/** A walked flight ends this far from the blast's centre: past the radius, with room for the boss's moves. */
	const val FLEE_ROUTE_RADIUS = 10.5
	/** The circle appears under the player's feet: from its centre the edge can lie several blocks away. */
	private val ESCAPE_DISTANCES = doubleArrayOf(0.8, 1.6, 2.4, 3.2, 4.0, 4.8, 5.6, 6.4)
	private const val FLEE_POINTS = 16
	private const val FLEE_MAX_DY = 4
	val DIRECTIONS = intArrayOf(
		SpotFarmSpacing.FORWARD, SpotFarmSpacing.BACK, SpotFarmSpacing.LEFT, SpotFarmSpacing.RIGHT,
		SpotFarmSpacing.FORWARD or SpotFarmSpacing.LEFT, SpotFarmSpacing.FORWARD or SpotFarmSpacing.RIGHT,
		SpotFarmSpacing.BACK or SpotFarmSpacing.LEFT, SpotFarmSpacing.BACK or SpotFarmSpacing.RIGHT,
	)

	/** Whether the player's box at ([x], [z]) touches a marked column. */
	fun onMarks(x: Double, z: Double, marked: (Int, Int) -> Boolean): Boolean {
		for (dx in CORNERS) for (dz in CORNERS) if (marked(floor(x + dx).toInt(), floor(z + dz).toInt())) return true
		return false
	}

	/**
	 * Keys that carry the player at ([x], [z]) facing [yawDegrees] off the marked columns: the direction whose first
	 * clear point lies closest, among those [safe] allows and whose clear point is not [forbidden] (a pending
	 * Thermonuclear blast). Null when the player stands clear or no safe way leads off.
	 */
	fun escape(
		x: Double, z: Double, yawDegrees: Float, marked: (Int, Int) -> Boolean,
		forbidden: (Double, Double) -> Boolean = { _, _ -> false }, safe: (Int) -> Boolean,
	): Int? {
		if (!onMarks(x, z, marked)) return null
		val direction = DoubleArray(2)
		var best: Int? = null
		var bestDistance = Double.MAX_VALUE
		for (keys in DIRECTIONS) {
			if (!SpotFarmSpacing.direction(keys, yawDegrees, direction)) continue
			val clearAt = ESCAPE_DISTANCES.firstOrNull { !onMarks(x + direction[0] * it, z + direction[1] * it, marked) } ?: continue
			if (forbidden(x + direction[0] * clearAt, z + direction[1] * clearAt)) continue
			if (clearAt < bestDistance && safe(keys)) {
				bestDistance = clearAt
				best = keys
			}
		}
		return best
	}

	/**
	 * Keys away from a blast at ([centerX], [centerZ]) while the player at ([x], [z]) stands within [radius]: the safe
	 * direction that leads most directly away (at least partly away). Null outside the radius or without a safe one.
	 */
	fun flee(x: Double, z: Double, yawDegrees: Float, centerX: Double, centerZ: Double, radius: Double, safe: (Int) -> Boolean): Int? {
		var awayX = x - centerX
		var awayZ = z - centerZ
		val distance = sqrt(awayX * awayX + awayZ * awayZ)
		if (distance >= radius) return null
		if (distance < 1.0E-3) {
			// Right on the centre: any way out; the view's forward first.
			awayX = -kotlin.math.sin(Math.toRadians(yawDegrees.toDouble()))
			awayZ = kotlin.math.cos(Math.toRadians(yawDegrees.toDouble()))
		} else {
			awayX /= distance
			awayZ /= distance
		}
		val direction = DoubleArray(2)
		var best: Int? = null
		var bestDot = MIN_AWAY_DOT
		for (keys in DIRECTIONS) {
			if (!SpotFarmSpacing.direction(keys, yawDegrees, direction)) continue
			val dot = direction[0] * awayX + direction[1] * awayZ
			if (dot > bestDot && safe(keys)) {
				bestDot = dot
				best = keys
			}
		}
		return best
	}

	/**
	 * The feet cell a walked flight from a blast at ([centerX], [centerZ]) heads for when no key leads away (walls): one
	 * of [FLEE_POINTS] points [FLEE_ROUTE_RADIUS] blocks from the centre whose column is [standable] within
	 * [FLEE_MAX_DY] of the feet at [y], the nearest to the player at ([x], [z]) (a height difference counts double).
	 * The travel planner finds the way there. Null when none is standable.
	 */
	fun fleePoint(x: Double, y: Double, z: Double, centerX: Double, centerZ: Double, standable: (Int, Int, Int) -> Boolean): IntArray? {
		val feet = floor(y + 0.5).toInt()
		var best: IntArray? = null
		var bestCost = Double.MAX_VALUE
		for (index in 0 until FLEE_POINTS) {
			val angle = index * 2.0 * Math.PI / FLEE_POINTS
			val cx = floor(centerX + kotlin.math.cos(angle) * FLEE_ROUTE_RADIUS).toInt()
			val cz = floor(centerZ + kotlin.math.sin(angle) * FLEE_ROUTE_RADIUS).toInt()
			var cy: Int? = null
			for (dy in 0..FLEE_MAX_DY) {
				cy = listOf(feet - dy, feet + dy).firstOrNull { standable(cx, it, cz) } ?: continue
				break
			}
			val cellY = cy ?: continue
			val dx = cx + 0.5 - x
			val dz = cz + 0.5 - z
			val cost = sqrt(dx * dx + dz * dz) + 2.0 * kotlin.math.abs(cellY - feet)
			if (cost < bestCost) {
				bestCost = cost
				best = intArrayOf(cx, cellY, cz)
			}
		}
		return best
	}

	/**
	 * Whether the player at ([x], [z]), clear of the marked columns, would step onto them within [length] blocks along
	 * the unit direction ([dx], [dz]): the spacing and the approach stop short of a TNT circle instead of walking in.
	 */
	fun stepsOnto(x: Double, z: Double, dx: Double, dz: Double, length: Double, marked: (Int, Int) -> Boolean): Boolean {
		if (onMarks(x, z, marked)) return false
		var along = STEP_SAMPLE
		while (along < length + STEP_SAMPLE) {
			val at = kotlin.math.min(along, length)
			if (onMarks(x + dx * at, z + dz * at, marked)) return true
			along += STEP_SAMPLE
		}
		return false
	}

	/**
	 * Whether the way from the player at ([x], [z]) to a target at ([targetX], [targetZ]) crosses marked columns
	 * within [AHEAD] blocks: the approach waits at the circle's edge (the boss comes, the TNT goes off).
	 */
	fun marksAhead(x: Double, z: Double, targetX: Double, targetZ: Double, marked: (Int, Int) -> Boolean): Boolean {
		val dx = targetX - x
		val dz = targetZ - z
		val distance = sqrt(dx * dx + dz * dz)
		if (distance < 1.0E-3) return false
		return stepsOnto(x, z, dx / distance, dz / distance, kotlin.math.min(AHEAD, distance), marked)
	}

	/** How far ahead the approach looks for the circle's blocks. */
	const val AHEAD = 2.5
	private const val STEP_SAMPLE = 0.5
	private val CORNERS = doubleArrayOf(-HALF_WIDTH, HALF_WIDTH)
	/** A flight direction must lead at least this much away (cos of about 72 degrees). */
	private const val MIN_AWAY_DOT = 0.3
}

/**
 * Decision 35: breaks, the max runtime, the kill limit and the crowd's lobby hop wait while the own boss lives or the
 * restart drives the player or Maddox's menus; Stop on Nearby Player and every failsafe act at once (they never ask).
 */
internal object SpotFarmSlayerGate {
	fun waits(slayerOn: Boolean, ownBossAlive: Boolean, restartBusy: Boolean): Boolean = slayerOn && (ownBossAlive || restartBusy)
}
