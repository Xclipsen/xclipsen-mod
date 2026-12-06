package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import com.mojang.blaze3d.platform.InputConstants

class WaypointEditScreen(
	private val parent: WaypointScreen,
	initial: XclipsenWaypoint,
	private val creating: Boolean,
	private val onSave: (XclipsenWaypoint) -> Unit,
) : Screen(Component.literal(if (creating) "New Waypoint" else "Edit Waypoint")) {
	private val working = initial.copy()
	private val subtitle = if (creating) null else initial.name.ifEmpty { null }
	private var status = ""
	private val form = WaypointForm(LABELS, MAX_PANEL_WIDTH, MAX_PANEL_HEIGHT)
	private val colorPicker = XclipsenColorPickerPopup("COLOR", { colorField.value }, { colorField.value = it })

	private lateinit var nameField: EditBox
	private lateinit var xField: EditBox
	private lateinit var yField: EditBox
	private lateinit var zField: EditBox
	private lateinit var colorField: EditBox
	private lateinit var colorButton: XclipsenChipButton
	private lateinit var alphaField: EditBox
	private lateinit var enabledToggle: XclipsenToggleButton
	private lateinit var etherwarpButton: XclipsenChipButton
	private lateinit var cancelButton: XclipsenChipButton
	private lateinit var saveButton: XclipsenChipButton

	override fun init() {
		super.init()
		nameField = field(working.name, WaypointFeature.MAX_WAYPOINT_NAME_LENGTH, "Waypoint name")
		xField = field(working.x.toString(), 10, "X")
		yField = field(working.y.toString(), 6, "Y")
		zField = field(working.z.toString(), 10, "Z")
		colorField = field(working.colorHex, 7, "#RRGGBB")
		colorField.setResponder(::updateColorFieldColor)
		updateColorFieldColor(colorField.value)
		colorButton = addRenderableWidget(
			XclipsenChipButton(
				{ "Picker" },
				colorPicker::toggle,
				selected = { colorPicker.isOpen },
				swatch = { ClientColor.parseRgb(colorField.value) },
				tooltip = "Open the color picker.",
			),
		)
		alphaField = field(formatFloat(working.alpha), 5, "0 - 1")
		enabledToggle = addRenderableWidget(
			XclipsenToggleButton({ WaypointScreenUi.onOff(working.enabled) }, { working.enabled }, { working.enabled = it }),
		)
		etherwarpButton = addRenderableWidget(
			XclipsenChipButton(
				{ working.etherwarpKind.label },
				{ working.etherwarpKind = working.etherwarpKind.next() },
				tooltip = "Click to cycle. Etherwarp: in an ordered group the Etherwarp waypoint keybind looks at this block and " +
					"warps on top. Etherwarp chain: after warping here it warps straight on to the next waypoint when that is an " +
					"etherwarp waypoint too (press the key again to stop).",
			),
		)
		cancelButton = addRenderableWidget(XclipsenChipButton.text("Cancel") { onClose() })
		saveButton = addRenderableWidget(XclipsenChipButton.text(if (creating) "Create" else "Apply", XclipsenChipButton.Style.PRIMARY) { save() })
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	// Resizing or returning from a child screen only re-lays out the existing widgets so typed values survive.
	override fun repositionElements() {
		layoutWidgets()
	}

	override fun onClose() {
		minecraft.gui.setScreen(parent)
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val frame = form.frame(font, width, height)
		form.drawBehindWidgets(context, font, width, height, frame, title.string, subtitle, status, cancelButton.x)
		super.extractRenderState(context, mouseX, mouseY, delta)
		context.nextStratum()
		colorPicker.draw(context, font, colorPopupBounds(frame))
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
		if (form.mouseScrolled(form.frame(font, width, height), mouseX, mouseY, verticalAmount)) {
			layoutWidgets()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_ESCAPE && colorPicker.close()) return true
		return super.keyPressed(input)
	}

	private fun field(value: String, maxLength: Int, hint: String): EditBox = addRenderableWidget(
		EditBox(font, 0, 0, 180, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty()).also {
			it.setMaxLength(maxLength)
			it.value = value
			it.setHint(Component.literal(hint))
			it.setBordered(true)
		},
	)

	private fun updateColorFieldColor(value: String) {
		colorField.setTextColor(if (ClientColor.parseRgb(value) != null) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
	}

	private fun layoutWidgets() {
		val frame = form.frame(font, width, height)
		form.clampScroll(frame)
		val rows: List<AbstractWidget> = listOf(nameField, xField, yField, zField, colorField, alphaField, enabledToggle, etherwarpButton)
		for ((index, widget) in rows.withIndex()) {
			if (widget === colorField) form.placeWithSide(frame, index, colorField, colorButton) else form.place(frame, index, widget)
		}
		XclipsenScreenChrome.layoutFooter(frame.right, frame.bottom, cancelButton, saveButton)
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
		minecraft.gui.setScreen(parent)
	}

	private fun colorPopupBounds(frame: WaypointForm.Frame = form.frame(font, width, height)): XclipsenPickerBounds {
		val popupWidth = (frame.right - frame.left - 16).coerceAtLeast(1).coerceAtMost(250)
		val popupHeight = (frame.bottom - frame.top - 16).coerceAtLeast(1).coerceAtMost(190)
		return XclipsenPickerBounds(frame.right - popupWidth - 8, frame.top + 8, frame.right - 8, frame.top + 8 + popupHeight)
	}

	private fun formatFloat(value: Float): String = if (value % 1f == 0f) value.toInt().toString() else value.toString().trimEnd('0').trimEnd('.')

	private companion object {
		const val MAX_PANEL_WIDTH = 440
		const val MAX_PANEL_HEIGHT = 340
		val LABELS = listOf("Name", "X", "Y", "Z", "Color", "Opacity", "Enabled", "Etherwarp")
	}
}
