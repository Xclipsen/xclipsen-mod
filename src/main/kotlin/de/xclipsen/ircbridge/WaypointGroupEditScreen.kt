package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

class WaypointGroupEditScreen(
	private val parent: WaypointScreen,
	initial: XclipsenWaypointGroup,
	private val onSave: (XclipsenWaypointGroup) -> Unit,
) : Screen(Component.literal("Waypoint Group Settings")) {
	private val working = initial.copy()
	private var status = ""

	private lateinit var nameField: EditBox
	private lateinit var orderedButton: Button
	private lateinit var wallsButton: Button
	private lateinit var typeButton: Button
	private lateinit var applyButton: Button
	private lateinit var cancelButton: Button

	override fun init() {
		super.init()
		nameField = addRenderableWidget(
			EditBox(font, 0, 0, 200, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Group name")).also {
				it.setMaxLength(WaypointFeature.MAX_GROUP_NAME_LENGTH)
				it.value = working.name
				it.setBordered(true)
			},
		)
		orderedButton = button("") { working.ordered = !working.ordered; updateButtons() }
		wallsButton = button("") { working.renderThroughWalls = !working.renderThroughWalls; updateButtons() }
		typeButton = button("") {
			working.waypointType = XclipsenWaypointType.from(working.waypointType).next().serializedName
			updateButtons()
		}
		applyButton = button("Apply") { save() }
		cancelButton = button("Cancel") { onClose() }
		layoutWidgets()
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
		val bounds = bounds()
		context.fill(bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(bounds.left, bounds.top, bounds.right, bounds.top + 2, XclipsenUiTokens.ACCENT)
		context.text(font, "GROUP SETTINGS", bounds.left + 10, bounds.top + 10, XclipsenUiTokens.TEXT_WHITE, true)
		for ((index, label) in LABELS.withIndex()) {
			context.text(font, label, bounds.left + 14, bounds.top + 42 + index * ROW_GAP, XclipsenUiTokens.TEXT_MUTED, false)
		}
		if (status.isNotBlank()) context.text(font, status, bounds.left + 14, bounds.bottom - 52, XclipsenUiTokens.TEXT_ERROR, false)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	private fun button(label: String, press: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { press() }.bounds(0, 0, 100, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val bounds = bounds()
		val inputX = bounds.left + 112
		val inputWidth = (bounds.right - inputX - 14).coerceAtLeast(1)
		val widgets: List<AbstractWidget> = listOf(nameField, orderedButton, wallsButton, typeButton)
		for ((index, widget) in widgets.withIndex()) {
			widget.setRectangle(inputWidth, XclipsenUiTokens.CONTROL_HEIGHT, inputX, bounds.top + 36 + index * ROW_GAP)
		}
		applyButton.setRectangle(82, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 178, bounds.bottom - 28)
		cancelButton.setRectangle(82, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 90, bounds.bottom - 28)
		updateButtons()
	}

	private fun updateButtons() {
		orderedButton.message = Component.literal(if (working.ordered) "Ordered" else "Normal")
		wallsButton.message = Component.literal(if (working.renderThroughWalls) "On" else "Off")
		typeButton.message = Component.literal(XclipsenWaypointType.from(working.waypointType).displayName)
	}

	private fun save() {
		val name = nameField.value.filterNot(Char::isISOControl).replace(Regex("\\s+"), " ").trim()
		if (name.isBlank()) {
			status = "Group name cannot be empty."
			return
		}
		working.name = name.take(WaypointFeature.MAX_GROUP_NAME_LENGTH)
		working.waypointType = XclipsenWaypointType.from(working.waypointType).serializedName
		onSave(working.copy())
		minecraft.setScreen(parent)
	}

	private fun bounds(): Rect {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(470)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(230)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		return Rect(left, top, left + panelWidth, top + panelHeight)
	}

	private data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int)

	private companion object {
		const val ROW_GAP = 30
		val LABELS = listOf("Group name", "Group type", "Through walls", "Waypoint type")
	}
}
