package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import de.xclipsen.ircbridge.freecam.PickedBox
import de.xclipsen.ircbridge.spotfarm.SpotFarmPresets
import de.xclipsen.ircbridge.spotfarm.SpotFarmScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import java.util.Locale

/**
 * Spot Farming: its settings popup pane by pane and with the failsafe sound list open, then the mob rule and spot
 * editor after the Hub Crypt preset. In the editor, Freecam… opens the area picker on the selected box (the location
 * pinned to the Hub through the dev override of the singleplayer world): Esc returns unchanged, a box picked in air
 * mode and confirmed with Enter is saved into the spot. The editor target puts the config back as it found it.
 */
object SpotFarmScreenshots : ScreenshotProvider {
	private const val SECTION = "SPOT_FARMING"

	/** The live config before the editor target applied the preset; written and read on the client thread. */
	private var configBefore: BridgeConfig? = null

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "config-spotfarm",
			description = "Settings searched for \"spot farming\"; the Spot Farming popup at its top, each further pane at " +
				"the top of a shot, and with the failsafe sound list open",
			needsWorld = true,
			script = { settingsPopup() },
		) {
			XclipsenConfigScreen(null, mod())
		}
		screens.register(
			name = "spotfarm-editor",
			description = "Mob rule and spot editor after the Hub Crypt preset: Mob Rules page, Spots page off the Hub, then on " +
				"the Hub a box picked in freecam (Esc first, then air mode and Enter) and the editor with the saved box",
			needsWorld = true,
			script = { editorScenario() },
		) {
			openEditor()
		}
	}

	private fun ScreenshotDriver.settingsPopup() {
		searchModules("spot farming", setOf(SECTION))
		captureSettings("search", popup = null)

		openPopup(SECTION)
		captureSettings("popup", popup = SECTION)

		// Each pane the shot before did not show whole gets a shot with its caption at the top; the last ends the popup.
		for (caption in settings { it.spotFarmPanes() }) {
			if (settings { probe -> probe.spotFarmPane(caption) in probe.body() }) continue
			scrollToTop("the $caption pane") { it.spotFarmPane(caption) }
			captureSettings(caption.lowercase(Locale.ROOT), popup = SECTION)
		}

		if (!settings { it.config().spotFarmFailsafeAlertEnabled }) {
			scrollIntoView("the Failsafe Alert row") { it.spotFarmRow("FAILSAFE_ALERT") }
			clickCenter(settings { it.spotFarmRow("FAILSAFE_ALERT") })
		}
		scrollIntoView("the Alert Sound row") { it.spotFarmRow("ALERT_SOUND") }
		clickCenter(settings { it.spotFarmRow("ALERT_SOUND") })
		expectSettings(popup = SECTION, soundListOpen = true)
		// The list opens below its row and makes the popup taller; scroll until the row and the whole list are visible.
		scrollIntoView("the failsafe sound list") { it.spotFarmRow("ALERT_SOUND").spanTo(it.spotFarmSoundList()) }
		captureSettings("sound", popup = SECTION, soundListOpen = true)
	}

	/** Client thread: applies the Hub Crypt preset (rules, spot, module on) after keeping the config, and opens the editor. */
	private fun openEditor(): Screen {
		val mod = mod()
		configBefore = mod.config().copy()
		SpotFarmPresets.apply("crypt")?.let { throw IllegalStateException("The Hub Crypt preset failed: $it") }
		return SpotFarmScreen(null)
	}

	private fun ScreenshotDriver.editorScenario() {
		try {
			expectEditor()
			// The test world is not the Hub: adding a box here and Freecam… are greyed out.
			context.setScreen { SpotFarmScreen(null, SpotFarmScreen.Section.SPOTS) }
			waitTicks(2)
			captureEditor("spots")

			onClient { LocationTracker.applyDevOverride(IslandType.HUB) }
			context.setScreen { SpotFarmScreen(null, SpotFarmScreen.Section.SPOTS) }
			waitTicks(2)
			val before = onClient { selectedBox() }
			clickEditorButton("freecamButton")
			expectPicker()
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(3)
			expectStatus("Area picking cancelled")
			if (onClient { selectedBox() } != before) throw AssertionError("Cancelling the picker changed the box")

			// A new box in air mode: corner 1 at the air point, corner 2 three blocks further out, then Enter. The camera
			// first flies back and up a little, so the shot shows the player and the box, not the inside of the own head.
			clickEditorButton("freecamButton")
			expectPicker()
			context.input.holdKeyFor(InputConstants.KEY_S, 8)
			context.input.holdKeyFor(InputConstants.KEY_SPACE, 4)
			if (!onClient { FreecamBoxPicker.airMode }) pressKey(InputConstants.KEY_TAB)
			waitTicks(1)
			context.input.pressMouse(InputConstants.MOUSE_BUTTON_LEFT)
			waitTicks(1)
			context.input.scroll(3.0)
			waitTicks(2)
			context.input.pressMouse(InputConstants.MOUSE_BUTTON_RIGHT)
			waitTicks(2)
			val picked = onClient {
				val first = FreecamBoxPicker.corner1 ?: throw AssertionError("Left click set no corner")
				val second = FreecamBoxPicker.corner2 ?: throw AssertionError("Right click set no corner")
				PickedBox.of(first, second)
			}
			if (picked == before) throw AssertionError("The picked box $picked is the box the picker started with")
			capture("freecam")
			pressKey(InputConstants.KEY_RETURN)
			waitTicks(3)
			expectStatus("Box ")
			val saved = onClient { selectedBox() }
			if (saved != picked) throw AssertionError("The spot holds $saved instead of the picked box $picked")
			captureEditor("freecam-saved")
		} finally {
			onClient { if (FreecamBoxPicker.active) FreecamBoxPicker.close(false) }
			context.setScreen { null }
			onClient {
				LocationTracker.applyDevOverride(null)
				LocationTracker.reset()
				configBefore?.let { mod().saveAndApplyConfig(it) }
				configBefore = null
			}
		}
	}

	/** Client thread: the selected box of the selected spot (the Hub Crypt after the preset) in the live config. */
	private fun selectedBox(): PickedBox {
		val config = mod().config()
		val spot = config.spotFarmSpots.firstOrNull { it.id == config.spotFarmSelectedSpotId }
			?: throw AssertionError("No spot is selected after the preset")
		val box = spot.boxes.getOrNull(spot.selectedBox)?.box() ?: throw AssertionError("${spot.name} has no selected box")
		return PickedBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)
	}

	private fun ScreenshotDriver.clickEditorButton(field: String) {
		val (x, y) = onClient { client ->
			val widget = editorField(client, field) as AbstractWidget
			if (!widget.visible || !widget.active) throw AssertionError("The editor's $field is ${if (widget.visible) "greyed out" else "hidden"}")
			widget.x + widget.width / 2.0 to widget.y + widget.height / 2.0
		}
		click(x, y)
	}

	private fun ScreenshotDriver.expectPicker() {
		waitTicks(2)
		val (active, screen) = onClient { client -> FreecamBoxPicker.active to client.gui.screen()?.javaClass?.simpleName }
		if (!active || screen != null) throw AssertionError("Freecam… did not open the picker (active $active, screen ${screen ?: "none"})")
	}

	private fun ScreenshotDriver.expectStatus(start: String) {
		val status = onClient { client -> editorField(client, "status") as String }
		if (!status.startsWith(start)) throw AssertionError("The editor says \"$status\" instead of \"$start…\"")
	}

	private fun ScreenshotDriver.expectEditor() {
		onClient { client -> editorField(client, "section") }
	}

	private fun ScreenshotDriver.captureEditor(label: String) {
		// No hover states in the shots: the cursor leaves the window first.
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(1)
		expectEditor()
		capture(label)
	}

	/** Client thread: a private field of the open editor screen; fails the target when another screen is shown. */
	private fun editorField(client: Minecraft, name: String): Any? {
		val screen = client.gui.screen() as? SpotFarmScreen
			?: throw AssertionError("Expected the spot farm editor, found ${client.gui.screen()?.javaClass?.simpleName ?: "no screen"}")
		val field = SpotFarmScreen::class.java.declaredFields.firstOrNull { it.name == name }
			?: throw AssertionError("SpotFarmScreen has no field '$name'")
		field.isAccessible = true
		return field.get(screen)
	}

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
}
