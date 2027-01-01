package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ActivityProfile
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MacroLauncherScreen
import de.xclipsen.ircbridge.MacroRun
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import java.util.UUID

/**
 * The Macros tab (`MacroLauncherScreen`). In the world it pretends to be in the Dwarven Mines (the dev location
 * override) with runs set directly in the run log: the cards, the arrow keys, the choice of a profile and a loadout, a
 * module turned on, an interrupted run that is ended, and a macro waiting for its loadout. Nothing starts and nothing is
 * sent; the override, the runs, the launcher state and the config are restored at the end.
 */
object MacroLauncherScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 6

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "macro-launcher",
			description = "Macros in the Dwarven Mines (dev override): what works here and elsewhere, arrow keys, profile and loadout menus, a module turned on, an interrupted run, a macro getting ready",
			needsWorld = true,
			script = { tour() },
		) { client -> open(client, IslandType.DWARVEN_MINES) }

		screens.register(
			name = "macro-launcher-off-skyblock",
			description = "Macros off SkyBlock: where every macro works, nothing to start",
			// Like in the game, the launcher only opens in a world: its item icons need the world's item components.
			needsWorld = true,
			// The shot itself is taken before the script; the script only puts the config back.
			script = { restoring { } },
		) { client -> open(client, island = null) }
	}

	/** The config before [open] changed it; [restoring] puts it back for the targets after this one. */
	private var savedConfig: BridgeConfig? = null
	private val runs: Any get() = Reflect.get(Reflect.objectInstance("de.xclipsen.ircbridge.MacroRuns"), "log")!!

	private fun open(client: Minecraft, island: IslandType?): Screen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		savedConfig = mod.config().copy()
		val config = mod.config().copy()
		config.macroLauncherModuleEnabled = true
		config.experimentationTableModuleEnabled = true
		config.hideonleafMacroEnabled = true
		config.hideonleafMacroAutoWarpToGalatea = false
		config.autoMinerModuleEnabled = true
		config.commissionMacroModuleEnabled = true
		config.routeMinerModuleEnabled = false
		config.divanMacroModuleEnabled = false
		config.activityProfiles = listOf("Mining", "Combat", "Galatea").mapTo(mutableListOf()) { name ->
			ActivityProfile().also {
				it.id = profileId(name)
				it.name = name
			}
		}
		config.autoMinerStartProfileId = profileId("Mining")
		config.autoMinerStartLoadoutSlot = 3
		config.commissionMacroStartProfileId = profileId("Mining")
		mod.saveAndApplyConfig(config)
		if (island != null) LocationTracker.applyDevOverride(island)
		Reflect.call(runs, "load", listOf(run("autominer", 4_320_000L, 1_840L, "block", null), run("mobkilling", 1_500_000L, 412L, "kill", 1_400_000.0)))
		return MacroLauncherScreen(null, mod)
	}

	private fun profileId(name: String): String = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

	private fun run(macro: String, activeMs: Long, count: Long, unit: String, profit: Double?) = MacroRun().also {
		it.id = macro
		it.macro = macro
		it.activeMs = activeMs
		it.count = count
		it.unit = unit
		it.profit = profit
	}

	private fun ScreenshotDriver.tour() = restoring {
		parkAndCapture("cards")
		pressKey(InputConstants.KEY_DOWN)
		pressKey(InputConstants.KEY_RIGHT)
		parkAndCapture("selected")
		click("autominer", "PROFILE")
		parkAndCapture("profile-menu")
		pressKey(InputConstants.KEY_ESCAPE)
		click("autominer", "LOADOUT")
		parkAndCapture("loadout-menu")
		pressKey(InputConstants.KEY_ESCAPE)
		click("routeminer", "MAIN")
		if (onClient { XclipsenIrcBridgeClient.instance?.config()?.routeMinerModuleEnabled } != true) throw AssertionError("Turn on did not switch the Route Miner on")
		onClient { interrupt() }
		waitTicks(SETTLE_TICKS)
		parkAndCapture("interrupted")
		click("autominer", "FINISH")
		if (onClient { Reflect.get(runs, "open") } != null) throw AssertionError("End run left the run open")
		// The state a start waiting for its loadout shows; the cards follow a moment later.
		onClient { Reflect.set(MacroLauncher, "preparing", Reflect.get(MacroLauncher, "autoMiner")) }
		waitTicks(SETTLE_TICKS)
		parkAndCapture("starting")
		if (onClient { it.gui.screen() } !is MacroLauncherScreen) throw AssertionError("The Macros window closed on the way")
	}

	/** An Auto Miner run of 42 minutes that an opened screen stopped: the ticks it would have had. */
	private fun interrupt() {
		val progress = Class.forName("de.xclipsen.ircbridge.MacroProgress").declaredConstructors.first { it.parameterCount == 3 }
		var blocks = 0L
		val shown = { _: String -> progress.newInstance(blocks, "block", null) }
		val now = System.currentTimeMillis()
		for (second in RUN_SECONDS downTo 1) {
			Reflect.call(runs, "tick", now - second * 1_000L, "autominer", "DWARVEN_MINES", false, shown, { _: String -> "" })
			blocks = (RUN_SECONDS - second) / 2L
		}
		Reflect.call(runs, "tick", now, null, "DWARVEN_MINES", true, shown, { _: String -> "a screen opened" })
	}

	/** Clicks the [part] of the card of [macro], scrolled into view first. */
	private fun ScreenshotDriver.click(macro: String, part: String) {
		val (x, y) = onClient { client ->
			val canvas = Reflect.get(client.gui.screen()!!, "canvas")!!
			val area = Reflect.get(canvas, "area")!!
			val box = (Reflect.get(canvas, "boxes") as List<*>).filterNotNull().first { Reflect.get(Reflect.get(Reflect.get(it, "entry")!!, "macro")!!, "id") == macro }
			val zone = (Reflect.get(box, "zones") as List<*>).filterNotNull().first { Reflect.get(it, "part").toString() == part }
			val lowest = Reflect.int(zone, "bottom") - (Reflect.int(area, "bottom") - Reflect.int(area, "top"))
			if (Reflect.int(canvas, "scroll") < lowest || Reflect.int(canvas, "scroll") > Reflect.int(zone, "top")) Reflect.set(canvas, "scroll", lowest.coerceAtLeast(0))
			val x = Reflect.int(area, "left") + (Reflect.int(zone, "left") + Reflect.int(zone, "right")) / 2.0
			val y = Reflect.int(area, "top") - Reflect.int(canvas, "scroll") + (Reflect.int(zone, "top") + Reflect.int(zone, "bottom")) / 2.0
			x to y
		}
		click(x, y)
		waitTicks(SETTLE_TICKS)
	}

	/** Runs [block], then drops the location override and puts the saved state back for the targets after this one. */
	private fun ScreenshotDriver.restoring(block: ScreenshotDriver.() -> Unit) {
		try {
			block()
		} finally {
			onClient {
				Reflect.set(MacroLauncher, "preparing", null)
				Reflect.call(runs, "finish")
				Reflect.call(runs, "load", emptyList<MacroRun>())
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

	private const val RUN_SECONDS = 2_520
}
