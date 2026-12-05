package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.BlockHitResult
import java.io.IOException
import java.util.UUID
import com.mojang.blaze3d.platform.InputConstants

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
	private var islandSummary = ""
	private val islandDropdown = XclipsenDropdownPopup(
		values = islands,
		label = WaypointFeature::islandDisplayName,
		selectedValue = { selectedIsland },
		onSelected = ::selectIsland,
	)

	private lateinit var islandButton: XclipsenChipButton
	private lateinit var shareButton: XclipsenChipButton
	private lateinit var optionsButton: XclipsenChipButton
	private lateinit var moduleToggle: XclipsenToggleButton
	private lateinit var newGroupButton: XclipsenChipButton
	private lateinit var newWaypointButton: XclipsenChipButton
	private lateinit var editButton: XclipsenChipButton
	private lateinit var deleteButton: XclipsenChipButton
	private lateinit var upButton: XclipsenChipButton
	private lateinit var downButton: XclipsenChipButton
	private lateinit var cancelButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton

	init {
		selectFirstGroup()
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
		shareButton = button("Import/Export", tooltip = "Share the waypoints of this island through the clipboard.") {
			minecraft.gui.setScreen(WaypointShareScreen(this, mod, selectedIsland))
		}
		optionsButton = button("Options", tooltip = "Default type, route line, ordered group, and chat settings.") {
			minecraft.gui.setScreen(WaypointOptionsScreen(this, working) { markDirty() })
		}
		moduleToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ "Module" },
				{ working.waypointsModuleEnabled },
				{ enabled ->
					working.waypointsModuleEnabled = enabled
					markDirty()
				},
				"Turn the Waypoints module on or off.",
			),
		)
		newGroupButton = button("New Group") { createGroup() }
		newWaypointButton = button("New Waypoint", tooltip = "Add a waypoint at the block you are looking at.") { createWaypoint() }
		editButton = button("Edit", tooltip = "Edit the selected group or waypoint. Double-click a waypoint to edit it.") { editSelection() }
		deleteButton = button("Delete", XclipsenChipButton.Style.DANGER, "Delete the selected group or waypoint.") { deleteSelection() }
		upButton = button("↑", tooltip = "Move the selected waypoint up (Up arrow key).") { moveWaypoint(-1) }
		downButton = button("↓", tooltip = "Move the selected waypoint down (Down arrow key).") { moveWaypoint(1) }
		cancelButton = button("Cancel") { requestClose() }
		doneButton = button("Done", XclipsenChipButton.Style.PRIMARY, "Save and apply the waypoint settings.") { saveAndClose() }
		layoutWidgets()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		requestClose()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val bounds = bounds()
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		XclipsenScreenChrome.drawWindow(context, font, bounds.left, bounds.top, bounds.right, bounds.bottom, title.string, islandSummary)
		XclipsenScreenChrome.drawPane(context, font, bounds.innerLeft, bounds.paneTop, bounds.innerRight, bounds.paneBottom, LIST_CAPTION)
		val hintLeft = bounds.innerLeft + WaypointScreenUi.PANE_TEXT_INSET + font.width(LIST_CAPTION) + XclipsenUiTokens.SPACING_LG
		val hintRight = bounds.innerRight - WaypointScreenUi.PANE_TEXT_INSET
		val hint = XclipsenControlRenderer.trimToWidth(
			font,
			if (working.waypointsModuleEnabled) "Select a row; click its square to toggle visibility." else "Waypoints are currently disabled.",
			hintRight - hintLeft,
		)
		context.text(
			font,
			hint,
			hintRight - font.width(hint),
			bounds.paneTop + WaypointScreenUi.PANE_CAPTION_Y,
			if (working.waypointsModuleEnabled) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_ERROR,
			false,
		)
		drawEntries(context, bounds, mouseX, mouseY)
		XclipsenScreenChrome.drawFooterDivider(context, bounds.left, bounds.right, bounds.footerTop)
		val statusLeft = bounds.left + WaypointScreenUi.TEXT_INSET
		XclipsenScreenChrome.drawStatus(
			context,
			font,
			status,
			statusLeft,
			WaypointScreenUi.statusY(font, bounds.bottom),
			cancelButton.x - statusLeft - WaypointScreenUi.GAP,
			status.startsWith("Failed") || status.startsWith("Select") || status.startsWith("Profile"),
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
		if (islandDropdown.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount, islandButtonBounds(), screenBounds())) return true
		if (mouseX.toInt() in bounds.innerLeft until bounds.innerRight && mouseY.toInt() in bounds.listTop until bounds.listBottom) {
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
		if (input.key() == InputConstants.KEY_UP && selectedWaypoint() != null) {
			moveWaypoint(-1)
			return true
		}
		if (input.key() == InputConstants.KEY_DOWN && selectedWaypoint() != null) {
			moveWaypoint(1)
			return true
		}
		return super.keyPressed(input)
	}

	private fun selectGroup(entry: ListEntry.Group, mouseX: Int, bounds: Layout) {
		val group = groups[entry.groupIndex]
		if (mouseX in checkboxLeft(bounds, entry) until checkboxLeft(bounds, entry) + WaypointScreenUi.CHECKBOX_SIZE) {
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
		if (mouseX in checkboxLeft(bounds, entry) until checkboxLeft(bounds, entry) + WaypointScreenUi.CHECKBOX_SIZE) {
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
		val maxScroll = (cachedEntries.size - visibleRows).coerceAtLeast(0)
		listScroll = listScroll.coerceIn(0, maxScroll)
		if (cachedEntries.isEmpty()) {
			context.centeredText(
				font,
				"No waypoint groups saved for this island.",
				(bounds.innerLeft + bounds.innerRight) / 2,
				(bounds.listTop + bounds.listBottom - font.lineHeight) / 2,
				XclipsenUiTokens.TEXT_MUTED,
			)
			return
		}
		val mouseInList = mouseY in bounds.listTop until bounds.listBottom
		context.enableScissor(bounds.innerLeft + 1, bounds.listTop, bounds.innerRight - 1, bounds.listBottom)
		for (slot in 0 until visibleRows + 1) {
			val entry = cachedEntries.getOrNull(listScroll + slot) ?: break
			val top = bounds.listTop + slot * ROW_HEIGHT
			val rowHovered = mouseInList && mouseX in bounds.rowLeft until bounds.rowRight && mouseY in top until top + ROW_HEIGHT
			val selected = when (entry) {
				is ListEntry.Group -> entry.groupIndex == selectedGroupIndex && selectedWaypointIndex < 0
				is ListEntry.Waypoint -> entry.groupIndex == selectedGroupIndex && entry.waypointIndex == selectedWaypointIndex
			}
			XclipsenScreenChrome.drawRow(context, bounds.rowLeft, top, bounds.rowRight, top + ROW_HEIGHT, selected, rowHovered)
			val checkboxLeft = checkboxLeft(bounds, entry)
			val checkboxHovered = rowHovered && mouseX in checkboxLeft until checkboxLeft + WaypointScreenUi.CHECKBOX_SIZE
			when (entry) {
				is ListEntry.Group -> drawGroupEntry(context, bounds, top, entry, checkboxHovered)
				is ListEntry.Waypoint -> drawWaypointEntry(context, bounds, top, entry, checkboxHovered)
			}
		}
		context.disableScissor()
		WaypointScreenUi.drawScrollbar(context, bounds.innerRight - 5, bounds.listTop, bounds.listBottom, listScroll, maxScroll, visibleRows, cachedEntries.size)
	}

	private fun drawGroupEntry(context: GuiGraphicsExtractor, bounds: Layout, top: Int, entry: ListEntry.Group, checkboxHovered: Boolean) {
		val group = groups[entry.groupIndex]
		val enabledCount = group.waypoints.count(XclipsenWaypoint::enabled)
		val checked = group.waypoints.isNotEmpty() && enabledCount == group.waypoints.size
		val partial = enabledCount > 0 && !checked
		val textY = top + WaypointScreenUi.ROW_TEXT_Y
		context.text(font, if (group in expandedGroups) "▼" else "▶", bounds.rowLeft + WaypointScreenUi.ARROW_X, textY, XclipsenUiTokens.TEXT_MUTED, false)
		WaypointScreenUi.drawCheckbox(context, checkboxLeft(bounds, entry), top + WaypointScreenUi.ROW_CHECKBOX_Y, checked, partial, checkboxHovered)
		val type = XclipsenWaypointType.from(group.waypointType).displayName
		val summary = "${if (group.ordered) "Ordered" else "Normal"} · $type · $enabledCount/${group.waypoints.size}"
		val summaryLeft = bounds.rowRight - WaypointScreenUi.ROW_END_INSET - font.width(summary)
		val nameLeft = bounds.rowLeft + WaypointScreenUi.GROUP_TEXT_X
		context.text(font, XclipsenControlRenderer.trimToWidth(font, group.name, summaryLeft - nameLeft - WaypointScreenUi.GAP), nameLeft, textY, XclipsenUiTokens.TEXT_PRIMARY, false)
		context.text(font, summary, summaryLeft, textY, XclipsenUiTokens.TEXT_MUTED, false)
	}

	private fun drawWaypointEntry(context: GuiGraphicsExtractor, bounds: Layout, top: Int, entry: ListEntry.Waypoint, checkboxHovered: Boolean) {
		val waypoint = groups[entry.groupIndex].waypoints[entry.waypointIndex]
		val textY = top + WaypointScreenUi.ROW_TEXT_Y
		WaypointScreenUi.drawCheckbox(context, checkboxLeft(bounds, entry), top + WaypointScreenUi.ROW_CHECKBOX_Y, waypoint.enabled, false, checkboxHovered)
		val swatchLeft = bounds.rowRight - WaypointScreenUi.ROW_END_INSET - SWATCH_SIZE
		XclipsenControlRenderer.drawSwatch(context, swatchLeft, top + (ROW_HEIGHT - SWATCH_SIZE) / 2, SWATCH_SIZE, ClientColor.parseRgb(waypoint.colorHex) ?: XclipsenUiTokens.ACCENT)
		val coordinates = "${waypoint.x}, ${waypoint.y}, ${waypoint.z}"
		val coordinatesLeft = swatchLeft - WaypointScreenUi.GAP - 2 - font.width(coordinates)
		val nameLeft = bounds.rowLeft + WaypointScreenUi.WAYPOINT_TEXT_X
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, waypoint.name.ifEmpty { "(unnamed)" }, coordinatesLeft - nameLeft - WaypointScreenUi.GAP),
			nameLeft,
			textY,
			if (waypoint.enabled) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_DISABLED,
			false,
		)
		context.text(font, coordinates, coordinatesLeft, textY, XclipsenUiTokens.TEXT_MUTED, false)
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
		minecraft.gui.setScreen(WaypointEditScreen(this, waypoint, creating = true) { edited ->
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
			minecraft.gui.setScreen(WaypointGroupEditScreen(this, group) { edited ->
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
			minecraft.gui.setScreen(WaypointEditScreen(this, waypoint, creating = false) { edited ->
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
			mod.saveAndApplyConfig(working.copy().also(DailiesFeature::adoptLiveState))
			(parent as? XclipsenConfigScreen)?.refreshAfterExternalConfigChange()
			minecraft.gui.setScreen(parent)
		} catch (_: IOException) {
			status = "Failed to save waypoint settings."
		}
	}

	private fun requestClose() {
		if (!dirty) {
			minecraft.gui.setScreen(parent)
			return
		}
		minecraft.gui.setScreen(
			ConfirmScreen(
				{ discard -> minecraft.gui.setScreen(if (discard) parent else this) },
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
				left.hideWithinBlocks == right.hideWithinBlocks &&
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
		var groupCount = 0
		var waypointCount = 0
		for ((groupIndex, group) in groups.withIndex()) {
			if (group.island != selectedIsland.name) continue
			groupCount++
			waypointCount += group.waypoints.size
			cachedEntries += ListEntry.Group(groupIndex)
			if (group in expandedGroups) {
				for (waypointIndex in group.waypoints.indices) cachedEntries += ListEntry.Waypoint(groupIndex, waypointIndex)
			}
		}
		islandSummary = "$groupCount group${if (groupCount == 1) "" else "s"} · $waypointCount waypoint${if (waypointCount == 1) "" else "s"}"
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

	private fun checkboxLeft(bounds: Layout, entry: ListEntry): Int = bounds.rowLeft + when (entry) {
		is ListEntry.Group -> WaypointScreenUi.GROUP_CHECKBOX_X
		is ListEntry.Waypoint -> WaypointScreenUi.WAYPOINT_CHECKBOX_X
	}

	private fun button(
		label: String,
		style: XclipsenChipButton.Style = XclipsenChipButton.Style.NORMAL,
		tooltip: String? = null,
		press: () -> Unit,
	): XclipsenChipButton = addRenderableWidget(XclipsenChipButton.text(label, style, tooltip, press))

	private fun layoutWidgets() {
		val bounds = bounds()
		WaypointScreenUi.layoutRow(
			bounds.innerLeft,
			bounds.innerRight,
			bounds.toolbarTop,
			listOf(islandButton to 0, shareButton to SHARE_BUTTON_WIDTH, optionsButton to OPTIONS_BUTTON_WIDTH, moduleToggle to MODULE_TOGGLE_WIDTH),
			MIN_ISLAND_BUTTON_WIDTH,
		)
		WaypointScreenUi.layoutRow(
			bounds.innerLeft,
			bounds.innerRight,
			bounds.actionsTop,
			listOf(newGroupButton to 0, newWaypointButton to 0, editButton to 0, deleteButton to 0, upButton to MOVE_BUTTON_WIDTH, downButton to MOVE_BUTTON_WIDTH),
		)
		XclipsenScreenChrome.layoutFooter(bounds.right, bounds.bottom, cancelButton, doneButton)
		updateButtons()
	}

	private fun updateButtonsIfReady() {
		if (::editButton.isInitialized) updateButtons()
	}

	private fun updateButtons() {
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

	private fun islandButtonBounds() = XclipsenPickerBounds(islandButton.x, islandButton.y, islandButton.right, islandButton.bottom)

	private fun screenBounds() = XclipsenPickerBounds(0, 0, width, height)

	private fun bounds(): Layout {
		val margin = XclipsenUiTokens.SCREEN_MARGIN.coerceAtMost((width / 20).coerceAtLeast(2))
		val panelWidth = (width - margin * 2).coerceAtLeast(1).coerceAtMost(MAX_PANEL_WIDTH)
		val panelHeight = (height - margin * 2).coerceAtLeast(1).coerceAtMost(MAX_PANEL_HEIGHT)
		val left = (width - panelWidth) / 2
		val top = (height - panelHeight) / 2
		val right = left + panelWidth
		val bottom = top + panelHeight
		val toolbarTop = top + XclipsenScreenChrome.HEADER_HEIGHT + XclipsenUiTokens.SPACING_MD
		val footerTop = bottom - XclipsenScreenChrome.FOOTER_HEIGHT
		val actionsTop = footerTop - XclipsenUiTokens.SPACING_SM - XclipsenUiTokens.CONTROL_HEIGHT
		val paneTop = toolbarTop + XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_SM
		val paneBottom = (actionsTop - XclipsenUiTokens.SPACING_SM).coerceAtLeast(paneTop + WaypointScreenUi.PANE_CAPTION_HEIGHT + 2)
		return Layout(left, top, right, bottom, toolbarTop, paneTop, paneBottom, actionsTop, footerTop)
	}

	private data class Layout(
		val left: Int,
		val top: Int,
		val right: Int,
		val bottom: Int,
		val toolbarTop: Int,
		val paneTop: Int,
		val paneBottom: Int,
		val actionsTop: Int,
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
		const val MAX_PANEL_WIDTH = 720
		const val MAX_PANEL_HEIGHT = 500
		const val ROW_HEIGHT = WaypointScreenUi.LIST_ROW_HEIGHT
		const val SWATCH_SIZE = 9
		const val LIST_CAPTION = "GROUPS"
		const val SHARE_BUTTON_WIDTH = 92
		const val OPTIONS_BUTTON_WIDTH = 70
		const val MODULE_TOGGLE_WIDTH = 100
		const val MIN_ISLAND_BUTTON_WIDTH = 90
		const val MOVE_BUTTON_WIDTH = 22
	}
}

/** Layout and drawing helpers shared by the waypoint list and editor screens. */
internal object WaypointScreenUi {
	/** Inset of controls, panes, and lists from the window edge; matches the footer buttons of [XclipsenScreenChrome.layoutFooter]. */
	const val CONTROL_INSET = 8

	/** Inset of free text such as form labels and the footer status; matches the window title. */
	const val TEXT_INSET = XclipsenUiTokens.SPACING_MD
	const val GAP = XclipsenScreenChrome.FOOTER_BUTTON_GAP
	const val ROW_SPACING = XclipsenUiTokens.SPACING_XS
	const val LIST_ROW_HEIGHT = 22
	const val PANE_CAPTION_HEIGHT = 20
	const val PANE_CAPTION_Y = 7
	const val PANE_TEXT_INSET = 8
	const val SCROLLBAR_GUTTER = 7
	const val CHECKBOX_SIZE = 12
	const val ROW_TEXT_Y = (LIST_ROW_HEIGHT - 9) / 2 + 1
	const val ROW_CHECKBOX_Y = (LIST_ROW_HEIGHT - CHECKBOX_SIZE) / 2
	const val ROW_END_INSET = 6
	const val ARROW_X = 5
	const val GROUP_CHECKBOX_X = 21
	const val GROUP_TEXT_X = 39
	const val WAYPOINT_CHECKBOX_X = 37
	const val WAYPOINT_TEXT_X = 55
	private const val MIN_FLEX_WIDTH = 24
	private const val MIN_SCROLLBAR_TRACK = 8

	fun onOff(value: Boolean): String = if (value) "On" else "Off"

	/** Baseline for status text in the footer, vertically centered on the footer buttons. */
	fun statusY(font: Font, bottom: Int): Int =
		XclipsenScreenChrome.footerButtonY(bottom) + (XclipsenUiTokens.CONTROL_HEIGHT - font.lineHeight) / 2 + 1

	/** A list checkbox; [partial] draws a smaller mark for partly enabled groups and [hovered] highlights the frame. */
	fun drawCheckbox(context: GuiGraphicsExtractor, left: Int, top: Int, checked: Boolean, partial: Boolean, hovered: Boolean) {
		context.fill(left, top, left + CHECKBOX_SIZE, top + CHECKBOX_SIZE, if (hovered) XclipsenUiTokens.ACCENT else XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left + 1, top + 1, left + CHECKBOX_SIZE - 1, top + CHECKBOX_SIZE - 1, XclipsenUiTokens.SURFACE_INPUT)
		if (checked || partial) {
			val inset = if (partial) 4 else 3
			context.fill(left + inset, top + inset, left + CHECKBOX_SIZE - inset, top + CHECKBOX_SIZE - inset, XclipsenUiTokens.ACCENT)
		}
	}

	/** Draws the shared scrollbar only when its track is tall enough for the minimum thumb. */
	fun drawScrollbar(context: GuiGraphicsExtractor, x: Int, top: Int, bottom: Int, scroll: Int, maxScroll: Int, visible: Int, total: Int) {
		if (bottom - top < MIN_SCROLLBAR_TRACK) return
		XclipsenScreenChrome.drawScrollbar(context, x, top, bottom, scroll, maxScroll, visible, total)
	}

	/**
	 * Places [widgets] left to right between [left] and [right]. A preferred width of 0 marks a flexible widget that shares the
	 * remaining space; fixed widths shrink proportionally when the row is too narrow to keep [minFlexWidth] for each flexible one.
	 */
	fun layoutRow(left: Int, right: Int, y: Int, widgets: List<Pair<AbstractWidget, Int>>, minFlexWidth: Int = MIN_FLEX_WIDTH) {
		if (widgets.isEmpty()) return
		val available = (right - left - GAP * (widgets.size - 1)).coerceAtLeast(widgets.size)
		val flexCount = widgets.count { it.second <= 0 }
		val fixedTotal = widgets.sumOf { it.second.coerceAtLeast(0) }
		val reserved = minFlexWidth * flexCount
		val scale = if (fixedTotal > 0 && fixedTotal + reserved > available) (available - reserved).coerceAtLeast(0).toDouble() / fixedTotal else 1.0
		val widths = widgets.map { (_, preferred) -> if (preferred > 0) (preferred * scale).toInt().coerceAtLeast(1) else 0 }
		val flexWidth = if (flexCount > 0) ((available - widths.sum()) / flexCount).coerceAtLeast(1) else 0
		var x = left
		widgets.forEachIndexed { index, (widget, preferred) ->
			val width = if (preferred > 0) widths[index] else flexWidth
			widget.setRectangle(width, XclipsenUiTokens.CONTROL_HEIGHT, x, y)
			x += width + GAP
		}
	}
}

/**
 * Label-column form shared by the waypoint editor screens: muted labels on the left, one control row each on the right,
 * scrolled by whole rows when the window is too short to show every row.
 */
internal class WaypointForm(private val labels: List<String>, private val maxWidth: Int, private val maxHeight: Int) {
	data class Frame(
		val left: Int,
		val top: Int,
		val right: Int,
		val bottom: Int,
		val contentTop: Int,
		val contentBottom: Int,
		val inputLeft: Int,
		val inputRight: Int,
	) {
		val inputWidth: Int get() = (inputRight - inputLeft).coerceAtLeast(1)
	}

	var scroll = 0
		private set
	private var labelColumnWidth = -1

	fun frame(font: Font, screenWidth: Int, screenHeight: Int): Frame {
		val panelWidth = (screenWidth - XclipsenUiTokens.SCREEN_MARGIN * 2).coerceAtLeast(1).coerceAtMost(maxWidth)
		val panelHeight = (screenHeight - XclipsenUiTokens.SCREEN_MARGIN * 2).coerceAtLeast(1).coerceAtMost(maxHeight)
		val left = (screenWidth - panelWidth) / 2
		val top = (screenHeight - panelHeight) / 2
		val right = left + panelWidth
		val bottom = top + panelHeight
		val contentTop = top + XclipsenScreenChrome.HEADER_HEIGHT + XclipsenUiTokens.SPACING_MD
		val contentBottom = (bottom - XclipsenScreenChrome.FOOTER_HEIGHT - XclipsenUiTokens.SPACING_SM).coerceAtLeast(contentTop)
		if (labelColumnWidth < 0) {
			labelColumnWidth = WaypointScreenUi.TEXT_INSET + (labels.maxOfOrNull { font.width(it) } ?: 0) + XclipsenUiTokens.SPACING_XL
		}
		val inputRight = right - WaypointScreenUi.CONTROL_INSET
		val inputLeft = (left + labelColumnWidth).coerceAtMost(inputRight - 1)
		return Frame(left, top, right, bottom, contentTop, contentBottom, inputLeft, inputRight)
	}

	fun rowTop(frame: Frame, row: Int): Int = frame.contentTop + row * ROW_GAP - scroll

	/** Places [widget] in the control column of [row] and hides it while the row is scrolled out of view. */
	fun place(frame: Frame, row: Int, widget: AbstractWidget, width: Int = frame.inputWidth) {
		val y = rowTop(frame, row)
		widget.setRectangle(width.coerceAtLeast(1), XclipsenUiTokens.CONTROL_HEIGHT, frame.inputLeft, y)
		widget.visible = y >= frame.contentTop && y + XclipsenUiTokens.CONTROL_HEIGHT <= frame.contentBottom
	}

	/** Places [main] and a fixed-width [side] control, such as a color field with its picker button, in one row. */
	fun placeWithSide(frame: Frame, row: Int, main: AbstractWidget, side: AbstractWidget, sideWidth: Int = SIDE_BUTTON_WIDTH) {
		val clampedSide = sideWidth.coerceAtMost((frame.inputWidth - WaypointScreenUi.GAP - 1).coerceAtLeast(1))
		place(frame, row, main, frame.inputWidth - clampedSide - WaypointScreenUi.GAP)
		side.setRectangle(clampedSide, XclipsenUiTokens.CONTROL_HEIGHT, frame.inputRight - clampedSide, main.y)
		side.visible = main.visible
	}

	fun clampScroll(frame: Frame) {
		scroll = scroll.coerceIn(0, maxScroll(frame))
	}

	/** Scrolls by whole rows while the cursor is over the form; returns false when the cursor is elsewhere. */
	fun mouseScrolled(frame: Frame, mouseX: Double, mouseY: Double, verticalAmount: Double): Boolean {
		if (mouseX.toInt() !in frame.left until frame.right || mouseY.toInt() !in frame.contentTop until frame.contentBottom) return false
		scroll = (scroll - verticalAmount.toInt() * ROW_GAP).coerceIn(0, maxScroll(frame))
		return true
	}

	/** Draws everything below the widgets: backdrop, window, row labels, scrollbar, footer divider, and the error status. */
	fun drawBehindWidgets(
		context: GuiGraphicsExtractor,
		font: Font,
		screenWidth: Int,
		screenHeight: Int,
		frame: Frame,
		title: String,
		subtitle: String?,
		status: String,
		footerLeft: Int,
	) {
		XclipsenScreenChrome.drawBackdrop(context, screenWidth, screenHeight)
		XclipsenScreenChrome.drawWindow(context, font, frame.left, frame.top, frame.right, frame.bottom, title, subtitle)
		val labelLeft = frame.left + WaypointScreenUi.TEXT_INSET
		context.enableScissor(frame.left, frame.contentTop, frame.right, frame.contentBottom)
		for ((index, label) in labels.withIndex()) {
			val y = rowTop(frame, index)
			if (y + XclipsenUiTokens.CONTROL_HEIGHT >= frame.contentTop && y < frame.contentBottom) {
				context.text(
					font,
					XclipsenControlRenderer.trimToWidth(font, label, frame.inputLeft - labelLeft - XclipsenUiTokens.SPACING_XS),
					labelLeft,
					y + LABEL_Y,
					XclipsenUiTokens.TEXT_MUTED,
					false,
				)
			}
		}
		context.disableScissor()
		val viewport = frame.contentBottom - frame.contentTop
		WaypointScreenUi.drawScrollbar(context, frame.right - 6, frame.contentTop, frame.contentBottom, scroll, maxScroll(frame), viewport, contentHeight())
		XclipsenScreenChrome.drawFooterDivider(context, frame.left, frame.right, frame.bottom - XclipsenScreenChrome.FOOTER_HEIGHT)
		XclipsenScreenChrome.drawStatus(
			context,
			font,
			status,
			labelLeft,
			WaypointScreenUi.statusY(font, frame.bottom),
			footerLeft - labelLeft - WaypointScreenUi.GAP,
			true,
		)
	}

	private fun contentHeight(): Int = labels.size * ROW_GAP

	private fun maxScroll(frame: Frame): Int = (contentHeight() - (frame.contentBottom - frame.contentTop)).coerceAtLeast(0)

	companion object {
		const val ROW_GAP = XclipsenUiTokens.CONTROL_HEIGHT + XclipsenUiTokens.SPACING_SM + 1
		const val SIDE_BUTTON_WIDTH = 80
		private const val LABEL_Y = 6
	}
}
