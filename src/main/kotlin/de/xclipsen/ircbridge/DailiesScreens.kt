package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.DailiesCatalog.Group
import de.xclipsen.ircbridge.DailiesCatalog.Task
import de.xclipsen.ircbridge.minigame.ChestLikeScreen
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import net.minecraft.world.item.DyeColor

/**
 * Dailies overview as a local chest menu: one row per island group (header item, then its tasks), so the open
 * tasks of the island you are on read left to right. Left-click marks a task done, right-click opens its settings.
 */
class DailiesScreen(parent: Screen?) : ChestLikeScreen(parent, Component.literal("Dailies"), rows = 6) {
	enum class Filter(val label: String, val description: String, val icon: Item) {
		ALL("All enabled", "Every daily you enabled", Items.HOPPER),
		OPEN("Open only", "Hide what is already done", Items.DYE.pick(DyeColor.LIME)),
		HERE("This island", "Only dailies for the island you are on", Items.FILLED_MAP),
	}

	private data class Row(val group: Group, val first: Boolean, val tasks: List<Task>)

	private var page = 0
	private var cacheKey = ""
	private var cachedSlots: Map<Int, MenuSlot> = emptyMap()

	override fun slots(): Map<Int, MenuSlot> {
		val now = System.currentTimeMillis()
		val key = "${DailiesFeature.revision}:${now / 1_000L}:$filter:$page:${LocationTracker.currentIsland}"
		if (key != cacheKey) {
			cacheKey = key
			cachedSlots = buildSlots(now)
		}
		return cachedSlots
	}

	override fun removed() {
		super.removed()
		DailiesFeature.flushSettings()
	}

	private fun buildSlots(now: Long): Map<Int, MenuSlot> {
		val slots = HashMap<Int, MenuSlot>()
		val selected = DailiesFeature.selectedTasks()
		val rows = rows(selected, now)
		val pages = ((rows.size + PAGE_ROWS - 1) / PAGE_ROWS).coerceAtLeast(1)
		page = page.coerceIn(0, pages - 1)

		when {
			selected.isEmpty() -> slots[22] = MenuSlot(
				item = Items.WRITABLE_BOOK,
				nameComponent = DailiesLore.name("Choose your dailies", ChatFormatting.YELLOW),
				loreComponents = listOf(
					DailiesLore.text("All dailies start disabled."),
					DailiesLore.text("Search and enable the ones you do."),
					DailiesLore.blank(),
					DailiesLore.action("Click", "to enable dailies"),
				),
				action = { openManage() },
			)
			rows.isEmpty() -> slots[22] = emptyFilterSlot()
			else -> rows.drop(page * PAGE_ROWS).take(PAGE_ROWS).forEachIndexed { rowIndex, row ->
				val base = rowIndex * 9
				slots[base] = if (row.first) groupSlot(row.group, selected, now) else continuationSlot(row.group)
				row.tasks.forEachIndexed { index, task -> slots[base + 1 + index] = taskSlot(task, now) }
			}
		}

		val filler = MenuSlot(item = Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK), name = " ")
		for (slot in 45..53) slots[slot] = filler
		if (page > 0) slots[45] = navigationSlot("Previous page", page, pages) { page-- }
		slots[46] = filterSlot()
		slots[48] = summarySlot(selected, now)
		slots[49] = MenuSlot(item = Items.BARRIER, nameComponent = DailiesLore.name("Close", ChatFormatting.RED), action = { onClose() })
		slots[50] = MenuSlot(
			item = Items.COMPARATOR,
			nameComponent = DailiesLore.name("Enable Dailies", ChatFormatting.YELLOW),
			loreComponents = listOf(
				DailiesLore.text("Search all dailies and choose"),
				DailiesLore.text("which ones show up here."),
				DailiesLore.blank(),
				DailiesLore.pair("Enabled: ", "${selected.size}", ChatFormatting.AQUA, "/${DailiesFeature.allTasks().size}"),
				DailiesLore.blank(),
				DailiesLore.action("Click", "to manage dailies"),
			),
			action = { openManage() },
		)
		if (page < pages - 1) slots[53] = navigationSlot("Next page", page + 2, pages) { page++ }
		return slots
	}

	private fun rows(selected: List<Task>, now: Long): List<Row> {
		val island = LocationTracker.currentIsland
		val rows = ArrayList<Row>()
		selected.groupBy(Task::group).toSortedMap(compareBy(Group::ordinal)).forEach { (group, tasks) ->
			if (filter == Filter.HERE && group.islands.isNotEmpty() && island !in group.islands) return@forEach
			val shown = tasks
				.filter { filter != Filter.OPEN || !DailiesFeature.isComplete(it, now) }
				.sortedWith(compareBy<Task> { DailiesFeature.isComplete(it, now) }.thenBy { it.name })
			shown.chunked(TASKS_PER_ROW).forEachIndexed { index, chunk -> rows += Row(group, index == 0, chunk) }
		}
		return rows
	}

	private fun taskSlot(task: Task, now: Long): MenuSlot {
		val complete = DailiesFeature.isComplete(task, now)
		val progress = DailiesFeature.currentProgress(task, now)
		val nameColor = when {
			complete -> ChatFormatting.GREEN
			progress > 0 -> ChatFormatting.GOLD
			else -> ChatFormatting.YELLOW
		}
		return MenuSlot(
			item = task.icon,
			highlighted = complete,
			nameComponent = DailiesLore.name(task.name, nameColor),
			loreComponents = DailiesLore.taskLore(task, now, clickHints = true),
			action = { button ->
				if (button == RIGHT_BUTTON) {
					minecraft.gui.setScreen(DailyTaskSettingsScreen(this, task.id))
				} else {
					DailiesFeature.toggleComplete(task)
				}
			},
		)
	}

	private fun groupSlot(group: Group, selected: List<Task>, now: Long): MenuSlot {
		val tasks = selected.filter { it.group == group }
		val done = tasks.count { DailiesFeature.isComplete(it, now) }
		val open = tasks.size - done
		val lore = buildList {
			if (group.islands.isNotEmpty()) add(DailiesLore.subtitle(group.islands.joinToString(" · ") { islandName(it) }))
			else add(DailiesLore.subtitle("Anywhere"))
			add(DailiesLore.blank())
			add(DailiesLore.pair("Open: ", "$open", if (open > 0) ChatFormatting.YELLOW else ChatFormatting.GREEN))
			add(DailiesLore.pair("Done: ", "$done", ChatFormatting.GREEN, "/${tasks.size}"))
			add(DailiesLore.bar(done, tasks.size))
			add(DailiesLore.blank())
			add(DailiesLore.action("Click", "to enable or disable dailies"))
		}
		return MenuSlot(
			item = group.icon,
			count = open.coerceIn(1, 64),
			highlighted = open == 0,
			nameComponent = DailiesLore.name(group.label, group.color, bold = true),
			loreComponents = lore,
			action = { openManage() },
		)
	}

	private fun continuationSlot(group: Group): MenuSlot =
		MenuSlot(item = groupPane(group), nameComponent = DailiesLore.name(group.label, group.color))

	private fun emptyFilterSlot(): MenuSlot = when (filter) {
		Filter.OPEN -> MenuSlot(
			item = Items.DYE.pick(DyeColor.LIME),
			highlighted = true,
			nameComponent = DailiesLore.name("All done!", ChatFormatting.GREEN),
			loreComponents = listOf(DailiesLore.text("Every enabled daily is done."), DailiesLore.blank(), DailiesLore.action("Click", "to show all")),
			action = { filter = Filter.ALL },
		)
		else -> MenuSlot(
			item = Items.MAP,
			nameComponent = DailiesLore.name("Nothing here", ChatFormatting.GRAY),
			loreComponents = listOf(DailiesLore.text("None of your dailies belong"), DailiesLore.text("to this island."), DailiesLore.blank(), DailiesLore.action("Click", "to show all")),
			action = { filter = Filter.ALL },
		)
	}

	private fun filterSlot(): MenuSlot {
		val lore = buildList {
			add(DailiesLore.text("Choose what the overview shows."))
			add(DailiesLore.blank())
			Filter.entries.forEach { entry ->
				add(
					if (entry == filter) DailiesLore.styled("▶ ${entry.label}", ChatFormatting.AQUA)
					else DailiesLore.styled("  ${entry.label}", ChatFormatting.GRAY),
				)
			}
			add(DailiesLore.subtitle(filter.description))
			add(DailiesLore.blank())
			add(DailiesLore.action("Left-click", "next filter"))
			add(DailiesLore.action("Right-click", "previous filter"))
		}
		return MenuSlot(
			item = filter.icon,
			nameComponent = DailiesLore.name("Filter", ChatFormatting.YELLOW),
			loreComponents = lore,
			action = { button ->
				val step = if (button == RIGHT_BUTTON) -1 else 1
				filter = Filter.entries[(filter.ordinal + step).mod(Filter.entries.size)]
				page = 0
			},
		)
	}

	private fun summarySlot(selected: List<Task>, now: Long): MenuSlot {
		val done = selected.count { DailiesFeature.isComplete(it, now) }
		val nextReset = DailiesCatalog.nextResetAt(DailiesCatalog.Reset.DAILY_UTC, now)
		val nextCooldown = selected.asSequence()
			.filter { it.reset.isCooldown }
			.mapNotNull { task -> DailiesFeature.remainingMs(task, now)?.let { task to it } }
			.minByOrNull { it.second }
		val lore = buildList {
			add(DailiesLore.pair("Open: ", "${selected.size - done}", ChatFormatting.YELLOW))
			add(DailiesLore.pair("Done: ", "$done", ChatFormatting.GREEN, "/${selected.size}"))
			add(DailiesLore.bar(done, selected.size))
			add(DailiesLore.blank())
			add(DailiesLore.time("Daily reset in: ", nextReset - now, nextReset))
			if (nextCooldown != null) {
				add(DailiesLore.pair("Next cooldown: ", nextCooldown.first.name, ChatFormatting.WHITE))
				add(DailiesLore.time("  ready in: ", nextCooldown.second, now + nextCooldown.second))
			}
		}
		return MenuSlot(item = Items.CLOCK, nameComponent = DailiesLore.name("Dailies", ChatFormatting.AQUA, bold = true), loreComponents = lore)
	}

	private fun navigationSlot(label: String, target: Int, pages: Int, move: () -> Unit): MenuSlot =
		MenuSlot(
			item = Items.ARROW,
			nameComponent = DailiesLore.name(label, ChatFormatting.YELLOW),
			loreComponents = listOf(DailiesLore.pair("Page ", "$target", ChatFormatting.AQUA, "/$pages")),
			action = { move() },
		)

	private fun openManage() {
		minecraft.gui.setScreen(DailiesManageScreen(this))
	}

	companion object {
		private const val PAGE_ROWS = 5
		private const val TASKS_PER_ROW = 8

		/** Kept for the session so reopening the overview shows the same view. */
		private var filter = Filter.ALL

		private fun groupPane(group: Group): Item = when (group) {
			Group.GARDEN -> Items.STAINED_GLASS_PANE.pick(DyeColor.LIME)
			Group.FORAGING -> Items.STAINED_GLASS_PANE.pick(DyeColor.GREEN)
			Group.MINING -> Items.STAINED_GLASS_PANE.pick(DyeColor.LIGHT_BLUE)
			Group.CRIMSON -> Items.STAINED_GLASS_PANE.pick(DyeColor.RED)
			Group.KUUDRA -> Items.STAINED_GLASS_PANE.pick(DyeColor.ORANGE)
			Group.PROGRESSION -> Items.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA)
			Group.GENERAL -> Items.STAINED_GLASS_PANE.pick(DyeColor.YELLOW)
			Group.CUSTOM -> Items.STAINED_GLASS_PANE.pick(DyeColor.WHITE)
		}

		private fun islandName(island: IslandType): String =
			island.name.lowercase(Locale.ROOT).split('_').joinToString(" ") { part -> part.replaceFirstChar(Char::titlecase) }
	}
}

/**
 * Lore building blocks shared by the dailies menus: grey labels with coloured values, a dark grey subtitle under
 * the name, blank lines between sections and yellow click hints at the bottom, like Hypixel's own menus.
 */
object DailiesLore {
	private const val WRAP_WIDTH = 32
	private const val BAR_LENGTH = 10
	private val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
	private val dayClockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

	fun name(text: String, color: ChatFormatting, bold: Boolean = false): Component =
		Component.literal(text).withStyle { style -> style.withColor(color).withItalic(false).withBold(bold) }

	fun styled(text: String, color: ChatFormatting): MutableComponent =
		Component.literal(text).withStyle { style -> style.withColor(color).withItalic(false) }

	fun blank(): Component = Component.empty()

	fun text(text: String): Component = styled(text, ChatFormatting.GRAY)

	fun subtitle(text: String): Component = styled(text, ChatFormatting.DARK_GRAY)

	fun pair(label: String, value: String, valueColor: ChatFormatting, suffix: String = "", suffixColor: ChatFormatting = ChatFormatting.DARK_GRAY): Component =
		styled(label, ChatFormatting.GRAY).append(styled(value, valueColor)).append(styled(suffix, suffixColor))

	/** Countdown with the local clock time it ends at, e.g. "Ready again in: 35m (14:32)". */
	fun time(label: String, remainingMs: Long, atMs: Long): Component {
		val at = Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault())
		val clock = if (remainingMs > 20L * 60L * 60_000L) dayClockFormat.format(at) else clockFormat.format(at)
		return pair(label, DurationText.format(remainingMs), ChatFormatting.AQUA, " ($clock)")
	}

	/** Local "HH:mm" of a moment within the next hours. */
	fun clock(atMs: Long): String = clockFormat.format(Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()))

	fun action(verb: String, description: String): Component =
		styled(verb, ChatFormatting.YELLOW).append(styled(" $description", ChatFormatting.GRAY))

	/** Progress bar of [done] out of [total] with green filled and dark grey empty blocks. */
	fun bar(done: Int, total: Int): Component {
		if (total <= 0) return styled("■".repeat(BAR_LENGTH), ChatFormatting.DARK_GRAY)
		val filled = (done.coerceIn(0, total) * BAR_LENGTH + total / 2) / total
		return styled("■".repeat(filled), ChatFormatting.GREEN).append(styled("■".repeat(BAR_LENGTH - filled), ChatFormatting.DARK_GRAY))
	}

	fun wrap(text: String): List<Component> {
		val lines = ArrayList<Component>()
		val current = StringBuilder()
		for (word in text.split(' ')) {
			if (current.isNotEmpty() && current.length + 1 + word.length > WRAP_WIDTH) {
				lines += text(current.toString())
				current.clear()
			}
			if (current.isNotEmpty()) current.append(' ')
			current.append(word)
		}
		if (current.isNotEmpty()) lines += text(current.toString())
		return lines
	}

	/** Full task lore: where and how it resets, what to do, its state and timers, and how to change it. */
	fun taskLore(task: Task, now: Long, clickHints: Boolean): List<Component> = buildList {
		val complete = DailiesFeature.isComplete(task, now)
		val progress = DailiesFeature.currentProgress(task, now)
		val resetLabel = if (task.reset.isCooldown) "Cooldown ${DurationText.formatMinutes(DailiesFeature.cooldownMs(task))}" else task.reset.shortLabel
		add(subtitle("${task.group.label} · $resetLabel"))
		add(blank())
		addAll(wrap(task.description))
		add(blank())
		add(
			when {
				complete -> pair("Status: ", "✔ Done", ChatFormatting.GREEN, if (DailiesFeature.progress(task.id)?.automatic == true) " (detected)" else "")
				progress > 0 -> pair("Status: ", "◐ In progress", ChatFormatting.GOLD)
				else -> pair("Status: ", "● Open", ChatFormatting.YELLOW)
			},
		)
		if (task.target > 1) {
			add(styled("Progress: ", ChatFormatting.GRAY).append(bar(progress, task.target)).append(styled(" $progress", ChatFormatting.WHITE)).append(styled("/${task.target}", ChatFormatting.DARK_GRAY)))
		}
		val remaining = DailiesFeature.remainingMs(task, now)
		when {
			remaining != null -> add(time("Ready again in: ", remaining, now + remaining))
			!task.reset.isCooldown -> DailiesCatalog.nextResetAt(task.reset, now).let { add(time("Resets in: ", it - now, it)) }
			else -> add(pair("Ready: ", "now", ChatFormatting.GREEN))
		}
		add(blank())
		add(pair("Reset: ", task.reset.label, ChatFormatting.WHITE))
		if (task.reset.isCooldown) {
			add(pair("Cooldown: ", DurationText.formatMinutes(DailiesFeature.cooldownMs(task)), ChatFormatting.AQUA, if (DailiesFeature.hasCooldownOverride(task.id)) " (custom)" else ""))
		}
		add(
			if (task.detected) pair("Tracking: ", "automatic", ChatFormatting.AQUA, " + click")
			else pair("Tracking: ", "by click", ChatFormatting.WHITE),
		)
		if (task.id == DailiesCatalog.HONEY_TREES) {
			XclipsenIrcBridgeClient.instance?.config()?.let { config ->
				add(blank())
				addAll(DailiesHoneyTrees.loreLines(config, DailiesFeature.cooldownMs(task), now))
				add(blank())
			}
		}
		if (task.id == DailiesCatalog.PEST_TRAPS) addAll(DailiesPestTraps.loreLines(now))
		val reminder = DailiesFeature.reminderEnabled(task.id)
		add(pair("Ready reminder: ", if (reminder) "on" else "off", if (reminder) ChatFormatting.GREEN else ChatFormatting.RED))
		if (clickHints) {
			add(blank())
			add(action("Left-click", if (complete) "to mark open" else "to mark done"))
			add(action("Right-click", "for settings"))
		}
	}
}
