package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/**
 * The Waypoints editor on the Nebula sub-screen base. The list shows the groups of one island as a tree: a group row
 * (chevron, checkbox for all of its waypoints, summary) and, while expanded, its waypoints (checkbox, route number,
 * coordinates, etherwarp marker, colour swatch; drag to reorder). Beside it the map ([WaypointMapView]) is always
 * there, with the selection's form (group or waypoint settings) below; the import/export form takes the place of both.
 * A window too low for map and form at once shows one of them, switched with the footer's Map button. The
 * former Edit, Group, Share and Options screens are gone: editing happens in the detail forms, sharing in the share view
 * and the module-wide options live in the module's ClickGUI settings.
 *
 * Every edit is saved and live at once (values of a field or slider a moment after the last change) and can be undone with
 * Ctrl+Z, also after the editor was closed and opened again. Several points or groups can be marked (Ctrl+click,
 * Shift+click, Ctrl+A) and dragged, edited or deleted together. The screen is local: clipboard work runs on the mod's
 * executor and nothing here sends packets.
 */
class WaypointScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
	/** The group of the config it opens on; without one the first group of the island. */
	startGroup: Int = -1,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.WAYPOINTS, "Waypoints", menuTab = XclipsenMenuTab.WAYPOINTS, canvasAbove = true, singleLineList = true), WaypointMapView.Host {
	private enum class View { DETAILS, MAP, SHARE }

	private val profileId: UUID = Minecraft.getInstance().user.profileId
	private val edits: Edits = lastEdits?.takeIf { it.profileId == profileId && it.history.current.state.matches(mod.config().waypointGroups) }
		?: Edits(profileId, mod.config().waypointGroups.map(XclipsenWaypointGroup::copy).toMutableList()).also { lastEdits = it }
	private val groups: MutableList<XclipsenWaypointGroup> = edits.groups
	/** The working groups differ from the last recorded (and saved) step. */
	private var dirty = false
	/** Ticks until a change of a field or slider is saved; 0 when nothing waits. */
	private var saveDelay = 0
	/** Saving failed while closing; the next try to close leaves without it. */
	private var closeFailed = false
	private val islands = WaypointFeature.selectableIslands()
	private var selectedIsland = groups.getOrNull(startGroup)?.let { WaypointFeature.parseIsland(it.island) }?.takeIf(islands::contains) ?: preferredIsland()
	private var view = View.DETAILS

	private val expanded: MutableSet<XclipsenWaypointGroup> = Collections.newSetFromMap(IdentityHashMap())
	private val items = IdentityHashMap<Any, XclipsenNebulaList.Item>()
	/** The group of every waypoint on the shown island, rebuilt with the list. */
	private val owners = IdentityHashMap<XclipsenWaypoint, XclipsenWaypointGroup>()
	// The selection as indices into [groups], kept for the map, which reads them per frame.
	private var selectedGroupIndex = -1
	private var selectedWaypointIndex = -1

	private val mapView = WaypointMapView(this)
	private val mapCanvas = object : DetailCanvas {
		override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) =
			mapView.draw(context, font, area, accent, mouseX, mouseY)

		override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean = mapView.mouseClicked(click.x(), click.y(), click.button(), doubled, click.hasControlDown(), click.hasShiftDown())

		override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean =
			mapView.mouseDragged(click.x(), click.y(), click.button(), offsetX, offsetY).also {
				val point = mapView.draggedPoint()
				if (point != null && dragToList(itemFor(point), click)) mapView.cancelInteraction()
			}

		override fun takeDrag(lead: XclipsenNebulaList.Item, click: MouseButtonEvent): Boolean {
			val point = lead.key as? XclipsenWaypoint ?: return false
			val group = owners[point] ?: return false
			return mapView.startPointDrag(groups.indexOfFirst { it === group }, group.waypoints.indexOfFirst { it === point }, click.x(), click.y())
		}

		override fun mouseReleased(click: MouseButtonEvent): Boolean = mapView.mouseReleased(click.x(), click.y(), click.button(), click.hasAltDown())

		override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean = mapView.mouseScrolled(mouseX, mouseY, amount)
	}
	/** Group whose order is being picked on the map; picking stops when the list no longer holds it at that index. */
	private var orderGroup: XclipsenWaypointGroup? = null
	private var mapGroupsCache: List<Pair<Int, XclipsenWaypointGroup>> = emptyList()
	private var cachedEtherwarpHex: String? = null
	private var cachedEtherwarpRgb = WaypointFeature.DEFAULT_ETHERWARP_RGB

	// Import and export (the share view).
	private var overrideIsland = false
	private var sortWaypoints = false
	private var busy = false
	private val exportSelection: MutableSet<XclipsenWaypoint> = Collections.newSetFromMap(IdentityHashMap())
	private val exportCounts = IdentityHashMap<XclipsenWaypointGroup, Int>()
	private var exportNote = ""
	private var importNote = ""

	// Derived texts, refreshed on every change (never per frame).
	private var caption = ""
	private var detailTitle = ""
	private var selectedEtherwarpCount = 0
	private var progressSignature = 0L
	private var tickCounter = 0
	private var nameSetting: TextSetting? = null

	private val islandTool = ListTool(XclipsenIcon.PIN, "Choose the island whose waypoints are shown.", caption = true) { openIslandMenu() }

	init {
		list.multiSelect = true
		list.colorDrag = true
		list.snapSlot = ::dropSlot
		val first = selectFirstGroup(startGroup)
		refreshList()
		selectItem(first?.let(::itemFor), open = false)
		refreshDerived()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Undo",
			tooltip = "Take back the last change (Ctrl+Z). Ctrl+Y brings it back.",
			enabled = { dirty || edits.history.canUndo },
			action = { onUndo(redo = false) },
		),
		FooterAction(
			"Delete",
			XclipsenIcon.TRASH,
			XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Delete what is selected (Delete key). Ctrl+Z brings it back.",
			enabled = { list.selected != null },
			action = ::deleteSelection,
		),
		FooterAction(
			"Map",
			XclipsenIcon.MAP,
			tooltip = "Show the top-down map of this island.",
			selected = { view == View.MAP },
			visible = { !isSplit() },
			action = { showView(if (view == View.MAP) View.DETAILS else View.MAP) },
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Close the editor. Every change is saved already.",
			action = ::onClose,
		),
	)

	override fun listTools(): List<ListTool> = listOf(
		islandTool,
		ListTool(
			XclipsenIcon.PLUS, "Add a waypoint at the block you are looking at (or where you stand).", { totalWaypoints() < WaypointFeature.MAX_WAYPOINTS },
			label = "Point here", style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
		) { createWaypoint() },
		ListTool(XclipsenIcon.PLUS, "Add a waypoint group on this island.", { groups.size < WaypointFeature.MAX_GROUPS }, label = "Group") { createGroup() },
		ListTool(
			XclipsenIcon.SHARE, "Import waypoints from the clipboard or copy them in Skyblocker format.",
			label = "Share", selected = { view == View.SHARE },
		) { showView(if (view == View.SHARE) View.DETAILS else View.SHARE) },
		ListTool(XclipsenIcon.CHEVRON_UP, "Move the selected waypoint up (Up arrow). Rows can also be dragged.", { selectedWaypointIndex > 0 }) { stepSelection(-1) },
		ListTool(
			XclipsenIcon.CHEVRON_DOWN,
			"Move the selected waypoint down (Down arrow).",
			{ selectedWaypointIndex >= 0 && selectedWaypointIndex < (groups.getOrNull(selectedGroupIndex)?.waypoints?.lastIndex ?: -1) },
		) { stepSelection(1) },
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = "No groups on this island"

	override fun emptyDetailText(): String = if (list.items.isEmpty()) "Add a point or a group above the list." else "Select a group or waypoint."

	override fun detailCanvas(): DetailCanvas? = if (view == View.MAP || isSplit() && view != View.SHARE) mapCanvas else null

	override fun init() {
		super.init()
		refreshIdleStatus()
	}

	/** A resize can switch between map and form at once and only one of them. */
	override fun repositionElements() {
		super.repositionElements()
		if (isSplit() && view == View.MAP) showView(View.DETAILS)
		if (detailCanvas() == null) cancelOrderPick("Order picking cancelled: the map was hidden.")
		refreshIdleStatus()
	}

	override fun detailTitle(): String = detailTitle

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		syncSelection()
		if (view == View.DETAILS) panel.setForm(selectionForm())
		refreshDerived()
	}

	/** A double-click expands or collapses a group, or opens a waypoint's form. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		when (item.key) {
			is XclipsenWaypointGroup -> onListExpand(item)
			is XclipsenWaypoint -> if (view != View.DETAILS) showView(View.DETAILS)
		}
	}

	/** A checkbox of one of several marked rows switches all of them the same way. */
	override fun onListCheck(item: XclipsenNebulaList.Item) {
		val enable = pointsOf(listOf(item)).let { points -> points.isEmpty() || !points.all(XclipsenWaypoint::enabled) }
		pointsOf(if (list.isMarked(item)) list.marked() else listOf(item)).forEach { it.enabled = enable }
		changed()
	}

	override fun onListMarksChanged() {
		if (view == View.DETAILS) panel.setForm(selectionForm())
		refreshDerived()
	}

	override fun onListDelete(): Boolean {
		deleteSelection()
		return true
	}

	override fun onListExpand(item: XclipsenNebulaList.Item) {
		val group = item.key as? XclipsenWaypointGroup ?: return
		if (!expanded.add(group)) expanded.remove(group)
		refreshList()
		refreshDerived()
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		if (list.marked().size > 1) {
			openMarkedMenu(mouseX, mouseY)
			return
		}
		when (val key = item.key) {
			is XclipsenWaypointGroup -> openGroupMenu(key, mouseX, mouseY)
			is XclipsenWaypoint -> {
				val group = owners[key] ?: return
				openWaypointMenu(groupIndexOf(group), group.waypoints.indexOfFirst { it === key }, mouseX, mouseY)
			}
		}
	}

	/** Points go between points and below group headers, groups only between whole groups. */
	private fun dropSlot(item: XclipsenNebulaList.Item, slot: Int): Int = if (item.key is XclipsenWaypoint) slot.coerceAtLeast(1) else list.blockSlot(slot)

	/** The colour of a point goes to another one, to every marked one or to a whole group. */
	override fun onListColor(from: XclipsenNebulaList.Item, to: XclipsenNebulaList.Item) {
		val color = (from.key as? XclipsenWaypoint)?.colorHex ?: return
		val points = pointsOf(if (list.isMarked(to)) list.marked() else listOf(to))
		if (points.isEmpty()) return
		points.forEach { it.colorHex = color }
		changed()
		setStatus("${if (points.size == 1) "1 waypoint has" else "${points.size} waypoints have"} the color of ${from.title} now.", error = false)
	}

	override fun onListChecked() {
		commit()
	}

	override fun onListDrop(items: List<XclipsenNebulaList.Item>, slot: Int, copy: Boolean) {
		val rows = list.visibleItems()
		if (items.first().key is XclipsenWaypointGroup) {
			dropGroups(items.mapNotNull { it.key as? XclipsenWaypointGroup }, rows.getOrNull(slot)?.key as? XclipsenWaypointGroup, copy)
			return
		}
		val above = rows.getOrNull(slot - 1)?.key
		val target = above as? XclipsenWaypointGroup ?: (above as? XclipsenWaypoint)?.let(owners::get) ?: return
		// Below a closed group's header means into it, at its end.
		val before = if (above === target && target in expanded) target.waypoints.firstOrNull() else (rows.getOrNull(slot)?.key as? XclipsenWaypoint)?.takeIf { owners[it] === target }
		movePoints(pointsOf(items), target, before, copy)
	}

	override fun onFormValueChanged() {
		if (view == View.SHARE) refreshShareNotes() else markChanged()
	}

	override fun onDetailClosed() {
		if (view != View.DETAILS) showView(View.DETAILS)
	}

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		if (key == InputConstants.KEY_ESCAPE && mapView.isDragging) {
			mapView.cancelInteraction()
			return true
		}
		if (orderGroup != null) {
			// The form stays open beside the map: in one of its fields Enter and Backspace edit the text.
			val typing = (focused as? EditBox)?.canConsumeInput() == true
			when (key) {
				InputConstants.KEY_ESCAPE -> {
					cancelOrderPick("Order picking cancelled.")
					return true
				}
				InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> if (!typing) {
					finishOrderPick()
					return true
				}
				InputConstants.KEY_BACKSPACE -> if (!typing) {
					mapView.undoOrderPick()
					return true
				}
			}
		}
		// Up and Down move the selected waypoint after a mouse selection (Ctrl always); with keyboard focus they navigate.
		if ((key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN) && selectedWaypointIndex >= 0 && (input.hasControlDown() || !hasKeyboardFocus())) {
			stepSelection(if (key == InputConstants.KEY_UP) -1 else 1)
			return true
		}
		return false
	}

	override fun tick() {
		super.tick()
		if (saveDelay > 0 && --saveDelay == 0) commit()
		// The live route position moves while the editor is open; refresh the rows when it changed.
		if (++tickCounter % PROGRESS_CHECK_TICKS != 0 || dirty) return
		val signature = routeSignature()
		if (signature != progressSignature) {
			progressSignature = signature
			refreshItemTexts()
		}
	}

	override fun save(closing: Boolean): Boolean {
		if (commit()) return true
		if (closing && closeFailed) {
			// Left without saving: the next editor starts from the config, not from these edits.
			lastEdits = null
			return true
		}
		closeFailed = closing
		return false
	}

	override fun onUndo(redo: Boolean): Boolean {
		cancelOrderPick("")
		if (!commit()) return true
		val history = edits.history
		// The step that is undone was made on the island it leaves from, a redone one on its own.
		val left = history.current
		val step = if (redo) history.redo() else history.undo()
		if (step == null) {
			setStatus(if (redo) "Nothing to redo." else "Nothing to undo.", error = false)
			return true
		}
		step.state.restore(groups)
		val island = if (redo) step.island else left.island
		if (island != null && island != selectedIsland) selectIsland(island)
		dirty = true
		if (write()) dirty = false
		refreshList()
		list.ensureSelectedVisible()
		list.selected?.let { onListSelect(it) } ?: panel.setForm(selectionForm())
		if (view == View.SHARE) panel.setForm(shareForm(), keepState = true)
		refreshItemTexts()
		refreshDerived()
		if (!dirty) setStatus(if (redo) "Redone." else "Undone. Ctrl+Y brings it back.", error = false)
		return true
	}

	// endregion

	// region Forms

	private fun selectionForm(): SettingsForm? {
		nameSetting = null
		val marked = list.marked()
		if (marked.size > 1) return markedForm(marked)
		return when (val key = list.selected?.key) {
			is XclipsenWaypointGroup -> groupForm(key)
			is XclipsenWaypoint -> waypointForm(key)
			else -> null
		}
	}

	/** One form for several marked rows: a change goes to every point (of the marked groups, too). */
	private fun markedForm(rows: List<XclipsenNebulaList.Item>): SettingsForm = settingsForm {
		val points = pointsOf(rows)
		group(markedTitle(rows)) {
			if (points.isEmpty()) return@group
			val first = points.first()
			toggle("Enabled", { points.all(XclipsenWaypoint::enabled) }, { _, value -> points.forEach { it.enabled = value } })
			dropdown(
				"Etherwarp",
				XclipsenWaypoint.EtherwarpKind.entries,
				XclipsenWaypoint.EtherwarpKind::label,
				{ first.etherwarpKind },
				{ _, value -> points.forEach { it.etherwarpKind = value } },
				description = ETHERWARP_DESCRIPTION,
			)
			color("Color", { first.colorHex }, { _, value -> points.forEach { it.colorHex = value } })
			slider("Opacity", 0.0, 1.0, OPACITY_STEP, { first.alpha.toDouble() }, { _, value -> points.forEach { it.alpha = value.toFloat().coerceIn(0f, 1f) } })
		}
	}

	private fun markedTitle(rows: List<XclipsenNebulaList.Item>): String =
		if (rows.first().key is XclipsenWaypointGroup) "${rows.size} groups" else "${rows.size} waypoints"

	private fun groupForm(group: XclipsenWaypointGroup): SettingsForm = settingsForm {
		group("Group") {
			nameSetting = text(
				"Name",
				{ group.name },
				{ _, value -> group.name = cleanName(value).take(WaypointFeature.MAX_GROUP_NAME_LENGTH) },
				placeholder = "Group name",
				maxLength = WaypointFeature.MAX_GROUP_NAME_LENGTH,
				validate = { if (cleanName(it).isBlank()) "Group name cannot be empty." else null },
			)
			toggle("Ordered route", { group.ordered }, { _, value -> group.ordered = value }, description = ORDERED_DESCRIPTION)
			dropdown(
				"Waypoint type",
				XclipsenWaypointType.entries,
				XclipsenWaypointType::displayName,
				{ XclipsenWaypointType.from(group.waypointType) },
				{ _, value -> group.waypointType = value.serializedName },
			)
			toggle("Through walls", { group.renderThroughWalls }, { _, value -> group.renderThroughWalls = value }, description = "Draw the waypoints through blocks.")
			intSlider(
				"Hide within",
				0,
				WaypointFeature.MAX_HIDE_WITHIN_BLOCKS,
				1,
				{ group.hideWithinBlocks },
				{ _, value -> group.hideWithinBlocks = value.coerceIn(0, WaypointFeature.MAX_HIDE_WITHIN_BLOCKS) },
				::hideWithinText,
				description = "Waypoints closer than this are not drawn.",
			)
			toggle("Names in world", { group.showNames }, { _, value -> group.showNames = value }, description = NAMES_DESCRIPTION)
			toggle("Needs a block", { group.requireBlock }, { _, value -> group.requireBlock = value }, description = REQUIRE_BLOCK_DESCRIPTION)
		}
		group("Route") {
			toggle("Whole route", { group.showFullRoute }, { _, value -> group.showFullRoute = value }, description = WHOLE_ROUTE_DESCRIPTION, enabledWhen = { group.ordered })
			toggle(
				"Line through all",
				{ group.routeLineThroughAll },
				{ _, value -> group.routeLineThroughAll = value },
				description = LINE_THROUGH_ALL_DESCRIPTION,
				enabledWhen = { group.ordered },
			)
			actionValue(
				"Etherwarp",
				{ (selectedEtherwarpCount.toLong() shl 32) or group.waypoints.size.toLong() },
				{ etherwarpText(group) },
				{ group.waypoints.isNotEmpty() && selectedEtherwarpCount == group.waypoints.size },
				description = "Click to mark every waypoint of this group as an etherwarp target, or to clear all marks when all are set.",
				enabledWhen = { group.waypoints.isNotEmpty() },
			) { toggleAllEtherwarp(group) }
		}
	}

	private fun waypointForm(waypoint: XclipsenWaypoint): SettingsForm = settingsForm {
		group("Waypoint") {
			nameSetting = text(
				"Name",
				{ waypoint.name },
				{ _, value -> waypoint.name = cleanName(value).take(WaypointFeature.MAX_WAYPOINT_NAME_LENGTH) },
				placeholder = "Waypoint name",
				maxLength = WaypointFeature.MAX_WAYPOINT_NAME_LENGTH,
			)
			toggle("Enabled", { waypoint.enabled }, { _, value -> waypoint.enabled = value })
			dropdown(
				"Etherwarp",
				XclipsenWaypoint.EtherwarpKind.entries,
				XclipsenWaypoint.EtherwarpKind::label,
				{ waypoint.etherwarpKind },
				{ _, value -> waypoint.etherwarpKind = value },
				description = ETHERWARP_DESCRIPTION,
			)
			color("Color", { waypoint.colorHex }, { _, value -> waypoint.colorHex = value })
			slider("Opacity", 0.0, 1.0, OPACITY_STEP, { waypoint.alpha.toDouble() }, { _, value -> waypoint.alpha = value.toFloat().coerceIn(0f, 1f) })
		}
		group("Position") {
			number(
				"X", WaypointFeature.MIN_COORDINATE.toLong(), WaypointFeature.MAX_COORDINATE.toLong(), { waypoint.x.toLong() }, { _, value -> waypoint.x = value.toInt() },
				rangeMessage = COORDINATE_MESSAGE,
			)
			number(
				"Y", WaypointFeature.MIN_Y.toLong(), WaypointFeature.MAX_Y.toLong(), { waypoint.y.toLong() }, { _, value -> waypoint.y = value.toInt() },
				rangeMessage = COORDINATE_MESSAGE,
			)
			number(
				"Z", WaypointFeature.MIN_COORDINATE.toLong(), WaypointFeature.MAX_COORDINATE.toLong(), { waypoint.z.toLong() }, { _, value -> waypoint.z = value.toInt() },
				rangeMessage = COORDINATE_MESSAGE,
			)
			button(
				"Set to looked-at block",
				description = "Move the waypoint to the block under your crosshair (only on the island shown).",
				enabledWhen = { lookedAtBlock() != null },
			) { setToLookedAt(waypoint) }
			button("Copy coordinates", description = "Copy \"x y z\" to the clipboard.") { copyCoordinates(waypoint) }
		}
	}

	/** Import (clipboard into the shown island) and export (the chosen waypoints of the island, Skyblocker format). */
	private fun shareForm(): SettingsForm = settingsForm {
		group("Import") {
			note({ importNote })
			for (format in WaypointImportFormat.entries) {
				button("Import ${format.displayName}", description = "Import ${format.displayName} waypoints from the clipboard.", enabledWhen = { !busy }) {
					importClipboard(format)
				}
			}
			toggle("Override location", { overrideIsland }, { _, value -> overrideIsland = value }, description = "Assign imported groups to the shown island.")
			toggle("Sort waypoints", { sortWaypoints }, { _, value -> sortWaypoints = value }, description = "Sort imported waypoints by name.")
		}
		group("Export") {
			note({ exportNote })
			button(
				"Copy as Skyblocker",
				description = "Copy the chosen waypoints of this island to the clipboard in Skyblocker format.",
				enabledWhen = { !busy && exportSelection.isNotEmpty() },
			) { exportClipboard() }
			for (group in this@WaypointScreen.groups) {
				if (group.island != selectedIsland.name || group.waypoints.isEmpty()) continue
				caption(group.name)
				toggle(
					"Whole group (${group.waypoints.size})",
					{ exportCounts[group] == group.waypoints.size },
					{ _, value -> setGroupExport(group, value) },
				)
				group.waypoints.forEachIndexed { index, waypoint ->
					toggle(waypointLabel(group, index, waypoint), { waypoint in exportSelection }, { _, value -> setWaypointExport(group, waypoint, value) })
				}
			}
		}
	}

	private fun hideWithinText(blocks: Int): String = when (blocks) {
		0 -> "Off"
		1 -> "1 block"
		else -> "$blocks blocks"
	}

	private fun etherwarpText(group: XclipsenWaypointGroup): String {
		val total = group.waypoints.size
		return when {
			total == 0 -> "No waypoints"
			selectedEtherwarpCount == 0 -> "None · mark all"
			selectedEtherwarpCount == total -> "All $total · clear all"
			else -> "$selectedEtherwarpCount of $total · mark all"
		}
	}

	private fun toggleAllEtherwarp(group: XclipsenWaypointGroup) {
		val mark = group.waypoints.any { !it.etherwarp }
		// Marking keeps existing chain points; clearing removes chains too.
		group.waypoints.forEach { if (mark) it.etherwarp = true else it.etherwarpKind = XclipsenWaypoint.EtherwarpKind.NONE }
		changed()
	}

	// endregion

	// region Views

	/** Switches the detail pane; the map and the share form also open the compact layer. */
	private fun showView(wanted: View) {
		val next = if (wanted == View.MAP && isSplit()) View.DETAILS else wanted
		// A message of the previous view does not carry over.
		clearStatus()
		view = next
		if (detailCanvas() == null) cancelOrderPick("Order picking cancelled: the map was hidden.")
		if (isSplit()) relayout()
		when (next) {
			View.DETAILS -> panel.setForm(selectionForm())
			View.MAP -> panel.setForm(null)
			View.SHARE -> {
				refreshShareNotes()
				panel.setForm(shareForm())
			}
		}
		if (next != View.DETAILS) openDetail()
		refreshDerived()
	}

	private fun openIslandMenu() {
		val entries = ArrayList<XclipsenContextMenu.Entry>(islands.size)
		for (island in islands) {
			entries += XclipsenContextMenu.Action(WaypointFeature.islandDisplayName(island), checked = island == selectedIsland) { selectIsland(island) }
		}
		openContextMenu(islandTool.left, islandTool.top + TOOL_SIZE + 2, entries)
	}

	private fun selectIsland(island: IslandType) {
		if (selectedIsland == island) return
		cancelOrderPick("")
		selectedIsland = island
		clearStatus()
		val first = selectFirstGroup()
		refreshList()
		selectItem(first?.let(::itemFor), open = false)
		mapView.centerOnSelection()
		if (view == View.SHARE) panel.setForm(shareForm())
		refreshDerived()
	}

	// endregion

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

	override fun selectedGroupIndex(): Int = selectedGroupIndex

	override fun selectedWaypointIndex(): Int = selectedWaypointIndex

	override fun select(groupIndex: Int, waypointIndex: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		if (expanded.add(group)) refreshList()
		val key: Any = group.waypoints.getOrNull(waypointIndex) ?: group
		selectItem(itemFor(key), open = false)
		list.ensureSelectedVisible()
	}

	override fun edit(groupIndex: Int, waypointIndex: Int) {
		select(groupIndex, waypointIndex)
		showView(View.DETAILS)
		openDetail()
	}

	override fun openEntry(key: String) = edit(key.substringBefore(':').toInt(), key.substringAfter(':').toInt())

	private fun pointAt(groupIndex: Int, waypointIndex: Int): XclipsenWaypoint? = groups.getOrNull(groupIndex)?.waypoints?.getOrNull(waypointIndex)

	override fun isMarked(groupIndex: Int, waypointIndex: Int): Boolean =
		list.marked().size > 1 && pointAt(groupIndex, waypointIndex)?.let(items::get)?.let(list::isMarked) == true

	override fun toggleMark(groupIndex: Int, waypointIndex: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		val point = group.waypoints.getOrNull(waypointIndex) ?: return
		if (expanded.add(group)) refreshList()
		markItem(itemFor(point), range = false)
	}

	override fun markPoints(points: List<Pair<Int, Int>>) {
		val found = points.mapNotNull { (group, index) -> pointAt(group, index)?.also { expanded += groups[group] } }
		refreshList()
		markRows(found)
		setStatus(if (found.size == 1) "Selected ${found[0].name.ifEmpty { "one waypoint" }}." else "Selected ${found.size} waypoints.", error = false)
	}

	override fun movePoints(groupIndex: Int, waypointIndex: Int, dx: Int, dz: Int, copy: Boolean) {
		// The point, or every marked one when it is one of them.
		val points = if (isMarked(groupIndex, waypointIndex)) pointsOf(list.marked()) else listOfNotNull(pointAt(groupIndex, waypointIndex))
		if (points.isEmpty() || dx == 0 && dz == 0) return
		var moved = points
		if (copy) {
			val target = owners[points.last()] ?: return
			if (!canAddWaypoints(target, points.size)) {
				setStatus("Failed: the waypoint limit has been reached.", error = true)
				return
			}
			moved = WaypointMoves.copy(points, target, after(target, points.last()))
		}
		for (point in moved) {
			point.x = (point.x + dx).coerceIn(WaypointFeature.MIN_COORDINATE, WaypointFeature.MAX_COORDINATE)
			point.z = (point.z + dz).coerceIn(WaypointFeature.MIN_COORDINATE, WaypointFeature.MAX_COORDINATE)
		}
		if (copy) structureChanged() else changed()
		if (copy) markRows(moved) else if (view == View.DETAILS) panel.reload()
	}

	override fun insertPoint(groupIndex: Int, index: Int, blockX: Int, blockZ: Int) {
		val group = groups.getOrNull(groupIndex) ?: return
		val height = group.waypoints.getOrNull(index)?.y ?: group.waypoints.lastOrNull()?.y
		createWaypoint(group, index, BlockPos(blockX, mapHeight(blockX, blockZ) ?: height ?: 0, blockZ))
	}

	override fun addPoint(blockX: Int, blockZ: Int) {
		val target = groups.getOrNull(selectedGroupIndex)?.takeIf { it.island == selectedIsland.name }
		val height = mapHeight(blockX, blockZ) ?: target?.waypoints?.lastOrNull()?.y ?: minecraft.player?.blockPosition()?.y ?: 0
		createWaypoint(target, null, BlockPos(blockX, height, blockZ))
	}

	/** The surface there, only on the island you are on and where its chunks are loaded. */
	private fun mapHeight(blockX: Int, blockZ: Int): Int? = minecraft.level?.takeIf { showsCurrentWorld() }?.let { WaypointMapTerrain.surfaceY(it, blockX, blockZ) }

	/** Marks the rows of [points] and shows their form. */
	private fun markRows(points: List<XclipsenWaypoint>) {
		list.mark(points.map(::itemFor))
		onListSelect(list.selected)
		list.ensureSelectedVisible()
	}

	override fun openWaypointMenu(groupIndex: Int, waypointIndex: Int, mouseX: Int, mouseY: Int) {
		if (isMarked(groupIndex, waypointIndex)) {
			openMarkedMenu(mouseX, mouseY)
			return
		}
		val group = groups.getOrNull(groupIndex) ?: return
		val waypoint = group.waypoints.getOrNull(waypointIndex) ?: return
		commit()
		val last = group.waypoints.lastIndex
		val items = ArrayList<XclipsenContextMenu.Entry>()
		items += XclipsenContextMenu.Action("Edit") { edit(groupIndex, waypointIndex) }
		items += XclipsenContextMenu.Action("Duplicate", enabled = canAddWaypoints(group, 1)) {
			group.waypoints.add(waypointIndex + 1, waypoint.copy())
			structureChanged()
			select(groupIndex, waypointIndex + 1)
		}
		items += XclipsenContextMenu.Separator
		for (kind in XclipsenWaypoint.EtherwarpKind.entries) {
			items += XclipsenContextMenu.Action(etherwarpLabel(kind), checked = kind == waypoint.etherwarpKind) {
				waypoint.etherwarpKind = kind
				changed()
			}
		}
		items += XclipsenContextMenu.Action("Names in world (group)", checked = group.showNames) {
			group.showNames = !group.showNames
			changed()
		}
		items += XclipsenContextMenu.Separator
		if (group.ordered) {
			items += XclipsenContextMenu.Action("Start route here", enabled = !dirty && waypoint.enabled) {
				val moved = WaypointFeature.setOrderedProgress(selectedIsland, islandGroupIndex(groupIndex), group.name, waypointIndex)
				if (moved) setStatus("Route '${group.name}' now continues at #${waypointIndex + 1}.", error = false) else setStatus(ROUTE_NOT_LOADED, error = true)
				refreshItemTexts()
			}
		}
		items += XclipsenContextMenu.Action("Move to top", enabled = waypointIndex > 0) { moveWaypointTo(group, waypointIndex, 0) }
		items += XclipsenContextMenu.Action("Move up", enabled = waypointIndex > 0) { moveWaypointTo(group, waypointIndex, waypointIndex - 1) }
		items += XclipsenContextMenu.Action("Move down", enabled = waypointIndex < last) { moveWaypointTo(group, waypointIndex, waypointIndex + 1) }
		items += XclipsenContextMenu.Action("Move to bottom", enabled = waypointIndex < last) { moveWaypointTo(group, waypointIndex, last) }
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Set to looked-at block", enabled = lookedAtBlock() != null) { setToLookedAt(waypoint) }
		items += XclipsenContextMenu.Action("Insert new waypoint after", enabled = canAddWaypoints(group, 1)) { createWaypoint(group, waypointIndex + 1, null) }
		items += XclipsenContextMenu.Action("Copy coordinates") { copyCoordinates(waypoint) }
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Delete", danger = true) {
			select(groupIndex, waypointIndex)
			deleteSelection()
		}
		openContextMenu(mouseX, mouseY, items)
	}

	override fun openMapMenu(blockX: Int, blockZ: Int, surfaceY: Int?, mouseX: Int, mouseY: Int) {
		val y = surfaceY ?: minecraft.player?.blockPosition()?.y ?: 0
		val target = groups.getOrNull(selectedGroupIndex)?.takeIf { it.island == selectedIsland.name }
		val items = ArrayList<XclipsenContextMenu.Entry>()
		items += XclipsenContextMenu.Action(
			"Add waypoint here ($blockX, $y, $blockZ)",
			enabled = if (target != null) canAddWaypoints(target, 1) else groups.size < WaypointFeature.MAX_GROUPS,
		) { createWaypoint(target, null, BlockPos(blockX, y, blockZ)) }
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Center on me", enabled = showsCurrentWorld() && minecraft.player != null) { mapView.centerOnPlayer() }
		items += XclipsenContextMenu.Action("Fit to selected group") { mapView.centerOnSelection() }
		openContextMenu(mouseX, mouseY, items)
	}

	override fun showsCurrentWorld(): Boolean = minecraft.level != null && LocationTracker.currentIsland == selectedIsland

	override fun routeProgress(groupIndex: Int): Int? {
		val group = groups.getOrNull(groupIndex)?.takeIf { it.ordered } ?: return null
		return if (dirty) null else WaypointFeature.orderedProgress(selectedIsland, islandGroupIndex(groupIndex), group.name)
	}

	override fun nextEtherwarpIndex(groupIndex: Int): Int? {
		val group = groups.getOrNull(groupIndex)?.takeIf { it.ordered } ?: return null
		return if (dirty) null else WaypointFeature.nextEtherwarpIndex(selectedIsland, islandGroupIndex(groupIndex), group.name)
	}

	override fun etherwarpRgb(): Int {
		val hex = mod.config().waypointEtherwarpColorHex
		if (hex != cachedEtherwarpHex) {
			cachedEtherwarpHex = hex
			cachedEtherwarpRgb = ClientColor.parseRgb(hex) ?: WaypointFeature.DEFAULT_ETHERWARP_RGB
		}
		return cachedEtherwarpRgb
	}

	override fun onOrderPickComplete() {
		finishOrderPick()
	}

	override fun onOrderPickCancel() {
		cancelOrderPick("Order picking cancelled.")
	}

	override fun startOrderPick() {
		groups.getOrNull(selectedGroupIndex)?.let(::startOrderPick)
	}

	override fun canPickOrder(): Boolean = (groups.getOrNull(selectedGroupIndex)?.waypoints?.size ?: 0) >= 2

	override fun onOrderPickChanged() {
		refreshIdleStatus()
	}

	override fun openChooser(items: List<XclipsenContextMenu.Entry>, mouseX: Int, mouseY: Int) {
		openContextMenu(mouseX, mouseY, items)
	}

	// endregion

	// region Group menu and order picking

	private fun openGroupMenu(group: XclipsenWaypointGroup, mouseX: Int, mouseY: Int) {
		commit()
		val groupIndex = groupIndexOf(group)
		val allEtherwarp = group.waypoints.isNotEmpty() && group.waypoints.all(XclipsenWaypoint::etherwarp)
		val anyEtherwarp = group.waypoints.any(XclipsenWaypoint::etherwarp)
		val allChained = anyEtherwarp && group.waypoints.filter(XclipsenWaypoint::etherwarp).all(XclipsenWaypoint::etherwarpChain)
		val items = ArrayList<XclipsenContextMenu.Entry>()
		items += XclipsenContextMenu.Action("Settings and rename") {
			showView(View.DETAILS)
			openDetail()
			nameSetting?.let(panel::focusTextLater)
		}
		items += XclipsenContextMenu.Action(
			"Duplicate group",
			enabled = groups.size < WaypointFeature.MAX_GROUPS && totalWaypoints() + group.waypoints.size <= WaypointFeature.MAX_WAYPOINTS,
		) {
			val copy = group.copy().also { it.name = uniqueGroupName("${group.name} copy") }
			groups.add(groupIndex + 1, copy)
			expanded += copy
			structureChanged()
			selectItem(itemFor(copy), open = false)
		}
		items += XclipsenContextMenu.Action(if (group in expanded) "Collapse" else "Expand") { onListExpand(itemFor(group)) }
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Ordered route", checked = group.ordered) {
			group.ordered = !group.ordered
			changed()
		}
		items += XclipsenContextMenu.Action("Set order on the map", enabled = group.waypoints.size >= 2) { startOrderPick(group) }
		if (group.ordered) {
			items += XclipsenContextMenu.Action("Reverse order", enabled = group.waypoints.size > 1) {
				group.waypoints.reverse()
				structureChanged()
			}
			items += XclipsenContextMenu.Action("Reset route", enabled = !dirty && group.waypoints.any(XclipsenWaypoint::enabled)) {
				val first = group.waypoints.indexOfFirst(XclipsenWaypoint::enabled)
				val reset = WaypointFeature.setOrderedProgress(selectedIsland, islandGroupIndex(groupIndex), group.name, first)
				if (reset) setStatus("Route '${group.name}' restarted at #${first + 1}.", error = false) else setStatus(ROUTE_NOT_LOADED, error = true)
				refreshItemTexts()
			}
			items += XclipsenContextMenu.Action("Whole route in world", checked = group.showFullRoute) {
				group.showFullRoute = !group.showFullRoute
				changed()
			}
			items += XclipsenContextMenu.Action("Line through all points", checked = group.routeLineThroughAll) {
				group.routeLineThroughAll = !group.routeLineThroughAll
				changed()
			}
		}
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action(if (allEtherwarp) "Unmark all etherwarp" else "Mark all etherwarp", enabled = group.waypoints.isNotEmpty()) {
			group.waypoints.forEach { if (allEtherwarp) it.etherwarpKind = XclipsenWaypoint.EtherwarpKind.NONE else it.etherwarp = true }
			changed()
		}
		items += XclipsenContextMenu.Action(if (allChained) "Unchain all etherwarps" else "Chain all etherwarps", enabled = anyEtherwarp) {
			group.waypoints.forEach { if (it.etherwarp) it.etherwarpChain = !allChained }
			changed()
		}
		items += XclipsenContextMenu.Action("Names in world", checked = group.showNames) {
			group.showNames = !group.showNames
			changed()
		}
		items += XclipsenContextMenu.Action("Only waypoints with a block", checked = group.requireBlock) {
			group.requireBlock = !group.requireBlock
			changed()
		}
		items += XclipsenContextMenu.Action("Use numbers as names", enabled = group.waypoints.isNotEmpty()) {
			group.waypoints.forEachIndexed { index, waypoint -> waypoint.name = (index + 1).toString() }
			changed()
			panel.reload()
			setStatus("Renamed ${group.waypoints.size} waypoints to their numbers; Ctrl+Z brings the names back.", error = false)
		}
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Export group to clipboard", enabled = group.waypoints.isNotEmpty() && !busy) {
			mod.copyWaypointsToClipboard(listOf(group)) { success, message -> setStatus(message, error = !success) }
		}
		items += XclipsenContextMenu.Action("Delete group", danger = true) {
			selectItem(itemFor(group), open = false)
			deleteSelection()
		}
		openContextMenu(mouseX, mouseY, items)
	}

	/** The menu of several marked rows; every entry acts on all of them. */
	private fun openMarkedMenu(mouseX: Int, mouseY: Int) {
		commit()
		val rows = list.marked()
		val points = pointsOf(rows)
		val items = ArrayList<XclipsenContextMenu.Entry>()
		val allEnabled = points.all(XclipsenWaypoint::enabled)
		items += XclipsenContextMenu.Action(if (allEnabled) "Switch off" else "Switch on", enabled = points.isNotEmpty()) {
			points.forEach { it.enabled = !allEnabled }
			changed()
		}
		for (kind in XclipsenWaypoint.EtherwarpKind.entries) {
			items += XclipsenContextMenu.Action(etherwarpLabel(kind), enabled = points.isNotEmpty(), checked = points.isNotEmpty() && points.all { it.etherwarpKind == kind }) {
				points.forEach { it.etherwarpKind = kind }
				changed()
			}
		}
		if (rows.first().key is XclipsenWaypoint) {
			items += XclipsenContextMenu.Separator
			items += XclipsenContextMenu.Action("Duplicate") { owners[points.last()]?.let { movePoints(points, it, after(it, points.last()), copy = true) } }
			items += XclipsenContextMenu.Action("Move to a new group", enabled = groups.size < WaypointFeature.MAX_GROUPS) { moveToNewGroup(points) }
			for (group in groups) {
				if (group.island != selectedIsland.name || points.all { owners[it] === group }) continue
				items += XclipsenContextMenu.Action("Move to ${group.name}") { movePoints(points, group, null, copy = false) }
			}
		}
		items += XclipsenContextMenu.Separator
		items += XclipsenContextMenu.Action("Delete ${markedTitle(rows)}", danger = true) { deleteSelection() }
		openContextMenu(mouseX, mouseY, items)
	}

	private fun etherwarpLabel(kind: XclipsenWaypoint.EtherwarpKind): String = when (kind) {
		XclipsenWaypoint.EtherwarpKind.NONE -> "No etherwarp"
		XclipsenWaypoint.EtherwarpKind.TARGET -> "Etherwarp target"
		XclipsenWaypoint.EtherwarpKind.CHAIN -> "Etherwarp chain (warps on)"
	}

	/** Shows the map and lets the points of [group] be clicked in their new order. */
	private fun startOrderPick(group: XclipsenWaypointGroup) {
		val groupIndex = groupIndexOf(group)
		if (groupIndex < 0) return
		selectItem(itemFor(group), open = false)
		if (detailCanvas() == null) showView(View.MAP)
		orderGroup = group
		clearKeyboardFocus()
		mapView.startOrderPick(groupIndex)
		mapView.centerOnSelection()
		clearStatus()
		refreshIdleStatus()
	}

	private fun finishOrderPick() {
		val group = orderGroup ?: return
		val groupIndex = mapView.orderGroupIndex
		val picked = mapView.pickedOrder.filter { picked -> group.waypoints.any { it === picked } }
		orderGroup = null
		mapView.stopOrderPick()
		if (groups.getOrNull(groupIndex) !== group || picked.isEmpty()) {
			setStatus(if (picked.isEmpty()) "No points clicked; the order is unchanged." else "Failed: the group changed while picking.", error = picked.isNotEmpty())
			refreshIdleStatus()
			return
		}
		val rest = group.waypoints.filter { waypoint -> picked.none { it === waypoint } }
		group.waypoints.clear()
		group.waypoints += picked
		group.waypoints += rest
		val madeOrdered = !group.ordered
		group.ordered = true
		expanded += group
		structureChanged()
		selectItem(itemFor(group), open = false)
		setStatus("New order set for ${picked.size} of ${group.waypoints.size} points${if (madeOrdered) "; the group is now an ordered route" else ""}.", error = false)
	}

	private fun cancelOrderPick(message: String) {
		if (orderGroup == null) return
		orderGroup = null
		mapView.stopOrderPick()
		if (message.isEmpty()) clearStatus() else setStatus(message, error = false)
		refreshIdleStatus()
	}

	// endregion

	// region Edits

	private fun createGroup(): XclipsenWaypointGroup? {
		val group = addGroup() ?: return null
		structureChanged()
		selectNew(group)
		return group
	}

	/** A new group after the selected one; the caller reports the change. */
	private fun addGroup(): XclipsenWaypointGroup? {
		if (groups.size >= WaypointFeature.MAX_GROUPS) {
			setStatus("Failed: the waypoint group limit has been reached.", error = true)
			return null
		}
		val group = XclipsenWaypointGroup().also {
			it.name = uniqueGroupName("New Group")
			it.island = selectedIsland.name
			it.waypointType = XclipsenWaypointType.from(mod.config().waypointDefaultType).serializedName
		}
		val insertAfter = selectedGroupIndex.takeIf { it in groups.indices && groups[it].island == selectedIsland.name }
		groups.add(if (insertAfter == null) groups.size else insertAfter + 1, group)
		expanded += group
		return group
	}

	/** Adds a waypoint to [target] (or the selected group, or a new one) at [insertAt] (or the end), at [position] or the looked-at block. */
	private fun createWaypoint(target: XclipsenWaypointGroup? = null, insertAt: Int? = null, position: BlockPos? = null) {
		if (totalWaypoints() >= WaypointFeature.MAX_WAYPOINTS) {
			setStatus("Failed: the waypoint limit has been reached.", error = true)
			return
		}
		val group = target?.takeIf { it.island == selectedIsland.name }
			?: groups.getOrNull(selectedGroupIndex)?.takeIf { it.island == selectedIsland.name }
			?: addGroup()
			?: return
		if (!canAddWaypoints(group, 1)) {
			setStatus("Failed: the waypoint limit has been reached.", error = true)
			return
		}
		val pos = position ?: lookedAtBlock() ?: minecraft.player?.blockPosition()
		val waypoint = XclipsenWaypoint().also {
			it.x = pos?.x ?: 0
			it.y = pos?.y ?: 0
			it.z = pos?.z ?: 0
			it.name = "Waypoint ${group.waypoints.size + 1}"
		}
		group.waypoints.add((insertAt ?: group.waypoints.size).coerceIn(0, group.waypoints.size), waypoint)
		expanded += group
		structureChanged()
		selectNew(waypoint)
		setStatus("Added ${waypoint.name} at ${waypoint.x}, ${waypoint.y}, ${waypoint.z}.", error = false)
	}

	/** Selects a new row and puts the cursor into its name in the form (the form view is kept while the map is shown). */
	private fun selectNew(key: Any) {
		val inForm = view != View.MAP
		if (view == View.SHARE) showView(View.DETAILS)
		selectItem(itemFor(key), open = inForm)
		list.ensureSelectedVisible()
		if (inForm) nameSetting?.let(panel::focusTextLater)
	}

	/** Deletes every marked row at once; the next row that is left is selected. */
	private fun deleteSelection() {
		val rows = list.marked()
		if (rows.isEmpty()) return
		cancelOrderPick("")
		val what = if (rows.size > 1) markedTitle(rows) else rows.first().key.let { if (it is XclipsenWaypointGroup) "the group ${it.name}" else (it as XclipsenWaypoint).name.ifEmpty { "the waypoint" } }
		val visible = list.visibleItems()
		val last = visible.indexOfLast { row -> rows.any { it === row } }
		val gone = rows.map { it.key }
		fun stays(row: XclipsenNebulaList.Item): Boolean = gone.none { it === row.key || it === (row.key as? XclipsenWaypoint)?.let(owners::get) }
		val level = rows.first().depth
		val block = owners[rows.last().key]
		// The next one of the same group or level, then the one before, then the group itself.
		val next = (visible.drop(last + 1).firstOrNull { stays(it) && it.depth == level && owners[it.key] === block }
			?: visible.take(last.coerceAtLeast(0)).lastOrNull { stays(it) && it.depth == level && owners[it.key] === block }
			?: block?.let(::itemFor)?.takeIf(::stays)
			?: visible.firstOrNull(::stays))?.key
		groups.removeAll { group -> gone.any { it === group } }
		for (group in groups) group.waypoints.removeAll { point -> gone.any { it === point } }
		structureChanged()
		selectItem(next?.let(::itemFor), open = false)
		setStatus("Deleted $what. Ctrl+Z takes it back.", error = false)
	}

	/** The points of [rows]: a marked group stands for all of its points. */
	private fun pointsOf(rows: List<XclipsenNebulaList.Item>): List<XclipsenWaypoint> = rows.flatMap { row ->
		when (val key = row.key) {
			is XclipsenWaypointGroup -> key.waypoints.toList()
			is XclipsenWaypoint -> listOf(key)
			else -> emptyList()
		}
	}

	/** The point of [group] after [point], or null at the end. */
	private fun after(group: XclipsenWaypointGroup, point: XclipsenWaypoint): XclipsenWaypoint? =
		group.waypoints.getOrNull(group.waypoints.indexOfFirst { it === point } + 1)

	/** Moves (or with [copy] copies) [points] into [target] before [before] (null: at its end) and keeps them marked. */
	private fun movePoints(points: List<XclipsenWaypoint>, target: XclipsenWaypointGroup, before: XclipsenWaypoint?, copy: Boolean) {
		if (points.isEmpty()) return
		val sources = points.mapNotNull { owners[it]?.name }.distinct()
		val fromOutside = points.any { owners[it] !== target }
		val placed = when {
			!copy -> if (WaypointMoves.move(groups, points, target, before)) points else null
			canAddWaypoints(target, points.size) -> WaypointMoves.copy(points, target, before)
			else -> null
		}
		if (placed == null) {
			refreshList()
			setStatus("Failed: ${target.name} has no room for ${points.size} more waypoints.", error = true)
			return
		}
		expanded += target
		structureChanged()
		markRows(placed)
		val what = if (placed.size == 1) placed[0].name.ifEmpty { "the waypoint" } else "${placed.size} waypoints"
		when {
			copy -> setStatus("Copied $what to ${target.name}.", error = false)
			fromOutside -> setStatus("Moved $what from ${sources.joinToString(" and ")} to ${target.name}.", error = false)
		}
	}

	private fun moveToNewGroup(points: List<XclipsenWaypoint>) {
		if (points.size > WaypointFeature.MAX_WAYPOINTS_PER_GROUP) {
			setStatus("Failed: a group holds at most ${WaypointFeature.MAX_WAYPOINTS_PER_GROUP} waypoints.", error = true)
			return
		}
		addGroup()?.let { movePoints(points, it, null, copy = false) }
	}

	/** Moves (or copies) whole groups before [before] (null: to the end of the island). */
	private fun dropGroups(moved: List<XclipsenWaypointGroup>, before: XclipsenWaypointGroup?, copy: Boolean) {
		if (copy && (groups.size + moved.size > WaypointFeature.MAX_GROUPS || totalWaypoints() + moved.sumOf { it.waypoints.size } > WaypointFeature.MAX_WAYPOINTS)) {
			setStatus("Failed: the waypoint limit has been reached.", error = true)
			return
		}
		val anchor = if (before == null || copy) before else groups.drop(groupIndexOf(before)).firstOrNull { group -> group.island == selectedIsland.name && moved.none { it === group } }
		val placed = if (copy) moved.map { group -> group.copy().also { it.name = uniqueGroupName("${group.name} copy") } } else moved
		if (!copy) groups.removeAll { group -> moved.any { it === group } }
		groups.addAll(anchor?.let(::groupIndexOf)?.takeIf { it >= 0 } ?: groups.size, placed)
		structureChanged()
		list.mark(placed.map(::itemFor))
		onListSelect(list.selected)
	}

	/** Moves the marked points of one group one place up or down. */
	private fun stepSelection(direction: Int) {
		val points = list.marked().mapNotNull { it.key as? XclipsenWaypoint }
		val group = points.firstOrNull()?.let(owners::get) ?: return
		if (points.any { owners[it] !== group } || !WaypointMoves.step(group, points, direction)) return
		structureChanged()
		markRows(points)
	}

	private fun moveWaypointTo(group: XclipsenWaypointGroup, fromIndex: Int, toIndex: Int) {
		if (fromIndex !in group.waypoints.indices) return
		val target = toIndex.coerceIn(0, group.waypoints.lastIndex)
		if (target == fromIndex) return
		val waypoint = group.waypoints.removeAt(fromIndex)
		group.waypoints.add(target, waypoint)
		structureChanged()
		select(groupIndexOf(group), target)
	}

	private fun setToLookedAt(waypoint: XclipsenWaypoint) {
		val pos = lookedAtBlock() ?: return
		waypoint.x = pos.x
		waypoint.y = pos.y
		waypoint.z = pos.z
		positionChanged(waypoint)
		setStatus("Moved ${waypoint.name.ifEmpty { "the waypoint" }} to ${pos.x}, ${pos.y}, ${pos.z}.", error = false)
	}

	/** After a waypoint moved outside its form: the form's coordinate fields read the model again. */
	private fun positionChanged(waypoint: XclipsenWaypoint) {
		if (view == View.DETAILS && list.selected?.key === waypoint) panel.reload()
		changed()
	}

	private fun copyCoordinates(waypoint: XclipsenWaypoint) {
		val text = "${waypoint.x} ${waypoint.y} ${waypoint.z}"
		minecraft.keyboardHandler.clipboard = text
		setStatus("Copied $text.", error = false)
	}

	// endregion

	// region Import and export

	private fun importClipboard(format: WaypointImportFormat) {
		if (busy) return
		busy = true
		setStatus("Importing ${format.displayName} waypoint data...", error = false)
		mod.decodeWaypointsFromClipboard(format, selectedIsland) { result ->
			busy = false
			when (result) {
				is WaypointFeature.ImportResult.Failure -> setStatus(result.message, error = true)
				is WaypointFeature.ImportResult.Success -> {
					val before = groups.size
					val appended = WaypointFeature.appendImportedGroups(groups, result.groups, selectedIsland.takeIf { overrideIsland }, sortWaypoints)
					for (group in groups.drop(before)) {
						expanded += group
						exportSelection += group.waypoints
					}
					structureChanged()
					if (view == View.SHARE) panel.setForm(shareForm(), keepState = true)
					val skipped = if (appended.waypointsSkipped > 0) "; ${appended.waypointsSkipped} skipped" else ""
					setStatus("Imported ${appended.waypointsAdded} waypoints in ${appended.groupsAdded} groups$skipped.", error = appended.groupsAdded == 0)
				}
			}
		}
	}

	private fun exportClipboard() {
		if (busy) return
		val chosen = groups.asSequence()
			.filter { it.island == selectedIsland.name }
			.map { group -> group.copy().also { copy -> copy.waypoints = group.waypoints.filter(exportSelection::contains).map(XclipsenWaypoint::copy).toMutableList() } }
			.filter { it.waypoints.isNotEmpty() }
			.toList()
		busy = true
		setStatus("Exporting the chosen waypoints...", error = false)
		mod.copyWaypointsToClipboard(chosen) { success, message ->
			busy = false
			setStatus(message, error = !success)
		}
	}

	private fun setGroupExport(group: XclipsenWaypointGroup, on: Boolean) {
		if (on) exportSelection += group.waypoints else group.waypoints.forEach(exportSelection::remove)
		refreshShareNotes()
	}

	private fun setWaypointExport(group: XclipsenWaypointGroup, waypoint: XclipsenWaypoint, on: Boolean) {
		if (on) exportSelection += waypoint else exportSelection -= waypoint
		refreshShareNotes()
	}

	private fun refreshShareNotes() {
		exportCounts.clear()
		var total = 0
		var chosen = 0
		for (group in groups) {
			if (group.island != selectedIsland.name) continue
			val count = group.waypoints.count(exportSelection::contains)
			exportCounts[group] = count
			total += group.waypoints.size
			chosen += count
		}
		val island = WaypointFeature.islandDisplayName(selectedIsland)
		importNote = if (overrideIsland) "Clipboard waypoints become new groups on $island." else "Clipboard waypoints become new groups on their own island."
		exportNote = if (total == 0) "No waypoints on $island to export." else "$chosen of $total waypoints on $island chosen."
	}

	// endregion

	// region Derived state

	/** After a finished edit that keeps the rows, such as a menu entry: shown and saved at once, as one undo step. */
	private fun changed() {
		markChanged()
		// A wipe over several checkboxes is one step, made when it ends.
		if (!isChecking()) commit()
	}

	/** After an edit that may still go on (typing, a slider): shown at once, saved a moment after the last one. */
	private fun markChanged() {
		orderGroup?.let { group ->
			if (groups.getOrNull(mapView.orderGroupIndex) !== group) {
				orderGroup = null
				mapView.stopOrderPick()
			}
		}
		dirty = !edits.history.current.state.matches(groups)
		saveDelay = if (dirty) SAVE_DELAY_TICKS else 0
		refreshItemTexts()
		refreshDerived()
	}

	/** After groups or waypoints were added, removed or reordered: the rows are rebuilt first. */
	private fun structureChanged() {
		refreshList()
		changed()
	}

	/** Rebuilds the rows of the shown island; a selection that vanished (e.g. a collapsed waypoint) moves to its group. */
	private fun refreshList() {
		val previous = list.selected
		val previousOwner = (previous?.key as? XclipsenWaypoint)?.let(owners::get)
		owners.clear()
		val rows = ArrayList<XclipsenNebulaList.Item>()
		for (group in groups) {
			if (group.island != selectedIsland.name) continue
			rows += itemFor(group)
			val open = group in expanded
			for (waypoint in group.waypoints) {
				owners[waypoint] = group
				if (open) rows += itemFor(waypoint)
			}
		}
		val live: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
		rows.forEach { live += it.key }
		items.keys.retainAll(live)
		list.setItems(rows)
		refreshItemTexts()
		if (previous != null && list.selected == null) {
			val fallback = (previous.key as? XclipsenWaypoint)?.let { owners[it] ?: previousOwner }?.takeIf { it in groups }?.let(::itemFor)
				?: rows.firstOrNull()
			if (fallback != null && fallback.key in live) selectItem(fallback, open = false) else onListSelect(null)
		}
		syncSelection()
	}

	/** Titles, subtitles, checkboxes and markers of every row; called on changes and when the live route moved. */
	private fun refreshItemTexts() {
		val etherwarpColor = (0xFF shl 24) or etherwarpRgb()
		for (groupIndex in groups.indices) {
			val group = groups[groupIndex]
			if (group.island != selectedIsland.name) continue
			val groupItem = items[group] ?: continue
			val progress = if (group.ordered) routeProgress(groupIndex) else null
			val enabledCount = group.waypoints.count(XclipsenWaypoint::enabled)
			groupItem.title = group.name
			groupItem.subtitle = groupSummary(group, enabledCount, progress)
			groupItem.expanded = group in expanded
			groupItem.check = when {
				group.waypoints.isNotEmpty() && enabledCount == group.waypoints.size -> XclipsenNebulaControls.Check.ON
				enabledCount > 0 -> XclipsenNebulaControls.Check.PARTIAL
				else -> XclipsenNebulaControls.Check.OFF
			}
			groupItem.tooltip = GROUP_TOOLTIP
			groupItem.freeDrag = true
			if (group !in expanded) continue
			val nextEtherwarp = if (progress != null) nextEtherwarpIndex(groupIndex) else null
			for (index in group.waypoints.indices) {
				val waypoint = group.waypoints[index]
				val item = items[waypoint] ?: continue
				item.depth = 1
				item.title = waypointLabel(group, index, waypoint)
				item.subtitle = "${waypoint.x} ${waypoint.y} ${waypoint.z}"
				item.check = if (waypoint.enabled) XclipsenNebulaControls.Check.ON else XclipsenNebulaControls.Check.OFF
				item.dimmed = !waypoint.enabled
				item.swatch = ClientColor.parseRgb(waypoint.colorHex) ?: WAYPOINT_FALLBACK_RGB
				item.marker = when {
					progress == index -> HERE_MARKER
					nextEtherwarp == index -> NEXT_MARKER
					waypoint.etherwarpChain -> CHAIN_MARKER
					waypoint.etherwarp -> ETHERWARP_MARKER
					else -> ""
				}
				item.markerColor = if (progress == index) 0 else etherwarpColor
				item.freeDrag = true
				item.tooltip = WAYPOINT_TOOLTIP
			}
		}
		list.invalidateText()
		progressSignature = routeSignature()
	}

	/** Caption, subtitle, the compact layer's title, the group's etherwarp count and the standing status note. */
	private fun refreshDerived() {
		var groupCount = 0
		var waypointCount = 0
		for (group in groups) {
			if (group.island != selectedIsland.name) continue
			groupCount++
			waypointCount += group.waypoints.size
		}
		caption = WaypointFeature.islandDisplayName(selectedIsland)
		setSubtitle(
			buildString {
				append(groupCount).append(if (groupCount == 1) " group · " else " groups · ")
				append(waypointCount).append(if (waypointCount == 1) " waypoint" else " waypoints")
				if (!mod.config().waypointsModuleEnabled) append(" · Waypoints module is off")
			},
		)
		val selected = list.selected
		detailTitle = when (view) {
			View.MAP -> "Map · ${WaypointFeature.islandDisplayName(selectedIsland)}"
			View.SHARE -> "Import and export"
			View.DETAILS -> selected?.title.orEmpty()
		}
		selectedEtherwarpCount = (selected?.key as? XclipsenWaypointGroup)?.waypoints?.count(XclipsenWaypoint::etherwarp) ?: 0
		refreshIdleStatus()
	}

	private fun refreshIdleStatus() {
		val picking = orderGroup
		val message = when {
			picking != null -> "Click the points of ${picking.name} in order: ${mapView.pickedOrder.size}/${picking.waypoints.size} · right-click undoes · Enter finishes · Esc cancels"
			detailCanvas() != null -> "Drag points, or a line to add one · double-click adds · Shift+drag marks · Alt copies"
			else -> ""
		}
		setIdleStatus(message, error = false)
	}

	private fun groupSummary(group: XclipsenWaypointGroup, enabledCount: Int, progress: Int?): String = buildString {
		if (group.ordered) append(if (progress == null) "Route · " else "Route at #${progress + 1} · ")
		append(enabledCount).append('/').append(group.waypoints.size)
	}

	private fun waypointLabel(group: XclipsenWaypointGroup, index: Int, waypoint: XclipsenWaypoint): String {
		val name = waypoint.name.ifEmpty { "(unnamed)" }
		return if (group.ordered) "#${index + 1} $name" else name
	}

	/** The live position of every ordered route on the island, as one number that changes when any of them moves. */
	private fun routeSignature(): Long {
		var signature = 17L
		for (index in groups.indices) {
			if (groups[index].island != selectedIsland.name || !groups[index].ordered) continue
			signature = signature * 31 + (routeProgress(index) ?: -1)
		}
		return signature
	}

	/** The selection as indices into [groups] for the map, after the list or the selection changed. */
	private fun syncSelection() {
		when (val key = list.selected?.key) {
			is XclipsenWaypointGroup -> {
				selectedGroupIndex = groupIndexOf(key)
				selectedWaypointIndex = -1
			}
			is XclipsenWaypoint -> {
				val group = owners[key]
				selectedGroupIndex = group?.let(::groupIndexOf) ?: -1
				selectedWaypointIndex = group?.waypoints?.indexOfFirst { it === key } ?: -1
			}
			else -> {
				selectedGroupIndex = -1
				selectedWaypointIndex = -1
			}
		}
	}

	// endregion

	// region Persistence

	/** Saves what changed since the last step and makes it an undo step; true when nothing is left to save. */
	private fun commit(): Boolean {
		saveDelay = 0
		if (!dirty) return true
		if (!write()) return false
		edits.history.record(Step(WaypointState.of(groups, edits.history.current.state), selectedIsland))
		dirty = false
		refreshItemTexts()
		refreshDerived()
		return true
	}

	/** Writes the groups into the config; the other waypoint options belong to the ClickGUI and stay as they are. */
	private fun write(): Boolean {
		if (Minecraft.getInstance().user.profileId != profileId) {
			setStatus("Profile changed; reopen Waypoints before saving.", error = true)
			return false
		}
		val config = mod.config().copy()
		config.waypointFormatVersion = BridgeConfigManager.WAYPOINT_FORMAT_VERSION
		config.waypointGroups = WaypointFeature.normalizeGroups(groups.map(XclipsenWaypointGroup::copy).toMutableList())
		try {
			mod.saveAndApplyConfig(config)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save waypoint settings", exception)
			setStatus("Failed to save waypoint settings. Close again to leave without them.", error = true)
			return false
		}
		closeFailed = false
		notifyParentConfigChanged()
		return true
	}

	/** One undo step: the groups after a change and the island it was made on. */
	private class Step(val state: WaypointState, val island: IslandType?)

	/** The working groups and their undo steps; kept after closing, so reopening the editor can still undo. */
	private class Edits(val profileId: UUID, val groups: MutableList<XclipsenWaypointGroup>) {
		val history = UndoHistory(Step(WaypointState.of(groups), null))
	}

	// endregion

	// region Small helpers

	private fun itemFor(key: Any): XclipsenNebulaList.Item = items.getOrPut(key) { XclipsenNebulaList.Item(key) }

	private fun groupIndexOf(group: XclipsenWaypointGroup): Int = groups.indexOfFirst { it === group }

	private fun totalWaypoints(): Int = groups.sumOf { it.waypoints.size }

	/** Position of [groupIndex] among the groups of the shown island, matching the saved runtime routes while nothing is unsaved. */
	private fun islandGroupIndex(groupIndex: Int): Int {
		var count = 0
		for (index in 0 until groupIndex.coerceAtMost(groups.size)) if (groups[index].island == selectedIsland.name) count++
		return count
	}

	/** The first group of the shown island, or [wanted] there, expanded; select it after [refreshList], which syncs the indices. */
	private fun selectFirstGroup(wanted: Int = -1): XclipsenWaypointGroup? {
		val first = (groups.getOrNull(wanted) ?: groups.firstOrNull { it.island == selectedIsland.name })?.takeIf { it.island == selectedIsland.name } ?: return null
		expanded += first
		return first
	}

	private fun preferredIsland(): IslandType {
		val current = LocationTracker.currentIsland
		if (current in islands) return current
		return groups.firstNotNullOfOrNull { WaypointFeature.parseIsland(it.island) } ?: IslandType.HUB
	}

	private fun canAddWaypoints(group: XclipsenWaypointGroup, count: Int): Boolean =
		group.waypoints.size + count <= WaypointFeature.MAX_WAYPOINTS_PER_GROUP && totalWaypoints() + count <= WaypointFeature.MAX_WAYPOINTS

	/** The block under the crosshair, only while you are on the island the editor shows. */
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

	private fun cleanName(value: String): String = value.filterNot(Char::isISOControl).replace(WHITESPACE, " ").trim()

	// endregion

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenWaypointScreen")
		val WHITESPACE = Regex("\\s+")
		val GROUP_TOOLTIP: Component = Component.literal("Drag to reorder. Double-click to expand or collapse, right-click for more actions.")
		val WAYPOINT_TOOLTIP: Component = Component.literal("Drag to reorder or into another group (Alt copies). Ctrl or Shift marks several, right-click for more.")
		/** The editor's last working state (client thread only). */
		private var lastEdits: Edits? = null
		/** A field or slider saves this long after its last change. */
		const val SAVE_DELAY_TICKS = 10
		/** Refresh the live route numbers in the rows about once a second. */
		const val PROGRESS_CHECK_TICKS = 20
		const val OPACITY_STEP = 0.05
		const val ETHERWARP_MARKER = "Warp"
		/** Etherwarp chain point: the keybind warps on from here. */
		const val CHAIN_MARKER = "Chain"
		/** The live route continues at this point. */
		const val HERE_MARKER = "Here"
		/** The etherwarp keybind warps here next. */
		const val NEXT_MARKER = "Next"
		/** The waypoint model's default green, for a colour that does not parse. */
		const val WAYPOINT_FALLBACK_RGB = 0x00FF00
		const val COORDINATE_MESSAGE = "Coordinates are outside world bounds."
		const val ROUTE_NOT_LOADED = "Failed: the route is not loaded; enable the module and save first."
		const val ORDERED_DESCRIPTION = "An ordered group is a route: it shows the next waypoint and numbers the points."
		const val NAMES_DESCRIPTION = "Draw waypoint names in the world. Off keeps the names for the editor; route numbers stay visible."
		const val WHOLE_ROUTE_DESCRIPTION = "Ordered groups: draw every waypoint with its number instead of only the previous, current and next one."
		const val LINE_THROUGH_ALL_DESCRIPTION = "Ordered groups: draw the route line through every waypoint in order (needs the route line option)."
		const val REQUIRE_BLOCK_DESCRIPTION = "Only show waypoints that have a block in them; an ordered route skips the ones whose block is gone " +
			"(air, water or lava). Waypoints in unloaded chunks count as present."
		const val ETHERWARP_DESCRIPTION = "Etherwarp: in an ordered group the Etherwarp waypoint keybind looks at this block and warps on top. " +
			"Etherwarp chain: after warping here it warps straight on to the next waypoint when that is an etherwarp waypoint too " +
			"(press the key again to stop)."
	}
}
