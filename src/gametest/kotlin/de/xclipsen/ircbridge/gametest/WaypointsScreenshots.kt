package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.WaypointScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenWaypoint
import de.xclipsen.ircbridge.XclipsenWaypointGroup
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The Waypoints editor on the Nebula sub-screen base: the group tree with a group form, the Route tab, order picking
 * on the map, the map with its menu, a waypoint form and its right-click menu, the share view (Import and Export), an
 * armed Delete and Escape back to the ClickGUI; the compact layout (GUI scale 3 at 1280x720); and the module's options
 * in the ClickGUI. Waypoint groups are seeded into the local config only; nothing is sent.
 */
object WaypointsScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 3
	/** From the left of a waypoint's row to the middle of its checkbox. */
	private const val CHECK_LEFT = 24.0
	/** The names of the showcase route in their order. */
	private const val POINT_ORDER = "Start, Barn, Field edge, Hill, Pond, Back gate"
	private const val LAYER_TICKS = 8

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "waypoints",
			description = "Waypoints: group form and Route tab, order picking, the map and its menu, a waypoint form and menu, " +
				"Import and Export, an armed Delete and Escape back to the ClickGUI",
			script = { waypointsTour() },
		) { client -> openWaypoints(client) }

		screens.register(
			name = "waypoints-compact",
			description = "Waypoints in the compact layout (run at GUI scale 3 at 1280x720): the list, a waypoint's detail layer and the map layer",
			script = { compactTour() },
		) { client -> openWaypoints(client) }

		screens.register(
			name = "waypoints-options",
			description = "The Waypoints module's options in the Nebula ClickGUI: its General and Etherwarp groups",
			needsWorld = true,
			script = { optionsTour() },
		) { client -> openOptions(client) }
	}

	/** Replaces the local waypoint groups with showcase groups and opens the editor without a parent, as the command does. */
	private fun openWaypoints(client: Minecraft): Screen {
		val mod = seed()
		return WaypointScreen(null, mod)
	}

	private fun openOptions(client: Minecraft): Screen {
		val mod = seed()
		val config = mod.config().copy()
		config.uiLastCategory = "VISUALS"
		config.uiLastSection = "WAYPOINTS"
		config.waypointEtherwarpEnabled = true
		mod.saveAndApplyConfig(config)
		return XclipsenNebulaScreen(client.gui.screen(), mod)
	}

	private fun seed(): XclipsenIrcBridgeClient {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		val config = mod.config().copy()
		config.waypointsModuleEnabled = true
		config.waypointFormatVersion = BridgeConfigManager.WAYPOINT_FORMAT_VERSION
		config.waypointGroups = showcaseGroups()
		mod.saveAndApplyConfig(config)
		return mod
	}

	private fun showcaseGroups(): MutableList<XclipsenWaypointGroup> = mutableListOf(
		group("Wheat route", IslandType.HUB, ordered = true).also { group ->
			group.waypoints = mutableListOf(
				waypoint("Start", -3, 70, -69, "#55FF55"),
				waypoint("Barn", 22, 72, -40, "#55FF55", kind = XclipsenWaypoint.EtherwarpKind.CHAIN),
				waypoint("Field edge", 46, 75, -8, "#55FF55", kind = XclipsenWaypoint.EtherwarpKind.TARGET),
				waypoint("Hill", 61, 80, 25, "#FFAA00"),
				waypoint("Pond", 31, 78, 56, "#55FFFF", enabled = false),
				waypoint("Back gate", -12, 74, 41, "#FFAA00"),
			)
		},
		group("Shops", IslandType.HUB, ordered = false).also { group ->
			group.waypoints = mutableListOf(
				waypoint("Builder", -40, 70, -82, "#FF55FF"),
				waypoint("Builder roof", -40, 92, -82, "#FF55FF"),
				waypoint("Farm merchant", -58, 70, -96, "#FFFF55", enabled = false),
			)
		},
		group("Commissions", IslandType.DWARVEN_MINES, ordered = false).also { group ->
			group.waypoints = mutableListOf(waypoint("Forge", 0, 149, -69, "#FF5555"))
		},
	)

	private fun group(name: String, island: IslandType, ordered: Boolean): XclipsenWaypointGroup = XclipsenWaypointGroup().also {
		it.name = name
		it.island = island.name
		it.ordered = ordered
	}

	private fun waypoint(
		name: String,
		x: Int,
		y: Int,
		z: Int,
		color: String,
		enabled: Boolean = true,
		kind: XclipsenWaypoint.EtherwarpKind = XclipsenWaypoint.EtherwarpKind.NONE,
	): XclipsenWaypoint = XclipsenWaypoint().also {
		it.name = name
		it.x = x
		it.y = y
		it.z = z
		it.colorHex = color
		it.enabled = enabled
		it.etherwarpKind = kind
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.waypointsTour() {
		if (view() != "DETAILS") throw AssertionError("The editor opened on ${view()}, not the form")
		parkAndCapture("list")

		clickTab("Route")
		parkAndCapture("group-route")

		val canvas = sub { it.canvasBox() }
		val setOrderX = sub {
			val button = (Reflect.get(Reflect.get(it.screen, "mapView")!!, "viewButtons") as List<*>).last()!!
			((Reflect.get(button, "left") as Int) + (Reflect.get(button, "right") as Int)) / 2.0
		}
		click(setOrderX, canvas.top + 12.0)
		waitTicks(SETTLE_TICKS)
		if (field("orderGroup") == null) throw AssertionError("Set order started no order pick")
		onClient { client ->
			val screen = client.gui.screen()!!
			val mapView = Reflect.get(screen, "mapView")!!
			val group = Reflect.get(screen, "orderGroup") as XclipsenWaypointGroup
			Reflect.call(mapView, "pickWaypoint", group, group.waypoints[2])
			Reflect.call(mapView, "pickWaypoint", group, group.waypoints[0])
		}
		parkAndCapture("order-pick")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (field("orderGroup") != null) throw AssertionError("Escape did not cancel the order pick")
		parkAndCapture("map")

		val area = sub { it.canvasBox() }
		click(area.left + 24.0, area.bottom - 34.0, InputConstants.MOUSE_BUTTON_RIGHT)
		waitTicks(SETTLE_TICKS)
		if (!menuOpen()) throw AssertionError("Right-clicking the map opened no menu")
		capture("map-menu")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (menuOpen()) throw AssertionError("Escape did not close the map menu")

		val row = sub { it.listItemBox(2) }
		click(row.centerX, row.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("waypoint-form")

		click(row.centerX, row.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
		waitTicks(SETTLE_TICKS)
		if (!menuOpen()) throw AssertionError("Right-clicking a waypoint opened no menu")
		capture("context-menu")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (menuOpen()) throw AssertionError("Escape did not close the waypoint menu")

		clickTool("Share")
		if (view() != "SHARE") throw AssertionError("Share did not open the share view")
		parkAndCapture("share")
		clickTab("Export")
		parkAndCapture("share-export")
		clickTool("Share")

		mapGestures()
		wipeChecks()
		resize()
		markAndDrag()

		// The two points are still marked after the undo, so Delete takes both.
		clickFooter("Delete")
		waitTicks(SETTLE_TICKS)
		if (pointCounts().joinToString() != "4, 3") throw AssertionError("Delete left ${pointCounts()} points")
		parkAndCapture("deleted")
		undo("6, 3")

		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		val back = onClient { client -> client.gui.screen() }
		if (back !is XclipsenNebulaScreen) throw AssertionError("Escape went to ${back?.javaClass?.name}, not the ClickGUI")
		val selected = onClient { (Reflect.get(back, "openSection") as Enum<*>?)?.name }
		if (selected != "WAYPOINTS") throw AssertionError("The ClickGUI opened on $selected, not on Waypoints")
		parkAndCapture("back")
	}

	/** Marks two points, drags both to another place (into the next group where the list shows it) and takes it back. */
	private fun ScreenshotDriver.markAndDrag() {
		val first = sub { it.listItemBox(2) }
		val second = sub { it.listItemBox(3) }
		click(first.centerX, first.centerY)
		waitTicks(SETTLE_TICKS)
		clickWith(InputConstants.MOD_CONTROL, second.centerX, second.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("marked")
		val listBottom = sub { Reflect.int(it.screen, "listBottom") }
		val nextGroup = sub { it.listItemBox(7) }
		val intoGroup = nextGroup.bottom + 1 < listBottom
		val target = if (intoGroup) nextGroup else sub { it.listItemBox(5) }
		drag(Pair(second.centerX, second.centerY), Pair(second.centerX + 30, target.bottom + 1.0)) { capture("drag") }
		waitTicks(SETTLE_TICKS)
		parkAndCapture("dropped")
		val wanted = if (intoGroup) "4, 5" else "6, 3"
		if (pointCounts().joinToString() != wanted) throw AssertionError("The drop left ${pointCounts()} points, not $wanted")
		val order = onClient { XclipsenIrcBridgeClient.instance!!.config().waypointGroups[0].waypoints.joinToString { it.name } }
		if (order == POINT_ORDER) throw AssertionError("The drop was not saved")
		undo("6, 3")
		val restored = onClient { XclipsenIrcBridgeClient.instance!!.config().waypointGroups[0].waypoints.joinToString { it.name } }
		if (restored != POINT_ORDER) throw AssertionError("Undo left the order $restored")
	}

	/** A frame, a drag of several points, a point pulled out of a line and drags between the map and the list, each taken back. */
	private fun ScreenshotDriver.mapGestures() {
		val start = points(0)
		val first = mapPlace(0, 0)
		val second = mapPlace(0, 1)
		val box = Pair(min(first.first, second.first) - 12, min(first.second, second.second) - 12)
		val boxEnd = Pair(max(first.first, second.first) + 12, max(first.second, second.second) + 12)
		drag(box, boxEnd, InputConstants.MOD_SHIFT) { capture("map-frame") }
		waitTicks(SETTLE_TICKS)
		val marked = sub { (Reflect.call(Reflect.get(it.screen, "list")!!, "marked") as List<*>).size }
		if (marked != 2) throw AssertionError("The frame marked $marked points, not 2")
		drag(first, Pair(first.first + 40, first.second + 10)) { capture("map-drag") }
		waitTicks(SETTLE_TICKS)
		val moved = points(0)
		if (moved[0] == start[0] || moved[1] == start[1] || moved.drop(2) != start.drop(2)) throw AssertionError("Dragging two marked points left $moved")
		undo("6, 3")
		if (points(0) != start) throw AssertionError("Undo left ${points(0)}")

		val from = mapPlace(0, 2)
		val to = mapPlace(0, 3)
		val middle = Pair((from.first + to.first) / 2, (from.second + to.second) / 2)
		drag(middle, Pair(middle.first + 50, middle.second)) { capture("map-pull") }
		waitTicks(SETTLE_TICKS)
		val longer = points(0)
		if (longer.size != 7 || longer.filterIndexed { index, _ -> index != 3 } != start) throw AssertionError("Pulling a point out of the line left $longer")
		undo("6, 3")

		val shops = sub { it.listItemBox(7) }
		drag(mapPlace(0, 3), Pair(shops.centerX, shops.bottom + 1.0)) { capture("map-to-list") }
		waitTicks(SETTLE_TICKS)
		if (pointCounts().joinToString() != "5, 4") throw AssertionError("Dragging a map point into the next group left ${pointCounts()} points")
		undo("6, 3")

		// In a narrow window the last drag scrolled the list.
		val row = sub {
			Reflect.call(Reflect.get(it.screen, "list")!!, "scrollBy", -1_000)
			it.listItemBox(4)
		}
		val target = mapPlace(0, 2).let { Pair(it.first + 60, it.second) }
		drag(Pair(row.centerX, row.centerY), target) { capture("list-to-map") }
		waitTicks(SETTLE_TICKS)
		if (points(0)[3] == start[3]) throw AssertionError("Dragging a row onto the map did not move its point")
		undo("6, 3")
		if (points(0) != start) throw AssertionError("The last undo left ${points(0)}")
	}

	/** Holds the button on one checkbox and wipes over the next two. */
	private fun ScreenshotDriver.wipeChecks() {
		sub { Reflect.call(Reflect.get(it.screen, "list")!!, "scrollBy", -1_000) }
		val boxes = (1..3).map { index -> sub { it.listItemBox(index) } }
		val x = boxes[0].left + CHECK_LEFT
		drag(Pair(x, boxes[0].centerY), Pair(x, boxes[2].centerY)) { capture("wipe-checks") }
		waitTicks(SETTLE_TICKS)
		val enabled = onClient { XclipsenIrcBridgeClient.instance!!.config().waypointGroups[0].waypoints.map { it.enabled } }
		if (enabled.take(4) != listOf(false, false, false, true)) throw AssertionError("The wipe left $enabled")
		repeat(3) { undo("6, 3") }
	}

	/** Drags the divider beside the list and the window's right edge, each back to its default with a double-click. */
	private fun ScreenshotDriver.resize() {
		fun edge(name: String): Int = sub { if (name == "window") Reflect.int(Reflect.get(it.screen, "window")!!, "right") else Reflect.int(it.screen, name) }
		if (sub { Reflect.get(it.screen, "stacked") } != true) {
			val canvas = sub { it.canvasBox() }
			val before = edge("listRight")
			drag(Pair(before + 3.0, canvas.centerY), Pair(before + 63.0, canvas.centerY)) { capture("divider") }
			waitTicks(SETTLE_TICKS)
			if (abs(edge("listRight") - before - 60) > 4) throw AssertionError("The divider went from $before to ${edge("listRight")}, not 60 further")
			repeat(2) { click(edge("listRight") + 3.0, canvas.centerY) }
			waitTicks(SETTLE_TICKS)
			if (edge("listRight") != before) throw AssertionError("The double-click left the divider at ${edge("listRight")}, not $before")
		}
		val before = edge("window")
		val canvas = sub { it.canvasBox() }
		drag(Pair(before - 1.0, canvas.centerY), Pair(before - 31.0, canvas.centerY)) { capture("resize") }
		waitTicks(SETTLE_TICKS)
		if (abs(edge("window") - before + 30) > 2) throw AssertionError("The window's edge went from $before to ${edge("window")}, not 30 in")
		repeat(2) { click(edge("window") - 1.0, canvas.centerY) }
		waitTicks(SETTLE_TICKS)
		if (edge("window") != before) throw AssertionError("The double-click left the window's edge at ${edge("window")}, not $before")
		if (onClient { XclipsenIrcBridgeClient.instance!!.config().menuLayout.isNotEmpty() }) throw AssertionError("The default sizes are still stored as dragged ones")
	}

	/** Where the map draws that saved point, in GUI pixels. */
	private fun ScreenshotDriver.mapPlace(group: Int, index: Int): Pair<Double, Double> = sub { probe ->
		val map = Reflect.get(probe.screen, "mapView")!!
		val point = XclipsenIrcBridgeClient.instance!!.config().waypointGroups[group].waypoints[index]
		Pair(
			Reflect.call(map, "screenX", point.x + 0.5, Reflect.call(map, "viewMinX")) as Double,
			Reflect.call(map, "screenY", point.z + 0.5, Reflect.call(map, "viewMinZ")) as Double,
		)
	}

	/** The saved points of that group as "name x z". */
	private fun ScreenshotDriver.points(group: Int): List<String> =
		onClient { XclipsenIrcBridgeClient.instance!!.config().waypointGroups[group].waypoints.map { "${it.name} ${it.x} ${it.z}" } }

	private fun ScreenshotDriver.undo(wanted: String) {
		pressKeyWith(InputConstants.MOD_CONTROL, InputConstants.KEY_Z, 'z')
		waitTicks(SETTLE_TICKS)
		if (pointCounts().joinToString() != wanted) throw AssertionError("Undo left ${pointCounts()} points, not $wanted")
	}

	/** The saved number of points of the two groups on the Hub. */
	private fun ScreenshotDriver.pointCounts(): List<Int> =
		onClient { XclipsenIrcBridgeClient.instance!!.config().waypointGroups.take(2).map { it.waypoints.size } }

	private fun ScreenshotDriver.compactTour() {
		if (sub { Reflect.get(it.screen, "compact") } != true) throw AssertionError("The window is not compact; run this target at a larger GUI scale")
		parkAndCapture("list")
		val row = sub { it.listItemBox(2) }
		click(row.centerX, row.centerY)
		waitTicks(LAYER_TICKS)
		if (sub { Reflect.get(it.screen, "detailOpen") } != true) throw AssertionError("Clicking a waypoint opened no detail layer")
		parkAndCapture("detail")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		if (sub { Reflect.get(it.screen, "detailOpen") } != false) throw AssertionError("Escape did not close the detail layer")
		clickFooter("Map")
		waitTicks(LAYER_TICKS)
		if (view() != "MAP" || sub { Reflect.get(it.screen, "detailOpen") } != true) throw AssertionError("Map opened no map layer")
		parkAndCapture("map")
	}

	private fun ScreenshotDriver.optionsTour() {
		val screen = onClient { it.gui.screen() } as? XclipsenNebulaScreen ?: throw AssertionError("Expected the Nebula ClickGUI")
		val selected = onClient { (Reflect.get(screen, "openSection") as Enum<*>?)?.name }
		if (selected != "WAYPOINTS") throw AssertionError("The ClickGUI opened on $selected, not on Waypoints")
		parkAndCapture("general")
		val panel = onClient { PanelProbe(Reflect.get(screen, "panel")!!) }
		onClient { panel.revealGroup("Etherwarp") }
		waitTicks(2)
		parkAndCapture("etherwarp")
	}

	// ── Helpers ─────────────────────────────────────────────────────────────

	/** Scrolls the form to its group [label]. */
	private fun ScreenshotDriver.clickTab(label: String) {
		sub { it.panel().revealGroup(label) }
		waitTicks(2)
	}

	private fun ScreenshotDriver.clickTool(label: String) {
		val box = sub { it.toolBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
	}

	private fun ScreenshotDriver.clickFooter(label: String) {
		val box = sub { it.footerBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
	}

	private fun ScreenshotDriver.view(): String = sub { (Reflect.get(it.screen, "view") as Enum<*>).name }

	private fun ScreenshotDriver.field(name: String): Any? = sub { Reflect.get(it.screen, name) }

	private fun ScreenshotDriver.menuOpen(): Boolean = sub { Reflect.get(Reflect.get(it.screen, "contextMenu")!!, "isOpen") == true }

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}

	private fun <T> ScreenshotDriver.sub(block: (WaypointsProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaSubScreen
			?: throw AssertionError("Expected a Nebula sub-screen, found ${client.gui.screen()?.javaClass?.name}")
		block(WaypointsProbe(screen))
	}
}

/** [SubScreenProbe] plus the detail canvas (the map) of the Waypoints screen. Client thread only. */
private class WaypointsProbe(val screen: XclipsenNebulaSubScreen) {
	private val base = SubScreenProbe(screen)

	fun panel(): PanelProbe = base.panel()

	fun footerBox(label: String): Box = base.footerBox(label)

	fun toolBox(label: String): Box = base.toolBox(label)

	fun listItemBox(index: Int): Box = base.listItemBox(index)

	fun canvasBox(): Box {
		val area = Reflect.get(screen, "canvasArea")!!
		return Box(Reflect.int(area, "left"), Reflect.int(area, "top"), Reflect.int(area, "right"), Reflect.int(area, "bottom"))
	}
}
