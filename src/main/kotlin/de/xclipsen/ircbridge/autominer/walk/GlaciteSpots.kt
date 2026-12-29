package de.xclipsen.ircbridge.autominer.walk

import com.google.gson.JsonParser
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.sqrt

/**
 * The Glacite Tunnels' fixed mining spots per ore (la 2026-12-20): Glacite, Umber, Tungsten and the ten gemstones (as
 * `gemstone:<glass colour>`), each a standing cell with the blocks of that ore it yields until mining there is hardly
 * worth it, every block at one spot only; and the ways between the spots. `scripts/glacite-spots.py` builds them from a
 * Bobby cache of the tunnels into `assets/xclipsen/data/glacite-spots.json`; the ores there are fixed and grow back, so
 * the list holds. The Commission Macro's walker travels to the best of them ([SpotList.best]) when no spot of a commission's ore is
 * in the loaded area, and picks the actual spot by the live ore index once it is there; [RoutePlanner] makes a round of
 * them. Loaded once on first use (20 kilobytes).
 */
internal object GlaciteSpots {
	/** [index]: its place in the whole list, through all ores. */
	class Spot(val cell: Long, val blocks: Int, val index: Int) {
		/** Straight distance from ([x], [y], [z]) (feet) to the spot's standing cell. */
		fun distanceTo(x: Double, y: Double, z: Double): Double {
			val dx = BlockPos.getX(cell) + 0.5 - x
			val dy = BlockPos.getY(cell) - y
			val dz = BlockPos.getZ(cell) + 0.5 - z
			return sqrt(dx * dx + dy * dy + dz * dz)
		}
	}

	/** [spot] and the blocks to walk to it. */
	class Pick(val spot: Spot, val way: Double)

	/** The [spots] of every ore (by HypixelOres family name, best first) and, per [Spot.index], the ways from there: the next spot's index and the blocks to walk, in turn. */
	class SpotList(val spots: Map<String, List<Spot>>, private val ways: List<IntArray>) {
		val size: Int get() = ways.size
		private val all = spots.values.flatten()
		private val walks = AtomicReferenceArray<DoubleArray?>(size)

		/**
		 * Walked blocks from [from] to every spot by [Spot.index], over other spots where the list has no way of its own (up to a fifth too long).
		 * Kept per spot: not to be changed. Any thread.
		 */
		fun walkFrom(from: Spot): DoubleArray = walks.get(from.index) ?: walk(from).also { walks.set(from.index, it) }

		/**
		 * The listed spot of [families] that gives the most blocks per tick of the way there from ([x], [y], [z]): its blocks
		 * over the way in [ticksPerBlock] plus their mining ([ticksPerOre] each). The way: to the nearest spot of any ore,
		 * [DETOUR] times the straight line, and on over the listed ways. Spots within [minDistance] (the area the walker just
		 * searched) and the ones [skip] rejects are left out; null when none is left.
		 */
		fun best(
			families: Collection<String>,
			x: Double,
			y: Double,
			z: Double,
			ticksPerBlock: Double,
			ticksPerOre: Double,
			minDistance: Double,
			skip: (Long) -> Boolean,
		): Pick? {
			val nearest = all.minByOrNull { it.distanceTo(x, y, z) } ?: return null
			val toNearest = nearest.distanceTo(x, y, z) * DETOUR
			val walk = walkFrom(nearest)
			var best: Pick? = null
			var bestRate = 0.0
			for (family in families) {
				for (spot in spots[family].orEmpty()) {
					if (spot.distanceTo(x, y, z) < minDistance || skip(spot.cell)) continue
					val way = toNearest + walk[spot.index]
					val rate = spot.blocks / (way * ticksPerBlock + spot.blocks * ticksPerOre)
					if (rate > bestRate) {
						bestRate = rate
						best = Pick(spot, way)
					}
				}
			}
			return best
		}

		/** Blocks to walk from ([x], [y], [z]) (feet) to [cell]: as in [best], and from the spot nearest to [cell] on to it the same. */
		fun way(x: Double, y: Double, z: Double, cell: Long): Double {
			val toX = BlockPos.getX(cell) + 0.5
			val toY = BlockPos.getY(cell).toDouble()
			val toZ = BlockPos.getZ(cell) + 0.5
			val first = all.minByOrNull { it.distanceTo(x, y, z) } ?: return Spot(cell, 0, 0).distanceTo(x, y, z) * DETOUR
			val last = all.minBy { it.distanceTo(toX, toY, toZ) }
			return (first.distanceTo(x, y, z) + last.distanceTo(toX, toY, toZ)) * DETOUR + walkFrom(first)[last.index]
		}

		/** Whether a spot of any ore is within [blocks] of [cell]. */
		fun isNear(cell: Long, blocks: Double): Boolean =
			all.any { it.distanceTo(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5) <= blocks }

		private fun walk(from: Spot): DoubleArray {
			val blocks = DoubleArray(size) { Double.POSITIVE_INFINITY }
			val open = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
			blocks[from.index] = 0.0
			open += 0.0 to from.index
			while (true) {
				val (walked, spot) = open.poll() ?: return blocks
				if (walked > blocks[spot]) continue
				val ways = ways[spot]
				for (i in ways.indices step 2) {
					val there = walked + ways[i + 1]
					if (there >= blocks[ways[i]]) continue
					blocks[ways[i]] = there
					open += there to ways[i]
				}
			}
		}
	}

	@Volatile
	private var loaded: SpotList? = null

	fun list(): SpotList = loaded ?: load().also { loaded = it }

	private fun load(): SpotList = try {
		val stream = requireNotNull(GlaciteSpots::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }
		stream.bufferedReader().use { parse(it.readText()) }
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the Glacite Tunnels spot list", exception)
		SpotList(emptyMap(), emptyList())
	}

	/**
	 * The spot list JSON (`{"spots": {"glacite": [[x, y, z, blocks], …], …}, "ways": [[spot, spot, blocks walked], …]}`),
	 * bounded and checked; throws on a bad file.
	 */
	internal fun parse(json: String): SpotList {
		val root = JsonParser.parseString(json).asJsonObject
		val result = LinkedHashMap<String, List<Spot>>()
		var count = 0
		val ores = root.getAsJsonObject("spots")
		require(ores.size() <= MAX_FAMILIES) { "${ores.size()} ores" }
		for ((family, entries) in ores.entrySet()) {
			require(family.length <= MAX_FAMILY_LENGTH && family.all { it.isLetterOrDigit() || it == ':' || it == '_' }) { "bad family '$family'" }
			require(entries.asJsonArray.size() <= MAX_SPOTS) { "${entries.asJsonArray.size()} spots of $family" }
			result[family] = entries.asJsonArray.map { element ->
				val entry = element.asJsonArray
				require(entry.size() == 4) { "a spot is [x, y, z, blocks]" }
				val x = entry[0].asInt
				val y = entry[1].asInt
				val z = entry[2].asInt
				require(x in COORDINATE_RANGE && z in COORDINATE_RANGE && y in Y_RANGE) { "spot $x,$y,$z out of range" }
				Spot(BlockPos.asLong(x, y, z), entry[3].asInt.coerceIn(0, MAX_BLOCKS), count++)
			}
		}
		val ways = List(count) { IntArrayList() }
		val listed = root.getAsJsonArray("ways")
		require(listed.size() <= MAX_WAYS) { "${listed.size()} ways" }
		for (element in listed) {
			val way = element.asJsonArray.map { it.asInt }
			require(way.size == 3 && way[0] in ways.indices && way[1] in ways.indices && way[2] in 0..MAX_WAY) { "bad way $way" }
			ways[way[0]].run { add(way[1]); add(way[2]) }
			ways[way[1]].run { add(way[0]); add(way[2]) }
		}
		return SpotList(result, ways.map { it.toIntArray() })
	}

	private val LOGGER = LoggerFactory.getLogger("XclipsenGlaciteSpots")
	private const val RESOURCE = "/assets/xclipsen/data/glacite-spots.json"
	/** Tunnel ways bend: the walk to the nearest spot is about this much longer than the straight line. */
	private const val DETOUR = 1.4
	private const val MAX_FAMILIES = 16
	private const val MAX_FAMILY_LENGTH = 32
	private const val MAX_SPOTS = 256
	private const val MAX_BLOCKS = 1000
	private const val MAX_WAYS = 20_000
	private const val MAX_WAY = 10_000
	private val COORDINATE_RANGE = -30_000_000..30_000_000
	private val Y_RANGE = -64..320
}
