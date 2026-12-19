package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MacroLauncherScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * The Macro Launcher (`MacroLauncherScreen`), a list-only sub-screen. In the world it pretends to be on the Private
 * Island (the dev location override): Auto Experiments is ready, the Hideonleaf Macro is blocked (Auto Warp off), and
 * Enter on the blocked row does nothing; then Auto Experiments is shown waiting for its loadout (the launcher's state
 * set directly, nothing is sent). Off SkyBlock both rows are blocked. Nothing starts: a ready row is never activated,
 * and the override, the launcher state and the config are restored at the end.
 */
object MacroLauncherScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 3

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "macro-launcher",
			description = "Macro Launcher on the Private Island (dev override): one ready and one blocked macro, then the blocked one selected and Enter ignored, then Auto Experiments starting",
			needsWorld = true,
			script = { blockedTour() },
		) { client -> open(client, privateIsland = true) }

		screens.register(
			name = "macro-launcher-off-skyblock",
			description = "Macro Launcher off SkyBlock: every macro blocked with its reason",
			// Like in the game, the launcher only opens in a world: its item icons need the world's item components.
			needsWorld = true,
			// The shot itself is taken before the script; the script only puts the config back.
			script = { restoring { } },
		) { client -> open(client, privateIsland = false) }
	}

	/** The config before [open] changed it; [restoring] puts it back for the targets after this one. */
	private var savedConfig: BridgeConfig? = null

	private fun open(client: Minecraft, privateIsland: Boolean): Screen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		savedConfig = mod.config().copy()
		val config = mod.config().copy()
		config.macroLauncherModuleEnabled = true
		config.experimentationTableModuleEnabled = true
		config.hideonleafMacroEnabled = true
		config.hideonleafMacroAutoWarpToGalatea = false
		mod.saveAndApplyConfig(config)
		if (privateIsland) LocationTracker.applyDevOverride(IslandType.PRIVATE_ISLAND)
		return MacroLauncherScreen(null, mod)
	}

	private fun ScreenshotDriver.blockedTour() = restoring {
		parkAndCapture("rows")
		// Tab: the back arrow, Tab: the list; Down twice selects the second row (the blocked Hideonleaf Macro).
		repeat(2) { pressKey(InputConstants.KEY_TAB) }
		repeat(2) { pressKey(InputConstants.KEY_DOWN) }
		pressKey(InputConstants.KEY_RETURN)
		waitTicks(SETTLE_TICKS)
		if (onClient { it.gui.screen() } !is MacroLauncherScreen) throw AssertionError("Enter on a blocked macro closed the launcher")
		parkAndCapture("blocked-selected")
		// The state a start waiting for its loadout shows; the launcher refreshes its rows on the next tick.
		onClient { Reflect.set(MacroLauncher, "preparing", Reflect.get(MacroLauncher, "experiments")) }
		waitTicks(SETTLE_TICKS)
		parkAndCapture("starting")
	}

	/** Runs [block], then drops the location override and puts the saved config back for the targets after this one. */
	private fun ScreenshotDriver.restoring(block: ScreenshotDriver.() -> Unit) {
		try {
			block()
		} finally {
			onClient {
				Reflect.set(MacroLauncher, "preparing", null)
				// Clearing the override keeps its location until the next refresh, so reset the tracker too.
				LocationTracker.applyDevOverride(null)
				LocationTracker.reset()
				val mod = XclipsenIrcBridgeClient.instance
				savedConfig?.let { saved -> mod?.saveAndApplyConfig(saved) }
				savedConfig = null
			}
		}
	}

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}
}
