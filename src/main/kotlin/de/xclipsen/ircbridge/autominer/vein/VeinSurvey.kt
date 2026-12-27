package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.PadBlocks
import de.xclipsen.ircbridge.automation.travel.PadGuard
import de.xclipsen.ircbridge.automation.travel.TravelPads
import de.xclipsen.ircbridge.automation.travel.WalkCells
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import java.util.Locale

/**
 * One Mithril vein of the world and the standing line along it (client thread): [begin] at one of its blocks, [tick] plans
 * a slice until [line] is there or the planner gives up, [onBlockChanged] keeps the map current. The Auto Miner has one for
 * its run ([de.xclipsen.ircbridge.autominer.AutoMinerDriver.survey]), [VeinLineOverlay] one for the vein under the crosshair.
 */
internal class VeinSurvey {
	var map: VeinMap? = null
		private set
	private var planner: VeinLinePlanner? = null
	private var pads: PadGuard? = null
	/** The world with launch pads and portals as walls: where the line and the feet on it may go. */
	var ground: WarpCells? = null
		private set
	/** One-block steps may be part of the line. */
	private var steps = true
	private var ticks = 0
	private var nanos = 0L
	private var worstNanos = 0L

	/** Null before [begin] and after [clear]. */
	val status: VeinLinePlanner.Status? get() = planner?.status
	val line: VeinLine? get() = planner?.line

	/** Starts the plan for the vein of the block [ore] from where the player stands; the reason when it cannot. */
	fun begin(client: Minecraft, ore: BlockPos, steps: Boolean): String? {
		val player = client.player ?: return "not in a world"
		val level = client.level ?: return "not in a world"
		if (VeinMap.kindOf(level.getBlockState(ore)) == VeinMap.NONE) return "no Mithril or Titanium at that block"
		val pads = TravelPads.guard(LocationTracker.currentIsland, PadBlocks.of(level))
		val cells = pads.along(EtherwarpRays.levelCells(level))
		val start = WalkCells.standingCell(cells, player.x, player.y, player.z) ?: return "not standing on a walkable cell"
		clear()
		this.steps = steps
		val map = VeinMap(ore.asLong())
		val at = BlockPos.MutableBlockPos()
		planner = VeinLinePlanner(map, cells, { x, y, z -> VeinMap.kindOf(level.getBlockState(at.set(x, y, z))) }, start, steps)
		this.map = map
		this.pads = pads
		ground = cells
		return null
	}

	fun clear() {
		map = null
		planner = null
		pads = null
		ground = null
		ticks = 0
		nanos = 0L
		worstNanos = 0L
	}

	/** Once per tick: plans a slice; true in the tick the plan ends, with a [line] or without. */
	fun tick(): Boolean {
		pads?.refresh()
		val planner = planner?.takeIf { it.status == VeinLinePlanner.Status.RUNNING } ?: return false
		val began = System.nanoTime()
		var took: Long
		var status: VeinLinePlanner.Status
		do {
			status = planner.run(CHECKS_AT_ONCE)
			took = System.nanoTime() - began
		} while (status == VeinLinePlanner.Status.RUNNING && took < NANOS_PER_TICK)
		ticks++
		nanos += took
		worstNanos = maxOf(worstNanos, took)
		return status != VeinLinePlanner.Status.RUNNING
	}

	/** Every client-side block change: mined and regrown ore. */
	fun onBlockChanged(pos: BlockPos, newState: BlockState) {
		val map = map ?: return
		val level = Minecraft.getInstance().level ?: return
		map.onBlockChanged(pos.asLong(), VeinMap.kindOf(newState), EtherwarpRays.levelCells(level))
	}

	/** The planned line for the trace, two points per block: `reached=.. length=.. steps=<s>:<rise>,.. line=<x>,<feet>,<z>;..`. */
	fun traceLine(): String {
		val line = line ?: return statusLine()
		val pieces = maxOf(1, (2 * line.length).toInt())
		val points = (0..pieces).map { line.length * it / pieces }
		return statusLine() + " at=" + line.steps.joinToString(",") { String.format(Locale.ROOT, "%.1f:%.1f", it.s, it.rise) } +
			" line=" + points.joinToString(";") { String.format(Locale.ROOT, "%.2f,%.2f,%.2f", line.x(it), line.feetY(it), line.z(it)) }
	}

	fun statusLine(): String {
		val planner = planner ?: return "off"
		val map = map ?: return "off"
		val cost = String.format(Locale.ROOT, "planned=%d ticks (%.1f ms, worst %.1f ms), cells=%d, checks=%d", ticks, nanos / 1.0e6, worstNanos / 1.0e6, planner.cellCount, planner.sightChecks)
		val vein = "plan=${planner.status.name.lowercase(Locale.ROOT)}, steps=${if (steps) "on" else "off"}, vein=${map.size} (${map.aliveCount} standing)"
		val line = planner.line ?: return "$vein, $cost"
		return "$vein, reached=${share(line.reached, line.blocks)}, fromThisFloor=${share(planner.seenFromGround, line.blocks)}, " +
			String.format(Locale.ROOT, "length=%.1f, ", line.length) +
			"stepsUp=${line.steps.count { it.rise > 0 }}, stepsDown=${line.steps.count { it.rise < 0 }}, grownSince=${map.size - line.blocks}, $cost"
	}

	private fun share(blocks: Int, of: Int): String = "$blocks (${blocks * 100 / of}%)"

	private companion object {
		/** Planning time per tick, whatever the machine makes of it: a normal vein takes about a second, a big one a few. */
		const val NANOS_PER_TICK = 1_500_000L
		/** Sight checks between two looks at the clock. */
		const val CHECKS_AT_ONCE = 100
	}
}
