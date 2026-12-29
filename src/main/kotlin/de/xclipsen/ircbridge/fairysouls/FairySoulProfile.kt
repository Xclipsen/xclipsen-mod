package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.SkyBlockProfile
import de.xclipsen.ircbridge.automation.safety.BotChat

/** Why a soul counts as found, weakest first. */
enum class SoulEvidence {
	/** Another mod's list, matched by position. */
	IMPORT,

	/** The game counted every soul of its island as found. */
	ISLAND_FULL,

	/** "You have already found that Fairy Soul!" after a click. */
	ALREADY_FOUND,

	/** "SOUL! You found a Fairy Soul!" after a click. */
	CLICK,
	;

	companion object {
		/** What a whole chat line says about the soul clicked last; null for any other line. */
		fun ofChat(line: String): SoulEvidence? = if ("Fairy Soul" !in line) null else when (BotChat.plain(line)) {
			"SOUL! You found a Fairy Soul!" -> CLICK
			"You have already found that Fairy Soul!" -> ALREADY_FOUND
			else -> null
		}
	}
}

/** One found soul (Gson, `BridgeConfig.fairySoulProgress`). */
class FoundSoul() {
	@JvmField var by: SoulEvidence = SoulEvidence.IMPORT

	/** When it was found, or first known to be (epoch ms). */
	@JvmField var foundSince: Long = 0L

	constructor(by: SoulEvidence, foundSince: Long) : this() {
		this.by = by
		this.foundSince = foundSince
	}

	fun copy(): FoundSoul = FoundSoul(by, foundSince)
}

/** What the game last said about one island: "Fairy Souls: [found]/[total]", shown at [at] (Gson). */
class SoulCount() {
	@JvmField var found: Int = 0
	@JvmField var total: Int = 0
	@JvmField var at: Long = 0L

	constructor(found: Int, total: Int, at: Long) : this() {
		this.found = found
		this.total = total
		this.at = at
	}

	fun copy(): SoulCount = SoulCount(found, total, at)
}

/** What is known of one SkyBlock profile's Fairy Souls (Gson); [SoulLedger] reads and writes it. */
class FairySoulProfile() {
	/** By soul id. An entry is never removed. */
	@JvmField var found: MutableMap<String, FoundSoul> = LinkedHashMap()

	/** By [IslandType] name. */
	@JvmField var counts: MutableMap<String, SoulCount> = LinkedHashMap()

	/**
	 * By [IslandType] name, when an answer came about a soul that could not be told: the island's count has to be read again.
	 * Goes with the first count that has it.
	 */
	@JvmField var strays: MutableMap<String, Long> = LinkedHashMap()

	/** The other mods' lists that were taken over already ([SoulImport.Source]). */
	@JvmField var imported: MutableSet<String> = LinkedHashSet()

	fun copy(): FairySoulProfile = FairySoulProfile().also {
		it.found = found.mapValuesTo(LinkedHashMap()) { (_, soul) -> soul.copy() }
		it.counts = counts.mapValuesTo(LinkedHashMap()) { (_, count) -> count.copy() }
		it.strays = LinkedHashMap(strays)
		it.imported = LinkedHashSet(imported)
	}

	companion object {
		private const val MAX_PROFILES = 64
		private const val MAX_SOULS = 1_000
		private const val MAX_TOTAL = 1_000

		fun copyAll(profiles: Map<String, FairySoulProfile>): MutableMap<String, FairySoulProfile> =
			profiles.mapValuesTo(LinkedHashMap()) { (_, profile) -> profile.copy() }

		/**
		 * The progress from the disk: well-formed profile ids, souls and counts. Souls this version does not list stay, another
		 * one may.
		 */
		fun normalizeAll(value: Map<String, FairySoulProfile>?): MutableMap<String, FairySoulProfile> {
			val result = LinkedHashMap<String, FairySoulProfile>()
			// Gson writes explicit JSON nulls into non-null fields, so read them as nullable, untyped values.
			for ((id, profile) in (value as Map<*, *>?).orEmpty()) {
				if (id !is String || !SkyBlockProfile.ID.matches(id) || profile !is FairySoulProfile || result.size >= MAX_PROFILES) continue
				result[id] = FairySoulProfile().also {
					for ((soul, entry) in (profile.found as Map<*, *>?).orEmpty()) {
						if (soul !is String || !FairySouls.isId(soul) || entry !is FoundSoul || it.found.size >= MAX_SOULS) continue
						it.found[soul] = FoundSoul((entry.by as SoulEvidence?) ?: SoulEvidence.IMPORT, entry.foundSince.coerceAtLeast(0L))
					}
					for ((island, count) in (profile.counts as Map<*, *>?).orEmpty()) {
						if (island !is String || count !is SoulCount || !isIsland(island)) continue
						if (count.total in 1..MAX_TOTAL && count.found in 0..count.total) it.counts[island] = count
					}
					for ((island, at) in (profile.strays as Map<*, *>?).orEmpty()) {
						if (island is String && at is Long && isIsland(island)) it.strays[island] = at.coerceAtLeast(0L)
					}
					(profile.imported as Set<*>?).orEmpty().filterIsInstance<String>().filterTo(it.imported) { source ->
						SoulImport.Source.entries.any { known -> known.id == source }
					}
				}
			}
			return result
		}

		private fun isIsland(name: String): Boolean = IslandType.entries.any { it.name == name }
	}
}
