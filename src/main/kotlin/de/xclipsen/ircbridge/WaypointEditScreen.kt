package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW

class WaypointEditScreen(
	private val parent: WaypointScreen,
	initial: XclipsenWaypoint,
	private val creating: Boolean,
	private val onSave: (XclipsenWaypoint) -> Unit,
) : Screen(Component.literal(if (creating) "New Waypoint" else "Edit Waypoint")) {
	private val working = initial.copy()
	private var status = ""
	private var scrollOffset = 0
	private val colorPicker = XclipsenColorPickerPopup("COLOR", { colorField.value }, { colorField.value = it })

	private lateinit var nameField: EditBox
	private lateinit var xField: EditBox
	private lateinit var yField: EditBox
	private lateinit var zField: EditBox
	private lateinit var colorField: EditBox
	private lateinit var alphaField: EditBox
	private lateinit var enabledButton: Button
	private lateinit var colorButton: Button
	private lateinit var saveButton: Button
	private lateinit var cancelButton: Button

	override fun init() {
		super.init()
		nameField = field(working.name, WaypointFeature.MAX_WAYPOINT_NAME_LENGTH)
		xField = field(working.x.toString(), 10)
		yField = field(working.y.toString(), 6)
		zField = field(working.z.toString(), 10)
		colorField = field(working.colorHex, 7)
		alphaField = field(formatFloat(working.alpha), 5)
		enabledButton = button("") { working.enabled = !working.enabled; updateButtons() }
		colorButton = button("Picker", colorPicker::toggle)
		saveButton = button(if (creating) "Create" else "Apply") { save() }
		cancelButton = button("Cancel") { onClose() }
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
		context.text(font, if (creating) "NEW WAYPOINT" else "EDIT WAYPOINT", bounds.left + 10, bounds.top + 10, XclipsenUiTokens.TEXT_WHITE, true)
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

	private fun field(value: String, maxLength: Int): EditBox = addRenderableWidget(
		EditBox(font, 0, 0, 180, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty()).also {
			it.setMaxLength(maxLength)
			it.value = value
			it.setBordered(true)
		},
	)

	private fun button(label: String, press: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { press() }.bounds(0, 0, 80, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val bounds = bounds()
		val inputX = bounds.left + 92
		val inputWidth = (bounds.right - inputX - 14).coerceAtLeast(1)
		val widgets = listOf(nameField, xField, yField, zField, colorField, alphaField, enabledButton)
		for ((index, widget) in widgets.withIndex()) {
			val y = bounds.contentTop + index * ROW_GAP - scrollOffset
			val width = if (widget == colorField) (inputWidth - 86).coerceAtLeast(1) else inputWidth
			widget.setRectangle(width, XclipsenUiTokens.CONTROL_HEIGHT, inputX, y)
			widget.visible = y >= bounds.contentTop && y + XclipsenUiTokens.CONTROL_HEIGHT <= bounds.contentBottom
		}
		colorButton.setRectangle(80, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 94, colorField.y)
		colorButton.visible = colorField.visible
		saveButton.setRectangle(82, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 178, bounds.bottom - 28)
		cancelButton.setRectangle(82, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 90, bounds.bottom - 28)
		updateButtons()
	}

	private fun updateButtons() {
		enabledButton.message = Component.literal(if (working.enabled) "On" else "Off")
	}

	private fun save() {
		val name = nameField.value.filterNot(Char::isISOControl).replace(Regex("\\s+"), " ").trim().take(WaypointFeature.MAX_WAYPOINT_NAME_LENGTH)
		val x = xField.value.toIntOrNull()
		val y = yField.value.toIntOrNull()
		val z = zField.value.toIntOrNull()
		if (x == null || y == null || z == null || x !in WaypointFeature.MIN_COORDINATE..WaypointFeature.MAX_COORDINATE || y !in WaypointFeature.MIN_Y..WaypointFeature.MAX_Y || z !in WaypointFeature.MIN_COORDINATE..WaypointFeature.MAX_COORDINATE) {
			status = "Coordinates are invalid or outside world bounds."
			return
		}
		val rgb = ClientColor.parseRgb(colorField.value)
		if (rgb == null) {
			status = "Color must use #RRGGBB."
			return
		}
		val alpha = alphaField.value.toFloatOrNull()
		if (alpha == null || alpha !in 0f..1f) {
			status = "Opacity must be between 0 and 1."
			return
		}
		working.name = name
		working.x = x
		working.y = y
		working.z = z
		working.colorHex = ClientColor.formatRgb(rgb)
		working.alpha = alpha
		onSave(working.copy())
		minecraft.setScreen(parent)
	}

	private fun colorPopupBounds(): XclipsenPickerBounds {
		val bounds = bounds()
		val popupWidth = (bounds.right - bounds.left - 16).coerceAtLeast(1).coerceAtMost(250)
		val popupHeight = (bounds.bottom - bounds.top - 16).coerceAtLeast(1).coerceAtMost(190)
		return XclipsenPickerBounds(bounds.right - popupWidth - 8, bounds.top + 8, bounds.right - 8, bounds.top + 8 + popupHeight)
	}

	private fun maxScroll(bounds: Layout): Int = (LABELS.size * ROW_GAP - (bounds.contentBottom - bounds.contentTop)).coerceAtLeast(0)

	private fun bounds(): Layout {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(440)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(310)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		return Layout(left, top, left + panelWidth, top + panelHeight, top + 36, top + panelHeight - 58)
	}

	private fun formatFloat(value: Float): String = if (value % 1f == 0f) value.toInt().toString() else value.toString().trimEnd('0').trimEnd('.')

	private data class Layout(val left: Int, val top: Int, val right: Int, val bottom: Int, val contentTop: Int, val contentBottom: Int)

	private companion object {
		const val ROW_GAP = 29
		val LABELS = listOf("Name", "X", "Y", "Z", "Color", "Opacity", "Enabled")
	}
}
