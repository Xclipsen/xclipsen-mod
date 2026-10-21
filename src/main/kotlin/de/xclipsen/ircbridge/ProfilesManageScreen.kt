package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import java.io.IOException
import java.util.Locale
import java.util.UUID

class ProfilesManageScreen(
	private val parent: Screen,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Manage Profiles")) {
	private val profileId = Minecraft.getInstance().user.profileId
	private val initial = mod.config().activityProfiles.map(ActivityProfile::copy)
	private val working = initial.map(ActivityProfile::copy).toMutableList()
	private var selectedId: String? = working.firstOrNull()?.id
	private var scrollOffset = 0
	private var status = ""

	private lateinit var nameField: EditBox
	private lateinit var renameButton: Button
	private lateinit var duplicateButton: Button
	private lateinit var deleteButton: Button
	private lateinit var upButton: Button
	private lateinit var downButton: Button
	private lateinit var doneButton: Button
	private lateinit var cancelButton: Button

	override fun init() {
		super.init()
		nameField = addRenderableWidget(EditBox(font, 0, 0, 170, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Profile name"))).also {
			it.setMaxLength(ProfilesFeature.MAX_PROFILE_NAME_LENGTH * 2)
			it.value = selectedProfile()?.name.orEmpty()
		}
		renameButton = button("Rename", ::renameSelected)
		duplicateButton = button("Duplicate", ::duplicateSelected)
		deleteButton = button("Delete", ::confirmDelete)
		upButton = button("Move Up") { moveSelected(-1) }
		downButton = button("Move Down") { moveSelected(1) }
		doneButton = button("Done", ::saveAndClose)
		cancelButton = button("Cancel", ::requestClose)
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
		context.text(font, "MANAGE PROFILES", layout.left + 12, layout.top + 11, XclipsenUiTokens.TEXT_WHITE, true)
		context.text(font, "Profiles are stored only for this Minecraft account.", layout.left + 12, layout.top + 30, XclipsenUiTokens.TEXT_MUTED, false)

		context.enableScissor(layout.left + 8, layout.listTop, layout.right - 8, layout.listBottom)
		for ((index, profile) in working.withIndex()) {
			val y = layout.listTop + index * ROW_HEIGHT - scrollOffset
			if (y + ROW_HEIGHT <= layout.listTop || y >= layout.listBottom) continue
			val hovered = mouseX in layout.left + 10 until layout.right - 10 && mouseY in y until y + ROW_HEIGHT
			val selected = profile.id == selectedId
			if (selected) context.fill(layout.left + 10, y, layout.right - 10, y + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_SELECTED)
			else if (hovered) context.fill(layout.left + 10, y, layout.right - 10, y + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_HOVER)
			if (selected) context.fill(layout.left + 10, y, layout.left + 12, y + ROW_HEIGHT - 2, XclipsenUiTokens.ACCENT)
			context.text(font, profile.name, layout.left + 18, y + 7, XclipsenUiTokens.TEXT_PRIMARY, false)
			val summary = "${profile.commandBindings.size} commands  ${profile.loadoutBindings.size} loadouts"
			context.text(font, summary, layout.right - 18 - font.width(summary), y + 7, XclipsenUiTokens.TEXT_MUTED, false)
		}
		context.disableScissor()
		if (working.isEmpty()) context.text(font, "No profiles saved.", layout.left + 18, layout.listTop + 8, XclipsenUiTokens.TEXT_DISABLED, false)
		if (status.isNotBlank()) context.text(font, status, layout.left + 12, layout.bottom - 57, if (status.startsWith("Failed") || status.startsWith("Enter") || status.startsWith("A profile")) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED, false)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (click.button() == 0) {
			val layout = layout()
			if (click.x().toInt() in layout.left + 10 until layout.right - 10 && click.y().toInt() in layout.listTop until layout.listBottom) {
				val index = (click.y().toInt() - layout.listTop + scrollOffset) / ROW_HEIGHT
				working.getOrNull(index)?.let {
					selectedId = it.id
					nameField.value = it.name
					status = ""
					updateButtons()
					return true
				}
			}
		}
		return super.mouseClicked(click, doubled)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val layout = layout()
		if (mouseX.toInt() in layout.left until layout.right && mouseY.toInt() in layout.listTop until layout.listBottom) {
			val maximum = (working.size * ROW_HEIGHT - (layout.listBottom - layout.listTop)).coerceAtLeast(0)
			scrollOffset = (scrollOffset - verticalAmount.toInt() * ROW_HEIGHT).coerceIn(0, maximum)
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	private fun renameSelected() {
		val profile = selectedProfile() ?: return
		val name = ProfilesFeature.normalizeProfileName(nameField.value)
		if (name.isBlank()) {
			status = "Enter a profile name."
			return
		}
		if (working.any { it.id != profile.id && it.name.equals(name, ignoreCase = true) }) {
			status = "A profile with this name already exists."
			return
		}
		profile.name = name
		nameField.value = name
		status = "Profile renamed."
	}

	private fun duplicateSelected() {
		val source = selectedProfile() ?: return
		if (working.size >= ProfilesFeature.MAX_PROFILES) {
			status = "The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached."
			return
		}
		val duplicate = source.copy().also {
			it.id = UUID.randomUUID().toString()
			it.name = duplicateName(source.name)
		}
		val index = working.indexOf(source)
		working.add(index + 1, duplicate)
		selectedId = duplicate.id
		nameField.value = duplicate.name
		status = "Profile duplicated."
		updateButtons()
	}

	private fun confirmDelete() {
		val profile = selectedProfile() ?: return
		minecraft.setScreen(
			ConfirmScreen(
				{ confirmed ->
					if (confirmed) {
						val index = working.indexOfFirst { it.id == profile.id }
						if (index >= 0) working.removeAt(index)
						selectedId = working.getOrNull(index.coerceAtMost(working.lastIndex))?.id
						nameField.value = selectedProfile()?.name.orEmpty()
						status = "Profile deleted."
					}
					minecraft.setScreen(this)
				},
				Component.literal("Delete ${profile.name}?"),
				Component.literal("This removes all keybinds in this profile."),
				Component.literal("Delete"),
				CommonComponents.GUI_CANCEL,
			),
		)
	}

	private fun moveSelected(direction: Int) {
		val index = working.indexOfFirst { it.id == selectedId }
		if (index < 0) return
		val destination = (index + direction).coerceIn(0, working.lastIndex)
		if (destination == index) return
		val profile = working.removeAt(index)
		working.add(destination, profile)
		status = "Profile moved."
		updateButtons()
	}

	private fun saveAndClose() {
		if (hasPendingRename() && selectedProfile() != null) {
			renameSelected()
			if (status.startsWith("Enter") || status.startsWith("A profile")) return
		}
		if (Minecraft.getInstance().user.profileId != profileId) {
			status = "Failed: Minecraft profile changed; reopen Profiles."
			return
		}
		val config = mod.config().copy()
		config.activityProfiles = working.map(ActivityProfile::copy).toMutableList()
		if (config.activityProfiles.none { it.id == config.activeActivityProfileId }) config.activeActivityProfileId = ""
		ProfilesFeature.normalizeConfig(config)
		try {
			mod.saveAndApplyConfig(config)
			minecraft.setScreen(parent)
		} catch (_: IOException) {
			status = "Failed to save profile changes."
		}
	}

	private fun requestClose() {
		if (sameProfiles(initial, working) && !hasPendingRename()) {
			minecraft.setScreen(parent)
			return
		}
		minecraft.setScreen(
			ConfirmScreen(
				{ discard -> minecraft.setScreen(if (discard) parent else this) },
				Component.literal("Discard profile changes?"),
				Component.literal("Unsaved profile management changes will be lost."),
				Component.literal("Discard"),
				CommonComponents.GUI_CANCEL,
			),
		)
	}

	private fun duplicateName(source: String): String {
		var number = 1
		while (true) {
			val suffix = if (number == 1) " Copy" else " Copy $number"
			val maximumBaseLength = ProfilesFeature.MAX_PROFILE_NAME_LENGTH - suffix.length
			val base = source.take(maximumBaseLength.coerceAtLeast(0)).trimEnd()
			val candidate = "$base$suffix"
			if (working.none { it.name.lowercase(Locale.ROOT) == candidate.lowercase(Locale.ROOT) }) return candidate
			number++
		}
	}

	private fun selectedProfile(): ActivityProfile? = working.firstOrNull { it.id == selectedId }

	private fun hasPendingRename(): Boolean = selectedProfile()?.let {
		ProfilesFeature.normalizeProfileName(nameField.value) != it.name
	} ?: false

	private fun sameProfiles(first: List<ActivityProfile>, second: List<ActivityProfile>): Boolean {
		if (first.size != second.size) return false
		return first.indices.all { index ->
			val left = first[index]
			val right = second[index]
			left.id == right.id && left.name == right.name &&
				left.commandBindings.size == right.commandBindings.size && left.commandBindings.indices.all { bindingIndex ->
					left.commandBindings[bindingIndex].key == right.commandBindings[bindingIndex].key &&
						left.commandBindings[bindingIndex].command == right.commandBindings[bindingIndex].command
				} && left.loadoutBindings.size == right.loadoutBindings.size && left.loadoutBindings.indices.all { bindingIndex ->
					left.loadoutBindings[bindingIndex].loadoutSlot == right.loadoutBindings[bindingIndex].loadoutSlot &&
						left.loadoutBindings[bindingIndex].key == right.loadoutBindings[bindingIndex].key
				}
		}
	}

	private fun button(label: String, action: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { action() }.bounds(0, 0, 80, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val layout = layout()
		val contentWidth = (layout.right - layout.left - 24).coerceAtLeast(1)
		nameField.setRectangle(contentWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 12, layout.bottom - 110)
		val actionGap = 4
		val actionWidth = ((contentWidth - actionGap * 4) / 5).coerceAtLeast(1)
		listOf(renameButton, duplicateButton, deleteButton, upButton, downButton).forEachIndexed { index, button ->
			button.setRectangle(actionWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 12 + index * (actionWidth + actionGap), layout.bottom - 82)
		}
		val footerWidth = ((contentWidth - 6) / 2).coerceAtLeast(1).coerceAtMost(100)
		doneButton.setRectangle(footerWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.right - 18 - footerWidth * 2, layout.bottom - 28)
		cancelButton.setRectangle(footerWidth, XclipsenUiTokens.CONTROL_HEIGHT, layout.right - 12 - footerWidth, layout.bottom - 28)
		updateButtons()
	}

	private fun updateButtons() {
		val index = working.indexOfFirst { it.id == selectedId }
		val selected = index >= 0
		nameField.visible = selected
		nameField.active = selected
		renameButton.active = selected
		duplicateButton.active = selected && working.size < ProfilesFeature.MAX_PROFILES
		deleteButton.active = selected
		upButton.active = selected && index > 0
		downButton.active = selected && index >= 0 && index < working.lastIndex
	}

	private fun layout(): Layout {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(520)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(360)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		return Layout(left, top, left + panelWidth, top + panelHeight, top + 49, top + panelHeight - 120)
	}

	private data class Layout(val left: Int, val top: Int, val right: Int, val bottom: Int, val listTop: Int, val listBottom: Int)

	private companion object {
		const val ROW_HEIGHT = 25
	}
}
