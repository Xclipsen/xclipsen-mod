package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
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
	private var status = "Select waypoints to export, or import from the clipboard."
	private val islandDropdown = XclipsenDropdownPopup(
		values = islands,
		label = WaypointFeature::islandDisplayName,
		selectedValue = { selectedIsland },
		onSelected = ::selectIsland,
	)

	private lateinit var islandButton: Button
	private lateinit var overrideButton: Button
	private lateinit var sortButton: Button
	private lateinit var importSkyblockerButton: Button
	private lateinit var exportSkyblockerButton: Button
	private lateinit var importSkytilsButton: Button
	private lateinit var importSnoopyButton: Button
	private lateinit var doneButton: Button

	init {
		rebuildEntries()
	}

	override fun init() {
		super.init()
		islandButton = button("") {
			islandDropdown.toggle()
			updateButtons()
		}
		overrideButton = button("") { overrideIsland = !overrideIsland; updateButtons() }
		sortButton = button("") { sortWaypoints = !sortWaypoints; updateButtons() }
		importSkyblockerButton = button("Import Skyblocker") { importClipboard(WaypointImportFormat.SKYBLOCKER) }
		exportSkyblockerButton = button("Export Skyblocker") { exportClipboard() }
		importSkytilsButton = button("Import Skytils") { importClipboard(WaypointImportFormat.SKYTILS) }
		importSnoopyButton = button("Import Snoopy") { importClipboard(WaypointImportFormat.SNOOPY) }
		doneButton = button("Done") { onClose() }
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		minecraft.setScreen(parent)
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		val bounds = bounds()
		context.fill(bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(bounds.left, bounds.top, bounds.right, bounds.top + 2, XclipsenUiTokens.ACCENT)
		context.text(font, "SHARE WAYPOINTS", bounds.left + 10, bounds.top + 10, XclipsenUiTokens.TEXT_WHITE, true)
		drawEntries(context, bounds, mouseX, mouseY)
		context.text(
			font,
			status,
			bounds.left + 10,
			bounds.footerTop - 12,
			if (status.startsWith("Failed") || status.startsWith("No valid")) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED,
			false,
		)
		super.extractRenderState(context, mouseX, mouseY, delta)
		islandDropdown.draw(context, font, islandButtonBounds(bounds), screenBounds(), mouseX, mouseY)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (islandDropdown.mouseClicked(click.x().toInt(), click.y().toInt(), islandButtonBounds(bounds()), screenBounds())) {
			updateButtons()
			return true
		}
		if (super.mouseClicked(click, doubled)) return true
		val bounds = bounds()
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		if (mouseX !in bounds.left until bounds.right || mouseY !in bounds.listTop until bounds.listBottom) return false
		val entry = entries.getOrNull(listScroll + (mouseY - bounds.listTop) / ROW_HEIGHT) ?: return false
		when (entry) {
			is ListEntry.Group -> {
				if (mouseX in bounds.left + 29 until bounds.left + 29 + CHECKBOX_SIZE) {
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
		if (islandDropdown.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount, islandButtonBounds(bounds), screenBounds())) return true
		if (mouseX.toInt() in bounds.left until bounds.right && mouseY.toInt() in bounds.listTop until bounds.listBottom) {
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
		context.enableScissor(bounds.left + 6, bounds.listTop, bounds.right - 6, bounds.listBottom)
		for (slot in 0 until visibleRows(bounds) + 1) {
			val entry = entries.getOrNull(listScroll + slot) ?: break
			val top = bounds.listTop + slot * ROW_HEIGHT
			val hovered = mouseX in bounds.left + 8 until bounds.right - 8 && mouseY in top until top + ROW_HEIGHT - 2
			context.fill(bounds.left + 8, top, bounds.right - 8, top + ROW_HEIGHT - 2, if (hovered) XclipsenUiTokens.SURFACE_HOVER else XclipsenUiTokens.SURFACE_SETTING)
			when (entry) {
				is ListEntry.Group -> {
					val enabledCount = entry.group.waypoints.count(selectedWaypoints::contains)
					val checked = entry.group.waypoints.isNotEmpty() && enabledCount == entry.group.waypoints.size
					context.text(font, if (entry.group in expandedGroups) "▼" else "▶", bounds.left + 13, top + 7, XclipsenUiTokens.TEXT_MUTED, false)
					drawCheckbox(context, bounds.left + 29, top + 5, checked, enabledCount > 0 && !checked)
					context.text(font, entry.group.name, bounds.left + 47, top + 7, XclipsenUiTokens.TEXT_PRIMARY, false)
					val count = "$enabledCount/${entry.group.waypoints.size}"
					context.text(font, count, bounds.right - 16 - font.width(count), top + 7, XclipsenUiTokens.TEXT_MUTED, false)
				}
				is ListEntry.Waypoint -> {
					drawCheckbox(context, bounds.left + 45, top + 5, entry.waypoint in selectedWaypoints, false)
					context.text(font, entry.waypoint.name.ifEmpty { "(unnamed)" }, bounds.left + 63, top + 7, XclipsenUiTokens.TEXT_PRIMARY, false)
					val coordinates = "${entry.waypoint.x}, ${entry.waypoint.y}, ${entry.waypoint.z}"
					context.text(font, coordinates, bounds.right - 16 - font.width(coordinates), top + 7, XclipsenUiTokens.TEXT_MUTED, false)
				}
			}
		}
		context.disableScissor()
		if (entries.isEmpty()) context.text(font, "No waypoint groups on this island.", bounds.left + 12, bounds.listTop + 9, XclipsenUiTokens.TEXT_DISABLED, false)
	}

	private fun drawCheckbox(context: GuiGraphicsExtractor, left: Int, top: Int, checked: Boolean, partial: Boolean) {
		context.fill(left, top, left + CHECKBOX_SIZE, top + CHECKBOX_SIZE, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left + 1, top + 1, left + CHECKBOX_SIZE - 1, top + CHECKBOX_SIZE - 1, XclipsenUiTokens.SURFACE_INPUT)
		if (checked || partial) {
			val inset = if (partial) 4 else 3
			context.fill(left + inset, top + inset, left + CHECKBOX_SIZE - inset, top + CHECKBOX_SIZE - inset, XclipsenUiTokens.ACCENT)
		}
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

	private fun button(label: String, press: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { press() }.bounds(0, 0, 120, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val bounds = bounds()
		islandButtonBounds(bounds).let { islandButton.setRectangle(it.right - it.left, it.bottom - it.top, it.left, it.top) }
		val gap = 4
		val innerWidth = (bounds.right - bounds.left - 20).coerceAtLeast(1)
		val optionWidth = ((innerWidth - gap) / 2).coerceAtLeast(1)
		overrideButton.setRectangle(optionWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10, bounds.footerTop)
		sortButton.setRectangle(optionWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10 + optionWidth + gap, bounds.footerTop)
		val importWidth = ((innerWidth - gap) / 2).coerceAtLeast(1)
		val secondY = bounds.footerTop + XclipsenUiTokens.CONTROL_HEIGHT + gap
		importSkyblockerButton.setRectangle(importWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10, secondY)
		exportSkyblockerButton.setRectangle(importWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10 + importWidth + gap, secondY)
		val thirdY = secondY + XclipsenUiTokens.CONTROL_HEIGHT + gap
		importSkytilsButton.setRectangle(importWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10, thirdY)
		importSnoopyButton.setRectangle(importWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10 + importWidth + gap, thirdY)
		doneButton.setRectangle(100, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 110, bounds.bottom - 26)
		updateButtons()
	}

	private fun updateButtons() {
		if (busy) islandDropdown.close()
		islandButton.message = Component.literal("Island: ${WaypointFeature.islandDisplayName(selectedIsland)} ${if (islandDropdown.isOpen) "▲" else "▼"}")
		overrideButton.message = Component.literal("Override location: ${if (overrideIsland) "On" else "Off"}")
		sortButton.message = Component.literal("Sort waypoints: ${if (sortWaypoints) "On" else "Off"}")
		listOf(islandButton, overrideButton, sortButton, importSkyblockerButton, exportSkyblockerButton, importSkytilsButton, importSnoopyButton, doneButton)
			.forEach { it.active = !busy }
	}

	private fun visibleRows(bounds: Layout): Int = ((bounds.listBottom - bounds.listTop) / ROW_HEIGHT).coerceAtLeast(1)

	private fun islandButtonBounds(bounds: Layout) = XclipsenPickerBounds(
		bounds.left + 10,
		bounds.controlsTop,
		bounds.right - 10,
		bounds.controlsTop + XclipsenUiTokens.CONTROL_HEIGHT,
	)

	private fun screenBounds() = XclipsenPickerBounds(0, 0, width, height)

	private fun bounds(): Layout {
		val panelWidth = (width - 20).coerceAtLeast(1).coerceAtMost(680)
		val panelHeight = (height - 20).coerceAtLeast(1).coerceAtMost(520)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		val right = left + panelWidth
		val bottom = top + panelHeight
		val controlsTop = top + 28
		val footerTop = bottom - (XclipsenUiTokens.CONTROL_HEIGHT * 4 + 18)
		return Layout(left, top, right, bottom, controlsTop, controlsTop + 36, (footerTop - 20).coerceAtLeast(controlsTop + 37), footerTop)
	}

	private data class Layout(
		val left: Int,
		val top: Int,
		val right: Int,
		val bottom: Int,
		val controlsTop: Int,
		val listTop: Int,
		val listBottom: Int,
		val footerTop: Int,
	)

	private companion object {
		const val ROW_HEIGHT = 24
		const val CHECKBOX_SIZE = 12
	}
}
