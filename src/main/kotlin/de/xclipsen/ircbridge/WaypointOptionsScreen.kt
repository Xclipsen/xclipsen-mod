package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW

class WaypointOptionsScreen(
	private val parent: WaypointScreen,
	config: BridgeConfig,
	private val onSave: () -> Unit,
) : Screen(Component.literal("Waypoint Options")) {
	private var defaultType = XclipsenWaypointType.from(config.waypointDefaultType)
	private var renderLine = config.waypointRenderLine
	private var allowSkipping = config.waypointAllowSkipping
	private var allowGoingBackwards = config.waypointAllowGoingBackwards
	private var chatWaypoints = config.waypointChatEnabled
	private var status = ""
	private var scrollOffset = 0
	private val colorPicker = XclipsenColorPickerPopup("LINE COLOR", { lineColorField.value }, { lineColorField.value = it })

	private lateinit var defaultTypeButton: Button
	private lateinit var renderLineButton: Button
	private lateinit var lineColorField: EditBox
	private lateinit var colorButton: Button
	private lateinit var lineOpacityField: EditBox
	private lateinit var lineWidthField: EditBox
	private lateinit var allowSkippingButton: Button
	private lateinit var allowBackwardsButton: Button
	private lateinit var activationRadiusField: EditBox
	private lateinit var chatWaypointsButton: Button
	private lateinit var doneButton: Button
	private lateinit var cancelButton: Button
	private val optionWidgets = ArrayList<AbstractWidget>()

	private val targetConfig = config

	override fun init() {
		super.init()
		optionWidgets.clear()
		defaultTypeButton = button("") { defaultType = defaultType.next(); updateButtons() }
		renderLineButton = button("") { renderLine = !renderLine; updateButtons() }
		lineColorField = field(targetConfig.waypointLineColorHex, 7)
		colorButton = button("Picker", colorPicker::toggle)
		lineOpacityField = field(formatFloat(targetConfig.waypointLineAlpha), 5)
		lineWidthField = field(formatFloat(targetConfig.waypointLineWidth), 5)
		allowSkippingButton = button("") { allowSkipping = !allowSkipping; updateButtons() }
		allowBackwardsButton = button("") { allowGoingBackwards = !allowGoingBackwards; updateButtons() }
		activationRadiusField = field(formatFloat(targetConfig.waypointActivationRadius), 5)
		chatWaypointsButton = button("") { chatWaypoints = !chatWaypoints; updateButtons() }
		doneButton = button("Done") { save() }
		cancelButton = button("Cancel") { onClose() }
		optionWidgets += listOf(
			defaultTypeButton,
			renderLineButton,
			lineColorField,
			lineOpacityField,
			lineWidthField,
			allowSkippingButton,
			allowBackwardsButton,
			activationRadiusField,
			chatWaypointsButton,
		)
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	// Resizing or returning from a child screen only re-lays out the existing widgets so typed values survive.
	override fun repositionElements() {
		scrollOffset = scrollOffset.coerceIn(0, maxScroll(bounds()))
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
		context.text(font, "WAYPOINT OPTIONS", bounds.left + 10, bounds.top + 10, XclipsenUiTokens.TEXT_WHITE, true)
		context.enableScissor(bounds.left, bounds.contentTop, bounds.right, bounds.contentBottom)
		for ((index, label) in LABELS.withIndex()) {
			val y = bounds.contentTop + index * ROW_GAP - scrollOffset
			if (y + XclipsenUiTokens.CONTROL_HEIGHT >= bounds.contentTop && y < bounds.contentBottom) {
				context.text(font, label, bounds.left + 14, y + 6, XclipsenUiTokens.TEXT_MUTED, false)
			}
		}
		context.disableScissor()
		if (status.isNotBlank()) context.text(font, status, bounds.left + 14, bounds.bottom - 52, XclipsenUiTokens.TEXT_ERROR, false)
		super.extractRenderState(context, mouseX, mouseY, delta)
		colorPicker.draw(context, font, colorPopupBounds())
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (colorPicker.mouseClicked(click.x().toInt(), click.y().toInt(), colorPopupBounds())) return true
		return super.mouseClicked(click, doubled)
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (colorPicker.mouseDragged(click.button(), click.x().toInt(), click.y().toInt(), colorPopupBounds())) return true
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		colorPicker.mouseReleased()
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (colorPicker.isOpen) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		val bounds = bounds()
		if (mouseX.toInt() in bounds.left until bounds.right && mouseY.toInt() in bounds.contentTop until bounds.contentBottom) {
			scrollOffset = (scrollOffset - verticalAmount.toInt() * ROW_GAP).coerceIn(0, maxScroll(bounds))
			layoutWidgets()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (input.key() == GLFW.GLFW_KEY_ESCAPE && colorPicker.close()) return true
		return super.keyPressed(input)
	}

	private fun save() {
		val color = ClientColor.parseRgb(lineColorField.value)
		if (color == null) {
			status = "Line color must use #RRGGBB."
			return
		}
		val opacity = lineOpacityField.value.toFloatOrNull()
		if (opacity == null || opacity !in 0f..1f) {
			status = "Line opacity must be between 0 and 1."
			return
		}
		val width = lineWidthField.value.toFloatOrNull()
		if (width == null || width !in 1f..15f) {
			status = "Line width must be between 1 and 15."
			return
		}
		val radius = activationRadiusField.value.toFloatOrNull()
		if (radius == null || radius !in 1f..10f) {
			status = "Activation radius must be between 1 and 10."
			return
		}
		targetConfig.waypointDefaultType = defaultType.serializedName
		targetConfig.waypointRenderLine = renderLine
		targetConfig.waypointLineColorHex = ClientColor.formatRgb(color)
		targetConfig.waypointLineAlpha = opacity
		targetConfig.waypointLineWidth = width
		targetConfig.waypointAllowSkipping = allowSkipping
		targetConfig.waypointAllowGoingBackwards = allowGoingBackwards
		targetConfig.waypointActivationRadius = radius
		targetConfig.waypointChatEnabled = chatWaypoints
		onSave()
		minecraft.setScreen(parent)
	}

	private fun field(value: String, maxLength: Int): EditBox = addRenderableWidget(
		EditBox(font, 0, 0, 160, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty()).also {
			it.setMaxLength(maxLength)
			it.value = value
			it.setBordered(true)
		},
	)

	private fun button(label: String, press: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { press() }.bounds(0, 0, 120, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val bounds = bounds()
		val inputX = bounds.left + 132
		val inputWidth = (bounds.right - inputX - 14).coerceAtLeast(1)
		for ((index, widget) in optionWidgets.withIndex()) {
			val y = bounds.contentTop + index * ROW_GAP - scrollOffset
			val widgetWidth = if (widget == lineColorField) (inputWidth - 86).coerceAtLeast(1) else inputWidth
			widget.setRectangle(widgetWidth, XclipsenUiTokens.CONTROL_HEIGHT, inputX, y)
			widget.visible = y >= bounds.contentTop && y + XclipsenUiTokens.CONTROL_HEIGHT <= bounds.contentBottom
		}
		colorButton.setRectangle(80, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 94, lineColorField.y)
		colorButton.visible = lineColorField.visible
		doneButton.setRectangle(82, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 178, bounds.bottom - 28)
		cancelButton.setRectangle(82, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 90, bounds.bottom - 28)
		updateButtons()
	}

	private fun updateButtons() {
		defaultTypeButton.message = Component.literal(defaultType.displayName)
		renderLineButton.message = Component.literal(if (renderLine) "On" else "Off")
		allowSkippingButton.message = Component.literal(if (allowSkipping) "On" else "Off")
		allowBackwardsButton.message = Component.literal(if (allowGoingBackwards) "On" else "Off")
		chatWaypointsButton.message = Component.literal(if (chatWaypoints) "On" else "Off")
	}

	private fun colorPopupBounds(): XclipsenPickerBounds {
		val bounds = bounds()
		val popupWidth = (bounds.right - bounds.left - 16).coerceAtLeast(1).coerceAtMost(250)
		val popupHeight = (bounds.bottom - bounds.top - 16).coerceAtLeast(1).coerceAtMost(190)
		return XclipsenPickerBounds(bounds.right - popupWidth - 8, bounds.top + 8, bounds.right - 8, bounds.top + 8 + popupHeight)
	}

	private fun maxScroll(bounds: Layout): Int = (LABELS.size * ROW_GAP - (bounds.contentBottom - bounds.contentTop)).coerceAtLeast(0)

	private fun bounds(): Layout {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(480)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(360)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		return Layout(left, top, left + panelWidth, top + panelHeight, top + 36, top + panelHeight - 58)
	}

	private fun formatFloat(value: Float): String = if (value % 1f == 0f) value.toInt().toString() else value.toString().trimEnd('0').trimEnd('.')

	private data class Layout(val left: Int, val top: Int, val right: Int, val bottom: Int, val contentTop: Int, val contentBottom: Int)

	private companion object {
		const val ROW_GAP = 29
		val LABELS = listOf(
			"Default type",
			"Route line",
			"Line color",
			"Line opacity",
			"Line width",
			"Allow skipping",
			"Allow backwards",
			"Activation radius",
			"Chat waypoints",
		)
	}
}
