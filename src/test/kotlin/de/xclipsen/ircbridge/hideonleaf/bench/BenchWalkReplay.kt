package de.xclipsen.ircbridge.hideonleaf.bench

import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.hideonleaf.HideonleafWalkModel
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Coast replay of one walk run: the ground physics tick by tick (forward accelerates along the facing, the feet move,
 * the velocity keeps [HideonleafWalkModel.GROUND_DRAG]), vanilla's sprint (the sprint key, the double tap and the
 * stop on release) and crouch (on the shift key of the tick before, at the sneaking speed), the camera on
 * [HumanRotation] at 60 fps with the walk's tracking aim, and the bot's walk rules (`HideonleafBot.tickWalk`: arrival,
 * sprint, braking, the end sneak before an etherwarp) in four versions ([Rules]). Walls, jumps, drops, water and the
 * edge protection of a sneak are not modelled, nor the end sneak's wait for the feet to be level with the last cell:
 * the replay only follows where the feet go.
 *
 * Counts the columns the feet centre enters that the planner never checked (not a walk cell, not a corner of a
 * diagonal step, not a turn's overshoot cell nor the end's coast cells, see [checkedColumns]), the ticks no column
 * under the body has ground, and how far the run drifts off a turn's next leg towards the old direction.
 */
internal class BenchWalkReplay(private val cells: WarpCells, private val speed: Double) {
	enum class Rules {
		/** Before the walk fixes: a cell counts as reached within 0.9 × the blocks per tick; braking only at the end. */
		BEFORE,

		/**
		 * First walk fix (38c41ea): a turn cell is reached only near its centre line; braking on the coast into it; the end
		 * sneak on the ticks it brakes on the last cell.
		 */
		FIX3,

		/**
		 * The walk model as first written (9e995a7): [CURRENT] without the double tap (a fresh press may sprint unforeseen),
		 * without the last cell reached standing in its column (a standing run beside its centre may stall), and with the
		 * end sneak down only on the ticks held for the end (it flips on every press between them, which then moves
		 * crouched unforeseen).
		 */
		MODEL,

		/**
		 * [HideonleafWalkModel.forward] and [HideonleafWalkModel.turnReached]: the coast after one more tick of forward stays
		 * checked; the end sneak stays down once pressed.
		 */
		CURRENT,
	}

	class Run(
		/** Ticks until the last cell counts as reached, and from then until the feet rest (a click waits for that). */
		val ticks: Int,
		val restTicks: Int,
		val cells: Int,
		val turns: Int,
		/** Columns entered that the planner did not check, and the ticks without ground under the body. */
		val unchecked: Int,
		val unsupportedTicks: Int,
		/** Largest offset off a turn's next leg towards the old direction (blocks; 0 without turns). */
		val drift: Double,
		/** Distance of the feet at rest from the last cell's centre. */
		val endCoast: Double,
		val stalled: Boolean,
		/** Ticks that sprinted although the walk rules took the press for a walk (vanilla's double tap). */
		val unforeseenSprints: Int,
		/** Releases of the end sneak before the walk's end, and whether the walk ended with it released after all. */
		val sneakFlips: Int,
		val sneakDropped: Boolean,
	)

	/** Sums of [Run]s under one rule set. */
	class Totals {
		var runs = 0
		var cells = 0
		var turns = 0
		var ticks = 0
		var restTicks = 0
		var unchecked = 0
		var uncheckedRuns = 0
		var unsupportedTicks = 0
		var unsupportedRuns = 0
		var turnRuns = 0
		var driftSum = 0.0
		var maxDrift = 0.0
		var endCoastSum = 0.0
		var maxEndCoast = 0.0
		var stalls = 0
		var unforeseenSprints = 0
		var unforeseenSprintRuns = 0
		var sneakFlips = 0
		var sneakFlipRuns = 0
		var sneakDropped = 0

		fun add(run: Run) {
			runs++
			cells += run.cells
			turns += run.turns
			ticks += run.ticks
			restTicks += run.restTicks
			unchecked += run.unchecked
			if (run.unchecked > 0) uncheckedRuns++
			unsupportedTicks += run.unsupportedTicks
			if (run.unsupportedTicks > 0) unsupportedRuns++
			if (run.turns > 0) {
				turnRuns++
				driftSum += run.drift
				maxDrift = max(maxDrift, run.drift)
			}
			endCoastSum += run.endCoast
			maxEndCoast = max(maxEndCoast, run.endCoast)
			if (run.stalled) stalls++
			unforeseenSprints += run.unforeseenSprints
			if (run.unforeseenSprints > 0) unforeseenSprintRuns++
			sneakFlips += run.sneakFlips
			if (run.sneakFlips > 0) sneakFlipRuns++
			if (run.sneakDropped) sneakDropped++
		}

		fun add(other: Totals) {
			runs += other.runs
			cells += other.cells
			turns += other.turns
			ticks += other.ticks
			restTicks += other.restTicks
			unchecked += other.unchecked
			uncheckedRuns += other.uncheckedRuns
			unsupportedTicks += other.unsupportedTicks
			unsupportedRuns += other.unsupportedRuns
			turnRuns += other.turnRuns
			driftSum += other.driftSum
			maxDrift = max(maxDrift, other.maxDrift)
			endCoastSum += other.endCoastSum
			maxEndCoast = max(maxEndCoast, other.maxEndCoast)
			stalls += other.stalls
			unforeseenSprints += other.unforeseenSprints
			unforeseenSprintRuns += other.unforeseenSprintRuns
			sneakFlips += other.sneakFlips
			sneakFlipRuns += other.sneakFlipRuns
			sneakDropped += other.sneakDropped
		}
	}

	private val scratch = DoubleArray(2)

	/** Debugging aid: called with each tick's state. */
	var trace: ((String) -> Unit)? = null

	/**
	 * Replays the walk over [path] from the feet at ([startX], [startZ]) in [start], at rest, the camera at [startYaw] and
	 * [startPitch] and aimed at [walkPitch] while walking; [seed] seeds the camera's human profile. With [etherAfter] an
	 * etherwarp follows the walk: its end sneaks.
	 */
	fun replay(
		path: List<Long>, start: Long, startX: Double, startZ: Double, startYaw: Float, startPitch: Float, walkPitch: Float, seed: Long, rules: Rules,
		etherAfter: Boolean = false,
	): Run {
		HumanRotation.clear()
		HumanRotation.seed(seed)
		val checked = checkedColumns(path, start)
		val seen = LongOpenHashSet()
		var turns = 0
		for (index in path.indices) if (HideonleafWalkModel.turnNormalAt(path, index, start, scratch)) turns++
		var x = startX
		var z = startZ
		var vx = 0.0
		var vz = 0.0
		var yaw = startYaw
		var pitch = startPitch
		var sprinting = false
		var sprintTrigger = 0
		var forwardDown = false
		var unforeseenSprints = 0
		// The shift key of the last tick (the next one crouches on it), the end sneak's latch and its releases.
		var shiftDown = false
		var endSneak = false
		var sneaked = false
		var sneakFlips = 0
		var index = 0
		var ticks = 0
		var now = START_NS
		var aimYaw = Float.NaN
		var best = Double.MAX_VALUE
		var stall = 0
		var stalled = false
		var unchecked = 0
		var unsupported = 0
		var drift = 0.0
		var rest = 0
		try {
			while (ticks < MAX_TICKS) {
				val velocity = hypot(vx, vz)
				val blocksPerTick = speed * (if (sprinting) HideonleafWalkModel.SPRINT_FACTOR else 1.0) * GROUND_BLOCKS_PER_SPEED
				while (index < path.size) {
					val cell = path[index]
					val horizontal = hypot(BlockPos.getX(cell) + 0.5 - x, BlockPos.getZ(cell) + 0.5 - z)
					val last = index == path.size - 1
					// The current rules take the last cell as reached standing anywhere in its column.
					if (!(rules == Rules.CURRENT && last && HideonleafWalkModel.standingIn(cell, x, z, velocity))) {
						if (horizontal >= HideonleafWalkModel.arriveRadius(last, velocity, blocksPerTick)) break
						if (rules == Rules.FIX3) {
							val along = HideonleafWalkModel.turnAlongAt(path, index, start, x, z, scratch)
							if (!along.isNaN() && along < -OLD_TURN_LEAD) break
						}
						val model = rules == Rules.MODEL || rules == Rules.CURRENT
						if (model && !HideonleafWalkModel.turnReached(path, index, start, x, z, velocity, scratch)) break
					}
					index++
					best = Double.MAX_VALUE
					stall = 0
				}
				if (index >= path.size) break
				val cell = path[index]
				val last = index == path.size - 1
				val dx = BlockPos.getX(cell) + 0.5 - x
				val dz = BlockPos.getZ(cell) + 0.5 - z
				val horizontal = hypot(dx, dz)
				if (horizontal < best - 0.05) {
					best = horizontal
					stall = 0
				} else if (++stall > STALL_TICKS) {
					stalled = true
					break
				}
				val targetYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
				if (aimYaw.isNaN() || abs(Mth.wrapDegrees(targetYaw - aimYaw)) > REAIM_ANGLE || !HumanRotation.isActive) {
					aimYaw = targetYaw
					HumanRotation.aim(yaw, pitch, targetYaw, walkPitch, now, track = true, slack = HumanRotation.WALK_SLACK)
				}
				val yawError = abs(Mth.wrapDegrees(targetYaw - yaw))
				val sprintKey = horizontal + (path.size - index - 1) > HideonleafWalkModel.SPRINT_REMAINING
				// Before the walk fixes the run braked for its end once the feet were within 1.3 × the speed + 0.2 of it.
				val endBraking = last && horizontal < velocity * OLD_BRAKING_FACTOR + 0.2
				val turnLimit = if (velocity > 0.5) 30.0f else 50.0f
				val forward: Boolean
				val sprintPressed: Boolean
				// Whether the rules took a press for a sprint: the old rules only knew the sprint key.
				val foreseen: Boolean
				val sneak: Boolean
				when (rules) {
					Rules.BEFORE -> {
						forward = yawError < turnLimit && !endBraking
						sprintPressed = forward && sprintKey
						foreseen = sprintPressed || sprinting
						sneak = false
					}
					Rules.FIX3 -> {
						val along = HideonleafWalkModel.turnAlongAt(path, index, start, x, z, scratch)
						val turnBraking = !along.isNaN() && velocity * HideonleafWalkModel.COAST_FACTOR > OLD_TURN_OVERSHOOT - along
						forward = yawError < turnLimit && !turnBraking && !endBraking
						sprintPressed = forward && sprintKey
						foreseen = sprintPressed || sprinting
						sneak = etherAfter && last && (turnBraking || endBraking)
					}
					Rules.MODEL, Rules.CURRENT -> {
						val current = rules == Rules.CURRENT
						val doubleTap = current && HideonleafWalkModel.doubleTap(sprintTrigger, forwardDown, shiftDown, sprinting)
						val crouch = if (current && shiftDown) SNEAKING_SPEED else 1.0
						val decision = HideonleafWalkModel.forward(path, index, start, x, z, vx, vz, yaw, speed, sprintKey, sprinting, doubleTap, crouch, scratch)
						forward = yawError < turnLimit && (decision == HideonleafWalkModel.FREE || decision == HideonleafWalkModel.STEP_ON)
						sprintPressed = forward && sprintKey && decision != HideonleafWalkModel.STEP_ON
						foreseen = sprintPressed || sprinting || doubleTap
						val endHold = etherAfter && last && decision == HideonleafWalkModel.HOLD_END
						if (current && endHold) endSneak = true
						sneak = if (current) endSneak else endHold
					}
				}
				if (shiftDown && !sneak) sneakFlips++
				if (sneak) sneaked = true
				// The frames until the next player tick turn the camera; that tick moves with the new facing.
				repeat(FRAMES_PER_TICK) {
					now += FRAME_NS
					if (HumanRotation.step(yaw, pitch, now)) {
						yaw = HumanRotation.outYaw
						pitch = HumanRotation.outPitch
					}
				}
				// Vanilla (LocalPlayer.aiStep): the sprint trigger counts down; last tick's shift key crouches this tick and
				// clears the trigger; a fresh forward press arms it for the sprint window or, while it still runs, sprints (the
				// double tap); the sprint key starts a sprint while forward is held; neither starts one crouched; releasing
				// forward ends it. A crouched press moves at the sneaking speed.
				if (sprintTrigger > 0) sprintTrigger--
				val crouched = shiftDown
				if (crouched) sprintTrigger = 0
				if (forward && !sprinting && !crouched) {
					if (!forwardDown) {
						if (sprintTrigger > 0) sprinting = true else sprintTrigger = SPRINT_WINDOW
					}
					if (sprintPressed) sprinting = true
				}
				if (!forward) sprinting = false
				forwardDown = forward
				shiftDown = sneak
				if (sprinting && !foreseen) unforeseenSprints++
				if (forward) {
					val acceleration = HideonleafWalkModel.acceleration(speed, sprinting) * if (crouched) SNEAKING_SPEED else 1.0
					val radians = Math.toRadians(yaw.toDouble())
					vx -= sin(radians) * acceleration
					vz += cos(radians) * acceleration
				}
				x += vx
				z += vz
				vx *= HideonleafWalkModel.GROUND_DRAG
				vz *= HideonleafWalkModel.GROUND_DRAG
				ticks++
				trace?.invoke(
					"t=$ticks i=$index ${"%.2f".format(x)},${"%.2f".format(z)} v=${"%.3f".format(hypot(vx, vz))} yaw=${"%.1f".format(yaw)} " +
						"target=${"%.1f".format(targetYaw)} fwd=$forward sprint=$sprinting crouched=$crouched sneak=$sneak",
				)
				val from = if (index == 0) start else path[index - 1]
				val entered = enter(checked, seen, x, z)
				if (entered > 0) trace?.invoke("  UNCHECKED column ${floor(x).toInt()},${floor(z).toInt()}")
				unchecked += entered
				if (!supported(x, z, BlockPos.getY(from), BlockPos.getY(cell))) unsupported++
				drift = max(drift, legOffset(path, index, start, x, z))
			}
			// Forward released at the end (or after a stall): the run coasts to rest.
			val level = BlockPos.getY(path.last())
			while (hypot(vx, vz) >= REST_MOTION && rest < MAX_TICKS) {
				x += vx
				z += vz
				vx *= HideonleafWalkModel.GROUND_DRAG
				vz *= HideonleafWalkModel.GROUND_DRAG
				rest++
				val entered = enter(checked, seen, x, z)
				if (entered > 0) trace?.invoke("  UNCHECKED column ${floor(x).toInt()},${floor(z).toInt()} while coasting to rest at ${"%.2f".format(x)},${"%.2f".format(z)}")
				unchecked += entered
				if (!supported(x, z, level, level)) unsupported++
			}
		} finally {
			HumanRotation.clear()
		}
		val end = path.last()
		val endCoast = hypot(x - BlockPos.getX(end) - 0.5, z - BlockPos.getZ(end) - 0.5)
		val dropped = index >= path.size && sneaked && !shiftDown
		return Run(ticks, rest, path.size, turns, unchecked, unsupported, drift, endCoast, stalled, unforeseenSprints, sneakFlips, dropped)
	}

	/** Offset off the next leg of the last turn reached (on a walk cell before [index]), or 0 before the first turn. */
	private fun legOffset(path: List<Long>, index: Int, start: Long, x: Double, z: Double): Double {
		var turnIndex = index - 1
		while (turnIndex >= 0 && !HideonleafWalkModel.turnNormalAt(path, turnIndex, start, scratch)) turnIndex--
		if (turnIndex < 0) return 0.0
		val cell = path[turnIndex]
		return (x - BlockPos.getX(cell) - 0.5) * scratch[0] + (z - BlockPos.getZ(cell) - 0.5) * scratch[1]
	}

	/** 1 when the feet centre enters a column for the first time that the planner did not check. */
	private fun enter(checked: LongOpenHashSet, seen: LongOpenHashSet, x: Double, z: Double): Int {
		val column = column(floor(x).toInt(), floor(z).toInt())
		if (checked.contains(column) || !seen.add(column)) return 0
		return 1
	}

	/** Some column under the body (half width 0.3) has ground between the two walk levels, or a block below the lower one. */
	private fun supported(x: Double, z: Double, levelA: Int, levelB: Int): Boolean {
		val low = min(levelA, levelB) - 2
		val high = max(levelA, levelB) - 1
		for (cx in floor(x - HALF_WIDTH).toInt()..floor(x + HALF_WIDTH).toInt()) {
			for (cz in floor(z - HALF_WIDTH).toInt()..floor(z + HALF_WIDTH).toInt()) {
				for (y in low..high) if (cells.flags(cx, y, cz) and WarpBlocks.SUPPORT != 0) return true
			}
		}
		return false
	}

	companion object {
		private const val MAX_TICKS = 600
		private const val STALL_TICKS = 40
		private const val FRAMES_PER_TICK = 3
		private const val FRAME_NS = 1_000_000_000L / 60
		private const val START_NS = 1_000_000_000L

		/** Bot constants (HideonleafBot): walk re-aim angle, ground blocks per tick per speed point, rest motion. */
		private const val REAIM_ANGLE = 1.5f
		/** The walk rules of [Rules.BEFORE] and [Rules.FIX3]: end braking factor, turn lead and turn overshoot. */
		private const val OLD_BRAKING_FACTOR = 1.3
		private const val OLD_TURN_LEAD = 0.4
		private const val OLD_TURN_OVERSHOOT = 0.3
		private const val GROUND_BLOCKS_PER_SPEED = 2.8
		private const val REST_MOTION = 0.003
		private const val HALF_WIDTH = 0.3

		/** Vanilla's default sprint window (Options.sprintWindow): ticks a fresh forward press arms the double tap for. */
		private const val SPRINT_WINDOW = 7

		/** Vanilla's default sneaking speed (Attributes.SNEAKING_SPEED): the share of the input a crouched press keeps. */
		private const val SNEAKING_SPEED = 0.3

		private fun column(x: Int, z: Int): Long = BlockPos.asLong(x, 0, z)

		/**
		 * The columns the planner checks for a walk over [path] from [start] (HideonleafRouteSearch): the start and the
		 * walk cells, the corners a diagonal step passes (cornerHolds), the cell a turn overshoots into (turnHolds) and
		 * the end's coast cells (comesToRest).
		 */
		fun checkedColumns(path: List<Long>, start: Long): LongOpenHashSet {
			val checked = LongOpenHashSet()
			checked.add(column(BlockPos.getX(start), BlockPos.getZ(start)))
			var from = start
			for ((index, cell) in path.withIndex()) {
				val x = BlockPos.getX(cell)
				val z = BlockPos.getZ(cell)
				checked.add(column(x, z))
				val dx = Integer.signum(x - BlockPos.getX(from))
				val dz = Integer.signum(z - BlockPos.getZ(from))
				if (dx != 0 && dz != 0) {
					checked.add(column(BlockPos.getX(from) + dx, BlockPos.getZ(from)))
					checked.add(column(BlockPos.getX(from), BlockPos.getZ(from) + dz))
				}
				val next = path.getOrNull(index + 1)
				if (next == null) {
					checked.add(column(x + dx, z + dz))
					if (dx != 0 && dz != 0) {
						checked.add(column(x + dx, z))
						checked.add(column(x, z + dz))
					}
				} else if (Integer.signum(BlockPos.getX(next) - x) != dx || Integer.signum(BlockPos.getZ(next) - z) != dz) {
					checked.add(column(x + dx, z + dz))
				}
				from = cell
			}
			return checked
		}
	}
}
