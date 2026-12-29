package de.xclipsen.ircbridge.slayer

import java.util.Locale

/**
 * The player's slayer quest as the sidebar and the chat show it. Pure: fed with parsed lines and times. The sidebar is the
 * truth while it shows a quest block; the chat lines fill the gaps (the block appears a moment after `SLAYER QUEST
 * STARTED!`, and an ended quest shows no block). Counters ([starts], [completes], [failures]) let a consumer notice each
 * event once.
 */
internal class SlayerQuestState {
	enum class End {
		/** `SLAYER QUEST COMPLETE!`: Auto-Slayer claimed the XP and may start the next quest. */
		COMPLETE,
		/** `NICE! SLAYER BOSS SLAIN!`: killed, the XP waits at Maddox. */
		SLAIN,
		FAILED,
		CANCELLED,
	}

	var sidebar: SidebarQuest? = null
		private set
	/** The type the last `» Slay … worth of Zombies.` line named (the sidebar may lag behind it). */
	var chatType: SlayerType? = null
		private set
	/** The tier of the last Revenant quest seen: the one to start again. */
	var lastRevenantTier: Int? = null
		private set
	var startedAtMs = 0L
		private set
	var endedAtMs = 0L
		private set
	var end: End? = null
		private set
	/** Coins Auto-Slayer last took from the bank, and when. */
	var autoSlayerCoins = 0.0
		private set
	var autoSlayerAtMs = 0L
		private set
	var starts = 0
		private set
	var completes = 0
		private set
	var failures = 0
		private set
	/** [starts] when the last quest ended: one more by now is the next quest. */
	var startsAtEnd = 0
		private set
	private var missingReads = 0
	/** False from an end until a new quest shows (its start line, or the sidebar's grinding or boss block later on). */
	private var questSinceEnd = true

	/** The type of the running quest: the sidebar's, else a fresh start's from the chat (null before its objective line). */
	fun activeType(nowMs: Long): SlayerType? {
		sidebar?.let { return it.type }
		return if (freshStart(nowMs)) chatType else null
	}

	/** Whether a quest of any type runs, as far as sidebar and chat tell; one whose boss is slain is over. */
	fun isRunning(nowMs: Long): Boolean = sidebar?.let { it.phase != SidebarQuest.Phase.SLAIN } ?: freshStart(nowMs)

	/** Whether the player's Revenant quest runs (the boss alive counts; a slain, unclaimed one does not). */
	fun revenantActive(nowMs: Long): Boolean {
		val quest = sidebar
		if (quest != null) return quest.type == SlayerType.REVENANT && quest.phase != SidebarQuest.Phase.SLAIN
		return freshStart(nowMs) && (chatType == null || chatType == SlayerType.REVENANT)
	}

	/** The tier of the running Revenant quest, or null. */
	fun revenantTier(): Int? = sidebar?.takeIf { it.type == SlayerType.REVENANT }?.tier

	private fun freshStart(nowMs: Long): Boolean =
		startedAtMs > 0L && nowMs - startedAtMs <= START_GRACE_MS && questSinceEnd

	/** One read of the sidebar; two reads in a row without a quest block clear it (a single empty read is a redraw). */
	fun onSidebar(quest: SidebarQuest?, nowMs: Long) {
		if (quest != null) {
			missingReads = 0
			sidebar = quest
			if (quest.type == SlayerType.REVENANT && quest.tier != null) lastRevenantTier = quest.tier
			// The board lags the chat by about a second: right after an end it may still show the ended quest's block.
			val running = quest.phase == SidebarQuest.Phase.GRINDING || quest.phase == SidebarQuest.Phase.BOSS
			if (running && !questSinceEnd && nowMs - endedAtMs > END_PAIR_MS) {
				questSinceEnd = true
				// Auto-Slayer may start one without a line in chat; a boss would still be the old quest's.
				if (quest.phase == SidebarQuest.Phase.GRINDING) starts++
			}
			return
		}
		if (++missingReads >= MISSING_READS_TO_CLEAR) sidebar = null
	}

	fun onChat(line: SlayerChatLine, nowMs: Long) {
		when (line.kind) {
			SlayerChatLine.Kind.QUEST_STARTED -> {
				startedAtMs = nowMs
				chatType = null
				end = null
				questSinceEnd = true
				starts++
			}
			SlayerChatLine.Kind.OBJECTIVE -> chatType = line.type
			SlayerChatLine.Kind.QUEST_COMPLETE -> ended(End.COMPLETE, nowMs)
			SlayerChatLine.Kind.BOSS_SLAIN -> ended(End.SLAIN, nowMs)
			SlayerChatLine.Kind.QUEST_FAILED -> ended(End.FAILED, nowMs)
			SlayerChatLine.Kind.QUEST_CANCELLED -> ended(End.CANCELLED, nowMs)
			SlayerChatLine.Kind.AUTO_SLAYER_BANK -> {
				autoSlayerCoins = line.coins ?: 0.0
				autoSlayerAtMs = nowMs
			}
			SlayerChatLine.Kind.BOSS_SPAWNED, SlayerChatLine.Kind.MINIBOSS_SPAWNED -> Unit
		}
	}

	private fun ended(kind: End, nowMs: Long) {
		// One end per quest: a second end line of the same quest ("» Talk to Maddox …" after "NICE! SLAYER BOSS SLAIN!",
		// a `SLAYER QUEST COMPLETE!` with it or when Maddox takes the XP) is no new end. COMPLETE still wins over SLAIN.
		if (!questSinceEnd) {
			if (kind == End.COMPLETE && end == End.SLAIN) end = End.COMPLETE
			return
		}
		questSinceEnd = false
		startsAtEnd = starts
		val type = sidebar?.type ?: chatType
		if (type == SlayerType.REVENANT || type == null) sidebar?.tier?.let { lastRevenantTier = it }
		end = kind
		endedAtMs = nowMs
		when (kind) {
			End.COMPLETE, End.SLAIN -> completes++
			End.FAILED -> failures++
			End.CANCELLED -> Unit
		}
		// The sidebar block goes with the quest; until it does, the next reads keep the ended quest's lines.
		sidebar = null
		missingReads = 0
	}

	/** For the status command and the HUD: "T4 1,234/5,000 XP", "T4 boss". */
	fun describe(): String? = sidebar?.let { quest ->
		val tier = quest.tier?.let { "T$it" } ?: quest.type.label
		when (quest.phase) {
			SidebarQuest.Phase.GRINDING -> if (quest.progress == null || quest.total == null) tier else String.format(Locale.ROOT, "%s %,d/%,d XP", tier, quest.progress.toLong(), quest.total.toLong())
			SidebarQuest.Phase.BOSS -> "$tier boss"
			SidebarQuest.Phase.SLAIN -> "$tier slain"
			SidebarQuest.Phase.UNKNOWN -> tier
		}
	}

	companion object {
		/** A start line counts as a running quest this long before the sidebar shows the block. */
		const val START_GRACE_MS = 5_000L
		/** The sidebar may show an ended quest's block this long after its end line. */
		const val END_PAIR_MS = 2_000L
		const val MISSING_READS_TO_CLEAR = 2
	}
}
