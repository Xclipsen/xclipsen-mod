package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.LocationTracker
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory

/**
 * The player's slayer quest as the sidebar and the chat show it. Pure (fed with parsed lines and times), so it is unit
 * tested; [SlayerQuestTracker] feeds it from the game. The sidebar is the truth while it shows a quest block; the chat
 * lines fill the gaps (the block appears a moment after `SLAYER QUEST STARTED!`, and an ended quest shows no block).
 * Counters ([starts], [completes], [failures]) let a consumer notice each event once.
 */
class SlayerQuestState {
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
	/** The tier of the last Revenant quest seen: the one to start again (decision 33). */
	var lastRevenantTier: Int? = null
		private set
	var startedAtMs = 0L
		private set
	var endedAtMs = 0L
		private set
	var end: End? = null
		private set
	var bossSpawnedAtMs = 0L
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
	/** The last slayer chat line understood, for the status command. */
	var lastChat = ""
		private set
	var lastChatMs = 0L
		private set
	private var missingReads = 0
	/** False from an end until a new quest shows (its start line, or the sidebar's grinding or boss block later on). */
	private var questSinceEnd = true

	/** The type of the running quest: the sidebar's, else a fresh start's from the chat (null before its objective line). */
	fun activeType(nowMs: Long): SlayerType? {
		sidebar?.let { return it.type }
		return if (freshStart(nowMs)) chatType else null
	}

	/** Whether a quest runs at all (any type), as far as sidebar and chat tell. */
	fun active(nowMs: Long): Boolean = sidebar != null || freshStart(nowMs)

	/** Whether the player's Revenant quest runs (the boss alive counts; a slain, unclaimed one does not). */
	fun revenantActive(nowMs: Long): Boolean {
		val quest = sidebar
		if (quest != null) return quest.type == SlayerType.REVENANT && quest.phase != SidebarQuest.Phase.SLAIN
		return freshStart(nowMs) && (chatType == null || chatType == SlayerType.REVENANT)
	}

	/** The tier of the running Revenant quest, or null. */
	fun revenantTier(): Int? = sidebar?.takeIf { it.type == SlayerType.REVENANT }?.tier

	private fun freshStart(nowMs: Long): Boolean =
		startedAtMs > 0L && nowMs - startedAtMs <= START_GRACE_MS && (endedAtMs < startedAtMs)

	/** One read of the sidebar; two reads in a row without a quest block clear it (a single empty read is a redraw). */
	fun onSidebar(quest: SidebarQuest?, nowMs: Long) {
		if (quest != null) {
			missingReads = 0
			sidebar = quest
			if (quest.type == SlayerType.REVENANT && quest.tier != null) lastRevenantTier = quest.tier
			// The board lags the chat by about a second: right after an end it may still show the ended quest's block.
			val running = quest.phase == SidebarQuest.Phase.GRINDING || quest.phase == SidebarQuest.Phase.BOSS
			if (running && (endedAtMs == 0L || nowMs - endedAtMs > END_PAIR_MS)) questSinceEnd = true
			return
		}
		if (++missingReads >= MISSING_READS_TO_CLEAR) sidebar = null
	}

	fun onChat(line: SlayerChatLine, text: String, nowMs: Long) {
		lastChat = text.take(MAX_CHAT_TEXT)
		lastChatMs = nowMs
		when (line.kind) {
			SlayerChatLine.Kind.QUEST_STARTED -> {
				startedAtMs = nowMs
				chatType = null
				end = null
				questSinceEnd = true
				starts++
			}
			SlayerChatLine.Kind.OBJECTIVE -> chatType = line.type
			SlayerChatLine.Kind.BOSS_SPAWNED -> bossSpawnedAtMs = nowMs
			SlayerChatLine.Kind.QUEST_COMPLETE -> ended(End.COMPLETE, nowMs)
			SlayerChatLine.Kind.BOSS_SLAIN -> ended(End.SLAIN, nowMs)
			SlayerChatLine.Kind.QUEST_FAILED -> ended(End.FAILED, nowMs)
			SlayerChatLine.Kind.QUEST_CANCELLED -> ended(End.CANCELLED, nowMs)
			SlayerChatLine.Kind.AUTO_SLAYER_BANK -> {
				autoSlayerCoins = line.coins ?: 0.0
				autoSlayerAtMs = nowMs
			}
			SlayerChatLine.Kind.MINIBOSS_SPAWNED, SlayerChatLine.Kind.SLAYER_LEVEL, SlayerChatLine.Kind.KILL_HEAL -> Unit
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

	/** Forgets everything (tests; the tracker keeps its state across world changes: the quest is the server's). */
	fun clear() {
		sidebar = null
		chatType = null
		lastRevenantTier = null
		startedAtMs = 0L
		endedAtMs = 0L
		end = null
		bossSpawnedAtMs = 0L
		autoSlayerCoins = 0.0
		autoSlayerAtMs = 0L
		starts = 0
		completes = 0
		failures = 0
		lastChat = ""
		lastChatMs = 0L
		missingReads = 0
		questSinceEnd = true
	}

	companion object {
		/** A start line counts as a running quest this long before the sidebar shows the block. */
		const val START_GRACE_MS = 5_000L
		/** The sidebar may show an ended quest's block this long after its end line. */
		const val END_PAIR_MS = 2_000L
		const val MISSING_READS_TO_CLEAR = 2
		private const val MAX_CHAT_TEXT = 80
	}
}

/**
 * The game side of [SlayerQuestState]: the sidebar read every [SIDEBAR_INTERVAL_TICKS] on SkyBlock (and in the testmod's
 * dev world), the chat lines as they come. Shared: the Spot Farming bot's Revenant slayer reads it; it keeps its state
 * across world changes (lobby hops keep the quest; the next sidebar read confirms it).
 */
object SlayerQuestTracker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/slayer")
	val state = SlayerQuestState()
	private var ticks = 0L

	fun onTick(client: Minecraft) {
		if (++ticks % SIDEBAR_INTERVAL_TICKS != 0L) return
		if (client.level == null || (!LocationTracker.isOnHypixelSkyBlock && !LocationTracker.isDevOverride)) return
		state.onSidebar(SlayerSidebar.parse(LocationTracker.sidebarLines(client)), System.currentTimeMillis())
	}

	/** A chat line (formatting codes allowed); action-bar lines are not passed in. */
	fun onChat(text: String) {
		val line = SlayerChat.parse(text) ?: return
		state.onChat(line, line.kind.name.lowercase() + (line.name.takeIf(String::isNotEmpty)?.let { " $it" } ?: ""), System.currentTimeMillis())
		LOGGER.debug("[Slayer] chat {}", line)
	}

	/** One line for `/xclipsen dev spotfarm slayer status`. */
	fun statusLine(nowMs: Long = System.currentTimeMillis()): String = buildString {
		val quest = state.sidebar
		append("sidebar=").append(quest?.let { "${it.type.label} ${it.tier?.let(SlayerTiers::roman) ?: "?"} ${it.phase.name.lowercase()}${it.progress?.let { p -> " ${p.toLong()}/${it.total?.toLong() ?: "?"}" } ?: ""}" } ?: "none")
		append(", active=").append(state.active(nowMs))
		append(", last revenant tier=").append(state.lastRevenantTier ?: "none")
		append(", end=").append(state.end?.name?.lowercase() ?: "none")
		if (state.endedAtMs > 0L) append(" ").append((nowMs - state.endedAtMs) / 1000).append(" s ago")
		append(", starts/completes/failures=").append(state.starts).append('/').append(state.completes).append('/').append(state.failures)
		append(", last chat=").append(state.lastChat.ifEmpty { "none" })
		if (state.lastChatMs > 0L) append(" (").append((nowMs - state.lastChatMs) / 1000).append(" s ago)")
	}

	private const val SIDEBAR_INTERVAL_TICKS = 10L
}
