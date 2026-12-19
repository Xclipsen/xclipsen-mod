package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component

/**
 * Warps the party into a Glacite Mineshaft whose corpses match the configured rule: lists the party when it is not
 * known, asks the leader for lead with `!ptme` and sends `/party warp` once it leads. Rules, chat parsing and the
 * spaced, capped command decisions are in `MineshaftAutoWarpLogic.kt`.
 */
object MineshaftAutoWarpFeature {
	private val party = MineshaftPartyTracker { localPlayerName() }
	private val flow = MineshaftWarpFlow()
	private var mineshaftActive = false
	private var lastCommandSentAt = 0L
	private var recentPartySummonAt = 0L
	private var recentPartySummoner: String? = null
	private val lootedCorpses = HashSet<BlockPos>()
	private var cachedRuleSource: String? = null
	private var cachedRule = MineshaftCorpseRule.ParseResult(null, null)

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (
			client.player == null ||
			client.level == null ||
			!config.mineshaftAutoWarpModuleEnabled ||
			!FrozenCorpseDetector.isInMineshaftArea()
		) {
			leaveMineshaft()
			return
		}

		val now = System.currentTimeMillis()
		if (!mineshaftActive) {
			mineshaftActive = true
			val foreignOwner = recentPartySummoner?.takeIf { now - recentPartySummonAt in 0..FOREIGN_MINESHAFT_SUMMON_WINDOW_MS }
			flow.enter(now, foreignOwner)
			recentPartySummonAt = 0L
			recentPartySummoner = null
			lootedCorpses.clear()
		}

		// Counting builds a map; skip it once nothing more can be sent this visit.
		if (flow.finished(now, config.mineshaftAutoWarpWindowMs)) return
		val rule = rule(config.mineshaftAutoWarpCorpseRule).rule ?: return
		val command = flow.next(
			now,
			config.mineshaftAutoWarpDelayMs,
			config.mineshaftAutoWarpWindowMs,
			rule.matches(totalCounts()),
			party,
		) ?: return
		if (sendCommand(client, command.text, now)) {
			flow.onSent(command, now, party)
		}
	}

	/** World change: a new server is a new mineshaft visit, but the party stays the same. */
	fun onWorldChange() {
		leaveMineshaft()
	}

	fun onDisconnect() {
		leaveMineshaft()
		party.clear()
		recentPartySummonAt = 0L
		recentPartySummoner = null
		lastCommandSentAt = 0L
	}

	fun onIncomingMessage(message: Component?) {
		val normalized = MineshaftChat.normalize(message?.string ?: return)
		if (normalized.isEmpty()) {
			return
		}

		val now = System.currentTimeMillis()
		party.onMessage(normalized)?.let { summoner ->
			recentPartySummoner = summoner
			recentPartySummonAt = now
		}
		if (!mineshaftActive) {
			return
		}
		if (MineshaftChat.isCaveIn(normalized)) {
			flow.caveIn = true
			return
		}
		MineshaftChat.lootedCorpse(normalized)?.let { kind ->
			markClosestCorpseLooted(kind)
			return
		}
		MineshaftChat.warpFailure(normalized)?.let { failure -> flow.onWarpFailure(failure, now, party) }
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val total = totalCounts()
		val ruleText = config.mineshaftAutoWarpCorpseRule.replace('=', ':').ifBlank { "none" }
		return "enabled=${config.mineshaftAutoWarpModuleEnabled}, inMineshaft=${FrozenCorpseDetector.isInMineshaftArea()}, " +
			"state=${stateText(config, total).replace('=', ':')}, rule=$ruleText, " +
			"shaft=${FrozenCorpseType.formatCounts(total)}, open=${FrozenCorpseType.formatCounts(openCounts())}, " +
			"leader=${party.leader ?: "unknown"}, partyKnown=${party.known}, members=${party.members.size}, " +
			"listPending=${party.listPending}, " +
			"lists=${flow.listRequests}/${MineshaftWarpFlow.MAX_LIST_REQUESTS}, " +
			"leadRequests=${flow.leadRequests}/${MineshaftWarpFlow.MAX_LEAD_REQUESTS}, " +
			"warps=${flow.warpAttempts}/${MineshaftWarpFlow.MAX_WARP_ATTEMPTS}"
	}

	fun validateCorpseRule(raw: String): String? = MineshaftCorpseRule.validate(raw)

	/** What the warp waits for, in the order [MineshaftWarpFlow.next] decides it. */
	private fun stateText(config: BridgeConfig, total: Map<FrozenCorpseType, Int>): String {
		val parsed = rule(config.mineshaftAutoWarpCorpseRule)
		val rule = parsed.rule
		val elapsed = System.currentTimeMillis() - flow.enteredAt
		val delay = config.mineshaftAutoWarpDelayMs
		return when {
			!config.mineshaftAutoWarpModuleEnabled -> "disabled"
			!LocationTracker.isOnHypixelSkyBlock -> "not on SkyBlock"
			parsed.error != null -> parsed.error
			rule == null -> "set a corpse rule"
			delay >= config.mineshaftAutoWarpWindowMs -> "the warp delay must be shorter than the window"
			!mineshaftActive -> "waiting for a mineshaft"
			flow.caveIn -> "entrance caved in"
			flow.foreignOwner != null -> "shaft of ${flow.foreignOwner}, no warp"
			flow.warpSent -> "warp sent"
			!rule.matches(total) -> "corpses do not match the rule"
			elapsed > config.mineshaftAutoWarpWindowMs -> "warp window over"
			elapsed < delay -> "waiting ${delay - elapsed}ms"
			party.known && party.members.isEmpty() -> "no party"
			!party.known || party.leader == null ->
				if (flow.listRequests < MineshaftWarpFlow.MAX_LIST_REQUESTS) "checking the party" else "party leader unknown"
			!party.isLocalLeader ->
				if (flow.leadRequests < MineshaftWarpFlow.MAX_LEAD_REQUESTS) "asking ${party.leader} for lead" else "no lead from ${party.leader}"
			flow.warpAttempts >= MineshaftWarpFlow.MAX_WARP_ATTEMPTS -> "warp failed"
			else -> "ready to warp"
		}
	}

	private fun rule(raw: String): MineshaftCorpseRule.ParseResult {
		if (raw != cachedRuleSource) {
			cachedRuleSource = raw
			cachedRule = MineshaftCorpseRule.parse(raw)
		}
		return cachedRule
	}

	private fun leaveMineshaft() {
		mineshaftActive = false
		lootedCorpses.clear()
	}

	private fun markClosestCorpseLooted(kind: FrozenCorpseType) {
		val playerPos = Minecraft.getInstance().player?.blockPosition() ?: return
		FrozenCorpseDetector.seenCorpses().entries
			.asSequence()
			.filter { (pos, type) -> type == kind && pos !in lootedCorpses }
			.minByOrNull { (pos, _) -> pos.distSqr(playerPos) }
			?.let { lootedCorpses += it.key }
	}

	private fun totalCounts(): Map<FrozenCorpseType, Int> =
		FrozenCorpseType.countByType(FrozenCorpseDetector.seenCorpses().values)

	private fun openCounts(): Map<FrozenCorpseType, Int> =
		FrozenCorpseType.countByType(FrozenCorpseDetector.seenCorpses().filterKeys { it !in lootedCorpses }.values)

	private fun sendCommand(client: Minecraft, command: String, now: Long): Boolean {
		val connection = client.player?.connection ?: return false
		if (now - lastCommandSentAt < COMMAND_GAP_MS) {
			return false
		}
		connection.sendCommand(command)
		lastCommandSentAt = now
		return true
	}

	private fun localPlayerName(): String {
		return Minecraft.getInstance().user.name
	}

	private const val COMMAND_GAP_MS = 450L
	private const val FOREIGN_MINESHAFT_SUMMON_WINDOW_MS = 15_000L
}
