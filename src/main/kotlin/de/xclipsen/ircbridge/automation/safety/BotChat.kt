package de.xclipsen.ircbridge.automation.safety

import java.util.Locale

/**
 * The chat guards of [BotFailsafe], pure so they are testable: tells another player's chat line from a server line and
 * finds what should stop a bot in it. Hypixel sends player chat as plain system lines, so a player line is known by its
 * shape: an optional channel (`Guild >`, `Officer >`, `Party >`, `Co-op >`, or `From`/`To` for private messages), the
 * SkyBlock level (`[302]`), icons, a known rank (`[MVP+]`), the name, an optional tag (`[Officer]`) and `: `. At least a
 * channel, a level or a rank has to be there, so server lines such as "Tip: …" never count as player chat. NPC and boss
 * lines (`[NPC] Kat: …`, `[BOSS] …`) are server lines: their tag is no player rank.
 */
internal object BotChat {
	enum class Channel(val label: String) {
		ALL("all chat"),
		GUILD("guild chat"),
		OFFICER("officer chat"),
		PARTY("party chat"),
		COOP("co-op chat"),

		/** A private message to the player. */
		FROM("a private message"),

		/** The player's own private message to someone else. */
		TO("their own private message"),
	}

	/** Another player's chat line: [rank] without brackets ("" when none), [message] after the colon. */
	class PlayerLine(val channel: Channel, val rank: String, val name: String, val message: String)

	/** Player ranks Hypixel shows in chat. A bracket tag outside these (NPC, BOSS, …) is no player. */
	private val PLAYER_RANKS = setOf("VIP", "VIP+", "MVP", "MVP+", "MVP++", "YOUTUBE", "PIG+++", "INNIT", "MOJANG", "EVENTS", "MCP")

	/** Hypixel staff ranks: a line from one of them always stops a bot with the staff guard on. */
	private val STAFF_RANKS = setOf("ADMIN", "OWNER", "GM", "MOD", "HELPER", "JR HELPER", "STAFF", "ጞ")

	/**
	 * Server lines of moderation: Hypixel staff or Watchdog speaking about the player, a mute. Case-insensitive parts of
	 * the line; kept narrow, as server lines are many (item names like "Staff of …" must not match).
	 */
	private val MODERATION_PHRASES = listOf(
		"macro check", "staff member", "hypixel staff", "hypixel moderator", "a moderator", "an administrator",
		"you have been muted", "you are currently muted", "watchdog",
	)

	/** Watchdog's broadcast statistics reach every lobby every few minutes and are about nobody in particular. */
	private val MODERATION_BROADCASTS = listOf("[watchdog announcement]", "watchdog has banned", "staff have banned", "blacklisted modifications")

	private val FORMATTING = Regex("§.")
	private val PLAYER_LINE = Regex(
		"^(?:(Guild|Officer|Party|Co-op) > |(From|To) )?" +
			"(?:\\[(\\d{1,4})] )?" +
			"(?:[^\\w\\s\\[\\]:]{1,3} )*" +
			"(?:\\[([^\\]]{1,12})] )?" +
			"([A-Za-z0-9_]{1,16})" +
			"(?: [^\\w\\s\\[\\]:]{1,3})*" +
			"(?: \\[[^\\]]{1,20}])?" +
			"(?: [^\\w\\s\\[\\]:]{1,3})*" +
			": (.*)$",
	)
	private val STAFF_TAG = Regex("\\[(ADMIN|OWNER|GM|MOD|HELPER|JR HELPER|STAFF|ጞ)]")

	/** [line] without formatting codes and surrounding blanks. */
	fun plain(line: String): String = FORMATTING.replace(line, "").trim()

	/** Another player's (or the player's own) chat line in [line], or null for a server line. */
	fun parsePlayerLine(line: String): PlayerLine? {
		val match = PLAYER_LINE.matchEntire(plain(line)) ?: return null
		val groups = match.groupValues
		val rank = groups[4]
		if (rank.isNotEmpty() && rank !in PLAYER_RANKS && rank !in STAFF_RANKS) return null
		val channel = when (groups[1].ifEmpty { groups[2] }) {
			"Guild" -> Channel.GUILD
			"Officer" -> Channel.OFFICER
			"Party" -> Channel.PARTY
			"Co-op" -> Channel.COOP
			"From" -> Channel.FROM
			"To" -> Channel.TO
			else -> Channel.ALL
		}
		if (channel == Channel.ALL && groups[3].isEmpty() && rank.isEmpty()) return null
		return PlayerLine(channel, rank, groups[5], groups[6])
	}

	fun isStaffRank(rank: String): Boolean = rank in STAFF_RANKS

	/**
	 * Staff guard: a chat line of a Hypixel staff member (by rank), or a server line of moderation ([MODERATION_PHRASES],
	 * a staff rank tag) that is no Watchdog broadcast. The player's own lines never count. Returns the stop reason.
	 */
	fun staffReason(line: String, ownName: String): String? {
		val text = plain(line)
		val player = parsePlayerLine(text)
		if (player != null) {
			if (player.channel == Channel.TO || isOwn(player, ownName) || !isStaffRank(player.rank)) return null
			return "a staff member wrote in ${player.channel.label} ([${player.rank}] ${player.name})"
		}
		val lower = text.lowercase(Locale.ROOT)
		if (MODERATION_BROADCASTS.any { it in lower }) return null
		if (MODERATION_PHRASES.none { it in lower } && !STAFF_TAG.containsMatchIn(text)) return null
		return "a moderation message: ${shorten(text)}"
	}

	/**
	 * Name guard: another player talks to the player, by name in any channel (whole word, any case) or in a private
	 * message. The player's own lines never count. Returns the stop reason.
	 */
	fun mentionReason(line: String, ownName: String): String? {
		if (ownName.isEmpty()) return null
		val player = parsePlayerLine(line) ?: return null
		if (player.channel == Channel.TO || isOwn(player, ownName)) return null
		if (player.channel == Channel.FROM) return "${player.name} sent you a private message"
		if (!containsWord(player.message, ownName)) return null
		return "${player.name} mentioned you in ${player.channel.label}"
	}

	/**
	 * Word guard: another player's chat message holds one of [words] (whole word or phrase, any case). Server lines and
	 * the player's own lines never count. Returns the stop reason.
	 */
	fun wordReason(line: String, ownName: String, words: List<String>): String? {
		if (words.isEmpty()) return null
		val player = parsePlayerLine(line) ?: return null
		if (player.channel == Channel.TO || isOwn(player, ownName)) return null
		for (word in words) {
			if (word.isNotEmpty() && containsWord(player.message, word)) return "${player.name} wrote '$word' in ${player.channel.label}"
		}
		return null
	}

	/** [words] as a guard reads them: trimmed, without formatting, blanks and duplicates, at most [MAX_WORDS] of [MAX_WORD_LENGTH]. */
	fun normalizeWords(words: List<String>): List<String> =
		words.asSequence().map { plain(it) }.filter { it.isNotEmpty() && it.length <= MAX_WORD_LENGTH }
			.distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_WORDS).toList()

	const val MAX_WORDS = 32
	const val MAX_WORD_LENGTH = 32

	/** Whether [text] holds [word] with no letter, digit or underscore right before or after it, in any case. */
	fun containsWord(text: String, word: String): Boolean {
		if (word.isEmpty()) return false
		var from = 0
		while (true) {
			val at = text.indexOf(word, from, ignoreCase = true)
			if (at < 0) return false
			val end = at + word.length
			if ((at == 0 || !isNameChar(text[at - 1])) && (end == text.length || !isNameChar(text[end]))) return true
			from = at + 1
		}
	}

	private fun isNameChar(char: Char): Boolean = char.isLetterOrDigit() || char == '_'

	private fun isOwn(player: PlayerLine, ownName: String): Boolean = ownName.isNotEmpty() && player.name.equals(ownName, ignoreCase = true)

	private fun shorten(text: String): String = if (text.length <= 80) text else text.take(77) + "..."
}
