package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient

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
		searchModules("hideonleaf", setOf(HELPER, MACRO))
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
}
