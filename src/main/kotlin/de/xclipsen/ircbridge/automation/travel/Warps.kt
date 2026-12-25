package de.xclipsen.ircbridge.automation.travel

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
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

/** Blocks (inclusive) that throw a player who touches them to another island or another part of this one. */
internal class WarpPad(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int) {
	/** Blocks from ([x], [z]) to its edge, 0 above it. */
	fun distance(x: Double, z: Double): Double = hypot(gap(x, minX, maxX), gap(z, minZ, maxZ))

	private fun gap(at: Double, min: Int, max: Int): Double = maxOf(min - at, 0.0, at - (max + 1))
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
	/** Pads and portals within 10 blocks of [landing], nearest first: the way from there keeps off them. */
	val pads: List<WarpPad> = emptyList(),
) {
	/** So close to a pad that a run would slide onto it after the landing: the player has to stand before it. */
	val landsBesidePad: Boolean get() = landing != null && pads.any { it.distance(landing.x, landing.z) <= SLIDE_BLOCKS }

	/** Whether feet at ([x], [y], [z]) stand where this warp lands, with [landing] as the place to expect. */
	fun isAt(landing: WarpPlace?, x: Double, y: Double, z: Double): Boolean =
		landing != null && landing.distance(x, landing.y, z) <= radius && abs(y - landing.y) <= HEIGHT_TOLERANCE

	companion object {
		const val HEIGHT_TOLERANCE = 4.0
		/** A run at Speed 500 goes on for 1.4 blocks once the keys are up, half a body and the landing's spread on top. */
		const val SLIDE_BLOCKS = 3.0
	}
}

/**
 * Hypixel's `/warp` destinations (`assets/xclipsen/data/warps.json`): name, island, landing, what they need. The same for
 * every player; what an account has not unlocked and what was measured in the game is in [WarpMemory].
 */
internal object Warps {
	@Volatile
	private var loaded: List<Warp>? = null

	val all: List<Warp> get() = loaded ?: load().also { loaded = it }

	fun on(island: IslandType): List<Warp> = all.filter { it.island == island }

	/** The destination called [name] (its id or another name of it), in any case. */
	fun byName(name: String): Warp? = name.lowercase(Locale.ROOT).let { key -> all.firstOrNull { it.id == key || key in it.aliases } }

	private fun load(): List<Warp> = try {
		parse(resource())
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the warp list", exception)
		emptyList()
	}

	internal fun resource(): String =
		requireNotNull(Warps::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }.bufferedReader().use { it.readText() }

	/** Every line checked; throws on the first bad one. */
	internal fun parse(json: String): List<Warp> {
		val root = JsonParser.parseString(json).asJsonObject
		require(root["format"].asInt == FORMAT) { "unknown format" }
		val names = HashSet<String>()
		return root.getAsJsonArray("warps").map { element ->
			val warp = warp(element.asJsonObject)
			for (name in warp.aliases + warp.id) {
				require(NAME.matches(name)) { "bad name '$name'" }
				require(names.add(name)) { "'$name' is there twice" }
			}
			warp
		}
	}

	private fun warp(line: JsonObject): Warp {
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
		return Warp(
			id, line["also"]?.asJsonArray?.map { it.asString }.orEmpty(), IslandType.valueOf(line["island"].asString),
			at?.let { WarpPlace(it[0], it[1], it[2]) }, radius, needs, usable,
			line["pads"]?.asJsonArray?.map { pad(id, it.asJsonArray.map { value -> value.asInt }) }.orEmpty(),
		)
	}

	private fun pad(id: String, box: List<Int>): WarpPad {
		require(box.size == 6 && (0..2).all { box[it] <= box[it + 3] }) { "$id: bad pad $box" }
		return WarpPad(box[0], box[1], box[2], box[3], box[4], box[5])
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
