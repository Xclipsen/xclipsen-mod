package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import net.minecraft.client.gui.screens.Screen
import kotlin.random.Random
import kotlin.random.nextInt

/** What a [MenuWalk] does next in the open menu. */
internal sealed interface MenuStep {
	/**
	 * Click [item], one of the items the step was given. [opens]: it opens the next menu or page, so it is clicked again
	 * when none came (a lost click). Else it does something in this menu (a toggle, an exchange) and is never clicked
	 * again before its slot has shown something else. After a click the slot is empty until the server answers.
	 */
	data class Click(val item: MenuItem, val opens: Boolean) : MenuStep

	/** The way is done, or the menu is read: close it. */
	data object Done : MenuStep

	/** The content is not there yet, or a click has not shown yet. */
	data object Wait : MenuStep

	/** This menu leads nowhere; [reason] is a sentence for chat. */
	data class Fail(val reason: String) : MenuStep
}

/**
 * One way through SkyBlock menus, with ordinary clicks and human pauses: sends [command] (or, with null, waits for the
 * menu of an NPC the caller has just clicked), asks [step] in every menu [isOwn] knows by its title, clicks what it says,
 * and closes the menu at the end. [step] is pure: title, the items of the chest's own slots, and the names clicked so far
 * without opening anything. Anything unexpected ends the walk with a [Failure]: a time limit, or at once the player closing
 * a menu or opening another screen. Only a menu the server itself closed may be gone for a moment, until its next one comes
 * ([MenuCloses] tells the two apart).
 *
 * One walk per way. The owner calls [tick] every client tick, also after the end: a menu that comes late is still closed.
 * [onDone] runs once, with null or the failure, after the menu was closed; not after [cancel]. A walk that follows
 * another takes over closing its late menu ([previous]). A bot passes [expects] to
 * [BotScreenPolicy.stopCause] (`docs/bot-safety.md`).
 */
internal class MenuWalk(
	/** Names the first menu in the reasons: "the Quest Log". */
	private val label: String,
	private val command: String?,
	private val isOwn: (title: String) -> Boolean,
	private val step: (title: String, items: List<MenuItem>, clicked: Set<String>) -> MenuStep,
	private val options: Options = Options(),
	private val world: MenuWorld = ClientMenuWorld,
	private val random: Random = Random,
	/** The owner's last walk: ended if it still runs, and a menu of it that comes late is closed by this one. */
	previous: MenuWalk? = null,
	private val onDone: (Failure?) -> Unit,
) {
	/** Times in client ticks. */
	class Options(
		/** From the command (or the start, without one) to the first menu. */
		val openTicks: Int = 100,
		/** The whole walk, the wait for the command included. */
		val totalTicks: Int = 200,
		/** Clicks that open a menu or a page, in the whole walk, repeated ones included. */
		val openClicks: Int = 4,
		/** The pause after a menu, a page or its content arrived. */
		val menuPause: IntRange = 5..10,
		/** The pause after a click. */
		val clickPause: IntRange = 5..10,
		/** The player's screens before the first menu (chat, still open) only delay the walk, instead of ending it. */
		val waitsForScreens: Boolean = false,
	)

	enum class Cause {
		/** The command never went out: a screen stayed open. */
		NOT_ASKED,
		NOT_OPENED,
		/** The player closed the menu or opened another screen, or the server closed it for good. */
		CLOSED,
		/** A click that opens a menu or page brought none, or [Options.openClicks] ran out. */
		NOT_ANSWERED,
		TOO_LONG,
		/** [MenuStep.Fail], or a click the game refused. */
		STEP,
	}

	/** Why a walk failed; [reason] is a sentence for chat. */
	class Failure(val cause: Cause, val reason: String)

	private enum class Phase { SEND, MENU, ENDED }

	/** One menu, or one page of it. */
	private data class Page(val id: Int, val title: String)

	private var phase = if (command == null) Phase.MENU else Phase.SEND
	private var ticks = 0
	/** Ticks until the walk acts again. */
	private var pause = 0
	private var openTicks = 0
	private var goneTicks = 0
	/** Ticks left in which a menu that comes late is closed; [isLate] knows it by its title. */
	private var lateTicks = 0
	private var isLate = isOwn

	init {
		if (previous != null) {
			previous.cancel()
			lateTicks = previous.lateTicks
			isLate = previous.isLate
			previous.lateTicks = 0
		}
	}

	/** [MenuWorld.closes] as of the last tick: one more is the player's. */
	private var closes = world.closes
	private var page: Page? = null
	/** The page and its number of items the walk last paused for: a change is a new menu or new content. */
	private var pausedFor: Pair<Page?, Int>? = null
	private var openClicks = 0
	/** An opening click went out and no other menu or page has come yet; its tick and item. */
	private var unanswered = false
	private var openTick = 0
	private var openName = ""
	/** By slot, the items of this page clicked without opening anything, as they looked then ([forgetChanged]). */
	private val pressed = HashMap<Int, MenuItem>()
	private val pressedNames = LinkedHashSet<String>()

	val isRunning: Boolean get() = phase != Phase.ENDED

	/** The walk's menu as last seen, also after the end: what a walk that only reads wanted. */
	var lastMenu: OpenMenu? = null
		private set

	/** Names of the items clicked without opening anything, in order. */
	val clicked: Set<String> get() = pressedNames

	fun tick(now: Long = System.currentTimeMillis()) {
		val closedLate = closeLate()
		if (!isRunning) return
		if (++ticks > options.totalTicks) return fail(limitCause())
		if (closedLate) {
			pause = random.nextInt(options.clickPause)
			return
		}
		val menu = ownMenu()
		if (phase == Phase.MENU) {
			if (interrupted(menu)) return fail(Cause.CLOSED)
			if (menu != null) look(menu)
		}
		if (pause > 0) {
			pause--
			return
		}
		if (command != null && phase == Phase.SEND) send(command, now) else if (menu == null) noMenu() else walk(menu)
	}

	/** Ends the walk without [onDone]; closes its menu, also one that is still on its way. */
	fun cancel() {
		if (isRunning) leave()
	}

	/** Whether [screen] is the menu this walk asked for: a bot keeps running with it, every other server menu is a failsafe. */
	fun expects(screen: Screen?): Boolean =
		screen != null && BotScreenPolicy.isServerMenu(screen) && expects(ClientMenuWorld.title(screen))

	/** Only from the walk's command (or start, without one) to its end, and while a menu that comes late is still closed. */
	fun expects(title: String): Boolean = (phase == Phase.MENU && isOwn(title)) || (lateTicks > 0 && isLate(title))

	fun statusText(): String = "${phase.name.lowercase()}:${ticks}t"

	private fun send(command: String, now: Long) {
		// Any screen now is the player's, also a menu the walk would know: they close it.
		if (world.screenOpen || !world.maySend(command, now)) return
		world.send(command, now)
		phase = Phase.MENU
		closes = world.closes
	}

	/** Whether the player closed a screen since the last tick, or has one of their own (or a foreign menu) open. */
	private fun interrupted(menu: OpenMenu?): Boolean {
		val closed = world.closes != closes
		closes = world.closes
		if (options.waitsForScreens && lastMenu == null) return false
		return closed || (menu == null && world.screenOpen)
	}

	/** Every tick, also in a pause: which page is open, and what has changed on it. */
	private fun look(menu: OpenMenu) {
		goneTicks = 0
		lastMenu = menu
		val current = Page(menu.id, menu.title)
		if (current == page) return forgetChanged(menu)
		page = current
		unanswered = false
		pressed.clear()
	}

	/**
	 * Drops a clicked item once its slot shows something else: the server has answered. The client itself moves a clicked
	 * item to the cursor before any answer, which leaves the slot empty or, with one still on the cursor, puts that one
	 * there; neither counts.
	 */
	private fun forgetChanged(menu: OpenMenu) {
		if (pressed.isEmpty()) return
		val changed = menu.items.filter { shown ->
			val look = pressed[shown.index]
			look != null && look != shown && pressed.values.none { it.name == shown.name && it.lore == shown.lore }
		}
		changed.forEach { pressed.remove(it.index) }
	}

	private fun walk(menu: OpenMenu) {
		// No click on the tick a menu, a page or its content arrives.
		val content = page to menu.items.size
		if (content != pausedFor) {
			pausedFor = content
			pause = random.nextInt(options.menuPause)
			return
		}
		when (val next = step(menu.title, menu.items, clicked)) {
			MenuStep.Wait -> Unit
			MenuStep.Done -> end(null)
			is MenuStep.Fail -> end(Failure(Cause.STEP, next.reason))
			is MenuStep.Click -> click(menu, next)
		}
	}

	private fun noMenu() {
		if (lastMenu == null) {
			if (++openTicks > options.openTicks) fail(Cause.NOT_OPENED)
			return
		}
		// The server closed it; between two of its menus there may be none for a moment.
		if (++goneTicks > GONE_TICKS) fail(Cause.CLOSED)
	}

	private fun click(menu: OpenMenu, step: MenuStep.Click) {
		val item = step.item
		if (step.opens) {
			if (unanswered && ticks - openTick < RETRY_TICKS) return
		} else if (item.index in pressed) {
			// Not answered yet, whatever the client shows there meanwhile.
			return
		}
		// Read once more right before the click: only an item that is there now, in this menu's own slots.
		val fresh = world.menu() ?: return
		if (fresh.id != menu.id || fresh.title != menu.title || item !in fresh.items) return
		if (step.opens) {
			if (++openClicks > options.openClicks) return fail(Cause.NOT_ANSWERED)
			unanswered = true
			openTick = ticks
			openName = item.name
		}
		if (!world.click(menu.id, item.index)) return end(Failure(Cause.STEP, "the menu could not be clicked"))
		if (!step.opens) {
			pressed[item.index] = item
			pressedNames += item.name
		}
		pause = random.nextInt(options.clickPause)
	}

	private fun limitCause(): Cause = when {
		phase == Phase.SEND -> Cause.NOT_ASKED
		lastMenu == null -> Cause.NOT_OPENED
		unanswered -> Cause.NOT_ANSWERED
		else -> Cause.TOO_LONG
	}

	private fun reason(cause: Cause): String = when (cause) {
		Cause.NOT_ASKED -> "close the open menu first"
		Cause.NOT_OPENED -> "$label did not open"
		Cause.CLOSED -> if (lastMenu == null) "another screen opened before $label" else "$label was closed"
		Cause.NOT_ANSWERED -> if (unanswered) "the click on \"$openName\" opened nothing" else "$label took too many clicks"
		Cause.TOO_LONG, Cause.STEP -> "$label took too long"
	}

	private fun fail(cause: Cause) = end(Failure(cause, reason(cause)))

	private fun end(failure: Failure?) {
		leave()
		onDone(failure)
	}

	private fun leave() {
		val asked = phase == Phase.MENU
		phase = Phase.ENDED
		if (!asked) return
		val menu = ownMenu()
		if (menu != null) world.close()
		// The menu of the command, or of the last opening click, is still on its way.
		val coming = if (menu == null) unanswered || lastMenu == null else unanswered && Page(menu.id, menu.title) == page
		lateTicks = if (coming) LATE_TICKS else 0
		isLate = isOwn
	}

	/** Closes a menu that comes late for an ended walk; once this walk has asked for one, a menu it knows is its answer. */
	private fun closeLate(): Boolean {
		if (lateTicks == 0) return false
		lateTicks--
		val menu = world.menu() ?: return false
		if (!isLate(menu.title) || (phase == Phase.MENU && isOwn(menu.title))) return false
		world.close()
		closes = world.closes
		lateTicks = 0
		return true
	}

	private fun ownMenu(): OpenMenu? = world.menu()?.takeIf { isOwn(it.title) }

	private companion object {
		/** Ticks after the server closed the walk's menu until no next one is expected any more. */
		const val GONE_TICKS = 10
		/** Ticks an opening click waits for its menu or page before it is clicked again. */
		const val RETRY_TICKS = 20
		/** Ticks after the end in which a menu that comes late is closed. */
		const val LATE_TICKS = 60
	}
}
