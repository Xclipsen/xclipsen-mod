package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.roundToInt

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
	private var etherwarpEnabled = config.waypointEtherwarpEnabled
	private var etherwarpLookMinMs = config.waypointEtherwarpLookMinMs
	private var etherwarpLookMaxMs = config.waypointEtherwarpLookMaxMs
	private var etherwarpOvershoot = config.waypointEtherwarpOvershoot
	private var status = ""
	private val form = WaypointForm(LABELS, MAX_PANEL_WIDTH, MAX_PANEL_HEIGHT)
	private val colorPicker = XclipsenColorPickerPopup("LINE COLOR", { lineColorField.value }, { lineColorField.value = it })
	private val etherwarpColorPicker = XclipsenColorPickerPopup("ETHERWARP COLOR", { etherwarpColorField.value }, { etherwarpColorField.value = it })
	private val pickers = listOf(colorPicker, etherwarpColorPicker)

	private lateinit var defaultTypeButton: XclipsenChipButton
	private lateinit var renderLineToggle: XclipsenToggleButton
	private lateinit var lineColorField: EditBox
	private lateinit var colorButton: XclipsenChipButton
	private lateinit var lineOpacityField: EditBox
	private lateinit var lineWidthField: EditBox
	private lateinit var allowSkippingToggle: XclipsenToggleButton
	private lateinit var allowBackwardsToggle: XclipsenToggleButton
	private lateinit var activationRadiusField: EditBox
	private lateinit var chatWaypointsToggle: XclipsenToggleButton
	private lateinit var etherwarpToggle: XclipsenToggleButton
	private lateinit var etherwarpColorField: EditBox
	private lateinit var etherwarpColorButton: XclipsenChipButton
	private lateinit var etherwarpLookMinSlider: XclipsenSlider
	private lateinit var etherwarpLookMaxSlider: XclipsenSlider
	private lateinit var etherwarpOvershootToggle: XclipsenToggleButton
	private lateinit var cancelButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton
	private val optionWidgets = ArrayList<AbstractWidget>()

	private val targetConfig = config

	override fun init() {
		super.init()
		optionWidgets.clear()
		defaultTypeButton = addRenderableWidget(
			XclipsenChipButton({ defaultType.displayName }, { defaultType = defaultType.next() }, tooltip = "Click to cycle the type used for new groups."),
		)
		renderLineToggle = toggle({ renderLine }, { renderLine = it })
		lineColorField = field(targetConfig.waypointLineColorHex, 7, "#RRGGBB")
		lineColorField.setResponder { updateColorFieldColor(lineColorField, it) }
		updateColorFieldColor(lineColorField, lineColorField.value)
		colorButton = addRenderableWidget(
			XclipsenChipButton(
				{ "Picker" },
				{ openPicker(colorPicker) },
				selected = { colorPicker.isOpen },
				swatch = { ClientColor.parseRgb(lineColorField.value) },
				tooltip = "Open the color picker.",
			),
		)
		lineOpacityField = field(formatFloat(targetConfig.waypointLineAlpha), 5, "0 - 1")
		lineWidthField = field(formatFloat(targetConfig.waypointLineWidth), 5, "1 - 15")
		allowSkippingToggle = toggle({ allowSkipping }, { allowSkipping = it })
		allowBackwardsToggle = toggle({ allowGoingBackwards }, { allowGoingBackwards = it })
		activationRadiusField = field(formatFloat(targetConfig.waypointActivationRadius), 5, "1 - 10")
		chatWaypointsToggle = toggle({ chatWaypoints }, { chatWaypoints = it })
		etherwarpToggle = toggle({ etherwarpEnabled }, { etherwarpEnabled = it })
		etherwarpColorField = field(targetConfig.waypointEtherwarpColorHex, 7, "#RRGGBB")
		etherwarpColorField.setResponder { updateColorFieldColor(etherwarpColorField, it) }
		updateColorFieldColor(etherwarpColorField, etherwarpColorField.value)
		etherwarpColorButton = addRenderableWidget(
			XclipsenChipButton(
				{ "Picker" },
				{ openPicker(etherwarpColorPicker) },
				selected = { etherwarpColorPicker.isOpen },
				swatch = { ClientColor.parseRgb(etherwarpColorField.value) },
				tooltip = "Open the color picker.",
			),
		)
		val lookRange = BridgeConfigManager.ETHERWARP_LOOK_MIN_MS.toDouble()..BridgeConfigManager.ETHERWARP_LOOK_MAX_MS.toDouble()
		etherwarpLookMinSlider = addRenderableWidget(
			XclipsenSlider(
				"Min",
				{ lookRange },
				10.0,
				{ etherwarpLookMinMs.toDouble() },
				{
					etherwarpLookMinMs = it.roundToInt()
					if (etherwarpLookMaxMs < etherwarpLookMinMs) {
						etherwarpLookMaxMs = etherwarpLookMinMs
						etherwarpLookMaxSlider.syncFromSource()
					}
				},
				{ "${it.roundToInt()} ms" },
			),
		)
		etherwarpLookMaxSlider = addRenderableWidget(
			XclipsenSlider(
				"Max",
				{ lookRange },
				10.0,
				{ etherwarpLookMaxMs.toDouble() },
				{
					etherwarpLookMaxMs = it.roundToInt()
					if (etherwarpLookMinMs > etherwarpLookMaxMs) {
						etherwarpLookMinMs = etherwarpLookMaxMs
						etherwarpLookMinSlider.syncFromSource()
					}
				},
				{ "${it.roundToInt()} ms" },
			),
		)
		etherwarpOvershootToggle = toggle({ etherwarpOvershoot }, { etherwarpOvershoot = it })
		cancelButton = addRenderableWidget(XclipsenChipButton.text("Cancel") { onClose() })
		doneButton = addRenderableWidget(XclipsenChipButton.text("Done", XclipsenChipButton.Style.PRIMARY) { save() })
		optionWidgets += listOf(
			defaultTypeButton,
			renderLineToggle,
			lineColorField,
			lineOpacityField,
			lineWidthField,
			allowSkippingToggle,
			allowBackwardsToggle,
			activationRadiusField,
			chatWaypointsToggle,
			etherwarpToggle,
			etherwarpColorField,
			etherwarpLookMinSlider,
			etherwarpLookMaxSlider,
			etherwarpOvershootToggle,
		)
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
		form.drawBehindWidgets(context, font, width, height, frame, title.string, null, status, cancelButton.x)
		super.extractRenderState(context, mouseX, mouseY, delta)
		context.nextStratum()
		val bounds = colorPopupBounds(frame)
		pickers.forEach { it.draw(context, font, bounds) }
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val bounds = colorPopupBounds()
		if (pickers.any { it.isOpen && it.mouseClicked(click.x().toInt(), click.y().toInt(), bounds) }) return true
		return super.mouseClicked(click, doubled)
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		val bounds = colorPopupBounds()
		if (pickers.any { it.isOpen && it.mouseDragged(click.button(), click.x().toInt(), click.y().toInt(), bounds) }) return true
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		pickers.forEach { it.mouseReleased() }
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (pickers.any { it.isOpen }) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		if (form.mouseScrolled(form.frame(font, width, height), mouseX, mouseY, verticalAmount)) {
			layoutWidgets()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_ESCAPE && pickers.any { it.close() }) return true
		return super.keyPressed(input)
	}

	private fun save() {
		val color = ClientColor.parseRgb(lineColorField.value)
		if (color == null) {
			status = "Line color must use #RRGGBB."
			return
		}
		val etherwarpColor = ClientColor.parseRgb(etherwarpColorField.value)
		if (etherwarpColor == null) {
			status = "Etherwarp color must use #RRGGBB."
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
		targetConfig.waypointEtherwarpEnabled = etherwarpEnabled
		targetConfig.waypointEtherwarpColorHex = ClientColor.formatRgb(etherwarpColor)
		targetConfig.waypointEtherwarpLookMinMs = etherwarpLookMinMs
		targetConfig.waypointEtherwarpLookMaxMs = etherwarpLookMaxMs.coerceAtLeast(etherwarpLookMinMs)
		targetConfig.waypointEtherwarpOvershoot = etherwarpOvershoot
		onSave()
		minecraft.gui.setScreen(parent)
	}

	private fun field(value: String, maxLength: Int, hint: String): EditBox = addRenderableWidget(
		EditBox(font, 0, 0, 160, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty()).also {
			it.setMaxLength(maxLength)
			it.value = value
			it.setHint(Component.literal(hint))
			it.setBordered(true)
		},
	)

	private fun toggle(value: () -> Boolean, setter: (Boolean) -> Unit): XclipsenToggleButton = addRenderableWidget(
		XclipsenToggleButton({ WaypointScreenUi.onOff(value()) }, value, setter),
	)

	/** Only one picker is open at a time; both share the popup area. */
	private fun openPicker(picker: XclipsenColorPickerPopup) {
		pickers.filter { it !== picker }.forEach { it.close() }
		picker.toggle()
	}

	private fun updateColorFieldColor(field: EditBox, value: String) {
		field.setTextColor(if (ClientColor.parseRgb(value) != null) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
	}

	private fun layoutWidgets() {
		val frame = form.frame(font, width, height)
		form.clampScroll(frame)
		for ((index, widget) in optionWidgets.withIndex()) {
			when (widget) {
				lineColorField -> form.placeWithSide(frame, index, lineColorField, colorButton)
				etherwarpColorField -> form.placeWithSide(frame, index, etherwarpColorField, etherwarpColorButton)
				else -> form.place(frame, index, widget)
			}
		}
		XclipsenScreenChrome.layoutFooter(frame.right, frame.bottom, cancelButton, doneButton)
	}

	private fun colorPopupBounds(frame: WaypointForm.Frame = form.frame(font, width, height)): XclipsenPickerBounds {
		val popupWidth = (frame.right - frame.left - 16).coerceAtLeast(1).coerceAtMost(250)
		val popupHeight = (frame.bottom - frame.top - 16).coerceAtLeast(1).coerceAtMost(190)
		return XclipsenPickerBounds(frame.right - popupWidth - 8, frame.top + 8, frame.right - 8, frame.top + 8 + popupHeight)
	}

	private fun formatFloat(value: Float): String = if (value % 1f == 0f) value.toInt().toString() else value.toString().trimEnd('0').trimEnd('.')

	private companion object {
		const val MAX_PANEL_WIDTH = 480
		const val MAX_PANEL_HEIGHT = 360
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
			"Etherwarp assist",
			"Etherwarp color",
			"Etherwarp look min",
			"Etherwarp look max",
			"Etherwarp overshoot",
		)
	}
}
