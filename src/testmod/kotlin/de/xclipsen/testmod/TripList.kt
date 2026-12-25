package de.xclipsen.testmod

import net.minecraft.core.BlockPos

/** One line of `xclipsen_testmod_trips.txt` (the columns are explained there). */
class TravelTrip(
	val island: String,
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

/** Reads the list of fixed trips; a line it cannot read is an error, not a missing trip. */
object TripList {
	private const val RESOURCE = "/xclipsen_testmod_trips.txt"
	private const val COLUMNS = 8
	private const val NONE = "-"
	private val ID = Regex("[0-9]{1,3}[a-z]?")

	fun load(): List<TravelTrip> =
		parse(checkNotNull(TripList::class.java.getResourceAsStream(RESOURCE)) { "$RESOURCE is missing" }.bufferedReader().use { it.readLines() })

	fun parse(lines: List<String>): List<TravelTrip> {
		val trips = lines.mapIndexedNotNull { index, line ->
			if (line.isBlank() || line.startsWith('#')) return@mapIndexedNotNull null
			try {
				trip(line.split('|').map(String::trim))
			} catch (exception: IllegalArgumentException) {
				throw IllegalArgumentException("trip list line ${index + 1}: ${exception.message}", exception)
			}
		}
		trips.groupBy { it.island to it.id }.forEach { (key, same) -> require(same.size == 1) { "trip ${key.first} ${key.second} is there ${same.size} times" } }
		return trips
	}

	/** The trips of [island]; [wanted] lists numbers (`4` = 4a and 4b) or single trips (`4a`), empty = all. */
	fun select(trips: List<TravelTrip>, island: String, wanted: List<String>): List<TravelTrip> =
		trips.filter { it.island == island && (wanted.isEmpty() || it.id in wanted || it.number in wanted) }

	private fun trip(cells: List<String>): TravelTrip {
		require(cells.size == COLUMNS) { "${cells.size} columns instead of $COLUMNS" }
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
		return TravelTrip(cells[0], cells[1], cells[2], pos(cells[3]), pos(cells[4]), foot, body, settings, cells[7])
	}

	private fun words(cell: String): List<String> = if (cell == NONE) emptyList() else cell.split(' ').filter(String::isNotEmpty)

	private fun pos(text: String): BlockPos {
		val numbers = text.split(',').map { it.trim().toIntOrNull() ?: throw IllegalArgumentException("'$text' is no position") }
		require(numbers.size == 3) { "'$text' is no position" }
		return BlockPos(numbers[0], numbers[1], numbers[2])
	}
}
