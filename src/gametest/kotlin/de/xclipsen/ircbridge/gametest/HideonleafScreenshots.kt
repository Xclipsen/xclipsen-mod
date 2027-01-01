package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.EditBox

/**
 * The Hideonleaf Helper and Hideonleaf Macro modules in the ClickGUI, found by the search: the macro's tabs, the
 * failsafe alert's sound picker, then the helper. Click positions come from the screen's own layout at the current GUI
 * scale, and every shot first checks that the ClickGUI shows the expected module, tab or popup, so a missed click fails
 * the target instead of capturing (or Escape-closing) the wrong screen.
 */
object HideonleafScreenshots : ScreenshotProvider {
	private const val MACRO = "HIDEONLEAF_MACRO"
	private const val HELPER = "HIDEONLEAF_HELPER"
	private const val SETTLE_TICKS = 3

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "config-hideonleaf",
			description = "ClickGUI searched for \"hideonleaf\"; the macro with its Behaviour, Safety and Display tabs and " +
				"the failsafe sound picker; the helper",
			needsWorld = true,
			script = { hideonleafTour() },
		) { client -> open(client) }
	}

	/** Opens the ClickGUI on Foraging; the failsafe alert is switched on (local config only) so its sound row is usable. */
	private fun open(client: Minecraft): XclipsenNebulaScreen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		val config = mod.config().copy()
		config.uiLastCategory = "GALATEA"
		config.uiLastSection = HELPER
		config.hideonleafMacroFailsafeAlertEnabled = true
		mod.saveAndApplyConfig(config)
		return XclipsenNebulaScreen(client.gui.screen(), mod)
	}

	private fun ScreenshotDriver.hideonleafTour() {
		clickWidget { it is EditBox }
		type("hideonleaf")
		waitTicks(SETTLE_TICKS)
		val shown = nebula { it.cardSections() }
		if (shown.toSet() != setOf(HELPER, MACRO)) throw AssertionError("The search for \"hideonleaf\" shows $shown instead of the two Hideonleaf modules")
		parkAndCapture("search")

		clearSearch()
		selectCard(MACRO)
		parkAndCapture("macro")
		for (tab in listOf("Behaviour", "Safety", "Display")) {
			clickTab(tab)
			parkAndCapture("macro-${tab.lowercase()}")
		}

		clickTab("Safety")
		val sound = nebula { it.rowBox("Alert Sound") }
		click(sound.centerX, sound.centerY)
		waitTicks(SETTLE_TICKS)
		if (nebula { it.panelField("soundRow") } == null) throw AssertionError("Clicking \"Alert Sound\" opened no sound picker")
		parkAndCapture("macro-sound")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(2)
		if (nebula { it.panelField("soundRow") } != null) throw AssertionError("Escape did not close the sound picker")

		if (nebula { (it.field("openSection") as Enum<*>?)?.name } != HELPER) selectCard(HELPER)
		parkAndCapture("helper")
	}

	/** Clicks the text of the module card [section] (not its switch), which shows the module's settings. */
	private fun ScreenshotDriver.selectCard(section: String) {
		val card = nebula { it.revealRow(section) }
		click(card.left + 40.0, card.centerY)
		waitTicks(SETTLE_TICKS)
		val selected = nebula { (it.field("openSection") as Enum<*>?)?.name }
		if (selected != section) throw AssertionError("Clicking the row of $section opened $selected")
	}

	private fun ScreenshotDriver.clickTab(label: String) {
		nebula { it.revealGroup(label) }
		waitTicks(2)
	}

	/** Leaves the search; the list shows the category again. */
	private fun ScreenshotDriver.clearSearch() {
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(2)
	}

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}

	/** Runs [read] on the client thread against the ClickGUI; fails the target when another screen is shown. */
	private fun <T> ScreenshotDriver.nebula(read: (NebulaProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaScreen
			?: throw AssertionError("Expected the ClickGUI, found ${client.gui.screen()?.javaClass?.simpleName ?: "no screen"}")
		read(NebulaProbe(screen))
	}
}

/** A GUI-scaled rectangle of a screen's layout (ClickGUI, sub-screens). */
internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
	val centerX: Double get() = (left + right) / 2.0
	val centerY: Double get() = (top + bottom) / 2.0

	operator fun contains(other: Box): Boolean =
		other.left >= left && other.right <= right && other.top >= top && other.bottom <= bottom

	fun spanTo(other: Box) = Box(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))
}
