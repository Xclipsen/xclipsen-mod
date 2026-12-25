package de.xclipsen.ircbridge.autominer.walk

import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import kotlin.math.sqrt

/**
 * The Glacite Tunnels' fixed mining spots per ore (la 2026-12-20): Aquamarine, Citrine, Onyx and Peridot (as
 * `gemstone:<glass colour>`), Glacite, Umber and Tungsten, each a standing cell with the exposed ores of that family in
 * reach. `scripts/glacite-spots.py` builds them from a Bobby cache of the tunnels into
 * `assets/xclipsen/data/glacite-spots.json`; the ores there are fixed and grow back, so the list holds. The Commission
 * Macro's walker travels to the best of them ([best]) when no spot of a commission's ore is in the loaded area, and
 * picks the actual spot by the live ore index once it is there. Loaded once on first use (a few kilobytes).
 */
internal object GlaciteSpots {
	class Spot(val cell: Long, val ores: Int) {
		/** Straight distance from ([x], [y], [z]) (feet) to the spot's standing cell. */
		fun distanceTo(x: Double, y: Double, z: Double): Double {
			val dx = BlockPos.getX(cell) + 0.5 - x
			val dy = BlockPos.getY(cell) - y
			val dz = BlockPos.getZ(cell) + 0.5 - z
			return sqrt(dx * dx + dy * dy + dz * dz)
		}
	}

	@Volatile
	private var loaded: Map<String, List<Spot>>? = null

	/** The spots of [family] (a HypixelOres family name), best first; empty for other families. */
	fun spots(family: String): List<Spot> = all()[family].orEmpty()

	fun all(): Map<String, List<Spot>> = loaded ?: load().also { loaded = it }

	private fun load(): Map<String, List<Spot>> = try {
		val stream = requireNotNull(GlaciteSpots::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }
		stream.bufferedReader().use { parse(it.readText()) }
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the Glacite Tunnels spot list", exception)
		emptyMap()
	}

	/** The spot list JSON (`{"spots": {"glacite": [[x, y, z, ores], …], …}}`), bounded and checked; throws on a bad file. */
	internal fun parse(json: String): Map<String, List<Spot>> {
		val spots = JsonParser.parseString(json).asJsonObject.getAsJsonObject("spots")
		val result = HashMap<String, List<Spot>>()
		for ((family, entries) in spots.entrySet().take(MAX_FAMILIES)) {
			require(family.length <= MAX_FAMILY_LENGTH && family.all { it.isLetterOrDigit() || it == ':' || it == '_' }) { "bad family '$family'" }
			result[family] = entries.asJsonArray.take(MAX_SPOTS).map { element ->
				val entry = element.asJsonArray
				require(entry.size() == 4) { "a spot is [x, y, z, ores]" }
				val x = entry[0].asInt
				val y = entry[1].asInt
				val z = entry[2].asInt
				require(x in COORDINATE_RANGE && z in COORDINATE_RANGE && y in Y_RANGE) { "spot $x,$y,$z out of range" }
				Spot(BlockPos.asLong(x, y, z), entry[3].asInt.coerceIn(0, MAX_ORES))
			}
		}
		return result
	}

	/**
	 * The listed spot of [families] that gives the most ores per tick of the way there from ([x], [y], [z]): its ores
	 * over the straight distance times [DETOUR] in [ticksPerBlock] plus their mining ([ticksPerOre] each). Spots within
	 * [minDistance] (the area the walker just searched) and the ones [skip] rejects are left out; null when none is left.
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
	): Spot? {
		var best: Spot? = null
		var bestRate = 0.0
		for (family in families) {
			for (spot in spots(family)) {
				val distance = spot.distanceTo(x, y, z)
				if (distance < minDistance || skip(spot.cell)) continue
				val rate = spot.ores / (distance * DETOUR * ticksPerBlock + spot.ores * ticksPerOre)
				if (rate > bestRate) {
					bestRate = rate
					best = spot
				}
			}
		}
		return best
	}

	private val LOGGER = LoggerFactory.getLogger("XclipsenGlaciteSpots")
	private const val RESOURCE = "/assets/xclipsen/data/glacite-spots.json"
	/** Tunnel ways bend: the walk is about this much longer than the straight line. */
	const val DETOUR = 1.4
	private const val MAX_FAMILIES = 16
	private const val MAX_FAMILY_LENGTH = 32
	private const val MAX_SPOTS = 256
	private const val MAX_ORES = 1000
	private val COORDINATE_RANGE = -30_000_000..30_000_000
	private val Y_RANGE = -64..320
}
