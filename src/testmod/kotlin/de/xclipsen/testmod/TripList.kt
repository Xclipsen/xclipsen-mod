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
)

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
		val trips = lines.mapIndexedNotNull { index, line ->
			if (line.isBlank() || line.startsWith('#')) return@mapIndexedNotNull null
			val cells = line.split('|').map(String::trim)
			try {
				if (cells[0] == HEADER) {
					require(header == null) { "a second island line" }
					require(cells.size == HEADER_COLUMNS) { "${cells.size} columns instead of $HEADER_COLUMNS" }
					require(cells[1] == name) { "'${cells[1]}' in the list of $name" }
					require(cells[4] in DIMENSIONS) { "'${cells[4]}' is no dimension" }
					header = cells
					null
				} else {
					trip(name, cells)
				}
			} catch (exception: IllegalArgumentException) {
				throw IllegalArgumentException("trip list $name line ${index + 1}: ${exception.message}", exception)
			}
		}
		trips.groupBy { it.id }.forEach { (id, same) -> require(same.size == 1) { "trip $name $id is there ${same.size} times" } }
		val island = requireNotNull(header) { "trip list $name has no island line" }
		return TravelIsland(name, island[2], pos(island[3]), island[4], trips)
	}

	/** [wanted] lists numbers (`4` = 4a and 4b) or single trips (`4a`), empty = all. */
	fun select(trips: List<TravelTrip>, wanted: List<String>): List<TravelTrip> = trips.filter { wanted.isEmpty() || it.id in wanted || it.number in wanted }

	private fun trip(island: String, cells: List<String>): TravelTrip {
		require(cells.size == COLUMNS) { "${cells.size} columns instead of $COLUMNS" }
		require(cells[0] == island) { "a trip of '${cells[0]}'" }
		require(ID.matches(cells[1])) { "'${cells[1]}' is no trip number" }
		var foot = false
		var body: BlockPos? = null
		val settings = ArrayList<Pair<String, String>>()
		for (word in words(cells[6])) {
			val (key, value) = word.split('=', limit = 2).let { it[0] to it.getOrNull(1) }
			when {
				word == "foot" -> foot = true
				value == null -> throw IllegalArgumentException("'$word' is no setting")
				key == "body" -> body = pos(value)
				else -> settings += key to value
			}
		}
		return TravelTrip(cells[1], cells[2], pos(cells[3]), pos(cells[4]), foot, body, settings, cells[7])
	}

	private fun words(cell: String): List<String> = if (cell == NONE) emptyList() else cell.split(' ').filter(String::isNotEmpty)

	private fun pos(text: String): BlockPos {
		val numbers = text.split(',').map { it.trim().toIntOrNull() ?: throw IllegalArgumentException("'$text' is no position") }
		require(numbers.size == 3) { "'$text' is no position" }
		return BlockPos(numbers[0], numbers[1], numbers[2])
	}
}
