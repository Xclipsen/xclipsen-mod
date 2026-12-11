package de.xclipsen.ircbridge.slayer

import java.util.Random

/**
 * Starting the next Revenant quest (decision 33), as a pure state machine the Spot Farming bot drives every tick; unit
 * tested. First Auto-Slayer gets its chance ([Phase.WAIT_AUTO]: Hypixel checks about 5 s after a kill, also after a
 * failed quest); then the bot stops moving, calls Maddox on the Abiphone (`/call maddox`, once `/call slayer` when that
 * one stays unanswered; the one that worked is kept), follows the answer's `[OPEN MENU]` link (`/cb <id>`, nothing
 * else) and clicks through his menus by item name and lore: `Slayer` → the Revenant Horror item, `Revenant Horror` →
 * the tier, `Confirm` → Confirm. Every step has a timeout; an unexpected screen is the screen policy's business (a
 * failsafe). A refusal (no Abiphone, contact or Cookie Buff, no reception, a locked tier, a purse below the minimum)
 * makes the slayer [Phase.UNAVAILABLE]: the bot farms on, says so once, and tries again after [retryAtMs] when the
 * refusal may pass.
 */
class MaddoxFlow(private val random: Random = Random()) {
	enum class Phase {
		IDLE,
		/** The quest ended: Auto-Slayer may start the next one by itself; the bot farms on meanwhile. */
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

	private var phaseSinceMs = 0L
	/** When the last call went out (-1: none yet); the screen exemption counts from it. */
	private var callAtMs = -1L
	private var triedFallback = false
	private var currentCall = ""
	private var answered = false
	private var ringing = false
	private var clickAtMs = 0L
	private var pendingClick: Action.Click? = null
	private var menuTitle = ""
	private var startsAtBegin = 0
	private var minPurse = 0L
	private var combatRetries = 0

	/** The restart steers the player or a menu now: the bot's breaks, limits and hops wait (decision 35). */
	val busy: Boolean
		get() = phase == Phase.STOPPING || phase == Phase.CALLING || phase == Phase.LINK || phase == Phase.MENU_SLAYER ||
			phase == Phase.MENU_TIER || phase == Phase.MENU_CONFIRM || phase == Phase.WAIT_START

	/** A menu of ours may be open: an abort closes it. */
	val inMenu: Boolean
		get() = phase == Phase.MENU_SLAYER || phase == Phase.MENU_TIER || phase == Phase.MENU_CONFIRM || phase == Phase.WAIT_START || phase == Phase.LINK

	/**
	 * Starts a restart of a [tier] quest: with [waitAuto] Auto-Slayer gets its chance first. [starts] is the quest
	 * tracker's start counter now (a higher one later means a quest started); [minPurse] the coins to keep.
	 */
	fun begin(nowMs: Long, tier: Int, waitAuto: Boolean, starts: Int, minPurse: Long) {
		this.tier = tier.coerceIn(SlayerTiers.MIN, SlayerTiers.MAX)
		this.minPurse = minPurse.coerceAtLeast(0L)
		startsAtBegin = starts
		problem = ""
		cost = null
		triedFallback = false
		combatRetries = 0
		pendingClick = null
		to(if (waitAuto) Phase.WAIT_AUTO else Phase.STOPPING, nowMs, if (waitAuto) "waiting for Auto-Slayer" else "stopping to call Maddox")
	}

	/**
	 * One tick: [standing] while the player stands still, [starts] the tracker's start counter, [purse] the sidebar's
	 * coins (null when unknown). Returns what the bot does now.
	 */
	fun tick(nowMs: Long, standing: Boolean, starts: Int, purse: Double?): Action {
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
				if (since >= AUTO_WAIT_MS) to(Phase.STOPPING, nowMs, "no Auto-Slayer start; calling Maddox")
				Action.None
			}
			Phase.STOPPING -> {
				if (purse != null && purse < RevenantNames.questCost(tier) + minPurse) {
					return unavailable(nowMs, "purse ${purse.toLong()} is below the quest cost ${RevenantNames.questCost(tier)} plus the minimum $minPurse", RETRY_MS, close = false)
				}
				if (!standing && since < STOP_MAX_MS) return Action.None
				call(nowMs, workingCall ?: CALL_MADDOX)
			}
			Phase.CALLING -> {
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
					to(next(phase), nowMs, "clicked ${click.title} slot ${click.slot}")
					return click
				}
				if (since >= MENU_MS) {
					failed(nowMs, "no ${expectedTitle(phase)} menu within ${MENU_MS / 1000} s")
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
			MaddoxTexts.Reply.IN_COMBAT -> if (++combatRetries <= MAX_COMBAT_RETRIES) {
				to(Phase.STOPPING, nowMs, "in combat; calling again")
				Action.None
			} else {
				unavailable(nowMs, "the call is refused in combat", RETRY_MS, close = false)
			}
		}
	}

	/** A chat line's run-command link: followed when it is the menu link (`/cb <id>`) after Maddox answered. */
	fun onLink(command: String, nowMs: Long): Action {
		if (phase != Phase.CALLING || !MaddoxTexts.isMenuCommand(command)) return Action.None
		if (workingCall == null) workingCall = currentCall
		to(Phase.LINK, nowMs, "following the menu link")
		return Action.Command(command.removePrefix("/"))
	}

	/** The open menu titled [title] with its loaded [items]: picks the item to click (after a human gap). */
	fun onMenu(title: String, items: List<MaddoxTexts.MenuItem>, nowMs: Long): Action {
		if (pendingClick != null || items.isEmpty()) return Action.None
		val expected = when (phase) {
			Phase.LINK, Phase.MENU_SLAYER -> MaddoxTexts.SLAYER_TITLE
			Phase.MENU_TIER -> MaddoxTexts.REVENANT_TITLE
			Phase.MENU_CONFIRM -> MaddoxTexts.CONFIRM_TITLE
			else -> return Action.None
		}
		if (title != expected) return Action.None
		if (phase == Phase.LINK) to(Phase.MENU_SLAYER, nowMs, "Slayer menu open")
		menuTitle = title
		val item = when (phase) {
			Phase.MENU_SLAYER -> MaddoxTexts.revenantItem(items) ?: return failed(nowMs, "no Revenant Horror item in the Slayer menu")
			Phase.MENU_TIER -> {
				val tierItem = MaddoxTexts.tierItem(items, tier) ?: return failed(nowMs, "no Revenant Horror ${SlayerTiers.roman(tier)} item")
				MaddoxTexts.tierProblem(tierItem)?.let { return unavailable(nowMs, "Revenant Horror ${SlayerTiers.roman(tier)}: $it", 0L, close = true) }
				val price = MaddoxTexts.cost(tierItem.lore)
				cost = price
				tierItem
			}
			Phase.MENU_CONFIRM -> MaddoxTexts.confirmItem(items) ?: return failed(nowMs, "no Confirm item")
			else -> return Action.None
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
			else -> false
		}
	}

	/** Ends the restart (the bot stopped or the world changed): a menu of ours is closed. */
	fun abort(reason: String, nowMs: Long): Action {
		val close = inMenu
		if (phase != Phase.IDLE) to(Phase.IDLE, nowMs, "aborted: $reason")
		pendingClick = null
		return if (close) Action.Close else Action.None
	}

	/** Bot start: forgets the run's state, the working call too. */
	fun reset() {
		phase = Phase.IDLE
		detail = ""
		problem = ""
		retryAtMs = 0L
		cost = null
		workingCall = null
		callAtMs = -1L
		pendingClick = null
		phaseSinceMs = 0L
	}

	private fun call(nowMs: Long, command: String): Action {
		currentCall = command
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
		const val CALL_MADDOX = "call maddox"
		const val CALL_SLAYER = "call slayer"
		/** Hypixel's Auto-Slayer checks about 5 s after the kill; a second more before the bot calls. */
		const val AUTO_WAIT_MS = 6_000L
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
		/** A refusal that may pass (no pick-up, combat, a low purse) is tried again after this long. */
		const val RETRY_MS = 60_000L
		const val CLICK_GAP_MIN_MS = 250L
		const val CLICK_GAP_SPREAD_MS = 400
		const val MAX_COMBAT_RETRIES = 2
	}
}
