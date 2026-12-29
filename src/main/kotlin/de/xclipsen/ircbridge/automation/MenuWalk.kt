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
	 * again before the menu shows the item changed.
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
 * [onDone] runs once, with null or the failure, after the menu was closed; not after [cancel]. A bot passes [expects] to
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

	/** A change is a new menu, a new page or new content, which gets a pause before its first click. */
	private data class Key(val id: Int, val title: String, val items: Int)

	private var phase = if (command == null) Phase.MENU else Phase.SEND
	private var ticks = 0
	/** Ticks until the walk acts again. */
	private var pause = 0
	private var openTicks = 0
	private var goneTicks = 0
	/** [MenuWorld.closes] as of the last tick: one more is the player's. */
	private var closes = world.closes
	private var key: Key? = null
	private var openClicks = 0
	/** The menu of the last opening click, its tick and item: no second one until the menu changes or [RETRY_TICKS] pass. */
	private var openKey: Key? = null
	private var openTick = 0
	private var openName = ""
	/** The last item clicked without opening anything, as it looked then. */
	private var pressed: MenuItem? = null
	private var lateTicks = 0
	private val pressedNames = LinkedHashSet<String>()

	val isRunning: Boolean get() = phase != Phase.ENDED

	/** The walk's menu as last seen, also after the end: what a walk that only reads wanted. */
	var lastMenu: OpenMenu? = null
		private set

	/** Names of the items clicked without opening anything, in order. */
	val clicked: Set<String> get() = pressedNames

	/** An opening click went out and its menu or page has not come yet. */
	private val unanswered: Boolean get() = key != null && key == openKey

	fun tick(now: Long = System.currentTimeMillis()) {
		if (phase == Phase.ENDED) {
			if (lateTicks > 0) {
				lateTicks--
				if (closeOwn()) lateTicks = 0
			}
			return
		}
		if (++ticks > options.totalTicks) return fail(limitCause())
		if (command != null && phase == Phase.SEND) return send(command, now)
		val menu = ownMenu()
		if (interrupted(menu)) return fail(Cause.CLOSED)
		if (pause > 0) {
			pause--
			return
		}
		if (menu == null) noMenu() else walk(menu)
	}

	/** Ends the walk without [onDone]; closes its menu, also one that is still on its way. */
	fun cancel() {
		if (isRunning) leave()
	}

	/** Whether [screen] is the menu this walk asked for: a bot keeps running with it, every other server menu is a failsafe. */
	fun expects(screen: Screen?): Boolean =
		screen != null && BotScreenPolicy.isServerMenu(screen) && expects(ClientMenuWorld.title(screen))

	/** Only while the walk runs (before its command, one that came late for an earlier walk) or still closes a late menu. */
	fun expects(title: String): Boolean = (isRunning || lateTicks > 0) && isOwn(title)

	fun statusText(): String = "${phase.name.lowercase()}:${ticks}t"

	private fun send(command: String, now: Long) {
		// Its own menu before the command came late for an earlier walk.
		closeOwn()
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

	private fun walk(menu: OpenMenu) {
		goneTicks = 0
		lastMenu = menu
		// No click on the tick a menu, a page or its content arrives.
		val current = Key(menu.id, menu.title, menu.items.size)
		if (current != key) {
			key = current
			pressed = null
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
		} else if (item == pressed) {
			return
		}
		// Read once more right before the click: only an item that is there now, in this menu's own slots.
		val fresh = world.menu() ?: return
		if (fresh.id != menu.id || fresh.title != menu.title || fresh.items.none { it.index == item.index && it.name == item.name }) return
		if (step.opens) {
			if (++openClicks > options.openClicks) return fail(Cause.NOT_ANSWERED)
			openKey = key
			openTick = ticks
			openName = item.name
		}
		if (!world.click(menu.id, item.index)) return end(Failure(Cause.STEP, "the menu could not be clicked"))
		if (!step.opens) {
			pressed = item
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
		val closed = closeOwn()
		if (unanswered || (lastMenu == null && !closed)) lateTicks = LATE_TICKS
	}

	private fun ownMenu(): OpenMenu? = world.menu()?.takeIf { isOwn(it.title) }

	private fun closeOwn(): Boolean {
		if (ownMenu() == null) return false
		world.close()
		return true
	}

	private companion object {
		/** Ticks after the server closed the walk's menu until no next one is expected any more. */
		const val GONE_TICKS = 10
		/** Ticks an opening click waits for its menu or page before it is clicked again. */
		const val RETRY_TICKS = 20
		/** Ticks after the end in which a menu that comes late is closed. */
		const val LATE_TICKS = 60
	}
}
