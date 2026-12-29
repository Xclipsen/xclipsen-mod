package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.ClientMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.MenuStep
import de.xclipsen.ircbridge.automation.MenuWalk
import de.xclipsen.ircbridge.automation.MenuWorld
import net.minecraft.client.gui.screens.Screen

/**
 * Opens the "Fairy Souls Guide" so that [FairySoulTracker], which reads every open one, sees the counts: `/quests`, "Find all
 * Fairy Souls". When that command opens nothing, once more through the SkyBlock Menu. One per run; the owner calls [tick]
 * every client tick, also after the end ([MenuWalk]).
 */
internal class SoulCountWalk(
	private val world: MenuWorld = ClientMenuWorld,
	/** The islands whose counts the tracker has not taken from the open guide yet, of those in question. */
	private val unread: () -> Collection<IslandType>,
) {
	enum class Result { NONE, RUNNING, READ, FAILED }

	var result = Result.NONE
		private set

	/** Why it failed; a sentence for chat. */
	var problem = ""
		private set
	private var walk: MenuWalk? = null

	fun start() {
		result = Result.RUNNING
		problem = ""
		walk = open(QUESTS_COMMAND, "the Quest Log") { failure ->
			// The first menu never came: maybe there is no such command. Everything later would go wrong this way, too.
			if (failure?.cause == MenuWalk.Cause.NOT_OPENED) goAround() else done(failure)
		}
	}

	private fun goAround() {
		walk = open(MENU_COMMAND, "the SkyBlock Menu", ::done)
	}

	private fun open(command: String, label: String, onDone: (MenuWalk.Failure?) -> Unit): MenuWalk {
		var looks = 0
		return MenuWalk(
			label = label,
			command = command,
			isOwn = { it in MENUS },
			step = { title, items, _ -> step(title, items) { unread().isEmpty() || ++looks > MOST_LOOKS } },
			options = MenuWalk.Options(openClicks = 6, totalTicks = 300, waitsForScreens = true),
			world = world,
			previous = walk,
			onDone = onDone,
		)
	}

	private fun done(failure: MenuWalk.Failure?) {
		val unread = unread()
		result = if (failure == null && unread.isEmpty()) Result.READ else Result.FAILED
		problem = failure?.reason ?: if (result == Result.FAILED) "it does not show ${unread.joinToString { it.displayName }}" else ""
	}

	fun tick(now: Long = System.currentTimeMillis()) {
		walk?.tick(now)
	}

	/** Ends it; a menu of it that comes late is still closed by [tick]. */
	fun cancel() {
		if (result == Result.RUNNING) result = Result.NONE
		walk?.cancel()
	}

	fun expects(screen: Screen?): Boolean = walk?.expects(screen) == true

	fun statusText(): String = if (result == Result.RUNNING) walk?.statusText().orEmpty() else result.name.lowercase()

	companion object {
		private const val QUESTS_COMMAND = "quests"
		private const val MENU_COMMAND = "sbmenu"
		private const val QUEST_LOG = "Quest Log"
		private const val GUIDE = "Fairy Souls Guide"

		/** Each menu on the way, and the item that leads on from there. */
		private val WAY = mapOf("SkyBlock Menu" to "Quests & Chapters", "Quests & Chapters" to QUEST_LOG, QUEST_LOG to "Find all Fairy Souls")
		private val MENUS = WAY.keys + GUIDE

		/** Ticks the open guide may take to be read. */
		private const val MOST_LOOKS = 60

		/** The next step in the menu [title]; [isOver] once the open guide is read, or will not be any more. Pure. */
		internal fun step(title: String, items: List<MenuItem>, isOver: () -> Boolean): MenuStep {
			if (title == GUIDE) return if (isOver()) MenuStep.Done else MenuStep.Wait
			val next = WAY[title] ?: return MenuStep.Wait
			return items.firstOrNull { it.name == next }?.let { MenuStep.Click(it, opens = true) } ?: MenuStep.Wait
		}
	}
}
