package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.BlockHitResult
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt
import org.lwjgl.glfw.GLFW

class WaypointScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Waypoints Config")) {
	private sealed interface ListEntry {
		data class Group(val groupIndex: Int) : ListEntry
		data class Waypoint(val groupIndex: Int, val waypointIndex: Int) : ListEntry
	}

	private val profileId: UUID = Minecraft.getInstance().user.profileId
	private val initial = mod.config().copy()
	private val working = initial.copy()
	private val groups: MutableList<XclipsenWaypointGroup> get() = working.waypointGroups
	private val islands = WaypointFeature.selectableIslands()
	private val expandedGroups = mutableSetOf<XclipsenWaypointGroup>()
	private val cachedEntries = ArrayList<ListEntry>()
	private var selectedIsland = preferredIsland()
	private var selectedGroupIndex = -1
	private var selectedWaypointIndex = -1
	private var listScroll = 0
	private var dirty = false
	private var status = ""
	private val islandDropdown = XclipsenDropdownPopup(
		values = islands,
		label = WaypointFeature::islandDisplayName,
		selectedValue = { selectedIsland },
		onSelected = ::selectIsland,
	)

	private lateinit var islandButton: Button
	private lateinit var moduleButton: Button
	private lateinit var newGroupButton: Button
	private lateinit var newWaypointButton: Button
	private lateinit var editButton: Button
	private lateinit var deleteButton: Button
	private lateinit var upButton: Button
	private lateinit var downButton: Button
	private lateinit var shareButton: Button
	private lateinit var optionsButton: Button
	private lateinit var doneButton: Button
	private lateinit var cancelButton: Button

	init {
		selectFirstGroup()
		rebuildEntries()
	}

	override fun init() {
		super.init()
		islandButton = button("") {
			islandDropdown.toggle()
			updateButtons()
		}
		moduleButton = button("") {
			working.waypointsModuleEnabled = !working.waypointsModuleEnabled
			markDirty()
		}
		newGroupButton = button("New Group") { createGroup() }
		newWaypointButton = button("New Waypoint") { createWaypoint() }
		editButton = button("Edit") { editSelection() }
		deleteButton = button("Delete") { deleteSelection() }
		upButton = button("Up") { moveWaypoint(-1) }
		downButton = button("Down") { moveWaypoint(1) }
		shareButton = button("Import/Export") { minecraft.setScreen(WaypointShareScreen(this, mod, selectedIsland)) }
		optionsButton = button("Options") { minecraft.setScreen(WaypointOptionsScreen(this, working) { markDirty() }) }
		doneButton = button("Done") { saveAndClose() }
		cancelButton = button("Cancel") { requestClose() }
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		requestClose()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		val bounds = bounds()
		context.fill(bounds.left, bounds.top, bounds.right, bounds.bottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(bounds.left, bounds.top, bounds.right, bounds.top + 2, XclipsenUiTokens.ACCENT)
		context.text(font, "WAYPOINTS CONFIG", bounds.left + 10, bounds.top + 10, XclipsenUiTokens.TEXT_WHITE, true)
		if (!working.waypointsModuleEnabled) {
			context.text(font, "Waypoints are currently disabled.", bounds.left + 10, bounds.listTop - 13, XclipsenUiTokens.TEXT_ERROR, false)
		} else {
			context.text(font, "Select a row; click its square to toggle visibility.", bounds.left + 10, bounds.listTop - 13, XclipsenUiTokens.TEXT_MUTED, false)
		}
		drawEntries(context, bounds, mouseX, mouseY)
		if (status.isNotBlank()) {
			context.text(
				font,
				status,
				bounds.left + 10,
				bounds.footerTop - 12,
				if (status.startsWith("Failed") || status.startsWith("Select") || status.startsWith("Profile")) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED,
				false,
			)
		}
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
		val slot = (mouseY - bounds.listTop) / ROW_HEIGHT
		val entry = cachedEntries.getOrNull(listScroll + slot) ?: return false
		when (entry) {
			is ListEntry.Group -> selectGroup(entry, mouseX, bounds)
			is ListEntry.Waypoint -> selectWaypoint(entry, mouseX, bounds, doubled)
		}
		updateButtons()
		return true
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val bounds = bounds()
		if (islandDropdown.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount, islandButtonBounds(bounds), screenBounds())) return true
		if (mouseX.toInt() in bounds.left until bounds.right && mouseY.toInt() in bounds.listTop until bounds.listBottom) {
			val maxScroll = (cachedEntries.size - visibleRowCount(bounds)).coerceAtLeast(0)
			listScroll = (listScroll - verticalAmount.toInt()).coerceIn(0, maxScroll)
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (islandDropdown.keyPressed(input)) {
			updateButtons()
			return true
		}
		if (input.key() == GLFW.GLFW_KEY_UP && selectedWaypoint() != null) {
			moveWaypoint(-1)
			return true
		}
		if (input.key() == GLFW.GLFW_KEY_DOWN && selectedWaypoint() != null) {
			moveWaypoint(1)
			return true
		}
		return super.keyPressed(input)
	}

	private fun selectGroup(entry: ListEntry.Group, mouseX: Int, bounds: Layout) {
		val group = groups[entry.groupIndex]
		if (mouseX in checkboxLeft(bounds, entry) until checkboxLeft(bounds, entry) + CHECKBOX_SIZE) {
			val enable = group.waypoints.isEmpty() || !group.waypoints.all(XclipsenWaypoint::enabled)
			group.waypoints.forEach { it.enabled = enable }
			markDirty(rebuild = false)
		} else {
			selectedGroupIndex = entry.groupIndex
			selectedWaypointIndex = -1
			if (!expandedGroups.add(group)) expandedGroups.remove(group)
			rebuildEntries()
		}
	}

	private fun selectWaypoint(entry: ListEntry.Waypoint, mouseX: Int, bounds: Layout, doubled: Boolean) {
		val waypoint = groups[entry.groupIndex].waypoints[entry.waypointIndex]
		if (mouseX in checkboxLeft(bounds, entry) until checkboxLeft(bounds, entry) + CHECKBOX_SIZE) {
			waypoint.enabled = !waypoint.enabled
			markDirty(rebuild = false)
		} else {
			selectedGroupIndex = entry.groupIndex
			selectedWaypointIndex = entry.waypointIndex
			if (doubled) editSelection()
		}
	}

	private fun drawEntries(context: GuiGraphicsExtractor, bounds: Layout, mouseX: Int, mouseY: Int) {
		val visibleRows = visibleRowCount(bounds)
		listScroll = listScroll.coerceIn(0, (cachedEntries.size - visibleRows).coerceAtLeast(0))
		context.enableScissor(bounds.left + 6, bounds.listTop, bounds.right - 6, bounds.listBottom)
		for (slot in 0 until visibleRows + 1) {
			val entry = cachedEntries.getOrNull(listScroll + slot) ?: break
			val top = bounds.listTop + slot * ROW_HEIGHT
			val hovered = mouseX in bounds.left + 8 until bounds.right - 8 && mouseY in top until top + ROW_HEIGHT - 2
			val selected = when (entry) {
				is ListEntry.Group -> entry.groupIndex == selectedGroupIndex && selectedWaypointIndex < 0
				is ListEntry.Waypoint -> entry.groupIndex == selectedGroupIndex && entry.waypointIndex == selectedWaypointIndex
			}
			context.fill(bounds.left + 8, top, bounds.right - 8, top + ROW_HEIGHT - 2, if (selected) XclipsenUiTokens.SURFACE_SELECTED else XclipsenUiTokens.SURFACE_SETTING)
			if (hovered) context.fill(bounds.left + 8, top, bounds.right - 8, top + ROW_HEIGHT - 2, XclipsenUiTokens.SURFACE_HOVER)
			when (entry) {
				is ListEntry.Group -> drawGroupEntry(context, bounds, top, entry)
				is ListEntry.Waypoint -> drawWaypointEntry(context, bounds, top, entry)
			}
		}
		context.disableScissor()
		if (cachedEntries.isEmpty()) {
			context.text(font, "No waypoint groups saved for this island.", bounds.left + 12, bounds.listTop + 9, XclipsenUiTokens.TEXT_DISABLED, false)
		}
	}

	private fun drawGroupEntry(context: GuiGraphicsExtractor, bounds: Layout, top: Int, entry: ListEntry.Group) {
		val group = groups[entry.groupIndex]
		val enabledCount = group.waypoints.count(XclipsenWaypoint::enabled)
		val checked = group.waypoints.isNotEmpty() && enabledCount == group.waypoints.size
		val partial = enabledCount > 0 && !checked
		context.text(font, if (group in expandedGroups) "▼" else "▶", bounds.left + 13, top + 7, XclipsenUiTokens.TEXT_MUTED, false)
		drawCheckbox(context, checkboxLeft(bounds, entry), top + 5, checked, partial)
		context.text(font, group.name, bounds.left + 47, top + 7, XclipsenUiTokens.TEXT_PRIMARY, false)
		val type = XclipsenWaypointType.from(group.waypointType).displayName
		val summary = "${if (group.ordered) "ORDERED" else "NORMAL"}  $type  $enabledCount/${group.waypoints.size}"
		context.text(font, summary, bounds.right - 16 - font.width(summary), top + 7, XclipsenUiTokens.TEXT_MUTED, false)
	}

	private fun drawWaypointEntry(context: GuiGraphicsExtractor, bounds: Layout, top: Int, entry: ListEntry.Waypoint) {
		val waypoint = groups[entry.groupIndex].waypoints[entry.waypointIndex]
		drawCheckbox(context, checkboxLeft(bounds, entry), top + 5, waypoint.enabled, false)
		context.text(font, waypoint.name.ifEmpty { "(unnamed)" }, bounds.left + 63, top + 7, if (waypoint.enabled) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_DISABLED, false)
		val swatch = ClientColor.parseRgb(waypoint.colorHex)?.let { ClientColor.argb(it, (waypoint.alpha * 255f).roundToInt()) } ?: XclipsenUiTokens.ACCENT
		context.fill(bounds.right - 21, top + 6, bounds.right - 12, top + 15, swatch)
		val coordinates = "${waypoint.x}, ${waypoint.y}, ${waypoint.z}"
		context.text(font, coordinates, bounds.right - 29 - font.width(coordinates), top + 7, XclipsenUiTokens.TEXT_MUTED, false)
	}

	private fun drawCheckbox(context: GuiGraphicsExtractor, left: Int, top: Int, checked: Boolean, partial: Boolean) {
		context.fill(left, top, left + CHECKBOX_SIZE, top + CHECKBOX_SIZE, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left + 1, top + 1, left + CHECKBOX_SIZE - 1, top + CHECKBOX_SIZE - 1, XclipsenUiTokens.SURFACE_INPUT)
		if (checked || partial) {
			val inset = if (partial) 4 else 3
			context.fill(left + inset, top + inset, left + CHECKBOX_SIZE - inset, top + CHECKBOX_SIZE - inset, XclipsenUiTokens.ACCENT)
		}
	}

	private fun createGroup() {
		if (groups.size >= WaypointFeature.MAX_GROUPS) {
			status = "Failed: the waypoint group limit has been reached."
			return
		}
		val group = XclipsenWaypointGroup().also {
			it.name = "New Group"
			it.island = selectedIsland.name
			it.waypointType = XclipsenWaypointType.from(working.waypointDefaultType).serializedName
		}
		val insertAfter = selectedGroupIndex.takeIf { it in groups.indices && groups[it].island == selectedIsland.name }
		val index = if (insertAfter == null) groups.size else insertAfter + 1
		groups.add(index, group)
		expandedGroups += group
		selectedGroupIndex = index
		selectedWaypointIndex = -1
		markDirty()
	}

	private fun createWaypoint() {
		var groupIndex = selectedGroupIndex.takeIf { it in groups.indices && groups[it].island == selectedIsland.name }
		if (groupIndex == null) {
			createGroup()
			groupIndex = selectedGroupIndex.takeIf { it in groups.indices } ?: return
		}
		val group = groups[groupIndex]
		if (group.waypoints.size >= WaypointFeature.MAX_WAYPOINTS_PER_GROUP || groups.sumOf { it.waypoints.size } >= WaypointFeature.MAX_WAYPOINTS) {
			status = "Failed: the waypoint limit has been reached."
			return
		}
		val pos = (minecraft.hitResult as? BlockHitResult)?.blockPos ?: minecraft.player?.blockPosition()
		val waypoint = XclipsenWaypoint().also {
			it.x = pos?.x ?: 0
			it.y = pos?.y ?: 0
			it.z = pos?.z ?: 0
			it.name = "Waypoint ${group.waypoints.size + 1}"
		}
		minecraft.setScreen(WaypointEditScreen(this, waypoint, creating = true) { edited ->
			group.waypoints += edited
			expandedGroups += group
			selectedGroupIndex = groups.indexOf(group)
			selectedWaypointIndex = group.waypoints.lastIndex
			markDirty()
		})
	}

	private fun editSelection() {
		val group = groups.getOrNull(selectedGroupIndex) ?: run {
			status = "Select a group or waypoint first."
			return
		}
		val waypoint = selectedWaypoint()
		if (waypoint == null) {
			minecraft.setScreen(WaypointGroupEditScreen(this, group) { edited ->
				val index = groups.indexOf(group)
				if (index >= 0) {
					groups[index] = edited
					if (expandedGroups.remove(group)) expandedGroups += edited
					selectedGroupIndex = index
					selectedWaypointIndex = -1
					markDirty()
				}
			})
		} else {
			val waypointIndex = selectedWaypointIndex
			minecraft.setScreen(WaypointEditScreen(this, waypoint, creating = false) { edited ->
				if (waypointIndex in group.waypoints.indices) group.waypoints[waypointIndex] = edited
				selectedWaypointIndex = waypointIndex
				markDirty()
			})
		}
	}

	private fun deleteSelection() {
		val group = groups.getOrNull(selectedGroupIndex) ?: return
		if (selectedWaypointIndex in group.waypoints.indices) {
			group.waypoints.removeAt(selectedWaypointIndex)
			selectedWaypointIndex = -1
		} else {
			expandedGroups.remove(group)
			groups.removeAt(selectedGroupIndex)
			selectedGroupIndex = -1
		}
		markDirty()
	}

	private fun moveWaypoint(direction: Int) {
		val group = groups.getOrNull(selectedGroupIndex) ?: return
		val oldIndex = selectedWaypointIndex
		if (oldIndex !in group.waypoints.indices) return
		val newIndex = (oldIndex + direction).coerceIn(0, group.waypoints.lastIndex)
		if (newIndex == oldIndex) return
		val waypoint = group.waypoints.removeAt(oldIndex)
		group.waypoints.add(newIndex, waypoint)
		selectedWaypointIndex = newIndex
		markDirty()
	}

	fun applyImportedGroups(imported: List<XclipsenWaypointGroup>, overrideIsland: IslandType?, sortWaypoints: Boolean): WaypointFeature.AppendResult {
		val result = WaypointFeature.appendImportedGroups(groups, imported, overrideIsland, sortWaypoints)
		if (result.groupsAdded > 0) {
			markDirty()
			status = "Imported ${result.waypointsAdded} waypoints in ${result.groupsAdded} groups${if (result.waypointsSkipped > 0) "; ${result.waypointsSkipped} skipped" else ""}."
		}
		return result
	}

	fun groupsForSharing(): MutableList<XclipsenWaypointGroup> = groups

	fun selectedIsland(): IslandType = selectedIsland

	private fun saveAndClose() {
		if (Minecraft.getInstance().user.profileId != profileId) {
			status = "Profile changed; reopen Waypoints before saving."
			return
		}
		working.waypointFormatVersion = BridgeConfigManager.WAYPOINT_FORMAT_VERSION
		working.waypointGroups = WaypointFeature.normalizeGroups(groups)
		try {
			mod.saveAndApplyConfig(working.copy())
			(parent as? XclipsenConfigScreen)?.refreshAfterExternalConfigChange()
			minecraft.setScreen(parent)
		} catch (_: IOException) {
			status = "Failed to save waypoint settings."
		}
	}

	private fun requestClose() {
		if (!dirty) {
			minecraft.setScreen(parent)
			return
		}
		minecraft.setScreen(
			ConfirmScreen(
				{ discard -> minecraft.setScreen(if (discard) parent else this) },
				Component.literal("Discard waypoint changes?"),
				Component.literal("Unsaved waypoint changes will be lost."),
				Component.literal("Discard"),
				CommonComponents.GUI_CANCEL,
			),
		)
	}

	private fun markDirty(rebuild: Boolean = true) {
		dirty = hasUnsavedChanges()
		status = if (dirty) "Unsaved changes" else ""
		if (rebuild) rebuildEntries()
		updateButtonsIfReady()
	}

	private fun hasUnsavedChanges(): Boolean =
		working.waypointsModuleEnabled != initial.waypointsModuleEnabled ||
			working.waypointDefaultType != initial.waypointDefaultType ||
			working.waypointRenderLine != initial.waypointRenderLine ||
			working.waypointLineColorHex != initial.waypointLineColorHex ||
			working.waypointLineAlpha != initial.waypointLineAlpha ||
			working.waypointLineWidth != initial.waypointLineWidth ||
			working.waypointAllowSkipping != initial.waypointAllowSkipping ||
			working.waypointAllowGoingBackwards != initial.waypointAllowGoingBackwards ||
			working.waypointActivationRadius != initial.waypointActivationRadius ||
			working.waypointChatEnabled != initial.waypointChatEnabled ||
			!sameGroups(working.waypointGroups, initial.waypointGroups)

	private fun sameGroups(first: List<XclipsenWaypointGroup>, second: List<XclipsenWaypointGroup>): Boolean {
		if (first.size != second.size) return false
		return first.indices.all { index ->
			val left = first[index]
			val right = second[index]
			left.name == right.name &&
				left.island == right.island &&
				left.ordered == right.ordered &&
				left.renderThroughWalls == right.renderThroughWalls &&
				left.waypointType == right.waypointType &&
				left.waypoints.size == right.waypoints.size &&
				left.waypoints.indices.all { waypointIndex ->
					val leftWaypoint = left.waypoints[waypointIndex]
					val rightWaypoint = right.waypoints[waypointIndex]
					leftWaypoint.x == rightWaypoint.x &&
						leftWaypoint.y == rightWaypoint.y &&
						leftWaypoint.z == rightWaypoint.z &&
						leftWaypoint.name == rightWaypoint.name &&
						leftWaypoint.colorHex == rightWaypoint.colorHex &&
						leftWaypoint.alpha == rightWaypoint.alpha &&
						leftWaypoint.enabled == rightWaypoint.enabled
				}
		}
	}

	private fun rebuildEntries() {
		cachedEntries.clear()
		for ((groupIndex, group) in groups.withIndex()) {
			if (group.island != selectedIsland.name) continue
			cachedEntries += ListEntry.Group(groupIndex)
			if (group in expandedGroups) {
				for (waypointIndex in group.waypoints.indices) cachedEntries += ListEntry.Waypoint(groupIndex, waypointIndex)
			}
		}
		val maxScroll = (cachedEntries.size - visibleRowCount(bounds())).coerceAtLeast(0)
		listScroll = listScroll.coerceIn(0, maxScroll)
	}

	private fun selectFirstGroup() {
		selectedGroupIndex = groups.indexOfFirst { it.island == selectedIsland.name }
		selectedWaypointIndex = -1
		groups.getOrNull(selectedGroupIndex)?.let(expandedGroups::add)
	}

	private fun selectIsland(island: IslandType) {
		if (selectedIsland == island) return
		selectedIsland = island
		listScroll = 0
		status = ""
		selectFirstGroup()
		rebuildEntries()
		updateButtons()
	}

	private fun preferredIsland(): IslandType {
		val current = LocationTracker.currentIsland
		if (current in islands) return current
		return groups.firstNotNullOfOrNull { WaypointFeature.parseIsland(it.island) } ?: IslandType.HUB
	}

	private fun selectedWaypoint(): XclipsenWaypoint? = groups.getOrNull(selectedGroupIndex)?.waypoints?.getOrNull(selectedWaypointIndex)

	private fun checkboxLeft(bounds: Layout, entry: ListEntry): Int = bounds.left + when (entry) {
		is ListEntry.Group -> 29
		is ListEntry.Waypoint -> 45
	}

	private fun button(label: String, press: () -> Unit): Button = addRenderableWidget(
		Button.builder(Component.literal(label)) { press() }.bounds(0, 0, 20, XclipsenUiTokens.CONTROL_HEIGHT).build(),
	)

	private fun layoutWidgets() {
		val bounds = bounds()
		islandButtonBounds(bounds).let { islandButton.setRectangle(it.right - it.left, it.bottom - it.top, it.left, it.top) }
		moduleButton.setRectangle(108, XclipsenUiTokens.CONTROL_HEIGHT, bounds.right - 118, bounds.controlsTop)
		val gap = 4
		val firstRowY = bounds.footerTop
		val secondRowY = bounds.footerTop + XclipsenUiTokens.CONTROL_HEIGHT + gap
		val innerWidth = bounds.right - bounds.left - 20
		val firstWidth = ((innerWidth - gap * 5) / 6).coerceAtLeast(1)
		listOf(newGroupButton, newWaypointButton, editButton, deleteButton, upButton, downButton).forEachIndexed { index, button ->
			button.setRectangle(firstWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10 + index * (firstWidth + gap), firstRowY)
		}
		val secondWidth = ((innerWidth - gap * 3) / 4).coerceAtLeast(1)
		listOf(shareButton, optionsButton, doneButton, cancelButton).forEachIndexed { index, button ->
			button.setRectangle(secondWidth, XclipsenUiTokens.CONTROL_HEIGHT, bounds.left + 10 + index * (secondWidth + gap), secondRowY)
		}
		updateButtons()
	}

	private fun updateButtonsIfReady() {
		if (::editButton.isInitialized) updateButtons()
	}

	private fun updateButtons() {
		islandButton.message = Component.literal("Island: ${WaypointFeature.islandDisplayName(selectedIsland)} ${if (islandDropdown.isOpen) "▲" else "▼"}")
		moduleButton.message = Component.literal("Module: ${if (working.waypointsModuleEnabled) "On" else "Off"}")
		val groupSelected = selectedGroupIndex in groups.indices
		val waypoint = selectedWaypoint()
		editButton.active = groupSelected
		deleteButton.active = groupSelected
		newWaypointButton.active = groups.size < WaypointFeature.MAX_GROUPS && groups.sumOf { it.waypoints.size } < WaypointFeature.MAX_WAYPOINTS
		newGroupButton.active = groups.size < WaypointFeature.MAX_GROUPS
		upButton.active = waypoint != null && selectedWaypointIndex > 0
		downButton.active = waypoint != null && selectedWaypointIndex < (groups.getOrNull(selectedGroupIndex)?.waypoints?.lastIndex ?: -1)
	}

	private fun visibleRowCount(bounds: Layout): Int = ((bounds.listBottom - bounds.listTop) / ROW_HEIGHT).coerceAtLeast(1)

	private fun islandButtonBounds(bounds: Layout) = XclipsenPickerBounds(
		bounds.left + 10,
		bounds.controlsTop,
		(bounds.right - 124).coerceAtLeast(bounds.left + 11),
		bounds.controlsTop + XclipsenUiTokens.CONTROL_HEIGHT,
	)

	private fun screenBounds() = XclipsenPickerBounds(0, 0, width, height)

	private fun bounds(): Layout {
		val margin = XclipsenUiTokens.SCREEN_MARGIN.coerceAtMost((width / 20).coerceAtLeast(2))
		val panelWidth = (width - margin * 2).coerceAtLeast(1).coerceAtMost(MAX_PANEL_WIDTH)
		val panelHeight = (height - margin * 2).coerceAtLeast(1).coerceAtMost(MAX_PANEL_HEIGHT)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		val right = left + panelWidth
		val bottom = top + panelHeight
		val controlsTop = top + 28
		val footerTop = bottom - (XclipsenUiTokens.CONTROL_HEIGHT * 2 + 8)
		return Layout(left, top, right, bottom, controlsTop, controlsTop + 38, (footerTop - 20).coerceAtLeast(controlsTop + 39), footerTop)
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
		const val MAX_PANEL_WIDTH = 720
		const val MAX_PANEL_HEIGHT = 500
		const val ROW_HEIGHT = 24
		const val CHECKBOX_SIZE = 12
	}
}
