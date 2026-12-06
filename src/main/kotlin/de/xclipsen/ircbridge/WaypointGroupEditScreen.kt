package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import kotlin.math.roundToInt

class WaypointGroupEditScreen(
	private val parent: WaypointScreen,
	initial: XclipsenWaypointGroup,
	private val onSave: (XclipsenWaypointGroup) -> Unit,
) : Screen(Component.literal("Waypoint Group Settings")) {
	private val working = initial.copy()
	private val subtitle = initial.name.ifBlank { null }
	private var status = ""
	private val form = WaypointForm(LABELS, MAX_PANEL_WIDTH, MAX_PANEL_HEIGHT)

	private lateinit var nameField: EditBox
	private lateinit var orderedButton: XclipsenChipButton
	private lateinit var wallsToggle: XclipsenToggleButton
	private lateinit var typeButton: XclipsenChipButton
	private lateinit var hideWithinSlider: XclipsenSlider
	private lateinit var etherwarpButton: XclipsenChipButton
	private lateinit var namesToggle: XclipsenToggleButton
	private lateinit var fullRouteToggle: XclipsenToggleButton
	private lateinit var routeLineToggle: XclipsenToggleButton
	private lateinit var requireBlockToggle: XclipsenToggleButton
	private lateinit var cancelButton: XclipsenChipButton
	private lateinit var applyButton: XclipsenChipButton

	override fun init() {
		super.init()
		nameField = addRenderableWidget(
			EditBox(font, 0, 0, 200, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Group name")).also {
				it.setMaxLength(WaypointFeature.MAX_GROUP_NAME_LENGTH)
				it.value = working.name
				it.setHint(Component.literal("Group name"))
				it.setBordered(true)
			},
		)
		orderedButton = addRenderableWidget(
			XclipsenChipButton(
				{ if (working.ordered) "Ordered" else "Normal" },
				{ working.ordered = !working.ordered },
				tooltip = "Click to switch between a normal and an ordered group.",
			),
		)
		wallsToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ WaypointScreenUi.onOff(working.renderThroughWalls) },
				{ working.renderThroughWalls },
				{ working.renderThroughWalls = it },
			),
		)
		typeButton = addRenderableWidget(
			XclipsenChipButton(
				{ XclipsenWaypointType.from(working.waypointType).displayName },
				{ working.waypointType = XclipsenWaypointType.from(working.waypointType).next().serializedName },
				tooltip = "Click to cycle the waypoint type.",
			),
		)
		hideWithinSlider = addRenderableWidget(
			XclipsenSlider(
				"Distance",
				{ 0.0..WaypointFeature.MAX_HIDE_WITHIN_BLOCKS.toDouble() },
				1.0,
				{ working.hideWithinBlocks.toDouble() },
				{ working.hideWithinBlocks = it.roundToInt() },
				{ hideWithinText(it.roundToInt()) },
			),
		)
		etherwarpButton = addRenderableWidget(
			XclipsenChipButton(
				::etherwarpText,
				::toggleAllEtherwarp,
				tooltip = "Click to mark every waypoint of this group as an etherwarp target, or to clear all marks when all are set.",
			),
		)
		etherwarpButton.active = working.waypoints.isNotEmpty()
		namesToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ WaypointScreenUi.onOff(working.showNames) },
				{ working.showNames },
				{ working.showNames = it },
				"Draw waypoint names in the world. Off keeps the names for the editor; route numbers stay visible.",
			),
		)
		fullRouteToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ WaypointScreenUi.onOff(working.showFullRoute) },
				{ working.showFullRoute },
				{ working.showFullRoute = it },
				"Ordered groups: draw every waypoint with its number instead of only the previous, current and next one.",
			),
		)
		routeLineToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ WaypointScreenUi.onOff(working.routeLineThroughAll) },
				{ working.routeLineThroughAll },
				{ working.routeLineThroughAll = it },
				"Ordered groups: draw the route line through every waypoint in order (needs the route line option).",
			),
		)
		requireBlockToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ WaypointScreenUi.onOff(working.requireBlock) },
				{ working.requireBlock },
				{ working.requireBlock = it },
				"Only show waypoints that have a block in them; an ordered route skips the ones whose block is gone (air, water or lava). Waypoints in unloaded chunks count as present.",
			),
		)
		cancelButton = addRenderableWidget(XclipsenChipButton.text("Cancel") { onClose() })
		applyButton = addRenderableWidget(XclipsenChipButton.text("Apply", XclipsenChipButton.Style.PRIMARY) { save() })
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
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (form.mouseScrolled(form.frame(font, width, height), mouseX, mouseY, verticalAmount)) {
			layoutWidgets()
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	private fun layoutWidgets() {
		val frame = form.frame(font, width, height)
		form.clampScroll(frame)
		val rows: List<AbstractWidget> = listOf(nameField, orderedButton, wallsToggle, typeButton, hideWithinSlider, etherwarpButton, namesToggle, fullRouteToggle, routeLineToggle, requireBlockToggle)
		for ((index, widget) in rows.withIndex()) form.place(frame, index, widget)
		XclipsenScreenChrome.layoutFooter(frame.right, frame.bottom, cancelButton, applyButton)
	}

	private fun save() {
		val name = nameField.value.filterNot(Char::isISOControl).replace(Regex("\\s+"), " ").trim()
		if (name.isBlank()) {
			status = "Group name cannot be empty."
			return
		}
		working.name = name.take(WaypointFeature.MAX_GROUP_NAME_LENGTH)
		working.waypointType = XclipsenWaypointType.from(working.waypointType).serializedName
		working.hideWithinBlocks = working.hideWithinBlocks.coerceIn(0, WaypointFeature.MAX_HIDE_WITHIN_BLOCKS)
		onSave(working.copy())
		minecraft.gui.setScreen(parent)
	}

	private fun etherwarpText(): String {
		val marked = working.waypoints.count { it.etherwarp }
		return when {
			working.waypoints.isEmpty() -> "No waypoints"
			marked == 0 -> "None · mark all"
			marked == working.waypoints.size -> "All ${working.waypoints.size} · clear all"
			else -> "$marked of ${working.waypoints.size} · mark all"
		}
	}

	private fun toggleAllEtherwarp() {
		val mark = working.waypoints.any { !it.etherwarp }
		// Marking keeps existing chain points; clearing removes chains too.
		working.waypoints.forEach { if (mark) it.etherwarp = true else it.etherwarpKind = XclipsenWaypoint.EtherwarpKind.NONE }
	}

	private fun hideWithinText(blocks: Int): String = when (blocks) {
		0 -> "Off"
		1 -> "1 block"
		else -> "$blocks blocks"
	}

	private companion object {
		const val MAX_PANEL_WIDTH = 470
		const val MAX_PANEL_HEIGHT = 370
		val LABELS = listOf(
			"Group name", "Group type", "Through walls", "Waypoint type", "Hide within", "Etherwarp", "Names in world", "Whole route", "Line through all", "Needs a block",
		)
	}
}
