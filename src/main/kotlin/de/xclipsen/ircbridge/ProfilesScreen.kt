package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.InputWithModifiers
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import com.mojang.blaze3d.platform.InputConstants
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.time.Duration
import java.util.Locale
import java.util.UUID

/**
 * The single Profiles screen: the profile list on the left, the selected profile's name, activation, command keybinds,
 * loadout keybinds, action keybinds, and auto-activation islands on the right. Every edit goes straight into a working copy that is only persisted on Save.
 * The screen is purely local; only the runtime [ProfilesFeature] sends commands or clicks slots during gameplay.
 */
class ProfilesScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Profiles")) {
	private val profiles = mod.config().activityProfiles.map(ActivityProfile::copy).toMutableList()
	private var activeId = mod.config().activeActivityProfileId.takeIf { id -> profiles.any { it.id == id } }.orEmpty()
	private var savedSnapshot = snapshot()
	private var selectedIndex = profiles.indexOfFirst { it.id == activeId }.takeIf { it >= 0 } ?: if (profiles.isEmpty()) -1 else 0

	private var capture: KeyTarget? = null
	private var listScroll = 0
	private var editorScroll = 0
	private var editorContentHeight = 0
	private var status = ""
	private var statusError = false
	private var statusIsPrompt = false
	private var confirmDelete = false
	private var loadingFields = false
	private var pendingFocus: GuiEventListener? = null
	private var deferredFieldFocus: EditBox? = null

	// Derived on every layout pass so rendering stays allocation-light.
	private var subtitle = ""
	private var blockingError: String? = null
	private var blockingIndex = -1
	private val profileIssues = HashSet<String>()
	private val rowSummaries = ArrayList<String>()
	private val editorTexts = ArrayList<EditorText>()
	private val keyLabelCache = HashMap<String, String>()
	private val conflictCache = HashMap<String, List<String>>()

	private val profileRows = ArrayList<ProfileRowButton>()
	private val commandRows = ArrayList<CommandRow>()
	private val loadoutRows = ArrayList<LoadoutRow>()
	private val actionRows = ArrayList<ActionRow>()
	private val islandChips = ArrayList<XclipsenChipButton>()
	private lateinit var newButton: XclipsenChipButton
	private lateinit var copyButton: XclipsenChipButton
	private lateinit var deleteButton: XclipsenChipButton
	private lateinit var upButton: XclipsenChipButton
	private lateinit var downButton: XclipsenChipButton
	private lateinit var nameField: EditBox
	private lateinit var activeToggle: XclipsenToggleButton
	private lateinit var addBindingButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton

	override fun init() {
		super.init()
		if (!::doneButton.isInitialized) createStableWidgets()
		attachWidgets()
		loadSelectedFields()
		ensureSelectedRowVisible()
		layoutAll()
	}

	override fun isPauseScreen(): Boolean = false

	// Resizing only re-lays out the existing widgets so typed values, focus, and selection survive.
	override fun repositionElements() {
		layoutAll()
	}

	override fun onClose() {
		if (capture != null) {
			cancelCapture()
			return
		}
		if (!persist(closing = true)) return
		minecraft.gui.setScreen(parent)
	}

	/** Catches every other way out, such as a disconnect or another screen opening, so edits are never lost. */
	override fun removed() {
		capture = null
		persist(closing = true)
		super.removed()
	}

	override fun tick() {
		super.tick()
		// Focus the command field one tick after binding a key so the key's own character is not typed into it.
		val field = deferredFieldFocus ?: return
		deferredFieldFocus = null
		if (capture == null && children().any { it === field }) {
			setFocused(field)
			field.moveCursorToEnd(false)
			revealInEditor(field)
		}
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val b = bounds()
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		XclipsenScreenChrome.drawWindow(context, font, b.left, b.top, b.right, b.bottom, "Profiles", subtitle)
		XclipsenScreenChrome.drawPane(context, font, b.listLeft, b.bodyTop, b.listRight, b.bodyBottom, "Profiles")
		XclipsenScreenChrome.drawPane(context, font, b.editorLeft, b.bodyTop, b.editorRight, b.bodyBottom)

		if (profiles.isEmpty()) {
			val listCenter = (b.listLeft + b.listRight) / 2
			context.centeredText(font, "No profiles yet", listCenter, b.listRowsTop + 8, XclipsenUiTokens.TEXT_PRIMARY)
			context.centeredText(font, "Press + New", listCenter, b.listRowsTop + 22, XclipsenUiTokens.TEXT_MUTED)
			val emptyText = XclipsenControlRenderer.trimToWidth(font, EMPTY_STATE_TEXT, b.editorRight - b.editorLeft - XclipsenUiTokens.SPACING_MD * 2)
			context.centeredText(font, emptyText, (b.editorLeft + b.editorRight) / 2, (b.viewportTop + b.viewportBottom) / 2 - 4, XclipsenUiTokens.TEXT_MUTED)
		} else {
			val visibleRows = visibleRowCount(b)
			XclipsenScreenChrome.drawScrollbar(
				context,
				b.listRight - SCROLLBAR_INSET,
				b.listRowsTop,
				b.listRowsBottom,
				listScroll,
				(profiles.size - visibleRows).coerceAtLeast(0),
				visibleRows,
				profiles.size,
			)
		}

		context.enableScissor(b.editorLeft + 1, b.viewportTop, b.editorRight - 1, b.viewportBottom)
		for (text in editorTexts) {
			if (text.caption) XclipsenScreenChrome.drawCaption(context, font, text.text, text.x, text.y)
			else context.text(font, text.text, text.x, text.y, text.color, false)
		}
		context.disableScissor()
		val viewport = b.viewportBottom - b.viewportTop
		XclipsenScreenChrome.drawScrollbar(
			context,
			b.editorRight - SCROLLBAR_INSET,
			b.viewportTop,
			b.viewportBottom,
			editorScroll,
			(editorContentHeight - viewport).coerceAtLeast(0),
			viewport,
			editorContentHeight,
		)

		XclipsenScreenChrome.drawFooterDivider(context, b.left, b.right, b.footerTop)
		val blocking = blockingError
		val statusText = if (status.isNotBlank() || blocking == null) status else "Skipped when saving: $blocking"
		XclipsenScreenChrome.drawStatus(
			context,
			font,
			statusText,
			b.left + XclipsenUiTokens.SPACING_MD,
			XclipsenScreenChrome.footerButtonY(b.bottom) + (XclipsenUiTokens.CONTROL_HEIGHT - font.lineHeight) / 2 + 1,
			doneButton.x - b.left - XclipsenUiTokens.SPACING_MD * 2,
			if (status.isNotBlank()) statusError else true,
		)

		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val x = click.x()
		val y = click.y()
		val target = capture
		if (target != null && keyButtonFor(target)?.isMouseOver(x, y) != true) cancelCapture()
		if (click.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
			val hit = keyButtonTargets().firstOrNull { (button, _) -> button.isMouseOver(x, y) }
			if (hit != null) {
				clearKey(hit.second)
				return true
			}
		}
		val handled = super.mouseClicked(click, doubled)
		// The first click of a double-click already selected the row, so the second one only has to activate it.
		if (doubled && click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			val row = profileRows.indexOfFirst { it.visible && it.isMouseOver(x, y) }
			if (row >= 0 && row == selectedIndex) setSelectedActive(true)
		}
		applyPendingFocus()
		return handled
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val b = bounds()
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		val direction = when {
			verticalAmount > 0.0 -> -1
			verticalAmount < 0.0 -> 1
			else -> 0
		}
		if (direction != 0 && y in b.bodyTop until b.bodyBottom) {
			if (x in b.listLeft until b.listRight) {
				listScroll += direction
				layoutAll()
				return true
			}
			if (x in b.editorLeft until b.editorRight) {
				editorScroll += direction * SCROLL_STEP
				layoutAll()
				return true
			}
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		// While capturing, every key press belongs to the capture, including Escape (which then cancels instead of closing).
		capture?.let { target ->
			handleCaptureKey(target, input)
			return true
		}
		if (input.key() == InputConstants.KEY_S && input.hasControlDown()) {
			clearStatus()
			if (persist(closing = false) && status.isBlank()) setStatus("Saved.", error = false)
			applyPendingFocus()
			return true
		}
		val handled = super.keyPressed(input)
		applyPendingFocus()
		return handled
	}

	override fun charTyped(event: CharacterEvent): Boolean {
		if (capture != null) return true
		return super.charTyped(event)
	}

	private fun createStableWidgets() {
		newButton = XclipsenChipButton(
			{ "+ New" },
			::createProfile,
			style = XclipsenChipButton.Style.PRIMARY,
			tooltip = "Create a new profile.",
		)
		copyButton = XclipsenChipButton({ "Copy" }, ::copyProfile, tooltip = "Duplicate the selected profile with all its keybinds.")
		deleteButton = XclipsenChipButton(
			{ if (confirmDelete) "Sure?" else "Delete" },
			::deleteProfile,
			style = XclipsenChipButton.Style.DANGER,
			tooltip = "Delete the selected profile. Press twice to confirm.",
		)
		upButton = XclipsenChipButton({ "↑" }, { moveProfile(-1) }, tooltip = "Move the selected profile up.")
		downButton = XclipsenChipButton({ "↓" }, { moveProfile(1) }, tooltip = "Move the selected profile down.")
		nameField = EditBox(font, 0, 0, 150, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Profile name")).also {
			it.setMaxLength(ProfilesFeature.MAX_PROFILE_NAME_LENGTH * 2)
			it.setHint(Component.literal("Profile name"))
			it.setBordered(true)
			it.setResponder { value -> if (!loadingFields) onNameChanged(value) }
		}
		activeToggle = XclipsenToggleButton(
			{ "Active" },
			{ selectedProfile()?.id?.let { it == activeId } == true },
			::setSelectedActive,
			"Only one profile is active at a time. Its keybinds work on Hypixel SkyBlock while the Profiles module is enabled. " +
				"Double-click a profile in the list to activate it.",
		)
		addBindingButton = XclipsenChipButton(
			{ "+ Add keybind" },
			::addCommandBinding,
			tooltip = "Add a command keybind, then press the key you want to use.",
		)
		for (slot in 1..ProfilesFeature.LOADOUT_SLOT_COUNT) loadoutRows += LoadoutRow(slot)
		for (action in ProfileAction.entries) actionRows += ActionRow(action)
		for (island in ProfilesFeature.selectableIslands()) {
			islandChips += XclipsenChipButton(
				{ WaypointFeature.islandDisplayName(island) },
				{ toggleAutoIsland(island) },
				selected = { selectedProfile()?.autoIslands?.contains(island.name) == true },
			)
		}
		doneButton = XclipsenChipButton(
			{ "Done" },
			::onClose,
			style = XclipsenChipButton.Style.PRIMARY,
			tooltip = "Changes save automatically when you close. Ctrl+S saves right away.",
		)
	}

	/** Re-registers widgets in reading order; stable widgets and unchanged rows are reused so focus and typed text survive. */
	private fun attachWidgets() {
		while (profileRows.size < profiles.size) profileRows += ProfileRowButton(profileRows.size)
		while (profileRows.size > profiles.size) profileRows.removeAt(profileRows.lastIndex)
		val previousRows = ArrayList(commandRows)
		commandRows.clear()
		selectedProfile()?.commandBindings?.forEach { binding ->
			commandRows += previousRows.firstOrNull { it.binding === binding } ?: CommandRow(binding)
		}

		clearWidgets()
		profileRows.forEach { addRenderableWidget(it) }
		for (widget in listOf<AbstractWidget>(newButton, copyButton, deleteButton, upButton, downButton, nameField, activeToggle)) {
			addRenderableWidget(widget)
		}
		commandRows.forEach { row ->
			addRenderableWidget(row.keyButton)
			addRenderableWidget(row.field)
			addRenderableWidget(row.removeButton)
		}
		addRenderableWidget(addBindingButton)
		loadoutRows.forEach { row ->
			addRenderableWidget(row.keyButton)
			addRenderableWidget(row.clearButton)
		}
		actionRows.forEach { row ->
			addRenderableWidget(row.keyButton)
			addRenderableWidget(row.clearButton)
		}
		islandChips.forEach { addRenderableWidget(it) }
		addRenderableWidget(doneButton)
	}

	private fun layoutAll() {
		// Any interaction after a two-press prompt disarms it, so a later press never deletes or discards unexpectedly.
		if (statusIsPrompt) clearStatus()
		confirmDelete = false
		val b = bounds()
		refreshDerivedState()
		layoutList(b)
		layoutEditor(b)
		val maxScroll = (editorContentHeight - (b.viewportBottom - b.viewportTop)).coerceAtLeast(0)
		if (editorScroll !in 0..maxScroll) {
			editorScroll = editorScroll.coerceIn(0, maxScroll)
			layoutEditor(b)
		}
		XclipsenScreenChrome.layoutFooter(b.right, b.bottom, doneButton)
	}

	private fun refreshDerivedState() {
		profileIssues.clear()
		rowSummaries.clear()
		blockingError = null
		blockingIndex = -1
		profiles.forEachIndexed { index, profile ->
			val issue = nameIssue(profile) ?: profile.commandBindings.withIndex().firstNotNullOfOrNull { (bindingIndex, binding) ->
				commandIssue(binding)?.let { "Command keybind ${bindingIndex + 1}: $it" }
			}
			if (issue != null) {
				profileIssues += profile.id
				if (blockingError == null) {
					blockingError = "${displayName(profile)} · $issue"
					blockingIndex = index
				}
			}
			val keys = profile.commandBindings.count { it.key.isNotBlank() } + profile.loadoutBindings.size + profile.actionBindings.size
			rowSummaries += when (keys) {
				0 -> "No keys"
				1 -> "1 key"
				else -> "$keys keys"
			}
		}
		val active = profiles.firstOrNull { it.id == activeId }
		subtitle = buildString {
			append(if (active != null) "Active: ${displayName(active)}" else "No active profile")
			if (!mod.config().profilesModuleEnabled) append(" · Profiles module is off")
		}
	}

	private fun layoutList(b: Layout) {
		upButton.setRectangle(ARROW_WIDTH, ARROW_HEIGHT, b.listRight - ARROW_WIDTH * 2 - XclipsenUiTokens.SPACING_XS * 2, b.bodyTop + XclipsenUiTokens.SPACING_XS)
		downButton.setRectangle(ARROW_WIDTH, ARROW_HEIGHT, b.listRight - ARROW_WIDTH - XclipsenUiTokens.SPACING_XS, b.bodyTop + XclipsenUiTokens.SPACING_XS)
		val visibleRows = visibleRowCount(b)
		listScroll = listScroll.coerceIn(0, (profiles.size - visibleRows).coerceAtLeast(0))
		val rowLeft = b.listLeft + XclipsenUiTokens.SPACING_XS
		val rowWidth = b.listRight - rowLeft - SCROLLBAR_INSET - XclipsenUiTokens.SPACING_XS
		profileRows.forEachIndexed { index, row ->
			val slot = index - listScroll
			row.setRectangle(rowWidth, ROW_HEIGHT, rowLeft, b.listRowsTop + slot * (ROW_HEIGHT + ROW_GAP))
			row.visible = slot in 0 until visibleRows
		}
		val actionsWidth = b.listRight - b.listLeft - XclipsenUiTokens.SPACING_XS * 2
		val actionWidth = (actionsWidth - GAP * 2) / 3
		listOf(newButton, copyButton, deleteButton).forEachIndexed { index, button ->
			val buttonWidth = if (index == 2) actionsWidth - (actionWidth + GAP) * 2 else actionWidth
			button.setRectangle(buttonWidth, XclipsenUiTokens.CONTROL_HEIGHT, rowLeft + index * (actionWidth + GAP), b.listActionsTop)
		}
		val hasSelection = selectedProfile() != null
		newButton.active = profiles.size < ProfilesFeature.MAX_PROFILES
		copyButton.active = hasSelection && profiles.size < ProfilesFeature.MAX_PROFILES
		deleteButton.active = hasSelection
		upButton.active = selectedIndex > 0
		downButton.active = selectedIndex in 0 until profiles.lastIndex
	}

	private fun layoutEditor(b: Layout) {
		editorTexts.clear()
		val placed = HashSet<AbstractWidget>()
		val profile = selectedProfile()
		val left = b.editorLeft + XclipsenUiTokens.SPACING_MD
		val contentRight = b.editorRight - XclipsenUiTokens.SPACING_MD - SCROLLBAR_INSET
		val contentWidth = (contentRight - left).coerceAtLeast(1)
		var y = b.viewportTop + 2 - editorScroll

		fun place(widget: AbstractWidget, x: Int, top: Int, width: Int) {
			widget.setRectangle(width.coerceAtLeast(1), XclipsenUiTokens.CONTROL_HEIGHT, x, top)
			placed += widget
		}
		fun text(value: String, x: Int, top: Int, color: Int) {
			editorTexts += EditorText(XclipsenControlRenderer.trimToWidth(font, value, contentRight - x), x, top, color, caption = false)
		}
		fun caption(value: String, trailing: String? = null) {
			editorTexts += EditorText(value, left, y + 3, XclipsenUiTokens.TEXT_MUTED, caption = true)
			if (trailing != null) text(trailing, contentRight - font.width(trailing), y + 3, XclipsenUiTokens.TEXT_MUTED)
			y += CAPTION_HEIGHT
		}
		fun note(value: String, color: Int) {
			text(value, left, y + 1, color)
			y += NOTE_HEIGHT
		}

		if (profile != null) {
			caption("Profile")
			val nameError = nameIssue(profile)
			if (contentWidth >= STACK_WIDTH) {
				place(nameField, left, y, contentWidth - ACTIVE_TOGGLE_WIDTH - GAP)
				place(activeToggle, contentRight - ACTIVE_TOGGLE_WIDTH, y, ACTIVE_TOGGLE_WIDTH)
			} else {
				place(nameField, left, y, contentWidth)
				y += XclipsenUiTokens.CONTROL_HEIGHT + GAP
				place(activeToggle, left, y, contentWidth)
			}
			y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
			nameField.setTextColor(if (nameError == null) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
			nameError?.let { note(it, XclipsenUiTokens.TEXT_ERROR) }

			y += SECTION_GAP
			caption("Command keybinds", "${profile.commandBindings.size}/${ProfilesFeature.MAX_COMMAND_BINDINGS}")
			note("Sends the command when you press the key with no menu open.", XclipsenUiTokens.TEXT_MUTED)
			val stacked = contentWidth < STACK_WIDTH
			val keyWidth = if (stacked) contentWidth - REMOVE_WIDTH - GAP else (contentWidth * 0.32).toInt().coerceIn(KEY_MIN_WIDTH, KEY_MAX_WIDTH)
			for (row in commandRows) {
				place(row.keyButton, left, y, keyWidth)
				place(row.removeButton, contentRight - REMOVE_WIDTH, y, REMOVE_WIDTH)
				if (stacked) {
					y += XclipsenUiTokens.CONTROL_HEIGHT + GAP
					place(row.field, left, y, contentWidth)
				} else {
					place(row.field, left + keyWidth + GAP, y, contentWidth - keyWidth - REMOVE_WIDTH - GAP * 2)
				}
				y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
				val issue = commandIssue(row.binding)
				val invalidCommand = row.binding.command.isNotBlank() && ProfilesFeature.normalizeCommand(row.binding.command) == null
				row.field.setTextColor(if (invalidCommand) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_PRIMARY)
				if (issue != null) note(issue, XclipsenUiTokens.TEXT_ERROR) else commandHint(profile, row.binding)?.let { note(it, XclipsenUiTokens.TEXT_MUTED) }
			}
			if (commandRows.isEmpty()) note("No command keybinds yet.", XclipsenUiTokens.TEXT_DISABLED)
			place(addBindingButton, left, y, contentWidth.coerceAtMost(ADD_BUTTON_WIDTH))
			addBindingButton.active = profile.commandBindings.size < ProfilesFeature.MAX_COMMAND_BINDINGS
			y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING

			y += SECTION_GAP
			caption("Loadout keybinds")
			note("Equips the loadout while page 1 of the Loadouts menu is open.", XclipsenUiTokens.TEXT_MUTED)
			val labelWidth = font.width("Loadout ${ProfilesFeature.LOADOUT_SLOT_COUNT}") + GAP * 2
			val loadoutKeyWidth = (contentWidth - labelWidth - REMOVE_WIDTH - GAP).coerceIn(1, LOADOUT_KEY_MAX_WIDTH)
			for (row in loadoutRows) {
				text("Loadout ${row.slot}", left, y + 6, XclipsenUiTokens.TEXT_PRIMARY)
				place(row.keyButton, left + labelWidth, y, loadoutKeyWidth)
				val clearLeft = left + labelWidth + loadoutKeyWidth + GAP
				place(row.clearButton, clearLeft, y, REMOVE_WIDTH)
				row.clearButton.active = loadoutKey(profile, row.slot).isNotEmpty()
				val hint = loadoutHint(profile, row.slot)
				val hintLeft = clearLeft + REMOVE_WIDTH + GAP * 2
				if (hint != null && contentRight - hintLeft >= INLINE_HINT_MIN_WIDTH) {
					text(hint, hintLeft, y + 6, XclipsenUiTokens.TEXT_MUTED)
					y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
				} else {
					y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
					hint?.let { note(it, XclipsenUiTokens.TEXT_MUTED) }
				}
			}

			y += SECTION_GAP
			caption("Action keybinds")
			note("Runs the mod action when you press the key with no menu open.", XclipsenUiTokens.TEXT_MUTED)
			val actionLabelWidth = ProfileAction.entries.maxOf { font.width(it.displayName) } + GAP * 2
			val actionKeyWidth = (contentWidth - actionLabelWidth - REMOVE_WIDTH - GAP).coerceIn(1, LOADOUT_KEY_MAX_WIDTH)
			for (row in actionRows) {
				text(row.action.displayName, left, y + 6, XclipsenUiTokens.TEXT_PRIMARY)
				place(row.keyButton, left + actionLabelWidth, y, actionKeyWidth)
				place(row.clearButton, left + actionLabelWidth + actionKeyWidth + GAP, y, REMOVE_WIDTH)
				row.clearButton.active = actionKey(profile, row.action).isNotEmpty()
				y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
				actionHint(profile, row.action)?.let { note(it, XclipsenUiTokens.TEXT_MUTED) }
			}

			y += SECTION_GAP
			caption("Auto-activate on islands", profile.autoIslands.size.takeIf { it > 0 }?.toString())
			note("Becomes active when you arrive on a selected island. You are on: ${currentIslandName()}", XclipsenUiTokens.TEXT_MUTED)
			note("On an island without a profile, the one you had before comes back.", XclipsenUiTokens.TEXT_MUTED)
			islandConflictHint(profile)?.let { note(it, XclipsenUiTokens.TEXT_MUTED) }
			val columns = ((contentWidth + GAP) / (ISLAND_CHIP_MIN_WIDTH + GAP)).coerceAtLeast(1)
			val chipWidth = (contentWidth - GAP * (columns - 1)) / columns
			islandChips.forEachIndexed { index, chip ->
				val column = index % columns
				if (column == 0 && index > 0) y += XclipsenUiTokens.CONTROL_HEIGHT + GAP
				place(chip, left + column * (chipWidth + GAP), y, chipWidth)
			}
			if (islandChips.isNotEmpty()) y += XclipsenUiTokens.CONTROL_HEIGHT + ROW_SPACING
		}
		editorContentHeight = y + editorScroll - b.viewportTop + 2

		for (widget in editorWidgets()) {
			widget.visible = widget in placed && widget.y >= b.viewportTop && widget.bottom <= b.viewportBottom
		}
	}

	private fun editorWidgets(): List<AbstractWidget> = buildList {
		add(nameField)
		add(activeToggle)
		commandRows.forEach { row ->
			add(row.keyButton)
			add(row.field)
			add(row.removeButton)
		}
		add(addBindingButton)
		loadoutRows.forEach { row ->
			add(row.keyButton)
			add(row.clearButton)
		}
		actionRows.forEach { row ->
			add(row.keyButton)
			add(row.clearButton)
		}
		addAll(islandChips)
	}

	private fun nameIssue(profile: ActivityProfile): String? {
		if (profile.name.isBlank()) return "Enter a profile name."
		val lower = profile.name.lowercase(Locale.ROOT)
		if (profiles.any { it !== profile && it.name.lowercase(Locale.ROOT) == lower }) return "Another profile already uses this name."
		return null
	}

	/** Blocking problems of one command row; rows with neither key nor command are ignored and dropped on save. */
	private fun commandIssue(binding: ProfileCommandBinding): String? {
		val hasKey = binding.key.isNotBlank()
		val hasCommand = binding.command.isNotBlank()
		return when {
			!hasKey && !hasCommand -> null
			!hasKey -> "Choose a key for this command."
			!hasCommand -> "Enter the command to send."
			ProfilesFeature.normalizeCommand(binding.command) == null -> "Use one server command without ;, &&, ||, control characters, or /xclipsen."
			else -> null
		}
	}

	/** Non-blocking notes: shared keys and duplicate commands are allowed, so they only get a muted hint. */
	private fun commandHint(profile: ActivityProfile, binding: ProfileCommandBinding): String? {
		val key = binding.key
		if (key.isBlank()) return null
		val hints = ArrayList<String>(3)
		val shared = profile.commandBindings.count { it !== binding && it.key == key }
		if (shared > 0) hints += "Shared with $shared other keybind${if (shared == 1) "" else "s"} (runs in list order)"
		profile.loadoutBindings.firstOrNull { it.key == key }?.let { hints += "Also on Loadout ${it.loadoutSlot}" }
		profile.actionBindings.firstOrNull { it.key == key }?.let { binding ->
			ProfileAction.from(binding.action)?.let { hints += "Also on ${it.displayName}" }
		}
		conflictHint(key)?.let { hints += it }
		return hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
	}

	private fun loadoutHint(profile: ActivityProfile, slot: Int): String? {
		val key = loadoutKey(profile, slot)
		if (key.isBlank()) return null
		val hints = ArrayList<String>(3)
		val others = profile.loadoutBindings.filter { it.loadoutSlot != slot && it.key == key }.map(ProfileLoadoutBinding::loadoutSlot)
		if (others.isNotEmpty()) {
			hints += "Also on Loadout ${others.first()}${if (others.size > 1) " +${others.size - 1}" else ""} (lower slot wins)"
		}
		if (profile.commandBindings.any { it.key == key }) hints += "Also a command key"
		profile.actionBindings.firstOrNull { it.key == key }?.let { binding ->
			ProfileAction.from(binding.action)?.let { hints += "Also on ${it.displayName}" }
		}
		conflictHint(key)?.let { hints += it }
		return hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
	}

	private fun actionHint(profile: ActivityProfile, action: ProfileAction): String? {
		val key = actionKey(profile, action)
		if (key.isBlank()) return null
		val hints = ArrayList<String>(3)
		if (profile.commandBindings.any { it.key == key }) hints += "Also a command key (both run)"
		profile.loadoutBindings.firstOrNull { it.key == key }
			?.let { hints += "Also on Loadout ${it.loadoutSlot} (the loadout wins while the Loadouts menu is expected or open)" }
		profile.actionBindings.firstOrNull { it.key == key && it.action != action.name }
			?.let { other -> ProfileAction.from(other.action)?.let { hints += "Also on ${it.displayName}" } }
		conflictHint(key)?.let { hints += it }
		return hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
	}

	private fun conflictHint(key: String): String? {
		val conflicts = conflictCache.getOrPut(key) { ProfilesFeature.conflictingMappings(key) }
		if (conflicts.isEmpty()) return null
		val extra = if (conflicts.size > 2) " +${conflicts.size - 2}" else ""
		return "Also bound to ${conflicts.take(2).joinToString()}$extra"
	}

	/** Names the islands of [profile] that an earlier profile already claims; the earlier one wins there. */
	private fun islandConflictHint(profile: ActivityProfile): String? {
		val index = profiles.indexOf(profile)
		val conflicts = profile.autoIslands.mapNotNull { island ->
			profiles.take(index).firstOrNull { island in it.autoIslands }?.let { owner -> islandName(island) to displayName(owner) }
		}
		if (conflicts.isEmpty()) return null
		val (island, owner) = conflicts.first()
		val extra = if (conflicts.size > 1) " +${conflicts.size - 1}" else ""
		return "$island$extra is also on $owner, which is higher in the list and wins"
	}

	private fun toggleAutoIsland(island: IslandType) {
		val profile = selectedProfile() ?: return
		if (!profile.autoIslands.remove(island.name)) {
			profile.autoIslands += island.name
			val order = ProfilesFeature.selectableIslands().map(IslandType::name)
			profile.autoIslands.sortBy(order::indexOf)
		}
		clearStatus()
		layoutAll()
	}

	private fun currentIslandName(): String = LocationTracker.currentIsland
		.takeUnless { it == IslandType.NONE || it == IslandType.UNKNOWN }
		?.let(WaypointFeature::islandDisplayName)
		?: "unknown"

	private fun islandName(raw: String): String =
		IslandType.entries.firstOrNull { it.name == raw }?.let(WaypointFeature::islandDisplayName) ?: raw

	private fun onNameChanged(value: String) {
		val profile = selectedProfile() ?: return
		profile.name = ProfilesFeature.normalizeProfileName(value)
		clearStatus()
		layoutAll()
	}

	private fun setSelectedActive(on: Boolean) {
		val profile = selectedProfile() ?: return
		activeId = when {
			on -> profile.id
			activeId == profile.id -> ""
			else -> activeId
		}
		setStatus(if (on) "${displayName(profile)} will be the active profile." else "No profile will be active.", error = false)
		layoutAll()
	}

	private fun createProfile() {
		if (profiles.size >= ProfilesFeature.MAX_PROFILES) {
			setStatus("The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached.", error = true)
			return
		}
		val profile = ActivityProfile().also {
			it.id = UUID.randomUUID().toString()
			it.name = nextProfileName()
		}
		profiles += profile
		if (activeId.isEmpty()) activeId = profile.id
		applySelection(profiles.lastIndex)
		nameField.moveCursorToEnd(false)
		nameField.setHighlightPos(0)
		pendingFocus = nameField
		setStatus("Created ${profile.name}. Type a name, then add keybinds.", error = false)
	}

	private fun copyProfile() {
		val source = selectedProfile() ?: return
		if (profiles.size >= ProfilesFeature.MAX_PROFILES) {
			setStatus("The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached.", error = true)
			return
		}
		// Islands stay with the original; a copy claiming the same islands would never win them.
		val copy = source.copy().also {
			it.id = UUID.randomUUID().toString()
			it.name = copyName(source.name)
			it.autoIslands = mutableListOf()
		}
		profiles.add(selectedIndex + 1, copy)
		applySelection(selectedIndex + 1)
		setStatus("Copied ${displayName(source)} as ${copy.name}${if (source.autoIslands.isEmpty()) "" else " without its islands"}.", error = false)
	}

	private fun deleteProfile() {
		val profile = selectedProfile() ?: return
		if (!confirmDelete) {
			confirmDelete = true
			setStatus("Press Sure? to delete ${displayName(profile)} and all of its keybinds.", error = true, prompt = true)
			return
		}
		confirmDelete = false
		profiles.removeAt(selectedIndex)
		if (activeId == profile.id) activeId = ""
		applySelection(selectedIndex)
		setStatus("Deleted ${displayName(profile)}.", error = false)
	}

	private fun moveProfile(offset: Int) {
		val target = selectedIndex + offset
		if (selectedIndex !in profiles.indices || target !in profiles.indices) return
		profiles.add(target, profiles.removeAt(selectedIndex))
		selectedIndex = target
		clearStatus()
		ensureSelectedRowVisible()
		layoutAll()
	}

	private fun selectProfile(index: Int) {
		if (index in profiles.indices && index != selectedIndex) {
			applySelection(index)
			clearStatus()
		} else {
			ensureSelectedRowVisible()
			layoutAll()
		}
	}

	/** Switches the editor to [index] (clamped), rebuilding the per-profile command rows. */
	private fun applySelection(index: Int) {
		selectedIndex = if (profiles.isEmpty()) -1 else index.coerceIn(0, profiles.lastIndex)
		capture = null
		confirmDelete = false
		editorScroll = 0
		deferredFieldFocus = null
		attachWidgets()
		loadSelectedFields()
		ensureSelectedRowVisible()
		layoutAll()
	}

	private fun loadSelectedFields() {
		loadingFields = true
		nameField.value = selectedProfile()?.name.orEmpty()
		nameField.moveCursorToStart(false)
		loadingFields = false
	}

	private fun addCommandBinding() {
		val profile = selectedProfile() ?: return
		if (profile.commandBindings.size >= ProfilesFeature.MAX_COMMAND_BINDINGS) {
			setStatus("The maximum of ${ProfilesFeature.MAX_COMMAND_BINDINGS} command keybinds has been reached.", error = true)
			return
		}
		val binding = ProfileCommandBinding()
		profile.commandBindings += binding
		attachWidgets()
		startCapture(CommandTarget(binding))
		commandRows.lastOrNull()?.let { revealInEditor(it.field) }
	}

	private fun removeCommandBinding(binding: ProfileCommandBinding) {
		val profile = selectedProfile() ?: return
		if (capture == CommandTarget(binding)) capture = null
		if (deferredFieldFocus != null && commandRows.any { it.binding === binding && it.field === deferredFieldFocus }) deferredFieldFocus = null
		profile.commandBindings.removeIf { it === binding }
		attachWidgets()
		pendingFocus = addBindingButton
		setStatus("Keybind removed.", error = false)
		layoutAll()
	}

	private fun toggleCapture(target: KeyTarget) {
		if (capture == target) cancelCapture() else startCapture(target)
	}

	private fun startCapture(target: KeyTarget) {
		// Capture never runs while a text field holds focus; the key press must not also type into it.
		if (focused is EditBox) setFocused(null)
		deferredFieldFocus = null
		capture = target
		setStatus("Press a key to bind. Esc cancels, Backspace clears.", error = false)
		layoutAll()
	}

	private fun cancelCapture() {
		capture = null
		setStatus("Key capture canceled.", error = false)
		layoutAll()
	}

	private fun clearKey(target: KeyTarget) {
		capture = null
		assignKey(target, "")
		setStatus("Key cleared.", error = false)
		layoutAll()
	}

	private fun handleCaptureKey(target: KeyTarget, input: KeyEvent) {
		when (input.key()) {
			InputConstants.KEY_ESCAPE -> {
				cancelCapture()
				return
			}
			InputConstants.KEY_BACKSPACE, InputConstants.KEY_DELETE -> {
				clearKey(target)
				return
			}
		}
		val keyName = ProfilesFeature.keyName(input)
		if (keyName == null) {
			setStatus("Use a regular keyboard key. Enter and Tab are reserved; Esc cancels.", error = true)
			return
		}
		capture = null
		assignKey(target, keyName)
		val label = keyLabelCache.getOrPut(keyName) { ProfilesFeature.keyDisplayName(keyName) }
		if (target is CommandTarget && target.binding.command.isBlank()) {
			deferredFieldFocus = commandRows.firstOrNull { it.binding === target.binding }?.field
			setStatus("Bound $label. Now type the command to send.", error = false)
		} else {
			setStatus("Bound $label.", error = false)
		}
		layoutAll()
	}

	private fun assignKey(target: KeyTarget, key: String) {
		val profile = selectedProfile() ?: return
		when (target) {
			is CommandTarget -> target.binding.key = key
			is LoadoutTarget -> {
				profile.loadoutBindings.removeIf { it.loadoutSlot == target.slot }
				if (key.isNotBlank()) {
					profile.loadoutBindings += ProfileLoadoutBinding().also {
						it.loadoutSlot = target.slot
						it.key = key
					}
					profile.loadoutBindings.sortBy(ProfileLoadoutBinding::loadoutSlot)
				}
			}
			is ActionTarget -> {
				profile.actionBindings.removeIf { it.action == target.action.name }
				if (key.isNotBlank()) {
					profile.actionBindings += ProfileActionBinding().also {
						it.action = target.action.name
						it.key = key
					}
					profile.actionBindings.sortBy { ProfileAction.from(it.action)?.ordinal ?: 0 }
				}
			}
		}
	}

	private fun keyLabel(target: KeyTarget): String {
		if (capture == target) return "Press a key…"
		val key = when (target) {
			is CommandTarget -> target.binding.key
			is LoadoutTarget -> selectedProfile()?.let { loadoutKey(it, target.slot) }.orEmpty()
			is ActionTarget -> selectedProfile()?.let { actionKey(it, target.action) }.orEmpty()
		}
		if (key.isBlank()) return "Click to bind"
		return keyLabelCache.getOrPut(key) { ProfilesFeature.keyDisplayName(key) }
	}

	private fun keyButtonFor(target: KeyTarget): XclipsenChipButton? = when (target) {
		is CommandTarget -> commandRows.firstOrNull { it.binding === target.binding }?.keyButton
		is LoadoutTarget -> loadoutRows.getOrNull(target.slot - 1)?.keyButton
		is ActionTarget -> actionRows.firstOrNull { it.action == target.action }?.keyButton
	}

	private fun keyButtonTargets(): List<Pair<XclipsenChipButton, KeyTarget>> =
		commandRows.map { it.keyButton to it.target } + loadoutRows.map { it.keyButton to it.target } +
			actionRows.map { it.keyButton to it.target }

	/**
	 * Saves the working copy unless it is unchanged. Incomplete parts (blank or duplicate names, half-filled or invalid
	 * command rows) do not block the save; normalization fixes or drops them, and the note goes to chat when closing.
	 */
	private fun persist(closing: Boolean): Boolean {
		if (snapshot() == savedSnapshot) return true
		refreshDerivedState()
		val skipped = blockingError
		val config = mod.config().copy()
		config.activityProfiles = profiles.map(::toSavedProfile).toMutableList()
		config.activeActivityProfileId = activeId
		ProfilesFeature.normalizeConfig(config)
		try {
			mod.saveAndApplyConfig(config)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save profiles", exception)
			setStatus("Failed to save profiles.", error = true)
			return false
		}
		savedSnapshot = snapshot()
		(parent as? XclipsenConfigRefreshable)?.refreshAfterExternalConfigChange()
		if (skipped != null) {
			if (closing) {
				minecraft.player?.sendSystemMessage(Component.literal("Profiles: saved, but skipped $skipped").withStyle(ChatFormatting.YELLOW))
			} else {
				setStatus("Saved, but skipped $skipped", error = true)
			}
		}
		return true
	}

	private fun toSavedProfile(profile: ActivityProfile): ActivityProfile = ActivityProfile().also { saved ->
		saved.id = profile.id
		saved.name = ProfilesFeature.normalizeProfileName(profile.name)
		saved.commandBindings = profile.commandBindings
			.filterNot(::isEmptyBinding)
			.map { binding ->
				ProfileCommandBinding().also {
					it.key = binding.key
					it.command = ProfilesFeature.normalizeCommand(binding.command).orEmpty()
				}
			}
			.toMutableList()
		saved.loadoutBindings = profile.loadoutBindings.map(ProfileLoadoutBinding::copy).toMutableList()
		saved.actionBindings = profile.actionBindings.map(ProfileActionBinding::copy).toMutableList()
		saved.autoIslands = profile.autoIslands.toMutableList()
	}

	private fun snapshot(): String = buildString {
		append(activeId.takeIf { id -> profiles.any { it.id == id } }.orEmpty()).append('\n')
		for (profile in profiles) {
			append(profile.id).append(SEPARATOR).append(profile.name).append(SEPARATOR)
			for (binding in profile.commandBindings) {
				if (isEmptyBinding(binding)) continue
				append(binding.key).append('=').append(ProfilesFeature.normalizeCommand(binding.command) ?: binding.command.trim()).append(SEPARATOR)
			}
			append('\n')
			for (binding in profile.loadoutBindings.sortedBy(ProfileLoadoutBinding::loadoutSlot)) {
				append(binding.loadoutSlot).append('=').append(binding.key).append(SEPARATOR)
			}
			append('\n')
			for (binding in profile.actionBindings) {
				append(binding.action).append('=').append(binding.key).append(SEPARATOR)
			}
			append('\n')
			profile.autoIslands.forEach { append(it).append(SEPARATOR) }
			append('\n')
		}
	}

	private fun isEmptyBinding(binding: ProfileCommandBinding): Boolean = binding.key.isBlank() && binding.command.isBlank()

	private fun applyPendingFocus() {
		val target = pendingFocus
		pendingFocus = null
		val current = focused
		when {
			target != null && children().any { it === target } -> setFocused(target)
			current != null && children().none { it === current } -> setFocused(null)
		}
	}

	private fun revealInEditor(widget: AbstractWidget) {
		val b = bounds()
		val delta = when {
			widget.y < b.viewportTop -> widget.y - b.viewportTop
			widget.bottom + NOTE_HEIGHT > b.viewportBottom -> widget.bottom + NOTE_HEIGHT - b.viewportBottom
			else -> 0
		}
		if (delta == 0) return
		editorScroll += delta
		layoutAll()
	}

	private fun ensureSelectedRowVisible() {
		if (selectedIndex < 0) return
		val visible = visibleRowCount(bounds())
		if (selectedIndex < listScroll) listScroll = selectedIndex
		if (selectedIndex >= listScroll + visible) listScroll = selectedIndex - visible + 1
	}

	private fun setStatus(message: String, error: Boolean, prompt: Boolean = false) {
		status = message
		statusError = error
		statusIsPrompt = prompt
	}

	private fun clearStatus() {
		status = ""
		statusError = false
		statusIsPrompt = false
	}

	private fun selectedProfile(): ActivityProfile? = profiles.getOrNull(selectedIndex)

	private fun loadoutKey(profile: ActivityProfile, slot: Int): String =
		profile.loadoutBindings.firstOrNull { it.loadoutSlot == slot }?.key.orEmpty()

	private fun actionKey(profile: ActivityProfile, action: ProfileAction): String =
		profile.actionBindings.firstOrNull { it.action == action.name }?.key.orEmpty()

	private fun displayName(profile: ActivityProfile): String = profile.name.ifBlank { "Unnamed profile" }

	private fun nameTaken(name: String): Boolean {
		val lower = name.lowercase(Locale.ROOT)
		return profiles.any { it.name.lowercase(Locale.ROOT) == lower }
	}

	private fun nextProfileName(): String {
		var number = profiles.size + 1
		while (nameTaken("Profile $number")) number++
		return "Profile $number"
	}

	private fun copyName(source: String): String {
		val base = source.ifBlank { "Profile" }
		var number = 1
		while (true) {
			val suffix = if (number == 1) " Copy" else " Copy $number"
			val candidate = ProfilesFeature.normalizeProfileName(takeCodePoints(base, ProfilesFeature.MAX_PROFILE_NAME_LENGTH - suffix.length).trimEnd() + suffix)
			if (!nameTaken(candidate)) return candidate
			number++
		}
	}

	private fun takeCodePoints(value: String, maximum: Int): String {
		if (value.codePointCount(0, value.length) <= maximum) return value
		return value.substring(0, value.offsetByCodePoints(0, maximum.coerceAtLeast(0)))
	}

	private fun visibleRowCount(b: Layout): Int = ((b.listRowsBottom - b.listRowsTop + ROW_GAP) / (ROW_HEIGHT + ROW_GAP)).coerceAtLeast(1)

	private fun bounds(): Layout {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val gap = XclipsenUiTokens.SPACING_SM
		val left = margin
		val top = margin
		val right = (width - margin).coerceAtLeast(left + MIN_WINDOW_WIDTH)
		val bottom = (height - margin).coerceAtLeast(top + MIN_WINDOW_HEIGHT)
		val footerTop = bottom - XclipsenScreenChrome.FOOTER_HEIGHT
		val bodyTop = top + XclipsenScreenChrome.HEADER_HEIGHT + gap
		val bodyBottom = footerTop - gap
		val inner = right - left - gap * 3
		val listWidth = (inner * 0.32).toInt().coerceIn(LIST_MIN_WIDTH, LIST_MAX_WIDTH).coerceAtMost(inner - EDITOR_MIN_WIDTH)
		val listLeft = left + gap
		val listRight = listLeft + listWidth
		val listActionsTop = bodyBottom - XclipsenUiTokens.CONTROL_HEIGHT - XclipsenUiTokens.SPACING_XS
		return Layout(
			left = left,
			top = top,
			right = right,
			bottom = bottom,
			footerTop = footerTop,
			bodyTop = bodyTop,
			bodyBottom = bodyBottom,
			listLeft = listLeft,
			listRight = listRight,
			listRowsTop = bodyTop + LIST_HEADER_HEIGHT,
			listRowsBottom = listActionsTop - XclipsenUiTokens.SPACING_XS,
			listActionsTop = listActionsTop,
			editorLeft = listRight + gap,
			editorRight = right - gap,
			viewportTop = bodyTop + XclipsenUiTokens.SPACING_XS,
			viewportBottom = bodyBottom - XclipsenUiTokens.SPACING_XS,
		)
	}

	private fun keyButton(target: KeyTarget): XclipsenChipButton = XclipsenChipButton(
		{ keyLabel(target) },
		{ toggleCapture(target) },
		selected = { capture == target },
		tooltip = KEY_TOOLTIP,
	)

	/** One focusable profile entry in the list; selecting it switches the editor. */
	private inner class ProfileRowButton(private val index: Int) :
		AbstractButton(0, 0, 100, ROW_HEIGHT, Component.empty()) {
		init {
			setTooltip(Tooltip.create(Component.literal("Double-click to make this profile active.")))
			setTooltipDelay(Duration.ofMillis(ROW_TOOLTIP_DELAY_MS))
		}

		override fun onPress(input: InputWithModifiers) {
			selectProfile(index)
		}

		override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
			val profile = profiles.getOrNull(index) ?: return
			val selected = index == selectedIndex
			val hovered = isHovered()
			XclipsenScreenChrome.drawRow(context, x, y, right, bottom, selected, hovered)
			if (isFocused && Minecraft.getInstance().lastInputType.isKeyboard) {
				context.outline(x, y, width, height, XclipsenUiTokens.ACCENT)
			}
			val active = profile.id == activeId
			val markerWidth = if (active) font.width(ACTIVE_MARKER) + XclipsenUiTokens.SPACING_MD else 0
			val textLeft = x + ROW_TEXT_INSET
			val textWidth = right - textLeft - XclipsenUiTokens.SPACING_SM - markerWidth
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, displayName(profile), textWidth),
				textLeft,
				y + 4,
				if (selected || hovered) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY,
				false,
			)
			val issue = profile.id in profileIssues
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, if (issue) "Needs attention" else rowSummaries.getOrElse(index) { "" }, right - textLeft - XclipsenUiTokens.SPACING_SM),
				textLeft,
				y + 14,
				if (issue) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED,
				false,
			)
			if (active) {
				context.text(font, ACTIVE_MARKER, right - XclipsenUiTokens.SPACING_SM - font.width(ACTIVE_MARKER), y + 4, XclipsenUiTokens.ACCENT, false)
			}
		}

		override fun updateWidgetNarration(output: NarrationElementOutput) {
			val profile = profiles.getOrNull(index)
			message = Component.literal(profile?.let { displayName(it) + if (it.id == activeId) ", active" else "" }.orEmpty())
			defaultButtonNarrationText(output)
		}
	}

	/** Key button, command field, and remove chip for one command binding; edits write straight into [binding]. */
	private inner class CommandRow(val binding: ProfileCommandBinding) {
		val target = CommandTarget(binding)
		val keyButton = keyButton(target)
		val field: EditBox = EditBox(font, 0, 0, 150, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Server command")).also {
			it.setMaxLength(ProfilesFeature.MAX_COMMAND_LENGTH + 1)
			it.setHint(Component.literal("/warp hub"))
			it.setBordered(true)
			it.value = binding.command
			it.moveCursorToStart(false)
			it.setResponder { value ->
				binding.command = value
				clearStatus()
				layoutAll()
			}
		}
		val removeButton = XclipsenChipButton(
			{ "✕" },
			{ removeCommandBinding(binding) },
			style = XclipsenChipButton.Style.DANGER,
			tooltip = "Remove this keybind.",
		)
	}

	/** Key button and clear chip for one slot on page 1 of the Hypixel Loadouts menu. */
	private inner class LoadoutRow(val slot: Int) {
		val target = LoadoutTarget(slot)
		val keyButton = keyButton(target)
		val clearButton = XclipsenChipButton(
			{ "✕" },
			{ clearKey(target) },
			style = XclipsenChipButton.Style.DANGER,
			tooltip = "Clear this loadout key.",
		)
	}

	/** Key button and clear chip for one mod action. */
	private inner class ActionRow(val action: ProfileAction) {
		val target = ActionTarget(action)
		val keyButton = keyButton(target)
		val clearButton = XclipsenChipButton(
			{ "✕" },
			{ clearKey(target) },
			style = XclipsenChipButton.Style.DANGER,
			tooltip = "Clear this action key.",
		)
	}

	private sealed interface KeyTarget

	/** Identifies a command binding by instance, so capture follows the row even when other rows are added or removed. */
	private data class CommandTarget(val binding: ProfileCommandBinding) : KeyTarget

	private data class LoadoutTarget(val slot: Int) : KeyTarget

	private data class ActionTarget(val action: ProfileAction) : KeyTarget

	private data class EditorText(val text: String, val x: Int, val y: Int, val color: Int, val caption: Boolean)

	private data class Layout(
		val left: Int,
		val top: Int,
		val right: Int,
		val bottom: Int,
		val footerTop: Int,
		val bodyTop: Int,
		val bodyBottom: Int,
		val listLeft: Int,
		val listRight: Int,
		val listRowsTop: Int,
		val listRowsBottom: Int,
		val listActionsTop: Int,
		val editorLeft: Int,
		val editorRight: Int,
		val viewportTop: Int,
		val viewportBottom: Int,
	)

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenProfilesScreen")
		const val MIN_WINDOW_WIDTH = 300
		const val MIN_WINDOW_HEIGHT = 200
		const val LIST_MIN_WIDTH = 136
		const val LIST_MAX_WIDTH = 210
		const val EDITOR_MIN_WIDTH = 140
		const val LIST_HEADER_HEIGHT = 24
		const val ROW_HEIGHT = 24
		const val ROW_GAP = 2
		const val ROW_TEXT_INSET = 8
		const val ARROW_WIDTH = 18
		const val ARROW_HEIGHT = 16
		const val GAP = XclipsenUiTokens.SPACING_XS
		const val ROW_SPACING = 3
		const val SECTION_GAP = 6
		const val CAPTION_HEIGHT = 14
		const val NOTE_HEIGHT = 11
		const val SCROLLBAR_INSET = 5
		const val SCROLL_STEP = 18
		const val STACK_WIDTH = 220
		const val ACTIVE_TOGGLE_WIDTH = 84
		const val KEY_MIN_WIDTH = 70
		const val KEY_MAX_WIDTH = 120
		const val LOADOUT_KEY_MAX_WIDTH = 130
		const val REMOVE_WIDTH = XclipsenUiTokens.CONTROL_HEIGHT
		const val ADD_BUTTON_WIDTH = 120
		const val INLINE_HINT_MIN_WIDTH = 70
		const val ISLAND_CHIP_MIN_WIDTH = 104
		const val ROW_TOOLTIP_DELAY_MS = 700L
		const val SEPARATOR = '\u0000'
		const val ACTIVE_MARKER = "ACTIVE"
		const val EMPTY_STATE_TEXT = "No profiles yet — press + New"
		const val KEY_TOOLTIP = "Click, then press a key. Right-click or Backspace clears it."
	}
}
