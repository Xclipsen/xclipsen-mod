package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.io.IOException

class ProfilesScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Profiles")) {
	private var selectedId: String? = mod.config().activeActivityProfileId.takeIf(String::isNotBlank)
	private var scrollOffset = 0
	private var status = ""

	private lateinit var activateButton: Button
	private lateinit var editButton: Button
	private lateinit var newButton: Button
	private lateinit var manageButton: Button
	private lateinit var closeButton: Button

	override fun init() {
		super.init()
		activateButton = button("Activate", ::activateSelected)
		editButton = button("Edit Profile", ::editSelected)
		newButton = button("New Profile", ::createProfile)
		manageButton = button("Manage Profiles") { minecraft.setScreen(ProfilesManageScreen(this, mod)) }
		closeButton = button("Close", ::onClose)
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		(parent as? XclipsenConfigScreen)?.refreshAfterExternalConfigChange()
		minecraft.setScreen(parent)
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		val layout = layout()
		context.fill(layout.left, layout.top, layout.right, layout.bottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(layout.left, layout.top, layout.right, layout.top + 2, XclipsenUiTokens.ACCENT)
		context.text(font, "PROFILES", layout.left + 12, layout.top + 11, XclipsenUiTokens.TEXT_WHITE, true)
		val config = mod.config()
		val active = ProfilesFeature.activeProfile(config)?.name ?: "None"
		val moduleState = if (config.profilesModuleEnabled) "Enabled" else "Disabled"
		context.text(font, "Module: $moduleState", layout.left + 12, layout.top + 30, if (config.profilesModuleEnabled) XclipsenUiTokens.TEXT_SUCCESS else XclipsenUiTokens.TEXT_DISABLED, false)
		context.text(font, "Active: $active", layout.left + 132, layout.top + 30, XclipsenUiTokens.TEXT_MUTED, false)

		context.enableScissor(layout.left + 8, layout.listTop, layout.right - 8, layout.listBottom)
		val rows = rows()
		for ((index, row) in rows.withIndex()) {
			val y = layout.listTop + index * ROW_HEIGHT - scrollOffset
			if (y + ROW_HEIGHT <= layout.listTop || y >= layout.listBottom) continue
			val hovered = mouseX in layout.left + 10 until layout.right - 10 && mouseY in y until y + ROW_HEIGHT
			val selected = selectedId == row.id
			if (selected) context.fill(layout.left + 10, y, layout.right - 10, y + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_SELECTED)
			else if (hovered) context.fill(layout.left + 10, y, layout.right - 10, y + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_HOVER)
			if (selected) context.fill(layout.left + 10, y, layout.left + 12, y + ROW_HEIGHT - 2, XclipsenUiTokens.ACCENT)
			val isActive = row.id.orEmpty() == config.activeActivityProfileId
			context.text(font, row.label, layout.left + 18, y + 7, if (row.id == null) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_PRIMARY, false)
			if (isActive) {
				val marker = "ACTIVE"
				context.text(font, marker, layout.right - 18 - font.width(marker), y + 7, XclipsenUiTokens.ACCENT, false)
			}
		}
		context.disableScissor()

		if (status.isNotBlank()) {
			context.text(font, status, layout.left + 12, layout.bottom - 54, if (status.startsWith("Failed") || status.startsWith("Select")) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED, false)
		}
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (click.button() == 0) {
			val layout = layout()
			if (click.x().toInt() in layout.left + 10 until layout.right - 10 && click.y().toInt() in layout.listTop until layout.listBottom) {
				val index = (click.y().toInt() - layout.listTop + scrollOffset) / ROW_HEIGHT
				rows().getOrNull(index)?.let {
					selectedId = it.id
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
			val maximum = (rows().size * ROW_HEIGHT - (layout.listBottom - layout.listTop)).coerceAtLeast(0)
			scrollOffset = (scrollOffset - verticalAmount.toInt() * ROW_HEIGHT).coerceIn(0, maximum)
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	private fun activateSelected() {
		val config = mod.config().copy()
		val selected = selectedId
		if (selected != null && config.activityProfiles.none { it.id == selected }) {
			status = "Select a saved profile first."
			return
		}
		config.activeActivityProfileId = selected.orEmpty()
		try {
			mod.saveAndApplyConfig(config)
			status = if (selected == null) "No active profile." else "Profile activated."
			updateButtons()
		} catch (_: IOException) {
			status = "Failed to save the active profile."
		}
	}

	private fun editSelected() {
		val profile = mod.config().activityProfiles.firstOrNull { it.id == selectedId } ?: run {
			status = "Select a saved profile first."
			return
		}
		minecraft.setScreen(ProfileEditScreen(this, mod, profile.copy(), creating = false))
	}

	private fun createProfile() {
		if (mod.config().activityProfiles.size >= ProfilesFeature.MAX_PROFILES) {
			status = "The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached."
			return
		}
		minecraft.setScreen(ProfileNameScreen(this, mod))
	}

	private fun rows(): List<Row> = buildList {
		add(Row(null, "No active profile"))
		mod.config().activityProfiles.forEach { add(Row(it.id, it.name)) }
	}

	private fun button(label: String, action: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { action() }.bounds(0, 0, 90, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val layout = layout()
		val gap = 6
		val top = layout.bottom - 28
		val available = layout.right - layout.left - 24
		val width = ((available - gap * 4) / 5).coerceAtLeast(54)
		listOf(activateButton, editButton, newButton, manageButton, closeButton).forEachIndexed { index, button ->
			button.setRectangle(width, XclipsenUiTokens.CONTROL_HEIGHT, layout.left + 12 + index * (width + gap), top)
		}
		updateButtons()
	}

	private fun updateButtons() {
		editButton.active = selectedId != null && mod.config().activityProfiles.any { it.id == selectedId }
		newButton.active = mod.config().activityProfiles.size < ProfilesFeature.MAX_PROFILES
	}

	private fun layout(): Layout {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(560)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(340)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		return Layout(left, top, left + panelWidth, top + panelHeight, top + 49, top + panelHeight - 62)
	}

	private data class Row(val id: String?, val label: String)
	private data class Layout(val left: Int, val top: Int, val right: Int, val bottom: Int, val listTop: Int, val listBottom: Int)

	private companion object {
		const val ROW_HEIGHT = 25
	}
}
