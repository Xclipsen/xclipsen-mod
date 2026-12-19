package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.FrozenCorpseDetector.FrozenCorpseType
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component

/**
 * Warps the party into a Glacite Mineshaft whose corpses match the configured rule: lists the party when it is not
 * known, asks the leader for lead with `!ptme` and sends `/party warp` once it leads. With Invite Players set it also
 * invites those players into the player's own shafts and warps each one in as they join. Rules, chat parsing and the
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
	private var cachedInviteSource: String? = null
	private var cachedInviteNames: List<String> = emptyList()

	/** The tab list's "Frozen Corpses:" widget of this visit, or null while it was not seen. */
	private var tabCorpses: List<MineshaftCorpseWidget.Entry>? = null
	private var tabTick = 0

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
			val local = localPlayerName()
			flow.enter(now, foreignOwner, inviteNames(config.mineshaftAutoWarpInviteNames).filterNot { it.equals(local, ignoreCase = true) })
			recentPartySummonAt = 0L
			recentPartySummoner = null
			lootedCorpses.clear()
		}

		flow.expireInvites(now, config.mineshaftAutoWarpInviteTimeoutSeconds * 1_000L, config.mineshaftAutoWarpWindowMs).forEach(::chat)
		// Counting builds a map; skip it once nothing more can be sent this visit.
		if (flow.finished(now, config.mineshaftAutoWarpWindowMs)) return
		val rule = rule(config.mineshaftAutoWarpCorpseRule).rule ?: return
		if (++tabTick >= TAB_INTERVAL_TICKS) {
			tabTick = 0
			MineshaftCorpseWidget.parse(TabListLines.read(client))?.let { tabCorpses = it }
		}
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
		// Only a handover from a known leader; a `/party list` answer naming the player changes nothing.
		val handedOver = party.leader != null && !party.isLocalLeader
		party.onMessage(normalized)?.let { summoner ->
			recentPartySummoner = summoner
			recentPartySummonAt = now
		}
		if (handedOver && party.isLocalLeader) {
			flow.onLeadGained(now)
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
		MineshaftChat.partyEvent(normalized, localPlayerName())?.let { event -> flow.onPartyEvent(event, now)?.let(::chat) }
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val total = totalCounts()
		val ruleText = config.mineshaftAutoWarpCorpseRule.replace('=', ':').ifBlank { "none" }
		val now = System.currentTimeMillis()
		return "enabled=${config.mineshaftAutoWarpModuleEnabled}, inMineshaft=${FrozenCorpseDetector.isInMineshaftArea()}, " +
			"state=${stateText(config, total).replace('=', ':')}, rule=$ruleText, " +
			"source=${if (tabCorpses != null) "tab" else "entities"}, " +
			"shaft=${FrozenCorpseType.formatCounts(total)}, open=${FrozenCorpseType.formatCounts(openCounts())}, " +
			"leader=${party.leader ?: "unknown"}, partyKnown=${party.known}, members=${party.members.size}, " +
			"listPending=${party.listPending}, " +
			"lists=${flow.listRequests}/${MineshaftWarpFlow.MAX_LIST_REQUESTS}, " +
			"leadRequests=${flow.leadRequests}/${MineshaftWarpFlow.MAX_LEAD_REQUESTS}, " +
			"warps=${flow.warpAttempts}/${flow.warpCap}, " +
			"inShaft=${flow.playersInShaft}/${MineshaftWarpFlow.MAX_SHAFT_PLAYERS}, " +
			"invites=${flow.inviteStatus(now).replace('=', ':')}"
	}

	/** `/xclipsen dev mineshaftautowarp tab`: the "Frozen Corpses:" widget as the tab list shows it now, and its counts. */
	fun tabWidgetLines(): List<String> {
		val lines = TabListLines.read(Minecraft.getInstance())
		val entries = MineshaftCorpseWidget.parse(lines)
			?: return listOf("No \"Frozen Corpses:\" widget in the tab list (${lines.size} tab lines).")
		val header = lines.indexOfFirst { it.trim().equals(MineshaftCorpseWidget.HEADER, ignoreCase = true) }
		return buildList {
			add("Frozen Corpses widget: total ${FrozenCorpseType.formatCounts(MineshaftCorpseWidget.totalCounts(entries))}, " +
				"open ${FrozenCorpseType.formatCounts(MineshaftCorpseWidget.openCounts(entries))}")
			entries.forEach { add("  ${it.name}: ${if (it.looted) "LOOTED" else "NOT LOOTED"}${if (it.type == null) " (unknown type)" else ""}") }
			lines.drop(header + 1 + entries.size).take(2).forEach { add("  next: \"${it.take(40)}\"") }
		}
	}

	fun validateCorpseRule(raw: String): String? = MineshaftCorpseRule.validate(raw)

	fun validateInviteNames(raw: String): String? = MineshaftInviteList.validate(raw)

	/** What the warp waits for, in the order [MineshaftWarpFlow.next] decides it. */
	private fun stateText(config: BridgeConfig, total: Map<FrozenCorpseType, Int>): String {
		val parsed = rule(config.mineshaftAutoWarpCorpseRule)
		val rule = parsed.rule
		val elapsed = System.currentTimeMillis() - flow.enteredAt
		val delay = config.mineshaftAutoWarpDelayMs
		val alone = party.known && party.members.isEmpty()
		return when {
			!config.mineshaftAutoWarpModuleEnabled -> "disabled"
			!LocationTracker.isOnHypixelSkyBlock -> "not on SkyBlock"
			parsed.error != null -> parsed.error
			rule == null -> "set a corpse rule"
			delay >= config.mineshaftAutoWarpWindowMs -> "the warp delay must be shorter than the window"
			!mineshaftActive -> "waiting for a mineshaft"
			flow.caveIn -> "entrance caved in"
			flow.foreignOwner != null -> "shaft of ${flow.foreignOwner}, no warp"
			!flow.stepMode && flow.warpSent -> "warp sent"
			!rule.matches(total) -> "corpses do not match the rule"
			elapsed > config.mineshaftAutoWarpWindowMs -> "warp window over"
			elapsed < delay -> "waiting ${delay - elapsed}ms"
			alone && !flow.stepMode -> "no party"
			!alone && (!party.known || party.leader == null) ->
				if (flow.listRequests < MineshaftWarpFlow.MAX_LIST_REQUESTS) "checking the party" else "party leader unknown"
			!alone && !party.isLocalLeader ->
				if (flow.leadRequests < MineshaftWarpFlow.MAX_LEAD_REQUESTS) "asking ${party.leader} for lead" else "no lead from ${party.leader}"
			flow.shaftFull -> "shaft full"
			flow.warpAttempts >= flow.warpCap -> "warp failed"
			flow.invitesSettled && flow.invitees.any { it.state == MineshaftWarpFlow.InviteState.IN_SHAFT } -> "everyone is in"
			flow.invitesSettled -> "no invited player left to warp"
			flow.stepMode -> "inviting and warping joiners"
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

	private fun inviteNames(raw: String): List<String> {
		if (raw != cachedInviteSource) {
			cachedInviteSource = raw
			cachedInviteNames = MineshaftInviteList.parse(raw).names
		}
		return cachedInviteNames
	}

	private fun leaveMineshaft() {
		mineshaftActive = false
		lootedCorpses.clear()
		tabCorpses = null
		tabTick = 0
	}

	private fun markClosestCorpseLooted(kind: FrozenCorpseType) {
		val playerPos = Minecraft.getInstance().player?.blockPosition() ?: return
		FrozenCorpseDetector.seenCorpses().entries
			.asSequence()
			.filter { (pos, type) -> type == kind && pos !in lootedCorpses }
			.minByOrNull { (pos, _) -> pos.distSqr(playerPos) }
			?.let { lootedCorpses += it.key }
	}

	/** The shaft's corpses: the tab widget lists all of them at once, the entity scan only those seen so far. */
	private fun totalCounts(): Map<FrozenCorpseType, Int> =
		tabCorpses?.let(MineshaftCorpseWidget::totalCounts)
			?: FrozenCorpseType.countByType(FrozenCorpseDetector.seenCorpses().values)

	private fun openCounts(): Map<FrozenCorpseType, Int> =
		tabCorpses?.let(MineshaftCorpseWidget::openCounts)
			?: FrozenCorpseType.countByType(FrozenCorpseDetector.seenCorpses().filterKeys { it !in lootedCorpses }.values)

	/** Any command leaving the client, also another mod's or the player's: the next own command keeps its distance. */
	fun onCommandSent(now: Long) {
		lastCommandSentAt = now
	}

	private fun sendCommand(client: Minecraft, command: String, now: Long): Boolean {
		val connection = client.player?.connection ?: return false
		if (now - lastCommandSentAt < COMMAND_GAP_MS) {
			return false
		}
		connection.sendCommand(command)
		lastCommandSentAt = now
		return true
	}

	private fun chat(text: String) {
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("[Xclipsen] ").withStyle(ChatFormatting.DARK_AQUA)
				.append(Component.literal("Mineshaft AutoWarp: $text").withStyle(ChatFormatting.YELLOW)),
		)
	}

	private fun localPlayerName(): String {
		return Minecraft.getInstance().user.name
	}

	/** Hypixel refuses party commands that follow another command too closely ("Woah slow down"). */
	private const val COMMAND_GAP_MS = 1_000L
	private const val FOREIGN_MINESHAFT_SUMMON_WINDOW_MS = 15_000L
	private const val TAB_INTERVAL_TICKS = 10
}
