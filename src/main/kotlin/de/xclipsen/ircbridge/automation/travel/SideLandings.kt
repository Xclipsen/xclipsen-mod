package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.sign

/**
 * Landings beside a way. Over broad ground many tracks cost about the same, and which of them a search takes is chance: from
 * below only the rim of a ledge shows, not the cells three blocks behind it that the way runs over, and the walk goes all the
 * way around instead of warping up. [through] leads the way over such a place. What it brings is only for [HopScan] to find:
 * the place is one of the way like any other then, and feet that do not warp there after all walk [MAX_DETOUR] blocks more at most.
 *
 * Reads [cells], for etherwarps of [range] blocks to anywhere but the blocks to [skip]; [search] finds a way of so many blocks
 * between two cells, on foot. For one way each. Pure but for the clock: [spent] says how much of its time is over (1: all), and what
 * is found by then is what the way is led over. It belongs on the planner's thread.
 */
internal class SideLandings(
	private val cells: WarpCells,
	private val range: Double,
	private val skip: (target: Long) -> Boolean,
	private val spent: () -> Double = { 0.0 },
	private val search: (from: Long, to: Long, blocks: Double) -> WalkPath?,
) {
	/** From cell [from] of the way the eye sees the place [to] beside its cell [beside]: a warp there gets the walk [gain] blocks further than any onto the way. */
	private class View(val from: Int, val beside: Int, val to: Long, val gain: Double)

	/** Leaves the way at its cell [from] and is back on it at cell [to]. */
	private class Detour(val from: Int, val to: Int, val view: View, val path: WalkPath)

	/** The places beside the way and the floor blocks to warp onto, those beside its last cell first. */
	private val places = LongArrayList()
	private val targets = LongArrayList()
	/** Where those beside each cell of the way begin; they end where those of the cell before it do. */
	private var begins = IntArray(0)

	private val rays = LadderRays.of(cells)
	private val eye = DoubleArray(3)

	/** [way] with every such place on it; [way] itself when there is none. */
	fun through(way: WalkPath): WalkPath {
		val left = EtherwarpHops.remainingLengths(way)
		if (left[0] < MIN_GAIN) return way
		collect(way)
		val detours = ArrayList<Detour>()
		val vain = LongOpenHashSet()
		for (view in views(way, left).sortedByDescending { it.gain }) {
			if (spent() >= 1.0) break
			// The feet warp past what lies between, or it is the same place seen from a little further on.
			if (view.to in vain || detours.any { view.from < it.to && it.view.from < view.beside }) continue
			val detour = detour(way, view)
			if (detour != null) detours += detour else vain.add(view.to)
		}
		// From the end on: the cells before stay where they are.
		return detours.sortedByDescending { it.from }.fold(way) { path, detour ->
			WalkPath.joined(cells, path, detour.from, WalkPath.joined(cells, detour.path, detour.path.cells.size - 1, path))
		}
	}

	private fun collect(way: WalkPath) {
		begins = IntArray(way.cells.size)
		val seen = LongOpenHashSet(way.cells)
		for (index in way.cells.size - 1 downTo 0) {
			begins[index] = places.size
			// What lies beside one cell lies beside the next one, too.
			if (index == 0 || index % EVERY != 0) continue
			for (dx in -REACH..REACH) for (dz in -REACH..REACH) for (dy in -1..1) {
				val place = BlockPos.offset(way.cells[index], dx, dy, dz)
				if (!seen.add(place)) continue
				val target = EtherwarpHops.floorTarget(cells, place)
				if (target == EtherwarpRays.NONE || !WalkCells.standable(cells, place) || skip(target)) continue
				places.add(place)
				targets.add(target)
			}
		}
	}

	/** Looks from the launch points of [way], as [HopScan] will on the run: a view is one that brings the walk further than what it gets from there and shortly after anyway. */
	private fun views(way: WalkPath, left: DoubleArray): List<View> {
		val edges = (1 until way.waypoints.size).filter { way.segmentKind(it) != WalkCells.WALK }.map { way.arcs[it - 1] }
		val arcs = generateSequence(0.0) { it + HopScan.SPACING }.takeWhile { it < way.length }.filter { way.segmentKind(way.segmentAt(it).coerceAtLeast(1)) == WalkCells.WALK }.plus(edges).distinct().sorted().toList()
		val from = IntArray(arcs.size) { way.cellAt(arcs[it]) }
		val onto = Look()
		val own = DoubleArray(arcs.size) { Double.NaN }
		// What is left of the way after the furthest warp onto it from the launch point [at].
		fun own(at: Int): Double {
			if (own[at].isNaN()) {
				stand(way, arcs[at])
				own[at] = left[(way.cells.size - 1 downTo from[at] + 1).firstOrNull { !isFar(way.cells[it]) && onto.sees(EtherwarpHops.floorTarget(cells, way.cells[it])) } ?: from[at]]
			}
			return own[at]
		}
		val beside = Look()
		return arcs.indices.asSequence().takeWhile { spent() < VIEW_SHARE }.mapNotNull { at ->
			val here = left[from[at]]
			val otherwise = (at until arcs.size).takeWhile { here - left[from[it]] <= HopScan.HORIZON }.minOf { own(it) + here - left[from[it]] }
			val most = minOf(otherwise, here - HopScan.MIN_ETHERWARP_BLOCKS) - MIN_GAIN
			stand(way, arcs[at])
			(way.cells.size - 1 downTo from[at] + 1).asSequence().takeWhile { left[it] <= most }.filter { !isFar(way.cells[it]) }.firstNotNullOfOrNull { index ->
				(begins[index] until begins[index - 1]).firstOrNull { beside.sees(targets.getLong(it)) }?.let { View(from[at], index, places.getLong(it), otherwise - left[index]) }
			}
		}.toList()
	}

	/** The way over the place of [view], but not around a climb, a leap or a drop beside it; null when that is too far. */
	private fun detour(way: WalkPath, view: View): Detour? {
		var from = view.beside
		while (from > view.from && way.cellArc(view.beside) - way.cellArc(from) < ASIDE && !way.movesBetween(from - 1, from)) from--
		var to = view.beside
		while (to < way.cells.size - 1 && way.cellArc(to) - way.cellArc(view.beside) < ASIDE && !way.movesBetween(to, to + 1)) to++
		if (from == to) return null
		val most = (from + 1..to).sumOf(way::stepLength) + minOf(MAX_DETOUR, MIN_DETOUR + view.gain / 10)
		val there = search(way.cells[from], view.to, most) ?: return null
		val back = search(view.to, way.cells[to], most - there.gridLength) ?: return null
		if (there.gridLength + back.gridLength > most) return null
		return Detour(from, to, view, WalkPath.joined(cells, there, there.cells.size - 1, back))
	}

	private fun stand(way: WalkPath, arc: Double) {
		way.pointAt(arc, eye)
		eye[1] += EtherwarpRays.SNEAK_EYE_HEIGHT
	}

	/** Neither [cell] nor what lies beside it is in range. */
	private fun isFar(cell: Long): Boolean {
		val dx = BlockPos.getX(cell) + 0.5 - eye[0]
		val dy = BlockPos.getY(cell) - eye[1]
		val dz = BlockPos.getZ(cell) + 0.5 - eye[2]
		return dx * dx + dy * dy + dz * dz > (range + 2 * REACH) * (range + 2 * REACH)
	}

	private inner class Look {
		/** What the last look had an aim on. */
		private var aimed = EtherwarpRays.NONE

		/** Most blocks do not show, and that is quickly found out; the aim takes far longer and is only looked for on another one than from the last launch point. */
		fun sees(target: Long): Boolean {
			if (target == EtherwarpRays.NONE) return false
			val dx = BlockPos.getX(target) + 0.5 - eye[0]
			val dy = BlockPos.getY(target) + TOP_MIDDLE - eye[1]
			val dz = BlockPos.getZ(target) + 0.5 - eye[2]
			if (dx * dx + dy * dy + dz * dz > range * range || isHidden(target, dx, dz) || EtherwarpRays.grazes(cells, eye[0], eye[1], eye[2], target)) return false
			if (!EtherwarpRays.sees(rays, eye[0], eye[1], eye[2], dx, dy, dz, target, range)) return false
			if (target != aimed && !EtherwarpHops.shows(rays, eye[0], eye[1], eye[2], target, range)) return false
			aimed = target
			return true
		}
	}

	/** Seen from below every side of [target] towards the eye has a block before it. */
	private fun isHidden(target: Long, dx: Double, dz: Double): Boolean {
		val x = BlockPos.getX(target)
		val y = BlockPos.getY(target)
		val z = BlockPos.getZ(target)
		return eye[1] <= y + 1.0 && !isOpen(x - sign(dx).toInt(), y, z) && !isOpen(x, y, z - sign(dz).toInt()) && (eye[1] > y || !isOpen(x, y - 1, z))
	}

	private fun isOpen(x: Int, y: Int, z: Int): Boolean = rays.flags(x, y, z) and WarpBlocks.ETHER_PASS != 0

	private companion object {
		/** So far beside the way (blocks) places are looked for, at every so many of its cells. */
		const val REACH = 6
		const val EVERY = 3
		/** The way leaves its track this far (blocks) before such a place and is back on it as far behind. */
		const val ASIDE = 12.0
		/** So much longer (blocks) it may get, and by a tenth of what the warp brings, but never by more than [MAX_DETOUR]. */
		const val MIN_DETOUR = 6.0
		const val MAX_DETOUR = 16.0
		/**
		 * Blocks a warp there has to bring the walk further than any other. With 16 trips are twice as much quicker, but many of
		 * those warps go past straight stretches, on which the view rests: it did for 21.4 % of the run then instead of 22.4.
		 */
		const val MIN_GAIN = 32.0
		/** For so much of the time places are looked for, from the start of the way on; the rest is for leading it there. */
		const val VIEW_SHARE = 0.8
		/** Just below the top face, as in [EtherwarpHops]. */
		const val TOP_MIDDLE = 0.999
	}
}
