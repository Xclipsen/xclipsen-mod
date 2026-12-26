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
	/** False: never taken by a bot (a drawn or movable landing, an event). */
	val usable: Boolean,
	/** Pads and portals within [PAD_BLOCKS] blocks of [landing], nearest first: the way from there keeps off them. Null: nobody knows. */
	val pads: List<TravelPad>?,
	/** Boxes of blocks near [landing] that only a long way around leads to ([WarpChoice.AROUND_BLOCKS]). */
	private val around: List<IntArray> = emptyList(),
) {
	fun leadsAround(x: Double, y: Double, z: Double): Boolean = around.hold(x, y, z)

	/** So close to a pad that a run would slide onto it after the landing: the player has to stand before it. */
	val landsBesidePad: Boolean get() = pads == null || (landing != null && pads.any { it.distance(landing.x, landing.z) <= SLIDE_BLOCKS })

	/** Whether feet at ([x], [y], [z]) stand where this warp lands, with [landing] as the place to expect. */
	fun isAt(landing: WarpPlace?, x: Double, y: Double, z: Double): Boolean =
		landing != null && landing.distance(x, landing.y, z) <= radius && abs(y - landing.y) <= HEIGHT_TOLERANCE

	companion object {
		const val HEIGHT_TOLERANCE = 4.0
		/** A run at Speed 500 goes on for 1.4 blocks once the keys are up, half a body and the landing's spread on top. */
		const val SLIDE_BLOCKS = 3.0
		const val PAD_BLOCKS = 10.0
	}
}

/** A part of an island no way on foot leads out of or into: [boxes] of blocks (lowest x, y, z, highest x, y, z). */
internal class WarpPocket(val island: IslandType, val name: String, private val boxes: List<IntArray>) {
	fun contains(x: Double, y: Double, z: Double): Boolean = boxes.hold(x, y, z)
}

private fun List<IntArray>.hold(x: Double, y: Double, z: Double): Boolean =
	any { x >= it[0] && x < it[3] + 1 && y >= it[1] && y < it[4] + 1 && z >= it[2] && z < it[5] + 1 }

/**
 * Hypixel's `/warp` destinations (`assets/xclipsen/data/warps.json`): name, island, landing, what they need. The same for
 * every player; what an account has not unlocked and what was measured in the game is in [WarpMemory].
 */
internal object Warps {
	/** Everything in the file. */
	internal class Listed(val warps: List<Warp>, val pockets: List<WarpPocket>)

	private val listed: Listed by lazy(::load)

	val all: List<Warp> get() = listed.warps

	/** The part of [island] around ([x], [y], [z]) that no way on foot leads out of or into; null in its main part. */
	fun pocket(island: IslandType, x: Double, y: Double, z: Double): WarpPocket? = listed.pockets.firstOrNull { it.island == island && it.contains(x, y, z) }

	fun on(island: IslandType): List<Warp> = all.filter { it.island == island }

	/** The destination called [name] (its id or another name of it), in any case. */
	fun byName(name: String): Warp? = name.lowercase(Locale.ROOT).let { key -> all.firstOrNull { it.id == key || key in it.aliases } }

	private fun load(): Listed = try {
		parse(resource())
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the warp list", exception)
		Listed(emptyList(), emptyList())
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
		return Listed(warps, root["pockets"]?.asJsonArray?.map { pocket(it.asJsonObject) }.orEmpty())
	}

	private fun pocket(line: JsonObject): WarpPocket {
		val name = line["name"].asString
		return WarpPocket(IslandType.valueOf(line["island"].asString), name, boxes(name, line["boxes"]))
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
		val pads = padsOn(island)?.let { padsNear(it, landing) }
		return Warp(id, line["also"]?.asJsonArray?.map { it.asString }.orEmpty(), island, landing, radius, needs, usable && pads != null, pads, line["around"]?.let { boxes(id, it) }.orEmpty())
	}

	private fun padsNear(pads: List<TravelPad>, at: WarpPlace?): List<TravelPad> = if (at == null) emptyList() else pads
		.filter { it.distance(at.x, at.z) <= Warp.PAD_BLOCKS && it.minY <= at.y + PADS_ABOVE && it.maxY >= at.y - PADS_BELOW }
		.sortedBy { it.distance(at.x, at.z) }

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/warps")
	private const val RESOURCE = "/assets/xclipsen/data/warps.json"
	private const val FORMAT = 1
	private const val MAX_XZ = 5_000.0
	private const val MAX_RADIUS = 32.0
	private const val PADS_ABOVE = 4
	private const val PADS_BELOW = 5
	private val Y_RANGE = -64.0..320.0
	private val NAME = Regex("[a-z_]{1,24}")
	private val NEEDS = setOf("nothing", "scroll", "scroll+mvp_plus", "event", "level")
}
