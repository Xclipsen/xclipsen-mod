package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.DailiesCatalog.Group
import de.xclipsen.ircbridge.DailiesCatalog.Reset
import de.xclipsen.ircbridge.DailiesCatalog.Task
import de.xclipsen.ircbridge.settings.ChipAction
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.SettingsFormBuilder
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.EnumMap
import java.util.EnumSet
import java.util.Locale
import java.util.UUID

/**
 * The Dailies on the Nebula sub-screen base. The list shows the tasks grouped by island in one of two modes: the
 * overview (the enabled tasks; the checkbox marks a task done, a double-click too; the filter tool shows all, only open
 * ones or the current island's) and Choose (every task; the checkbox enables it for the overview and the HUD, a group's
 * checkbox all of its shown tasks; the filter tool narrows by group or to enabled tasks, the bulk tool enables the
 * recommended or the shown tasks). The detail pane shows the selected task: its state with the button that ticks it off,
 * what it is about, reminder, cooldown and ready timer, the honey contest and, for a task of the player's own, name,
 * group, reset and icon; such a task can also be dragged into another group.
 *
 * Every change goes straight to [DailiesFeature], is saved shortly after and can be undone ([DailiesUndo]). The screen is local: nothing here opens a container or sends packets.
 */
class DailiesScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.DAILIES, "Dailies", "Search dailies (Ctrl+F)", menuTab = XclipsenMenuTab.DAILIES) {
	private enum class Mode { OVERVIEW, CHOOSE }

	/** What the overview shows; kept for the session so reopening shows the same view. */
	enum class Filter(val label: String) {
		ALL("All enabled"),
		OPEN("Open only"),
		HERE("This island"),
	}

	private var mode = Mode.OVERVIEW
	private var groupFilter: Group? = null
	private var enabledOnly = false
	private val items = HashMap<String, XclipsenNebulaList.Item>()
	private val stacks = HashMap<Item, ItemStack>()
	private val groupTasks = EnumMap<Group, List<Task>>(Group::class.java)
	private var shownTaskIds: List<String> = emptyList()
	private var builtRevision = -1L
	private var caption = ""
	private var tickCounter = 0

	// The selected task's form: its id, the typed durations and the notes, refreshed on changes and once per second.
	private var formTaskId: String? = null
	private var cooldownDraft = ""
	private var readyDraft = ""
	private var cooldownNote: String? = null
	private var cooldownError = false
	private var readyNote: String? = null
	private var readyError = false
	private var statusNote = ""
	private var headTitle = ""
	private var doneLabel = ""
	private var infoNote = ""
	/** The honey contest or the pest traps, in several lines. */
	private var liveNote = ""
	private var cooldownSetting: TextSetting? = null
	private var readySetting: TextSetting? = null
	private var nameSetting: TextSetting? = null
	// The selected group's form notes.
	private var groupIslandsNote = ""
	private var groupSummaryNote = ""

	private val undo = undoFor(mod.activePlayerProfileId())
	/** What was there before a wipe over the checkboxes, which is one step; null while there is none. */
	private var wipeStart: Map<String, String>? = null
	/** Ticks until the changes are saved, and until a typed cooldown counts; 0 for nothing to do. */
	private var saveTicks = 0
	private var typingTicks = 0

	private val filterTool = ListTool(XclipsenIcon.FILTER, "Filter the list.") { openFilterMenu() }
	private val bulkTool = ListTool(XclipsenIcon.CHECK, "Enable or disable many dailies at once.", { mode == Mode.CHOOSE }) { openBulkMenu() }

	private val deleteAction = FooterAction(
		"Delete",
		XclipsenIcon.TRASH,
		XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
		tooltip = "Delete the selected task of your own (Delete key). Ctrl+Z brings it back.",
		enabled = { selectedTask()?.custom == true },
		action = ::deleteSelected,
	)

	init {
		refreshList()
		selectItem(firstTaskItem(), open = false)
		refreshSubtitle(System.currentTimeMillis())
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Undo",
			tooltip = "Take back the last change (Ctrl+Z). Ctrl+Y brings it back.",
			enabled = { undo.canUndo },
			action = { onUndo(redo = false) },
		),
		deleteAction,
		FooterAction(
			"Choose",
			tooltip = "Choose which dailies the overview and the HUD show.",
			selected = { mode == Mode.CHOOSE },
			action = { setMode(if (mode == Mode.CHOOSE) Mode.OVERVIEW else Mode.CHOOSE) },
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Close the Dailies; every change is kept as you make it.",
			action = ::onClose,
		),
	)

	override fun listTools(): List<ListTool> = listOf(
		ListTool(XclipsenIcon.PLUS, "Create your own task, named after the search text if there is one.", action = ::createTask),
		filterTool,
		bulkTool,
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = when {
		mode == Mode.CHOOSE -> "No task matches the filter"
		DailiesFeature.selectedTasks().isEmpty() -> "No dailies chosen yet"
		filter == Filter.OPEN -> "All done!"
		filter == Filter.HERE -> "None for this island"
		else -> "Nothing here"
	}

	override fun emptyDetailText(): String =
		if (mode == Mode.OVERVIEW && DailiesFeature.selectedTasks().isEmpty()) "Press Choose to pick the dailies you do." else "Select a daily."

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		if (typingTicks > 0) applyTyped(finished = false)
		cooldownError = false
		readyError = false
		cooldownNote = null
		readyNote = null
		val key = item?.key as? String
		panel.setForm(
			when {
				key == null -> null
				key.startsWith(TASK_PREFIX) -> taskForm(key.removePrefix(TASK_PREFIX))
				else -> groupForm(Group.valueOf(key.removePrefix(GROUP_PREFIX)))
			},
		)
	}

	/** A double-click marks a task done or open (overview) or enables it (Choose); on a group it expands or collapses. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		val key = item.key as String
		if (key.startsWith(GROUP_PREFIX)) onListExpand(item) else onListCheck(item)
	}

	override fun onListCheck(item: XclipsenNebulaList.Item) {
		val key = item.key as String
		if (key.startsWith(GROUP_PREFIX)) {
			val group = Group.valueOf(key.removePrefix(GROUP_PREFIX))
			val ids = groupTasks[group].orEmpty().map(Task::id)
			edit { DailiesFeature.setSelected(ids, ids.any { !DailiesFeature.isSelected(it) }) }
		} else {
			val task = DailiesFeature.task(key.removePrefix(TASK_PREFIX)) ?: return
			edit { if (mode == Mode.OVERVIEW) DailiesFeature.toggleComplete(task) else DailiesFeature.setSelected(task.id, !DailiesFeature.isSelected(task.id)) }
		}
		afterChange()
	}

	override fun onListChecked() {
		wipeStart?.let { undo.record(it, DailiesState.read(mod.config()), System.currentTimeMillis()) }
		wipeStart = null
	}

	/** A task of the player's own was dragged into another group. */
	override fun onListDrop(items: List<XclipsenNebulaList.Item>, slot: Int, copy: Boolean) {
		val group = list.visibleItems().take(slot).lastOrNull()?.let(::groupOf) ?: return
		val task = (items.firstOrNull()?.key as? String)?.let { DailiesFeature.task(it.removePrefix(TASK_PREFIX)) }?.takeIf { it.group != group } ?: return
		editCustom(task.id) { it.group = group.name }
		collapsed.remove(group)
		afterChange()
		setStatus("Moved ${task.name} to ${group.label}.", error = false)
	}

	private fun groupOf(item: XclipsenNebulaList.Item): Group? {
		val key = item.key as String
		return if (key.startsWith(GROUP_PREFIX)) Group.valueOf(key.removePrefix(GROUP_PREFIX)) else DailiesFeature.task(key.removePrefix(TASK_PREFIX))?.group
	}

	override fun onListDelete(): Boolean {
		deleteSelected()
		return true
	}

	override fun onUndo(redo: Boolean): Boolean {
		if (typingTicks > 0) applyTyped(finished = false)
		val changed = if (redo) undo.redo(mod.config()) else undo.undo(mod.config())
		if (changed == null) {
			setStatus(if (redo) "Nothing to redo." else "Nothing to undo.", error = false)
			return true
		}
		DailiesFeature.onRestored()
		saveTicks = EditSteps.LONG_DELAY_TICKS
		val open = isDetailOpen()
		refreshList()
		// What the step was about is shown, unless it was about several tasks.
		val selected = (list.selected?.key as? String)?.removePrefix(TASK_PREFIX)
		if (selected !in changed) changed.singleOrNull()?.let { items[TASK_PREFIX + it] }?.let { selectItem(it, open) }
		onListSelect(list.selected)
		refreshSubtitle(System.currentTimeMillis())
		setStatus(if (redo) "Redone." else "Undone. Ctrl+Y brings it back.", error = false)
		return true
	}

	override fun onListExpand(item: XclipsenNebulaList.Item) {
		val key = item.key as String
		if (!key.startsWith(GROUP_PREFIX)) return
		val group = Group.valueOf(key.removePrefix(GROUP_PREFIX))
		if (!collapsed.add(group)) collapsed.remove(group)
		refreshList()
	}

	override fun openEntry(key: String) {
		val task = DailiesFeature.task(key) ?: return
		filter = Filter.ALL
		collapsed.remove(task.group)
		refreshList()
		items[TASK_PREFIX + key]?.let { selectItem(it, open = true) }
		list.ensureSelectedVisible()
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		val key = item.key as String
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		if (key.startsWith(GROUP_PREFIX)) {
			val group = Group.valueOf(key.removePrefix(GROUP_PREFIX))
			entries += XclipsenContextMenu.Action("Enable all") { setGroupSelected(group, true) }
			entries += XclipsenContextMenu.Action("Disable all") { setGroupSelected(group, false) }
			if (mode == Mode.OVERVIEW) entries += XclipsenContextMenu.Action("Choose dailies of this group") { chooseGroup(group) }
		} else {
			val task = DailiesFeature.task(key.removePrefix(TASK_PREFIX)) ?: return
			val now = System.currentTimeMillis()
			val complete = DailiesFeature.isComplete(task, now)
			entries += XclipsenContextMenu.Action(doneLabel(task, complete)) {
				edit { DailiesFeature.toggleComplete(task) }
				afterChange()
			}
			entries += XclipsenContextMenu.Separator
			entries += XclipsenContextMenu.Action("Enabled", checked = DailiesFeature.isSelected(task.id)) {
				edit { DailiesFeature.setSelected(task.id, !DailiesFeature.isSelected(task.id)) }
				afterChange()
			}
			entries += XclipsenContextMenu.Action("Ready reminder", checked = DailiesFeature.reminderEnabled(task.id)) {
				edit { DailiesFeature.setReminderEnabled(task.id, !DailiesFeature.reminderEnabled(task.id)) }
				afterChange()
			}
			if (task.custom) {
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", danger = true) { pressFooterAction(deleteAction) }
			}
		}
		openContextMenu(mouseX, mouseY, entries)
	}

	override fun onListSearchChanged() {
		refreshList()
	}

	override fun onFormValueChanged() {
		refreshList()
		refreshNotes(System.currentTimeMillis())
	}

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_S && input.hasControlDown()) {
			save(closing = false)
			setStatus("Saved.", error = false)
			return true
		}
		return false
	}

	/** Refreshes the rows when a task changed and the timers once per second. */
	override fun tick() {
		super.tick()
		if (DailiesFeature.revision != builtRevision) refreshList()
		if (typingTicks > 0 && --typingTicks == 0) applyTyped(finished = false)
		if (saveTicks > 0 && --saveTicks == 0) DailiesFeature.flushSettings()
		if (++tickCounter % LIVE_TICKS != 0) return
		val now = System.currentTimeMillis()
		refreshList()
		refreshSubtitle(now)
		refreshNotes(now)
	}

	override fun save(closing: Boolean): Boolean {
		if (typingTicks > 0) applyTyped(finished = false)
		saveTicks = 0
		DailiesFeature.flushSettings()
		notifyParentConfigChanged()
		return true
	}

	// endregion

	// region Forms

	private fun taskForm(taskId: String): SettingsForm? {
		val task = DailiesFeature.task(taskId) ?: return null
		formTaskId = taskId
		cooldownDraft = DurationText.formatMinutes(DailiesFeature.cooldownMs(task))
		readyDraft = ""
		nameSetting = null
		cooldownSetting = null
		readySetting = null
		refreshNotes(System.currentTimeMillis())
		return settingsForm {
			group {
				summary(
					{ headTitle }, { statusNote }, { current(taskId)?.let { stack(it.icon) } }, { doneLabel },
					description = "Ticks the task off or opens it again, like the checkbox in the list.",
				) { edit { current(taskId)?.let(DailiesFeature::toggleComplete) } }
				paragraph { task.description }
				note({ infoNote })
				if (task.target > 1) {
					intSlider(
						"Progress",
						0,
						task.target,
						1,
						{ current(taskId)?.let { DailiesFeature.currentProgress(it) } ?: 0 },
						{ _, value -> edit(joins = true) { current(taskId)?.let { DailiesFeature.setProgress(it, value) } } },
						format = { "$it/${task.target}" },
					)
				}
				toggle(
					"Enabled",
					{ DailiesFeature.isSelected(taskId) },
					{ _, value -> edit { DailiesFeature.setSelected(taskId, value) } },
					description = "Show this task in the overview and the Dailies HUD.",
				)
				toggle(
					"Ready reminder",
					{ DailiesFeature.reminderEnabled(taskId) },
					{ _, value -> edit { DailiesFeature.setReminderEnabled(taskId, value) } },
					description = "Announce this task in chat when it is ready again. Needs the Dailies reminders in the module settings.",
				)
			}
			if (task.custom) ownTaskGroup(taskId)
			if (taskId == DailiesCatalog.HONEY_TREES) {
				group("Contest") {
					paragraph { liveNote }
					chips(
						{ DailiesHoneyTrees.Bracket.goals },
						DailiesHoneyTrees.Bracket::label,
						{ _, bracket -> DailiesHoneyTrees.goal(mod.config()) == bracket },
						{ _, bracket -> edit { DailiesFeature.setHoneyGoal(bracket) } },
						label = "Goal",
						description = "Lathering is advised only until the contest reaches this bracket.",
					)
				}
			} else if (taskId == DailiesCatalog.PEST_TRAPS) {
				group("Traps") { paragraph { liveNote } }
			}
			if (task.reset.isCooldown || task.custom) timerGroup(task)
		}
	}

	/** The cooldown, typed or from a chip, and the time left when the mod missed that the task was done. */
	private fun SettingsFormBuilder.timerGroup(task: Task) = group("Timer") {
		val taskId = task.id
		val hasTimer: (BridgeConfig) -> Boolean = { current(taskId)?.reset?.isCooldown == true }
		cooldownSetting = text(
			"Cooldown",
			{ cooldownDraft },
			{ _, value ->
				cooldownDraft = value
				cooldownNote = null
				typingTicks = TYPING_TICKS
			},
			placeholder = COOLDOWN_HINT,
			maxLength = MAX_DURATION_LENGTH,
			description = "How long the task takes to come back after you did it, such as 1h 41m, 101m, 1:41 or 2d.",
			visibleWhen = hasTimer,
			onSubmit = { applyTyped(finished = true) },
		)
		note({ cooldownNote }, { cooldownError })
		chips(
			{ presets(task) },
			{ ms -> DurationText.formatMinutes(ms) + if (!task.custom && ms == task.defaultCooldownMs) " (default)" else "" },
			{ _, ms -> current(taskId)?.let(DailiesFeature::cooldownMs) == ms },
			{ _, ms -> applyCooldown(taskId, ms) },
			visibleWhen = hasTimer,
		)
		readySetting = text(
			"Ready in",
			{ readyDraft },
			{ _, value ->
				readyDraft = value
				readyNote = null
			},
			placeholder = READY_HINT,
			maxLength = MAX_DURATION_LENGTH,
			description = "Did it without the mod noticing? Type the time left and press Enter.",
			visibleWhen = hasTimer,
			onSubmit = { applyReadyText(taskId) },
		)
		note({ readyNote }, { readyError })
		if (task.custom) note({ if (hasTimer(it)) null else "Choose Cooldown above to use a timer." })
	}

	private fun SettingsFormBuilder.ownTaskGroup(taskId: String) = group("Your task") {
		nameSetting = text(
			"Name",
			{ DailiesFeature.customTask(taskId)?.name.orEmpty() },
			{ _, value -> editCustom(taskId, joins = true) { it.name = DailiesCatalog.sanitizeName(value) } },
			placeholder = "Task name",
			maxLength = DailiesCatalog.MAX_NAME_LENGTH,
			validate = { if (DailiesCatalog.sanitizeName(it).isBlank()) "Enter a name; the last valid name is kept." else null },
		)
		chips(
			{ Reset.entries },
			Reset::shortLabel,
			{ _, reset -> current(taskId)?.reset == reset },
			{ _, reset -> setReset(taskId, reset) },
			label = "Comes back",
			description = "Changing it clears the current progress.",
		)
		dropdown(
			"Group",
			Group.entries,
			Group::label,
			{ current(taskId)?.group ?: Group.CUSTOM },
			{ _, value -> editCustom(taskId) { it.group = value.name } },
			description = "You can also drag the task to another group in the list.",
		)
		dropdown(
			"Icon",
			DailiesCatalog.CustomIcon.entries,
			DailiesCatalog.CustomIcon::label,
			{ _ -> DailiesFeature.customTask(taskId)?.icon?.let { name -> DailiesCatalog.CustomIcon.entries.firstOrNull { it.name == name } } ?: DailiesCatalog.CustomIcon.PAPER },
			{ _, value -> editCustom(taskId) { it.icon = value.name } },
		)
	}

	private fun groupForm(group: Group): SettingsForm {
		formTaskId = null
		refreshGroupNotes(group)
		return settingsForm {
			group(group.label) {
				paragraph { groupIslandsNote }
				note({ groupSummaryNote })
				actions(
					ChipAction({ "Enable all" }) { setGroupSelected(group, true) },
					ChipAction({ "Disable all" }) { setGroupSelected(group, false) },
					ChipAction({ "Choose" }, isOn = { mode == Mode.CHOOSE && groupFilter == group }) { chooseGroup(group) },
					description = "For every ${group.label} task the list shows. Choose lists all tasks of this group.",
				)
			}
		}
	}

	/** The cooldowns offered as chips: the usual ones and the task's own. */
	private fun presets(task: Task): List<Long> {
		val usual = if (task.id == DailiesCatalog.HONEY_TREES) HONEY_PRESETS else PRESETS
		return if (task.custom) usual else (usual + task.defaultCooldownMs).distinct().sorted()
	}

	// endregion

	// region Actions

	/** Runs one change of the player and makes it an undo step; with [joins] a quick series (typing, a slider) is one. */
	private fun <T> edit(joins: Boolean = false, change: () -> T): T {
		val before = DailiesState.read(mod.config())
		val result = change()
		if (!isChecking()) {
			undo.record(before, DailiesState.read(mod.config()), System.currentTimeMillis(), joins)
		} else if (wipeStart == null) {
			wipeStart = before
		}
		saveTicks = EditSteps.LONG_DELAY_TICKS
		return result
	}

	/** Takes the typed cooldown; a duration that is not finished yet is only an error once the player stopped typing. */
	private fun applyTyped(finished: Boolean) {
		typingTicks = 0
		val taskId = formTaskId ?: return
		val task = current(taskId)?.takeIf { it.reset.isCooldown } ?: return
		val ms = DurationText.parse(cooldownDraft)
		cooldownError = ms == null
		when {
			ms == null -> cooldownNote = "Type a duration such as 1h 41m, 101m, 1:41 or 2d."
			finished || ms != DailiesFeature.cooldownMs(task) -> applyCooldown(taskId, ms, retype = finished)
		}
	}

	private fun applyCooldown(taskId: String, ms: Long, retype: Boolean = true) {
		val task = current(taskId) ?: return
		val requested = (ms + MINUTE_MS / 2) / MINUTE_MS
		val minutes = requested.coerceIn(DailiesCatalog.MIN_COOLDOWN_MINUTES.toLong(), DailiesCatalog.MAX_COOLDOWN_MINUTES.toLong()).toInt()
		if (task.custom) editCustom(taskId) { it.cooldownMinutes = minutes } else edit { DailiesFeature.setCooldown(task, minutes * MINUTE_MS) }
		val formatted = DurationText.formatMinutes(minutes * MINUTE_MS)
		cooldownNote = if (requested != minutes.toLong()) "Limited to $formatted." else null
		cooldownError = false
		typingTicks = 0
		if (retype) showDraft(formatted, null) { cooldownDraft = it }
	}

	private fun applyReadyText(taskId: String) {
		val task = current(taskId) ?: return
		val ms = DurationText.parse(readyDraft)
		readyError = ms == null
		if (ms == null) {
			readyNote = "Type how long until it is ready, e.g. 45m or 1h 10m."
			return
		}
		edit { DailiesFeature.setRemaining(task, ms) }
		readyNote = "Ready again in ${DurationText.format(ms)}."
		showDraft("", readySetting) { readyDraft = it }
	}

	/** Puts [text] into a duration field (the fields are recreated from the drafts) and keeps [focus] focused. */
	private fun showDraft(text: String, focus: TextSetting?, store: (String) -> Unit) {
		store(text)
		panel.reload()
		focus?.let(panel::focusTextLater)
	}

	private fun setReset(taskId: String, reset: Reset) {
		if (current(taskId)?.reset == reset) return
		editCustom(taskId) { it.reset = reset.name }
		// The timer's field had no cooldown to show before.
		current(taskId)?.let { task -> showDraft(DurationText.formatMinutes(DailiesFeature.cooldownMs(task)), null) { cooldownDraft = it } }
	}

	/** Saves a changed copy of the custom task; the feature normalizes and stores it. */
	private fun editCustom(taskId: String, joins: Boolean = false, change: (DailyCustomTask) -> Unit) {
		val custom = DailiesFeature.customTask(taskId) ?: return
		edit(joins) { DailiesFeature.saveCustom(custom.copy().also(change)) }
	}

	private fun createTask() {
		val name = list.searchField?.value?.trim().orEmpty().ifBlank { DEFAULT_TASK_NAME }
		val custom = edit { DailiesFeature.createCustom(name) }
		if (custom == null) {
			val atLimit = DailiesFeature.allTasks().count(Task::custom) >= DailiesCatalog.MAX_CUSTOM_TASKS
			setStatus(if (atLimit) "You can have at most ${DailiesCatalog.MAX_CUSTOM_TASKS} custom tasks." else "Could not create the task.", error = true)
			return
		}
		collapsed.remove(Group.CUSTOM)
		// Clear the search so the new task shows up; the responder rebuilds the rows.
		list.searchField?.value = ""
		refreshList()
		items[TASK_PREFIX + custom.id]?.let { selectItem(it, open = true) }
		nameSetting?.let(panel::focusTextLater)
		setStatus("Added ${custom.name}. Name it and pick its reset.", error = false)
	}

	private fun deleteSelected() {
		val task = selectedTask()?.takeIf(Task::custom) ?: return
		edit { DailiesFeature.deleteCustom(task.id) }
		refreshList()
		setStatus("Deleted ${task.name}. Ctrl+Z brings it back.", error = false)
	}

	private fun setGroupSelected(group: Group, selected: Boolean) {
		val ids = groupTasks[group].orEmpty().map(Task::id)
		if (ids.isEmpty()) return
		edit { DailiesFeature.setSelected(ids, selected) }
		setStatus("${if (selected) "Enabled" else "Disabled"} ${plural(ids.size, "${group.label} task")}.", error = false)
		afterChange()
	}

	private fun chooseGroup(group: Group) {
		groupFilter = group
		enabledOnly = false
		setMode(Mode.CHOOSE)
	}

	private fun enableRecommended() {
		val before = DailiesCatalog.recommendedIds.count(DailiesFeature::isSelected)
		edit { DailiesFeature.setSelected(DailiesCatalog.recommendedIds, true) }
		val added = DailiesCatalog.recommendedIds.count(DailiesFeature::isSelected) - before
		setStatus(if (added > 0) "Enabled ${plural(added, "recommended task")}." else "All recommended tasks are already enabled.", error = false)
		afterChange()
	}

	private fun setShown(selected: Boolean) {
		if (shownTaskIds.isEmpty()) return
		val before = shownTaskIds.count(DailiesFeature::isSelected)
		edit { DailiesFeature.setSelected(shownTaskIds, selected) }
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

	private fun setMode(next: Mode) {
		if (mode == next) return
		clearStatus()
		mode = next
		val previous = list.selected
		refreshList()
		if (list.selected == null) selectItem(firstTaskItem(), open = false) else if (previous !== list.selected) onListSelect(list.selected)
		panel.form?.let { panel.reload() }
		refreshSubtitle(System.currentTimeMillis())
	}

	private fun openFilterMenu() {
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		if (mode == Mode.OVERVIEW) {
			for (entry in Filter.entries) {
				entries += XclipsenContextMenu.Action(entry.label, checked = filter == entry) {
					filter = entry
					refreshList()
				}
			}
		} else {
			entries += XclipsenContextMenu.Action("All groups", checked = groupFilter == null) { setGroupFilter(null) }
			for (group in Group.entries) entries += XclipsenContextMenu.Action(group.label, checked = groupFilter == group) { setGroupFilter(group) }
			entries += XclipsenContextMenu.Separator
			entries += XclipsenContextMenu.Action("Enabled only", checked = enabledOnly) {
				enabledOnly = !enabledOnly
				refreshList()
			}
		}
		openContextMenu(filterTool.left, filterTool.top + TOOL_SIZE + 2, entries)
	}

	private fun openBulkMenu() {
		openContextMenu(
			bulkTool.left,
			bulkTool.top + TOOL_SIZE + 2,
			listOf(
				XclipsenContextMenu.Action("Enable recommended", run = ::enableRecommended),
				XclipsenContextMenu.Action("Enable shown", enabled = shownTaskIds.isNotEmpty()) { setShown(true) },
				XclipsenContextMenu.Action("Disable shown", enabled = shownTaskIds.isNotEmpty()) { setShown(false) },
			),
		)
	}

	private fun setGroupFilter(group: Group?) {
		groupFilter = group
		clearStatus()
		refreshList()
	}

	private fun afterChange() {
		refreshList()
		refreshNotes(System.currentTimeMillis())
		refreshSubtitle(System.currentTimeMillis())
	}

	// endregion

	// region Rows

	/**
	 * Rebuilds the rows of the mode and filters (cheap: once per change and once per second for the timers); a selection
	 * that disappeared moves to its group or the first task.
	 */
	private fun refreshList() {
		val now = System.currentTimeMillis()
		builtRevision = DailiesFeature.revision
		val previous = list.selected
		val query = list.query()
		val searching = query.isNotEmpty()
		val island = LocationTracker.currentIsland
		val source = if (mode == Mode.OVERVIEW) DailiesFeature.selectedTasks() else DailiesFeature.allTasks()
		val byGroup = source.groupBy(Task::group)
		val rows = ArrayList<XclipsenNebulaList.Item>()
		val shown = ArrayList<String>()
		groupTasks.clear()
		for (group in Group.entries) {
			var tasks = byGroup[group] ?: continue
			if (mode == Mode.OVERVIEW) {
				if (filter == Filter.HERE && group.islands.isNotEmpty() && island !in group.islands) continue
				if (filter == Filter.OPEN) tasks = tasks.filter { !DailiesFeature.isComplete(it, now) }
				tasks = tasks.sortedWith(compareBy<Task> { DailiesFeature.isComplete(it, now) }.thenBy { it.name })
			} else {
				if (groupFilter != null && group != groupFilter) continue
				if (enabledOnly) tasks = tasks.filter { DailiesFeature.isSelected(it.id) }
			}
			if (tasks.isEmpty()) continue
			groupTasks[group] = tasks
			val groupItem = itemFor(GROUP_PREFIX + group.name)
			rows += groupItem
			val groupMatches = searching && group.label.lowercase(Locale.ROOT).contains(query)
			val open = searching || group !in collapsed
			for (task in tasks) {
				if (!searching || groupMatches || taskMatches(task, query)) shown += task.id
				if (open) rows += itemFor(TASK_PREFIX + task.id)
			}
			fillGroupItem(groupItem, group, tasks, now, open)
		}
		for (row in rows) {
			val key = row.key as String
			if (key.startsWith(TASK_PREFIX)) DailiesFeature.task(key.removePrefix(TASK_PREFIX))?.let { fillTaskItem(row, it, now) }
		}
		shownTaskIds = shown
		val live = rows.mapTo(HashSet()) { it.key as String }
		items.keys.retainAll(live)
		list.setItems(rows)
		caption = when (mode) {
			Mode.OVERVIEW -> filter.label.uppercase(Locale.ROOT)
			Mode.CHOOSE -> "CHOOSE · ${DailiesFeature.selectedTasks().size}/${DailiesFeature.allTasks().size}"
		}
		if (previous != null && list.selected == null) {
			val key = previous.key as String
			val fallback = DailiesFeature.task(key.removePrefix(TASK_PREFIX))?.let { items[GROUP_PREFIX + it.group.name] } ?: firstTaskItem()
			if (fallback != null) selectItem(fallback, open = false) else onListSelect(null)
		}
		list.selected?.let { selected ->
			val key = selected.key as String
			if (key.startsWith(GROUP_PREFIX)) refreshGroupNotes(Group.valueOf(key.removePrefix(GROUP_PREFIX)))
		}
	}

	private fun fillGroupItem(item: XclipsenNebulaList.Item, group: Group, tasks: List<Task>, now: Long, open: Boolean) {
		item.depth = 0
		item.title = group.label
		item.subtitle = if (group.islands.isEmpty()) "Anywhere" else group.islands.joinToString(" · ", transform = ::islandName)
		item.itemIcon = stack(group.icon)
		item.expanded = open
		item.markerColor = if (mode == Mode.OVERVIEW && tasks.all { DailiesFeature.isComplete(it, now) }) XclipsenUiTokens.NEBULA_SUCCESS else XclipsenUiTokens.NEBULA_TEXT_MUTED
		if (mode == Mode.OVERVIEW) {
			item.check = null
			item.marker = "${tasks.count { DailiesFeature.isComplete(it, now) }}/${tasks.size}"
			item.tooltip = null
		} else {
			val enabled = tasks.count { DailiesFeature.isSelected(it.id) }
			item.check = when (enabled) {
				tasks.size -> XclipsenNebulaControls.Check.ON
				0 -> XclipsenNebulaControls.Check.OFF
				else -> XclipsenNebulaControls.Check.PARTIAL
			}
			item.marker = "$enabled/${tasks.size}"
			item.tooltip = GROUP_CHOOSE_TOOLTIP
		}
	}

	private fun fillTaskItem(item: XclipsenNebulaList.Item, task: Task, now: Long) {
		item.depth = 1
		item.freeDrag = task.custom
		item.title = task.name
		item.itemIcon = stack(task.icon)
		item.keywords = "${task.group.label} ${task.description}".lowercase(Locale.ROOT)
		if (item.tooltip?.string != task.description) item.tooltip = Component.literal(task.description)
		if (mode == Mode.OVERVIEW) {
			val complete = DailiesFeature.isComplete(task, now)
			val progress = DailiesFeature.currentProgress(task, now)
			item.subtitle = statusText(task, now)
			item.check = when {
				complete -> XclipsenNebulaControls.Check.ON
				progress > 0 -> XclipsenNebulaControls.Check.PARTIAL
				else -> XclipsenNebulaControls.Check.OFF
			}
			item.dimmed = complete
		} else {
			val enabled = DailiesFeature.isSelected(task.id)
			item.subtitle = chooseSubtitle(task)
			item.check = if (enabled) XclipsenNebulaControls.Check.ON else XclipsenNebulaControls.Check.OFF
			item.dimmed = !enabled
		}
	}

	private fun taskMatches(task: Task, query: String): Boolean =
		task.name.lowercase(Locale.ROOT).contains(query) ||
			task.group.label.lowercase(Locale.ROOT).contains(query) ||
			task.description.lowercase(Locale.ROOT).contains(query)

	private fun itemFor(key: String): XclipsenNebulaList.Item = items.getOrPut(key) { XclipsenNebulaList.Item(key) }

	private fun firstTaskItem(): XclipsenNebulaList.Item? = list.items.firstOrNull { (it.key as String).startsWith(TASK_PREFIX) } ?: list.items.firstOrNull()

	private fun selectedTask(): Task? = (list.selected?.key as? String)?.takeIf { it.startsWith(TASK_PREFIX) }?.let { DailiesFeature.task(it.removePrefix(TASK_PREFIX)) }

	private fun current(taskId: String): Task? = DailiesFeature.task(taskId)

	private fun stack(item: Item): ItemStack = stacks.getOrPut(item) { ItemStack(item) }

	// endregion

	// region Texts

	/** "Done · ready in 35m", "In progress · 2/5", "Ready" or "Open". */
	private fun statusText(task: Task, now: Long): String {
		val complete = DailiesFeature.isComplete(task, now)
		val progress = DailiesFeature.currentProgress(task, now)
		val remaining = DailiesFeature.remainingMs(task, now)
		return when {
			complete && remaining != null -> "Done · ${if (task.reset.isCooldown) "ready" else "resets"} in ${DurationText.format(remaining)}"
			complete -> "Done"
			progress > 0 -> "In progress · $progress/${task.target}"
			task.reset.isCooldown -> "Ready"
			else -> "Open"
		}
	}

	private fun chooseSubtitle(task: Task): String = buildString {
		if (task.custom) append("Custom · ")
		append(task.reset.shortLabel)
		if (task.reset.isCooldown) append(' ').append(DurationText.formatMinutes(DailiesFeature.cooldownMs(task)))
		if (task.target > 1) append(" · ").append(task.target).append(" steps")
		append(" · ").append(if (task.detected) "detected" else "manual")
	}

	/** Open and done counts, the daily reset and the next cooldown; once per second. */
	private fun refreshSubtitle(now: Long) {
		val selected = DailiesFeature.selectedTasks()
		if (mode == Mode.CHOOSE) {
			setSubtitle("${selected.size} of ${DailiesFeature.allTasks().size} enabled")
			return
		}
		val done = selected.count { DailiesFeature.isComplete(it, now) }
		val reset = DailiesCatalog.nextResetAt(Reset.DAILY_UTC, now)
		val next = selected.asSequence()
			.filter { it.reset.isCooldown }
			.mapNotNull { task -> DailiesFeature.remainingMs(task, now)?.let { task to it } }
			.minByOrNull { it.second }
		setSubtitle(
			buildString {
				append(selected.size - done).append(" open · ").append(done).append(" done · daily reset in ").append(DurationText.format(reset - now))
				if (next != null) append(" · next: ").append(next.first.name).append(" in ").append(DurationText.format(next.second))
			},
		)
	}

	private fun doneLabel(task: Task, complete: Boolean): String = when {
		!complete -> "Mark done"
		task.reset.isCooldown -> "Ready now"
		else -> "Mark open"
	}

	/** The selected task's live notes: its status with the time left, reset and tracking, and the honey contest or pest trap lines. */
	private fun refreshNotes(now: Long) {
		val taskId = formTaskId ?: return
		val task = DailiesFeature.task(taskId) ?: return
		val status = statusText(task, now)
		val remaining = DailiesFeature.remainingMs(task, now)
		statusNote = when {
			remaining != null -> "$status (${clock(now + remaining)})"
			!task.reset.isCooldown -> DailiesCatalog.nextResetAt(task.reset, now).let { "$status · resets in ${DurationText.format(it - now)} (${clock(it)})" }
			else -> status
		}
		headTitle = task.name
		doneLabel = doneLabel(task, DailiesFeature.isComplete(task, now))
		val reset = if (task.reset.isCooldown) "Ready ${DurationText.formatMinutes(DailiesFeature.cooldownMs(task))} after you did it" else task.reset.label
		infoNote = "$reset · ${if (task.detected) "ticked off by itself" else "tick it off yourself"}"
		val lines: List<Component> = when (taskId) {
			DailiesCatalog.HONEY_TREES -> DailiesHoneyTrees.loreLines(mod.config(), DailiesFeature.cooldownMs(task), now)
			DailiesCatalog.PEST_TRAPS -> DailiesPestTraps.loreLines(now)
			else -> emptyList()
		}
		// The chosen goal is the lit chip below.
		liveNote = lines.map(Component::getString).filter { it.isNotBlank() && !it.startsWith("Goal:") }.joinToString("\n")
	}

	private fun refreshGroupNotes(group: Group) {
		val tasks = groupTasks[group].orEmpty()
		groupIslandsNote = if (group.islands.isEmpty()) "Doable anywhere." else "On ${group.islands.joinToString(", ", transform = ::islandName)}."
		groupSummaryNote = if (mode == Mode.OVERVIEW) {
			"${tasks.count { DailiesFeature.isComplete(it) }} of ${tasks.size} done."
		} else {
			"${tasks.count { DailiesFeature.isSelected(it.id) }} of ${tasks.size} shown tasks enabled."
		}
	}

	private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

	// endregion

	companion object {
		private const val TASK_PREFIX = "t:"
		private const val GROUP_PREFIX = "g:"
		private const val DEFAULT_TASK_NAME = "New task"
		private const val COOLDOWN_HINT = "e.g. 1h 41m · 101m · 1:41 · 2d"
		private const val READY_HINT = "e.g. 45m, then Enter"
		private const val MAX_DURATION_LENGTH = 32
		private const val LIVE_TICKS = 20
		/** A typed cooldown counts after this pause, so that the 1 of 15m does not. */
		private const val TYPING_TICKS = 20
		private const val MINUTE_MS = 60_000L
		private const val HOUR_MS = 60L * MINUTE_MS
		private val GROUP_CHOOSE_TOOLTIP: Component = Component.literal("The checkbox enables or disables every shown task of this group.")

		/** Pot of Honeycomb attract times: Jumbo with and without the Beekeeper buff, Family and Fun-Sized. */
		private val HONEY_PRESETS: List<Long> = listOf(12, 15, 24, 30, 48, 60).map { it * MINUTE_MS }
		private val PRESETS: List<Long> = listOf(HOUR_MS / 2, HOUR_MS, 2 * HOUR_MS, 12 * HOUR_MS, 24 * HOUR_MS, 48 * HOUR_MS)

		/** Kept for the session so reopening the Dailies shows the same view. */
		private var filter = Filter.ALL
		private val collapsed: MutableSet<Group> = EnumSet.noneOf(Group::class.java)

		/** The undo steps go on when the Dailies open again, but never with another account's progress. */
		private var kept: Pair<UUID?, DailiesUndo>? = null

		private fun undoFor(account: UUID?): DailiesUndo =
			(kept?.takeIf { it.first == account } ?: (account to DailiesUndo()).also { kept = it }).second

		private val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

		private fun islandName(island: IslandType): String =
			island.name.lowercase(Locale.ROOT).split('_').joinToString(" ") { part -> part.replaceFirstChar(Char::titlecase) }

		private fun clock(atMs: Long): String = clockFormat.format(Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()))
	}
}

/** Coloured lore lines for the honey-tree and pest-trap readouts (grey labels, coloured values), as in Hypixel's menus. */
object DailiesLore {
	private val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

	fun styled(text: String, color: ChatFormatting): MutableComponent =
		Component.literal(text).withStyle { style -> style.withColor(color).withItalic(false) }

	fun blank(): Component = Component.empty()

	fun pair(label: String, value: String, valueColor: ChatFormatting, suffix: String = "", suffixColor: ChatFormatting = ChatFormatting.DARK_GRAY): Component =
		styled(label, ChatFormatting.GRAY).append(styled(value, valueColor)).append(styled(suffix, suffixColor))

	/** Local "HH:mm" of a moment within the next hours. */
	fun clock(atMs: Long): String = clockFormat.format(Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()))
}
