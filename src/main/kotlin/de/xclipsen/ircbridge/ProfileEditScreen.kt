package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW
import java.io.IOException
import java.util.Locale

class ProfileEditScreen(
	private val parent: Screen,
	private val mod: XclipsenIrcBridgeClient,
	profile: ActivityProfile,
	private val creating: Boolean,
) : Screen(Component.literal(if (creating) "New Profile" else "Edit Profile")) {
	private val minecraftProfileId = Minecraft.getInstance().user.profileId
	private val initial = profile.copy()
	private val working = profile.copy()
	private var tab = Tab.COMMANDS
	private var selectedCommandIndex = -1
	private var selectedLoadoutSlot = 1
	private var commandScrollOffset = 0
	private var loadoutScrollOffset = 0
	private var capturedKey = ""
	private var capturingKey = false
	private var status = ""

	private lateinit var commandsTabButton: Button
	private lateinit var loadoutsTabButton: Button
	private lateinit var keyButton: Button
	private lateinit var clearKeyButton: Button
	private lateinit var commandField: EditBox
	private lateinit var applyCommandButton: Button
	private lateinit var newCommandButton: Button
	private lateinit var removeCommandButton: Button
	private lateinit var saveButton: Button
	private lateinit var cancelButton: Button

	override fun init() {
		super.init()
		commandsTabButton = button("Command Keybinds") { switchTab(Tab.COMMANDS) }
		loadoutsTabButton = button("Loadout Keybinds") { switchTab(Tab.LOADOUTS) }
		keyButton = button("Unbound") { capturingKey = true; updateWidgets() }
		clearKeyButton = button("Clear") { clearCapturedKey() }
		commandField = addRenderableWidget(EditBox(font, 0, 0, 240, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Server command"))).also {
			it.setMaxLength(ProfilesFeature.MAX_COMMAND_LENGTH + 1)
			it.setHint(Component.literal("/warp cn"))
		}
		applyCommandButton = button("Apply Binding", ::applyCommandBinding)
		newCommandButton = button("New Binding", ::newCommandBinding)
		removeCommandButton = button("Remove", ::removeCommandBinding)
		saveButton = button(if (creating) "Create" else "Save", ::saveAndClose)
		cancelButton = button("Cancel", ::requestClose)
		selectCommand(working.commandBindings.indices.firstOrNull() ?: -1)
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	// Resizing or returning from a child screen only re-lays out the existing widgets so typed values survive.
	override fun repositionElements() {
		layoutWidgets()
	}

	override fun onClose() {
		requestClose()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		val layout = layout()
		context.fill(layout.left, layout.top, layout.right, layout.bottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(layout.left, layout.top, layout.right, layout.top + 2, XclipsenUiTokens.ACCENT)
		context.text(font, if (creating) "NEW PROFILE: ${working.name}" else "EDIT PROFILE: ${working.name}", layout.left + 12, layout.top + 10, XclipsenUiTokens.TEXT_WHITE, true)

		context.enableScissor(layout.left + 8, layout.listTop, layout.right - 8, layout.listBottom)
		when (tab) {
			Tab.COMMANDS -> drawCommandRows(context, layout, mouseX, mouseY)
			Tab.LOADOUTS -> drawLoadoutRows(context, layout, mouseX, mouseY)
		}
		context.disableScissor()

		context.text(font, "Key", layout.left + 12, layout.editorTop + 7, XclipsenUiTokens.TEXT_MUTED, false)
		if (tab == Tab.COMMANDS) {
			context.text(font, "Command", layout.left + 12, layout.editorTop + 34, XclipsenUiTokens.TEXT_MUTED, false)
		} else {
			val selectedText = "Selected: loadout slot $selectedLoadoutSlot on page 1"
			val contentWidth = (layout.right - layout.left - 24).coerceAtLeast(1)
			val keyWidth = (contentWidth - 100).coerceAtLeast(1).coerceAtMost(130)
			val selectedX = layout.left + 48 + keyWidth + 70
			val selectedWidth = layout.right - 12 - selectedX
			if (selectedWidth > 8) context.text(font, trimToWidth(selectedText, selectedWidth), selectedX, layout.editorTop + 7, XclipsenUiTokens.TEXT_MUTED, false)
		}
		if (status.isNotBlank()) {
			val error = status.startsWith("Enter") || status.startsWith("Choose") || status.startsWith("Duplicate") || status.startsWith("Failed") || status.startsWith("Apply")
			context.text(font, status, layout.left + 12, layout.bottom - 50, if (error) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED, false)
		}
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (click.button() == 0) {
			val layout = layout()
			if (click.x().toInt() in layout.left + 10 until layout.right - 10 && click.y().toInt() in layout.listTop until layout.listBottom) {
				val row = (click.y().toInt() - layout.listTop + currentScrollOffset()) / ROW_HEIGHT
				when (tab) {
					Tab.COMMANDS -> if (row in working.commandBindings.indices) {
						selectCommand(row)
						return true
					}
					Tab.LOADOUTS -> if (row in 0 until ProfilesFeature.LOADOUT_SLOT_COUNT) {
						selectedLoadoutSlot = row + 1
						capturedKey = loadoutBinding(selectedLoadoutSlot)?.key.orEmpty()
						capturingKey = false
						status = ""
						updateWidgets()
						return true
					}
				}
			}
		}
		return super.mouseClicked(click, doubled)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val layout = layout()
		if (mouseX.toInt() in layout.left until layout.right && mouseY.toInt() in layout.listTop until layout.listBottom) {
			val rowCount = if (tab == Tab.COMMANDS) working.commandBindings.size else ProfilesFeature.LOADOUT_SLOT_COUNT
			val maximum = (rowCount * ROW_HEIGHT - (layout.listBottom - layout.listTop)).coerceAtLeast(0)
			val next = (currentScrollOffset() - verticalAmount.toInt() * ROW_HEIGHT).coerceIn(0, maximum)
			if (tab == Tab.COMMANDS) commandScrollOffset = next else loadoutScrollOffset = next
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (!capturingKey) return super.keyPressed(input)
		when (input.key()) {
			GLFW.GLFW_KEY_ESCAPE -> {
				capturingKey = false
				status = "Key capture canceled."
				updateWidgets()
				return true
			}
			GLFW.GLFW_KEY_BACKSPACE, GLFW.GLFW_KEY_DELETE -> {
				clearCapturedKey()
				return true
			}
		}
		val keyName = ProfilesFeature.keyName(input)
		if (keyName == null) {
			status = "Choose a normal keyboard key; Escape, Enter, Tab, Backspace, and Delete are reserved."
			return true
		}
		if (tab == Tab.LOADOUTS && working.loadoutBindings.any { it.loadoutSlot != selectedLoadoutSlot && it.key == keyName }) {
			status = "Duplicate loadout key. Each loadout key must be unique in this profile."
			return true
		}
		capturedKey = keyName
		capturingKey = false
		if (tab == Tab.LOADOUTS) setLoadoutBinding(selectedLoadoutSlot, keyName)
		showConflictWarning(keyName)
		updateWidgets()
		return true
	}

	private fun drawCommandRows(context: GuiGraphicsExtractor, layout: Layout, mouseX: Int, mouseY: Int) {
		for ((index, binding) in working.commandBindings.withIndex()) {
			val y = layout.listTop + index * ROW_HEIGHT - commandScrollOffset
			if (y + ROW_HEIGHT <= layout.listTop || y >= layout.listBottom) continue
			drawRowBackground(context, layout, y, index == selectedCommandIndex, mouseX, mouseY)
			val key = ProfilesFeature.keyDisplayName(binding.key)
			context.text(font, key, layout.left + 18, y + 7, XclipsenUiTokens.ACCENT, false)
			val command = "/${binding.command}"
			context.text(font, trimToWidth(command, layout.right - layout.left - 150), layout.left + 130, y + 7, XclipsenUiTokens.TEXT_PRIMARY, false)
		}
		if (working.commandBindings.isEmpty()) context.text(font, "No command keybinds configured.", layout.left + 18, layout.listTop + 8, XclipsenUiTokens.TEXT_DISABLED, false)
	}

	private fun drawLoadoutRows(context: GuiGraphicsExtractor, layout: Layout, mouseX: Int, mouseY: Int) {
		for (index in 0 until ProfilesFeature.LOADOUT_SLOT_COUNT) {
			val slotNumber = index + 1
			val y = layout.listTop + index * ROW_HEIGHT - loadoutScrollOffset
			if (y + ROW_HEIGHT <= layout.listTop || y >= layout.listBottom) continue
			drawRowBackground(context, layout, y, slotNumber == selectedLoadoutSlot, mouseX, mouseY)
			context.text(font, "Loadout slot $slotNumber", layout.left + 18, y + 7, XclipsenUiTokens.TEXT_PRIMARY, false)
			val key = loadoutBinding(slotNumber)?.key?.let(ProfilesFeature::keyDisplayName) ?: "Unbound"
			context.text(font, key, layout.right - 18 - font.width(key), y + 7, if (key == "Unbound") XclipsenUiTokens.TEXT_DISABLED else XclipsenUiTokens.ACCENT, false)
		}
	}

	private fun drawRowBackground(context: GuiGraphicsExtractor, layout: Layout, y: Int, selected: Boolean, mouseX: Int, mouseY: Int) {
		val hovered = mouseX in layout.left + 10 until layout.right - 10 && mouseY in y until y + ROW_HEIGHT
		if (selected) context.fill(layout.left + 10, y, layout.right - 10, y + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_SELECTED)
		else if (hovered) context.fill(layout.left + 10, y, layout.right - 10, y + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_HOVER)
		if (selected) context.fill(layout.left + 10, y, layout.left + 12, y + ROW_HEIGHT - 2, XclipsenUiTokens.ACCENT)
	}

	private fun switchTab(next: Tab) {
		if (tab == Tab.COMMANDS && next != Tab.COMMANDS && hasPendingCommandDraft()) {
			status = "Apply the current command binding before switching tabs."
			return
		}
		tab = next
		capturingKey = false
		status = ""
		if (tab == Tab.COMMANDS) {
			selectCommand(selectedCommandIndex.coerceAtMost(working.commandBindings.lastIndex))
		} else {
			capturedKey = loadoutBinding(selectedLoadoutSlot)?.key.orEmpty()
		}
		updateWidgets()
	}

	private fun selectCommand(index: Int) {
		selectedCommandIndex = index.takeIf { it in working.commandBindings.indices } ?: -1
		val binding = working.commandBindings.getOrNull(selectedCommandIndex)
		capturedKey = binding?.key.orEmpty()
		if (::commandField.isInitialized) commandField.value = binding?.command.orEmpty()
		capturingKey = false
		status = ""
		if (::keyButton.isInitialized) updateWidgets()
	}

	private fun newCommandBinding() {
		if (working.commandBindings.size >= ProfilesFeature.MAX_COMMAND_BINDINGS) {
			status = "The maximum of ${ProfilesFeature.MAX_COMMAND_BINDINGS} command keybinds has been reached."
			return
		}
		selectCommand(-1)
		commandField.setFocused(true)
	}

	private fun applyCommandBinding() {
		val key = ProfilesFeature.normalizeKeyName(capturedKey)
		if (key == null) {
			status = "Choose a key for this command binding."
			return
		}
		val command = ProfilesFeature.normalizeCommand(commandField.value)
		if (command == null) {
			status = "Enter one server command without chains, control characters, or /xclipsen."
			return
		}
		if (working.commandBindings.indices.any { it != selectedCommandIndex && working.commandBindings[it].command.equals(command, ignoreCase = true) }) {
			status = "Duplicate command. This server command is already configured."
			return
		}
		if (selectedCommandIndex in working.commandBindings.indices) {
			working.commandBindings[selectedCommandIndex].key = key
			working.commandBindings[selectedCommandIndex].command = command
		} else {
			if (working.commandBindings.size >= ProfilesFeature.MAX_COMMAND_BINDINGS) {
				status = "The maximum of ${ProfilesFeature.MAX_COMMAND_BINDINGS} command keybinds has been reached."
				return
			}
			working.commandBindings += ProfileCommandBinding().also { it.key = key; it.command = command }
			selectedCommandIndex = working.commandBindings.lastIndex
		}
		capturedKey = key
		commandField.value = command
		status = "Command binding applied."
		showConflictWarning(key)
		updateWidgets()
	}

	private fun removeCommandBinding() {
		if (selectedCommandIndex !in working.commandBindings.indices) return
		working.commandBindings.removeAt(selectedCommandIndex)
		selectCommand(selectedCommandIndex.coerceAtMost(working.commandBindings.lastIndex))
		status = "Command binding removed."
	}

	private fun clearCapturedKey() {
		capturedKey = ""
		capturingKey = false
		if (tab == Tab.LOADOUTS) setLoadoutBinding(selectedLoadoutSlot, "")
		status = "Key cleared."
		updateWidgets()
	}

	private fun setLoadoutBinding(slot: Int, key: String) {
		working.loadoutBindings.removeIf { it.loadoutSlot == slot }
		if (key.isNotBlank()) {
			working.loadoutBindings += ProfileLoadoutBinding().also { it.loadoutSlot = slot; it.key = key }
			working.loadoutBindings.sortBy(ProfileLoadoutBinding::loadoutSlot)
		}
	}

	private fun loadoutBinding(slot: Int): ProfileLoadoutBinding? = working.loadoutBindings.firstOrNull { it.loadoutSlot == slot }

	private fun showConflictWarning(key: String) {
		if (tab == Tab.COMMANDS && working.commandBindings.count { it.key == key } > 1) {
			status = "Shared key: commands run in list order, 0.2s apart."
			return
		}
		val conflicts = ProfilesFeature.conflictingMappings(key)
		status = if (conflicts.isEmpty()) "Key selected." else "Conflict allowed: ${conflicts.take(2).joinToString()}${if (conflicts.size > 2) " +${conflicts.size - 2}" else ""}."
	}

	private fun saveAndClose() {
		if (tab == Tab.COMMANDS && hasPendingCommandDraft()) {
			status = "Apply the current command binding before saving."
			return
		}
		if (Minecraft.getInstance().user.profileId != minecraftProfileId) {
			status = "Failed: Minecraft profile changed; reopen Profiles."
			return
		}
		val config = mod.config().copy()
		if (creating) {
			if (config.activityProfiles.size >= ProfilesFeature.MAX_PROFILES) {
				status = "Failed: the maximum profile count has been reached."
				return
			}
			if (config.activityProfiles.any { it.name.equals(working.name, ignoreCase = true) }) {
				status = "Failed: a profile with this name already exists."
				return
			}
			config.activityProfiles += working.copy()
		} else {
			val index = config.activityProfiles.indexOfFirst { it.id == working.id }
			if (index < 0) {
				status = "Failed: this profile no longer exists."
				return
			}
			config.activityProfiles[index] = working.copy()
		}
		ProfilesFeature.normalizeConfig(config)
		try {
			mod.saveAndApplyConfig(config)
			minecraft.setScreen(parent)
		} catch (_: IOException) {
			status = "Failed to save this profile."
		}
	}

	private fun requestClose() {
		if (!isDirty()) {
			minecraft.setScreen(parent)
			return
		}
		minecraft.setScreen(
			ConfirmScreen(
				{ discard -> minecraft.setScreen(if (discard) parent else this) },
				Component.literal("Discard profile changes?"),
				Component.literal("Unsaved keybind changes will be lost."),
				Component.literal("Discard"),
				CommonComponents.GUI_CANCEL,
			),
		)
	}

	private fun isDirty(): Boolean = !sameProfile(initial, working) || hasPendingCommandDraft()

	private fun hasPendingCommandDraft(): Boolean {
		if (tab != Tab.COMMANDS) return false
		val existing = working.commandBindings.getOrNull(selectedCommandIndex)
		return if (existing == null) capturedKey.isNotBlank() || commandField.value.isNotBlank()
		else capturedKey != existing.key || commandField.value.trim().removePrefix("/").trim() != existing.command
	}

	private fun sameProfile(left: ActivityProfile, right: ActivityProfile): Boolean =
		left.id == right.id && left.name == right.name &&
			left.commandBindings.size == right.commandBindings.size && left.commandBindings.indices.all { index ->
				left.commandBindings[index].key == right.commandBindings[index].key && left.commandBindings[index].command == right.commandBindings[index].command
			} && left.loadoutBindings.size == right.loadoutBindings.size && left.loadoutBindings.indices.all { index ->
				left.loadoutBindings[index].loadoutSlot == right.loadoutBindings[index].loadoutSlot && left.loadoutBindings[index].key == right.loadoutBindings[index].key
			}

	private fun currentScrollOffset(): Int = if (tab == Tab.COMMANDS) commandScrollOffset else loadoutScrollOffset

	private fun trimToWidth(value: String, maximumWidth: Int): String {
		if (font.width(value) <= maximumWidth) return value
		return font.plainSubstrByWidth(value, (maximumWidth - font.width("...")).coerceAtLeast(1)) + "..."
	}

	private fun button(label: String, action: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { action() }.bounds(0, 0, 90, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val layout = layout()
		val contentWidth = (layout.right - layout.left - 24).coerceAtLeast(1)
		val tabWidth = ((contentWidth - 6) / 2).coerceAtLeast(1).coerceAtMost(160)
		commandsTabButton.setRectangle(tabWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 12, layout.top + 28)
		loadoutsTabButton.setRectangle(tabWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 18 + tabWidth, layout.top + 28)
		val keyWidth = (contentWidth - 100).coerceAtLeast(1).coerceAtMost(130)
		keyButton.setRectangle(keyWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 48, layout.editorTop)
		clearKeyButton.setRectangle(58, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 54 + keyWidth, layout.editorTop)
		val applyWidth = (contentWidth / 3).coerceAtLeast(1).coerceAtMost(104)
		val commandWidth = (contentWidth - applyWidth - 6).coerceAtLeast(1)
		commandField.setRectangle(commandWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 12, layout.editorTop + 27)
		applyCommandButton.setRectangle(applyWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 18 + commandWidth, layout.editorTop + 27)
		val secondaryWidth = ((contentWidth - 6) / 2).coerceAtLeast(1).coerceAtMost(96)
		newCommandButton.setRectangle(secondaryWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 12, layout.editorTop + 54)
		removeCommandButton.setRectangle(secondaryWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 18 + secondaryWidth, layout.editorTop + 54)
		val footerWidth = ((contentWidth - 6) / 2).coerceAtLeast(1).coerceAtMost(82)
		saveButton.setRectangle(footerWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.right - 18 - footerWidth * 2, layout.bottom - 28)
		cancelButton.setRectangle(footerWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.right - 12 - footerWidth, layout.bottom - 28)
		updateWidgets()
	}

	private fun updateWidgets() {
		commandsTabButton.active = tab != Tab.COMMANDS
		loadoutsTabButton.active = tab != Tab.LOADOUTS
		keyButton.message = Component.literal(if (capturingKey) "Press a key..." else capturedKey.takeIf(String::isNotBlank)?.let(ProfilesFeature::keyDisplayName) ?: "Unbound")
		val commandsVisible = tab == Tab.COMMANDS
		commandField.visible = commandsVisible
		commandField.active = commandsVisible
		applyCommandButton.visible = commandsVisible
		newCommandButton.visible = commandsVisible
		removeCommandButton.visible = commandsVisible
		removeCommandButton.active = selectedCommandIndex in working.commandBindings.indices
	}

	private fun layout(): Layout {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(640)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(400)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		return Layout(left, top, left + panelWidth, top + panelHeight, top + 57, top + panelHeight - 144, top + panelHeight - 136)
	}

	private data class Layout(
		val left: Int,
		val top: Int,
		val right: Int,
		val bottom: Int,
		val listTop: Int,
		val listBottom: Int,
		val editorTop: Int,
	)

	private enum class Tab { COMMANDS, LOADOUTS }

	private companion object {
		const val ROW_HEIGHT = 25
	}
}
