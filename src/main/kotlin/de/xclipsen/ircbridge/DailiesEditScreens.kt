package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.DailiesCatalog.Group
import de.xclipsen.ircbridge.DailiesCatalog.Reset
import de.xclipsen.ircbridge.DailiesCatalog.Task
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.InputWithModifiers
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import com.mojang.blaze3d.platform.InputConstants
import java.time.Duration
import java.util.Locale

/** Small helpers shared by the two Dailies edit screens; purely local UI, nothing here sends packets. */
private object DailiesEditUi {
	private val stacks = HashMap<Item, ItemStack>()

	/** Item icons are cached so rows and chips do not allocate an [ItemStack] per frame. */
	fun stack(item: Item): ItemStack = stacks.getOrPut(item) { ItemStack(item) }

	/**
	 * Group names use the group's chat color, the same island color coding the Dailies overview and chat use,
	 * so a group reads the same everywhere. This is a deliberate feature accent, not a neutral UI color.
	 */
	fun groupColor(group: Group): Int = ClientColor.argb(TextColor.fromLegacyFormat(group.color)?.value ?: 0xFFFFFF, 255)

	fun field(font: Font, narration: String, hint: String, maxLength: Int): EditBox =
		EditBox(font, 0, 0, 150, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal(narration)).also {
			it.setMaxLength(maxLength)
			it.setHint(Component.literal(hint))
			it.setBordered(true)
			it.setTextColor(XclipsenUiTokens.TEXT_PRIMARY)
			it.setTextColorUneditable(XclipsenUiTokens.TEXT_DISABLED)
		}

	fun isEnter(input: KeyEvent): Boolean = input.key() == InputConstants.KEY_RETURN || input.key() == InputConstants.KEY_NUMPADENTER

	fun scrollDirection(verticalAmount: Double): Int = when {
		verticalAmount > 0.0 -> -1
		verticalAmount < 0.0 -> 1
		else -> 0
	}

	/**
	 * Places [items] left to right and wraps them inside [left]..[right]; returns the bottom of the last line.
	 * Each item is a widget with its preferred width; widths are capped to the available width.
	 */
	fun flow(items: List<Pair<AbstractWidget, Int>>, left: Int, right: Int, top: Int, gap: Int, place: (AbstractWidget, Int, Int, Int) -> Unit): Int {
		if (items.isEmpty()) return top
		val available = (right - left).coerceAtLeast(1)
		var x = left
		var y = top
		for ((widget, preferred) in items) {
			val itemWidth = preferred.coerceIn(1, available)
			if (x > left && x + itemWidth > right) {
				x = left
				y += XclipsenUiTokens.CONTROL_HEIGHT + gap
			}
			place(widget, x, y, itemWidth)
			x += itemWidth + gap
		}
		return y + XclipsenUiTokens.CONTROL_HEIGHT
	}

	fun lineCount(widths: List<Int>, available: Int, gap: Int): Int {
		var lines = 1
		var x = 0
		for (width in widths) {
			if (x > 0 && x + width > available) {
				lines++
				x = 0
			}
			x += width + gap
		}
		return lines
	}

	const val ICON_CHIP_WIDTH = 22
	const val ICON_TEXT_PADDING = 28
	const val TEXT_PADDING = 14
}

/**
 * "Enable Dailies": every built-in and custom task grouped by island, with search, group filters and bulk actions.
 * All tasks start disabled; the user enables the ones they do here. Changes go straight to [DailiesFeature] and are
 * written once when the screen closes.
 */
class DailiesManageScreen(private val parent: Screen?) : Screen(Component.literal(TITLE)) {
	private var query = ""
	private var groupFilter: Group? = null
	private var enabledOnly = false
	private var listScroll = 0
	private var maxScroll = 0
	private var visibleEntryCount = 0
	private var status = ""
	private var statusError = false
	private var firstInit = true
	private var compactChips = false

	// Cached list, rebuilt only when the feature revision, the query, or a filter changes.
	private var entries: List<Entry> = emptyList()
	private var shownTaskIds: List<String> = emptyList()
	private var builtRevision = -1L
	private var builtQuery: String? = null
	private var builtGroup: Group? = null
	private var builtEnabledOnly = false
	private var summary = ""

	// Layout results, recomputed in [layoutAll] only.
	private var windowLeft = 0
	private var windowTop = 0
	private var windowRight = 0
	private var windowBottom = 0
	private var footerTop = 0
	private var paneTop = 0
	private var paneBottom = 0
	private var rowsTop = 0
	private var rowsBottom = 0

	private lateinit var searchField: EditBox
	private lateinit var allChip: XclipsenChipButton
	private lateinit var enabledOnlyChip: XclipsenChipButton
	private val groupChips = ArrayList<Pair<Group, XclipsenChipButton>>()
	private val rows = ArrayList<RowButton>()
	private val gears = ArrayList<XclipsenChipButton>()
	private lateinit var recommendedButton: XclipsenChipButton
	private lateinit var enableShownButton: XclipsenChipButton
	private lateinit var disableShownButton: XclipsenChipButton
	private lateinit var newButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton

	override fun init() {
		super.init()
		groupChips.clear()
		rows.clear()
		gears.clear()

		searchField = addRenderableWidget(DailiesEditUi.field(font, "Search dailies", "Search tasks (Ctrl+F)", MAX_QUERY_LENGTH)).also {
			it.value = query
			it.setResponder { value ->
				if (value != query) {
					query = value
					listScroll = 0
					clearStatus()
					refreshEntries()
					layoutAll()
				}
			}
		}
		allChip = addRenderableWidget(
			XclipsenChipButton({ "All" }, { setGroupFilter(null) }, selected = { groupFilter == null }, tooltip = "Show tasks of every group."),
		)
		for (group in Group.entries) {
			groupChips += group to addRenderableWidget(
				XclipsenChipButton(
					{ if (compactChips) "" else group.label },
					{ setGroupFilter(if (groupFilter == group) null else group) },
					selected = { groupFilter == group },
					icon = { DailiesEditUi.stack(group.icon) },
					tooltip = group.label,
				),
			)
		}
		enabledOnlyChip = addRenderableWidget(
			XclipsenChipButton(
				{ "Enabled only" },
				{
					enabledOnly = !enabledOnly
					listScroll = 0
					clearStatus()
					refreshEntries()
					layoutAll()
				},
				selected = { enabledOnly },
				tooltip = "Only show the tasks you already enabled.",
			),
		)

		// A fixed pool of row slots; each slot shows the entry at listScroll + its position. Rows are drawn inside the
		// list scissor by this screen, so they are registered as children only.
		val slots = (height / (HEADER_ROW_HEIGHT + ROW_GAP)).coerceAtLeast(1) + 1
		repeat(slots) { slot ->
			rows += addWidget(RowButton())
			gears += addWidget(
				XclipsenChipButton(
					{ "⚙" },
					{ rows.getOrNull(slot)?.task()?.let { openSettings(it.id) } },
					tooltip = "Task settings: cooldown, timer and reminder. Right-clicking the row works too.",
				),
			)
		}

		recommendedButton = addRenderableWidget(
			XclipsenChipButton.text("Recommended", tooltip = "Enable the recommended tasks. Tasks you already enabled stay enabled.") { enableRecommended() },
		)
		enableShownButton = addRenderableWidget(XclipsenChipButton.text("Enable shown", tooltip = "Enable every task in the list below.") { setShown(true) })
		disableShownButton = addRenderableWidget(XclipsenChipButton.text("Disable shown", tooltip = "Disable every task in the list below.") { setShown(false) })
		newButton = addRenderableWidget(
			XclipsenChipButton.text("New task", tooltip = "Create your own task, named after the search text if there is one.") { createTask() },
		)
		doneButton = addRenderableWidget(XclipsenChipButton.text("Done", XclipsenChipButton.Style.PRIMARY) { onClose() })

		refreshEntries(force = true)
		layoutAll()
		if (firstInit) {
			firstInit = false
			setInitialFocus(searchField)
		}
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		minecraft.gui.setScreen(parent)
	}

	/** Every way out, including opening a task's settings, writes the shared selection once. */
	override fun removed() {
		DailiesFeature.flushSettings()
		super.removed()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		if (refreshEntries()) layoutAll()
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		XclipsenScreenChrome.drawWindow(context, font, windowLeft, windowTop, windowRight, windowBottom, TITLE, summary.takeIf { status.isBlank() })
		if (status.isNotBlank()) {
			val statusLeft = windowLeft + 18 + font.width(TITLE.uppercase(Locale.ROOT))
			XclipsenScreenChrome.drawStatus(context, font, status, statusLeft, windowTop + 10, windowRight - statusLeft - XclipsenUiTokens.SPACING_MD, statusError)
		}
		val listLeft = windowLeft + XclipsenUiTokens.SPACING_MD
		val listRight = windowRight - XclipsenUiTokens.SPACING_MD
		XclipsenScreenChrome.drawPane(context, font, listLeft, paneTop, listRight, paneBottom)
		if (entries.isEmpty()) {
			val message = if (query.isBlank() && groupFilter == null && enabledOnly) "No tasks enabled yet" else "No matching tasks"
			context.centeredText(font, message, (listLeft + listRight) / 2, rowsTop + 12, XclipsenUiTokens.TEXT_PRIMARY)
			val hint = if (query.isNotBlank()) "Press New task to create \"${query.trim()}\"" else "Change the search or the group filter"
			context.centeredText(font, XclipsenControlRenderer.trimToWidth(font, hint, listRight - listLeft - 16), (listLeft + listRight) / 2, rowsTop + 26, XclipsenUiTokens.TEXT_MUTED)
		}
		context.enableScissor(listLeft + 1, rowsTop, listRight - 1, rowsBottom)
		for (row in rows) if (row.visible) row.extractRenderState(context, mouseX, mouseY, delta)
		for (gear in gears) if (gear.visible) gear.extractRenderState(context, mouseX, mouseY, delta)
		context.disableScissor()
		XclipsenScreenChrome.drawScrollbar(
			context,
			listRight - SCROLLBAR_INSET + 1,
			rowsTop,
			rowsBottom,
			listScroll,
			maxScroll,
			visibleEntryCount,
			entries.size,
		)
		XclipsenScreenChrome.drawFooterDivider(context, windowLeft, windowRight, footerTop)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (click.button() == InputConstants.MOUSE_BUTTON_RIGHT && click.y().toInt() in rowsTop until rowsBottom) {
			val task = rows.firstOrNull { it.visible && it.isMouseOver(click.x(), click.y()) }?.task()
			if (task != null) {
				openSettings(task.id)
				return true
			}
		}
		// Rows outside the list viewport are hidden, so a click can only reach the rows that are drawn.
		return super.mouseClicked(click, doubled)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val direction = DailiesEditUi.scrollDirection(verticalAmount)
		if (direction != 0 && mouseY.toInt() in paneTop until paneBottom && mouseX.toInt() in windowLeft until windowRight) {
			scrollTo(listScroll + direction)
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_F && input.hasControlDown()) {
			setFocused(searchField)
			searchField.moveCursorToEnd(false)
			searchField.setHighlightPos(0)
			return true
		}
		if (input.key() == InputConstants.KEY_ESCAPE && query.isNotEmpty()) {
			searchField.value = ""
			return true
		}
		if (searchField.isFocused && (DailiesEditUi.isEnter(input) || input.key() == InputConstants.KEY_DOWN)) {
			focusEntry(0)
			return true
		}
		when (input.key()) {
			InputConstants.KEY_UP -> if (moveFocus(-1)) return true
			InputConstants.KEY_DOWN -> if (moveFocus(1)) return true
			InputConstants.KEY_PAGEUP -> if (moveFocus(-visibleEntryCount.coerceAtLeast(1))) return true
			InputConstants.KEY_PAGEDOWN -> if (moveFocus(visibleEntryCount.coerceAtLeast(1))) return true
		}
		return super.keyPressed(input)
	}

	// ── Actions ──────────────────────────────────────────────────────────────

	private fun setGroupFilter(group: Group?) {
		groupFilter = group
		listScroll = 0
		clearStatus()
		refreshEntries()
		layoutAll()
	}

	private fun toggleTask(task: Task) {
		DailiesFeature.setSelected(task.id, !DailiesFeature.isSelected(task.id))
		afterChange()
	}

	private fun toggleGroup(header: Entry.Header) {
		DailiesFeature.setSelected(header.taskIds, header.enabled < header.taskIds.size)
		afterChange()
	}

	private fun enableRecommended() {
		val before = DailiesCatalog.recommendedIds.count(DailiesFeature::isSelected)
		DailiesFeature.setSelected(DailiesCatalog.recommendedIds, true)
		val added = DailiesCatalog.recommendedIds.count(DailiesFeature::isSelected) - before
		setStatus(if (added > 0) "Enabled ${plural(added, "recommended task")}." else "All recommended tasks are already enabled.", error = false)
		afterChange()
	}

	private fun setShown(selected: Boolean) {
		if (shownTaskIds.isEmpty()) return
		val before = shownTaskIds.count(DailiesFeature::isSelected)
		DailiesFeature.setSelected(shownTaskIds, selected)
		val after = shownTaskIds.count(DailiesFeature::isSelected)
		val changed = if (selected) after - before else before - after
		setStatus(
			when {
				changed == 0 -> if (selected) "Every shown task is already enabled." else "No shown task was enabled."
				selected -> "Enabled ${plural(changed, "task")}."
				else -> "Disabled ${plural(changed, "task")}."
			},
			error = false,
		)
		afterChange()
	}

	private fun createTask() {
		val name = query.trim().ifBlank { DEFAULT_TASK_NAME }
		val custom = DailiesFeature.createCustom(name)
		if (custom == null) {
			val atLimit = DailiesFeature.allTasks().count(Task::custom) >= DailiesCatalog.MAX_CUSTOM_TASKS
			setStatus(if (atLimit) "You can have at most ${DailiesCatalog.MAX_CUSTOM_TASKS} custom tasks." else "Could not create the task.", error = true)
			return
		}
		// Clear the search so the new task is visible when its settings screen returns here.
		query = ""
		searchField.value = ""
		clearStatus()
		openSettings(custom.id)
	}

	private fun openSettings(taskId: String) {
		minecraft.gui.setScreen(DailyTaskSettingsScreen(this, taskId))
	}

	private fun afterChange() {
		if (refreshEntries()) layoutAll()
	}

	private fun setStatus(message: String, error: Boolean) {
		status = message
		statusError = error
	}

	private fun clearStatus() {
		status = ""
		statusError = false
	}

	private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

	// ── Entries ──────────────────────────────────────────────────────────────

	/** Rebuilds the grouped rows when something they show changed; returns true when it did. */
	private fun refreshEntries(force: Boolean = false): Boolean {
		val revision = DailiesFeature.revision
		if (!force && revision == builtRevision && query == builtQuery && groupFilter == builtGroup && enabledOnly == builtEnabledOnly) return false
		builtRevision = revision
		builtQuery = query
		builtGroup = groupFilter
		builtEnabledOnly = enabledOnly

		val tasks = DailiesFeature.allTasks()
		val selected = DailiesFeature.selectedTasks().mapTo(HashSet(), Task::id)
		val needle = query.trim().lowercase(Locale.ROOT)
		val byGroup = tasks.asSequence()
			.filter { groupFilter == null || it.group == groupFilter }
			.filter { !enabledOnly || it.id in selected }
			.filter { needle.isEmpty() || matches(it, needle) }
			.groupBy(Task::group)
		val built = ArrayList<Entry>()
		val shown = ArrayList<String>()
		for (group in Group.entries) {
			val groupTasks = byGroup[group] ?: continue
			val ids = groupTasks.map(Task::id)
			built += Entry.Header(group, ids, ids.count { it in selected })
			for (task in groupTasks) built += Entry.Row(task, subtitle(task), task.id in selected)
			shown += ids
		}
		entries = built
		shownTaskIds = shown
		summary = "${selected.size} of ${tasks.size} enabled"
		return true
	}

	private fun matches(task: Task, needle: String): Boolean =
		task.name.lowercase(Locale.ROOT).contains(needle) ||
			task.group.label.lowercase(Locale.ROOT).contains(needle) ||
			task.description.lowercase(Locale.ROOT).contains(needle)

	private fun subtitle(task: Task): String = buildString {
		if (task.custom) append("Custom · ")
		append(task.reset.shortLabel)
		if (task.reset.isCooldown) append(' ').append(DurationText.formatMinutes(DailiesFeature.cooldownMs(task)))
		if (task.target > 1) append(" · ").append(task.target).append(" steps")
		append(" · ").append(if (task.detected) "detected automatically" else "manual")
	}

	// ── Layout ───────────────────────────────────────────────────────────────

	private fun layoutAll() {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val windowWidth = (width - margin * 2).coerceIn(1, MAX_WINDOW_WIDTH)
		windowLeft = (width - windowWidth) / 2
		windowRight = windowLeft + windowWidth
		windowTop = margin
		windowBottom = (height - margin).coerceAtLeast(windowTop + XclipsenScreenChrome.HEADER_HEIGHT + XclipsenScreenChrome.FOOTER_HEIGHT)
		footerTop = windowBottom - XclipsenScreenChrome.FOOTER_HEIGHT
		val contentLeft = windowLeft + XclipsenUiTokens.SPACING_MD
		val contentRight = windowRight - XclipsenUiTokens.SPACING_MD

		var y = windowTop + XclipsenScreenChrome.HEADER_HEIGHT + XclipsenUiTokens.SPACING_SM
		searchField.setRectangle((contentRight - contentLeft).coerceAtLeast(1), XclipsenUiTokens.CONTROL_HEIGHT, contentLeft, y)
		y += XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_XS

		// Group chips carry labels while all filters fit on one line; otherwise they shrink to icons with tooltips.
		val available = contentRight - contentLeft
		val fullWidths = chipWidths(compact = false)
		compactChips = DailiesEditUi.lineCount(fullWidths, available, XclipsenUiTokens.SPACING_XS) > 1
		val chips = filterChips().zip(chipWidths(compactChips))
		y = DailiesEditUi.flow(chips, contentLeft, contentRight, y, XclipsenUiTokens.SPACING_XS) { widget, x, top, w ->
			widget.setRectangle(w, XclipsenUiTokens.CONTROL_HEIGHT, x, top)
		}

		paneTop = y + XclipsenUiTokens.SPACING_SM
		paneBottom = (footerTop - XclipsenUiTokens.SPACING_SM).coerceAtLeast(paneTop + 1)
		rowsTop = paneTop + XclipsenUiTokens.SPACING_XS
		rowsBottom = (paneBottom - XclipsenUiTokens.SPACING_XS).coerceAtLeast(rowsTop)
		layoutRows(contentLeft, contentRight)
		layoutFooter()
	}

	private fun filterChips(): List<XclipsenChipButton> = buildList {
		add(allChip)
		groupChips.forEach { add(it.second) }
		add(enabledOnlyChip)
	}

	private fun chipWidths(compact: Boolean): List<Int> = buildList {
		add(font.width("All") + DailiesEditUi.TEXT_PADDING)
		for ((group, _) in groupChips) {
			add(if (compact) DailiesEditUi.ICON_CHIP_WIDTH else font.width(group.label) + DailiesEditUi.ICON_TEXT_PADDING)
		}
		add(font.width("Enabled only") + DailiesEditUi.TEXT_PADDING)
	}

	private fun layoutRows(contentLeft: Int, contentRight: Int) {
		val viewport = rowsBottom - rowsTop
		var used = 0
		var first = entries.size
		while (first > 0) {
			val entryHeight = entryHeight(entries[first - 1])
			val next = if (used == 0) entryHeight else used + ROW_GAP + entryHeight
			if (next > viewport) break
			used = next
			first--
		}
		maxScroll = first.coerceAtMost((entries.size - 1).coerceAtLeast(0))
		listScroll = listScroll.coerceIn(0, maxScroll)

		val rowLeft = contentLeft + XclipsenUiTokens.SPACING_XS
		val rowRight = contentRight - SCROLLBAR_INSET - XclipsenUiTokens.SPACING_XS
		var y = rowsTop
		visibleEntryCount = 0
		rows.forEachIndexed { slot, row ->
			val gear = gears[slot]
			val index = listScroll + slot
			val entry = entries.getOrNull(index)
			val entryHeight = entry?.let(::entryHeight) ?: 0
			if (entry == null || y + entryHeight > rowsBottom || visibleEntryCount < slot) {
				row.bind(-1, null)
				row.visible = false
				gear.visible = false
				return@forEachIndexed
			}
			row.bind(index, entry)
			row.visible = true
			if (entry is Entry.Row) {
				val gearSize = XclipsenUiTokens.CONTROL_HEIGHT
				row.setRectangle((rowRight - rowLeft - gearSize - XclipsenUiTokens.SPACING_XS).coerceAtLeast(1), entryHeight, rowLeft, y)
				gear.setRectangle(gearSize, gearSize, rowRight - gearSize, y + (entryHeight - gearSize) / 2)
				gear.visible = true
			} else {
				row.setRectangle((rowRight - rowLeft).coerceAtLeast(1), entryHeight, rowLeft, y)
				gear.visible = false
			}
			y += entryHeight + ROW_GAP
			visibleEntryCount++
		}
	}

	private fun layoutFooter() {
		val buttons = arrayOf<AbstractWidget>(recommendedButton, enableShownButton, disableShownButton, newButton, doneButton)
		val inset = 8
		val needed = buttons.size * XclipsenScreenChrome.FOOTER_BUTTON_WIDTH + (buttons.size - 1) * XclipsenScreenChrome.FOOTER_BUTTON_GAP + inset * 2
		if (windowRight - windowLeft >= needed) {
			XclipsenScreenChrome.layoutFooter(windowRight, windowBottom, *buttons)
			return
		}
		// The shared footer uses fixed button widths; in a narrow window the same buttons share the width evenly instead.
		val gap = XclipsenUiTokens.SPACING_XS
		val total = windowRight - windowLeft - inset * 2
		val buttonWidth = ((total - gap * (buttons.size - 1)) / buttons.size).coerceAtLeast(1)
		val y = XclipsenScreenChrome.footerButtonY(windowBottom)
		buttons.forEachIndexed { index, button ->
			button.setRectangle(buttonWidth, XclipsenUiTokens.CONTROL_HEIGHT, windowLeft + inset + index * (buttonWidth + gap), y)
		}
	}

	private fun entryHeight(entry: Entry): Int = if (entry is Entry.Header) HEADER_ROW_HEIGHT else TASK_ROW_HEIGHT

	private fun scrollTo(scroll: Int) {
		val clamped = scroll.coerceIn(0, maxScroll)
		if (clamped == listScroll) return
		listScroll = clamped
		layoutAll()
	}

	/** Moves keyboard focus between list entries; returns false when focus is not in the list. */
	private fun moveFocus(direction: Int): Boolean {
		val current = focused
		val currentIndex = when {
			current is RowButton -> current.entryIndex
			current is XclipsenChipButton && current in gears -> rows.getOrNull(gears.indexOf(current))?.entryIndex ?: return false
			else -> return false
		}
		if (currentIndex < 0) return false
		val target = currentIndex + direction
		if (target < 0) {
			setFocused(searchField)
			return true
		}
		focusEntry(target.coerceAtMost(entries.lastIndex))
		return true
	}

	private fun focusEntry(index: Int) {
		if (index !in entries.indices) return
		if (index < listScroll) scrollTo(index)
		while (rows.none { it.entryIndex == index } && listScroll < maxScroll) {
			listScroll++
			layoutAll()
		}
		rows.firstOrNull { it.entryIndex == index }?.let { setFocused(it) }
	}

	private sealed interface Entry {
		class Header(val group: Group, val taskIds: List<String>, val enabled: Int) : Entry
		class Row(val task: Task, val subtitle: String, val enabled: Boolean) : Entry
	}

	/** One list slot: a group header (toggles the shown tasks of the group) or a task row (toggles the task). */
	private inner class RowButton : AbstractButton(0, 0, 100, TASK_ROW_HEIGHT, Component.empty()) {
		var entryIndex = -1
			private set
		private var entry: Entry? = null

		init {
			setTooltipDelay(Duration.ofMillis(ROW_TOOLTIP_DELAY_MS))
		}

		fun bind(index: Int, value: Entry?) {
			entryIndex = index
			if (value === entry) return
			entry = value
			setTooltip(
				when (value) {
					is Entry.Row -> Tooltip.create(Component.literal("${value.task.description}\nRight-click for settings."))
					is Entry.Header -> Tooltip.create(Component.literal("Click to enable or disable every shown ${value.group.label} task."))
					null -> null
				},
			)
		}

		fun task(): Task? = (entry as? Entry.Row)?.task

		override fun onPress(input: InputWithModifiers) {
			when (val current = entry) {
				is Entry.Header -> toggleGroup(current)
				is Entry.Row -> toggleTask(current.task)
				null -> Unit
			}
		}

		override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
			when (val current = entry) {
				is Entry.Header -> drawHeader(context, current)
				is Entry.Row -> drawTask(context, current)
				null -> Unit
			}
		}

		private fun switchLeft(): Int = right - XclipsenControlRenderer.SWITCH_WIDTH - 6

		private fun drawTask(context: GuiGraphicsExtractor, row: Entry.Row) {
			XclipsenControlRenderer.drawSurface(context, this)
			context.item(DailiesEditUi.stack(row.task.icon), x + 4, y + (height - 16) / 2)
			val textLeft = x + 24
			val textWidth = switchLeft() - textLeft - 6
			context.text(font, XclipsenControlRenderer.trimToWidth(font, row.task.name, textWidth), textLeft, y + 4, XclipsenControlRenderer.textColor(this), false)
			context.text(font, XclipsenControlRenderer.trimToWidth(font, row.subtitle, textWidth), textLeft, y + 14, XclipsenUiTokens.TEXT_MUTED, false)
			XclipsenControlRenderer.drawSwitch(context, switchLeft(), y + (height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, row.enabled, active)
		}

		private fun drawHeader(context: GuiGraphicsExtractor, header: Entry.Header) {
			XclipsenScreenChrome.drawRow(context, x, y, right, bottom, selected = false, hovered = isHovered())
			context.fill(x, bottom - 1, right, bottom, XclipsenUiTokens.BORDER_SUBTLE)
			context.item(DailiesEditUi.stack(header.group.icon), x + 3, y + (height - 16) / 2)
			val textY = y + (height - font.lineHeight) / 2 + 1
			val count = "${header.enabled}/${header.taskIds.size} enabled"
			val countLeft = switchLeft() - 8 - font.width(count)
			val labelLeft = x + 23
			val label = XclipsenControlRenderer.trimToWidth(font, header.group.label.uppercase(Locale.ROOT), countLeft - labelLeft - 6)
			context.text(font, label, labelLeft, textY, DailiesEditUi.groupColor(header.group), false)
			if (countLeft > labelLeft + font.width(label)) context.text(font, count, countLeft, textY, XclipsenUiTokens.TEXT_MUTED, false)
			val allOn = header.taskIds.isNotEmpty() && header.enabled == header.taskIds.size
			XclipsenControlRenderer.drawSwitch(context, switchLeft(), y + (height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, allOn, active)
			if (isFocused && Minecraft.getInstance().lastInputType.isKeyboard) context.outline(x, y, width, height, XclipsenUiTokens.ACCENT)
		}

		override fun updateWidgetNarration(output: NarrationElementOutput) {
			message = Component.literal(
				when (val current = entry) {
					is Entry.Header -> "${current.group.label}, ${current.enabled} of ${current.taskIds.size} enabled"
					is Entry.Row -> "${current.task.name}, ${if (current.enabled) "enabled" else "disabled"}, ${current.subtitle}"
					null -> ""
				},
			)
			defaultButtonNarrationText(output)
		}
	}

	private companion object {
		const val TITLE = "Enable Dailies"
		const val DEFAULT_TASK_NAME = "New task"
		const val MAX_QUERY_LENGTH = 48
		const val MAX_WINDOW_WIDTH = 470
		const val HEADER_ROW_HEIGHT = 20
		const val TASK_ROW_HEIGHT = 24
		const val ROW_GAP = 2
		const val SCROLLBAR_INSET = 5
		const val ROW_TOOLTIP_DELAY_MS = 700L
	}
}

/**
 * Settings of one daily task: enabled and reminder switches, completion, the cooldown length and the time until it is
 * ready again, plus name, group, reset and icon for custom tasks. Returns to [parent] when the task disappears.
 */
class DailyTaskSettingsScreen(private val parent: Screen?, private val taskId: String) : Screen(Component.literal(TITLE)) {
	private var task: Task? = DailiesFeature.task(taskId)
	private var custom: DailyCustomTask? = null
	private var syncedRevision = -1L
	private var cooldownMs = 0L
	private var cooldownOverridden = false
	private var bodyScroll = 0
	private var contentHeight = 0
	private var closing = false
	private var confirmDelete = false
	private var loadingFields = false

	private var cooldownMessage = ""
	private var cooldownError = false
	private var readyMessage = ""
	private var readyError = false
	private var nameError = false

	// Live state, refreshed at most once per second.
	private var liveAt = 0L
	private var liveComplete = false
	private var liveProgress = 0
	private var statusText = ""
	private var remainingText = ""

	// Layout results.
	private var frameLeft = 0
	private var frameTop = 0
	private var frameRight = 0
	private var frameBottom = 0
	private var viewportTop = 0
	private var viewportBottom = 0
	private var iconX = 0
	private var iconY = 0
	private val texts = ArrayList<BodyText>()
	private val descriptionLines = ArrayList<Pair<FormattedCharSequence, Int>>()
	private var descriptionX = 0
	private val placed = HashSet<AbstractWidget>()
	private val bodyWidgets = ArrayList<AbstractWidget>()

	private lateinit var enabledToggle: XclipsenToggleButton
	private lateinit var reminderToggle: XclipsenToggleButton
	private lateinit var markButton: XclipsenChipButton
	private lateinit var minusButton: XclipsenChipButton
	private lateinit var plusButton: XclipsenChipButton
	private lateinit var cooldownField: EditBox
	private lateinit var applyCooldownButton: XclipsenChipButton
	private val presetChips = ArrayList<XclipsenChipButton>()
	private val presets = if (taskId == DailiesCatalog.HONEY_TREES) HONEY_PRESETS else PRESETS
	private val goalChips = ArrayList<Pair<DailiesHoneyTrees.Bracket, XclipsenChipButton>>()
	private lateinit var defaultChip: XclipsenChipButton
	private lateinit var readyField: EditBox
	private lateinit var setReadyButton: XclipsenChipButton
	private lateinit var readyNowButton: XclipsenChipButton
	private lateinit var nameField: EditBox
	private val groupChips = ArrayList<Pair<Group, XclipsenChipButton>>()
	private val resetChips = ArrayList<Pair<Reset, XclipsenChipButton>>()
	private val iconChips = ArrayList<XclipsenChipButton>()
	private lateinit var deleteButton: XclipsenChipButton
	private lateinit var backButton: XclipsenChipButton

	override fun init() {
		super.init()
		if (!::backButton.isInitialized) createWidgets()
		clearWidgets()
		bodyWidgets.forEach { addRenderableWidget(it) }
		addRenderableWidget(backButton)
		syncState(force = true)
		layoutAll()
	}

	override fun isPauseScreen(): Boolean = false

	// Resizing only re-lays out the existing widgets so typed durations and focus survive.
	override fun repositionElements() {
		layoutAll()
	}

	override fun onClose() {
		closing = true
		minecraft.gui.setScreen(parent)
	}

	override fun removed() {
		DailiesFeature.flushSettings()
		super.removed()
	}

	override fun tick() {
		super.tick()
		if (closing) return
		if (DailiesFeature.task(taskId) == null) {
			onClose()
			return
		}
		if (confirmDelete && focused !== deleteButton && !deleteButton.isHovered()) confirmDelete = false
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		val current = task
		if (current == null) {
			super.extractRenderState(context, mouseX, mouseY, delta)
			return
		}
		if (syncState() or refreshLive(force = false)) layoutAll()
		XclipsenScreenChrome.drawWindow(context, font, frameLeft, frameTop, frameRight, frameBottom, TITLE, if (current.custom) "Custom task" else current.group.label)
		context.enableScissor(frameLeft + 1, viewportTop, frameRight - 1, viewportBottom)
		context.item(DailiesEditUi.stack(current.icon), iconX, iconY)
		for ((line, y) in descriptionLines) context.text(font, line, descriptionX, y, XclipsenUiTokens.TEXT_MUTED, false)
		for (text in texts) {
			when {
				text.caption -> XclipsenScreenChrome.drawCaption(context, font, text.text, text.x, text.y)
				text.status -> XclipsenScreenChrome.drawStatus(context, font, text.text, text.x, text.y, text.maxWidth, text.error)
				else -> context.text(font, text.text, text.x, text.y, text.color, false)
			}
		}
		context.disableScissor()
		val viewport = viewportBottom - viewportTop
		XclipsenScreenChrome.drawScrollbar(
			context,
			frameRight - SCROLLBAR_INSET,
			viewportTop,
			viewportBottom,
			bodyScroll,
			(contentHeight - viewport).coerceAtLeast(0),
			viewport,
			contentHeight,
		)
		XclipsenScreenChrome.drawFooterDivider(context, frameLeft, frameRight, frameBottom - XclipsenScreenChrome.FOOTER_HEIGHT)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (confirmDelete && !(deleteButton.visible && deleteButton.isMouseOver(click.x(), click.y()))) confirmDelete = false
		return super.mouseClicked(click, doubled)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val direction = DailiesEditUi.scrollDirection(verticalAmount)
		if (direction != 0 && mouseY.toInt() in viewportTop until viewportBottom && mouseX.toInt() in frameLeft until frameRight) {
			bodyScroll += direction * SCROLL_STEP
			layoutAll()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (confirmDelete && focused !== deleteButton) confirmDelete = false
		if (DailiesEditUi.isEnter(input)) {
			when (focused) {
				cooldownField -> {
					applyCooldownText()
					return true
				}
				readyField -> {
					applyReadyText()
					return true
				}
				nameField -> {
					saveName(nameField.value)
					setFocused(null)
					return true
				}
			}
		}
		return super.keyPressed(input)
	}

	private fun createWidgets() {
		enabledToggle = XclipsenToggleButton(
			{ "Enabled" },
			{ DailiesFeature.isSelected(taskId) },
			{ DailiesFeature.setSelected(taskId, it) },
			"Show this task in the Dailies overview and the HUD.",
		)
		reminderToggle = XclipsenToggleButton(
			{ "Ready reminder" },
			{ DailiesFeature.reminderEnabled(taskId) },
			{ DailiesFeature.setReminderEnabled(taskId, it) },
			"Announce this task in chat when it is ready again. Needs the Dailies reminders in the module settings.",
		)
		markButton = XclipsenChipButton(
			{ if (liveComplete) "Mark open" else "Mark done" },
			{ task?.let { DailiesFeature.toggleComplete(it) }; refreshAll() },
			style = XclipsenChipButton.Style.PRIMARY,
			tooltip = "Set the task done or open for the current period.",
		)
		minusButton = XclipsenChipButton({ "-" }, { stepProgress(-1) }, tooltip = "One step less.")
		plusButton = XclipsenChipButton({ "+" }, { stepProgress(1) }, tooltip = "One step more.")

		cooldownField = DailiesEditUi.field(font, "Cooldown", COOLDOWN_HINT, MAX_DURATION_LENGTH).also {
			it.setResponder { if (!loadingFields && cooldownError) clearCooldownMessage() }
		}
		applyCooldownButton = XclipsenChipButton.text("Apply", tooltip = "Apply the typed cooldown. Enter works too.") { applyCooldownText() }
		for ((label, ms) in presets) {
			presetChips += XclipsenChipButton({ label }, { applyCooldown(ms) }, selected = { cooldownMs == ms })
		}
		defaultChip = XclipsenChipButton(
			{ "Default (${DurationText.formatMinutes(task?.defaultCooldownMs ?: 0L)})" },
			::resetCooldown,
			selected = { !cooldownOverridden },
			tooltip = "Use the task's built-in cooldown.",
		)
		readyField = DailiesEditUi.field(font, "Ready in", "e.g. 45m · 1h 10m", MAX_DURATION_LENGTH).also {
			it.setResponder { if (!loadingFields && readyError) clearReadyMessage() }
		}
		setReadyButton = XclipsenChipButton.text("Set", tooltip = "Mark the task done so it is ready again after the typed time. Enter works too.") { applyReadyText() }
		readyNowButton = XclipsenChipButton.text("Ready now", tooltip = "Forget the running cooldown.") {
			task?.let { DailiesFeature.clearProgress(it) }
			readyMessage = "Marked as ready."
			readyError = false
			refreshAll()
		}

		nameField = DailiesEditUi.field(font, "Task name", "Task name", DailiesCatalog.MAX_NAME_LENGTH).also {
			it.setResponder { value -> if (!loadingFields) saveName(value) }
		}
		for (group in Group.entries) {
			groupChips += group to XclipsenChipButton(
				{ group.label },
				{ editCustom { it.group = group.name } },
				selected = { custom?.group == group.name },
				icon = { DailiesEditUi.stack(group.icon) },
			)
		}
		for (reset in Reset.entries) {
			resetChips += reset to XclipsenChipButton(
				{ reset.shortLabel },
				{ editCustom { it.reset = reset.name } },
				selected = { custom?.reset == reset.name },
				tooltip = reset.label + if (reset.isCooldown) "" else ". Changing the reset clears the current progress.",
			)
		}
		for (icon in DailiesCatalog.CustomIcon.entries) {
			iconChips += XclipsenChipButton(
				{ "" },
				{ editCustom { it.icon = icon.name } },
				selected = { custom?.icon == icon.name },
				icon = { DailiesEditUi.stack(icon.item) },
				tooltip = icon.label,
			)
		}
		for (bracket in DailiesHoneyTrees.Bracket.goals) {
			goalChips += bracket to XclipsenChipButton(
				{ bracket.label },
				{ DailiesFeature.setHoneyGoal(bracket); refreshAll() },
				selected = { XclipsenIrcBridgeClient.instance?.config()?.dailiesHoneyGoal == bracket.name },
				tooltip = "Advise lathering only until the contest reaches the ${bracket.label} bracket.",
			)
		}
		deleteButton = XclipsenChipButton(
			{ if (confirmDelete) "Click again to delete" else "Delete task" },
			::deleteTask,
			style = XclipsenChipButton.Style.DANGER,
			tooltip = "Delete this custom task and its progress. Press twice to confirm.",
		)
		backButton = XclipsenChipButton.text("Back", XclipsenChipButton.Style.PRIMARY) { onClose() }

		bodyWidgets += listOf(enabledToggle, reminderToggle, markButton, minusButton, plusButton, cooldownField, applyCooldownButton)
		bodyWidgets += presetChips
		bodyWidgets += listOf(defaultChip, readyField, setReadyButton, readyNowButton, nameField)
		bodyWidgets += groupChips.map { it.second }
		bodyWidgets += resetChips.map { it.second }
		bodyWidgets += iconChips
		bodyWidgets += goalChips.map { it.second }
		bodyWidgets += deleteButton
	}

	// ── State ────────────────────────────────────────────────────────────────

	/** Re-reads the task after any feature change; fields the user is typing in keep their text. */
	private fun syncState(force: Boolean = false): Boolean {
		val revision = DailiesFeature.revision
		if (!force && revision == syncedRevision) return false
		syncedRevision = revision
		val current = DailiesFeature.task(taskId)
		task = current
		custom = DailiesFeature.customTask(taskId)
		if (current == null) return true
		cooldownMs = DailiesFeature.cooldownMs(current)
		cooldownOverridden = !current.custom && DailiesFeature.hasCooldownOverride(taskId)
		loadingFields = true
		if (!cooldownField.isFocused && !cooldownError) setFieldText(cooldownField, DurationText.formatMinutes(cooldownMs))
		val name = custom?.name.orEmpty()
		if (!nameField.isFocused && nameField.value != name) setFieldText(nameField, name)
		loadingFields = false
		refreshLive(force = true)
		return true
	}

	/** Completion and remaining time, computed at most once per second; returns true when the shown text changed. */
	private fun refreshLive(force: Boolean): Boolean {
		val now = System.currentTimeMillis()
		if (!force && now - liveAt < LIVE_INTERVAL_MS) return false
		liveAt = now
		val current = task ?: return false
		val complete = DailiesFeature.isComplete(current, now)
		val progress = DailiesFeature.currentProgress(current, now)
		val remaining = DailiesFeature.remainingMs(current, now)
		val status = when {
			complete && remaining != null -> "Done · ${if (current.reset.isCooldown) "ready" else "resets"} in ${DurationText.format(remaining)}"
			complete -> "Done"
			progress > 0 -> "In progress · $progress/${current.target}"
			current.reset.isCooldown -> "Ready"
			else -> "Open"
		}
		val remainingLabel = if (current.reset.isCooldown && complete && remaining != null) "ready in ${DurationText.format(remaining)}" else "ready now"
		val changed = status != statusText || remainingLabel != remainingText || complete != liveComplete || progress != liveProgress
		statusText = status
		remainingText = remainingLabel
		liveComplete = complete
		liveProgress = progress
		return changed
	}

	private fun refreshAll() {
		syncState()
		refreshLive(force = true)
		layoutAll()
	}

	private fun setFieldText(field: EditBox, value: String) {
		if (field.value == value) return
		field.value = value
		field.moveCursorToStart(false)
	}

	// ── Actions ──────────────────────────────────────────────────────────────

	private fun stepProgress(direction: Int) {
		val current = task ?: return
		DailiesFeature.setProgress(current, DailiesFeature.currentProgress(current) + direction)
		refreshAll()
	}

	private fun applyCooldownText() {
		val ms = DurationText.parse(cooldownField.value)
		if (ms == null) {
			cooldownMessage = "Enter a duration such as 1h 41m, 101m, 1:41 or 2d."
			cooldownError = true
			layoutAll()
			return
		}
		applyCooldown(ms)
	}

	private fun applyCooldown(ms: Long) {
		val current = task ?: return
		val requested = (ms + MINUTE_MS / 2) / MINUTE_MS
		val minutes = requested.coerceIn(DailiesCatalog.MIN_COOLDOWN_MINUTES.toLong(), DailiesCatalog.MAX_COOLDOWN_MINUTES.toLong()).toInt()
		if (current.custom) editCustom { it.cooldownMinutes = minutes } else DailiesFeature.setCooldown(current, minutes * MINUTE_MS)
		val formatted = DurationText.formatMinutes(minutes * MINUTE_MS)
		cooldownMessage = if (requested != minutes.toLong()) "Limited to $formatted." else "Cooldown set to $formatted."
		cooldownError = false
		loadingFields = true
		setFieldText(cooldownField, formatted)
		loadingFields = false
		refreshAll()
	}

	private fun resetCooldown() {
		val current = task ?: return
		DailiesFeature.setCooldown(current, null)
		cooldownMessage = "Back to the default cooldown."
		cooldownError = false
		loadingFields = true
		setFieldText(cooldownField, DurationText.formatMinutes(current.defaultCooldownMs))
		loadingFields = false
		refreshAll()
	}

	private fun clearCooldownMessage() {
		cooldownMessage = ""
		cooldownError = false
		layoutAll()
	}

	private fun applyReadyText() {
		val current = task ?: return
		val ms = DurationText.parse(readyField.value)
		if (ms == null) {
			readyMessage = "Enter how long until it is ready, e.g. 45m or 1h 10m."
			readyError = true
			layoutAll()
			return
		}
		DailiesFeature.setRemaining(current, ms)
		readyMessage = if (ms > cooldownMs) "Limited to the cooldown of ${DurationText.formatMinutes(cooldownMs)}." else "Ready again in ${DurationText.format(ms)}."
		readyError = false
		loadingFields = true
		readyField.value = ""
		loadingFields = false
		refreshAll()
	}

	private fun clearReadyMessage() {
		readyMessage = ""
		readyError = false
		layoutAll()
	}

	private fun saveName(value: String) {
		val clean = DailiesCatalog.sanitizeName(value)
		nameError = clean.isBlank()
		nameField.setTextColor(if (nameError) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_PRIMARY)
		if (nameError) {
			layoutAll()
			return
		}
		if (clean != custom?.name) editCustom { it.name = clean } else layoutAll()
	}

	/** Saves a changed copy of the custom task; the feature normalizes and stores it. */
	private fun editCustom(change: (DailyCustomTask) -> Unit) {
		val current = DailiesFeature.customTask(taskId) ?: return
		DailiesFeature.saveCustom(current.copy().also(change))
		refreshAll()
	}

	private fun deleteTask() {
		if (!confirmDelete) {
			confirmDelete = true
			return
		}
		DailiesFeature.deleteCustom(taskId)
		onClose()
	}

	// ── Layout ───────────────────────────────────────────────────────────────

	private fun layoutAll() {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val windowWidth = (width - margin * 2).coerceIn(1, MAX_WINDOW_WIDTH)
		frameLeft = (width - windowWidth) / 2
		frameRight = frameLeft + windowWidth
		// The window grows with its content up to the screen height; the content height comes from the previous pass.
		repeat(2) {
			val chrome = XclipsenScreenChrome.HEADER_HEIGHT + XclipsenScreenChrome.FOOTER_HEIGHT + XclipsenUiTokens.SPACING_XS * 2
			val windowHeight = (contentHeight + chrome).coerceIn(chrome + 1, (height - margin * 2).coerceAtLeast(chrome + 1))
			frameTop = ((height - windowHeight) / 2).coerceAtLeast(0)
			frameBottom = frameTop + windowHeight
			viewportTop = frameTop + XclipsenScreenChrome.HEADER_HEIGHT + XclipsenUiTokens.SPACING_XS
			viewportBottom = frameBottom - XclipsenScreenChrome.FOOTER_HEIGHT - XclipsenUiTokens.SPACING_XS
			bodyScroll = bodyScroll.coerceIn(0, (contentHeight - (viewportBottom - viewportTop)).coerceAtLeast(0))
			placeBody()
		}
		XclipsenScreenChrome.layoutFooter(frameRight, frameBottom, backButton)
	}

	private fun placeBody() {
		texts.clear()
		descriptionLines.clear()
		placed.clear()
		val current = task
		val left = frameLeft + XclipsenUiTokens.SPACING_MD
		val contentRight = frameRight - XclipsenUiTokens.SPACING_MD - SCROLLBAR_INSET
		val contentWidth = (contentRight - left).coerceAtLeast(1)
		var y = viewportTop + 2 - bodyScroll

		fun place(widget: AbstractWidget, x: Int, top: Int, w: Int) {
			widget.setRectangle(w.coerceAtLeast(1), XclipsenUiTokens.CONTROL_HEIGHT, x, top)
			placed += widget
		}
		fun text(value: String, x: Int, top: Int, color: Int) {
			texts += BodyText(XclipsenControlRenderer.trimToWidth(font, value, contentRight - x), x, top, color)
		}
		fun caption(value: String, trailing: String? = null) {
			texts += BodyText(value, left, y + 3, XclipsenUiTokens.TEXT_MUTED, caption = true)
			if (trailing != null) text(trailing, contentRight - font.width(trailing), y + 3, XclipsenUiTokens.TEXT_MUTED)
			y += CAPTION_HEIGHT
		}
		fun note(value: String, error: Boolean) {
			texts += BodyText(value, left, y + 1, XclipsenUiTokens.TEXT_MUTED, status = true, error = error, maxWidth = contentWidth)
			y += NOTE_HEIGHT
		}
		fun chips(items: List<Pair<AbstractWidget, Int>>) {
			y = DailiesEditUi.flow(items, left, contentRight, y, GAP) { widget, x, top, w -> place(widget, x, top, w) } + ROW_SPACING
		}

		if (current != null) {
			// Task header: icon and name, then group and reset, then the wrapped description.
			iconX = left
			iconY = y
			text(current.name, left + 20, y + 4, XclipsenUiTokens.TEXT_WHITE)
			y += 20
			val groupLabel = current.group.label
			text(groupLabel, left, y, DailiesEditUi.groupColor(current.group))
			text(" · ${current.reset.label}", left + font.width(groupLabel), y, XclipsenUiTokens.TEXT_MUTED)
			y += NOTE_HEIGHT
			descriptionX = left
			for (line in font.split(Component.literal(current.description), contentWidth)) {
				descriptionLines += line to y
				y += NOTE_HEIGHT
			}

			y += SECTION_GAP
			caption("Tracking")
			if (contentWidth >= STACK_WIDTH) {
				val half = (contentWidth - GAP) / 2
				place(enabledToggle, left, y, half)
				place(reminderToggle, left + half + GAP, y, contentWidth - half - GAP)
			} else {
				place(enabledToggle, left, y, contentWidth)
				y += XclipsenUiTokens.CONTROL_HEIGHT + GAP
				place(reminderToggle, left, y, contentWidth)
			}
			y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING

			y += SECTION_GAP
			caption("Status")
			note(statusText, error = false)
			val markWidth = MARK_WIDTH.coerceAtMost(contentWidth)
			place(markButton, left, y, markWidth)
			if (current.target > 1) {
				val stepSize = XclipsenUiTokens.CONTROL_HEIGHT
				val progressText = "$liveProgress/${current.target}"
				val minusLeft = left + markWidth + GAP * 2
				place(minusButton, minusLeft, y, stepSize)
				val textLeft = minusLeft + stepSize + GAP * 2
				text(progressText, textLeft, y + 6, XclipsenUiTokens.TEXT_PRIMARY)
				place(plusButton, textLeft + font.width("${current.target}/${current.target}") + GAP * 2, y, stepSize)
				minusButton.active = liveProgress > 0
				plusButton.active = liveProgress < current.target
			}
			y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING

			if (current.reset.isCooldown) {
				y += SECTION_GAP
				caption("Cooldown", if (cooldownOverridden) "(custom)" else null)
				val applyWidth = APPLY_WIDTH.coerceAtMost(contentWidth / 3)
				place(cooldownField, left, y, contentWidth - applyWidth - GAP)
				place(applyCooldownButton, contentRight - applyWidth, y, applyWidth)
				y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
				if (cooldownMessage.isNotBlank()) note(cooldownMessage, cooldownError) else note(COOLDOWN_HINT, error = false)
				val presetItems = ArrayList<Pair<AbstractWidget, Int>>()
				presets.forEachIndexed { index, (label, _) -> presetItems += presetChips[index] to font.width(label) + DailiesEditUi.TEXT_PADDING + 4 }
				if (!current.custom) presetItems += defaultChip to font.width("Default (${DurationText.formatMinutes(current.defaultCooldownMs)})") + DailiesEditUi.TEXT_PADDING
				chips(presetItems)

				y += SECTION_GAP
				caption("Ready in", remainingText)
				val setWidth = SET_WIDTH.coerceAtMost(contentWidth / 4)
				val readyNowWidth = READY_NOW_WIDTH.coerceAtMost(contentWidth / 3)
				place(readyField, left, y, contentWidth - setWidth - readyNowWidth - GAP * 2)
				place(setReadyButton, contentRight - readyNowWidth - GAP - setWidth, y, setWidth)
				place(readyNowButton, contentRight - readyNowWidth, y, readyNowWidth)
				y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
				if (readyMessage.isNotBlank()) note(readyMessage, readyError) else note("Claimed it without the mod noticing? Enter the time left.", error = false)
			}

			if (current.id == DailiesCatalog.HONEY_TREES) {
				y += SECTION_GAP
				caption("Contest goal")
				chips(goalChips.map { (bracket, chip) -> chip to font.width(bracket.label) + DailiesEditUi.TEXT_PADDING + 4 })
				note("Lathering is advised only until the contest reaches this bracket.", error = false)
			}

			if (current.custom && custom != null) {
				y += SECTION_GAP
				caption("Name")
				place(nameField, left, y, contentWidth)
				y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
				if (nameError) note("Enter a name; the last valid name is kept.", error = true)

				y += SECTION_GAP
				caption("Group")
				chips(groupChips.map { (group, chip) -> chip to font.width(group.label) + DailiesEditUi.ICON_TEXT_PADDING })

				y += SECTION_GAP
				caption("Reset")
				chips(resetChips.map { (reset, chip) -> chip to font.width(reset.shortLabel) + DailiesEditUi.TEXT_PADDING + 6 })

				y += SECTION_GAP
				caption("Icon")
				chips(iconChips.map { it to DailiesEditUi.ICON_CHIP_WIDTH })

				y += SECTION_GAP
				place(deleteButton, left, y, DELETE_WIDTH.coerceAtMost(contentWidth))
				y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
			}
		}
		contentHeight = y + bodyScroll - viewportTop + 2

		for (widget in bodyWidgets) {
			widget.visible = widget in placed && widget.y >= viewportTop && widget.bottom <= viewportBottom
		}
	}

	private data class BodyText(
		val text: String,
		val x: Int,
		val y: Int,
		val color: Int,
		val caption: Boolean = false,
		val status: Boolean = false,
		val error: Boolean = false,
		val maxWidth: Int = 0,
	)

	private companion object {
		const val TITLE = "Daily Task"
		const val COOLDOWN_HINT = "e.g. 1h 41m · 101m · 1:41 · 2d"
		const val MAX_DURATION_LENGTH = 32
		const val MINUTE_MS = 60_000L
		const val HOUR_MS = 60L * MINUTE_MS
		const val LIVE_INTERVAL_MS = 1_000L
		const val MAX_WINDOW_WIDTH = 380
		const val GAP = XclipsenUiTokens.SPACING_XS
		const val ROW_SPACING = 3
		const val SECTION_GAP = 6
		const val CAPTION_HEIGHT = 14
		const val NOTE_HEIGHT = 11
		const val SCROLLBAR_INSET = 5
		const val SCROLL_STEP = 18
		const val STACK_WIDTH = 220
		const val MARK_WIDTH = 90
		const val APPLY_WIDTH = 56
		const val SET_WIDTH = 44
		const val READY_NOW_WIDTH = 72
		const val DELETE_WIDTH = 130

		/** Pot of Honeycomb attract times: Jumbo with and without the Beekeeper buff, Family and Fun-Sized. */
		val HONEY_PRESETS: List<Pair<String, Long>> = listOf(
			"12m" to 12L * MINUTE_MS,
			"15m" to 15L * MINUTE_MS,
			"24m" to 24L * MINUTE_MS,
			"30m" to 30L * MINUTE_MS,
			"48m" to 48L * MINUTE_MS,
			"1h" to HOUR_MS,
		)

		val PRESETS: List<Pair<String, Long>> = listOf(
			"30m" to 30L * MINUTE_MS,
			"1h" to HOUR_MS,
			"2h" to 2L * HOUR_MS,
			"12h" to 12L * HOUR_MS,
			"24h" to 24L * HOUR_MS,
			"48h" to 48L * HOUR_MS,
		)
	}
}
