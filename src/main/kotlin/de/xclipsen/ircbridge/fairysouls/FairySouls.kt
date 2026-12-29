package de.xclipsen.ircbridge.fairysouls

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import kotlin.math.abs

/** One Fairy Soul with a fixed place. */
internal class FairySoul(
	/** Never changes and is never given out again: the players' found lists are kept by it. */
	val id: String,
	val island: IslandType,
	/** The block the soul hangs in. */
	val at: BlockPos,
	/** A place to walk to near it, up to four blocks away: a hint for the way, not a stand to click from. */
	val near: BlockPos,
	/** What is in the way or has to be unlocked first ([FairySouls.NEEDS]). */
	val needs: Set<String>,
	/** The SkyBlock version that added it; null where that is not known. */
	val since: String?,
) {
	/** The feet at [near]. */
	val place: WarpPlace get() = WarpPlace(near.x + 0.5, near.y.toDouble(), near.z + 0.5)

	/** An NPC wants coins for it: the bot pays nobody, and its right click may be the one that pays. */
	val isSold: Boolean get() = "coins" in needs
}

/**
 * The Fairy Souls with a fixed place (`assets/xclipsen/data/fairy-souls.json`, written by `scripts/fairy-souls.py`), the same
 * for every player. The Glacite Tunnels' three count with the Dwarven Mines, as in the game's menu.
 */
internal object FairySouls {
	val all: List<FairySoul> by lazy(::load)
	private val byIsland: Map<IslandType, List<FairySoul>> by lazy { all.groupBy { it.island } }

	/** The islands with souls. */
	val islands: Set<IslandType> get() = byIsland.keys

	fun on(island: IslandType): List<FairySoul> = byIsland[island].orEmpty()

	/** Those of the stored island [names] that have souls; Gson delivers null for a null in the file. */
	fun known(names: Collection<String?>?): MutableSet<String> = islands.map { it.name }.filterTo(LinkedHashSet()) { names?.contains(it) == true }

	private fun load(): List<FairySoul> = try {
		parse(resource())
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the Fairy Soul list", exception)
		emptyList()
	}

	internal fun resource(): String =
		requireNotNull(FairySouls::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }.bufferedReader().use { it.readText() }

	/** Every line checked; throws on the first bad one. */
	internal fun parse(json: String): List<FairySoul> {
		val root = JsonParser.parseString(json).asJsonObject
		require(root["format"].asInt == FORMAT) { "unknown format" }
		val ids = root["retired"].asJsonArray.mapTo(HashSet()) { it.asString }
		return root["souls"].asJsonArray.map { element ->
			soul(element.asJsonObject).also { require(ids.add(it.id)) { "'${it.id}' is there twice or retired" } }
		}
	}

	private fun soul(line: JsonObject): FairySoul {
		val id = line["id"].asString
		require(isId(id)) { "bad id '$id'" }
		val island = IslandType.valueOf(line["island"].asString)
		require(island.modeIdentifier != null) { "$id: on no real island" }
		val at = place(id, line["at"])
		val near = place(id, line["near"])
		require(at.distSqr(near) <= MAX_HINT * MAX_HINT) { "$id: the hint is too far away" }
		val needs = line["needs"]?.asJsonArray?.mapTo(LinkedHashSet()) { it.asString }.orEmpty()
		require(NEEDS.containsAll(needs)) { "$id: unknown needs $needs" }
		return FairySoul(id, island, at, near, needs, line["since"]?.asString)
	}

	/** A block written as [x, y, z], for the line of [id]. */
	fun place(id: String, value: JsonElement): BlockPos {
		val at = value.asJsonArray.map { it.asInt }
		require(at.size == 3 && abs(at[0]) <= MAX_XZ && abs(at[2]) <= MAX_XZ && at[1] in Y_RANGE) { "$id: bad place $at" }
		return BlockPos(at[0], at[1], at[2])
	}

	/** Whether [id] is written like one of the list; a found list may name souls another version of the mod knows. */
	fun isId(id: String): Boolean = ID.matches(id)

	/** The words of `needs`; docs/auto-fairy-souls.md says what each means. */
	val NEEDS = setOf(
		"aotv", "boom", "coins", "dig", "drop", "fire", "gate", "gems", "hotm", "lava", "parkour", "quest", "season", "ticket", "water",
	)
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/fairysouls")
	private const val RESOURCE = "/assets/xclipsen/data/fairy-souls.json"
	private const val FORMAT = 1
	private const val MAX_XZ = 5_000
	private const val MAX_HINT = 8.0
	private val Y_RANGE = -64..320
	private val ID = Regex("[a-z_]{3,24}(_-?\\d{1,4}){3}(_\\d{1,2})?")
}
