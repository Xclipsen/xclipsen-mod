package de.xclipsen.ircbridge.automation.travel

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/** A place on an island (feet). */
internal class WarpPlace(val x: Double, val y: Double, val z: Double) {
	fun distance(x: Double, y: Double, z: Double): Double {
		val dx = this.x - x
		val dy = this.y - y
		val dz = this.z - z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}
}

/** One destination of Hypixel's `/warp <id>`. */
internal class Warp(
	val id: String,
	/** Other names Hypixel takes for it. */
	val aliases: List<String>,
	val island: IslandType,
	/** Where it lands; null where that is drawn or the player sets it. */
	val landing: WarpPlace?,
	/** Blocks around [landing] that count as there. */
	val radius: Double,
	/** What unlocks it (`nothing`, `scroll`, `scroll+mvp_plus`, `event`, `level`), for the player to read. */
	val needs: String,
	/** False: never taken by a bot (a drawn or movable landing, an event, another visit to the Rift). */
	val usable: Boolean,
) {
	/** Whether feet at ([x], [y], [z]) stand where this warp lands, with [landing] as the place to expect. */
	fun isAt(landing: WarpPlace?, x: Double, y: Double, z: Double): Boolean =
		landing != null && landing.distance(x, landing.y, z) <= radius && abs(y - landing.y) <= HEIGHT_TOLERANCE

	companion object {
		const val HEIGHT_TOLERANCE = 4.0
	}
}

/** A part of an island the walker gets neither out of nor into ([WalkSearch] with every climb, leap and swim, with Jump Boost and without): [boxes] of blocks (lowest x, y, z, highest x, y, z). */
internal class WarpPocket(val island: IslandType, val name: String, private val boxes: List<IntArray>) {
	fun contains(x: Double, y: Double, z: Double): Boolean = boxes.hold(x, y, z)
}

/** Only a long way around ([WarpChoice.AROUND_BLOCKS]) leads [from] these boxes, null: from anywhere else on the island, [to] those. The way back may be a short one. */
internal class WarpDetour(val island: IslandType, val name: String, private val from: List<IntArray>?, private val to: List<IntArray>) {
	fun leads(x: Double, y: Double, z: Double, toX: Double, toY: Double, toZ: Double): Boolean =
		to.hold(toX, toY, toZ) && if (from == null) !to.hold(x, y, z) else from.hold(x, y, z)
}

private fun List<IntArray>.hold(x: Double, y: Double, z: Double): Boolean =
	any { x >= it[0] && x < it[3] + 1 && y >= it[1] && y < it[4] + 1 && z >= it[2] && z < it[5] + 1 }

/**
 * Hypixel's `/warp` destinations (`assets/xclipsen/data/warps.json`): name, island, landing, what they need. The same for
 * every player; what an account has not unlocked and what was measured in the game is in [WarpMemory].
 */
internal object Warps {
	/** Everything in the file. */
	internal class Listed(val warps: List<Warp>, val pockets: List<WarpPocket>, val detours: List<WarpDetour>)

	private val listed: Listed by lazy(::load)

	val all: List<Warp> get() = listed.warps

	/** The part of [island] around ([x], [y], [z]) that no way on foot leads out of or into; null in its main part. */
	fun pocket(island: IslandType, x: Double, y: Double, z: Double): WarpPocket? = listed.pockets.firstOrNull { it.island == island && it.contains(x, y, z) }

	/** Whether the way from ([x], [y], [z]) on [island] to ([toX], [toY], [toZ]) is a long one around, though the two are close. */
	fun leadsAround(island: IslandType, x: Double, y: Double, z: Double, toX: Double, toY: Double, toZ: Double): Boolean =
		listed.detours.any { it.island == island && it.leads(x, y, z, toX, toY, toZ) }

	fun on(island: IslandType): List<Warp> = all.filter { it.island == island }

	/** The destination called [name] (its id or another name of it), in any case. */
	fun byName(name: String): Warp? = name.lowercase(Locale.ROOT).let { key -> all.firstOrNull { it.id == key || key in it.aliases } }

	private fun load(): Listed = try {
		parse(resource())
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the warp list", exception)
		Listed(emptyList(), emptyList(), emptyList())
	}

	internal fun resource(): String =
		requireNotNull(Warps::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }.bufferedReader().use { it.readText() }

	/**
	 * Every line checked; throws on the first bad one. [padsOn] an island null: the pad list did not load. The names stay known
	 * then ([WarpMemory] keeps what it learned about them), but no destination is usable.
	 */
	internal fun parse(json: String, padsOn: (IslandType) -> List<TravelPad>? = TravelPads::on): Listed {
		val root = JsonParser.parseString(json).asJsonObject
		require(root["format"].asInt == FORMAT) { "unknown format" }
		val names = HashSet<String>()
		val warps = root.getAsJsonArray("warps").map { element ->
			val warp = warp(element.asJsonObject, padsOn)
			for (name in warp.aliases + warp.id) {
				require(NAME.matches(name)) { "bad name '$name'" }
				require(names.add(name)) { "'$name' is there twice" }
			}
			warp
		}
		return Listed(warps, root["pockets"]?.asJsonArray?.map { pocket(it.asJsonObject) }.orEmpty(), root["detours"]?.asJsonArray?.map { detour(it.asJsonObject) }.orEmpty())
	}

	private fun pocket(line: JsonObject): WarpPocket {
		val name = line["name"].asString
		return WarpPocket(IslandType.valueOf(line["island"].asString), name, boxes(name, line["boxes"]))
	}

	private fun detour(line: JsonObject): WarpDetour {
		val name = line["name"].asString
		return WarpDetour(IslandType.valueOf(line["island"].asString), name, line["from"]?.let { boxes(name, it) }, boxes(name, line["to"]))
	}

	private fun boxes(name: String, list: JsonElement): List<IntArray> = list.asJsonArray.map { box -> box.asJsonArray.map { it.asInt }.toIntArray() }.onEach { box ->
		require(box.size == 6 && (0..2).all { box[it] < box[it + 3] }) { "$name: bad box ${box.toList()}" }
	}

	private fun warp(line: JsonObject, padsOn: (IslandType) -> List<TravelPad>?): Warp {
		val id = line["id"].asString
		val at = line["at"].takeUnless { it.isJsonNull }?.asJsonArray?.map { it.asDouble }
		val usable = line["usable"].asBoolean
		val radius = line["radius"].asDouble
		val needs = line["needs"].asString
		require(needs in NEEDS) { "$id: unknown need '$needs'" }
		require(at != null || !usable) { "$id: usable without a landing" }
		if (at != null) {
			require(at.size == 3 && abs(at[0]) <= MAX_XZ && abs(at[2]) <= MAX_XZ && at[1] in Y_RANGE) { "$id: bad landing $at" }
			require(radius in 1.0..MAX_RADIUS) { "$id: bad radius $radius" }
		}
		val island = IslandType.valueOf(line["island"].asString)
		val landing = at?.let { WarpPlace(it[0], it[1], it[2]) }
		return Warp(id, line["also"]?.asJsonArray?.map { it.asString }.orEmpty(), island, landing, radius, needs, usable && padsOn(island) != null)
	}

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/warps")
	private const val RESOURCE = "/assets/xclipsen/data/warps.json"
	private const val FORMAT = 1
	private const val MAX_XZ = 5_000.0
	private const val MAX_RADIUS = 32.0
	private val Y_RANGE = -64.0..320.0
	private val NAME = Regex("[a-z_]{1,24}")
	private val NEEDS = setOf("nothing", "scroll", "scroll+mvp_plus", "event", "level")
}
