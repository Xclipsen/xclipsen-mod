package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.XclipsenConfigScreen
import net.minecraft.client.gui.components.EditBox

/*
 * Driver steps for targets that work in the settings screen (XclipsenConfigScreen): search, open a module popup, scroll
 * a row into view and capture. Every step reads positions from the screen's own layout at the current GUI scale, and
 * every shot first checks that the settings screen is still open with the expected popup, so a missed click fails the
 * target instead of capturing (or Escape-closing) the wrong screen.
 */

private const val MAX_SCROLL_STEPS = 40

/** Types [query] into the module search and checks that it leaves exactly the modules [expected] (`ConfigSection` names). */
internal fun ScreenshotDriver.searchModules(query: String, expected: Set<String>) {
	clickWidget { it is EditBox }
	type(query)
	waitTicks(2)
	val shown = settings { it.visibleSections() }
	if (shown.toSet() != expected) throw AssertionError("The search for \"$query\" shows $shown instead of $expected")
}

/** Right-clicks the module row of [section] (a `ConfigSection` name), which opens its settings popup. */
internal fun ScreenshotDriver.openPopup(section: String) {
	val (row, screen) = settings { it.moduleRow(section) to it.screenBounds() }
	if (row == null) throw AssertionError("The search shows no $section module row")
	if (row !in screen) throw AssertionError("The $section module row $row lies outside the ${screen.right}x${screen.bottom} screen")
	click(row.centerX, row.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
	waitTicks(3)
	expectSettings(popup = section)
}

internal fun ScreenshotDriver.clickCenter(row: Box) {
	click(row.centerX, row.centerY)
	waitTicks(2)
}

/** Scrolls the open popup step by step until [target] lies inside its body, with the cursor beside any open list. */
internal fun ScreenshotDriver.scrollIntoView(what: String, target: (ConfigScreenProbe) -> Box) {
	repeat(MAX_SCROLL_STEPS) {
		val (bounds, body) = settings { probe -> target(probe) to probe.body() }
		// A target taller than the body never fits: scrolling would only swing between its two edges.
		if (bounds.bottom - bounds.top > body.bottom - body.top) {
			throw AssertionError("$what (${bounds.bottom - bounds.top} px) is taller than the popup body (${body.bottom - body.top} px)")
		}
		val amount = when {
			bounds.top < body.top -> 1.0
			bounds.bottom > body.bottom -> -1.0
			else -> return
		}
		scrollBody(body, amount)
	}
	throw AssertionError("Could not scroll $what into the popup")
}

/**
 * Scrolls the open popup down until [target] starts less than one scroll step below the top of its body, or until the
 * popup ends, so a shot shows as much as possible from [target] down.
 */
internal fun ScreenshotDriver.scrollToTop(what: String, target: (ConfigScreenProbe) -> Box) {
	fun offset() = settings { probe -> target(probe).top - probe.body().top }
	var offset = offset()
	if (offset < 0) throw AssertionError("$what lies above the top of the popup body")
	repeat(MAX_SCROLL_STEPS) {
		if (offset == 0) return
		scrollBody(settings { it.body() }, -1.0)
		val next = offset()
		when {
			// The popup ends here.
			next == offset -> return
			// One step too far: back to the last position below the top.
			next < 0 -> {
				scrollBody(settings { it.body() }, 1.0)
				return
			}
		}
		offset = next
	}
	throw AssertionError("Could not scroll $what to the top of the popup")
}

private fun ScreenshotDriver.scrollBody(body: Box, amount: Double) {
	// Inline lists are inset from the popup edge, so the left edge of the body scrolls the popup, not a list.
	hover(body.left + 4.0, body.centerY)
	context.input.scroll(amount)
	waitTicks(1)
}

internal fun ScreenshotDriver.captureSettings(label: String, popup: String?, soundListOpen: Boolean = false) {
	// No hover states in the shots: the cursor leaves the window first.
	context.input.setCursorPos(-1.0, -1.0)
	waitTicks(1)
	expectSettings(popup, soundListOpen)
	capture(label)
}

internal fun ScreenshotDriver.expectSettings(popup: String?, soundListOpen: Boolean = false) {
	val (openPopup, listOpen) = settings { it.popup to it.soundListOpen }
	if (openPopup != popup) throw AssertionError("Expected the ${popup ?: "no"} popup, found ${openPopup ?: "none"}")
	if (listOpen != soundListOpen) throw AssertionError("Expected the sound list to be ${if (soundListOpen) "open" else "closed"}")
}

/** Runs [read] on the client thread against the settings screen; fails the target when another screen is shown. */
internal fun <T> ScreenshotDriver.settings(read: (ConfigScreenProbe) -> T): T {
	val (otherScreen, value) = onClient { client ->
		when (val screen = client.gui.screen()) {
			is XclipsenConfigScreen -> null to read(ConfigScreenProbe(screen))
			else -> (screen?.javaClass?.simpleName ?: "no screen") to null
		}
	}
	if (otherScreen != null) throw AssertionError("Expected the Xclipsen settings screen, found $otherScreen")
	@Suppress("UNCHECKED_CAST")
	return value as T
}

/** A GUI-scaled rectangle of the settings screen's layout. */
internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
	val centerX: Double get() = (left + right) / 2.0
	val centerY: Double get() = (top + bottom) / 2.0

	operator fun contains(other: Box): Boolean =
		other.left >= left && other.right <= right && other.top >= top && other.bottom <= bottom

	fun spanTo(other: Box) = Box(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))
}

/**
 * Reads the private state and layout of a [XclipsenConfigScreen] through reflection, because the gametest source set
 * cannot see the mod's private members; positions taken from the screen itself stay right at every GUI scale. Client
 * thread only. A renamed member fails the target with the missing name.
 */
internal class ConfigScreenProbe(private val screen: XclipsenConfigScreen) {
	/** Name of the open popup's `ConfigSection`, or null. */
	val popup: String?
		get() = (screen.field("openedSection") as Enum<*>?)?.name

	val soundListOpen: Boolean
		get() = screen.field("soundDropdownOpen") as Boolean

	fun config(): BridgeConfig = screen.field("workingCopy") as BridgeConfig

	fun screenBounds(): Box = Box(0, 0, screen.width, screen.height)

	/** The scrollable part of the open popup, between its header and footer. */
	fun body(): Box = box(screen.call("settingsBodyBounds", screen.call("settingsBounds")))

	/** `ConfigSection` names of the module rows the grid shows. */
	fun visibleSections(): List<String> = (screen.call("visibleModuleRows") as List<*>).map { row -> (row!!.field("section") as Enum<*>).name }

	fun moduleRow(section: String): Box? = (screen.call("visibleModuleRows") as List<*>)
		.firstOrNull { row -> (row!!.field("section") as Enum<*>).name == section }
		?.let { row -> box(row.field("bounds")) }

	/** A row of the Hideonleaf Macro popup by its `HideonleafMacroLayout` property, e.g. `alertSound`. */
	fun macroRow(name: String): Box = box(macroLayout().field(name))

	fun macroSoundList(): Box =
		box(screen.call("soundListBounds", screen.call("settingsContentBounds"), macroLayout().field("alertSound")))

	/** A row of the Spot Farming popup by its `SpotFarmRow` name, e.g. `ALERT_SOUND`. */
	fun spotFarmRow(name: String): Box = box(spotFarmBounds(name))

	fun spotFarmSoundList(): Box =
		box(screen.call("soundListBounds", screen.call("settingsContentBounds"), spotFarmBounds("ALERT_SOUND")))

	/** Captions of the Spot Farming popup's panes, top to bottom. */
	fun spotFarmPanes(): List<String> = spotFarmPaneList().map { it.first as String }

	/** A pane of the Spot Farming popup by its caption, e.g. `Combat`. */
	fun spotFarmPane(caption: String): Box = spotFarmPaneList().firstOrNull { it.first == caption }?.let { box(it.second) }
		?: throw AssertionError("The Spot Farming popup has no pane '$caption'")

	private fun macroLayout(): Any = screen.call("hideonleafMacroLayout", screen.call("settingsContentBounds"))!!

	private fun spotFarmLayout(): Any = screen.call("spotFarmLayout", screen.call("settingsContentBounds"))!!

	private fun spotFarmPaneList(): List<Pair<*, *>> = (spotFarmLayout().field("panes") as List<*>).map { it as Pair<*, *> }

	private fun spotFarmBounds(name: String): Any? {
		val layout = spotFarmLayout()
		// The rows are a private enum of the screen; the layout's get(row) names its class.
		val rowType = layout.javaClass.declaredMethods.firstOrNull { it.name == "get" && it.parameterCount == 1 }?.parameterTypes?.single()
			?: throw AssertionError("${layout.javaClass.name} has no method 'get' with 1 parameter")
		val row = rowType.enumConstants?.firstOrNull { (it as Enum<*>).name == name }
			?: throw AssertionError("${rowType.name} has no constant '$name'")
		return layout.call("get", row)
	}

	private fun box(bounds: Any?): Box {
		checkNotNull(bounds) { "Missing bounds" }
		return Box(bounds.field("left") as Int, bounds.field("top") as Int, bounds.field("right") as Int, bounds.field("bottom") as Int)
	}

	private fun Any.field(name: String): Any? {
		val field = javaClass.declaredFields.firstOrNull { it.name == name }
			?: throw AssertionError("${javaClass.name} has no field '$name'")
		field.isAccessible = true
		return field.get(this)
	}

	private fun Any.call(name: String, vararg args: Any?): Any? {
		val method = javaClass.declaredMethods.firstOrNull { it.name == name && it.parameterCount == args.size }
			?: throw AssertionError("${javaClass.name} has no method '$name' with ${args.size} parameter(s)")
		method.isAccessible = true
		return method.invoke(this, *args)
	}
}
