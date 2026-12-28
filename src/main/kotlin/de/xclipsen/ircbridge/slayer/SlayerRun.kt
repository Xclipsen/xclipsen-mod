package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.loot.BalanceLines
import java.util.Random

/**
 * The Revenant slayer of one run of the Mob Killing bot: the quest, whose the slayer mobs around are, what no ability hurts, and
 * when the next quest is started ([MaddoxFlow]). Pure; [de.xclipsen.ircbridge.mobkill.MobSlayer] shows it the game and carries out
 * its orders. [tier] is that of a fresh quest; afterwards the one that just ended comes again.
 */
internal class SlayerRun(private val tier: Int, private val minPurse: Long, random: Random = Random()) {
	val quest = SlayerQuestState()
	val flow = MaddoxFlow(random)
	private val attribution = RevenantAttribution()
	private var ownMinis: Set<Int> = emptySet()
	private var purse: Double? = null
	private var seenCompletes = 0
	private var seenFailures = 0
	private var seenAutoSlayerMs = 0L
	private var isBooked = true
	private var idleSinceMs = -1L
	private var owed = 0.0

	/** Quests lost in a row. */
	var losses = 0
		private set

	/** Why the bot must stop, or null. */
	var stopReason: String? = null
		private set

	val ownBoss: RevenantAttribution.Mob? get() = attribution.last.ownBoss
	val ownMiniCount: Int get() = ownMinis.size
	val foreignCount: Int get() = attribution.last.foreign.size

	/** The own boss's tier by its name, or else by the quest; null without a boss. */
	val bossTier: Int? get() = ownBoss?.let { RevenantNames.bossTier(it.name) ?: quest.revenantTier() }

	/** The own T5 boss lives: no ability hurts it, so the mana is saved and the left click has to do. */
	val isMeleeOnly: Boolean get() = bossTier == SlayerTiers.MAX

	/** Breaks wait: the own boss lives, or the next quest is being started. */
	val waits: Boolean get() = ownBoss != null || flow.busy

	/** Another slayer's quest runs. It is never cancelled: the run does without this one. */
	fun otherQuest(nowMs: Long): SlayerType? = quest.activeType(nowMs)?.takeIf { it != SlayerType.REVENANT }

	fun isOwn(id: Int): Boolean = id == ownBoss?.id || id in ownMinis

	/** Somebody else's boss or miniboss, or one that nobody knows whose it is. */
	fun isForeign(id: Int): Boolean = id in attribution.last.foreign

	fun onSidebar(lines: List<String>, nowMs: Long) {
		quest.onSidebar(SlayerSidebar.parse(lines), nowMs)
		purse = BalanceLines.purse(lines)
	}

	/** The slayer mobs of a scan around the player [name] at ([x], [y], [z]). */
	fun onScan(mobs: List<RevenantAttribution.Mob>, name: String, x: Double, y: Double, z: Double, tick: Long, nowMs: Long) {
		ownMinis = attribution.update(mobs, name, x, y, z, quest.revenantActive(nowMs), tick, nowMs).ownMinis.mapTo(HashSet()) { it.id }
	}

	/** A line of the server's chat: the quest's, or Maddox's answer. */
	fun onChat(text: String, nowMs: Long): MaddoxFlow.Action {
		SlayerChat.parse(text)?.let { line ->
			quest.onChat(line, nowMs)
			if (line.kind == SlayerChatLine.Kind.MINIBOSS_SPAWNED) attribution.onMinibossChat(nowMs)
		}
		return MaddoxTexts.reply(text)?.let { flow.onReply(it, nowMs) } ?: MaddoxFlow.Action.None
	}

	/** One tick. No call begins unless the bot [mayStart] one: it has nothing more urgent to do than to stand there. */
	fun tick(nowMs: Long, mayStart: Boolean, standing: Boolean, mayCommand: Boolean): MaddoxFlow.Action {
		noteEnds(nowMs)
		if (stopReason != null) return MaddoxFlow.Action.None
		if (quest.autoSlayerAtMs != seenAutoSlayerMs) {
			seenAutoSlayerMs = quest.autoSlayerAtMs
			owed += quest.autoSlayerCoins
		}
		startWhenIdle(nowMs, mayStart)
		if (!flow.busy && !mayStart) return MaddoxFlow.Action.None
		val action = flow.tick(nowMs, standing, quest.starts, purse, mayCommand)
		if (flow.phase == MaddoxFlow.Phase.DONE && !isBooked) {
			isBooked = true
			owed += flow.cost ?: 0.0
		}
		return action
	}

	/** The coins quests have cost since the last call. */
	fun takeCosts(): Double = owed.also { owed = 0.0 }

	private fun noteEnds(nowMs: Long) {
		// Maddox takes the XP of a quest that ended before: his menu comes all the same.
		val isCalling = flow.busy
		if (quest.completes != seenCompletes) {
			seenCompletes = quest.completes
			losses = 0
			if (!isCalling) begin(nowMs, autoMs(), quest.startsAtEnd)
		}
		if (quest.failures != seenFailures) {
			seenFailures = quest.failures
			if (++losses >= MAX_LOSSES) stopReason = "$MAX_LOSSES slayer quests lost in a row" else if (!isCalling) begin(nowMs, autoMs(), quest.startsAtEnd)
		}
	}

	/** Without a quest one is started once the sidebar had the time to show it, and again a while after that failed. */
	private fun startWhenIdle(nowMs: Long, mayStart: Boolean) {
		if (quest.isRunning(nowMs) || flow.busy || flow.phase == MaddoxFlow.Phase.WAIT_AUTO || flow.phase == MaddoxFlow.Phase.UNAVAILABLE) {
			idleSinceMs = -1L
			return
		}
		if (idleSinceMs < 0) idleSinceMs = nowMs
		if (!mayStart || nowMs - idleSinceMs < if (flow.phase == MaddoxFlow.Phase.IDLE) SETTLE_MS else RETRY_MS) return
		idleSinceMs = -1L
		begin(nowMs, autoMs = 0L, quest.starts)
	}

	/** How long Auto-Slayer has for the next quest. Hypixel does not say whether it is on: with it a quest completes, without it the XP waits at Maddox. */
	private fun autoMs(): Long =
		if (quest.end != SlayerQuestState.End.COMPLETE) MaddoxFlow.LOOK_MS else if (quest.autoSlayerAtMs > 0) MaddoxFlow.AUTO_ON_WAIT_MS else MaddoxFlow.AUTO_WAIT_MS

	private fun begin(nowMs: Long, autoMs: Long, starts: Int) {
		flow.begin(nowMs, quest.lastRevenantTier ?: tier, autoMs, starts, minPurse)
		isBooked = false
	}

	companion object {
		const val MAX_LOSSES = 2
		const val SETTLE_MS = 3_000L
		const val RETRY_MS = 30_000L
	}
}
