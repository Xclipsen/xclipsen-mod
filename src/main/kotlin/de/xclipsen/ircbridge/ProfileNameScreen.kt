package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.util.Locale
import java.util.UUID

class ProfileNameScreen(
	private val parent: Screen,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("New Profile")) {
	private var status = ""
	private lateinit var nameField: EditBox
	private lateinit var continueButton: Button
	private lateinit var cancelButton: Button

	override fun init() {
		super.init()
		nameField = addRenderableWidget(EditBox(font, 0, 0, 240, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Profile name"))).also {
			it.setMaxLength(ProfilesFeature.MAX_PROFILE_NAME_LENGTH * 2)
			it.setHint(Component.literal("Profile name"))
		}
		continueButton = addRenderableWidget(Button.builder(Component.literal("Continue")) { continueToEditor() }.bounds(0, 0, 90, XclipsenUiTokens.CONTROL_HEIGHT).build())
		cancelButton = addRenderableWidget(Button.builder(Component.literal("Cancel")) { onClose() }.bounds(0, 0, 90, XclipsenUiTokens.CONTROL_HEIGHT).build())
		layoutWidgets()
		setInitialFocus(nameField)
	}

	override fun isPauseScreen(): Boolean = false

	// Resizing or returning from a child screen only re-lays out the existing widgets so typed values survive.
	override fun repositionElements() {
		layoutWidgets()
	}

	override fun onClose() {
		minecraft.setScreen(parent)
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(360)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(150)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		context.fill(left, top, left + panelWidth, top + panelHeight, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(left, top, left + panelWidth, top + 2, XclipsenUiTokens.ACCENT)
		context.text(font, "NEW PROFILE", left + 12, top + 12, XclipsenUiTokens.TEXT_WHITE, true)
		context.text(font, "Choose a unique name. You can change it later.", left + 12, top + 34, XclipsenUiTokens.TEXT_MUTED, false)
		if (status.isNotBlank()) context.text(font, status, left + 12, top + 88, XclipsenUiTokens.TEXT_ERROR, false)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	private fun continueToEditor() {
		if (mod.config().activityProfiles.size >= ProfilesFeature.MAX_PROFILES) {
			status = "The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached."
			return
		}
		val name = ProfilesFeature.normalizeProfileName(nameField.value)
		if (name.isBlank()) {
			status = "Enter a profile name."
			return
		}
		if (mod.config().activityProfiles.any { it.name.lowercase(Locale.ROOT) == name.lowercase(Locale.ROOT) }) {
			status = "A profile with this name already exists."
			return
		}
		val profile = ActivityProfile().also {
			it.id = UUID.randomUUID().toString()
			it.name = name
		}
		minecraft.setScreen(ProfileEditScreen(parent, mod, profile, creating = true))
	}

	private fun layoutWidgets() {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(360)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(150)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		nameField.setRectangle(panelWidth - 24, XclipsenUiTokens.CONTROL_HEIGHT, left + 12, top + 55)
		val buttonWidth = ((panelWidth - 30) / 2).coerceAtLeast(1).coerceAtMost(90)
		continueButton.setRectangle(buttonWidth, XclipsenUiTokens.CONTROL_HEIGHT, left + panelWidth - 18 - buttonWidth * 2, top + panelHeight - 34)
		cancelButton.setRectangle(buttonWidth, XclipsenUiTokens.CONTROL_HEIGHT, left + panelWidth - 12 - buttonWidth, top + panelHeight - 34)
	}
}
