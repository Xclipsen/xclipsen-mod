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
	private var etherwarpClickDelay = config.waypointEtherwarpClickDelayTicks
	private var etherwarpRestoreSlot = config.waypointEtherwarpRestoreSlot
	private var etherwarpReachRadius = config.waypointEtherwarpReachRadius
	private var etherwarpKeepHeldKeys = config.waypointEtherwarpKeepHeldKeys
	private var etherwarpLookBack = config.waypointEtherwarpLookBack
	private var etherwarpChain = config.waypointEtherwarpChain
	private var etherwarpChainPause = config.waypointEtherwarpChainPauseTicks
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
	private lateinit var turnPresetButton: XclipsenChipButton
	private lateinit var clickDelaySlider: XclipsenSlider
	private lateinit var restoreSlotToggle: XclipsenToggleButton
	private lateinit var etherwarpReachSlider: XclipsenSlider
	private lateinit var keepHeldKeysToggle: XclipsenToggleButton
	private lateinit var lookBackToggle: XclipsenToggleButton
	private lateinit var chainToggle: XclipsenToggleButton
	private lateinit var chainPauseSlider: XclipsenSlider
	private val sectionButtons = LinkedHashMap<Section, XclipsenChipButton>()
	private val allWidgets = ArrayList<AbstractWidget>()
	private lateinit var cancelButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton

	private val targetConfig = config

	override fun init() {
		super.init()
		defaultTypeButton = addRenderableWidget(
			XclipsenChipButton({ defaultType.displayName }, { defaultType = defaultType.next() }, tooltip = "Click to cycle the type used for new groups."),
		)
		for (section in Section.entries) {
			sectionButtons[section] = addRenderableWidget(
				XclipsenChipButton(
					{ "${if (section in collapsedSections) "▶" else "▼"}  ${section.title}" },
					{
						if (!collapsedSections.add(section)) collapsedSections.remove(section)
						layoutWidgets()
					},
					tooltip = "Click to show or hide these settings.",
				),
			)
		}
		renderLineToggle = toggle({ renderLine }, {
			renderLine = it
			layoutWidgets()
		}, "Draw a line from your crosshair to the next waypoint of each ordered route.")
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
		allowSkippingToggle = toggle({ allowSkipping }, { allowSkipping = it }, "Reaching a later waypoint moves the route there, skipping the ones in between.")
		allowBackwardsToggle = toggle({ allowGoingBackwards }, { allowGoingBackwards = it }, "Reaching an earlier waypoint moves the route back to it.")
		activationRadiusField = field(formatFloat(targetConfig.waypointActivationRadius), 5, "1 - 10")
		chatWaypointsToggle = toggle({ chatWaypoints }, { chatWaypoints = it }, "Offer a waypoint when coordinates are posted in chat.")
		etherwarpToggle = toggle({ etherwarpEnabled }, {
			etherwarpEnabled = it
			layoutWidgets()
		}, "The Etherwarp waypoint keybind in Profiles looks at the next etherwarp waypoint, sneaks and warps there.")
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
		etherwarpOvershootToggle = toggle(
			{ etherwarpOvershoot },
			{ etherwarpOvershoot = it },
			"Now and then the camera swings slightly past the target and corrects, like a real flick. Off is a little faster.",
		)
		turnPresetButton = addRenderableWidget(
			XclipsenChipButton(
				{ turnPresetLabel() },
				{ nextTurnPreset() },
				tooltip = "Click to cycle how fast the camera turns to the waypoint. Each warp picks a random time in the range.",
			),
		)
		clickDelaySlider = addRenderableWidget(
			XclipsenSlider(
				"Wait",
				{ 0.0..BridgeConfigManager.ETHERWARP_CLICK_DELAY_MAX_TICKS.toDouble() },
				1.0,
				{ etherwarpClickDelay.toDouble() },
				{ etherwarpClickDelay = it.roundToInt() },
				{ ticks -> clickDelayText(ticks.roundToInt()) },
			),
		)
		restoreSlotToggle = toggle(
			{ etherwarpRestoreSlot },
			{ etherwarpRestoreSlot = it },
			"After the warp, switch back to the item you held before.",
		)
		keepHeldKeysToggle = toggle(
			{ etherwarpKeepHeldKeys },
			{ etherwarpKeepHeldKeys = it },
			"Keys you hold (left click, sneak) stay pressed during the warp instead of being let go. Right click stays blocked so it cannot warp early or twice.",
		)
		lookBackToggle = toggle(
			{ etherwarpLookBack },
			{ etherwarpLookBack = it },
			"After the warp, turn the camera back to where you looked before pressing the key (same turn speed).",
		)
		chainToggle = toggle(
			{ etherwarpChain },
			{
				etherwarpChain = it
				layoutWidgets()
			},
			"One press warps on through etherwarp waypoints that directly follow each other in the route and stops before a walk point. Press the key again to stop the chain.",
		)
		chainPauseSlider = addRenderableWidget(
			XclipsenSlider(
				"Pause",
				{ 0.0..BridgeConfigManager.ETHERWARP_CHAIN_PAUSE_MAX_TICKS.toDouble() },
				1.0,
				{ etherwarpChainPause.toDouble() },
				{ etherwarpChainPause = it.roundToInt() },
				{ ticks -> chainPauseText(ticks.roundToInt()) },
			),
		)
		etherwarpReachSlider = addRenderableWidget(
			XclipsenSlider(
				"Reach",
				{ 1.0..10.0 },
				0.5,
				{ etherwarpReachRadius.toDouble() },
				{ etherwarpReachRadius = it.toFloat() },
				{ "${formatFloat(it.toFloat())} blocks" },
			),
		)
		cancelButton = addRenderableWidget(XclipsenChipButton.text("Cancel") { onClose() })
		doneButton = addRenderableWidget(XclipsenChipButton.text("Done", XclipsenChipButton.Style.PRIMARY) { save() })
		allWidgets.clear()
		allWidgets += sectionButtons.values
		allWidgets += listOf(
			defaultTypeButton, chatWaypointsToggle,
			renderLineToggle, lineColorField, colorButton, lineOpacityField, lineWidthField,
			allowSkippingToggle, allowBackwardsToggle, activationRadiusField,
			etherwarpToggle, etherwarpColorField, etherwarpColorButton, turnPresetButton, etherwarpLookMinSlider, etherwarpLookMaxSlider,
			etherwarpOvershootToggle, clickDelaySlider, restoreSlotToggle, keepHeldKeysToggle, lookBackToggle, chainToggle, chainPauseSlider, etherwarpReachSlider,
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
		// Fields in a collapsed section or behind a switched-off option cannot be fixed by the user: an invalid value
		// there keeps the saved one instead of blocking Done.
		val shown = rows().mapTo(HashSet()) { it.widget }
		fun <T> value(field: EditBox, parsed: T?, saved: T, error: String): T? {
			if (parsed != null) return parsed
			if (field !in shown) return saved
			status = error
			return null
		}
		val color = value(lineColorField, ClientColor.parseRgb(lineColorField.value), ClientColor.parseRgb(targetConfig.waypointLineColorHex) ?: ClientColor.parseRgb(BridgeConfig().waypointLineColorHex), "Line color must use #RRGGBB.") ?: return
		val etherwarpColor = value(
			etherwarpColorField,
			ClientColor.parseRgb(etherwarpColorField.value),
			ClientColor.parseRgb(targetConfig.waypointEtherwarpColorHex) ?: ClientColor.parseRgb(BridgeConfig().waypointEtherwarpColorHex),
			"Etherwarp color must use #RRGGBB.",
		) ?: return
		val opacity = value(
			lineOpacityField,
			lineOpacityField.value.toFloatOrNull()?.takeIf { it in 0f..1f },
			targetConfig.waypointLineAlpha,
			"Line opacity must be between 0 and 1.",
		) ?: return
		val width = value(
			lineWidthField,
			lineWidthField.value.toFloatOrNull()?.takeIf { it in 1f..15f },
			targetConfig.waypointLineWidth,
			"Line width must be between 1 and 15.",
		) ?: return
		val radius = value(
			activationRadiusField,
			activationRadiusField.value.toFloatOrNull()?.takeIf { it in 1f..10f },
			targetConfig.waypointActivationRadius,
			"Reach radius must be between 1 and 10.",
		) ?: return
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
		targetConfig.waypointEtherwarpClickDelayTicks = etherwarpClickDelay
		targetConfig.waypointEtherwarpRestoreSlot = etherwarpRestoreSlot
		targetConfig.waypointEtherwarpReachRadius = etherwarpReachRadius
		targetConfig.waypointEtherwarpKeepHeldKeys = etherwarpKeepHeldKeys
		targetConfig.waypointEtherwarpLookBack = etherwarpLookBack
		targetConfig.waypointEtherwarpChain = etherwarpChain
		targetConfig.waypointEtherwarpChainPauseTicks = etherwarpChainPause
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

	private fun toggle(value: () -> Boolean, setter: (Boolean) -> Unit, tooltip: String? = null): XclipsenToggleButton = addRenderableWidget(
		if (tooltip == null) XclipsenToggleButton({ WaypointScreenUi.onOff(value()) }, value, setter)
		else XclipsenToggleButton({ WaypointScreenUi.onOff(value()) }, value, setter, tooltip),
	)

	private fun turnPresetLabel(): String {
		val preset = TurnPreset.entries.firstOrNull { it.minMs == etherwarpLookMinMs && it.maxMs == etherwarpLookMaxMs }
		return "${preset?.title ?: "Custom"} · $etherwarpLookMinMs–$etherwarpLookMaxMs ms"
	}

	/** Cycles to the next preset; a custom range continues with the fastest one. */
	private fun nextTurnPreset() {
		val current = TurnPreset.entries.indexOfFirst { it.minMs == etherwarpLookMinMs && it.maxMs == etherwarpLookMaxMs }
		val next = TurnPreset.entries[if (current < 0) 0 else (current + 1) % TurnPreset.entries.size]
		etherwarpLookMinMs = next.minMs
		etherwarpLookMaxMs = next.maxMs
		etherwarpLookMinSlider.syncFromSource()
		etherwarpLookMaxSlider.syncFromSource()
	}

	private fun chainPauseText(ticks: Int): String = when (ticks) {
		0 -> "0–1 tick · 0–${TICK_MS} ms"
		else -> "$ticks–${ticks + 1} ticks · ${ticks * TICK_MS}–${(ticks + 1) * TICK_MS} ms"
	}

	private fun clickDelayText(ticks: Int): String = when (ticks) {
		0 -> "None · clicks right away"
		1 -> "1 tick · ${TICK_MS} ms"
		else -> "$ticks ticks · ${ticks * TICK_MS} ms"
	}

	/** Rows currently shown: section headers, and the settings of expanded sections whose main switch is on. */
	private fun rows(): List<Row> {
		val rows = ArrayList<Row>()
		fun section(section: Section, content: () -> Unit) {
			rows += Row("", sectionButtons.getValue(section), header = true)
			if (section !in collapsedSections) content()
		}
		section(Section.GENERAL) {
			rows += Row("Default type", defaultTypeButton)
			rows += Row("Chat waypoints", chatWaypointsToggle)
		}
		section(Section.LINE) {
			rows += Row("Show line", renderLineToggle)
			if (renderLine) {
				rows += Row("Line color", lineColorField, colorButton)
				rows += Row("Line opacity", lineOpacityField)
				rows += Row("Line width", lineWidthField)
			}
		}
		section(Section.ROUTES) {
			rows += Row("Allow skipping", allowSkippingToggle)
			rows += Row("Allow backwards", allowBackwardsToggle)
			rows += Row("Reach radius", activationRadiusField)
		}
		section(Section.ETHERWARP) {
			rows += Row("Etherwarp assist", etherwarpToggle)
			if (etherwarpEnabled) {
				rows += Row("Waypoint color", etherwarpColorField, etherwarpColorButton)
				rows += Row("Turn speed", turnPresetButton)
				rows += Row("Fastest turn", etherwarpLookMinSlider)
				rows += Row("Slowest turn", etherwarpLookMaxSlider)
				rows += Row("Overshoot", etherwarpOvershootToggle)
				rows += Row("Wait before click", clickDelaySlider)
				rows += Row("Switch slot back", restoreSlotToggle)
				rows += Row("Keep held keys", keepHeldKeysToggle)
				rows += Row("Look back after", lookBackToggle)
				rows += Row("Chain warps", chainToggle)
				if (etherwarpChain) rows += Row("Pause between", chainPauseSlider)
				rows += Row("Counts as reached", etherwarpReachSlider)
			}
		}
		return rows
	}

	/** Only one picker is open at a time; both share the popup area. */
	private fun openPicker(picker: XclipsenColorPickerPopup) {
		pickers.filter { it !== picker }.forEach { it.close() }
		picker.toggle()
	}

	private fun updateColorFieldColor(field: EditBox, value: String) {
		field.setTextColor(if (ClientColor.parseRgb(value) != null) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
	}

	private fun layoutWidgets() {
		val rows = rows()
		form.setLabels(rows.map(Row::label))
		val frame = form.frame(font, width, height)
		form.clampScroll(frame)
		// Hidden rows keep their typed values; their widgets only stop drawing and taking input.
		allWidgets.forEach { it.visible = false }
		for ((index, row) in rows.withIndex()) {
			when {
				row.header -> form.placeFull(frame, index, row.widget)
				row.side != null -> form.placeWithSide(frame, index, row.widget, row.side)
				else -> form.place(frame, index, row.widget)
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

	private enum class Section(val title: String) {
		GENERAL("General"),
		LINE("Route line"),
		ROUTES("Ordered routes"),
		ETHERWARP("Etherwarp assist"),
	}

	/** Turn time ranges (ms) for the etherwarp look, fastest first. */
	private enum class TurnPreset(val title: String, val minMs: Int, val maxMs: Int) {
		VERY_FAST("Very fast", 50, 90),
		FAST("Fast", 90, 150),
		NORMAL("Normal", 150, 250),
		RELAXED("Relaxed", 250, 400),
	}

	private class Row(val label: String, val widget: AbstractWidget, val side: AbstractWidget? = null, val header: Boolean = false)

	private companion object {
		const val MAX_PANEL_WIDTH = 480
		const val MAX_PANEL_HEIGHT = 380
		const val TICK_MS = 50
		/** Collapsed sections stay collapsed while the game runs. */
		val collapsedSections = mutableSetOf<Section>()
		val LABELS = listOf(
			"Default type",
			"Chat waypoints",
			"Show line",
			"Line color",
			"Line opacity",
			"Line width",
			"Allow skipping",
			"Allow backwards",
			"Reach radius",
			"Etherwarp assist",
			"Waypoint color",
			"Turn speed",
			"Fastest turn",
			"Slowest turn",
			"Overshoot",
			"Wait before click",
			"Switch slot back",
			"Keep held keys",
			"Look back after",
			"Chain warps",
			"Pause between",
			"Counts as reached",
		)
	}
}
