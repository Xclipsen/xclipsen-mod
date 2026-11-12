package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/**
 * Reads Hypixel's Pest Traps tab widget. It only exists on the own Garden and only tells which traps are full or out
 * of bait, so [DailiesFeature] uses it to correct the Pest Traps timer that keeps running everywhere else.
 */
object DailiesPestTraps {
	data class Reading(val placed: Int, val full: Set<Int>, val noBait: Set<Int>) {
		/** Every placed trap is full or cannot catch anything without bait, so a trip to the traps is due. */
		val needsVisit: Boolean get() = placed > 0 && (full + noBait).size >= placed
	}

	/** The widget still shows the previous island's or pre-release state for a few seconds. */
	private const val ARRIVAL_SETTLE_MS = 10_000L
	private const val RELEASE_SETTLE_MS = 15_000L
	private const val MAX_LINE_LENGTH = 64

	private val placedPattern = Regex("""^Pest Traps: (\d{1,2})/(\d{1,2})$""")
	private val fullPattern = Regex("""^Full Traps: (.{1,40})$""")
	private val noBaitPattern = Regex("""^No Bait: (.{1,40})$""")
	private val trapNumberPattern = Regex("""#(\d{1,2})""")

	private var gardenSince = 0L
	private var lastReleaseAt = 0L
	private var previous: Reading? = null
	private var lastReading: Reading? = null
	private var lastReadingAt = 0L

	/** The widget's state once it has settled and two scans in a row agree, or null when it cannot be trusted yet. */
	fun update(client: Minecraft, now: Long): Reading? {
		if (!LocationTracker.isOnOwnGarden) {
			gardenSince = 0L
			previous = null
			return null
		}
		if (gardenSince == 0L) gardenSince = now
		val reading = read(client)
		val stable = reading != null && reading == previous
		previous = reading
		if (reading == null || !stable || now - gardenSince < ARRIVAL_SETTLE_MS || now - lastReleaseAt < RELEASE_SETTLE_MS) return null
		lastReading = reading
		lastReadingAt = now
		return reading
	}

	fun onRelease(now: Long) {
		lastReleaseAt = now
	}

	fun onWorldChange() {
		gardenSince = 0L
		previous = null
	}

	fun loreLines(now: Long): List<Component> {
		val reading = lastReading ?: return emptyList()
		val age = if (now - lastReadingAt < 60_000L) " (seen just now)" else " (seen ${DurationText.formatMinutes(now - lastReadingAt)} ago)"
		return listOf(
			DailiesLore.pair("Full traps: ", "${trapList(reading.full)} of ${reading.placed}", if (reading.full.isEmpty()) ChatFormatting.WHITE else ChatFormatting.GREEN, age),
			DailiesLore.pair("No bait: ", trapList(reading.noBait), if (reading.noBait.isEmpty()) ChatFormatting.WHITE else ChatFormatting.RED),
		)
	}

	fun statusLine(now: Long): String {
		val reading = lastReading ?: return "trapWidget=none"
		return "trapWidget=${reading.placed} placed/${reading.full.size} full/${reading.noBait.size} no bait, trapWidgetAge=${(now - lastReadingAt) / 1000L}s"
	}

	private fun trapList(traps: Set<Int>): String = if (traps.isEmpty()) "none" else traps.sorted().joinToString(", ") { "#$it" }

	private fun read(client: Minecraft): Reading? {
		val entries = client.connection?.listedOnlinePlayers ?: return null
		var placed = -1
		var full: Set<Int>? = null
		var noBait: Set<Int> = emptySet()
		for (entry in entries) {
			val line = entry.tabListDisplayName?.string?.let(::plainText) ?: continue
			if (line.length > MAX_LINE_LENGTH) continue
			placedPattern.matchEntire(line)?.let { placed = it.groupValues[1].toIntOrNull() ?: -1 }
			fullPattern.matchEntire(line)?.let { full = trapNumbers(it.groupValues[1]) }
			noBaitPattern.matchEntire(line)?.let { noBait = trapNumbers(it.groupValues[1]) }
		}
		return Reading(placed.takeIf { it >= 0 } ?: return null, full ?: return null, noBait)
	}

	private fun trapNumbers(value: String): Set<Int> =
		trapNumberPattern.findAll(value).mapNotNullTo(sortedSetOf()) { it.groupValues[1].toIntOrNull() }

	private fun plainText(raw: String): String = ChatFormatting.stripFormatting(raw).orEmpty().filterNot(Char::isISOControl).trim()
}
