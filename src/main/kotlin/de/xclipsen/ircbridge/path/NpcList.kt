package de.xclipsen.ircbridge.path

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.abs

/** One NPC on one island. */
internal class Npc(
	val name: String,
	val island: IslandType,
	/** The blocks its feet are in, or those right above them, wherever it is known to stand. */
	val places: List<BlockPos>,
	/** What else it is called. */
	also: List<String>,
) {
	/** By which the command finds it, its own first. */
	val names: List<String> = (listOf(name) + also).map(NpcList::plain)

	/** Finds exactly this one, wherever the player is. */
	val fullName: String = "$name (${island.displayName})"
	private val plainFullNames: List<String> = names.map { "$it ${NpcList.plain(island.displayName)}" }

	/** What the name above its head may say; what is in brackets only the list says. */
	val tags: Set<String> = (listOf(name) + also).flatMapTo(HashSet()) { listOf(NpcList.plain(it), NpcList.plain(it.substringBefore('('))) }

	/** Another one with the same name tag may stand near it. */
	val hasTwins: Boolean = '(' in name

	fun isNamed(tag: String): Boolean = NpcList.plain(tag) in tags

	/** How the [query] ([NpcList.plain]) names it: by one of its names, or by one with the island behind it. */
	fun match(query: String): NameMatch? =
		(names.mapNotNull { NameMatch.of(it, query) } + plainFullNames.mapNotNull { NameMatch.of(it, query) }.filter { it <= NameMatch.PREFIX }).minOrNull()
}

/** How well a typed name fits, best first. */
internal enum class NameMatch {
	EXACT,
	PREFIX,

	/** The start of a word in it. */
	WORD,
	PART,
	;

	companion object {
		fun of(name: String, query: String): NameMatch? = when {
			name == query -> EXACT
			name.startsWith(query) -> PREFIX
			" $query" in name -> WORD
			query in name -> PART
			else -> null
		}
	}
}

/** The NPCs of SkyBlock and where they stand (`assets/xclipsen/data/npcs.json`, written by `scripts/npcs.py`), and the search by name. */
internal object NpcList {
	val all: List<Npc> by lazy(::load)

	/** Without the Rift, where a visit costs something: only for those who are [here] already. */
	private fun offered(here: IslandType): List<Npc> = all.filter { it.island != IslandType.THE_RIFT || it.island == here }

	/** Those that fit [typed], the best first, on the island [here] first among equals. */
	private fun matches(typed: String, npcs: List<Npc>, here: IslandType): List<Pair<Npc, NameMatch>> {
		val query = plain(typed)
		if (query.isEmpty()) return emptyList()
		return npcs.mapNotNull { npc -> npc.match(query)?.let { npc to it } }.sortedWith(compareBy({ it.second }, { it.first.island != here }))
	}

	/** Whom [typed] means: the best match; several when they are equally good and none or more than one of them is on the island [here]. */
	fun meant(typed: String, here: IslandType): List<Npc> {
		val matches = matches(typed, offered(here), here)
		val best = matches.filter { it.second == matches.first().second }.map { it.first }
		return best.filter { it.island == here }.ifEmpty { best }
	}

	/** The one in the Rift that [typed] means, for somebody who is not there. */
	fun inRift(typed: String): Npc? = matches(typed, all.filter { it.island == IslandType.THE_RIFT }, IslandType.THE_RIFT).firstOrNull()?.first

	/** What to complete [typed] to; nothing typed yet: everyone on the island [here]. A name that means several has its island behind it. */
	fun suggestions(typed: String, here: IslandType): List<String> {
		val offered = offered(here)
		val owners = offered.flatMap { it.names }.groupingBy { it }.eachCount()
		val fitting = if (plain(typed).isEmpty()) offered.filter { it.island == here } else matches(typed, offered, here).map { it.first }
		return fitting.take(MOST_SUGGESTIONS).map { if (owners[it.names.first()] == 1) it.name else it.fullName }
	}

	/** For comparing names: lower case, no punctuation, one space between words. */
	fun plain(name: String): String =
		name.lowercase(Locale.ROOT).replace(DROPPED, "").replace(NO_LETTER, " ").trim()

	private fun load(): List<Npc> = try {
		parse(resource())
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the NPC list", exception)
		emptyList()
	}

	internal fun resource(): String =
		requireNotNull(NpcList::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }.bufferedReader().use { it.readText() }

	/** Every line checked; throws on the first bad one. */
	internal fun parse(json: String): List<Npc> {
		val root = JsonParser.parseString(json).asJsonObject
		require(root["format"].asInt == FORMAT) { "unknown format" }
		val names = HashSet<String>()
		return root["npcs"].asJsonArray.map { element ->
			val line = element.asJsonObject
			val name = line["name"].asString
			val island = IslandType.valueOf(line["island"].asString)
			require(island.modeIdentifier != null) { "$name: on no real island" }
			val also = line["also"]?.asJsonArray?.map { it.asString }.orEmpty()
			for (each in also + name) require(each.length <= MAX_NAME && plain(each).isNotEmpty() && '§' !in each) { "bad name '$each'" }
			val places = line["at"].asJsonArray.map { place(name, it) }
			require(places.isNotEmpty()) { "$name: no place" }
			Npc(name, island, places, also).also { require(names.add(plain(it.fullName))) { "${it.fullName} is there twice" } }
		}
	}

	private fun place(name: String, value: JsonElement): BlockPos {
		val at = value.asJsonArray.map { it.asInt }
		require(at.size == 3 && abs(at[0]) <= MAX_XZ && abs(at[2]) <= MAX_XZ && at[1] in Y_RANGE) { "$name: bad place $at" }
		return BlockPos(at[0], at[1], at[2])
	}

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/path")
	private const val RESOURCE = "/assets/xclipsen/data/npcs.json"
	private const val FORMAT = 1
	private const val MAX_NAME = 48
	private const val MAX_XZ = 5_000
	private const val MOST_SUGGESTIONS = 100
	private val Y_RANGE = -64..320

	/** "Shen's", "Dr." */
	private val DROPPED = Regex("['.]")
	private val NO_LETTER = Regex("[^a-z0-9]+")
}
