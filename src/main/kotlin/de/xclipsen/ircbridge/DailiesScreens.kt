package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.DailiesCatalog.Group
import de.xclipsen.ircbridge.DailiesCatalog.Reset
import de.xclipsen.ircbridge.DailiesCatalog.Task
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.TextColor
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.EnumMap
import java.util.EnumSet
import java.util.Locale

/**
 * The Dailies on the Nebula sub-screen base. The list shows the tasks grouped by island in one of two modes: the
 * overview (the enabled tasks; the checkbox marks a task done, a double-click too; the filter tool shows all, only open
 * ones or the current island's) and Choose (every task; the checkbox enables it for the overview and the HUD, a group's
 * checkbox all of its shown tasks; the filter tool narrows by group or to enabled tasks, the bulk tool enables the
 * recommended or the shown tasks). The detail pane shows the selected task's form: done state and progress, reminder,
 * cooldown and ready timer, the honey contest goal and, for custom tasks, name, group, reset and icon.
 *
 * Every change goes straight to [DailiesFeature] (as the former chest menu and its two editor screens did); closing
 * flushes the settings. The screen is local: nothing here opens a container or sends packets.
 */
class DailiesScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.DAILIES, "Dailies", "Search dailies (Ctrl+F)") {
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
	private var cooldownNote = COOLDOWN_HINT
	private var cooldownError = false
	private var readyNote = READY_HINT
	private var readyError = false
	private var statusNote = ""
	private var infoNote = ""
	private var descriptionLines: List<String> = emptyList()
	private val extraLines = arrayOfNulls<String>(MAX_EXTRA_LINES)
	private var extraCount = 0
	private var cooldownSetting: TextSetting? = null
	private var readySetting: TextSetting? = null
	private var nameSetting: TextSetting? = null
	// The selected group's form notes.
	private var groupIslandsNote = ""
	private var groupSummaryNote = ""

	private val filterTool = ListTool(XclipsenIcon.FILTER, "Filter the list.") { openFilterMenu() }
	private val bulkTool = ListTool(XclipsenIcon.CHECK, "Enable or disable many dailies at once.", { mode == Mode.CHOOSE }) { openBulkMenu() }

	private val deleteAction = FooterAction(
		"Delete",
		XclipsenIcon.TRASH,
		XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
		tooltip = "Delete the selected custom task and its progress.",
		confirmLabel = "Confirm",
		confirmPrompt = { "Press Confirm to delete ${selectedTask()?.name ?: "the task"} and its progress." },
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
		deleteAction,
		FooterAction(
			"New task",
			XclipsenIcon.PLUS,
			tooltip = "Create your own task, named after the search text if there is one.",
			action = ::createTask,
		),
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

	override fun listTools(): List<ListTool> = listOf(filterTool, bulkTool)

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

	override fun init() {
		super.init()
		rewrapDescription()
	}

	override fun repositionElements() {
		super.repositionElements()
		rewrapDescription()
	}

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		cooldownError = false
		readyError = false
		cooldownNote = COOLDOWN_HINT
		readyNote = READY_HINT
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
			DailiesFeature.setSelected(ids, ids.any { !DailiesFeature.isSelected(it) })
		} else {
			val task = DailiesFeature.task(key.removePrefix(TASK_PREFIX)) ?: return
			if (mode == Mode.OVERVIEW) DailiesFeature.toggleComplete(task) else DailiesFeature.setSelected(task.id, !DailiesFeature.isSelected(task.id))
		}
		afterChange()
	}

	override fun onListExpand(item: XclipsenNebulaList.Item) {
		val key = item.key as String
		if (!key.startsWith(GROUP_PREFIX)) return
		val group = Group.valueOf(key.removePrefix(GROUP_PREFIX))
		if (!collapsed.add(group)) collapsed.remove(group)
		refreshList()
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
			entries += XclipsenContextMenu.Action(if (complete) "Mark open" else "Mark done") {
				DailiesFeature.toggleComplete(task)
				afterChange()
			}
			if (task.reset.isCooldown) {
				entries += XclipsenContextMenu.Action("Ready now", enabled = DailiesFeature.remainingMs(task, now) != null) {
					DailiesFeature.clearProgress(task)
					afterChange()
				}
			}
			entries += XclipsenContextMenu.Separator
			entries += XclipsenContextMenu.Action("Enabled", checked = DailiesFeature.isSelected(task.id)) {
				DailiesFeature.setSelected(task.id, !DailiesFeature.isSelected(task.id))
				afterChange()
			}
			entries += XclipsenContextMenu.Action("Ready reminder", checked = DailiesFeature.reminderEnabled(task.id)) {
				DailiesFeature.setReminderEnabled(task.id, !DailiesFeature.reminderEnabled(task.id))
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
		refreshNotes(System.currentTimeMillis(), notify = false)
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
		if (++tickCounter % LIVE_TICKS != 0) return
		val now = System.currentTimeMillis()
		refreshList()
		refreshSubtitle(now)
		refreshNotes(now, notify = true)
	}

	override fun save(closing: Boolean): Boolean {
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
		rewrapDescription(notify = false)
		refreshNotes(System.currentTimeMillis(), notify = false)
		val presets = if (taskId == DailiesCatalog.HONEY_TREES) HONEY_PRESETS else PRESETS
		val presetOptions = buildList {
			addAll(presets.map { it.second })
			if (!task.custom) add(DEFAULT_PRESET)
			add(CUSTOM_PRESET)
		}
		return settingsForm {
			group("Status") {
				for (index in 0 until MAX_DESCRIPTION_LINES) note({ descriptionLines.getOrNull(index) })
				note({ infoNote })
				toggle(
					"Done",
					{ current(taskId)?.let { DailiesFeature.isComplete(it) } == true },
					{ _, value -> current(taskId)?.let { if (DailiesFeature.isComplete(it) != value) DailiesFeature.toggleComplete(it) } },
					description = "Mark the task done or open for the current period.",
				)
				if (task.target > 1) {
					intSlider(
						"Progress",
						0,
						task.target,
						1,
						{ current(taskId)?.let { DailiesFeature.currentProgress(it) } ?: 0 },
						{ _, value -> current(taskId)?.let { DailiesFeature.setProgress(it, value) } },
						format = { "$it/${task.target}" },
					)
				}
				note({ statusNote })
				toggle(
					"Enabled",
					{ DailiesFeature.isSelected(taskId) },
					{ _, value -> DailiesFeature.setSelected(taskId, value) },
					description = "Show this task in the overview and the Dailies HUD.",
				)
				toggle(
					"Ready reminder",
					{ DailiesFeature.reminderEnabled(taskId) },
					{ _, value -> DailiesFeature.setReminderEnabled(taskId, value) },
					description = "Announce this task in chat when it is ready again. Needs the Dailies reminders in the module settings.",
				)
				for (index in 0 until MAX_EXTRA_LINES) note({ extraLines[index] })
			}
			if (task.reset.isCooldown || task.custom) {
				group("Timer") {
					cooldownSetting = text(
						"Cooldown",
						{ cooldownDraft },
						{ _, value ->
							cooldownDraft = value
							if (cooldownError) {
								cooldownError = false
								cooldownNote = COOLDOWN_HINT
							}
						},
						placeholder = COOLDOWN_HINT,
						maxLength = MAX_DURATION_LENGTH,
						description = "How long the task takes to come back after you did it. Enter applies.",
						visibleWhen = { current(taskId)?.reset?.isCooldown == true },
						onSubmit = { applyCooldownText(taskId) },
					)
					button("Apply cooldown", visibleWhen = { current(taskId)?.reset?.isCooldown == true }) { applyCooldownText(taskId) }
					dropdown(
						"Preset",
						presetOptions,
						{ presetLabel(task, presets, it) },
						{ selectedPreset(taskId, presets) },
						{ _, value -> pickPreset(taskId, value) },
						description = "A common cooldown; Default is the task's built-in one.",
						visibleWhen = { current(taskId)?.reset?.isCooldown == true },
					)
					note({ if (current(taskId)?.reset?.isCooldown == true) cooldownNote else null }, { cooldownError })
					readySetting = text(
						"Ready in",
						{ readyDraft },
						{ _, value ->
							readyDraft = value
							if (readyError) {
								readyError = false
								readyNote = READY_HINT
							}
						},
						placeholder = "e.g. 45m · 1h 10m",
						maxLength = MAX_DURATION_LENGTH,
						description = "Mark the task done so it is ready again after the typed time. Enter applies.",
						visibleWhen = { current(taskId)?.reset?.isCooldown == true },
						onSubmit = { applyReadyText(taskId) },
					)
					button("Set ready time", visibleWhen = { current(taskId)?.reset?.isCooldown == true }) { applyReadyText(taskId) }
					button(
						"Ready now",
						description = "Forget the running cooldown.",
						visibleWhen = { current(taskId)?.reset?.isCooldown == true },
						enabledWhen = { current(taskId)?.let { DailiesFeature.remainingMs(it) } != null },
					) {
						current(taskId)?.let(DailiesFeature::clearProgress)
						readyNote = "Marked as ready."
						readyError = false
					}
					note({ if (current(taskId)?.reset?.isCooldown == true) readyNote else null }, { readyError })
					if (task.custom) note({ if (current(taskId)?.reset?.isCooldown == true) null else "Pick the Cooldown reset under Custom to use a timer." })
				}
			}
			if (taskId == DailiesCatalog.HONEY_TREES) {
				group("Contest") {
					dropdown(
						"Contest goal",
						DailiesHoneyTrees.Bracket.goals,
						DailiesHoneyTrees.Bracket::label,
						{ DailiesHoneyTrees.goal(mod.config()) },
						{ _, value -> DailiesFeature.setHoneyGoal(value) },
						description = "Lathering is advised only until the contest reaches this bracket.",
					)
				}
			}
			if (task.custom) {
				group("Custom") {
					nameSetting = text(
						"Name",
						{ DailiesFeature.customTask(taskId)?.name.orEmpty() },
						{ _, value -> editCustom(taskId) { it.name = DailiesCatalog.sanitizeName(value) } },
						placeholder = "Task name",
						maxLength = DailiesCatalog.MAX_NAME_LENGTH,
						validate = { if (DailiesCatalog.sanitizeName(it).isBlank()) "Enter a name; the last valid name is kept." else null },
					)
					dropdown(
						"Group",
						Group.entries,
						Group::label,
						{ current(taskId)?.group ?: Group.CUSTOM },
						{ _, value -> editCustom(taskId) { it.group = value.name } },
					)
					dropdown(
						"Reset",
						Reset.entries,
						Reset::shortLabel,
						{ current(taskId)?.reset ?: Reset.DAILY_UTC },
						{ _, value -> editCustom(taskId) { it.reset = value.name } },
						description = "When the task comes back. Changing it clears the current progress.",
					)
					dropdown(
						"Icon",
						DailiesCatalog.CustomIcon.entries,
						DailiesCatalog.CustomIcon::label,
						{ _ -> DailiesFeature.customTask(taskId)?.icon?.let { name -> DailiesCatalog.CustomIcon.entries.firstOrNull { it.name == name } } ?: DailiesCatalog.CustomIcon.PAPER },
						{ _, value -> editCustom(taskId) { it.icon = value.name } },
					)
				}
			}
		}
	}

	private fun groupForm(group: Group): SettingsForm {
		formTaskId = null
		refreshGroupNotes(group)
		return settingsForm {
			group(group.label) {
				note({ groupIslandsNote })
				note({ groupSummaryNote })
				button("Enable all", description = "Enable every ${group.label} task the list shows.") { setGroupSelected(group, true) }
				button("Disable all", description = "Disable every ${group.label} task the list shows.") { setGroupSelected(group, false) }
				button(
					"Choose dailies of this group",
					description = "Switch to Choose with only this group shown.",
					visibleWhen = { mode == Mode.OVERVIEW },
				) { chooseGroup(group) }
			}
		}
	}

	private fun presetLabel(task: Task, presets: List<Pair<String, Long>>, value: Long): String = when (value) {
		DEFAULT_PRESET -> "Default (${DurationText.formatMinutes(task.defaultCooldownMs)})"
		CUSTOM_PRESET -> "Custom"
		else -> presets.firstOrNull { it.second == value }?.first ?: DurationText.formatMinutes(value)
	}

	private fun selectedPreset(taskId: String, presets: List<Pair<String, Long>>): Long {
		val task = current(taskId) ?: return CUSTOM_PRESET
		if (!task.custom && !DailiesFeature.hasCooldownOverride(taskId)) return DEFAULT_PRESET
		val cooldown = DailiesFeature.cooldownMs(task)
		return presets.firstOrNull { it.second == cooldown }?.second ?: CUSTOM_PRESET
	}

	private fun pickPreset(taskId: String, value: Long) {
		when (value) {
			DEFAULT_PRESET -> resetCooldown(taskId)
			CUSTOM_PRESET -> {
				cooldownNote = "Type a duration above and press Apply."
				cooldownError = false
			}
			else -> applyCooldown(taskId, value)
		}
	}

	// endregion

	// region Actions

	private fun applyCooldownText(taskId: String) {
		val ms = DurationText.parse(cooldownDraft)
		if (ms == null) {
			cooldownNote = "Enter a duration such as 1h 41m, 101m, 1:41 or 2d."
			cooldownError = true
			return
		}
		applyCooldown(taskId, ms)
	}

	private fun applyCooldown(taskId: String, ms: Long) {
		val task = current(taskId) ?: return
		val requested = (ms + MINUTE_MS / 2) / MINUTE_MS
		val minutes = requested.coerceIn(DailiesCatalog.MIN_COOLDOWN_MINUTES.toLong(), DailiesCatalog.MAX_COOLDOWN_MINUTES.toLong()).toInt()
		if (task.custom) editCustom(taskId) { it.cooldownMinutes = minutes } else DailiesFeature.setCooldown(task, minutes * MINUTE_MS)
		val formatted = DurationText.formatMinutes(minutes * MINUTE_MS)
		cooldownNote = if (requested != minutes.toLong()) "Limited to $formatted." else "Cooldown set to $formatted."
		cooldownError = false
		showDraft(formatted, cooldownSetting) { cooldownDraft = it }
	}

	private fun resetCooldown(taskId: String) {
		val task = current(taskId) ?: return
		DailiesFeature.setCooldown(task, null)
		cooldownNote = "Back to the default cooldown."
		cooldownError = false
		showDraft(DurationText.formatMinutes(task.defaultCooldownMs), cooldownSetting) { cooldownDraft = it }
	}

	private fun applyReadyText(taskId: String) {
		val task = current(taskId) ?: return
		val ms = DurationText.parse(readyDraft)
		if (ms == null) {
			readyNote = "Enter how long until it is ready, e.g. 45m or 1h 10m."
			readyError = true
			return
		}
		val cooldown = DailiesFeature.cooldownMs(task)
		DailiesFeature.setRemaining(task, ms)
		readyNote = if (ms > cooldown) "Limited to the cooldown of ${DurationText.formatMinutes(cooldown)}." else "Ready again in ${DurationText.format(ms)}."
		readyError = false
		showDraft("", readySetting) { readyDraft = it }
	}

	/** Puts [text] into a duration field (the fields are recreated from the drafts) and keeps the field focused. */
	private fun showDraft(text: String, setting: TextSetting?, store: (String) -> Unit) {
		store(text)
		panel.reload()
		setting?.let(panel::focusTextLater)
	}

	/** Saves a changed copy of the custom task; the feature normalizes and stores it. */
	private fun editCustom(taskId: String, change: (DailyCustomTask) -> Unit) {
		val custom = DailiesFeature.customTask(taskId) ?: return
		DailiesFeature.saveCustom(custom.copy().also(change))
	}

	private fun createTask() {
		val name = list.searchField?.value?.trim().orEmpty().ifBlank { DEFAULT_TASK_NAME }
		val custom = DailiesFeature.createCustom(name)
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
		DailiesFeature.deleteCustom(task.id)
		refreshList()
		setStatus("Deleted ${task.name}.", error = false)
	}

	private fun setGroupSelected(group: Group, selected: Boolean) {
		val ids = groupTasks[group].orEmpty().map(Task::id)
		if (ids.isEmpty()) return
		DailiesFeature.setSelected(ids, selected)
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
		refreshNotes(System.currentTimeMillis(), notify = true)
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
		item.markerColor = groupColor(group)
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

	/**
	 * The selected task's live notes: its status with the time left, reset and tracking, and the honey contest or pest
	 * trap lines. With [notify] the panel re-checks which notes are visible when their number changed.
	 */
	private fun refreshNotes(now: Long, notify: Boolean) {
		val taskId = formTaskId ?: return
		val task = DailiesFeature.task(taskId) ?: return
		val status = statusText(task, now)
		val remaining = DailiesFeature.remainingMs(task, now)
		statusNote = when {
			remaining != null -> "$status (${clock(now + remaining)})"
			!task.reset.isCooldown -> DailiesCatalog.nextResetAt(task.reset, now).let { "$status · resets in ${DurationText.format(it - now)} (${clock(it)})" }
			else -> status
		}
		infoNote = buildString {
			append(task.reset.label)
			if (task.reset.isCooldown) {
				append(" · ").append(DurationText.formatMinutes(DailiesFeature.cooldownMs(task)))
				if (DailiesFeature.hasCooldownOverride(task.id)) append(" (custom)")
			}
			append(" · ").append(if (task.detected) "tracked automatically, clicks work too" else "tracked by click")
		}
		val lines: List<Component> = when (taskId) {
			DailiesCatalog.HONEY_TREES -> DailiesHoneyTrees.loreLines(mod.config(), DailiesFeature.cooldownMs(task), now)
			DailiesCatalog.PEST_TRAPS -> DailiesPestTraps.loreLines(now)
			else -> emptyList()
		}
		var count = 0
		for (line in lines) {
			val text = line.string
			if (text.isBlank() || count >= MAX_EXTRA_LINES) continue
			if (extraLines[count] != text) extraLines[count] = text
			count++
		}
		for (index in count until MAX_EXTRA_LINES) extraLines[index] = null
		if (notify && count != extraCount) panel.onValueChanged()
		extraCount = count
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

	/** Wraps the selected task's description to the detail width; re-checks the visible notes when the line count changed. */
	private fun rewrapDescription(notify: Boolean = true) {
		val task = formTaskId?.let(DailiesFeature::task)
		val area = detailArea()
		val width = (area.right - area.left - DESCRIPTION_INSET).coerceAtLeast(MIN_WRAP_WIDTH)
		val lines = task?.let { wrap(it.description, width) }.orEmpty().take(MAX_DESCRIPTION_LINES)
		val changed = lines.size != descriptionLines.size
		descriptionLines = lines
		if (notify && changed && panel.form != null) panel.onValueChanged()
	}

	private fun wrap(text: String, maxWidth: Int): List<String> {
		val lines = ArrayList<String>()
		val line = StringBuilder()
		for (word in text.split(' ')) {
			if (line.isNotEmpty() && font.width("$line $word") > maxWidth) {
				lines += line.toString()
				line.setLength(0)
			}
			if (line.isNotEmpty()) line.append(' ')
			line.append(word)
		}
		if (line.isNotEmpty()) lines += line.toString()
		return lines
	}

	private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

	// endregion

	companion object {
		private const val TASK_PREFIX = "t:"
		private const val GROUP_PREFIX = "g:"
		private const val DEFAULT_TASK_NAME = "New task"
		private const val COOLDOWN_HINT = "e.g. 1h 41m · 101m · 1:41 · 2d"
		private const val READY_HINT = "Claimed it without the mod noticing? Enter the time left."
		private const val MAX_DURATION_LENGTH = 32
		private const val MAX_DESCRIPTION_LINES = 6
		private const val MAX_EXTRA_LINES = 12
		private const val DESCRIPTION_INSET = 24
		private const val MIN_WRAP_WIDTH = 120
		private const val LIVE_TICKS = 20
		private const val MINUTE_MS = 60_000L
		private const val HOUR_MS = 60L * MINUTE_MS
		/** Preset sentinels: the task's built-in cooldown, and a typed one that matches no preset. */
		private const val DEFAULT_PRESET = -1L
		private const val CUSTOM_PRESET = -2L
		private val GROUP_CHOOSE_TOOLTIP: Component = Component.literal("The checkbox enables or disables every shown task of this group.")

		/** Pot of Honeycomb attract times: Jumbo with and without the Beekeeper buff, Family and Fun-Sized. */
		private val HONEY_PRESETS: List<Pair<String, Long>> = listOf(
			"12m" to 12L * MINUTE_MS,
			"15m" to 15L * MINUTE_MS,
			"24m" to 24L * MINUTE_MS,
			"30m" to 30L * MINUTE_MS,
			"48m" to 48L * MINUTE_MS,
			"1h" to HOUR_MS,
		)
		private val PRESETS: List<Pair<String, Long>> = listOf(
			"30m" to 30L * MINUTE_MS,
			"1h" to HOUR_MS,
			"2h" to 2L * HOUR_MS,
			"12h" to 12L * HOUR_MS,
			"24h" to 24L * HOUR_MS,
			"48h" to 48L * HOUR_MS,
		)

		/** Kept for the session so reopening the Dailies shows the same view. */
		private var filter = Filter.ALL
		private val collapsed: MutableSet<Group> = EnumSet.noneOf(Group::class.java)
		private val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

		/**
		 * The group's legacy chat colour as ARGB: a feature accent that matches the Hypixel colour of the island group in
		 * chat and the Dailies HUD, so a group reads the same everywhere.
		 */
		private fun groupColor(group: Group): Int = ClientColor.argb(TextColor.fromLegacyFormat(group.color)?.value ?: 0xFFFFFF, 255)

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
