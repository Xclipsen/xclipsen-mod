package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncherScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * The Macro Launcher (`MacroLauncherScreen`), a list-only sub-screen. In the world it pretends to be on the Private
 * Island (the dev location override): Auto Experiments is ready, the Hideonleaf Macro is blocked (Auto Warp off), and
 * Enter on the blocked row names the reason in the status line. Off SkyBlock both rows are blocked. Nothing starts:
 * a ready row is never activated, and the override is dropped again at the end.
 */
object MacroLauncherScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 3

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "macro-launcher",
			description = "Macro Launcher on the Private Island (dev override): one ready and one blocked macro, then Enter on the blocked one",
			needsWorld = true,
			script = { blockedTour() },
		) { client -> open(client, privateIsland = true) }

		screens.register(
			name = "macro-launcher-off-skyblock",
			description = "Macro Launcher off SkyBlock: every macro blocked with its reason",
			// Like in the game, the launcher only opens in a world: its item icons need the world's item components.
			needsWorld = true,
		) { client -> open(client, privateIsland = false) }
	}

	private fun open(client: Minecraft, privateIsland: Boolean): Screen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		val config = mod.config().copy()
		config.macroLauncherModuleEnabled = true
		config.experimentationTableModuleEnabled = true
		config.hideonleafMacroEnabled = true
		config.hideonleafMacroAutoWarpToGalatea = false
		mod.saveAndApplyConfig(config)
		if (privateIsland) LocationTracker.applyDevOverride(IslandType.PRIVATE_ISLAND)
		return MacroLauncherScreen(null, mod)
	}

	private fun ScreenshotDriver.blockedTour() {
		try {
			parkAndCapture("rows")
			// Tab: the back arrow, Tab: the list; Down twice selects the second row (the blocked Hideonleaf Macro).
			repeat(2) { pressKey(InputConstants.KEY_TAB) }
			repeat(2) { pressKey(InputConstants.KEY_DOWN) }
			pressKey(InputConstants.KEY_RETURN)
			waitTicks(SETTLE_TICKS)
			if (onClient { it.gui.screen() } !is MacroLauncherScreen) throw AssertionError("Enter on a blocked macro closed the launcher")
			parkAndCapture("enter-on-blocked")
		} finally {
			// Clearing the override keeps its location until the next refresh; reset it for the targets after this one.
			onClient {
				LocationTracker.applyDevOverride(null)
				LocationTracker.reset()
			}
		}
	}

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}
}
