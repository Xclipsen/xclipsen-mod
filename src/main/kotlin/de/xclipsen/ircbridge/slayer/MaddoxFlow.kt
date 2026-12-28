package de.xclipsen.ircbridge.slayer

import java.util.Random

/**
 * Starting the next Revenant quest, as a pure state machine the Mob Killing bot drives every tick; unit
 * tested. First Auto-Slayer gets its chance ([Phase.WAIT_AUTO]: Hypixel checks about 5 s after a kill, also after a
 * failed quest); then the bot stops moving, calls Maddox on the Abiphone (`/call maddox`, once `/call slayer` when that
 * one stays unanswered; the one that worked is kept), follows the answer's `[OPEN MENU]` link (`/cb <id>`, nothing
 * else) and clicks through his menus by item name and lore: `Slayer` → the Revenant Horror item, `Revenant Horror` →
 * the tier, `Confirm` → Confirm. Every step has a timeout; an unexpected screen is the screen policy's business (a
 * failsafe). A refusal (no Abiphone, contact or Cookie Buff, no reception, a locked tier, a purse below the minimum)
 * makes the slayer [Phase.UNAVAILABLE]: the bot goes on without a quest and tries again after [retryAtMs] when the
 * refusal may pass.
 */
internal class MaddoxFlow(private val random: Random = Random()) {
	enum class Phase {
		IDLE,
		/** The quest ended: Auto-Slayer may start the next one by itself; the bot fights on meanwhile. */
		WAIT_AUTO,
		/** The bot releases its keys and waits to stand before it calls. */
		STOPPING,
		CALLING,
		/** The menu link was followed; the `Slayer` menu should open. */
		LINK,
		MENU_SLAYER,
		MENU_TIER,
		MENU_CONFIRM,
		/** Confirm clicked: waiting for `SLAYER QUEST STARTED!`. */
		WAIT_START,
		DONE,
		FAILED,
		UNAVAILABLE,
	}

	sealed interface Action {
		data object None : Action
		/** Send this chat command (without the slash). */
		data class Command(val command: String) : Action
		/** Left-click [slot] of the open menu titled [title]. */
		data class Click(val slot: Int, val title: String) : Action
		/** Close the open menu. */
		data object Close : Action
	}

	var phase = Phase.IDLE
		private set
	var tier = 1
		private set
	/** The last step, for the status command and the log. */
	var detail = ""
		private set
	/** Why the restart failed or is unavailable, else empty. */
	var problem = ""
		private set
	/** When an unavailable restart may be tried again (0: not this run). */
	var retryAtMs = 0L
		private set
	/** The quest cost read from the tier item's lore, once Confirm was clicked. */
	var cost: Double? = null
		private set
	/** `call maddox` or `call slayer`: the call that reached Maddox this run (null before one did). */
	var workingCall: String? = null
		private set

	/** What the tier item says the quest costs. */
	private var price: Double? = null
	private var phaseSinceMs = 0L
	/** When the last call went out (-1: none yet); the screen exemption counts from it. */
	private var callAtMs = -1L
	private var triedFallback = false
	private var currentCall = ""
	private var answered = false
	private var ringing = false
	private var clickAtMs = 0L
	private var pendingClick: Action.Click? = null
	private var startsAtBegin = 0
	private var minPurse = 0L
	private var autoMs = 0L

	/** The menu link's command and when it is followed; none while empty. */
	private var link = ""
	private var linkAtMs = 0L

	/** The restart steers the player or a menu now: the bot's breaks wait. */
	val busy: Boolean
		get() = phase == Phase.STOPPING || phase == Phase.CALLING || phase == Phase.LINK || phase == Phase.MENU_SLAYER ||
			phase == Phase.MENU_TIER || phase == Phase.MENU_CONFIRM || phase == Phase.WAIT_START

	/** A menu of ours may be open: an abort closes it. */
	val inMenu: Boolean
		get() = phase == Phase.MENU_SLAYER || phase == Phase.MENU_TIER || phase == Phase.MENU_CONFIRM || phase == Phase.WAIT_START || phase == Phase.LINK

	/**
	 * Starts a restart of a [tier] quest: Auto-Slayer gets [autoMs] for it first. [starts] is the quest
	 * tracker's start counter now (a higher one later means a quest started); [minPurse] the coins to keep.
	 */
	fun begin(nowMs: Long, tier: Int, autoMs: Long, starts: Int, minPurse: Long) {
		this.tier = tier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX)
		this.minPurse = minPurse.coerceAtLeast(0L)
		startsAtBegin = starts
		problem = ""
		cost = null
		price = null
		triedFallback = false
		link = ""
		pendingClick = null
		this.autoMs = autoMs
		if (autoMs > 0) to(Phase.WAIT_AUTO, nowMs, "waiting for Auto-Slayer") else to(Phase.STOPPING, nowMs, "stopping to call Maddox")
	}

	/**
	 * One tick: [standing] while the player stands still, [starts] the tracker's start counter, [purse] the sidebar's
	 * coins (null when unknown), [mayCommand] false while a command would follow another one too closely. Returns what the
	 * bot does now.
	 */
	fun tick(nowMs: Long, standing: Boolean, starts: Int, purse: Double?, mayCommand: Boolean = true): Action {
		if (starts != startsAtBegin && phase != Phase.IDLE && phase != Phase.DONE) {
			val close = inMenu
			to(Phase.DONE, nowMs, if (phase == Phase.WAIT_AUTO) "Auto-Slayer started the quest" else "quest started")
			return if (close) Action.Close else Action.None
		}
		val since = nowMs - phaseSinceMs
		return when (phase) {
			Phase.IDLE, Phase.DONE, Phase.FAILED -> Action.None
			Phase.UNAVAILABLE -> {
				if (retryAtMs > 0L && nowMs >= retryAtMs) {
					retryAtMs = 0L
					problem = ""
					to(Phase.STOPPING, nowMs, "trying the restart again")
				}
				Action.None
			}
			Phase.WAIT_AUTO -> {
				if (since >= autoMs) to(Phase.STOPPING, nowMs, "no Auto-Slayer start; calling Maddox")
				Action.None
			}
			Phase.STOPPING -> {
				if (purse != null && purse < RevenantNames.questCost(tier) + minPurse) {
					return unavailable(nowMs, "the purse is below the quest cost ${RevenantNames.questCost(tier)} plus the minimum $minPurse", RETRY_MS, close = false)
				}
				if (!mayCommand || !standing && since < STOP_MAX_MS) return Action.None
				call(nowMs, workingCall ?: CALL_MADDOX)
			}
			Phase.CALLING -> {
				if (link.isNotEmpty()) {
					if (nowMs < linkAtMs || !mayCommand) return Action.None
					val command = link
					link = ""
					to(Phase.LINK, nowMs, "following the menu link")
					return Action.Command(command)
				}
				val limit = when {
					answered -> LINK_MS
					ringing -> RING_MS
					else -> CALL_REPLY_MS
				}
				if (since < limit) return Action.None
				if (!answered && !ringing && !triedFallback && currentCall == CALL_MADDOX && workingCall == null) {
					triedFallback = true
					return call(nowMs, CALL_SLAYER)
				}
				unavailable(nowMs, if (answered) "Maddox answered without a menu link" else "no answer to /$currentCall (Abiphone, Maddox contact and Cookie Buff needed)",
					if (answered || ringing) RETRY_MS else 0L, close = false)
			}
			Phase.LINK, Phase.MENU_SLAYER, Phase.MENU_TIER, Phase.MENU_CONFIRM -> {
				val click = pendingClick
				if (click != null) {
					if (nowMs < clickAtMs) return Action.None
					pendingClick = null
					if (phase == Phase.MENU_CONFIRM) cost = price
					to(next(phase), nowMs, "clicked ${click.title} slot ${click.slot}")
					return click
				}
				if (since >= MENU_MS) {
					failed(nowMs, "no ${expectedTitle(phase)} menu with the item wanted within ${MENU_MS / 1000} s")
				} else {
					Action.None
				}
			}
			Phase.WAIT_START -> if (since >= START_MS) failed(nowMs, "no quest start within ${START_MS / 1000} s of Confirm") else Action.None
		}
	}

	/** Maddox's answer lines to our call. */
	fun onReply(reply: MaddoxTexts.Reply, nowMs: Long): Action {
		if (phase != Phase.CALLING) return Action.None
		return when (reply) {
			MaddoxTexts.Reply.RINGING -> {
				ringing = true
				phaseSinceMs = nowMs
				Action.None
			}
			MaddoxTexts.Reply.ANSWER -> {
				answered = true
				phaseSinceMs = nowMs
				if (workingCall == null) workingCall = currentCall
				detail = "Maddox answered /$currentCall"
				Action.None
			}
			MaddoxTexts.Reply.NO_ANSWER -> unavailable(nowMs, "Maddox did not pick up", RETRY_MS, close = false)
			MaddoxTexts.Reply.NO_RECEPTION -> unavailable(nowMs, "no Abiphone reception here", 0L, close = false)
			MaddoxTexts.Reply.TOO_LATE -> unavailable(nowMs, "the menu link expired", RETRY_MS, close = false)
			MaddoxTexts.Reply.IN_COMBAT -> unavailable(nowMs, "the call is refused in combat", COMBAT_RETRY_MS, close = false)
		}
	}

	/** A chat line's run-command link: followed, after a human gap, when it is the menu link (`/cb <id>`) of our call. Whether it is. */
	fun onLink(command: String, nowMs: Long): Boolean {
		if (phase != Phase.CALLING || link.isNotEmpty() || !MaddoxTexts.isMenuCommand(command)) return false
		if (workingCall == null) workingCall = currentCall
		link = command.removePrefix("/")
		linkAtMs = nowMs + LINK_GAP_MIN_MS + random.nextInt(CLICK_GAP_SPREAD_MS + 1)
		detail = "menu link of /$currentCall"
		return true
	}

	/** Whether the menu titled [title] is the one whose items decide the next click ([onMenu]). */
	fun reads(title: String): Boolean = pendingClick == null && inMenu && phase != Phase.WAIT_START && title == expectedTitle(phase)

	/**
	 * The open menu titled [title] with its loaded [items]: picks the item to click (after a human gap). While the item is not
	 * there the menu may still be loading, so only the time limit ends the wait.
	 */
	fun onMenu(title: String, items: List<MaddoxTexts.MenuItem>, nowMs: Long): Action {
		if (items.isEmpty() || !reads(title)) return Action.None
		if (phase == Phase.LINK) to(Phase.MENU_SLAYER, nowMs, "Slayer menu open")
		val item = when (phase) {
			Phase.MENU_SLAYER -> MaddoxTexts.revenantItem(items)
			Phase.MENU_TIER -> MaddoxTexts.tierItem(items, tier)?.also { tierItem ->
				MaddoxTexts.tierProblem(tierItem)?.let { problem ->
					return unavailable(nowMs, "Revenant Horror ${SlayerTiers.roman(tier)}: $problem", if (MaddoxTexts.isLocked(tierItem)) 0L else RETRY_MS, close = true)
				}
				price = MaddoxTexts.cost(tierItem.lore)
			}
			else -> MaddoxTexts.confirmItem(items)
		}
		if (item == null) {
			detail = "looking for the item in the $title menu"
			return Action.None
		}
		pendingClick = Action.Click(item.slot, title)
		clickAtMs = nowMs + CLICK_GAP_MIN_MS + random.nextInt(CLICK_GAP_SPREAD_MS + 1)
		detail = "clicking ${item.name} in $title"
		return Action.None
	}

	/** Whether a server menu titled [title] is the one this restart expects now (the screen policy's exemption). */
	fun acceptsScreen(title: String, nowMs: Long): Boolean {
		if (callAtMs < 0L || nowMs - callAtMs > ACCEPT_WINDOW_MS) return false
		return when (phase) {
			Phase.LINK, Phase.MENU_SLAYER -> title == MaddoxTexts.SLAYER_TITLE
			// Right after a click the previous menu is still open until the next one arrives.
			Phase.MENU_TIER -> title == MaddoxTexts.REVENANT_TITLE || title == MaddoxTexts.SLAYER_TITLE
			Phase.MENU_CONFIRM -> title == MaddoxTexts.CONFIRM_TITLE || title == MaddoxTexts.REVENANT_TITLE
			Phase.WAIT_START -> title == MaddoxTexts.CONFIRM_TITLE
			// What was asked for before the call ended may come late; it is only closed.
			Phase.DONE, Phase.FAILED, Phase.UNAVAILABLE -> nowMs - phaseSinceMs <= LATE_MS && title in TITLES
			else -> false
		}
	}

	/** Breaks a call off for [why]; a menu of ours is closed. */
	fun hangUp(why: String, nowMs: Long): Action = if (busy) failed(nowMs, why) else Action.None

	/** Ends the restart (the bot stopped or the world changed): a menu of ours is closed. */
	fun abort(reason: String, nowMs: Long): Action {
		val close = inMenu
		if (phase != Phase.IDLE) to(Phase.IDLE, nowMs, "aborted: $reason")
		pendingClick = null
		return if (close) Action.Close else Action.None
	}

	private fun call(nowMs: Long, command: String): Action {
		currentCall = command
		link = ""
		answered = false
		ringing = false
		callAtMs = nowMs
		to(Phase.CALLING, nowMs, "/$command")
		return Action.Command(command)
	}

	private fun unavailable(nowMs: Long, why: String, retryMs: Long, close: Boolean): Action {
		val wasInMenu = inMenu
		problem = why
		retryAtMs = if (retryMs > 0L) nowMs + retryMs else 0L
		pendingClick = null
		to(Phase.UNAVAILABLE, nowMs, why)
		return if (close || wasInMenu) Action.Close else Action.None
	}

	private fun failed(nowMs: Long, why: String): Action {
		val close = inMenu
		problem = why
		pendingClick = null
		to(Phase.FAILED, nowMs, why)
		return if (close) Action.Close else Action.None
	}

	private fun to(next: Phase, nowMs: Long, why: String) {
		phase = next
		phaseSinceMs = nowMs
		detail = why
	}

	private fun next(phase: Phase): Phase = when (phase) {
		Phase.LINK, Phase.MENU_SLAYER -> Phase.MENU_TIER
		Phase.MENU_TIER -> Phase.MENU_CONFIRM
		Phase.MENU_CONFIRM -> Phase.WAIT_START
		else -> phase
	}

	private fun expectedTitle(phase: Phase): String = when (phase) {
		Phase.LINK, Phase.MENU_SLAYER -> MaddoxTexts.SLAYER_TITLE
		Phase.MENU_TIER -> MaddoxTexts.REVENANT_TITLE
		else -> MaddoxTexts.CONFIRM_TITLE
	}

	companion object {
		/** The most coins the purse can be told to keep. */
		const val MOST_MIN_PURSE = 10_000_000
		const val CALL_MADDOX = "call maddox"
		const val CALL_SLAYER = "call slayer"
		/** Hypixel's Auto-Slayer checks about 5 s after the kill; a second more before the bot calls. */
		const val AUTO_WAIT_MS = 6_000L
		/** Where nothing speaks for Auto-Slayer: a quest it started all the same shows in the sidebar by then. */
		const val LOOK_MS = 3_000L
		/** Where it has paid for a quest in this run: only given up on when the next one does not come at all. */
		const val AUTO_ON_WAIT_MS = 30_000L
		/** The bot stands still before it calls, or calls anyway after this long. */
		const val STOP_MAX_MS = 3_000L
		/** No line at all after the call: the fallback call, then unavailable. */
		const val CALL_REPLY_MS = 4_000L
		const val RING_MS = 8_000L
		/** The menu link comes with the answer. */
		const val LINK_MS = 3_000L
		/** Each menu opens within this time of the step before it. */
		const val MENU_MS = 4_000L
		const val START_MS = 5_000L
		/** The screen policy accepts the menus this long after the call, never later. */
		const val ACCEPT_WINDOW_MS = 30_000L
		/** A menu that was asked for before the call ended may come so much later. */
		const val LATE_MS = 5_000L
		val TITLES = setOf(MaddoxTexts.SLAYER_TITLE, MaddoxTexts.REVENANT_TITLE, MaddoxTexts.CONFIRM_TITLE)
		/** A refusal that may pass (no pick-up, a low purse) is tried again after this long. */
		const val RETRY_MS = 60_000L
		const val COMBAT_RETRY_MS = 10_000L
		const val LINK_GAP_MIN_MS = 400L
		const val CLICK_GAP_MIN_MS = 250L
		const val CLICK_GAP_SPREAD_MS = 400
	}
}
