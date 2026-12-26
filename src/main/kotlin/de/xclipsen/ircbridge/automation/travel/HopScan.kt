package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.hypot

/**
 * What the walker may teleport with right now: the Etherwarp AOTV's hotbar [slot] and its etherwarp [range] (-1 and
 * 0 without one or without the mana for an etherwarp), and the AOTV/AOTE for an instant transmission
 * ([transmissionSlot], [transmissionRange]; -1 without one or its mana). When neither works there is no gear at all.
 */
internal class WarpGear(val slot: Int, val range: Double, val transmissionSlot: Int = -1, val transmissionRange: Double = 0.0) {
	/** Hotbar slot of the item for [hop], -1 when it is gone or its mana is short by now. */
	fun slotFor(hop: EtherwarpHops.Hop): Int = if (hop.isTransmission) transmissionSlot else slot
}

/**
 * Looks ahead along a [WalkPath] for the next warp while the feet run on (pure, unit-tested): every [step] tries one
 * launch point a little further along ([SPACING] blocks apart, closer to each other before water and in it, up to [HORIZON] ahead of the first) with [EtherwarpHops],
 * so the search never costs more than one look per tick. [best] is the launch that brings the walk furthest per tick,
 * the run to the launch point and the warp's own time included ([Pace]): a long etherwarp from around the next corner
 * beats a short one from here.
 */
internal class HopScan(private val cells: WarpCells, private val path: WalkPath) {
	/**
	 * What a way costs: running [ticksPerBlock], through [water] (null counts it as land), down its drops as the body of [falls]
	 * (null: no longer than running), and a warp from the preparation's end until the feet run on.
	 */
	class Pace(
		val ticksPerBlock: Double, val etherwarpTicks: Double, val transmissionTicks: Double, val water: LiquidPhysics? = null, val falls: WalkPhysics? = null,
	) {
		fun ticks(hop: EtherwarpHops.Hop): Double = if (hop.isTransmission) transmissionTicks else etherwarpTicks

		/** Path blocks a warp of [ticks] must skip to be worth it: [MIN_GAIN_TICKS] faster than running, at least [least]. */
		fun minSaved(ticks: Double, least: Double): Double = maxOf(least, (ticks + MIN_GAIN_TICKS) / ticksPerBlock)
	}

	/**
	 * [hop] from the point of the path at arc length [arc] to the one at [landingArc], over water that costs [extra] blocks of
	 * running more than land and past drops worth [fall] blocks. The feet may click it as far as [last]: up to there the target
	 * stays in sight.
	 */
	class Launch(
		val hop: EtherwarpHops.Hop, val arc: Double, val landingArc: Double, val extra: Double = 0.0, val last: Double = arc + LATE_BLOCKS, val fall: Double = 0.0,
	)

	/** For what the caller leaves out of a [step]: kept for the whole scan, so it looks at every column once. */
	val lava = LavaEdges(cells)
	private val launches = ArrayList<Launch>()
	private val point = DoubleArray(3)
	private var nextArc = 0.0
	private var tried = 0
	private var ended = false
	/** [WaterWay.extra] of [path], the same for its drops, and both together, once they are asked for ([weigh]). */
	private var extra: DoubleArray? = null
	private var falls: DoubleArray? = null
	private var costs: DoubleArray? = null
	private var weighed = false

	/** Goes on along [path], which begins like this one up to its cell [last]: the launches found so far that land up to there stay. */
	fun goOn(path: WalkPath, last: Int): HopScan {
		val next = HopScan(cells, path)
		launches.filterTo(next.launches) { it.hop.pathIndex <= last }
		next.nextArc = minOf(nextArc, path.cellArc(last))
		next.tried = tried
		return next
	}

	/** Enough launch points tried to choose one (or none left). */
	val isReady: Boolean get() = tried >= MIN_TRIED || ended

	/**
	 * Tries the next launch point, from [first] blocks along the path on (the feet are at [progress] and pass the ones
	 * before it). [skip] leaves targets out.
	 */
	fun step(progress: Double, first: Double, gear: WarpGear, pace: Pace, skip: (Long) -> Boolean) {
		launches.removeAll { it.last < progress || skip(it.hop.target) }
		if (nextArc < progress + first) nextArc = progress + first
		ended = nextArc > path.length - SPACING
		if (ended || nextArc > progress + first + HORIZON) return
		weigh(pace)
		val extra = extra
		val arc = nextArc
		val from = path.cellAt(arc)
		// The way counts on a warp from the shore ([WaterWay.again]), which may lead over the water from one cell only.
		val shore = extra?.let { it[from] > it[minOf(from + WaterWay.LAUNCHES, it.size - 1)] } == true
		nextArc += if (shore) SHORE_SPACING else SPACING
		tried++
		// Not on a jump or drop beyond its edge: the feet are in the air there.
		val segment = path.segmentAt(arc)
		if (path.segmentKind(segment) != WalkCells.WALK && arc - path.arcs[segment - 1] > ON_EDGE && !LiquidCells.wet(cells, path.cells[from])) return
		path.pointAt(arc, point)
		if (gear.slot >= 0) {
			EtherwarpHops.find(
				cells, point[0], point[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, point[2], path, from, gear.range,
				pace.minSaved(pace.etherwarpTicks, MIN_ETHERWARP_BLOCKS), extra = costs, skip = skip,
			)?.let { add(it, arc, from, inSight(it.target, arc, gear.range)) }
		}
		if (gear.transmissionSlot >= 0) {
			EtherwarpHops.findTransmission(
				cells, point[0], point[1], point[2], path, from, gear.transmissionRange,
				pace.minSaved(pace.transmissionTicks, MIN_TRANSMISSION_BLOCKS), extra = costs, skip = skip,
			)?.let { add(it, arc, from) }
		}
	}

	private fun add(hop: EtherwarpHops.Hop, arc: Double, from: Int, last: Double = arc + LATE_BLOCKS) {
		val landing = path.cellArc(hop.pathIndex)
		if (landing - arc >= MIN_LANDING_GAIN) launches += Launch(hop, arc, landing, between(extra, from, hop.pathIndex), last, between(falls, from, hop.pathIndex))
	}

	private fun between(costs: DoubleArray?, from: Int, to: Int): Double = costs?.let { it[from] - it[to] } ?: 0.0

	/** How far along the path the block [target], seen from arc length [arc], stays in sight, [SIGHT_BLOCKS] at most: down a step an edge may hide it. */
	private fun inSight(target: Long, arc: Double, range: Double): Double {
		var last = arc
		while (last - arc < SIGHT_BLOCKS && last + 1.0 < path.length) {
			path.pointAt(last + 1.0, point)
			if (!EtherwarpHops.shows(cells, point[0], point[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, point[2], target, range)) break
			last += 1.0
		}
		return last
	}

	private fun weigh(pace: Pace) {
		if (weighed) return
		weighed = true
		val water = pace.water?.let { WaterWay(it).extra(cells, path, pace.ticksPerBlock) }
		val down = pace.falls?.let { fallsOf(it, pace.ticksPerBlock) }
		extra = water
		falls = down
		costs = if (water != null && down != null) DoubleArray(water.size) { water[it] + down[it] } else water ?: down
	}

	/** What the drops take longer than running from each cell of the path to its end, in blocks of running; null without one. */
	private fun fallsOf(physics: WalkPhysics, ticksPerBlock: Double): DoubleArray? {
		if (path.drops == 0) return null
		val falls = DoubleArray(path.cells.size)
		for (index in falls.size - 2 downTo 0) {
			val drops = path.kinds[index + 1].toInt() == WalkCells.DROP
			falls[index] = falls[index + 1] + if (drops) physics.dropTicks(path.feet[index] - path.feet[index + 1]) / ticksPerBlock else 0.0
		}
		return falls
	}

	/**
	 * For a plan ([WaterWay.again]), all looks at once: from a point of the path between arc length [first] and [last] the walk
	 * would warp to [beyond] or further. [endsShort] as in [leadsOn].
	 */
	fun getsOver(first: Double, last: Double, beyond: Double, gear: WarpGear, pace: Pace, endsShort: Boolean, skip: (Long) -> Boolean): Boolean {
		nextArc = first
		while (nextArc <= minOf(last, first + HORIZON)) {
			step(first, 0.0, gear, pace, skip)
			if (ended) return false
			if (launches.any { it.landingArc >= beyond && leadsOn(it, endsShort) }) return true
		}
		return false
	}

	/**
	 * Beyond the landing of [launch] there is some way left: it does not end a leg nothing follows yet, one that [endsShort] of the
	 * goal, nor does it take the feet past the last place on it they could still turn back from ([WalkPath.returnsUntil]).
	 */
	fun leadsOn(launch: Launch, endsShort: Boolean): Boolean =
		!endsShort || (path.length - launch.landingArc >= LEG_END_BLOCKS && path.returnsUntil(path.cellAt(launch.arc)) >= launch.hop.pathIndex)

	/**
	 * The launch that covers the most path per tick from [progress] on, or null when none found is worth it. [late]: ticks the feet
	 * would have to stand before the click of one, null when it is none for them. [gear] may have changed since they were found:
	 * none its mana or item is missing for by now.
	 */
	fun best(progress: Double, pace: Pace, gear: WarpGear, late: (Launch) -> Double? = { 0.0 }): Launch? {
		var best: Launch? = null
		var most = 0.0
		for (launch in launches) {
			if (gear.slotFor(launch.hop) < 0) continue
			val rate = rate(launch, progress, pace, late(launch) ?: continue)
			if (rate <= most) continue
			best = launch
			most = rate
		}
		return best
	}

	private fun rate(launch: Launch, progress: Double, pace: Pace, late: Double): Double {
		weigh(pace)
		// Water and drops the feet get through before the launch point count on both sides, as what they are in blocks of running.
		val swum = between(costs, path.cellAt(progress), path.cellAt(launch.arc)).coerceAtLeast(0.0)
		// The sneak of an etherwarp has the Autostep talisman off a little longer: a full step right behind the landing waits for it.
		val wait = if (!launch.hop.isTransmission && path.highStepWithin(launch.landingArc, STEP_BEHIND_LANDING)) AUTOSTEP_BACK_TICKS else 0.0
		return (launch.landingArc - progress + swum + launch.extra + launch.fall) /
			(((launch.arc - progress).coerceAtLeast(0.0) + swum) * pace.ticksPerBlock + pace.ticks(launch.hop) + wait + late)
	}

	companion object {
		const val SPACING = 2.5
		private const val SHORE_SPACING = 1.0
		const val HORIZON = 20.0
		const val MIN_TRIED = 4
		/** This far onto a jump or drop the feet still stand on its first cell. */
		private const val ON_EDGE = 0.3
		/** A warp must bring the walk at least this much further than running in the same time. */
		const val MIN_GAIN_TICKS = 3.0
		/** Path blocks a warp saves at least, however slow the walk (its mana is worth more than a few steps). */
		const val MIN_ETHERWARP_BLOCKS = 12.0
		const val MIN_TRANSMISSION_BLOCKS = 7.0
		/** A warp is clicked while its landing still brings the walk this many blocks further, water or not. */
		const val MIN_LANDING_GAIN = 5.0
		/** The last blocks of a leg nothing follows yet are walked, not run or warped. */
		const val LEG_END_BLOCKS = 16.0

		private const val STEP_BEHIND_LANDING = 2.5
		private const val AUTOSTEP_BACK_TICKS = 4.0

		/** An etherwarp's target is looked for this far (blocks) past its launch point; a transmission's landing moves on with the feet up to here. */
		private const val SIGHT_BLOCKS = 4.0
		private const val LATE_BLOCKS = SPACING

		/** Ticks from the start of a warp's preparation until its click: the hotbar key ([held] skips it) beside a turn that takes [turning]. */
		fun prepareTicks(held: Boolean, turning: Double): Double = maxOf(turning, if (held) 0.0 else HOTBAR_TICKS) + CLICK_TICKS

		private const val HOTBAR_TICKS = 2.0
		/** The rotation goes out with the next movement packet, and a hand takes a moment. */
		private const val CLICK_TICKS = 1.5

		/**
		 * Blocks the feet cover in [ticks] of a run that covered [now] blocks in the last one and [run] at full speed, when the last
		 * [slow] of them are without the keys ([creep] 0) or sneaking; a body keeps [keep] of its motion each tick.
		 */
		fun covers(ticks: Double, now: Double, run: Double, keep: Double, slow: Double, creep: Double = 0.0): Double {
			var blocks = 0.0
			var step = now
			var left = ticks
			while (left > 0.0) {
				step = keep * step + (1.0 - keep) * run * if (left > slow) 1.0 else creep
				blocks += step * minOf(1.0, left)
				left -= 1.0
			}
			return blocks
		}

		/** Camera turn (degrees) between two rotations. */
		fun turn(fromYaw: Float, fromPitch: Float, toYaw: Float, toPitch: Float): Double =
			hypot(abs(net.minecraft.util.Mth.wrapDegrees(toYaw - fromYaw)).toDouble(), (toPitch - fromPitch).toDouble())
	}
}
