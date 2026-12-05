package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

class WaypointShareScreen(
	private val parent: WaypointScreen,
	private val mod: XclipsenIrcBridgeClient,
	initialIsland: IslandType,
) : Screen(Component.literal("Share Waypoints")) {
	private sealed interface ListEntry {
		data class Group(val group: XclipsenWaypointGroup) : ListEntry
		data class Waypoint(val group: XclipsenWaypointGroup, val waypoint: XclipsenWaypoint) : ListEntry
	}

	private val groups: MutableList<XclipsenWaypointGroup> get() = parent.groupsForSharing()
	private val islands = WaypointFeature.selectableIslands()
	private val expandedGroups = mutableSetOf<XclipsenWaypointGroup>()
	private val selectedWaypoints = mutableSetOf<XclipsenWaypoint>()
	private val entries = ArrayList<ListEntry>()
	private var selectedIsland = initialIsland
	private var overrideIsland = false
	private var sortWaypoints = false
	private var busy = false
	private var listScroll = 0
	private var gridInputLeft = 0
	private var status = "Select waypoints to export, or import from the clipboard."
	private val islandDropdown = XclipsenDropdownPopup(
		values = islands,
		label = WaypointFeature::islandDisplayName,
		selectedValue = { selectedIsland },
		onSelected = ::selectIsland,
	)

	private lateinit var islandButton: XclipsenChipButton
	private lateinit var importSkyblockerButton: XclipsenChipButton
	private lateinit var importSkytilsButton: XclipsenChipButton
	private lateinit var importSnoopyButton: XclipsenChipButton
	private lateinit var overrideToggle: XclipsenToggleButton
	private lateinit var sortToggle: XclipsenToggleButton
	private lateinit var exportSkyblockerButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton

	init {
		rebuildEntries()
	}

	override fun init() {
		super.init()
		islandButton = addRenderableWidget(
			XclipsenChipButton(
				{ "Island: ${WaypointFeature.islandDisplayName(selectedIsland)} ${if (islandDropdown.isOpen) "▲" else "▼"}" },
				{
					islandDropdown.toggle()
					updateButtons()
				},
				selected = { islandDropdown.isOpen },
			),
		)
		importSkyblockerButton = button("Skyblocker", tooltip = "Import Skyblocker waypoints from the clipboard.") { importClipboard(WaypointImportFormat.SKYBLOCKER) }
		importSkytilsButton = button("Skytils", tooltip = "Import Skytils waypoints from the clipboard.") { importClipboard(WaypointImportFormat.SKYTILS) }
		importSnoopyButton = button("Snoopy", tooltip = "Import Snoopy waypoints from the clipboard.") { importClipboard(WaypointImportFormat.SNOOPY) }
		overrideToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ "Override location" },
				{ overrideIsland },
				{ value ->
					overrideIsland = value
					updateButtons()
				},
				"Assign imported groups to the selected island.",
			),
		)
		sortToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ "Sort waypoints" },
				{ sortWaypoints },
				{ value ->
					sortWaypoints = value
					updateButtons()
				},
				"Sort imported waypoints by name.",
			),
		)
		exportSkyblockerButton = button(
			"Skyblocker",
			XclipsenChipButton.Style.PRIMARY,
			"Copy the selected waypoints of this island to the clipboard in Skyblocker format.",
		) { exportClipboard() }
		doneButton = button("Done") { onClose() }
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		minecraft.gui.setScreen(parent)
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val bounds = bounds()
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		XclipsenScreenChrome.drawWindow(context, font, bounds.left, bounds.top, bounds.right, bounds.bottom, title.string)
		XclipsenScreenChrome.drawPane(context, font, bounds.innerLeft, bounds.paneTop, bounds.innerRight, bounds.paneBottom, "Waypoints")
		drawEntries(context, bounds, mouseX, mouseY)
		for ((index, label) in GRID_LABELS.withIndex()) {
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, label, gridInputLeft - bounds.left - WaypointScreenUi.TEXT_INSET - XclipsenUiTokens.SPACING_XS),
				bounds.left + WaypointScreenUi.TEXT_INSET,
				gridRowTop(bounds, index) + GRID_LABEL_Y,
				XclipsenUiTokens.TEXT_MUTED,
				false,
			)
		}
		XclipsenScreenChrome.drawFooterDivider(context, bounds.left, bounds.right, bounds.footerTop)
		val statusLeft = bounds.left + WaypointScreenUi.TEXT_INSET
		XclipsenScreenChrome.drawStatus(
			context,
			font,
			status,
			statusLeft,
			WaypointScreenUi.statusY(font, bounds.bottom),
			doneButton.x - statusLeft - WaypointScreenUi.GAP,
			status.startsWith("Failed") || status.startsWith("No valid"),
		)
		super.extractRenderState(context, mouseX, mouseY, delta)
		context.nextStratum()
		islandDropdown.draw(context, font, islandButtonBounds(), screenBounds(), mouseX, mouseY)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (islandDropdown.mouseClicked(click.x().toInt(), click.y().toInt(), islandButtonBounds(), screenBounds())) {
			updateButtons()
			return true
		}
		if (super.mouseClicked(click, doubled)) return true
		val bounds = bounds()
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		if (mouseX !in bounds.innerLeft until bounds.innerRight || mouseY !in bounds.listTop until bounds.listBottom) return false
		val entry = entries.getOrNull(listScroll + (mouseY - bounds.listTop) / ROW_HEIGHT) ?: return false
		when (entry) {
			is ListEntry.Group -> {
				val checkboxLeft = bounds.rowLeft + WaypointScreenUi.GROUP_CHECKBOX_X
				if (mouseX in checkboxLeft until checkboxLeft + WaypointScreenUi.CHECKBOX_SIZE) {
					val allSelected = entry.group.waypoints.isNotEmpty() && entry.group.waypoints.all(selectedWaypoints::contains)
					if (allSelected) selectedWaypoints.removeAll(entry.group.waypoints.toSet()) else selectedWaypoints.addAll(entry.group.waypoints)
				} else {
					if (!expandedGroups.add(entry.group)) expandedGroups.remove(entry.group)
					rebuildEntries()
				}
			}
			is ListEntry.Waypoint -> {
				if (!selectedWaypoints.add(entry.waypoint)) selectedWaypoints.remove(entry.waypoint)
			}
		}
		return true
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val bounds = bounds()
		if (islandDropdown.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount, islandButtonBounds(), screenBounds())) return true
		if (mouseX.toInt() in bounds.innerLeft until bounds.innerRight && mouseY.toInt() in bounds.listTop until bounds.listBottom) {
			listScroll = (listScroll - verticalAmount.toInt()).coerceIn(0, (entries.size - visibleRows(bounds)).coerceAtLeast(0))
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (islandDropdown.keyPressed(input)) {
			updateButtons()
			return true
		}
		return super.keyPressed(input)
	}

	private fun drawEntries(context: GuiGraphicsExtractor, bounds: Layout, mouseX: Int, mouseY: Int) {
		if (entries.isEmpty()) {
			context.centeredText(
				font,
				"No waypoint groups on this island.",
				(bounds.innerLeft + bounds.innerRight) / 2,
				(bounds.listTop + bounds.listBottom - font.lineHeight) / 2,
				XclipsenUiTokens.TEXT_MUTED,
			)
			return
		}
		val rows = visibleRows(bounds)
		val maxScroll = (entries.size - rows).coerceAtLeast(0)
		val mouseInList = mouseY in bounds.listTop until bounds.listBottom
		context.enableScissor(bounds.innerLeft + 1, bounds.listTop, bounds.innerRight - 1, bounds.listBottom)
		for (slot in 0 until rows + 1) {
			val entry = entries.getOrNull(listScroll + slot) ?: break
			val top = bounds.listTop + slot * ROW_HEIGHT
			val hovered = mouseInList && mouseX in bounds.rowLeft until bounds.rowRight && mouseY in top until top + ROW_HEIGHT
			XclipsenScreenChrome.drawRow(context, bounds.rowLeft, top, bounds.rowRight, top + ROW_HEIGHT, false, hovered)
			val textY = top + WaypointScreenUi.ROW_TEXT_Y
			val checkboxTop = top + WaypointScreenUi.ROW_CHECKBOX_Y
			val countRight = bounds.rowRight - WaypointScreenUi.ROW_END_INSET
			when (entry) {
				is ListEntry.Group -> {
					val enabledCount = entry.group.waypoints.count(selectedWaypoints::contains)
					val checked = entry.group.waypoints.isNotEmpty() && enabledCount == entry.group.waypoints.size
					val checkboxLeft = bounds.rowLeft + WaypointScreenUi.GROUP_CHECKBOX_X
					val checkboxHovered = hovered && mouseX in checkboxLeft until checkboxLeft + WaypointScreenUi.CHECKBOX_SIZE
					context.text(font, if (entry.group in expandedGroups) "▼" else "▶", bounds.rowLeft + WaypointScreenUi.ARROW_X, textY, XclipsenUiTokens.TEXT_MUTED, false)
					WaypointScreenUi.drawCheckbox(context, checkboxLeft, checkboxTop, checked, enabledCount > 0 && !checked, checkboxHovered)
					val count = "$enabledCount/${entry.group.waypoints.size}"
					val countLeft = countRight - font.width(count)
					val nameLeft = bounds.rowLeft + WaypointScreenUi.GROUP_TEXT_X
					context.text(font, XclipsenControlRenderer.trimToWidth(font, entry.group.name, countLeft - nameLeft - WaypointScreenUi.GAP), nameLeft, textY, XclipsenUiTokens.TEXT_PRIMARY, false)
					context.text(font, count, countLeft, textY, XclipsenUiTokens.TEXT_MUTED, false)
				}
				is ListEntry.Waypoint -> {
					WaypointScreenUi.drawCheckbox(context, bounds.rowLeft + WaypointScreenUi.WAYPOINT_CHECKBOX_X, checkboxTop, entry.waypoint in selectedWaypoints, false, hovered)
					val coordinates = "${entry.waypoint.x}, ${entry.waypoint.y}, ${entry.waypoint.z}"
					val coordinatesLeft = countRight - font.width(coordinates)
					val nameLeft = bounds.rowLeft + WaypointScreenUi.WAYPOINT_TEXT_X
					context.text(
						font,
						XclipsenControlRenderer.trimToWidth(font, entry.waypoint.name.ifEmpty { "(unnamed)" }, coordinatesLeft - nameLeft - WaypointScreenUi.GAP),
						nameLeft,
						textY,
						XclipsenUiTokens.TEXT_PRIMARY,
						false,
					)
					context.text(font, coordinates, coordinatesLeft, textY, XclipsenUiTokens.TEXT_MUTED, false)
				}
			}
		}
		context.disableScissor()
		WaypointScreenUi.drawScrollbar(context, bounds.innerRight - 5, bounds.listTop, bounds.listBottom, listScroll, maxScroll, rows, entries.size)
	}

	private fun importClipboard(format: WaypointImportFormat) {
		if (busy) return
		busy = true
		status = "Importing ${format.displayName} waypoint data..."
		updateButtons()
		mod.decodeWaypointsFromClipboard(format, selectedIsland) { result ->
			busy = false
			when (result) {
				is WaypointFeature.ImportResult.Failure -> status = result.message
				is WaypointFeature.ImportResult.Success -> {
					val before = groups.size
					val appended = parent.applyImportedGroups(result.groups, selectedIsland.takeIf { overrideIsland }, sortWaypoints)
					groups.drop(before).flatMap(XclipsenWaypointGroup::waypoints).forEach(selectedWaypoints::add)
					status = "Imported ${appended.waypointsAdded} waypoints in ${appended.groupsAdded} groups${if (appended.waypointsSkipped > 0) "; ${appended.waypointsSkipped} skipped" else ""}."
					rebuildEntries()
				}
			}
			updateButtons()
		}
	}

	private fun exportClipboard() {
		if (busy) return
		val selectedGroups = groups.asSequence()
			.filter { it.island == selectedIsland.name }
			.map { group -> group.copy().also { copy -> copy.waypoints = group.waypoints.filter(selectedWaypoints::contains).map(XclipsenWaypoint::copy).toMutableList() } }
			.filter { it.waypoints.isNotEmpty() }
			.toList()
		busy = true
		status = "Exporting selected waypoints..."
		updateButtons()
		mod.copyWaypointsToClipboard(selectedGroups) { success, message ->
			busy = false
			status = message
			updateButtons()
		}
	}

	private fun selectIsland(island: IslandType) {
		if (selectedIsland == island) return
		selectedIsland = island
		listScroll = 0
		status = "Select waypoints to export, or import from the clipboard."
		rebuildEntries()
	}

	private fun rebuildEntries() {
		entries.clear()
		for (group in groups) {
			if (group.island != selectedIsland.name) continue
			entries += ListEntry.Group(group)
			if (group in expandedGroups) group.waypoints.forEach { waypoint -> entries += ListEntry.Waypoint(group, waypoint) }
		}
		listScroll = listScroll.coerceIn(0, (entries.size - visibleRows(bounds())).coerceAtLeast(0))
	}

	private fun button(
		label: String,
		style: XclipsenChipButton.Style = XclipsenChipButton.Style.NORMAL,
		tooltip: String? = null,
		press: () -> Unit,
	): XclipsenChipButton = addRenderableWidget(XclipsenChipButton.text(label, style, tooltip, press))

	private fun layoutWidgets() {
		val bounds = bounds()
		islandButton.setRectangle(bounds.innerRight - bounds.innerLeft, XclipsenUiTokens.CONTROL_HEIGHT, bounds.innerLeft, bounds.toolbarTop)
		val labelWidth = GRID_LABELS.maxOf { font.width(it) }
		gridInputLeft = (bounds.left + WaypointScreenUi.TEXT_INSET + labelWidth + XclipsenUiTokens.SPACING_XL).coerceAtMost(bounds.innerRight - 1)
		WaypointScreenUi.layoutRow(
			gridInputLeft,
			bounds.innerRight,
			gridRowTop(bounds, 0),
			listOf(importSkyblockerButton to 0, importSkytilsButton to 0, importSnoopyButton to 0),
		)
		WaypointScreenUi.layoutRow(gridInputLeft, bounds.innerRight, gridRowTop(bounds, 1), listOf(overrideToggle to 0, sortToggle to 0))
		exportSkyblockerButton.setRectangle(importSkyblockerButton.width, XclipsenUiTokens.CONTROL_HEIGHT, gridInputLeft, gridRowTop(bounds, 2))
		XclipsenScreenChrome.layoutFooter(bounds.right, bounds.bottom, doneButton)
		updateButtons()
	}

	private fun updateButtons() {
		if (busy) islandDropdown.close()
		listOf(islandButton, importSkyblockerButton, importSkytilsButton, importSnoopyButton, overrideToggle, sortToggle, exportSkyblockerButton, doneButton)
			.forEach { it.active = !busy }
	}

	private fun visibleRows(bounds: Layout): Int = ((bounds.listBottom - bounds.listTop) / ROW_HEIGHT).coerceAtLeast(1)

	private fun gridRowTop(bounds: Layout, row: Int): Int = bounds.gridTop + row * (XclipsenUiTokens.CONTROL_HEIGHT + WaypointScreenUi.ROW_SPACING)

	private fun islandButtonBounds() = XclipsenPickerBounds(islandButton.x, islandButton.y, islandButton.right, islandButton.bottom)

	private fun screenBounds() = XclipsenPickerBounds(0, 0, width, height)

	private fun bounds(): Layout {
		val panelWidth = (width - XclipsenUiTokens.SCREEN_MARGIN * 2).coerceAtLeast(1).coerceAtMost(MAX_PANEL_WIDTH)
		val panelHeight = (height - XclipsenUiTokens.SCREEN_MARGIN * 2).coerceAtLeast(1).coerceAtMost(MAX_PANEL_HEIGHT)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		val right = left + panelWidth
		val bottom = top + panelHeight
		val toolbarTop = top + XclipsenScreenChrome.HEADER_HEIGHT + XclipsenUiTokens.SPACING_MD
		val footerTop = bottom - XclipsenScreenChrome.FOOTER_HEIGHT
		val gridHeight = GRID_LABELS.size * XclipsenUiTokens.CONTROL_HEIGHT + (GRID_LABELS.size - 1) * WaypointScreenUi.ROW_SPACING
		val gridTop = footerTop - XclipsenUiTokens.SPACING_SM - gridHeight
		val paneTop = toolbarTop + XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_SM
		val paneBottom = (gridTop - XclipsenUiTokens.SPACING_MD).coerceAtLeast(paneTop + WaypointScreenUi.PANE_CAPTION_HEIGHT + 2)
		return Layout(left, top, right, bottom, toolbarTop, paneTop, paneBottom, gridTop, footerTop)
	}

	private data class Layout(
		val left: Int,
		val top: Int,
		val right: Int,
		val bottom: Int,
		val toolbarTop: Int,
		val paneTop: Int,
		val paneBottom: Int,
		val gridTop: Int,
		val footerTop: Int,
	) {
		val innerLeft: Int get() = left + WaypointScreenUi.CONTROL_INSET
		val innerRight: Int get() = right - WaypointScreenUi.CONTROL_INSET
		val listTop: Int get() = paneTop + WaypointScreenUi.PANE_CAPTION_HEIGHT
		val listBottom: Int get() = paneBottom - 1
		val rowLeft: Int get() = innerLeft + 1
		val rowRight: Int get() = innerRight - WaypointScreenUi.SCROLLBAR_GUTTER
	}

	private companion object {
		const val MAX_PANEL_WIDTH = 680
		const val MAX_PANEL_HEIGHT = 520
		const val ROW_HEIGHT = WaypointScreenUi.LIST_ROW_HEIGHT
		const val GRID_LABEL_Y = 6
		val GRID_LABELS = listOf("Import", "Import options", "Export")
	}
}
