package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import java.io.IOException
import java.util.UUID
import com.mojang.blaze3d.platform.InputConstants

class WaypointScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Waypoints Config")), WaypointMapView.Host {
	private sealed interface ListEntry {
		data class Group(val groupIndex: Int) : ListEntry
		data class Waypoint(val groupIndex: Int, val waypointIndex: Int) : ListEntry
	}

	/** A waypoint row pressed with the left button; becomes a reorder drag once the cursor moves past the threshold. */
	private class RowDrag(val groupIndex: Int, val fromIndex: Int, val pressY: Double) {
		var active = false
		var target = fromIndex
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
	private var showMapWide = true
	private var showMapNarrow = false
	private var rowDrag: RowDrag? = null
	/** Row of the previous left click; Minecraft's double-click flag ignores where the first click was. */
	private var lastClickedEntry: ListEntry? = null
	private val mapView = WaypointMapView(this)
	private val contextMenu = XclipsenContextMenu()
	private val islandDropdown = XclipsenDropdownPopup(
		values = islands,
		label = WaypointFeature::islandDisplayName,
		selectedValue = { selectedIsland },
		onSelected = ::selectIsland,
	)

	private lateinit var islandButton: XclipsenChipButton
	private lateinit var shareButton: XclipsenChipButton
	private lateinit var optionsButton: XclipsenChipButton
	private lateinit var mapToggle: XclipsenToggleButton
	private lateinit var moduleToggle: XclipsenToggleButton
	private lateinit var newGroupButton: XclipsenChipButton
	private lateinit var newWaypointButton: XclipsenChipButton
	private lateinit var editButton: XclipsenChipButton
	private lateinit var deleteButton: XclipsenChipButton
	private lateinit var upButton: XclipsenChipButton
	private lateinit var downButton: XclipsenChipButton
	private lateinit var centerButton: XclipsenChipButton
	private lateinit var cancelButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton
	private lateinit var finishOrderButton: XclipsenChipButton
	private lateinit var cancelOrderButton: XclipsenChipButton
	/** Group whose order is being picked on the map; picking stops when the list no longer holds it at that index. */
	private var orderGroup: XclipsenWaypointGroup? = null
	private var cachedEtherwarpHex: String? = null
	private var mapGroupsCache: List<Pair<Int, XclipsenWaypointGroup>> = emptyList()
	private var cachedEtherwarpRgb = WaypointFeature.DEFAULT_ETHERWARP_RGB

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
					contextMenu.close()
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
		mapToggle = addRenderableWidget(
			XclipsenToggleButton(
				{ "Map" },
				{ mapShown() },
				{ shown ->
					if (sideBySide()) showMapWide = shown else showMapNarrow = shown
					if (!shown) cancelOrderPick("Order picking cancelled: the map was hidden.")
					layoutWidgets()
				},
				"Show the top-down map of this island. In narrow windows it replaces the list.",
			),
		)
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
		editButton = button("Edit", tooltip = "Edit the selected group or waypoint. Double-click or right-click a row for more.") { editSelection() }
		deleteButton = button("Delete", XclipsenChipButton.Style.DANGER, "Delete the selected group or waypoint.") { deleteSelection() }
		upButton = button("↑", tooltip = "Move the selected waypoint up (Up arrow key). Rows can also be dragged.") { moveWaypoint(-1) }
		downButton = button("↓", tooltip = "Move the selected waypoint down (Down arrow key). Rows can also be dragged.") { moveWaypoint(1) }
		centerButton = button("Center", tooltip = "Fit the map to the selected group, or center it on you.") { mapView.centerOnSelection() }
		cancelButton = button("Cancel") { requestClose() }
		doneButton = button("Done", XclipsenChipButton.Style.PRIMARY, "Save and apply the waypoint settings.") { saveAndClose() }
		finishOrderButton = button("Finish order", XclipsenChipButton.Style.PRIMARY, "Apply the clicked order (Enter); points you did not click keep their order behind them.") { finishOrderPick() }
		cancelOrderButton = button("Cancel", tooltip = "Leave the order unchanged (Esc).") { cancelOrderPick("Order picking cancelled.") }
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
		// Hover effects stay off while a popup covers the panes.
		val popupOpen = contextMenu.isOpen || islandDropdown.isOpen
		val paneMouseX = if (popupOpen) Int.MIN_VALUE else mouseX
		val paneMouseY = if (popupOpen) Int.MIN_VALUE else mouseY
		if (bounds.listVisible) {
			XclipsenScreenChrome.drawPane(context, font, bounds.listLeft, bounds.paneTop, bounds.listRight, bounds.paneBottom, LIST_CAPTION)
			drawCaptionHint(
				context,
				bounds.listLeft,
				bounds.listRight,
				bounds.paneTop,
				LIST_CAPTION,
				if (working.waypointsModuleEnabled) "Right-click a row for actions; drag waypoints to reorder." else "Waypoints are currently disabled.",
				!working.waypointsModuleEnabled,
			)
			drawEntries(context, bounds, paneMouseX, paneMouseY)
		}
		if (bounds.mapVisible) {
			XclipsenScreenChrome.drawPane(context, font, bounds.mapLeft, bounds.paneTop, bounds.mapRight, bounds.paneBottom, MAP_CAPTION)
			val mapHint = orderGroup?.let { group ->
				"Click the points in order: ${mapView.pickedOrder.size}/${group.waypoints.size} · right-click: undo · Enter: finish · Esc: cancel"
			} ?: "Wheel: zoom · drag: pan · drag the selected point to move it · right-click: menu"
			drawCaptionHint(context, bounds.mapLeft, bounds.mapRight, bounds.paneTop, MAP_CAPTION, mapHint, false)
			mapView.draw(context, font, mapArea(bounds), paneMouseX, paneMouseY)
		}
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
		super.extractRenderState(context, paneMouseX, paneMouseY, delta)
		context.nextStratum()
		islandDropdown.draw(context, font, islandButtonBounds(), screenBounds(), mouseX, mouseY)
		contextMenu.draw(context, font, screenBounds(), mouseX, mouseY)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		if (contextMenu.isOpen) {
			contextMenu.mouseClicked(mouseX, mouseY)
			updateButtons()
			return true
		}
		if (islandDropdown.mouseClicked(mouseX, mouseY, islandButtonBounds(), screenBounds())) {
			updateButtons()
			return true
		}
		if (super.mouseClicked(click, doubled)) return true
		val bounds = bounds()
		if (bounds.mapVisible && mapView.mouseClicked(click.x(), click.y(), click.button(), doubled)) {
			updateButtons()
			return true
		}
		if (!bounds.listVisible) return false
		if (mouseX !in bounds.listLeft until bounds.listRight || mouseY !in bounds.listTop until bounds.listBottom) return false
		val slot = (mouseY - bounds.listTop) / ROW_HEIGHT
		val entry = cachedEntries.getOrNull(listScroll + slot) ?: return false
		if (click.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
			when (entry) {
				is ListEntry.Group -> {
					selectedGroupIndex = entry.groupIndex
					selectedWaypointIndex = -1
					openGroupMenu(entry.groupIndex, mouseX, mouseY)
				}
				is ListEntry.Waypoint -> {
					selectedGroupIndex = entry.groupIndex
					selectedWaypointIndex = entry.waypointIndex
					openWaypointMenu(entry.groupIndex, entry.waypointIndex, mouseX, mouseY)
				}
			}
			updateButtons()
			return true
		}
		if (click.button() != InputConstants.MOUSE_BUTTON_LEFT) return false
		val repeated = doubled && lastClickedEntry == entry
		lastClickedEntry = entry
		when (entry) {
			is ListEntry.Group -> selectGroup(entry, mouseX, bounds)
			is ListEntry.Waypoint -> selectWaypoint(entry, mouseX, bounds, repeated, click.y())
		}
		updateButtons()
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (contextMenu.isOpen) return true
		if (mapView.mouseDragged(click.x(), click.y(), click.button(), offsetX, offsetY)) return true
		val drag = rowDrag
		if (drag != null && click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			if (!drag.active && kotlin.math.abs(click.y() - drag.pressY) < ROW_DRAG_THRESHOLD) return true
			drag.active = true
			updateRowDrag(drag, click.y())
			return true
		}
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		val drag = rowDrag
		rowDrag = null
		if (drag != null && drag.active) {
			dropRow(drag)
			return true
		}
		if (mapView.mouseReleased(click.button())) {
			updateButtons()
			return true
		}
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (contextMenu.isOpen) {
			contextMenu.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount)
			return true
		}
		val bounds = bounds()
		if (islandDropdown.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount, islandButtonBounds(), screenBounds())) return true
		if (bounds.mapVisible && mapView.mouseScrolled(mouseX, mouseY, verticalAmount)) return true
		if (bounds.listVisible && mouseX.toInt() in bounds.listLeft until bounds.listRight && mouseY.toInt() in bounds.listTop until bounds.listBottom) {
			val maxScroll = (cachedEntries.size - visibleRowCount(bounds)).coerceAtLeast(0)
			listScroll = (listScroll - verticalAmount.toInt()).coerceIn(0, maxScroll)
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (contextMenu.keyPressed(input)) {
			updateButtons()
			return true
		}
		if (orderGroup != null) {
			when (input.key()) {
				InputConstants.KEY_ESCAPE -> {
					cancelOrderPick("Order picking cancelled.")
					return true
				}
				InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
					finishOrderPick()
					return true
				}
				InputConstants.KEY_BACKSPACE -> {
					mapView.undoOrderPick()
					return true
				}
			}
		}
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

	// region Map host

	/** Groups of the shown island for the map; rebuilt only when that list changes, so drawing allocates nothing. */
	override fun mapGroups(): List<Pair<Int, XclipsenWaypointGroup>> {
		val island = selectedIsland.name
		var position = 0
		var valid = true
		for (index in groups.indices) {
			val group = groups[index]
			if (group.island != island) continue
			val cached = mapGroupsCache.getOrNull(position)
			if (cached == null || cached.first != index || cached.second !== group) {
				valid = false
				break
			}
			position++
		}
		if (valid && position == mapGroupsCache.size) return mapGroupsCache
		mapGroupsCache = groups.withIndex().filter { it.value.island == island }.map { it.index to it.value }
		return mapGroupsCache
	}

	override fun nextEtherwarpIndex(groupIndex: Int): Int? {
		val group = groups.getOrNull(groupIndex)?.takeIf { it.ordered } ?: return null
		return if (dirty) null else WaypointFeature.nextEtherwarpIndex(selectedIsland, islandGroupIndex(groupIndex), group.name)
	}

	override fun selectedGroupIndex(): Int = selectedGroupIndex

	override fun selectedWaypointIndex(): Int = selectedWaypointIndex

	override fun select(groupIndex: Int, waypointIndex: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		selectedGroupIndex = groupIndex
		selectedWaypointIndex = waypointIndex
		if (expandedGroups.add(group)) rebuildEntries()
		revealSelection()
		updateButtons()
	}

	override fun edit(groupIndex: Int, waypointIndex: Int) {
		select(groupIndex, waypointIndex)
		editSelection()
	}

	override fun moveWaypoint(groupIndex: Int, waypointIndex: Int, x: Int, z: Int) {
		val waypoint = groups.getOrNull(groupIndex)?.waypoints?.getOrNull(waypointIndex) ?: return
		if (waypoint.x == x && waypoint.z == z) return
		waypoint.x = x
		waypoint.z = z
		markDirty(rebuild = false)
	}

	override fun openWaypointMenu(groupIndex: Int, waypointIndex: Int, mouseX: Int, mouseY: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		val waypoint = group.waypoints.getOrNull(waypointIndex) ?: return
		val last = group.waypoints.lastIndex
		val lookedAt = lookedAtBlock()
		val items = ArrayList<XclipsenContextMenu.Entry>()
		items += XclipsenContextMenu.Action("Edit…") { edit(groupIndex, waypointIndex) }
		items += XclipsenContextMenu.Action("Duplicate", enabled = canAddWaypoints(group, 1)) {
			group.waypoints.add(waypointIndex + 1, waypoint.copy())
			markDirty()
			select(groupIndex, waypointIndex + 1)
		}
		for (kind in XclipsenWaypoint.EtherwarpKind.entries) {
			if (kind == waypoint.etherwarpKind) continue
			val label = when (kind) {
				XclipsenWaypoint.EtherwarpKind.NONE -> "Remove etherwarp"
				XclipsenWaypoint.EtherwarpKind.TARGET -> "Make etherwarp target"
				XclipsenWaypoint.EtherwarpKind.CHAIN -> "Make etherwarp chain (warps on)"
			}
			items += XclipsenContextMenu.Action(label) {
				waypoint.etherwarpKind = kind
				markDirty(rebuild = false)
			}
		}
		items += XclipsenContextMenu.Action(if (group.showNames) "Hide names in world (group)" else "Show names in world (group)") {
			group.showNames = !group.showNames
			markDirty(rebuild = false)
		}
		items += XclipsenContextMenu.Separator
		if (group.ordered) {
			items += XclipsenContextMenu.Action(
				if (dirty) "Start route here (save first)" else "Start route here",
				enabled = !dirty && waypoint.enabled,
			) {
				status = if (WaypointFeature.setOrderedProgress(selectedIsland, islandGroupIndex(groupIndex), group.name, waypointIndex)) {
					"Route '${group.name}' now continues at #${waypointIndex + 1}."
				} else {
					"Failed: the route is not loaded; enable the module and save first."
				}
			}
		}
		items += XclipsenContextMenu.Action("Move to top", enabled = waypointIndex > 0) { moveWaypointTo(groupIndex, waypointIndex, 0) }
		items += XclipsenContextMenu.Action("Move up", enabled = waypointIndex > 0) { moveWaypointTo(groupIndex, waypointIndex, waypointIndex - 1) }
		items += XclipsenContextMenu.Action("Move down", enabled = waypointIndex < last) { moveWaypointTo(groupIndex, waypointIndex, waypointIndex + 1) }
		items += XclipsenContextMenu.Action("Move to bottom", enabled = waypointIndex < last) { moveWaypointTo(groupIndex, waypointIndex, last) }
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Set to looked-at block", enabled = lookedAt != null) {
			val pos = lookedAtBlock() ?: return@Action
			waypoint.x = pos.x
			waypoint.y = pos.y
			waypoint.z = pos.z
			markDirty(rebuild = false)
		}
		items += XclipsenContextMenu.Action("Insert new waypoint after", enabled = canAddWaypoints(group, 1)) {
			createWaypoint(groupIndex, waypointIndex + 1, null)
		}
		items += XclipsenContextMenu.Action("Copy coordinates") {
			minecraft.keyboardHandler.setClipboard("${waypoint.x} ${waypoint.y} ${waypoint.z}")
			status = "Copied ${waypoint.x} ${waypoint.y} ${waypoint.z}."
		}
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Delete", danger = true) {
			selectedGroupIndex = groupIndex
			selectedWaypointIndex = waypointIndex
			deleteSelection()
		}
		openMenu(mouseX, mouseY, items)
	}

	override fun openMapMenu(blockX: Int, blockZ: Int, surfaceY: Int?, mouseX: Int, mouseY: Int) {
		val y = surfaceY ?: minecraft.player?.blockPosition()?.y ?: 0
		val target = groups.getOrNull(selectedGroupIndex)?.takeIf { it.island == selectedIsland.name }
		val items = ArrayList<XclipsenContextMenu.Entry>()
		items += XclipsenContextMenu.Action(
			"Add waypoint here ($blockX, $y, $blockZ)",
			enabled = if (target != null) canAddWaypoints(target, 1) else groups.size < WaypointFeature.MAX_GROUPS,
		) {
			val groupIndex = selectedGroupIndex.takeIf { it in groups.indices && groups[it].island == selectedIsland.name }
			createWaypoint(groupIndex, null, BlockPos(blockX, y, blockZ))
		}
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Center on me", enabled = showsCurrentWorld() && minecraft.player != null) { mapView.centerOnPlayer() }
		items += XclipsenContextMenu.Action("Fit to selected group") { mapView.centerOnSelection() }
		openMenu(mouseX, mouseY, items)
	}

	override fun showsCurrentWorld(): Boolean = minecraft.level != null && LocationTracker.currentIsland == selectedIsland

	override fun routeProgress(groupIndex: Int): Int? {
		val group = groups.getOrNull(groupIndex)?.takeIf { it.ordered } ?: return null
		return if (dirty) null else WaypointFeature.orderedProgress(selectedIsland, islandGroupIndex(groupIndex), group.name)
	}

	/** Position of [groupIndex] among the groups of the shown island, matching the saved runtime routes while nothing is unsaved. */
	private fun islandGroupIndex(groupIndex: Int): Int {
		var count = 0
		for (index in 0 until groupIndex.coerceAtMost(groups.size)) if (groups[index].island == selectedIsland.name) count++
		return count
	}

	override fun openChooser(items: List<XclipsenContextMenu.Entry>, mouseX: Int, mouseY: Int) {
		openMenu(mouseX, mouseY, items)
	}

	override fun onOrderPickComplete() {
		finishOrderPick()
	}

	override fun etherwarpRgb(): Int {
		val hex = working.waypointEtherwarpColorHex
		if (hex != cachedEtherwarpHex) {
			cachedEtherwarpHex = hex
			cachedEtherwarpRgb = ClientColor.parseRgb(hex) ?: WaypointFeature.DEFAULT_ETHERWARP_RGB
		}
		return cachedEtherwarpRgb
	}

	// endregion

	private fun openGroupMenu(groupIndex: Int, mouseX: Int, mouseY: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		val allEtherwarp = group.waypoints.isNotEmpty() && group.waypoints.all(XclipsenWaypoint::etherwarp)
		val items = ArrayList<XclipsenContextMenu.Entry>()
		items += XclipsenContextMenu.Action("Settings & rename…") {
			selectedGroupIndex = groupIndex
			selectedWaypointIndex = -1
			editSelection()
		}
		items += XclipsenContextMenu.Action(
			"Duplicate group",
			enabled = groups.size < WaypointFeature.MAX_GROUPS && groups.sumOf { it.waypoints.size } + group.waypoints.size <= WaypointFeature.MAX_WAYPOINTS,
		) {
			val copy = group.copy().also { it.name = uniqueGroupName("${group.name} copy") }
			groups.add(groupIndex + 1, copy)
			expandedGroups += copy
			selectedGroupIndex = groupIndex + 1
			selectedWaypointIndex = -1
			markDirty()
		}
		items += XclipsenContextMenu.Action(if (group.ordered) "Make normal (unordered)" else "Make ordered route") {
			group.ordered = !group.ordered
			markDirty()
		}
		items += XclipsenContextMenu.Action("Set order by clicking on the map", enabled = group.waypoints.size >= 2) { startOrderPick(groupIndex) }
		items += XclipsenContextMenu.Action(if (group in expandedGroups) "Collapse" else "Expand") {
			if (!expandedGroups.add(group)) expandedGroups.remove(group)
			rebuildEntries()
		}
		items += XclipsenContextMenu.Separator
		if (group.ordered) {
			items += XclipsenContextMenu.Action("Reverse order", enabled = group.waypoints.size > 1) {
				group.waypoints.reverse()
				selectedWaypointIndex = -1
				markDirty()
			}
			items += XclipsenContextMenu.Action(
				if (dirty) "Reset route (save first)" else "Reset route",
				enabled = !dirty && group.waypoints.any(XclipsenWaypoint::enabled),
			) {
				val first = group.waypoints.indexOfFirst(XclipsenWaypoint::enabled)
				status = if (WaypointFeature.setOrderedProgress(selectedIsland, islandGroupIndex(groupIndex), group.name, first)) {
					"Route '${group.name}' restarted at #${first + 1}."
				} else {
					"Failed: the route is not loaded; enable the module and save first."
				}
			}
			items += XclipsenContextMenu.Action(if (group.showFullRoute) "Show only nearby route" else "Show whole route in world") {
				group.showFullRoute = !group.showFullRoute
				markDirty(rebuild = false)
			}
			items += XclipsenContextMenu.Action(if (group.routeLineThroughAll) "Line only to next point" else "Line through all points") {
				group.routeLineThroughAll = !group.routeLineThroughAll
				markDirty(rebuild = false)
			}
		}
		items += XclipsenContextMenu.Action(if (allEtherwarp) "Unmark all etherwarp" else "Mark all etherwarp", enabled = group.waypoints.isNotEmpty()) {
			group.waypoints.forEach { if (allEtherwarp) it.etherwarpKind = XclipsenWaypoint.EtherwarpKind.NONE else it.etherwarp = true }
			markDirty(rebuild = false)
		}
		val allChained = group.waypoints.any(XclipsenWaypoint::etherwarp) && group.waypoints.filter(XclipsenWaypoint::etherwarp).all(XclipsenWaypoint::etherwarpChain)
		items += XclipsenContextMenu.Action(
			if (allChained) "Unchain all etherwarps" else "Chain all etherwarps",
			enabled = group.waypoints.any(XclipsenWaypoint::etherwarp),
		) {
			group.waypoints.forEach { if (it.etherwarp) it.etherwarpChain = !allChained }
			markDirty(rebuild = false)
		}
		items += XclipsenContextMenu.Action(if (group.showNames) "Hide names in world" else "Show names in world") {
			group.showNames = !group.showNames
			markDirty(rebuild = false)
		}
		items += XclipsenContextMenu.Action(if (group.requireBlock) "Show waypoints without a block" else "Only waypoints with a block") {
			group.requireBlock = !group.requireBlock
			markDirty(rebuild = false)
		}
		items += XclipsenContextMenu.Action("Use numbers as names", enabled = group.waypoints.isNotEmpty()) {
			group.waypoints.forEachIndexed { index, waypoint -> waypoint.name = (index + 1).toString() }
			markDirty(rebuild = false)
			status = "Renamed ${group.waypoints.size} waypoints to their numbers; Cancel discards it."
		}
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Export group to clipboard", enabled = group.waypoints.isNotEmpty()) {
			mod.copyWaypointsToClipboard(listOf(group)) { _, message -> status = message }
		}
		items += XclipsenContextMenu.Action("Delete group", danger = true) {
			selectedGroupIndex = groupIndex
			selectedWaypointIndex = -1
			deleteSelection()
		}
		openMenu(mouseX, mouseY, items)
	}

	/** Shows the map and lets the points of [groupIndex] be clicked in their new order. */
	private fun startOrderPick(groupIndex: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		if (sideBySide()) showMapWide = true else showMapNarrow = true
		selectedGroupIndex = groupIndex
		selectedWaypointIndex = -1
		orderGroup = group
		mapView.startOrderPick(groupIndex)
		mapView.centerOnSelection()
		status = "Click the points of '${group.name}' on the map in their new order."
		layoutWidgets()
	}

	private fun finishOrderPick() {
		val group = orderGroup ?: return
		val groupIndex = mapView.orderGroupIndex
		val picked = mapView.pickedOrder.filter { picked -> group.waypoints.any { it === picked } }
		orderGroup = null
		mapView.stopOrderPick()
		if (groups.getOrNull(groupIndex) !== group || picked.isEmpty()) {
			status = if (picked.isEmpty()) "No points clicked; the order is unchanged." else "Failed: the group changed while picking."
			updateButtons()
			return
		}
		val rest = group.waypoints.filter { waypoint -> picked.none { it === waypoint } }
		group.waypoints.clear()
		group.waypoints += picked
		group.waypoints += rest
		val madeOrdered = !group.ordered
		group.ordered = true
		selectedGroupIndex = groupIndex
		selectedWaypointIndex = -1
		expandedGroups += group
		markDirty()
		status = "New order set for ${picked.size} of ${group.waypoints.size} points${if (madeOrdered) "; the group is now an ordered route" else ""}. Done saves it."
	}

	private fun cancelOrderPick(message: String) {
		if (orderGroup == null) return
		orderGroup = null
		mapView.stopOrderPick()
		status = message
		updateButtonsIfReady()
	}

	private fun openMenu(mouseX: Int, mouseY: Int, items: List<XclipsenContextMenu.Entry>) {
		islandDropdown.close()
		rowDrag = null
		mapView.cancelInteraction()
		contextMenu.open(mouseX, mouseY, items)
		updateButtons()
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

	private fun selectWaypoint(entry: ListEntry.Waypoint, mouseX: Int, bounds: Layout, doubled: Boolean, mouseY: Double) {
		val waypoint = groups[entry.groupIndex].waypoints[entry.waypointIndex]
		if (mouseX in checkboxLeft(bounds, entry) until checkboxLeft(bounds, entry) + WaypointScreenUi.CHECKBOX_SIZE) {
			waypoint.enabled = !waypoint.enabled
			markDirty(rebuild = false)
		} else {
			selectedGroupIndex = entry.groupIndex
			selectedWaypointIndex = entry.waypointIndex
			if (doubled) editSelection() else rowDrag = RowDrag(entry.groupIndex, entry.waypointIndex, mouseY)
		}
	}

	/** Insertion index of a dragged row from the cursor row within its group, scrolling the list at its edges. */
	private fun updateRowDrag(drag: RowDrag, mouseY: Double) {
		val bounds = bounds()
		val group = groups.getOrNull(drag.groupIndex) ?: return
		val headerRow = cachedEntries.indexOf(ListEntry.Group(drag.groupIndex))
		if (headerRow < 0) return
		val maxScroll = (cachedEntries.size - visibleRowCount(bounds)).coerceAtLeast(0)
		if (mouseY < bounds.listTop + ROW_HEIGHT / 2) listScroll = (listScroll - 1).coerceAtLeast(0)
		if (mouseY > bounds.listBottom - ROW_HEIGHT / 2) listScroll = (listScroll + 1).coerceAtMost(maxScroll)
		val row = (mouseY - bounds.listTop) / ROW_HEIGHT + listScroll
		drag.target = kotlin.math.floor(row - (headerRow + 1) + 0.5).toInt().coerceIn(0, group.waypoints.size)
	}

	private fun dropRow(drag: RowDrag) {
		val group = groups.getOrNull(drag.groupIndex) ?: return
		if (drag.fromIndex !in group.waypoints.indices) return
		val to = if (drag.target > drag.fromIndex) drag.target - 1 else drag.target
		moveWaypointTo(drag.groupIndex, drag.fromIndex, to)
	}

	private fun drawCaptionHint(context: GuiGraphicsExtractor, left: Int, right: Int, top: Int, caption: String, text: String, error: Boolean) {
		val hintLeft = left + WaypointScreenUi.PANE_TEXT_INSET + font.width(caption) + XclipsenUiTokens.SPACING_LG
		val hintRight = right - WaypointScreenUi.PANE_TEXT_INSET
		if (hintRight <= hintLeft) return
		val hint = XclipsenControlRenderer.trimToWidth(font, text, hintRight - hintLeft)
		context.text(font, hint, hintRight - font.width(hint), top + WaypointScreenUi.PANE_CAPTION_Y, if (error) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED, false)
	}

	private fun drawEntries(context: GuiGraphicsExtractor, bounds: Layout, mouseX: Int, mouseY: Int) {
		val visibleRows = visibleRowCount(bounds)
		val maxScroll = (cachedEntries.size - visibleRows).coerceAtLeast(0)
		listScroll = listScroll.coerceIn(0, maxScroll)
		if (cachedEntries.isEmpty()) {
			context.centeredText(
				font,
				"No waypoint groups saved for this island.",
				(bounds.listLeft + bounds.listRight) / 2,
				(bounds.listTop + bounds.listBottom - font.lineHeight) / 2,
				XclipsenUiTokens.TEXT_MUTED,
			)
			return
		}
		val mouseInList = mouseY in bounds.listTop until bounds.listBottom
		val drag = rowDrag?.takeIf { it.active }
		context.enableScissor(bounds.listLeft + 1, bounds.listTop, bounds.listRight - 1, bounds.listBottom)
		for (slot in 0 until visibleRows + 1) {
			val entry = cachedEntries.getOrNull(listScroll + slot) ?: break
			val top = bounds.listTop + slot * ROW_HEIGHT
			val rowHovered = drag == null && mouseInList && mouseX in bounds.rowLeft until bounds.rowRight && mouseY in top until top + ROW_HEIGHT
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
		if (drag != null) {
			val headerRow = cachedEntries.indexOf(ListEntry.Group(drag.groupIndex))
			if (headerRow >= 0) {
				val lineY = bounds.listTop + (headerRow + 1 + drag.target - listScroll) * ROW_HEIGHT
				context.fill(bounds.rowLeft, lineY - 1, bounds.rowRight, lineY + 1, XclipsenUiTokens.ACCENT)
			}
		}
		context.disableScissor()
		WaypointScreenUi.drawScrollbar(context, bounds.listRight - 5, bounds.listTop, bounds.listBottom, listScroll, maxScroll, visibleRows, cachedEntries.size)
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
		val progress = routeProgress(entry.groupIndex)
		val route = progress?.let { " · at #${it + 1}" }.orEmpty()
		val names = if (group.showNames) "" else " · names hidden"
		val block = if (group.requireBlock) " · needs block" else ""
		val summary = "${if (group.ordered) "Ordered" else "Normal"} · $type · $enabledCount/${group.waypoints.size}$route$names$block"
		val nameLeft = bounds.rowLeft + WaypointScreenUi.GROUP_TEXT_X
		val maxSummary = (bounds.rowRight - WaypointScreenUi.ROW_END_INSET - nameLeft) / 2
		val shownSummary = XclipsenControlRenderer.trimToWidth(font, summary, maxSummary)
		val summaryLeft = bounds.rowRight - WaypointScreenUi.ROW_END_INSET - font.width(shownSummary)
		context.text(font, XclipsenControlRenderer.trimToWidth(font, group.name, summaryLeft - nameLeft - WaypointScreenUi.GAP), nameLeft, textY, XclipsenUiTokens.TEXT_PRIMARY, false)
		context.text(font, shownSummary, summaryLeft, textY, XclipsenUiTokens.TEXT_MUTED, false)
	}

	private fun drawWaypointEntry(context: GuiGraphicsExtractor, bounds: Layout, top: Int, entry: ListEntry.Waypoint, checkboxHovered: Boolean) {
		val group = groups[entry.groupIndex]
		val waypoint = group.waypoints[entry.waypointIndex]
		val dragged = rowDrag?.let { it.active && it.groupIndex == entry.groupIndex && it.fromIndex == entry.waypointIndex } == true
		val textY = top + WaypointScreenUi.ROW_TEXT_Y
		WaypointScreenUi.drawCheckbox(context, checkboxLeft(bounds, entry), top + WaypointScreenUi.ROW_CHECKBOX_Y, waypoint.enabled, false, checkboxHovered)
		val swatchLeft = bounds.rowRight - WaypointScreenUi.ROW_END_INSET - SWATCH_SIZE
		XclipsenControlRenderer.drawSwatch(context, swatchLeft, top + (ROW_HEIGHT - SWATCH_SIZE) / 2, SWATCH_SIZE, ClientColor.parseRgb(waypoint.colorHex) ?: XclipsenUiTokens.ACCENT)
		val coordinates = "${waypoint.x}, ${waypoint.y}, ${waypoint.z}"
		var coordinatesLeft = swatchLeft - WaypointScreenUi.GAP - 2 - font.width(coordinates)
		val badge = if (waypoint.etherwarpChain) CHAIN_BADGE else ETHERWARP_BADGE
		if (waypoint.etherwarp) {
			val badgeLeft = coordinatesLeft - WaypointScreenUi.GAP - font.width(badge)
			context.text(font, badge, badgeLeft, textY, (0xFF shl 24) or etherwarpRgb(), false)
			coordinatesLeft = badgeLeft
		}
		var nameLeft = bounds.rowLeft + WaypointScreenUi.WAYPOINT_TEXT_X
		val textColor = when {
			dragged -> XclipsenUiTokens.TEXT_DISABLED
			waypoint.enabled -> XclipsenUiTokens.TEXT_PRIMARY
			else -> XclipsenUiTokens.TEXT_DISABLED
		}
		if (group.ordered) {
			val current = routeProgress(entry.groupIndex) == entry.waypointIndex
			val number = "${if (current) "▶" else ""}#${entry.waypointIndex + 1}"
			context.text(font, number, nameLeft, textY, if (current) WaypointScreenUi.ROUTE_CURRENT else XclipsenUiTokens.TEXT_MUTED, false)
			nameLeft += font.width(NUMBER_COLUMN_SAMPLE).coerceAtLeast(font.width(number) + WaypointScreenUi.GAP)
		}
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, waypoint.name.ifEmpty { "(unnamed)" }, coordinatesLeft - nameLeft - WaypointScreenUi.GAP),
			nameLeft,
			textY,
			textColor,
			false,
		)
		context.text(font, coordinates, coordinatesLeft + if (waypoint.etherwarp) font.width(badge) + WaypointScreenUi.GAP else 0, textY, XclipsenUiTokens.TEXT_MUTED, false)
	}

	private fun createGroup() {
		if (groups.size >= WaypointFeature.MAX_GROUPS) {
			status = "Failed: the waypoint group limit has been reached."
			return
		}
		val group = XclipsenWaypointGroup().also {
			it.name = uniqueGroupName("New Group")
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

	/** Opens the editor for a new waypoint in [targetGroupIndex] (or a new group) at [insertAt] (or the end), placed at [position] or the looked-at block. */
	private fun createWaypoint(targetGroupIndex: Int? = null, insertAt: Int? = null, position: BlockPos? = null) {
		var groupIndex = (targetGroupIndex ?: selectedGroupIndex).takeIf { it in groups.indices && groups[it].island == selectedIsland.name }
		if (groupIndex == null) {
			createGroup()
			groupIndex = selectedGroupIndex.takeIf { it in groups.indices } ?: return
		}
		val group = groups[groupIndex]
		if (!canAddWaypoints(group, 1)) {
			status = "Failed: the waypoint limit has been reached."
			return
		}
		val pos = position ?: lookedAtBlock() ?: minecraft.player?.blockPosition()
		val waypoint = XclipsenWaypoint().also {
			it.x = pos?.x ?: 0
			it.y = pos?.y ?: 0
			it.z = pos?.z ?: 0
			it.name = "Waypoint ${group.waypoints.size + 1}"
		}
		minecraft.gui.setScreen(WaypointEditScreen(this, waypoint, creating = true) { edited ->
			val index = (insertAt ?: group.waypoints.size).coerceIn(0, group.waypoints.size)
			group.waypoints.add(index, edited)
			expandedGroups += group
			selectedGroupIndex = groups.indexOf(group)
			selectedWaypointIndex = index
			markDirty()
			revealSelection()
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
		moveWaypointTo(selectedGroupIndex, oldIndex, (oldIndex + direction).coerceIn(0, group.waypoints.lastIndex))
	}

	private fun moveWaypointTo(groupIndex: Int, fromIndex: Int, toIndex: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		if (fromIndex !in group.waypoints.indices) return
		val target = toIndex.coerceIn(0, group.waypoints.lastIndex)
		if (target == fromIndex) return
		val waypoint = group.waypoints.removeAt(fromIndex)
		group.waypoints.add(target, waypoint)
		selectedGroupIndex = groupIndex
		selectedWaypointIndex = target
		markDirty()
		revealSelection()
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
			(parent as? XclipsenConfigRefreshable)?.refreshAfterExternalConfigChange()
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
		orderGroup?.let { group ->
			if (groups.getOrNull(mapView.orderGroupIndex) !== group) {
				orderGroup = null
				mapView.stopOrderPick()
			}
		}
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
			working.waypointEtherwarpEnabled != initial.waypointEtherwarpEnabled ||
			working.waypointEtherwarpColorHex != initial.waypointEtherwarpColorHex ||
			working.waypointEtherwarpLookMinMs != initial.waypointEtherwarpLookMinMs ||
			working.waypointEtherwarpLookMaxMs != initial.waypointEtherwarpLookMaxMs ||
			working.waypointEtherwarpOvershoot != initial.waypointEtherwarpOvershoot ||
			working.waypointEtherwarpClickDelayTicks != initial.waypointEtherwarpClickDelayTicks ||
			working.waypointEtherwarpRestoreSlot != initial.waypointEtherwarpRestoreSlot ||
			working.waypointEtherwarpReachRadius != initial.waypointEtherwarpReachRadius ||
			working.waypointEtherwarpKeepHeldKeys != initial.waypointEtherwarpKeepHeldKeys ||
			working.waypointEtherwarpLookBack != initial.waypointEtherwarpLookBack ||
			working.waypointEtherwarpChainPauseTicks != initial.waypointEtherwarpChainPauseTicks ||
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
				left.showNames == right.showNames &&
				left.showFullRoute == right.showFullRoute &&
				left.routeLineThroughAll == right.routeLineThroughAll &&
				left.requireBlock == right.requireBlock &&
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
						leftWaypoint.enabled == rightWaypoint.enabled &&
						leftWaypoint.etherwarp == rightWaypoint.etherwarp &&
						leftWaypoint.etherwarpChain == rightWaypoint.etherwarpChain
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

	/** Scrolls the list so the selected row is visible. */
	private fun revealSelection() {
		val target = if (selectedWaypointIndex >= 0) ListEntry.Waypoint(selectedGroupIndex, selectedWaypointIndex) else ListEntry.Group(selectedGroupIndex)
		val row = cachedEntries.indexOf(target)
		if (row < 0) return
		val visible = visibleRowCount(bounds())
		if (row < listScroll) listScroll = row
		if (row >= listScroll + visible) listScroll = row - visible + 1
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
		contextMenu.close()
		cancelOrderPick("")
		selectFirstGroup()
		rebuildEntries()
		mapView.centerOnSelection()
		updateButtons()
	}

	private fun preferredIsland(): IslandType {
		val current = LocationTracker.currentIsland
		if (current in islands) return current
		return groups.firstNotNullOfOrNull { WaypointFeature.parseIsland(it.island) } ?: IslandType.HUB
	}

	private fun selectedWaypoint(): XclipsenWaypoint? = groups.getOrNull(selectedGroupIndex)?.waypoints?.getOrNull(selectedWaypointIndex)

	private fun canAddWaypoints(group: XclipsenWaypointGroup, count: Int): Boolean =
		group.waypoints.size + count <= WaypointFeature.MAX_WAYPOINTS_PER_GROUP && groups.sumOf { it.waypoints.size } + count <= WaypointFeature.MAX_WAYPOINTS

	/** The block the crosshair was on when the editor opened, only on the island shown in the editor. */
	private fun lookedAtBlock(): BlockPos? {
		if (LocationTracker.currentIsland != selectedIsland) return null
		val hit = minecraft.hitResult as? BlockHitResult ?: return null
		return if (hit.type == HitResult.Type.BLOCK) hit.blockPos else null
	}

	/** [base], or with a number suffix, unique on the island and within the saved name length (so saving cannot merge names). */
	private fun uniqueGroupName(base: String): String {
		val max = WaypointFeature.MAX_GROUP_NAME_LENGTH
		val taken = groups.filter { it.island == selectedIsland.name }.mapTo(HashSet()) { it.name }
		val trimmed = base.take(max).trimEnd()
		if (trimmed !in taken) return trimmed
		var suffix = 2
		while (true) {
			val tail = " $suffix"
			val candidate = base.take(max - tail.length).trimEnd() + tail
			if (candidate !in taken) return candidate
			suffix++
		}
	}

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
			listOf(
				islandButton to 0,
				shareButton to SHARE_BUTTON_WIDTH,
				optionsButton to OPTIONS_BUTTON_WIDTH,
				mapToggle to MAP_TOGGLE_WIDTH,
				moduleToggle to MODULE_TOGGLE_WIDTH,
			),
			MIN_ISLAND_BUTTON_WIDTH,
		)
		WaypointScreenUi.layoutRow(
			bounds.innerLeft,
			bounds.innerRight,
			bounds.actionsTop,
			listOf(
				newGroupButton to 0,
				newWaypointButton to 0,
				editButton to 0,
				deleteButton to 0,
				upButton to MOVE_BUTTON_WIDTH,
				downButton to MOVE_BUTTON_WIDTH,
				centerButton to CENTER_BUTTON_WIDTH,
			),
		)
		XclipsenScreenChrome.layoutFooter(bounds.right, bounds.bottom, cancelButton, doneButton)
		// Picking an order needs the map; a resize or toggle that hides it ends the pick.
		if (!bounds.mapVisible) cancelOrderPick("Order picking cancelled: the map was hidden.")
		if (bounds.mapVisible) {
			val y = bounds.listTop + XclipsenUiTokens.SPACING_XS
			val cancelLeft = bounds.mapRight - 1 - XclipsenUiTokens.SPACING_XS - ORDER_CANCEL_WIDTH
			cancelOrderButton.setRectangle(ORDER_CANCEL_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, cancelLeft, y)
			finishOrderButton.setRectangle(ORDER_FINISH_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, cancelLeft - WaypointScreenUi.GAP - ORDER_FINISH_WIDTH, y)
		}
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
		val mapVisible = bounds().mapVisible
		centerButton.active = mapVisible
		val picking = orderGroup != null && mapVisible
		finishOrderButton.visible = picking
		cancelOrderButton.visible = picking
	}

	private fun visibleRowCount(bounds: Layout): Int = ((bounds.listBottom - bounds.listTop) / ROW_HEIGHT).coerceAtLeast(1)

	private fun islandButtonBounds() = XclipsenPickerBounds(islandButton.x, islandButton.y, islandButton.right, islandButton.bottom)

	private fun screenBounds() = XclipsenPickerBounds(0, 0, width, height)

	private fun mapArea(bounds: Layout) = XclipsenPickerBounds(bounds.mapLeft + 1, bounds.listTop, bounds.mapRight - 1, bounds.listBottom)

	private fun sideBySide(): Boolean = bounds(forceSingle = true).let { it.innerRight - it.innerLeft >= SIDE_BY_SIDE_MIN_WIDTH }

	private fun mapShown(): Boolean = if (sideBySide()) showMapWide else showMapNarrow

	private fun bounds(forceSingle: Boolean = false): Layout {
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
		val innerLeft = left + WaypointScreenUi.CONTROL_INSET
		val innerRight = right - WaypointScreenUi.CONTROL_INSET
		var listLeft = innerLeft
		var listRight = innerRight
		var mapLeft = -1
		var mapRight = -1
		if (!forceSingle) {
			val wide = innerRight - innerLeft >= SIDE_BY_SIDE_MIN_WIDTH
			when {
				wide && showMapWide -> {
					listRight = innerLeft + ((innerRight - innerLeft) * LIST_SHARE).toInt().coerceAtLeast(MIN_LIST_WIDTH)
					mapLeft = listRight + WaypointScreenUi.GAP
					mapRight = innerRight
				}
				!wide && showMapNarrow -> {
					listLeft = -1
					listRight = -1
					mapLeft = innerLeft
					mapRight = innerRight
				}
			}
		}
		return Layout(left, top, right, bottom, toolbarTop, paneTop, paneBottom, actionsTop, footerTop, listLeft, listRight, mapLeft, mapRight)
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
		/** List pane columns; -1 while the map replaces the list in a narrow window. */
		val listLeft: Int,
		val listRight: Int,
		/** Map pane columns; -1 while the map is hidden. */
		val mapLeft: Int,
		val mapRight: Int,
	) {
		val innerLeft: Int get() = left + WaypointScreenUi.CONTROL_INSET
		val innerRight: Int get() = right - WaypointScreenUi.CONTROL_INSET
		val listVisible: Boolean get() = listLeft >= 0
		val mapVisible: Boolean get() = mapLeft >= 0
		val listTop: Int get() = paneTop + WaypointScreenUi.PANE_CAPTION_HEIGHT
		val listBottom: Int get() = paneBottom - 1
		val rowLeft: Int get() = listLeft + 1
		val rowRight: Int get() = listRight - WaypointScreenUi.SCROLLBAR_GUTTER
	}

	private companion object {
		const val MAX_PANEL_WIDTH = 1000
		const val MAX_PANEL_HEIGHT = 520
		const val ROW_HEIGHT = WaypointScreenUi.LIST_ROW_HEIGHT
		const val SWATCH_SIZE = 9
		const val LIST_CAPTION = "GROUPS"
		const val MAP_CAPTION = "MAP"
		const val SHARE_BUTTON_WIDTH = 92
		const val OPTIONS_BUTTON_WIDTH = 70
		const val MAP_TOGGLE_WIDTH = 76
		const val MODULE_TOGGLE_WIDTH = 100
		const val MIN_ISLAND_BUTTON_WIDTH = 90
		const val MOVE_BUTTON_WIDTH = 22
		const val CENTER_BUTTON_WIDTH = 64
		const val ORDER_FINISH_WIDTH = 84
		const val ORDER_CANCEL_WIDTH = 56
		/** Windows at least this wide show the list and the map side by side; narrower ones switch between them. */
		const val SIDE_BY_SIDE_MIN_WIDTH = 600
		const val LIST_SHARE = 0.46
		const val MIN_LIST_WIDTH = 280
		const val ROW_DRAG_THRESHOLD = 4.0
		const val ETHERWARP_BADGE = "EW"
		/** Etherwarp chain point: the keybind warps on from here. */
		const val CHAIN_BADGE = "EW»"
		const val NUMBER_COLUMN_SAMPLE = "▶#000 "
	}
}

/** Layout and drawing helpers shared by the waypoint list and editor screens. */
internal object WaypointScreenUi {
	/** The live route position (list number and map ring) and map stack badges: one warm marker color for "you are here". */
	const val ROUTE_CURRENT = 0xFFFFD24A.toInt()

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
internal class WaypointForm(private val allLabels: List<String>, private val maxWidth: Int, private val maxHeight: Int) {
	/** Labels of the rows shown right now; screens with collapsible parts replace them via [setLabels]. */
	private var labels: List<String> = allLabels

	/** Shows [rows] (each one of the labels given at construction, or "" for a row without label) as the current rows. */
	fun setLabels(rows: List<String>) {
		labels = rows
	}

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
			labelColumnWidth = WaypointScreenUi.TEXT_INSET + (allLabels.maxOfOrNull { font.width(it) } ?: 0) + XclipsenUiTokens.SPACING_XL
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

	/** Places [widget] across the whole row, label column included, for section headers. */
	fun placeFull(frame: Frame, row: Int, widget: AbstractWidget) {
		val y = rowTop(frame, row)
		val left = frame.left + WaypointScreenUi.CONTROL_INSET
		widget.setRectangle((frame.inputRight - left).coerceAtLeast(1), XclipsenUiTokens.CONTROL_HEIGHT, left, y)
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
