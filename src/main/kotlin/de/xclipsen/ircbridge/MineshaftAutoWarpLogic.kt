package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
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

/**
 * The player's Hypixel party as far as chat showed it. [known] stays false until a line told whether and with whom the
 * player is partied (a `/party list` answer, a join, "You are not in a party."), so an unknown party is asked for
 * instead of being taken as no party. Party state outlives server switches; only a disconnect clears it.
 */
internal class MineshaftPartyTracker(private val localName: () -> String) {
	private val memberSet = linkedSetOf<String>()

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

	/** Forgets everything, e.g. on disconnect. */
	fun clear() {
		memberSet.clear()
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
		private val OTHER_JOINED = Regex("^(.+?) joined the party\\.$")
		private val PARTYING_WITH = Regex("^You'll be partying with: (.+)$")
		private val LIST_HEADER = Regex("^Party Members \\(\\d+\\)$")
		private val LIST_LINE = Regex("^Party (Leader|Moderators|Members): (.+)$")
		private val TRANSFER_ON_LEAVE = Regex("^The party was transferred to (.+?) because (.+?) left$")
		private val TRANSFER_BY = Regex("^The party was transferred to (.+?) by (.+)$")
		private val PROMOTED_TO_LEADER = Regex("^(.+?) has promoted (.+?) to Party Leader$")
		private val SUMMONED = Regex("^Party Leader, (.+?), summoned you to their server\\.$")
		private val DISBANDED = Regex("^(.+?) has disbanded the party!$")
		private val KICKED_YOU = Regex("^You have been kicked from the party by .+$")
		private val MEMBER_REMOVED = listOf(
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

internal enum class MineshaftWarpFailure { NOT_LEADER, NOT_IN_PARTY, TOO_FAST }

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
		message.startsWith(TOO_FAST_PREFIX) -> MineshaftWarpFailure.TOO_FAST
		else -> null
	}

	private val WHITESPACE = Regex("\\s+")
	private val LOOT = Regex("^(LAPIS|UMBER|TUNGSTEN|VANGUARD) CORPSE LOOT!$")
	private const val CAVE_IN_MESSAGE = "The mineshaft entrance has caved in... it doesn't look like anyone else will be able to get in here."
	private const val NOT_LEADER_MESSAGE = "You are not this party's leader!"
	private const val TOO_FAST_PREFIX = "You are sending commands too fast!"
}

/**
 * The warp decisions of one mineshaft visit: which party command to send next, if any. Every command is spaced and
 * capped per visit, so a missing answer or a refusing leader never turns into command or party-chat spam.
 */
internal class MineshaftWarpFlow {
	enum class Command(val text: String) {
		PARTY_LIST("party list"),
		REQUEST_LEAD("pc !ptme"),
		PARTY_WARP("party warp"),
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
	private var lastListAt = 0L
	private var lastLeadRequestAt = 0L
	private var retryWarpAt = 0L
	private var awaitingWarpResultUntil = 0L

	/** Starts a new mineshaft visit; [foreignOwner] is the leader who just summoned the player into it. */
	fun enter(now: Long, foreignOwner: String?) {
		enteredAt = now
		caveIn = false
		this.foreignOwner = foreignOwner
		warpSent = false
		warpAttempts = 0
		listRequests = 0
		leadRequests = 0
		lastListAt = 0L
		lastLeadRequestAt = 0L
		retryWarpAt = 0L
		awaitingWarpResultUntil = 0L
	}

	/** Nothing more to send this visit: caved in, warp sent, someone else's shaft or past the warp window. */
	fun finished(now: Long, windowMs: Long): Boolean = caveIn || warpSent || foreignOwner != null || now - enteredAt > windowMs

	fun next(now: Long, delayMs: Long, windowMs: Long, ruleMatched: Boolean, party: MineshaftPartyTracker): Command? {
		if (caveIn || warpSent || foreignOwner != null || !ruleMatched) {
			return null
		}
		val elapsed = now - enteredAt
		if (elapsed > windowMs || elapsed < delayMs) {
			return null
		}
		if (party.known && party.members.isEmpty()) {
			return null
		}
		if (!party.known || party.leader == null) {
			return Command.PARTY_LIST.takeIf { listRequests < MAX_LIST_REQUESTS && now - lastListAt >= LIST_INTERVAL_MS }
		}
		if (!party.isLocalLeader) {
			return Command.REQUEST_LEAD.takeIf { leadRequests < MAX_LEAD_REQUESTS && now - lastLeadRequestAt >= LEAD_INTERVAL_MS }
		}
		return Command.PARTY_WARP.takeIf { warpAttempts < MAX_WARP_ATTEMPTS && now >= retryWarpAt }
	}

	fun onSent(command: Command, now: Long, party: MineshaftPartyTracker) {
		when (command) {
			Command.PARTY_LIST -> {
				listRequests++
				lastListAt = now
				party.listPending = true
			}
			Command.REQUEST_LEAD -> {
				leadRequests++
				lastLeadRequestAt = now
			}
			Command.PARTY_WARP -> {
				warpAttempts++
				warpSent = true
				awaitingWarpResultUntil = now + WARP_RESULT_WINDOW_MS
			}
		}
	}

	/** A refusal shortly after `/party warp` re-arms the warp; returns false when no warp was waiting for an answer. */
	fun onWarpFailure(failure: MineshaftWarpFailure, now: Long, party: MineshaftPartyTracker): Boolean {
		if (!warpSent || now > awaitingWarpResultUntil) {
			return false
		}
		warpSent = false
		awaitingWarpResultUntil = 0L
		retryWarpAt = now + WARP_RETRY_DELAY_MS
		if (failure == MineshaftWarpFailure.NOT_LEADER) {
			party.forgetLeader()
		}
		return true
	}

	companion object {
		const val MAX_LIST_REQUESTS = 3
		const val MAX_LEAD_REQUESTS = 3
		const val MAX_WARP_ATTEMPTS = 3
		const val LIST_INTERVAL_MS = 5_000L
		const val LEAD_INTERVAL_MS = 8_000L
		const val WARP_RESULT_WINDOW_MS = 2_500L
		const val WARP_RETRY_DELAY_MS = 3_000L
	}
}
