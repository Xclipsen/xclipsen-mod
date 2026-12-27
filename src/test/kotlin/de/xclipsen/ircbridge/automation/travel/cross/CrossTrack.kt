package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkPath
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Input
import net.minecraft.world.level.block.IceBlock
import net.minecraft.world.level.block.LeavesBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.state.BlockState
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.floor
import kotlin.math.hypot

/** One tick of a walk, after the body moved with [keys] and the walker said what comes next. */
internal class CrossTick(
	val x: Double, val y: Double, val z: Double, val yaw: Float, val pitch: Float, val keys: Input, val sprinting: Boolean, val ground: Boolean, val step: Double,
	val phase: String, val way: CrossWay?,
	/** Blocks along [way] and off it, NaN without one. */
	val along: Double, val off: Double,
	/** A warp put the body here. */
	val landed: Boolean, val hurt: Boolean, val wet: Boolean, val pushes: Boolean, val harm: Double, val floor: String, val leg: Int,
	/** Hotbar slot in hand. */
	val slot: Int = 0,
) {
	/** Blocks moved across in this tick, NaN for a warp. */
	var speed = Double.NaN

	val pressed: String
		get() = buildString {
			if (keys.forward()) append('W')
			if (keys.left()) append('A')
			if (keys.backward()) append('S')
			if (keys.right()) append('D')
			if (keys.jump()) append('J')
			if (keys.shift()) append('C')
			if (sprinting) append('R')
			if (isEmpty()) append('-')
		}
}

/** What happened on a walk, tick by tick. [run]: blocks per tick of a steady sprint. */
internal class CrossTrack(val run: Double) {
	class Event(val tick: Int, val kind: String, val detail: String)
	class Leg(val goal: BlockPos, val from: Int) {
		var to = 0
		var outcome = "timeout"
	}

	val ticks = ArrayList<CrossTick>()
	val events = ArrayList<Event>()
	val legs = ArrayList<Leg>()
	/** The way the body left the island, null while it is there. */
	var left: String? = null
		private set
	private val ways = java.util.IdentityHashMap<WalkPath, CrossWay>()
	private var along = 0.0

	fun event(kind: String, detail: String) {
		events += Event(ticks.size, kind, detail)
	}

	fun warp(kind: String) = event("CLICK", kind)

	fun leave(how: String) {
		if (left == null) left = how
	}

	fun leg(goal: BlockPos) {
		legs += Leg(goal, ticks.size)
	}

	fun endLeg(outcome: String) {
		legs.last().to = ticks.size
		legs.last().outcome = outcome
	}

	@Suppress("LongParameterList")
	fun add(
		x: Double, y: Double, z: Double, yaw: Float, pitch: Float, keys: Input, sprinting: Boolean, ground: Boolean, step: Double, phase: String, path: WalkPath?, landed: Boolean,
		hurt: Boolean, wet: Boolean, pushes: Boolean, harm: Double, floor: String, fullStep: Double, slot: Int = 0,
	) {
		val before = ticks.lastOrNull()
		val way = path?.let { ways.getOrPut(it) { CrossWay(it) } }
		if (way != null && (landed || (way !== before?.way && before?.way?.goesOn(way, along) != true))) along = Double.NaN
		if (way != null) along = way.nearest(x, y, z, along)
		ticks += CrossTick(
			x, y, z, yaw, pitch, keys, sprinting, ground, if (step >= fullStep) fullStep else step, phase, way, if (way == null) Double.NaN else along, way?.distance ?: Double.NaN,
			landed, hurt, wet, pushes, harm, floor, legs.size - 1, slot,
		).also { if (before != null && !landed) it.speed = hypot(x - before.x, z - before.z) }
	}

	companion object {
		private val families = java.util.IdentityHashMap<BlockState, String>()

		/** The kind of floor a rule would name. */
		fun family(state: BlockState): String = families.getOrPut(state) {
			val block = state.block
			when {
				state.isAir -> "air"
				block is StairBlock -> "stairs"
				block is SlabBlock -> "slab"
				block is LeavesBlock -> "leaves"
				block is IceBlock || block.friction > 0.61f -> "ice"
				BlockWorld.info(state).boxes.contentEquals(CUBE) -> "cube"
				else -> block.javaClass.simpleName.removeSuffix("Block").ifEmpty { "Block" }.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").lowercase()
			}
		}

		private val CUBE = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
	}
}

/** A planned way as the judge reads it: the line the feet were to follow and the ground under it. */
internal class CrossWay(path: WalkPath) {
	private val x = DoubleArray(path.waypoints.size) { BlockPos.getX(path.cells[path.waypoints[it]]) + 0.5 }
	private val z = DoubleArray(path.waypoints.size) { BlockPos.getZ(path.cells[path.waypoints[it]]) + 0.5 }
	private val arcs = DoubleArray(x.size).also { for (i in 1 until it.size) it[i] = it[i - 1] + hypot(x[i] - x[i - 1], z[i] - z[i - 1]) }
	val length: Double get() = arcs.last()

	/** Every cell's place on the line, its floor, how it is entered. */
	val cellArcs = DoubleArray(path.cells.size)
	val cells: LongArray = path.cells
	val feet: DoubleArray = path.feet
	val kinds: ByteArray = path.kinds

	/** How far the last [nearest] point was. */
	var distance = 0.0
		private set

	init {
		for (i in 1 until path.waypoints.size) {
			val from = path.waypoints[i - 1]
			val to = path.waypoints[i]
			for (cell in from..to) cellArcs[cell] = arcs[i - 1] + (arcs[i] - arcs[i - 1]) * (cell - from) / (to - from).coerceAtLeast(1)
		}
	}

	/** Whether [other] is this way up to [arc] and shortly beyond: planned on from further ahead, the body is where it was on it. */
	fun goesOn(other: CrossWay, arc: Double): Boolean {
		if (arc.isNaN()) return false
		val shared = cellAt(arc) + 1
		return shared <= cells.size && shared <= other.cells.size && Arrays.equals(cells, 0, shared, other.cells, 0, shared) && abs(other.cellArcs[shared - 1] - cellArcs[shared - 1]) < 1.0
	}

	/** Where along the line the body at ([x], [y], [z]) is, looking around [near], and everywhere (NaN) once it is nowhere near there. */
	fun nearest(x: Double, y: Double, z: Double, near: Double): Double {
		val found = search(x, y, z, near)
		val away = distance
		if (near.isNaN() || away <= LOST) return found
		val anywhere = search(x, y, z, Double.NaN)
		if (distance < away / 2) return anywhere
		distance = away
		return found
	}

	private fun search(x: Double, y: Double, z: Double, near: Double): Double {
		if (this.x.size < 2) {
			distance = hypot(x - this.x[0], z - this.z[0])
			return 0.0
		}
		var best = Double.MAX_VALUE
		var found = 0.0
		for (i in 1 until this.x.size) {
			if (!near.isNaN() && (arcs[i] < near - BEHIND || arcs[i - 1] > near + AHEAD)) continue
			val dx = this.x[i] - this.x[i - 1]
			val dz = this.z[i] - this.z[i - 1]
			val square = dx * dx + dz * dz
			val t = if (square < 1.0E-9) 0.0 else (((x - this.x[i - 1]) * dx + (z - this.z[i - 1]) * dz) / square).coerceIn(0.0, 1.0)
			val at = arcs[i - 1] + (arcs[i] - arcs[i - 1]) * t
			val away = hypot(this.x[i - 1] + dx * t - x, this.z[i - 1] + dz * t - z)
			// Ways cross under and over themselves: the height decides between two that are equally near, and without a place before
			// this one (a warp set the body down beside the way) it counts like the blocks beside. On one that turns round and comes
			// back over the same cells the body goes on, not back.
			val level = abs(ground(at) - y)
			val rated = away + if (near.isNaN()) level.coerceAtMost(8.0) + at * 1.0E-3 else level.coerceAtMost(4.0) * 0.4 + if (at < near) (near - at) * BACK else (at - near) * 0.02
			if (rated < best) {
				best = rated
				found = at
				distance = away
			}
		}
		return found
	}

	private fun cellAt(arc: Double): Int {
		var low = 0
		var high = cellArcs.size - 1
		while (low < high) {
			val middle = (low + high) / 2
			if (cellArcs[middle] < arc) low = middle + 1 else high = middle
		}
		return if (low > 0 && arc - cellArcs[low - 1] < cellArcs[low] - arc) low - 1 else low
	}

	/** Height of the floor at [arc]. */
	fun ground(arc: Double): Double = feet[cellAt(arc)]

	fun range(from: Double, to: Double): IntRange = cellAt(from.coerceIn(0.0, length))..cellAt(to.coerceIn(0.0, length))

	private fun pointX(arc: Double): Double = point(arc, x)
	private fun pointZ(arc: Double): Double = point(arc, z)

	private fun point(arc: Double, of: DoubleArray): Double {
		if (of.size < 2) return of[0]
		var i = 1
		while (i < of.size - 1 && arcs[i] < arc) i++
		val length = arcs[i] - arcs[i - 1]
		val t = if (length < 1.0E-9) 1.0 else ((arc - arcs[i - 1]) / length).coerceIn(0.0, 1.0)
		return of[i - 1] + (of[i] - of[i - 1]) * t
	}

	/** Direction of the line around [arc] as (x, z) of length 1, (0, 0) at a single point. */
	fun direction(arc: Double, half: Double = 0.75): Pair<Double, Double> {
		val dx = pointX(arc + half) - pointX(arc - half)
		val dz = pointZ(arc + half) - pointZ(arc - half)
		val length = hypot(dx, dz)
		return if (length < 1.0E-6) 0.0 to 0.0 else dx / length to dz / length
	}

	/** The sharpest bend (degrees) of the line between [from] and [to]. */
	fun bend(from: Double, to: Double): Double {
		var most = 0.0
		var at = from.coerceAtLeast(0.0)
		val end = to.coerceAtMost(length)
		while (at <= end) {
			val a = direction(at - 1.0, 0.6)
			val b = direction(at + 1.0, 0.6)
			if ((a.first != 0.0 || a.second != 0.0) && (b.first != 0.0 || b.second != 0.0)) most = maxOf(most, Math.toDegrees(acos((a.first * b.first + a.second * b.second).coerceIn(-1.0, 1.0))))
			at += 0.5
		}
		return most
	}

	/** Rise and fall of the floor between [from] and [to] as the way goes: the most it climbs and the most it drops, each in one go. */
	fun swings(from: Double, to: Double): Pair<Double, Double> {
		var low = Double.MAX_VALUE
		var high = -Double.MAX_VALUE
		var up = 0.0
		var down = 0.0
		for (i in range(from, to)) {
			low = minOf(low, feet[i])
			high = maxOf(high, feet[i])
			up = maxOf(up, feet[i] - low)
			down = maxOf(down, high - feet[i])
		}
		return up to down
	}

	/** Heights of the ground right under the line every [LINE_STEP] blocks: the line may cut over what the cells go around. */
	private var line: DoubleArray? = null

	private fun line(world: BlockWorld): DoubleArray = line ?: DoubleArray((length / LINE_STEP).toInt() + 1).also { heights ->
		var level = feet[0]
		for (i in heights.indices) {
			val arc = i * LINE_STEP
			val px = pointX(arc)
			val pz = pointZ(arc)
			var top = -Double.MAX_VALUE
			for (bx in floor(px - HALF).toInt()..floor(px + HALF).toInt()) for (bz in floor(pz - HALF).toInt()..floor(pz + HALF).toInt()) {
				for (by in floor(level + STEP).toInt() + 1 downTo floor(level).toInt() - DEEP) {
					if (!WalkCells.standable(world.cells, bx, by, bz)) continue
					val height = WalkCells.feetY(world.cells, bx, by, bz)
					if (height > level + STEP) continue
					top = maxOf(top, height)
					break
				}
			}
			if (top > -Double.MAX_VALUE) level = top
			// A walk's cells know better where the line leaves them for good.
			if (abs(level - ground(arc)) > 3.0) level = ground(arc)
			heights[i] = level
		}
		line = heights
	}

	/** The most the ground under the line climbs in one go between [from] and [to]. */
	fun lineRises(from: Double, to: Double, world: BlockWorld): Double {
		val heights = line(world)
		var low = Double.MAX_VALUE
		var most = 0.0
		for (i in (from / LINE_STEP).toInt().coerceIn(0, heights.size - 1)..(to / LINE_STEP).toInt().coerceIn(0, heights.size - 1)) {
			low = minOf(low, heights[i])
			most = maxOf(most, heights[i] - low)
		}
		return most
	}

	/** The ground goes up and down again ([up]) or down and up again between [from] and [to] by [least] blocks: that of the cells, or with [world] that under the line. */
	fun asks(up: Boolean, from: Double, to: Double, least: Double, world: BlockWorld? = null): Boolean {
		val heights = if (world == null) range(from, to).map { feet[it] } else line(world).let { line -> ((from / LINE_STEP).toInt().coerceIn(0, line.size - 1)..(to / LINE_STEP).toInt().coerceIn(0, line.size - 1)).map { line[it] } }
		for (middle in heights.indices) {
			val before = heights.subList(0, middle + 1)
			val after = heights.subList(middle, heights.size)
			if (up && heights[middle] - before.min() >= least && heights[middle] - after.min() >= least) return true
			if (!up && before.max() - heights[middle] >= least && after.max() - heights[middle] >= least) return true
		}
		return false
	}

	/** What the way does around [arc], in words a rule would use. */
	fun shape(world: BlockWorld, arc: Double): String {
		val cells = range(arc - 1.0, arc + 3.5)
		val kind = cells.firstNotNullOfOrNull { i -> if (i == cells.first) null else when (kinds[i].toInt()) { WalkCells.JUMP -> "jump"; WalkCells.DROP -> "drop"; else -> null } }
		val rise = feet[cells.last] - feet[cells.first]
		val steps = cells.any { i -> world.state(BlockPos.getX(this.cells[i]), BlockPos.getY(this.cells[i]) - 1, BlockPos.getZ(this.cells[i])).block.let { it is StairBlock || it is SlabBlock } }
		val (up, down) = swings(arc - 1.0, arc + 3.5)
		val height = when {
			kind == "jump" -> "jump"
			rise >= 0.9 -> if (steps) "stairs up" else "slope up"
			rise <= -0.9 -> if (steps) "stairs down" else if (kind != null) "drop" else "slope down"
			kind != null -> kind
			up > 0.4 && down > 0.4 -> "bumpy"
			else -> "flat"
		}
		return if (bend(arc - 1.0, arc + 2.0) > 35.0) "$height, corner" else height
	}

	private companion object {
		const val BEHIND = 3.0
		const val AHEAD = 16.0
		/** What a block back along the way counts, and from how far off the way the body is looked for all along it. */
		const val BACK = 0.3
		const val LOST = 3.0
		const val LINE_STEP = 0.25
		/** Half a body and the margin the walker checks its lines with. */
		const val HALF = 0.38
		const val STEP = 1.25
		const val DEEP = 4
	}
}
