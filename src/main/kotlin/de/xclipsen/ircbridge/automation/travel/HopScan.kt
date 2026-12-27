package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.atan2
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
internal class HopScan(private val cells: WarpCells, private val path: WalkPath, private val before: EtherwarpHops.Hop? = null) {
	/** What a way costs: running [ticksPerBlock], through [water] (null counts it as land), and a warp from the preparation's end until the feet run on. */
	class Pace(val ticksPerBlock: Double, val etherwarpTicks: Double, val transmissionTicks: Double, val water: LiquidPhysics? = null, val physics: WalkPhysics? = null) {
		fun ticks(hop: EtherwarpHops.Hop): Double = if (hop.isTransmission) transmissionTicks else etherwarpTicks

		/** Path blocks a warp of [ticks] must skip to be worth it: [MIN_GAIN_TICKS] faster than running, at least [least]. */
		fun minSaved(ticks: Double, least: Double): Double = maxOf(least, (ticks + MIN_GAIN_TICKS) / ticksPerBlock)
	}

	/**
	 * [hop] from the point of the path at arc length [arc] to the one at [landingArc], over water that costs [extra] blocks of
	 * running more than land. The feet may click it as far as [last]: up to there the target stays in sight.
	 */
	class Launch(val hop: EtherwarpHops.Hop, val arc: Double, val landingArc: Double, val extra: Double = 0.0, val last: Double = arc + LATE_BLOCKS)

	/** For what the caller leaves out of a [step]: kept for the whole scan, so it looks at every column once. */
	val lava = LavaEdges(cells)
	private val launches = ArrayList<Launch>()
	private val point = DoubleArray(3)
	private var nextArc = 0.0
	private var tried = 0
	private var ended = false
	/** Where the jumps and drops of the way begin, and up to which arc length the launch points are tried. */
	private val edges = (1 until path.waypoints.size).filter { path.segmentKind(it) != WalkCells.WALK }.map { path.arcs[it - 1] }
	private var looked = -1.0
	/** Where a climb or leap begins the launches end, not the warps: those lead past it. */
	private val lastArc = path.walked().length
	/** [WaterWay.extra] of [path], once it is asked for ([water]). */
	private var extra: DoubleArray? = null
	private var weighed = false
	private var slowed: DoubleArray? = null

	/** Goes on along [path], which begins like this one up to its cell [last]: the launches found so far that land up to there stay. */
	fun goOn(path: WalkPath, last: Int): HopScan {
		val next = HopScan(cells, path, before)
		launches.filterTo(next.launches) { it.hop.pathIndex <= last }
		next.nextArc = minOf(nextArc, path.cellArc(last))
		next.looked = minOf(looked, next.nextArc)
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
		ended = nextArc > minOf(lastArc, path.length - SPACING)
		if (ended || nextArc > progress + first + HORIZON) return
		val extra = water(pace)
		// From an edge itself, too: only there the ground below it shows, and beyond it the feet are in the air.
		val edge = edges.firstOrNull { it > looked && it >= progress + first && it < nextArc }
		val arc = edge ?: nextArc
		val from = path.cellAt(arc)
		looked = arc
		// The way counts on a warp from the shore ([WaterWay.again]), which may lead over the water from one cell only.
		val shore = extra?.let { it[from] > it[minOf(from + WaterWay.LAUNCHES, it.size - 1)] } == true
		if (edge == null) nextArc += if (shore) SHORE_SPACING else SPACING
		tried++
		val back = arc - maxOf(progress + first, arc - SPACING)
		// Not on a jump or drop beyond its edge: the feet are in the air there.
		val segment = path.segmentAt(arc)
		if (path.segmentKind(segment) != WalkCells.WALK && arc - path.arcs[segment - 1] > ON_EDGE && !LiquidCells.wet(cells, path.cells[from])) return
		val sneaks = if (gear.slot >= 0) clearOfHarm(arc, back) else Double.NaN
		if (!sneaks.isNaN()) {
			val there = path.cellAt(sneaks)
			path.pointAt(sneaks, point)
			val (x, y, z) = point
			EtherwarpHops.find(
				cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, path, there, gear.range,
				pace.minSaved(pace.etherwarpTicks, MIN_ETHERWARP_BLOCKS), extra = extra, skip = skip,
			)?.takeIf { isWorth(it, there, extra, pace) }?.let { add(it, sneaks, there, extra, minOf(inSight(it.target, sneaks, gear.range), harmFrom(sneaks))) }
		}
		path.pointAt(arc, point)
		val (x, y, z) = point
		if (gear.transmissionSlot >= 0) {
			EtherwarpHops.findTransmission(
				cells, x, y, z, path, from, gear.transmissionRange,
				pace.minSaved(pace.transmissionTicks, MIN_TRANSMISSION_BLOCKS), extra = extra, skip = skip,
			)?.takeIf { isWorth(it, from, extra, pace) }?.let { add(it, arc, from, extra) }
		}
	}

	/**
	 * The feet sneak to the click of an etherwarp, and at an edge that holds them right beside the way, against a cactus or a fire there:
	 * the launch point is [arc], or up to [back] blocks before it, so that the slide past it ([HARM_ROOM]) ends in front of such a block.
	 * NaN without any.
	 */
	private fun clearOfHarm(arc: Double, back: Double): Double {
		var at = arc
		while (nearHarm(at) || nearHarm(at + HARM_ROOM)) {
			at -= HARM_STEP
			if (at < arc - back) return Double.NaN
		}
		return at
	}

	private fun nearHarm(arc: Double): Boolean = WalkCells.nearHarm(cells, path.cells[path.cellAt(minOf(arc, path.length))], low = 0)

	/** Where from arc length [arc] on the next cell beside something harmful begins, within [SIGHT_BLOCKS]. */
	private fun harmFrom(arc: Double): Double =
		(path.cellAt(arc)..path.cellAt(minOf(arc + SIGHT_BLOCKS, path.length))).firstOrNull { WalkCells.nearHarm(cells, path.cells[it], low = 0) }
			?.let { maxOf(arc, path.cellArc(it) - 0.5) } ?: Double.MAX_VALUE

	/** The way needs [hop] from the path cell [from], or it is quicker than running by enough for the turns it takes the view. */
	private fun isWorth(hop: EtherwarpHops.Hop, from: Int, extra: DoubleArray?, pace: Pace): Boolean {
		if (hop.replaces) return true
		val slowed = slowed(pace)
		val saved = (hop.saved + (extra?.let { it[from] - it[hop.pathIndex] } ?: 0.0)) * pace.ticksPerBlock + (slowed?.let { it[hop.pathIndex] - it[from] } ?: 0.0)
		val arc = path.cellArc(from)
		// The first warp from a landing turns the view on from the target of the one before, not from the way.
		val there = if (before != null && arc < LOOK_BLOCKS) turn(before.yaw, before.pitch, hop.yaw, hop.pitch) else offTheWay(hop, arc - LOOK_BLOCKS)
		val turns = there + offTheWay(hop, path.cellArc(hop.pathIndex))
		return saved >= pace.ticks(hop) + MIN_GAIN_TICKS + if (turns > FREE_TURN) TURN_TICKS else 0.0
	}

	/** Degrees between the aim of [hop] and the view of a walk along the path from arc length [arc] on, 0 where the path ends. */
	private fun offTheWay(hop: EtherwarpHops.Hop, arc: Double): Double {
		val from = arc.coerceAtLeast(0.0)
		path.pointAt(from, point)
		val (x, y, z) = point
		path.pointAt(from + LOOK_BLOCKS, point)
		val ahead = hypot(point[0] - x, point[2] - z)
		if (ahead < LOOK_BLOCKS / 2.0) return 0.0
		return turn(EtherwarpRays.yawOf(point[0] - x, point[2] - z), Math.toDegrees(atan2(y + LOOK_DOWN - point[1], ahead)).toFloat(), hop.yaw, hop.pitch)
	}

	/** [WalkPath.slowed], once it is asked for. */
	private fun slowed(pace: Pace): DoubleArray? = slowed ?: pace.physics?.let { path.slowed(cells, it) }?.also { slowed = it }

	private fun add(hop: EtherwarpHops.Hop, arc: Double, from: Int, extra: DoubleArray?, last: Double = arc + LATE_BLOCKS) {
		val landing = path.cellArc(hop.pathIndex)
		if (landing - arc >= MIN_LANDING_GAIN) launches += Launch(hop, arc, landing, extra?.let { it[from] - it[hop.pathIndex] } ?: 0.0, last)
	}

	/** How far along the path the block [target], seen from arc length [arc], stays in sight, [SIGHT_BLOCKS] at most: down a step an edge may hide it. */
	private fun inSight(target: Long, arc: Double, range: Double): Double {
		var last = arc
		while (last - arc < SIGHT_BLOCKS && last + 1.0 < lastArc) {
			path.pointAt(last + 1.0, point)
			if (!EtherwarpHops.shows(cells, point[0], point[1] + EtherwarpRays.SNEAK_EYE_HEIGHT, point[2], target, range)) break
			last += 1.0
		}
		return last
	}

	private fun water(pace: Pace): DoubleArray? {
		if (!weighed) {
			weighed = true
			extra = pace.water?.let { WaterWay(it).extra(cells, path, pace.ticksPerBlock) }
		}
		return extra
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
		val at = path.cellAt(progress)
		val from = path.cellAt(launch.arc)
		// Water the feet get through before the launch point counts on both sides, as what it is in blocks of running; so do steps, drops and bends.
		val swum = water(pace)?.let { it[at] - it[from] }?.coerceAtLeast(0.0) ?: 0.0
		val slowed = slowed(pace)
		val before = slowed?.let { it[from] - it[at] }?.coerceAtLeast(0.0) ?: 0.0
		val skipped = slowed?.let { it[launch.hop.pathIndex] - it[from] } ?: 0.0
		// The sneak of an etherwarp has the Autostep talisman off a little longer: a full step right behind the landing waits for it.
		val wait = if (!launch.hop.isTransmission && path.highStepWithin(launch.landingArc, STEP_BEHIND_LANDING)) AUTOSTEP_BACK_TICKS else 0.0
		return (launch.landingArc - progress + swum + launch.extra + (before + skipped) / pace.ticksPerBlock) /
			(((launch.arc - progress).coerceAtLeast(0.0) + swum) * pace.ticksPerBlock + before + pace.ticks(launch.hop) + wait + late)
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
		/**
		 * And this many ticks more when the view has to turn for it, to its target and back onto the way, by more than [FREE_TURN] degrees:
		 * one small warp after the other keeps the camera swinging. 6 has the view about as calm as leaving out every warp that saves less
		 * than 7 ticks, for half the time that costs (5 did before [WalkPath.slowed] counted bends). More makes trips longer and the view
		 * hardly calmer; counted without the turns the run makes anyway, nearly every warp came for free and nothing got calmer.
		 */
		const val TURN_TICKS = 6.0
		private const val FREE_TURN = 15.0
		/** The view of a walk is on a point about this far ahead, a little below its eyes. */
		private const val LOOK_BLOCKS = 5.0
		private const val LOOK_DOWN = 0.7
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

		/** A launch point in front of harm keeps the way free this far (blocks) behind it: about as far the feet slide on when they sneak. */
		private const val HARM_ROOM = 1.0
		private const val HARM_STEP = 0.5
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
