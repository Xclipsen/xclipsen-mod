package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
import de.xclipsen.ircbridge.automation.safety.BotChat
import net.minecraft.ChatFormatting
import java.util.EnumMap
import java.util.Locale

/*
 * Rules, chat parsing and warp decisions of the Mineshaft AutoWarp. Plain strings and times in, so they are
 * unit-tested without a client; MineshaftAutoWarpFeature wires them to ticks, chat and commands.
 */

/**
 * The corpse rule, e.g. `lapis 2; vanguard 1`: alternatives split by `;`, `|` or new lines, the requirements of one
 * alternative by commas. A requirement is `lapis 2`, `2 lapis`, `lapis2`, `l:2` or `total 3`.
 */
internal class MineshaftCorpseRule private constructor(private val alternatives: List<Clause>) {
	fun matches(counts: Map<FrozenCorpseType, Int>): Boolean = alternatives.any { it.matches(counts) }

	private class Clause(
		private val requirements: Map<FrozenCorpseType, Int>,
		private val totalRequired: Int?,
	) {
		fun matches(counts: Map<FrozenCorpseType, Int>): Boolean {
			if (totalRequired != null && counts.values.sum() < totalRequired) {
				return false
			}
			return requirements.all { (kind, amount) -> (counts[kind] ?: 0) >= amount }
		}
	}

	data class ParseResult(val rule: MineshaftCorpseRule?, val error: String?)

	companion object {
		/** A blank rule is no rule and no error. */
		fun parse(raw: String): ParseResult {
			val alternatives = raw.trim().split(OR_SPLIT).map(String::trim).filter(String::isNotEmpty)
			if (alternatives.isEmpty()) {
				return ParseResult(null, null)
			}
			val clauses = alternatives.map { alternative ->
				parseClause(alternative) ?: return ParseResult(null, "Invalid rule clause: $alternative")
			}
			return ParseResult(MineshaftCorpseRule(clauses), null)
		}

		fun validate(raw: String): String? = parse(raw).error

		private fun parseClause(raw: String): Clause? {
			val requirements = EnumMap<FrozenCorpseType, Int>(FrozenCorpseType::class.java)
			var totalRequired: Int? = null
			val segments = raw.split(AND_SPLIT).map(String::trim).filter(String::isNotEmpty)
			if (segments.isEmpty()) {
				return null
			}
			for (segment in segments) {
				val (kind, amount) = parseRequirement(segment) ?: return null
				if (kind == null) {
					totalRequired = amount
				} else {
					requirements[kind] = (requirements[kind] ?: 0) + amount
				}
			}
			return Clause(requirements, totalRequired)
		}

		/** A null kind is a `total` requirement. */
		private fun parseRequirement(raw: String): Pair<FrozenCorpseType?, Int>? {
			NAMED.matchEntire(raw)?.let { match ->
				val amount = match.groupValues[2].toIntOrNull() ?: return null
				val key = match.groupValues[1].uppercase(Locale.ROOT)
				if (key in TOTAL_KEYS) {
					return null to amount
				}
				return (FrozenCorpseType.byAlias(key) ?: return null) to amount
			}
			LEADING_AMOUNT.matchEntire(raw)?.let { match ->
				val amount = match.groupValues[1].toIntOrNull() ?: return null
				return (FrozenCorpseType.byAlias(match.groupValues[2]) ?: return null) to amount
			}
			TRAILING_AMOUNT.matchEntire(raw)?.let { match ->
				val amount = match.groupValues[2].toIntOrNull() ?: return null
				return (FrozenCorpseType.byAlias(match.groupValues[1]) ?: return null) to amount
			}
			return null
		}

		private val OR_SPLIT = Regex("(?:\\r?\\n)+|\\|+|;+")
		private val AND_SPLIT = Regex(",+")
		private val TOTAL_KEYS = setOf("TOTAL", "CORPSE", "CORPSES")
		private val NAMED = Regex("(?i)^(lapis|umber|tungsten|vanguard|l|u|t|v|total|corpses?)\\s*[:= ]\\s*(\\d+)$")
		private val LEADING_AMOUNT = Regex("(?i)^(\\d+)\\s*(lapis|umber|tungsten|vanguard|l|u|t|v)$")
		private val TRAILING_AMOUNT = Regex("(?i)^(lapis|umber|tungsten|vanguard|l|u|t|v)(\\d+)$")
	}
}

/** A party member's own mineshaft: [name] told party chat at [at] that they entered [shaft], e.g. "Onyx 1". */
internal class MineshaftShaftReport(val name: String, val shaft: String, val at: Long)

/**
 * The player's Hypixel party as far as chat showed it. [known] stays false until a line told whether and with whom the
 * player is partied (a `/party list` answer, a join, "You are not in a party."), so an unknown party is asked for
 * instead of being taken as no party. Party state outlives server switches; only a disconnect clears it.
 */
internal class MineshaftPartyTracker(private val localName: () -> String) {
	private val memberSet = linkedSetOf<String>()

	/** The last shaft each member reported, by lower-case name. */
	private val shaftReports = LinkedHashMap<String, MineshaftShaftReport>()

	/** The other party members, without the player. */
	val members: Set<String> get() = memberSet

	var leader: String? = null
		private set

	var known = false
		private set

	/** A `/party list` answer is still expected. */
	var listPending = false

	val isLocalLeader: Boolean
		get() = leader?.equals(localName(), ignoreCase = true) == true

	fun isMember(name: String): Boolean = memberSet.any { it.equals(name, ignoreCase = true) }

	/** Party chat only reaches members, so the reporter is one, also when chat never showed them joining. */
	fun onShaftReport(report: MineshaftShaftReport) {
		addMember(report.name)
		shaftReports[report.name.lowercase(Locale.ROOT)] = report
	}

	/** The member is with the player now, so no longer in the shaft they reported. */
	fun forgetShaftReport(name: String) {
		shaftReports -= name.lowercase(Locale.ROOT)
	}

	/** The shafts current members reported at [since] or later. */
	fun shaftReports(since: Long): List<MineshaftShaftReport> =
		shaftReports.values.filter { it.at >= since && isMember(it.name) }

	/** Forgets everything, e.g. on disconnect. */
	fun clear() {
		memberSet.clear()
		shaftReports.clear()
		leader = null
		known = false
		listPending = false
	}

	/** After "You are not this party's leader!": the leader is no longer known and has to be listed again. */
	fun forgetLeader() {
		leader = null
	}

	/**
	 * Applies one normalized chat line. Returns the leader's name when the line says they summoned the player to their
	 * server (a party warp), otherwise null.
	 */
	fun onMessage(message: String): String? {
		if (message in NO_PARTY_MESSAGES || message.startsWith(DISBANDED_BECAUSE) || KICKED_YOU.matches(message)) {
			leaveParty()
			return null
		}
		DISBANDED.matchEntire(message)?.let { match ->
			if (cleanPlayerName(match.groupValues[1]) != null) leaveParty()
			return null
		}
		YOU_JOINED.matchEntire(message)?.let { match ->
			val newLeader = cleanPlayerName(match.groupValues[1]) ?: return null
			memberSet.clear()
			leader = newLeader
			addMember(newLeader)
			known = true
			return null
		}
		OTHER_JOINED.matchEntire(message)?.let { match ->
			val name = cleanPlayerName(match.groupValues[1]) ?: return null
			// Someone can only join a party the player was not in yet when the player invited them.
			if (known && memberSet.isEmpty() && leader == null) {
				leader = localName()
			}
			addMember(name)
			known = true
			return null
		}
		PARTYING_WITH.matchEntire(message)?.let { match ->
			match.groupValues[1].split(",").mapNotNull(::cleanPlayerName).forEach(::addMember)
			return null
		}
		LIST_HEADER.matchEntire(message)?.let {
			memberSet.clear()
			leader = null
			known = true
			listPending = false
			return null
		}
		LIST_LINE.matchEntire(message)?.let { match ->
			val names = match.groupValues[2].split(ONLINE_DOT).mapNotNull(::cleanPlayerName)
			names.forEach(::addMember)
			if (match.groupValues[1] == "Leader") {
				names.firstOrNull()?.let { leader = it }
			}
			known = true
			listPending = false
			return null
		}
		TRANSFER_ON_LEAVE.matchEntire(message)?.let { match ->
			val newLeader = cleanPlayerName(match.groupValues[1]) ?: return null
			cleanPlayerName(match.groupValues[2])?.let(::removeMember)
			leader = newLeader
			addMember(newLeader)
			known = true
			return null
		}
		TRANSFER_BY.matchEntire(message)?.let { match ->
			val newLeader = cleanPlayerName(match.groupValues[1]) ?: return null
			leader = newLeader
			addMember(newLeader)
			cleanPlayerName(match.groupValues[2])?.let(::addMember)
			known = true
			return null
		}
		PROMOTED_TO_LEADER.matchEntire(message)?.let { match ->
			val newLeader = cleanPlayerName(match.groupValues[2]) ?: return null
			leader = newLeader
			addMember(newLeader)
			cleanPlayerName(match.groupValues[1])?.let(::addMember)
			known = true
			return null
		}
		SUMMONED.matchEntire(message)?.let { match ->
			val summoner = cleanPlayerName(match.groupValues[1]) ?: return null
			leader = summoner
			addMember(summoner)
			known = true
			return summoner
		}
		for (pattern in MEMBER_REMOVED) {
			val match = pattern.matchEntire(message) ?: continue
			cleanPlayerName(match.groupValues[1])?.let(::removeMember)
			return null
		}
		return null
	}

	private fun leaveParty() {
		memberSet.clear()
		shaftReports.clear()
		leader = null
		known = true
		listPending = false
	}

	private fun addMember(name: String) {
		if (!name.equals(localName(), ignoreCase = true)) {
			memberSet += name
		}
	}

	private fun removeMember(name: String) {
		memberSet.removeIf { it.equals(name, ignoreCase = true) }
		if (leader.equals(name, ignoreCase = true)) {
			leader = null
		}
	}

	companion object {
		/** Strips ranks (`[MVP+] `) and the online dot; null unless a plain Minecraft name is left. */
		fun cleanPlayerName(raw: String): String? {
			var current = raw.replace(ONLINE_DOT, " ").trim()
			while (current.startsWith("[")) {
				val closing = current.indexOf(']')
				if (closing < 0) {
					break
				}
				current = current.substring(closing + 1).trimStart()
			}
			return current.trim().takeIf(USERNAME::matches)
		}

		private const val ONLINE_DOT = "●"
		private const val DISBANDED_BECAUSE = "The party was disbanded because "
		private val USERNAME = Regex("^[A-Za-z0-9_]{1,16}$")
		private val YOU_JOINED = Regex("^You have joined (.+?)'s? party!$")
		internal val OTHER_JOINED = Regex("^(.+?) joined the party\\.$")
		private val PARTYING_WITH = Regex("^You'll be partying with: (.+)$")
		private val LIST_HEADER = Regex("^Party Members \\(\\d+\\)$")
		private val LIST_LINE = Regex("^Party (Leader|Moderators|Members): (.+)$")
		private val TRANSFER_ON_LEAVE = Regex("^The party was transferred to (.+?) because (.+?) left$")
		private val TRANSFER_BY = Regex("^The party was transferred to (.+?) by (.+)$")
		private val PROMOTED_TO_LEADER = Regex("^(.+?) has promoted (.+?) to Party Leader$")
		private val SUMMONED = Regex("^Party Leader, (.+?), summoned you to their server\\.$")
		private val DISBANDED = Regex("^(.+?) has disbanded the party!$")
		private val KICKED_YOU = Regex("^You have been kicked from the party by .+$")
		/** Lines that say another player is no longer in the party. */
		internal val MEMBER_REMOVED = listOf(
			Regex("^(.+?) has left the party\\.$"),
			Regex("^(.+?) has been removed from the party\\.$"),
			Regex("^(.+?) was removed from your party because they disconnected\\.$"),
			Regex("^Kicked (.+?) because they were offline\\.$"),
		)

		/** Lines that mean the player is in no party (also the answers to party commands without one). */
		val NO_PARTY_MESSAGES = setOf(
			"You left the party.",
			"You are not currently in a party.",
			"You are not in a party.",
			"You are not in a party right now.",
		)
	}
}

internal enum class MineshaftWarpFailure { NOT_LEADER, NOT_IN_PARTY, TOO_FAST, COOLDOWN }

internal enum class MineshaftInviteFailure(val reason: String) {
	UNKNOWN_NAME("no player with that name"),
	OFFLINE("not online"),
}

/** What chat said about the player's invites, party members, warps or who arrived in the shaft. */
internal sealed interface MineshaftPartyEvent {
	/** "<player> invited <name> to the party!": Hypixel took the player's invite. */
	data class Invited(val name: String) : MineshaftPartyEvent

	/** An invite was refused; Hypixel's line does not name the player. */
	data class InviteFailed(val failure: MineshaftInviteFailure) : MineshaftPartyEvent

	data class InviteExpired(val name: String) : MineshaftPartyEvent

	data class Joined(val name: String) : MineshaftPartyEvent

	/** Left, was removed, kicked or disconnected. */
	data class Left(val name: String) : MineshaftPartyEvent

	/** "warped to your instance" or "entered the mineshaft!". */
	data class InShaft(val name: String) : MineshaftPartyEvent

	/** "SkyBlock Party Warp (N players)": the last `/party warp` went through. */
	data class Warped(val players: Int) : MineshaftPartyEvent
}

/** The mineshaft and command result lines the AutoWarp reacts to. */
internal object MineshaftChat {
	fun normalize(raw: String): String = ChatFormatting.stripFormatting(raw).orEmpty()
		.replace(WHITESPACE, " ")
		.trim()

	fun isCaveIn(message: String): Boolean = message.equals(CAVE_IN_MESSAGE, ignoreCase = true)

	fun lootedCorpse(message: String): FrozenCorpseType? =
		LOOT.matchEntire(message)?.let { FrozenCorpseType.byAlias(it.groupValues[1]) }

	fun warpFailure(message: String): MineshaftWarpFailure? = when {
		message == NOT_LEADER_MESSAGE -> MineshaftWarpFailure.NOT_LEADER
		message in MineshaftPartyTracker.NO_PARTY_MESSAGES -> MineshaftWarpFailure.NOT_IN_PARTY
		message.startsWith(TOO_FAST_PREFIX) || message == SLOW_DOWN_MESSAGE -> MineshaftWarpFailure.TOO_FAST
		WARP_COOLDOWN.matches(message) -> MineshaftWarpFailure.COOLDOWN
		else -> null
	}

	/** Another member's "Entered a Onyx 1 mineshaft!" in party chat, as SkyHanni posts it for its user. */
	fun shaftReport(message: String, localName: String, now: Long): MineshaftShaftReport? {
		val line = BotChat.parsePlayerLine(message)?.takeIf { it.channel == BotChat.Channel.PARTY } ?: return null
		if (line.name.equals(localName, ignoreCase = true)) return null
		val shaft = SHAFT_REPORT.matchEntire(line.message.trim())?.groupValues?.get(1) ?: return null
		return MineshaftShaftReport(line.name, shaft, now)
	}

	/** Party lines with plain names only, so player chat ("[MVP+] X: ...") never matches. */
	fun partyEvent(message: String, localName: String): MineshaftPartyEvent? {
		when (message) {
			UNKNOWN_PLAYER_MESSAGE -> return MineshaftPartyEvent.InviteFailed(MineshaftInviteFailure.UNKNOWN_NAME)
			OFFLINE_PLAYER_MESSAGE -> return MineshaftPartyEvent.InviteFailed(MineshaftInviteFailure.OFFLINE)
		}
		INVITED.matchEntire(message)?.let { match ->
			val inviter = name(match.groupValues[1]) ?: return null
			if (!inviter.equals(localName, ignoreCase = true)) return null
			return name(match.groupValues[2])?.let(MineshaftPartyEvent::Invited)
		}
		INVITE_EXPIRED.matchEntire(message)?.let { return name(it.groupValues[1])?.let(MineshaftPartyEvent::InviteExpired) }
		MineshaftPartyTracker.OTHER_JOINED.matchEntire(message)?.let { return name(it.groupValues[1])?.let(MineshaftPartyEvent::Joined) }
		for (pattern in MineshaftPartyTracker.MEMBER_REMOVED) {
			pattern.matchEntire(message)?.let { return name(it.groupValues[1])?.let(MineshaftPartyEvent::Left) }
		}
		(WARPED_IN.matchEntire(message) ?: ENTERED_SHAFT.matchEntire(message))?.let { match ->
			return name(match.groupValues[1])
				?.takeUnless { it.equals(localName, ignoreCase = true) }
				?.let(MineshaftPartyEvent::InShaft)
		}
		WARP_DONE.matchEntire(message)?.let { return it.groupValues[1].toIntOrNull()?.let(MineshaftPartyEvent::Warped) }
		return null
	}

	private fun name(raw: String): String? = MineshaftPartyTracker.cleanPlayerName(raw)

	private val WHITESPACE = Regex("\\s+")
	private val LOOT = Regex("^(LAPIS|UMBER|TUNGSTEN|VANGUARD) CORPSE LOOT!$")
	private const val CAVE_IN_MESSAGE = "The mineshaft entrance has caved in... it doesn't look like anyone else will be able to get in here."
	private const val NOT_LEADER_MESSAGE = "You are not this party's leader!"
	private const val TOO_FAST_PREFIX = "You are sending commands too fast!"
	private const val SLOW_DOWN_MESSAGE = "Woah slow down, you're doing that too fast!"
	private const val UNKNOWN_PLAYER_MESSAGE = "Couldn't find a player with that name!"
	private const val OFFLINE_PLAYER_MESSAGE = "You cannot invite that player since they're not online."
	private val WARP_COOLDOWN = Regex("^Please wait \\d+ seconds? between SkyBlock warps!$")
	private val INVITED = Regex("^(.+?) invited (.+?) to the party! They have \\d+ seconds to accept\\.$")
	private val INVITE_EXPIRED = Regex("^The party invite to (.+?) has expired\\.$")

	// A symbol (sword, check mark, pickaxe) may lead these lines.
	private val WARPED_IN = Regex("^(?:[^\\w\\[\\s]+ )?(.+?) warped to your (?:instance|server)$")
	private val ENTERED_SHAFT = Regex("^(?:[^\\w\\[\\s]+ )?(.+?) entered the mineshaft!$")
	private val SHAFT_REPORT = Regex("^Entered an? (.{1,24}) mineshaft!$")
	private val WARP_DONE = Regex("^SkyBlock Party Warp \\((\\d+) players?\\)$")
}

/** The Invite Players setting: Minecraft names split by commas (or spaces), deduplicated ignoring case. */
internal object MineshaftInviteList {
	const val MAX_NAMES = 8

	data class ParseResult(val names: List<String>, val error: String?)

	fun parse(raw: String): ParseResult {
		val names = ArrayList<String>()
		var error: String? = null
		for (token in raw.split(SEPARATORS).filter(String::isNotEmpty)) {
			if (!NAME.matches(token)) {
				error = error ?: "Invalid player name: ${token.take(20)}"
				continue
			}
			if (names.none { it.equals(token, ignoreCase = true) }) names += token
		}
		if (names.size > MAX_NAMES) {
			return ParseResult(names.take(MAX_NAMES), error ?: "At most $MAX_NAMES players.")
		}
		return ParseResult(names, error)
	}

	fun validate(raw: String): String? = parse(raw).error

	/** The valid names as `a, b`; invalid ones and those past [MAX_NAMES] are dropped. */
	fun normalize(raw: String): String = parse(raw).names.joinToString(", ")

	private val SEPARATORS = Regex("[,;\\s]+")
	private val NAME = Regex("^[A-Za-z0-9_]{3,16}$")
}

/**
 * The tab list's "Frozen Corpses:" widget: one line per corpse of the shaft, e.g. ` Lapis: NOT LOOTED`. Unlike the
 * entity scan it lists every corpse at once, also those out of range.
 */
internal object MineshaftCorpseWidget {
	data class Entry(val name: String, val type: FrozenCorpseType?, val looted: Boolean)

	/** The widget's entries in tab order, or null without the widget. Blank lines are skipped; any other line ends it. */
	fun parse(lines: List<String>): List<Entry>? {
		val header = lines.indexOfFirst { it.trim().equals(HEADER, ignoreCase = true) }
		if (header < 0) return null
		val entries = ArrayList<Entry>()
		for (index in header + 1 until lines.size) {
			val line = lines[index].trim()
			if (line.isEmpty()) continue
			val match = LINE.matchEntire(line) ?: break
			entries += Entry(match.groupValues[1], FrozenCorpseType.byAlias(match.groupValues[1]), match.groupValues[2].isEmpty())
		}
		return entries
	}

	fun totalCounts(entries: List<Entry>): Map<FrozenCorpseType, Int> =
		FrozenCorpseType.countByType(entries.mapNotNull(Entry::type))

	fun openCounts(entries: List<Entry>): Map<FrozenCorpseType, Int> =
		FrozenCorpseType.countByType(entries.filterNot(Entry::looted).mapNotNull(Entry::type))

	const val HEADER = "Frozen Corpses:"
	private val LINE = Regex("^(\\w+): (NOT )?LOOTED$")
}

/**
 * The warp decisions of one mineshaft visit: which party command to send next, if any. Every command is spaced and
 * capped per visit, so a missing answer or a refusing leader never turns into command or party-chat spam.
 *
 * Without invite names it warps the party once, as before. With them ("step mode") it invites every listed player who
 * is not in the party and warps again whenever a member is outside the shaft that no warp has covered yet (a joiner),
 * 5 s apart, until the shaft holds [MAX_SHAFT_PLAYERS], it caves in or the window ends.
 *
 * A party warp pulls members out of a mineshaft of their own, so while one reported theirs in party chat, everything
 * but `/party list` is held ([heldBy]) until the player okays it. Without the okay nobody is warped.
 */
internal class MineshaftWarpFlow {
	enum class Kind(val text: String) {
		PARTY_LIST("party list"),
		REQUEST_LEAD("pc !ptme"),
		PARTY_WARP("party warp"),
		INVITE("party invite"),
	}

	data class Command(val kind: Kind, val target: String? = null) {
		val text: String get() = if (target == null) kind.text else "${kind.text} $target"

		companion object {
			val PARTY_LIST = Command(Kind.PARTY_LIST)
			val REQUEST_LEAD = Command(Kind.REQUEST_LEAD)
			val PARTY_WARP = Command(Kind.PARTY_WARP)

			fun invite(name: String) = Command(Kind.INVITE, name)
		}
	}

	enum class InviteState(val label: String) {
		PENDING("not invited yet"),
		IN_PARTY("in the party"),
		INVITED("invited"),
		JOINED("joined"),
		IN_SHAFT("in the shaft"),
		UNKNOWN_NAME("unknown name"),
		OFFLINE("offline"),
		GAVE_UP("gave up"),
		LEFT("left the party"),
	}

	class Invitee(val name: String) {
		var state = InviteState.PENDING
		var since = 0L

		fun move(to: InviteState, now: Long) {
			state = to
			since = now
		}
	}

	var enteredAt = 0L
		private set
	var caveIn = false
	var foreignOwner: String? = null
		private set
	var warpSent = false
		private set
	var warpAttempts = 0
		private set
	var listRequests = 0
		private set
	var leadRequests = 0
		private set

	var invitees: List<Invitee> = emptyList()
		private set
	private var lastListAt = 0L
	private var lastLeadRequestAt = 0L
	private var retryWarpAt = 0L
	private var awaitingWarpResultUntil = 0L
	private var lastWarpAt = 0L
	private var previousWarpAt = 0L
	private var lastInviteAt = 0L

	/** Other players in the shaft with their arrival time and members a sent warp is bringing in, lower case. */
	private val inShaft = HashMap<String, Long>()
	private val covered = HashSet<String>()
	private var lastWarpCovered: Set<String> = emptySet()

	/** Invites sent and not answered yet, oldest first: Hypixel's refusals do not name the player. */
	private val awaitingAnswer = ArrayDeque<Invitee>()

	/** The members' own shafts that hold the next command back; empty while nothing waits for the player's okay. */
	var heldBy: List<MineshaftShaftReport> = emptyList()
		private set
	private val asked = HashSet<MineshaftShaftReport>()
	private val okayed = HashSet<MineshaftShaftReport>()

	val stepMode: Boolean get() = invitees.isNotEmpty()
	val warpCap: Int get() = if (stepMode) MAX_STEP_WARP_ATTEMPTS else MAX_WARP_ATTEMPTS
	val playersInShaft: Int get() = 1 + inShaft.size
	val shaftFull: Boolean get() = playersInShaft >= MAX_SHAFT_PLAYERS

	/** Step mode: every listed player is in the shaft or was given up on, so nothing is left to invite or warp. */
	val invitesSettled: Boolean
		get() = stepMode && invitees.none {
			it.state == InviteState.PENDING || it.state == InviteState.INVITED || it.state == InviteState.JOINED ||
				it.state == InviteState.IN_PARTY
		}

	/** Starts a new mineshaft visit; [foreignOwner] is the leader who just summoned the player into it. */
	fun enter(now: Long, foreignOwner: String?, inviteNames: List<String> = emptyList()) {
		enteredAt = now
		caveIn = false
		this.foreignOwner = foreignOwner
		warpSent = false
		warpAttempts = 0
		listRequests = 0
		leadRequests = 0
		invitees = inviteNames.map(::Invitee)
		lastListAt = 0L
		lastLeadRequestAt = 0L
		retryWarpAt = 0L
		awaitingWarpResultUntil = 0L
		lastWarpAt = 0L
		previousWarpAt = 0L
		lastInviteAt = 0L
		inShaft.clear()
		covered.clear()
		lastWarpCovered = emptySet()
		awaitingAnswer.clear()
		heldBy = emptyList()
		asked.clear()
		okayed.clear()
	}

	/** Nothing more to send this visit: caved in, someone else's shaft, past the window, or (without invites) warped. */
	fun finished(now: Long, windowMs: Long): Boolean =
		caveIn || foreignOwner != null || now - enteredAt > windowMs || (!stepMode && warpSent)

	/** The command to send now. With [askFirst] a member's own shaft holds it back, see [heldBy] and [takeQuestion]. */
	fun next(
		now: Long,
		delayMs: Long,
		windowMs: Long,
		ruleMatched: Boolean,
		party: MineshaftPartyTracker,
		askFirst: Boolean = true,
	): Command? {
		val command = decide(now, delayMs, windowMs, ruleMatched, party)
		val held = askFirst && command != null && command.kind != Kind.PARTY_LIST
		heldBy = if (held) membersInOwnShaft(party) else emptyList()
		return command.takeIf { heldBy.isEmpty() }
	}

	/** The shafts to ask the player about, each report once; null when there is nothing new to ask. */
	fun takeQuestion(): List<MineshaftShaftReport>? = heldBy.takeIf { asked.addAll(it) }

	/** The player okays the warp despite every shaft they were asked about; false when no question was open. */
	fun okay(): Boolean = okayed.addAll(asked)

	/**
	 * Whether a shaft [name] reports now is their own. A member who came into this one reports it within a second of
	 * arriving; a later report means they left it for another.
	 */
	fun isOwnShaftReport(name: String, now: Long): Boolean {
		val arrivedAt = inShaft[key(name)] ?: return true
		if (now - arrivedAt <= ARRIVAL_REPORT_MS) return false
		inShaft -= key(name)
		return true
	}

	/** Reports count from [SHAFT_REPORT_MS] before entering and do not run out during the visit. */
	private fun membersInOwnShaft(party: MineshaftPartyTracker): List<MineshaftShaftReport> =
		party.shaftReports(enteredAt - SHAFT_REPORT_MS).filter { it !in okayed }

	private fun decide(now: Long, delayMs: Long, windowMs: Long, ruleMatched: Boolean, party: MineshaftPartyTracker): Command? {
		if (caveIn || foreignOwner != null || !ruleMatched || (!stepMode && warpSent)) {
			return null
		}
		val elapsed = now - enteredAt
		if (elapsed > windowMs || elapsed < delayMs) {
			return null
		}
		// Alone, only invites can bring anyone in; the first joiner makes the player leader.
		val alone = party.known && party.members.isEmpty()
		if (alone && !stepMode) {
			return null
		}
		if (!alone && (!party.known || party.leader == null)) {
			return Command.PARTY_LIST.takeIf { listRequests < MAX_LIST_REQUESTS && now - lastListAt >= LIST_INTERVAL_MS }
		}
		if (!alone && !party.isLocalLeader) {
			return Command.REQUEST_LEAD.takeIf { leadRequests < MAX_LEAD_REQUESTS && now - lastLeadRequestAt >= LEAD_INTERVAL_MS }
		}
		if (shaftFull) {
			return null
		}
		if (stepMode) {
			invitees.forEach { if (it.state == InviteState.PENDING && party.isMember(it.name)) it.move(InviteState.IN_PARTY, now) }
			if (now - lastInviteAt >= INVITE_INTERVAL_MS) {
				invitees.firstOrNull { it.state == InviteState.PENDING }?.let { return Command.invite(it.name) }
			}
		}
		val outside = party.members.any { key(it) !in inShaft && key(it) !in covered }
		val spaced = lastWarpAt == 0L || now - lastWarpAt >= WARP_SPACING_MS
		return Command.PARTY_WARP.takeIf { outside && spaced && warpAttempts < warpCap && now >= retryWarpAt }
	}

	fun onSent(command: Command, now: Long, party: MineshaftPartyTracker) {
		when (command.kind) {
			Kind.PARTY_LIST -> {
				listRequests++
				lastListAt = now
				party.listPending = true
			}
			Kind.REQUEST_LEAD -> {
				leadRequests++
				lastLeadRequestAt = now
			}
			Kind.PARTY_WARP -> {
				warpAttempts++
				warpSent = true
				awaitingWarpResultUntil = now + WARP_RESULT_WINDOW_MS
				previousWarpAt = lastWarpAt
				lastWarpAt = now
				lastWarpCovered = party.members.map(::key).filterTo(HashSet()) { it !in covered }
				covered += lastWarpCovered
			}
			Kind.INVITE -> {
				val invitee = invitee(command.target ?: return) ?: return
				invitee.move(InviteState.INVITED, now)
				lastInviteAt = now
				awaitingAnswer.addLast(invitee)
			}
		}
	}

	/** The party was just transferred to the player: give other mods' party commands (e.g. a transfer reply) time first. */
	fun onLeadGained(now: Long) {
		retryWarpAt = maxOf(retryWarpAt, now + LEAD_SETTLE_MS)
	}

	/** A refusal shortly after `/party warp` re-arms the warp; returns false when no warp was waiting for an answer. */
	fun onWarpFailure(failure: MineshaftWarpFailure, now: Long, party: MineshaftPartyTracker): Boolean {
		if (!warpSent || now > awaitingWarpResultUntil) {
			return false
		}
		warpSent = false
		awaitingWarpResultUntil = 0L
		covered -= lastWarpCovered
		lastWarpCovered = emptySet()
		lastWarpAt = previousWarpAt
		retryWarpAt = now + if (failure == MineshaftWarpFailure.COOLDOWN) WARP_SPACING_MS else WARP_RETRY_DELAY_MS
		if (failure == MineshaftWarpFailure.NOT_LEADER) {
			party.forgetLeader()
		}
		return true
	}

	/** Applies a party line of this visit; returns a chat line for the player when an invite is given up. */
	fun onPartyEvent(event: MineshaftPartyEvent, now: Long): String? {
		when (event) {
			is MineshaftPartyEvent.Invited -> awaitingAnswer.removeAll { it.name.equals(event.name, ignoreCase = true) }
			is MineshaftPartyEvent.InviteFailed -> {
				while (awaitingAnswer.firstOrNull()?.let { now - it.since > INVITE_ANSWER_WINDOW_MS } == true) {
					awaitingAnswer.removeFirst()
				}
				val invitee = awaitingAnswer.removeFirstOrNull()?.takeIf { it.state == InviteState.INVITED } ?: return null
				val state = if (event.failure == MineshaftInviteFailure.UNKNOWN_NAME) InviteState.UNKNOWN_NAME else InviteState.OFFLINE
				invitee.move(state, now)
				return "Could not invite ${invitee.name}: ${event.failure.reason}."
			}
			is MineshaftPartyEvent.InviteExpired -> {
				val invitee = invitee(event.name)?.takeIf { it.state == InviteState.INVITED } ?: return null
				invitee.move(InviteState.GAVE_UP, now)
				return "${invitee.name} did not accept the invite, giving up."
			}
			is MineshaftPartyEvent.Joined -> {
				awaitingAnswer.removeAll { it.name.equals(event.name, ignoreCase = true) }
				invitee(event.name)
					?.takeIf { it.state == InviteState.PENDING || it.state == InviteState.INVITED || it.state == InviteState.GAVE_UP }
					?.move(InviteState.JOINED, now)
			}
			is MineshaftPartyEvent.Left -> {
				covered -= key(event.name)
				invitee(event.name)
					?.takeIf { it.state == InviteState.IN_PARTY || it.state == InviteState.JOINED }
					?.move(InviteState.LEFT, now)
			}
			is MineshaftPartyEvent.InShaft -> {
				inShaft[key(event.name)] = now
				invitee(event.name)?.move(InviteState.IN_SHAFT, now)
			}
			is MineshaftPartyEvent.Warped -> awaitingWarpResultUntil = 0L
		}
		return null
	}

	/**
	 * Gives up invites nobody accepted within [timeoutMs], or all open ones once the shaft caved in or the window
	 * ended; returns one chat line per name given up.
	 */
	fun expireInvites(now: Long, timeoutMs: Long, windowMs: Long): List<String> {
		val closedBy = when {
			caveIn -> "the shaft caved in"
			now - enteredAt > windowMs -> "the warp window ended"
			else -> null
		}
		val lines = ArrayList<String>(0)
		for (invitee in invitees) {
			if (invitee.state != InviteState.INVITED) continue
			when {
				closedBy != null -> lines += "${invitee.name} did not join before $closedBy, giving up."
				now - invitee.since >= timeoutMs -> lines += "${invitee.name} did not join within ${timeoutMs / 1_000}s, giving up."
				else -> continue
			}
			invitee.move(InviteState.GAVE_UP, now)
		}
		return lines
	}

	fun inviteStatus(now: Long): String = invitees.joinToString(" | ") { invitee ->
		val age = if (invitee.state == InviteState.INVITED) " ${(now - invitee.since) / 1_000}s" else ""
		"${invitee.name}: ${invitee.state.label}$age"
	}.ifEmpty { "none" }

	private fun invitee(name: String): Invitee? = invitees.firstOrNull { it.name.equals(name, ignoreCase = true) }

	private fun key(name: String): String = name.lowercase(Locale.ROOT)

	companion object {
		const val MAX_LIST_REQUESTS = 3
		const val MAX_LEAD_REQUESTS = 3
		const val MAX_WARP_ATTEMPTS = 3

		/** Step mode: one warp per guest arriving on their own (at most 3 fit) and one retry each. */
		const val MAX_STEP_WARP_ATTEMPTS = 6
		const val MAX_SHAFT_PLAYERS = 4
		const val LIST_INTERVAL_MS = 5_000L
		const val LEAD_INTERVAL_MS = 8_000L
		const val INVITE_INTERVAL_MS = 1_000L

		/** Hypixel allows one SkyBlock warp per 5 s; the margin covers the way to the server. */
		const val WARP_SPACING_MS = 5_500L
		const val WARP_RESULT_WINDOW_MS = 2_500L
		const val WARP_RETRY_DELAY_MS = 3_000L
		const val LEAD_SETTLE_MS = 1_500L
		const val INVITE_ANSWER_WINDOW_MS = 3_000L

		/** How long a member counts as busy in the shaft they reported: nothing in chat tells when they leave it. */
		const val SHAFT_REPORT_MS = 120_000L
		const val ARRIVAL_REPORT_MS = 10_000L
	}
}
