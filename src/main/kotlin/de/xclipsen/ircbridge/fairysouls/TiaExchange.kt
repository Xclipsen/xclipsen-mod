package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.ClientMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.MenuStep
import de.xclipsen.ircbridge.automation.MenuWalk
import de.xclipsen.ircbridge.automation.MenuWorld
import net.minecraft.client.gui.screens.Screen

/**
 * The exchange in the menu of Tia the Fairy: 5 souls a click, until fewer are left. The owner clicks her and calls [open],
 * then [tick] every client tick, also after the end ([MenuWalk]). Nobody has seen yet whether her menu stays open after an
 * exchange, so [Result.AGAIN] asks for another click on her. Anything the menu shows but the known item ends it with the
 * whole menu in the [log], never with a click. One per visit.
 */
internal class TiaExchange(private val world: MenuWorld = ClientMenuWorld, private val log: (String) -> Unit) {
	enum class Result { NONE, RUNNING, DONE, AGAIN, FAILED }

	var result = Result.NONE
		private set

	/** Why it failed, for the player. */
	var problem = ""
		private set

	/** How many souls wait for her, as she says: at first and now. */
	private var first: Int? = null
	var left: Int? = null
		private set
	val exchanged: Int get() = (first ?: 0) - (left ?: 0)

	/** What she said at the last click that went out: the same or more is no answer yet. */
	private var clickedAt: Int? = null
	private var clicksNow = 0
	private var looks = 0

	/** Times in a row she did not open a menu, or an exchange changed nothing. */
	private var unopened = 0
	private var fruitless = 0
	private var walk: MenuWalk? = null

	/** [MenuWorld.closes] after the last tick: one more is the player's. */
	private var closes = world.closes

	/** Tells when a click has really gone out. */
	private val menus = object : MenuWorld by world {
		override fun click(menuId: Int, index: Int): Boolean = world.click(menuId, index).also { sent ->
			if (!sent) return@also
			clickedAt = left
			clicksNow++
			looks = 0
		}
	}

	/** Right after the click on her. */
	fun open() {
		result = Result.RUNNING
		problem = ""
		looks = 0
		clicksNow = 0
		walk = MenuWalk(
			label = "Tia's menu",
			command = null,
			// Whatever a click on her opens is looked at, so that an unknown menu ends with its name.
			isOwn = { true },
			step = { title, items, _ -> step(title, items) },
			options = MenuWalk.Options(openTicks = 60, totalTicks = 2_400),
			world = menus,
			previous = walk,
			onDone = ::done,
		)
	}

	fun tick(now: Long = System.currentTimeMillis()) {
		walk?.tick(now)
		closes = world.closes
	}

	fun cancel() {
		if (result == Result.RUNNING) result = Result.NONE
		walk?.cancel()
	}

	fun expects(screen: Screen?): Boolean = walk?.expects(screen) == true

	private fun step(title: String, items: List<MenuItem>): MenuStep {
		val souls = items.firstOrNull { it.name == EXCHANGE }.takeIf { title == TITLE }
		val shown = souls?.lore?.firstNotNullOfOrNull { COUNT.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()
		if (souls == null || shown == null) {
			// The item is gone for a moment after a click, and at first it may not have arrived.
			if (++looks <= if (title == TITLE) MOST_LOOKS else MOST_FOREIGN_LOOKS) return MenuStep.Wait
			log("Tia's menu is not the known one: '$title' ${items.joinToString { "${it.index} '${it.name}' ${it.lore}" }}")
			return MenuStep.Fail("Tia's menu \"$title\" is not the known one, so nothing was clicked in it")
		}
		first = first ?: shown
		left = shown
		if (shown < PRICE) return MenuStep.Done
		val before = clickedAt
		if (before != null && shown >= before) {
			if (clicksNow > 0) return if (++looks <= MOST_LOOKS) MenuStep.Wait else MenuStep.Fail("Tia did not take the souls")
			// Opened anew and still the same: that exchange never happened.
			if (++fruitless >= MOST_FRUITLESS) return MenuStep.Fail("Tia did not take the souls")
			clickedAt = null
		} else if (before != null) {
			fruitless = 0
		}
		return MenuStep.Click(souls, opens = false)
	}

	private fun done(failure: MenuWalk.Failure?) {
		result = when (failure?.cause) {
			null -> Result.DONE
			// Her menu may close after an exchange. When it was the player who closed it, that is the end.
			MenuWalk.Cause.CLOSED -> if (clicksNow > 0 && world.closes == closes) Result.AGAIN else Result.FAILED
			// She may only have talked, as at the first meeting.
			MenuWalk.Cause.NOT_OPENED -> if (++unopened < MOST_UNOPENED) Result.AGAIN else Result.FAILED
			else -> Result.FAILED
		}
		if (failure?.cause != MenuWalk.Cause.NOT_OPENED) unopened = 0
		if (result == Result.FAILED) problem = failure?.reason.orEmpty()
	}

	fun statusText(): String = "${result.name.lowercase()} left=${left ?: "-"} exchanged=$exchanged"

	companion object {
		/** Souls per exchange. */
		const val PRICE = 5

		/**
		 * How many souls wait for her at least: the [foundNow] of this run, and what the exchanges before it must have left of the
		 * [inAll] ever found (null when that is not known).
		 */
		fun unspent(inAll: Int?, foundNow: Int): Int = foundNow + if (inAll == null) 0 else Math.floorMod(inAll - foundNow, PRICE)

		/** The menu's title by the wiki, the item and its line as a public capture of September 2026 shows them. */
		private const val TITLE = "Fairy"
		private const val EXCHANGE = "Exchange Fairy Souls"
		private val COUNT = Regex("Fairy Souls: (\\d{1,4})/$PRICE")

		private const val MOST_LOOKS = 60

		/** A menu with another title only has to show its items for the log. */
		private const val MOST_FOREIGN_LOOKS = 10
		private const val MOST_UNOPENED = 3
		private const val MOST_FRUITLESS = 2
	}
}
