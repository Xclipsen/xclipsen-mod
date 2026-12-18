package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting

/** Name and chat rules of the Sven 5 Solver; plain strings in, so they are unit-tested without a client. */
internal object SvenSolverRules {
	/** The four Alpha Chief wolves the invisible Sven Packmaster V can possess. */
	val CHIEF_NAMES = listOf("Warrior Wolf", "Ranger Wolf", "Howling Wolf", "Explosive Wolf")

	/** A stunned chief shows 0 health ("0/1.2M", "0.0/5", "0❤"): the boss cannot be in it. */
	private val STUNNED_PATTERN = Regex("(?<![\\d.,])0(?:\\.0+)?(?:/\\d|❤)")
	private const val OWNER_MARKER_SUFFIX = "'s SLAYER BOSS"
	private val SPAWNED_BY_PATTERN = Regex("^Spawned by:\\s*(?:\\[[^\\]]+\\]\\s*)?([A-Za-z0-9_]{1,16})$", RegexOption.IGNORE_CASE)
	private val RANK_PREFIX = Regex("^\\[[^\\]]+\\]\\s*")
	private val RESET_MARKERS = listOf("SLAYER BOSS SLAIN!", "SLAYER QUEST FAILED!", "SLAYER QUEST STARTED!", "Your Slayer Quest has been cancelled!")
	private const val SPAWN_PREFIX = "SLAYER BOSS!"
	private const val SOUL_BOSS = "Packmaster Soul"

	enum class ChatSignal {
		/** A boss spawned and the line names the Packmaster Soul: plain "Sven Packmaster" tags count as the boss. */
		SOUL_SPAWNED,
		/** A boss spawned that is not the Packmaster Soul. */
		OTHER_SPAWNED,
		/** The quest started, ended or was cancelled: forget the fight. */
		RESET,
	}

	/** A name tag or chat line without formatting codes, trimmed. */
	fun clean(raw: String?): String = ChatFormatting.stripFormatting(raw.orEmpty()).orEmpty().trim()

	/** The name tag of the boss itself; with [soulSpawned] any Sven Packmaster tag counts. */
	fun isBossTag(name: String, soulSpawned: Boolean): Boolean =
		SOUL_BOSS in name || "Sven Packmaster V" in name || (soulSpawned && "Sven Packmaster" in name)

	/** The name tag of an Alpha Chief, stunned or not. */
	fun isChiefTag(name: String): Boolean = CHIEF_NAMES.any { it in name }

	/** The name tag of an Alpha Chief that is not stunned. */
	fun isActiveChiefTag(name: String): Boolean = isChiefTag(name) && !STUNNED_PATTERN.containsMatchIn(name)

	/** The chief kind ("Warrior", ...) of a chief name tag, for diagnostics. */
	fun chiefKind(name: String): String = CHIEF_NAMES.firstOrNull { it in name }?.removeSuffix(" Wolf") ?: "?"

	/**
	 * The player named by a slayer owner marker: "<name>'s SLAYER BOSS" (as the reference mod reads it) or the
	 * "Spawned by: <name>" line, each with an optional rank; null for any other line.
	 */
	fun markerOwner(name: String): String? {
		if (name.endsWith(OWNER_MARKER_SUFFIX, ignoreCase = true)) {
			return name.dropLast(OWNER_MARKER_SUFFIX.length).replace(RANK_PREFIX, "").trim().takeIf { it.isNotEmpty() }
		}
		return SPAWNED_BY_PATTERN.find(name)?.groupValues?.get(1)
	}

	/** True when [markerName], the marker nearest to a tag, names [owner]. */
	fun isOwnedBy(markerName: String?, owner: String): Boolean =
		owner.isNotBlank() && markerName?.let(::markerOwner)?.equals(owner, ignoreCase = true) == true

	fun chatSignal(line: String): ChatSignal? {
		val text = line.trimStart()
		return when {
			text.startsWith(SPAWN_PREFIX) -> if (SOUL_BOSS in text) ChatSignal.SOUL_SPAWNED else ChatSignal.OTHER_SPAWNED
			// Server lines start with the marker; a player typing it shows up behind their name and is ignored.
			RESET_MARKERS.any { text.startsWith(it) } -> ChatSignal.RESET
			else -> null
		}
	}
}

/** An un-stunned Alpha Chief of the player's own boss, by entity id, at its position this tick. */
internal data class SvenChief(val id: Int, val x: Double, val y: Double, val z: Double)

/** The centre of a SOUL particle packet (count 2) the invisible boss sent. */
internal data class SvenSoul(val x: Double, val y: Double, val z: Double)

/**
 * Which Alpha Chief the invisible Sven Packmaster V possesses. Every tick each chief's score decays; the chief
 * standing at the boss tag and the chief nearest to each of the boss's soul particles gain score. The best chief
 * becomes the target above [THRESHOLD], and replaces an earlier target only with a lead of [SWITCH_MARGIN].
 */
internal class SvenPossessionScores {
	private val scores = LinkedHashMap<Int, Double>()

	/** The possessed chief's entity id, or null while no chief is sure enough. */
	var target: Int? = null
		private set

	fun score(id: Int): Double = scores.getOrDefault(id, 0.0)

	fun scores(): Map<Int, Double> = scores

	fun clear() {
		scores.clear()
		target = null
	}

	/** One tick of the invisible boss at its tag position ([anchorX], [anchorZ]); returns the new [target]. */
	fun update(chiefs: List<SvenChief>, anchorX: Double, anchorZ: Double, souls: List<SvenSoul>): Int? {
		scores.keys.retainAll { id -> chiefs.any { it.id == id } }
		scores.replaceAll { _, score -> score * DECAY }

		val near = chiefs.minByOrNull { horizontalDistanceSquared(it, anchorX, anchorZ) }
		if (near != null && horizontalDistanceSquared(near, anchorX, anchorZ) <= ANCHOR_RADIUS_SQUARED) credit(near.id, ANCHOR_CREDIT)
		for (soul in souls) {
			val hit = chiefs.minByOrNull { soulDistanceSquared(it, soul) } ?: break
			if (soulDistanceSquared(hit, soul) <= SOUL_RADIUS_SQUARED) credit(hit.id, SOUL_CREDIT)
		}

		val previous = target?.takeIf { id -> chiefs.any { it.id == id } }
		val best = scores.maxByOrNull { it.value }
		target = best?.takeIf { (id, score) ->
			score > THRESHOLD && (previous == null || id == previous || score >= score(previous) + SWITCH_MARGIN)
		}?.key ?: previous
		return target
	}

	private fun credit(id: Int, amount: Double) {
		scores[id] = score(id) + amount
	}

	private fun horizontalDistanceSquared(chief: SvenChief, x: Double, z: Double): Double {
		val dx = chief.x - x
		val dz = chief.z - z
		return dx * dx + dz * dz
	}

	/** Distance to the chief's body, half a block above its feet, where the soul particles appear. */
	private fun soulDistanceSquared(chief: SvenChief, soul: SvenSoul): Double {
		val dx = chief.x - soul.x
		val dy = chief.y + SOUL_HEIGHT_OFFSET - soul.y
		val dz = chief.z - soul.z
		return dx * dx + dy * dy + dz * dz
	}

	companion object {
		const val DECAY = 0.9
		const val ANCHOR_CREDIT = 1.5
		const val SOUL_CREDIT = 4.0
		const val THRESHOLD = 3.0
		const val SWITCH_MARGIN = 2.0
		/** 1.5 blocks around the boss tag, horizontally. */
		const val ANCHOR_RADIUS_SQUARED = 2.25
		/** 2 blocks around the chief's body. */
		const val SOUL_RADIUS_SQUARED = 4.0
		private const val SOUL_HEIGHT_OFFSET = 0.5
	}
}
