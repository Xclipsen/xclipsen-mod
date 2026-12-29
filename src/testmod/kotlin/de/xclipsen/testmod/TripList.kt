package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import java.nio.file.Files
import java.nio.file.Path

/** An island of the travel simulation: all of it is its file `xclipsen_testmod_trips/<name>.txt` (README.md there) and its terrain. */
class TravelIsland(
	val name: String,
	/** The name of the main mod's IslandType. */
	val type: String,
	/** About where a joining player lands. */
	val spawn: BlockPos,
	/** `overworld`, `the_nether` or `the_end`. */
	val dimension: String,
	val trips: List<TravelTrip>,
	val pads: List<TravelPad>,
)

/** Blocks that would move the player somewhere else on Hypixel, which the simulation does not do: a trip that touches them has failed. */
class TravelPad(
	/** `exit` leaves the island; `pad`, `portal`, `teleport` and `lift` lead to another place on it. */
	val kind: String,
	/** The lowest and the highest block. */
	private val from: BlockPos,
	private val to: BlockPos,
	/** What is there, for the log; of an [EXIT] the mod's name of the island, maybe with more behind it. */
	val leadsTo: String,
) {
	val middle: BlockPos get() = BlockPos((from.x + to.x) / 2, from.y, (from.z + to.z) / 2)

	fun leadsToIsland(type: String): Boolean = kind == EXIT && leadsTo.substringBefore(' ') == type

	/** Whether a body with its feet at [x], [y], [z] stands on these blocks or in them. */
	fun touches(x: Double, y: Double, z: Double): Boolean =
		x + BODY > from.x && x - BODY < to.x + 1 && z + BODY > from.z && z - BODY < to.z + 1 && y + HEIGHT > from.y && y - ABOVE < to.y + 1

	companion object {
		const val EXIT = "exit"
		val KINDS = setOf(EXIT, "pad", "portal", "teleport", "lift")
		private const val BODY = 0.3
		private const val HEIGHT = 1.8
		/** Feet this far above the blocks still stand on them. */
		private const val ABOVE = 0.1
	}
}

/** One trip of a [TravelIsland]. */
class TravelTrip(
	/** The trip's number, with a letter where the island has several of it: `4a`. */
	val id: String,
	val name: String,
	val start: BlockPos,
	val goal: BlockPos,
	/** No warps on this trip. */
	val foot: Boolean,
	/** Someone stands here, in the way. */
	val body: BlockPos?,
	/** The goal is a stand for fishing ([TripStand]): this very cell, where it stays and casts towards this yaw. */
	val stand: Float?,
	/** [SimSettings] for this trip only. */
	val settings: List<Pair<String, String>>,
	/** Extra pass rules, only for scripts/sim-travel-report.py. */
	val rules: String,
) {
	val number: String get() = id.trimEnd { it.isLetter() }
}

/** Reads the islands' lists of fixed trips; a line it cannot read is an error, not a missing trip. */
object TripList {
	private const val FOLDER = "/xclipsen_testmod_trips"
	/** A folder with more lists, before those of the testmod. */
	private const val FOLDER_VARIABLE = "XCLIPSEN_TRIP_DIR"
	private const val HEADER = "island"
	private const val HEADER_COLUMNS = 5
	private const val PAD = "pad"
	private const val PAD_COLUMNS = 5
	private const val COLUMNS = 8
	private const val NONE = "-"
	private val ID = Regex("[0-9]{1,3}[a-z]?")

	private val NAME = Regex("[a-z0-9_]{1,32}")
	private val DIMENSIONS = setOf("overworld", "the_nether", "the_end")

	/** The island [name], or null when it has no list. */
	fun load(name: String): TravelIsland? {
		if (!NAME.matches(name)) return null
		val file = System.getenv(FOLDER_VARIABLE)?.takeIf(String::isNotBlank)?.let { Path.of(it, "$name.txt") }
		val lines = when {
			file != null && Files.isRegularFile(file) -> Files.readAllLines(file)
			else -> TripList::class.java.getResourceAsStream("$FOLDER/$name.txt")?.bufferedReader()?.use { it.readLines() } ?: return null
		}
		return parse(name, lines)
	}

	fun parse(name: String, lines: List<String>): TravelIsland {
		var header: List<String>? = null
		val pads = ArrayList<TravelPad>()
		val trips = lines.mapIndexedNotNull { index, line ->
			if (line.isBlank() || line.startsWith('#')) return@mapIndexedNotNull null
			val cells = line.split('|').map(String::trim)
			try {
				when (cells[0]) {
					HEADER -> {
						require(header == null) { "a second island line" }
						require(cells.size == HEADER_COLUMNS || cells.size == HEADER_COLUMNS + 1) { "${cells.size} columns instead of $HEADER_COLUMNS or one more" }
						require(cells[1] == name) { "'${cells[1]}' in the list of $name" }
						require(cells[4] in DIMENSIONS) { "'${cells[4]}' is no dimension" }
						header = cells
						null
					}
					PAD -> {
						pads += pad(cells)
						null
					}
					else -> trip(name, cells, requireNotNull(header) { "a trip before the island line" }.getOrElse(HEADER_COLUMNS) { NONE })
				}
			} catch (exception: IllegalArgumentException) {
				throw IllegalArgumentException("trip list $name line ${index + 1}: ${exception.message}", exception)
			}
		}
		trips.groupBy { it.id }.forEach { (id, same) -> require(same.size == 1) { "trip $name $id is there ${same.size} times" } }
		val island = requireNotNull(header) { "trip list $name has no island line" }
		return TravelIsland(name, island[2], pos(island[3]), island[4], trips, pads)
	}

	/** [wanted] lists numbers (`4` = 4a and 4b) or single trips (`4a`), empty = all. */
	fun select(trips: List<TravelTrip>, wanted: List<String>): List<TravelTrip> = trips.filter { wanted.isEmpty() || it.id in wanted || it.number in wanted }

	private fun pad(cells: List<String>): TravelPad {
		require(cells.size == PAD_COLUMNS) { "${cells.size} columns instead of $PAD_COLUMNS" }
		require(cells[1] in TravelPad.KINDS) { "'${cells[1]}' is none of ${TravelPad.KINDS}" }
		val from = pos(cells[2])
		val to = pos(cells[3])
		require(from.x <= to.x && from.y <= to.y && from.z <= to.z) { "'${cells[2]}' is not the lowest corner" }
		return TravelPad(cells[1], from, to, cells[4])
	}

	/** [common] holds what the island line says for all its trips. */
	private fun trip(island: String, cells: List<String>, common: String): TravelTrip {
		require(cells.size == COLUMNS) { "${cells.size} columns instead of $COLUMNS" }
		require(cells[0] == island) { "a trip of '${cells[0]}'" }
		require(ID.matches(cells[1])) { "'${cells[1]}' is no trip number" }
		var foot = false
		var body: BlockPos? = null
		var stand: Float? = null
		val settings = ArrayList<Pair<String, String>>()
		for (word in words(common) + words(cells[6])) {
			val (key, value) = word.split('=', limit = 2).let { it[0] to it.getOrNull(1) }
			when {
				word == "foot" -> foot = true
				value == null -> throw IllegalArgumentException("'$word' is no setting")
				key == "body" -> body = pos(value)
				key == "stand" -> stand = requireNotNull(value.toFloatOrNull()) { "'$value' is no yaw" }
				else -> settings += key to value
			}
		}
		return TravelTrip(cells[1], cells[2], pos(cells[3]), pos(cells[4]), foot, body, stand, settings, cells[7])
	}

	private fun words(cell: String): List<String> = if (cell == NONE) emptyList() else cell.split(' ').filter(String::isNotEmpty)

	private fun pos(text: String): BlockPos {
		val numbers = text.split(',').map { it.trim().toIntOrNull() ?: throw IllegalArgumentException("'$text' is no position") }
		require(numbers.size == 3) { "'$text' is no position" }
		return BlockPos(numbers[0], numbers[1], numbers[2])
	}
}
