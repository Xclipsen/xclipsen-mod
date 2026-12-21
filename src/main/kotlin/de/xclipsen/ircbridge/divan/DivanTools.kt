package de.xclipsen.ircbridge.divan

/** The four Scavenged tools of the Mines of Divan and the Keeper that takes each (pure). */
internal enum class ScavengedTool(val itemId: String, val keeper: String) {
	LAPIS_SWORD("DWARVEN_LAPIS_SWORD", "Lapis"),
	EMERALD_HAMMER("DWARVEN_EMERALD_HAMMER", "Emerald"),
	GOLD_HAMMER("DWARVEN_GOLD_HAMMER", "Gold"),
	DIAMOND_AXE("DWARVEN_DIAMOND_AXE", "Diamond"),
	;

	val keeperName: String get() = "Keeper of $keeper"

	companion object {
		fun ofItemId(id: String): ScavengedTool? = entries.firstOrNull { it.itemId == id }

		private val KEEPER = Regex("Keeper of (\\w+)")

		/** The tool the Keeper named by an armor stand's [name] ("Keeper of Lapis") takes, or null. */
		fun ofKeeperName(name: String): ScavengedTool? {
			val material = KEEPER.find(name.replace(Regex("§."), ""))?.groupValues?.get(1) ?: return null
			return entries.firstOrNull { it.keeper.equals(material, ignoreCase = true) }
		}
	}
}

/** What the macro does once all four Scavenged tools are in the inventory ("When All Tools Are Found"). */
internal enum class DivanEndMode(val serializedName: String, val displayName: String) {
	/** Right-click each Keeper with its tool, then stop. */
	KEEPER("keeper", "Keepers"),
	/** Put the tools into a backpack (/bp N) and collect on. */
	BACKPACK("backpack", "Backpack"),
	/** Stop with an "All Tools" title. */
	STOP("stop", "Stop"),
	;

	companion object {
		fun from(value: String?): DivanEndMode = entries.firstOrNull { it.serializedName == value } ?: KEEPER
	}
}

/** The Divan macro's inventory and end-mode rules, pure so they are testable. */
internal object DivanTools {
	const val METAL_DETECTOR_ID = "DWARVEN_METAL_DETECTOR"
	const val METAL_DETECTOR_NAME = "Metal Detector"

	/** The Max Runtime slider's upper end (minutes; 0 is off). */
	const val MAX_RUNTIME_MINUTES = 240

	/** Backpack slots of /bp. */
	const val MIN_BACKPACK = 1
	const val MAX_BACKPACK = 18

	/** The Metal Detector by its SkyBlock [id], or by its plain [name] should the id differ. */
	fun isMetalDetector(id: String, name: String): Boolean =
		id == METAL_DETECTOR_ID || name.replace(Regex("§."), "").contains(METAL_DETECTOR_NAME, ignoreCase = true)

	/** How many of each [ScavengedTool] (in enum order) the inventory's SkyBlock [ids] hold. */
	fun counts(ids: List<String>): IntArray {
		val counts = IntArray(ScavengedTool.entries.size)
		for (id in ids) ScavengedTool.ofItemId(id)?.let { counts[it.ordinal]++ }
		return counts
	}

	/** SkyHanni's "All Tools": each of the four at least once. */
	fun hasAll(counts: IntArray): Boolean = counts.size == ScavengedTool.entries.size && counts.all { it > 0 }

	/** Every Scavenged tool in [counts], duplicates included (what the backpack mode stores). */
	fun total(counts: IntArray): Int = counts.sum()

	/** The tools in [counts] whose Keeper still needs a visit (each at least once). */
	fun toolsToHandIn(counts: IntArray): List<ScavengedTool> = ScavengedTool.entries.filter { counts.getOrElse(it.ordinal) { 0 } > 0 }

	/** The backpack range from the two sliders, the lower first, within [MIN_BACKPACK]..[MAX_BACKPACK]. */
	fun backpackRange(from: Int, to: Int): IntRange {
		val a = from.coerceIn(MIN_BACKPACK, MAX_BACKPACK)
		val b = to.coerceIn(MIN_BACKPACK, MAX_BACKPACK)
		return minOf(a, b)..maxOf(a, b)
	}

	/** The backpack after [current] in [range], or null when [current] was the last. */
	fun nextBackpack(current: Int, range: IntRange): Int? = (current + 1).takeIf { it in range }

	/** What the macro does next. */
	sealed interface Step {
		/** Go on collecting treasure. */
		data object Collect : Step

		/** Hand [tools] in at their Keepers. */
		data class HandIn(val tools: List<ScavengedTool>) : Step

		/** Open backpack [number] and move the tools into it. */
		data class Stash(val number: Int) : Step

		/** Stop for [reason]; [alarm]: with the failsafe alarm. */
		data class Stop(val reason: String, val alarm: Boolean) : Step
	}

	/** How a backpack visit ended. */
	enum class StashResult {
		/** Every tool moved into the backpack. */
		STORED,
		/** A tool stayed in the inventory: the backpack is full. */
		FULL,
		/** The backpack did not open (no backpack in that slot). */
		UNAVAILABLE,
	}

	/** After a find (or at the start) with the inventory's tool [counts]: collect on, or the [mode]'s step. */
	fun afterFind(mode: DivanEndMode, counts: IntArray, range: IntRange): Step {
		if (!hasAll(counts)) return Step.Collect
		return when (mode) {
			DivanEndMode.KEEPER -> Step.HandIn(toolsToHandIn(counts))
			DivanEndMode.BACKPACK -> Step.Stash(range.first)
			DivanEndMode.STOP -> Step.Stop(ALL_TOOLS, alarm = false)
		}
	}

	/** After the Keeper visits: the run is done. [missed] tools could not be handed in. */
	fun afterHandIn(missed: List<ScavengedTool>): Step =
		if (missed.isEmpty()) {
			Step.Stop("all four tools handed in at the Keepers", alarm = false)
		} else {
			Step.Stop("could not hand in the ${missed.joinToString(", ") { it.keeper }} tool${if (missed.size == 1) "" else "s"}", alarm = true)
		}

	/** After backpack [number] in [range] ended with [result]: collect on, the next backpack, or stop with the alarm. */
	fun afterStash(result: StashResult, number: Int, range: IntRange): Step {
		if (result == StashResult.STORED) return Step.Collect
		val next = nextBackpack(number, range) ?: return Step.Stop(
			if (result == StashResult.FULL) "every backpack from ${range.first} to ${range.last} is full" else "no backpack from ${range.first} to ${range.last} could take the tools",
			alarm = true,
		)
		return Step.Stash(next)
	}

	const val ALL_TOOLS = "All Tools"
}
