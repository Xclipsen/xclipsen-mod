package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.gui.components.EditBox

/**
 * The Hideonleaf Helper and Hideonleaf Macro modules in the settings screen, found by the search, and their popups: the
 * macro popup at its top, scrolled to its end (Safety and Display panes) and with the failsafe alert's sound list open,
 * then the helper popup. Click and scroll positions come from the screen's own layout at the current GUI scale, and
 * every shot first checks that the settings screen is still open with the expected popup, so a missed click fails the
 * target instead of capturing (or Escape-closing) the wrong screen.
 */
object HideonleafScreenshots : ScreenshotProvider {
	private const val MACRO = "HIDEONLEAF_MACRO"
	private const val HELPER = "HIDEONLEAF_HELPER"
	private const val MAX_SCROLL_STEPS = 40

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "config-hideonleaf",
			description = "Settings searched for \"hideonleaf\"; the macro popup at its top, at its end (Safety and Display) " +
				"and with the failsafe sound list open; the helper popup",
			needsWorld = true,
			script = { hideonleafPopups() },
		) {
			XclipsenConfigScreen(null, checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" })
		}
	}

	private fun ScreenshotDriver.hideonleafPopups() {
		clickWidget { it is EditBox }
		type("hideonleaf")
		waitTicks(2)
		val shown = settings { it.visibleSections() }
		if (shown.toSet() != setOf(HELPER, MACRO)) throw AssertionError("The search for \"hideonleaf\" shows $shown instead of the two Hideonleaf modules")
		captureSettings("search", popup = null)

		openPopup(MACRO)
		captureSettings("macro", popup = MACRO)

		// One long scroll ends at the bottom of the popup, where the Safety and Display panes are.
		val body = settings { it.body() }
		hover(body.centerX, body.centerY)
		context.input.scroll(-100.0)
		waitTicks(2)
		if (!settings { it.macroRow("showPath") in it.body() }) throw AssertionError("The macro popup did not scroll to its Display pane")
		captureSettings("macro-end", popup = MACRO)

		if (!settings { it.config().hideonleafMacroFailsafeAlertEnabled }) {
			scrollIntoView("the Failsafe Alert row") { it.macroRow("failsafeAlert") }
			clickCenter(settings { it.macroRow("failsafeAlert") })
		}
		scrollIntoView("the Alert Sound row") { it.macroRow("alertSound") }
		clickCenter(settings { it.macroRow("alertSound") })
		expectSettings(popup = MACRO, soundListOpen = true)
		// The list opens below its row and makes the popup taller; scroll until the row and the whole list are visible.
		scrollIntoView("the failsafe sound list") { it.macroRow("alertSound").spanTo(it.macroSoundList()) }
		captureSettings("macro-sound", popup = MACRO, soundListOpen = true)

		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(2)
		expectSettings(popup = null)

		openPopup(HELPER)
		captureSettings("helper", popup = HELPER)
	}

	/** Right-clicks the module row of [section] (a `ConfigSection` name), which opens its settings popup. */
	private fun ScreenshotDriver.openPopup(section: String) {
		val (row, screen) = settings { it.moduleRow(section) to it.screenBounds() }
		if (row == null) throw AssertionError("The search shows no $section module row")
		if (row !in screen) throw AssertionError("The $section module row $row lies outside the ${screen.right}x${screen.bottom} screen")
		click(row.centerX, row.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
		waitTicks(3)
		expectSettings(popup = section)
	}

	private fun ScreenshotDriver.clickCenter(row: Box) {
		click(row.centerX, row.centerY)
		waitTicks(2)
	}

	/** Scrolls the open popup step by step until [target] lies inside its body, with the cursor beside any open list. */
	private fun ScreenshotDriver.scrollIntoView(what: String, target: (ConfigScreenProbe) -> Box) {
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
			// Inline lists are inset from the popup edge, so the left edge of the body scrolls the popup, not a list.
			hover(body.left + 4.0, body.centerY)
			context.input.scroll(amount)
			waitTicks(1)
		}
		throw AssertionError("Could not scroll $what into the popup")
	}

	private fun ScreenshotDriver.captureSettings(label: String, popup: String?, soundListOpen: Boolean = false) {
		// No hover states in the shots: the cursor leaves the window first.
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(1)
		expectSettings(popup, soundListOpen)
		capture(label)
	}

	private fun ScreenshotDriver.expectSettings(popup: String?, soundListOpen: Boolean = false) {
		val (openPopup, listOpen) = settings { it.popup to it.soundListOpen }
		if (openPopup != popup) throw AssertionError("Expected the ${popup ?: "no"} popup, found ${openPopup ?: "none"}")
		if (listOpen != soundListOpen) throw AssertionError("Expected the sound list to be ${if (soundListOpen) "open" else "closed"}")
	}

	/** Runs [read] on the client thread against the settings screen; fails the target when another screen is shown. */
	private fun <T> ScreenshotDriver.settings(read: (ConfigScreenProbe) -> T): T {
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
}

/** A GUI-scaled rectangle of a screen's layout (settings screen, Nebula ClickGUI). */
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
private class ConfigScreenProbe(private val screen: XclipsenConfigScreen) {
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

	private fun macroLayout(): Any = screen.call("hideonleafMacroLayout", screen.call("settingsContentBounds"))!!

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
