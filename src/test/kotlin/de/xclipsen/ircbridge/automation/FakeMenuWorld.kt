package de.xclipsen.ircbridge.automation

/** A server with menus for [MenuWalk]: what it answers to commands and clicks, [lag] ticks later. */
internal class FakeMenuWorld(var lag: Int = 4) : MenuWorld {
	val sent = ArrayList<String>()
	/** Menu title and slot of every click. */
	val clicks = ArrayList<Pair<String, Int>>()
	/** The tick of every command, click and close. */
	val actedAt = ArrayList<Int>()
	override var closes = 0L
		private set
	var tick = 0
		private set
	var open: OpenMenu? = null
	/** Chat, the inventory or the pause menu. */
	var otherScreen = false
	var commandAllowed = true
	var onCommand: (String) -> Unit = {}
	var onClick: (MenuItem) -> Unit = {}
	private var nextId = 1
	/** The item of the last click, until the server answers. */
	private var cursor: MenuItem? = null
	private val due = ArrayList<Pair<Int, () -> Unit>>()

	override val screenOpen: Boolean get() = open != null || otherScreen

	override fun menu(): OpenMenu? = open

	override fun maySend(command: String, now: Long): Boolean = commandAllowed

	override fun send(command: String, now: Long) {
		sent += command
		actedAt += tick
		onCommand(command)
	}

	override fun click(menuId: Int, index: Int): Boolean {
		val menu = open ?: return false
		val item = menu.items.firstOrNull { it.index == index }
		if (menu.id != menuId || item == null) return false
		clicks += menu.title to index
		actedAt += tick
		// The client picks the item up itself, against what it has on the cursor; the server puts everything back.
		put(menuId, index, cursor)
		cursor = item
		later {
			put(menuId, index, item)
			cursor = null
		}
		onClick(item)
		return true
	}

	override fun close() {
		open = null
		closes++
		actedAt += tick
	}

	/** Shows [item] in slot [index] of the menu [menuId], if that is still open; null empties the slot. */
	fun put(menuId: Int, index: Int, item: MenuItem?) {
		val menu = open?.takeIf { it.id == menuId } ?: return
		open = menu.copy(items = (menu.items.filter { it.index != index } + listOfNotNull(item?.copy(index = index))).sortedBy { it.index })
	}

	/** Escape: the client closes whatever is open and tells the server. */
	fun escape() {
		open = null
		otherScreen = false
		closes++
	}

	/** The server closes its menu. */
	fun serverClose() {
		open = null
	}

	fun later(ticks: Int = lag, action: () -> Unit) {
		due += tick + ticks to action
	}

	/** The server opens a menu, over whatever is open. */
	fun show(title: String, items: List<MenuItem>) {
		otherScreen = false
		open = OpenMenu(nextId++, title, items)
	}

	/** The next tick: what the server sent arrives. */
	fun advance() {
		tick++
		val now = due.filter { it.first <= tick }
		due.removeAll(now)
		now.forEach { it.second() }
	}
}

/** Runs [walk] for up to [ticks] ticks, or until it ends. */
internal fun FakeMenuWorld.run(walk: MenuWalk, ticks: Int = 400, each: () -> Unit = {}) {
	repeat(ticks) {
		if (!walk.isRunning) return
		advance()
		each()
		walk.tick(tick * 50L)
	}
}

/** Ticks [walk] and the server on after its end. */
internal fun FakeMenuWorld.runOn(walk: MenuWalk, ticks: Int) = repeat(ticks) {
	advance()
	walk.tick(tick * 50L)
}
