package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.HopScan
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.testmod.TripReference
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.state.BlockState
import java.io.File
import java.util.IdentityHashMap
import java.util.Locale
import java.util.function.Function
import kotlin.math.abs
import kotlin.math.hypot

/**
 * One thread's walks, made inside its own [CrossLoader]; talks to [CrossMain] in lines only, since both sides have their own
 * copy of every class here. A job is `key=value` fields parted by tabs, the answer is lines of the result files:
 * `W` a walk to one goal, `F` a finding, `H` a warp, `T` a tick (only with `trace=1`), `R` a reference.
 */
class CrossWorker : Function<String, String> {
	private val terrains = HashMap<String, CrossTerrain>()
	private val pads = HashMap<String, List<CrossPad>>()

	init {
		BlockWorld.boot()
		// Loads the mod's singletons now: their first draws must not come out of the first walk's luck.
		CrossMemory.forget()
	}

	override fun apply(job: String): String {
		val fields = job.split('\t').associate { it.substringBefore('=') to it.substringAfter('=') }
		val terrain = terrains.getOrPut(fields.getValue("terrain")) { CrossTerrain(File(fields.getValue("folder")), fields.getValue("terrain")) }
		val profile = CrossProfile.of(fields.getValue("profile"))
		val places = fields.getValue("places").split(';').map(::pos)
		return when (fields["mode"]) {
			"reference" -> reference(terrain, profile, places[0], places[1])
			"show" -> show(fields, terrain, profile, places)
			else -> walk(fields, terrain, profile, places)
		}
	}

	/** About the fewest ticks and blocks a body needs on foot, by the simulation's own yardstick. */
	private fun reference(terrain: CrossTerrain, profile: CrossProfile, from: BlockPos, to: BlockPos): String {
		val body = TripReference.Body(profile.speed, profile.step, 0.42, profile.jumpBoost, 0.08, 53.0)
		val way = TripReference(ReferenceTerrain(terrain), body).way(from, to, REFERENCE_NODES) ?: return "R\t-1\t-1\t0\t0"
		return "R\t${fmt(way.ticks)}\t${fmt(way.blocks)}\t${fmt(way.rise)}\t${fmt(way.deepest)}"
	}

	private fun newWalk(fields: Map<String, String>, terrain: CrossTerrain, profile: CrossProfile): CrossWalk {
		val island = fields.getValue("island")
		return CrossWalk(
			terrain, fields.getValue("dimension"), IslandType.valueOf(fields.getValue("type")), profile, pads.getOrPut(island) { pads(File(fields.getValue("pads")), island) },
			fields.getValue("seed").toLong(), fields["view"]?.toInt() ?: CrossWalk.VIEW, fields["reach"]?.toDouble() ?: CrossTraveler.GOAL_REACHED,
		)
	}

	/** The walk as the simulation would log it, from and to the nearest places one can stand at. */
	private fun show(fields: Map<String, String>, terrain: CrossTerrain, profile: CrossProfile, asked: List<BlockPos>): String {
		val limits = fields.getValue("limits").split(';').map(String::toInt)
		val seed = fields.getValue("seed").toInt()
		val log = CrossLog(fields.getValue("island"), fields.getValue("id"), profile, seed)
		val places = asked.map { place -> CrossLog.nearest(terrain, place) ?: return log.start() + log.line(0, "TRIP ${log.name} skipped: nowhere to stand near ${place.toShortString()}") }
		val walk = newWalk(fields, terrain, profile)
		if (!walk.run(places[0], places.drop(1)) { limits[it] }) return log.start() + log.line(0, "TRIP ${log.name} skipped: the body does not fit at ${places[0].toShortString()}")
		// The same for every seed.
		walk.track.legs.last().takeIf { it.outcome != "arrived" && seed == 1 }?.let { it.outcome += wholeMap(terrain, profile, walk.track, it) }
		return log.text(walk.track, asked, places, CrossJudge(terrain, walk.track, profile.step >= 1.0).judge())
	}

	private fun walk(fields: Map<String, String>, terrain: CrossTerrain, profile: CrossProfile, places: List<BlockPos>): String {
		val island = fields.getValue("island")
		val seed = fields.getValue("seed").toLong()
		val limits = fields.getValue("limits").split(';').map(String::toInt)
		val walk = newWalk(fields, terrain, profile)
		val out = StringBuilder()
		val trace = fields["trace"] == "1"
		if (trace) walk.log = { out.append("L\t").append(it).append('\n') }
		val head = "$island\t${fields.getValue("id")}\t${profile.name}\t$seed"
		if (!walk.run(places[0], places.drop(1)) { limits[it] }) return "W\t$head\t1\tno place to stand at the start" + "\t0".repeat(WALK_FIELDS) + "\t${fields.getValue("places").substringBefore(';')}\t${fields.getValue("places").split(';')[1]}\t0"
		val track = walk.track
		track.legs.lastOrNull()?.takeIf { it.outcome != "arrived" }?.let { it.outcome += wholeMap(terrain, profile, track, it) }
		val judge = CrossJudge(terrain, track, profile.step >= 1.0)
		val findings = judge.judge()
		track.legs.forEachIndexed { index, leg -> out.append(summary(head, index + 1, track, leg, places[index], if (index == 0) judge.swings else 0, judge.sprintJumps.count { it.first in leg.from until leg.to })) }
		for (it in findings) {
			out.append("F\t$head\t${it.kind}\t${it.cause}\t${it.place}\t${it.floor}\t${it.tick - track.legs.first().from}\t${fmt(it.x)},${fmt(it.y)},${fmt(it.z)}\t${fmt(it.amount)}\n")
		}
		for (it in judge.incidents()) {
			val at = it.root
			out.append("I\t$head\t${at.kind}\t${at.cause}\t${at.place}\t${at.floor}\t${at.tick - track.legs.first().from}\t${fmt(at.x)},${fmt(at.y)},${fmt(at.z)}\t${fmt(it.lost)}\t${it.length}\t${it.kinds.joinToString("+")}\n")
		}
		out.append(warps(head, terrain, track))
		if (trace) track.ticks.forEachIndexed { index, it ->
			out.append("T\t${index - track.legs.first().from}\t%.2f\t%.2f\t%.2f\tv=%.2f\tyaw=%.2f/%.2f\t%s\t%s\t%s\tstep=%.1f\t%s\talong=%.1f off=%.2f floor=%.2f %s%s%s\n".format(
				Locale.ROOT, it.x, it.y, it.z, it.speed, net.minecraft.util.Mth.wrapDegrees(it.yaw), it.pitch, it.pressed, if (it.ground) "ground" else "air", it.phase, it.step, it.floor, it.along, it.off,
				it.way?.ground(it.along) ?: 0.0, it.way?.shape(terrain, it.along) ?: "", if (it.pushes) " PUSH" else "", if (it.landed) " LANDED" else "",
			))
		}
		return out.toString()
	}

	/** What the walker's own search says about a goal it did not reach when nothing is unloaded and nothing limits it. */
	private fun wholeMap(terrain: CrossTerrain, profile: CrossProfile, track: CrossTrack, leg: CrossTrack.Leg): String {
		val physics = WalkPhysics(stepHeight = profile.step, jumpStrength = 0.42 + 0.1 * profile.jumpBoost, safeFallDistance = 53.0)
		val goal = WalkCells.standingCell(terrain.cells, leg.goal.x + 0.5, leg.goal.y.toDouble(), leg.goal.z + 0.5) ?: return " | whole map: nothing to stand on at the goal"
		fun from(tick: CrossTick): String {
			val start = WalkCells.standingCell(terrain.cells, tick.x, tick.y, tick.z) ?: return "not on a cell"
			val search = WalkSearch(terrain.cells, start, goal, maxNodes = WHOLE_MAP_NODES, physics = physics)
			return if (search.runAll() == WalkSearch.Status.FOUND) "a way, ${search.settled / 1000}k cells looked at" else if (search.settled >= WHOLE_MAP_NODES) "too far" else "no way"
		}
		return " | whole map: from the start ${from(track.ticks[leg.from])}, from the end ${from(track.ticks[leg.to - 1])}"
	}

	private fun summary(head: String, number: Int, track: CrossTrack, leg: CrossTrack.Leg, start: BlockPos, swings: Int, jumps: Int): String {
		val ticks = track.ticks.subList(leg.from.coerceAtMost(track.ticks.size), leg.to.coerceAtMost(track.ticks.size))
		var walked = 0.0
		var flown = 0.0
		var keys = 0
		var rest = 0
		var moving = 0
		var slow = 0
		var turned = 0.0
		for (i in 1 until ticks.size) {
			val a = ticks[i - 1]
			val b = ticks[i]
			turned += turn(a, b)
			if (b.landed) flown += hypot(b.x - a.x, b.z - a.z) else walked += b.speed.let { if (it.isNaN()) 0.0 else it }
			if (a.keys != b.keys) keys++
			if (b.speed >= 0.1) {
				moving++
				if (maxOf(abs(net.minecraft.util.Mth.wrapDegrees(b.yaw - a.yaw)), abs(b.pitch - a.pitch)) < 0.5f) rest++
			}
			if (b.speed < CrossJudge.STILL && b.ground) slow++
		}
		val events = track.events.filter { it.tick in leg.from..leg.to }
		val replans = events.count { it.kind == "REPLAN" && it.tick > leg.from + 2 }
		val first = ticks.indexOfFirst { it.speed >= CrossJudge.STILL }.coerceAtLeast(0)
		// Where the run came to rest with the keys let go: until the next leg began, or the walk was over.
		val rests = track.ticks.getOrNull((track.legs.getOrNull(number)?.from ?: track.ticks.size) - 1)
		val beside = if (rests == null) 0.0 else hypot(rests.x - leg.goal.x - 0.5, rests.z - leg.goal.z - 0.5)
		return "W\t$head\t$number\t${leg.outcome}\t${ticks.size}\t${fmt(walked)}\t${fmt(flown)}\t${fmt(hypot((leg.goal.x - start.x).toDouble(), (leg.goal.z - start.z).toDouble()))}\t" +
			"$replans\t${events.count { it.kind == "LEG" }}\t${ticks.count { it.landed }}\t$slow\t$first\t$keys\t$rest\t$moving\t${ticks.count { it.hurt }}\t$swings\t${start.x},${start.y},${start.z}\t${leg.goal.x},${leg.goal.y},${leg.goal.z}\t${fmt(beside)}\t${fmt(turned)}\t${pans(ticks)}\t$jumps\n"
	}

	/** How often the view turns more than [PAN] degrees within [PAN_TICKS]; a turn that goes on counts once. */
	private fun pans(ticks: List<CrossTick>): Int {
		var pans = 0
		var from = 0
		var at = 1
		while (at < ticks.size) {
			val start = (maxOf(from, at - PAN_TICKS) until at).firstOrNull { turn(ticks[it], ticks[at]) > PAN }
			if (start != null) {
				pans++
				while (at + 1 < ticks.size && turn(ticks[start], ticks[at + 1]) > turn(ticks[start], ticks[at])) at++
				from = at
			}
			at++
		}
		return pans
	}

	private fun turn(a: CrossTick, b: CrossTick): Double = HopScan.turn(a.yaw, a.pitch, b.yaw, b.pitch)

	/**
	 * One line for each warp that was begun: how it ended, after how many ticks, how far the feet went and stood meanwhile, and
	 * where the server put the body: blocks from there down to a floor (-1: none near) and blocks it fell until it stood.
	 */
	private fun warps(head: String, terrain: CrossTerrain, track: CrossTrack): String = buildString {
		val events = track.events.filter { it.kind == "WARP" || it.kind == "AOTV" }
		for ((start, end) in events.zipWithNext()) {
			if (!start.detail.startsWith("start") || end.detail.startsWith("start") || start.tick >= track.ticks.size) continue
			val until = track.events.lastOrNull { it.kind == "CLICK" && it.tick in start.tick..end.tick }?.tick ?: end.tick
			val ticks = track.ticks.subList(start.tick, until.coerceIn(start.tick + 1, track.ticks.size))
			val at = ticks.first()
			append("H\t$head\t${start.kind}\t${end.detail.replace(NUMBER, "N").substringBefore(" (").substringBefore(" saved")}\t${start.tick - track.legs.first().from}\t${ticks.size}\t")
			append("${fmt(ticks.sumOf { if (it.speed.isNaN()) 0.0 else it.speed })}\t${ticks.count { it.speed < CrossJudge.STILL }}\t${fmt(at.x)},${fmt(at.y)},${fmt(at.z)}\t")
			val placed = track.events.lastOrNull { it.kind == "PLACE" && it.tick in start.tick..end.tick }
			val cell = placed?.let { pos(it.detail) }
			val floor = cell?.let { (0..NEAR_FLOOR).firstOrNull { down -> WalkCells.standable(terrain.cells, it.x, it.y - down, it.z) } ?: -1 }
			val stands = placed?.let { track.ticks.drop(it.tick).firstOrNull { tick -> tick.ground } ?: track.ticks.last() }
			append("${cell?.toShortString()?.replace(" ", "") ?: "-"}\t${floor ?: 0}\t${if (cell == null || stands == null) "0" else fmt(cell.y - stands.y)}\n")
		}
	}

	private fun pads(file: File, island: String): List<CrossPad> = file.readLines().drop(1).map { it.split(',') }.filter { it[0] == island && it[1] in PADS }.map { p ->
		// The name of the place it leads to may hold commas: the numbers are counted from the end.
		val n = p.subList(p.size - 7, p.size - 1).map(String::toInt)
		CrossPad(p[1], p.subList(3, p.size - 7).joinToString(","), n[0], n[1], n[2], n[3], n[4], n[5])
	}

	private fun pos(text: String): BlockPos = text.split(',').map { it.trim().toInt() }.let { BlockPos(it[0], it[1], it[2]) }

	private fun fmt(value: Double): String = "%.2f".format(Locale.ROOT, value)

	/** As the simulation's TripTerrain reads the test world, on dry feet. */
	private class ReferenceTerrain(private val terrain: CrossTerrain) : TripReference.Terrain {
		private val cells = IdentityHashMap<BlockState, TripReference.Cell>()

		override fun at(x: Int, y: Int, z: Int): TripReference.Cell = cells.getOrPut(terrain.state(x, y, z)) { cell(terrain.state(x, y, z)) }

		private fun cell(state: BlockState): TripReference.Cell {
			if (state.isAir) return NOTHING
			val shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
			// Water is closed to the walker, so it is to its yardstick.
			val harmful = !state.fluidState.isEmpty || HARMFUL.any { state.`is`(it) }
			val drag = if (state.`is`(Blocks.SOUL_SAND) || state.`is`(Blocks.HONEY_BLOCK)) 2.5 else 1.0
			if (shape.isEmpty) return TripReference.Cell(0.0, 0.0, harmful = harmful, drag = drag)
			return TripReference.Cell(shape.min(Direction.Axis.Y), shape.max(Direction.Axis.Y), state.block is StairBlock, harmful, drag)
		}

		private companion object {
			val NOTHING = TripReference.Cell(0.0, 0.0)
			val HARMFUL = listOf(
				Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.MAGMA_BLOCK, Blocks.CACTUS, Blocks.SWEET_BERRY_BUSH, Blocks.WITHER_ROSE, Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE,
				Blocks.POWDER_SNOW, Blocks.COBWEB, Blocks.NETHER_PORTAL, Blocks.END_PORTAL,
			)
		}
	}

	private companion object {
		const val PAN = 40.0
		const val PAN_TICKS = 10
		const val WALK_FIELDS = 14
		val NUMBER = Regex("-?\\d+(\\.\\d+)?")
		const val NEAR_FLOOR = 6
		const val REFERENCE_NODES = 2_500_000
		const val WHOLE_MAP_NODES = 1_000_000
		val PADS = setOf("exit", "pad_inside", "lift", "portal")
	}
}
