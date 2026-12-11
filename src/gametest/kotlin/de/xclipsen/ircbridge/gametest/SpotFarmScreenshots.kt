package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.EspRuleTemplate
import de.xclipsen.ircbridge.EspTargetKind
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import de.xclipsen.ircbridge.freecam.PickedBox
import de.xclipsen.ircbridge.spotfarm.SpotFarmPresets
import de.xclipsen.ircbridge.spotfarm.SpotFarmScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * Spot Farming. Its module in the Nebula ClickGUI (SkyBlock): the Farming tab, Combat (with the slayer), Behaviour and Safety, the
 * failsafe sound picker, and Open editor, whose Escape returns to the module. Then the mob rule and spot editor after
 * the Hub Crypt preset: a rule's Match and Armor tabs with the Armor dropdown open, the add view (blank rule, presets,
 * Custom ESP import), the Spots page with the spot's boxes below it, a box, the right-click menu of the spot, and on the
 * Hub (dev override of the singleplayer world) the freecam picker from the spot's form: Esc returns unchanged, a box
 * picked in air mode and confirmed with Enter is saved into the spot; last, Escape back to the ClickGUI on Spot Farming.
 *
 * Run both at GUI scales 2 and 3: at 3 (1280x720) the windows are compact, the editor's detail opens as a layer and the
 * ClickGUI shows the module in its overlay. Clicks come from the screens' own layout; every step checks the state it
 * reached. The targets put the config back as they found it; nothing is sent.
 */
object SpotFarmScreenshots : ScreenshotProvider {
	private const val SECTION = "SPOT_FARMING"
	private const val SETTLE_TICKS = 3
	private const val LAYER_TICKS = 8

	/** The live config before a target changed it; written and read on the client thread. */
	private var configBefore: BridgeConfig? = null

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "config-spotfarm",
			description = "Spot Farming in the Nebula ClickGUI (SkyBlock): the Farming tab, then Combat (slayer on), Behaviour and Safety, " +
				"the failsafe sound picker, and Open editor with Escape back to the module",
			needsWorld = true,
			script = { optionsTour() },
		) { client -> openOptions(client) }
		screens.register(
			name = "spotfarm-editor",
			description = "Mob rule and spot editor after the Hub Crypt preset: rule tabs and the Armor dropdown, the add view, " +
				"the Spots page with a box and the spot menu, then on the Hub a box picked in freecam (Esc first, then air mode " +
				"and Enter) and Escape back to the ClickGUI",
			needsWorld = true,
			script = { editorTour() },
		) { openEditor() }
	}

	// ── Opening ─────────────────────────────────────────────────────────────

	/** Client thread: keeps the config, then opens the ClickGUI on SkyBlock with Spot Farming selected (failsafe alert and slayer on). */
	private fun openOptions(client: Minecraft): Screen {
		val mod = mod()
		configBefore = mod.config().copy()
		val config = mod.config().copy()
		config.uiLastCategory = "SKYBLOCK"
		config.uiLastSection = SECTION
		config.spotFarmFailsafeAlertEnabled = true
		config.spotFarmSlayerEnabled = true
		mod.saveAndApplyConfig(config)
		return XclipsenNebulaScreen(client.gui.screen(), mod)
	}

	/**
	 * Client thread: keeps the config, adds two Custom ESP rules the editor can import (a Hypixel mob group and a name)
	 * next to one it cannot (players), applies the Hub Crypt preset (rules, spot, module on) and opens the editor without a
	 * parent, as a command would.
	 */
	private fun openEditor(): Screen {
		val mod = mod()
		configBefore = mod.config().copy()
		val config = mod.config().copy()
		config.espRules = EspRule.normalizeRules(
			listOf(
				EspRuleTemplate.GOBLINS.create(),
				EspRule.newRule(EspTargetKind.NAME).also {
					it.name = "Zealot"
					it.filterValue = "Zealot"
				},
				EspRuleTemplate.PLAYERS.create(),
			),
		)
		mod.saveAndApplyConfig(config)
		SpotFarmPresets.apply("crypt")?.let { throw IllegalStateException("The Hub Crypt preset failed: $it") }
		return SpotFarmScreen(null, mod)
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.optionsTour() {
		try {
			if (nebula { it.field("compact") } == true) {
				// The compact ClickGUI shows the selected module's settings in an overlay once its card is clicked.
				val card = nebula { it.cardBox(SECTION) }
				click(card.left + 12.0, card.centerY + 6.0)
				waitTicks(LAYER_TICKS)
				if (nebula { it.field("overlayOpen") } != true) throw AssertionError("Clicking the Spot Farming card opened no detail overlay")
				parkAndCapture("overlay")
			}
			expectModule()
			for (tab in listOf("Combat", "Behaviour", "Safety")) {
				clickModuleTab(tab)
				parkAndCapture("tab-${tab.lowercase()}")
			}

			val sound = nebula { it.revealRow("Alert Sound") }
			click(sound.centerX, sound.centerY)
			waitTicks(SETTLE_TICKS)
			if (nebula { it.panelField("soundRow") } == null) throw AssertionError("Clicking \"Alert Sound\" opened no sound picker")
			parkAndCapture("sound")
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(2)
			if (nebula { it.panelField("soundRow") } != null) throw AssertionError("Escape did not close the sound picker")

			// Open editor saves the ClickGUI and opens the editor on top of it; Escape returns to the module.
			clickModuleTab("Farming")
			val button = nebula { it.revealRow("Open editor") }
			click(button.centerX, button.centerY)
			waitTicks(LAYER_TICKS)
			if (onClient { it.gui.screen() } !is SpotFarmScreen) throw AssertionError("Open editor did not open the editor")
			parkAndCapture("editor")
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(LAYER_TICKS)
			expectModule()
		} finally {
			// Closing saves the ClickGUI's working copy; the config goes back after that.
			context.setScreen { null }
			restoreConfig()
		}
	}

	private fun ScreenshotDriver.editorTour() {
		try {
			val compact = sub { Reflect.get(it.screen, "compact") } == true
			// Mob Rules: the first rule's form (the compact layout opens it as a layer), its Match and Armor tabs.
			openRow(0, compact)
			if (compact) parkAndCapture("rule")
			clickTab("Match")
			parkAndCapture("rule-match")
			clickTab("Armor")
			val armor = sub { it.panel().rowBox("Armor") }
			click(armor.centerX, armor.centerY)
			waitTicks(SETTLE_TICKS)
			if (sub { Reflect.get(it.panelObject, "dropdownRow") } == null) throw AssertionError("Clicking \"Armor\" opened no dropdown")
			parkAndCapture("armor-dropdown")
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(2)
			if (sub { Reflect.get(it.panelObject, "dropdownRow") } != null) throw AssertionError("Escape did not close the dropdown first")
			if (compact) closeLayer()

			// The add view: a blank rule, the presets and the Custom ESP rules (Players cannot be imported); Escape leaves it.
			clickFooter("New")
			if (view() != "NEW") throw AssertionError("New did not open the add view")
			parkAndCapture("new-rule")
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(LAYER_TICKS)
			if (view() != "DETAILS") throw AssertionError("Escape did not leave the add view")

			// Spots: Hub Crypt with its boxes below it, then box 2. Off the Hub, Add box here and freecam are greyed out.
			clickFooter("Spots")
			if (section() != "SPOTS") throw AssertionError("Spots did not switch the page")
			parkAndCapture("spots")
			openRow(2, compact)
			if (selectedKind() != "SpotFarmBoxCorners") throw AssertionError("The third row is not a box of the spot")
			parkAndCapture("box")
			if (compact) closeLayer()
			val spotRow = sub { it.listItemBox(0) }
			click(spotRow.centerX, spotRow.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
			waitTicks(SETTLE_TICKS)
			if (!menuOpen()) throw AssertionError("A right-click on the spot opened no menu")
			parkAndCapture("spot-menu")
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(2)
			if (menuOpen()) throw AssertionError("Escape did not close the menu")

			// On the Hub: freecam from the spot's form on its selected box (box 2). Esc first: nothing changes.
			onClient { LocationTracker.applyDevOverride(IslandType.HUB) }
			openRow(0, compact)
			if (selectedKind() != "SpotFarmSpot") throw AssertionError("The first row is not the spot")
			val before = onClient { selectedBox() }
			clickRow("Select area in freecam")
			expectPicker()
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(3)
			expectStatus("Area picking cancelled")
			if (onClient { selectedBox() } != before) throw AssertionError("Cancelling the picker changed the box")

			// A new pick in air mode: corner 1 at the air point, corner 2 three blocks further out, then Enter. The camera
			// first flies back and up a little, so the shot shows the player and the box, not the inside of the own head.
			clickRow("Select area in freecam")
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
			// The editor reloaded the spot and selected the box the picker set.
			if (selectedKind() != "SpotFarmBoxCorners") throw AssertionError("The editor did not select the picked box")
			parkAndCapture("freecam-saved")

			// Back: Escape (after the compact layer) saves and returns to the ClickGUI on Spot Farming.
			if (compact) closeLayer()
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(LAYER_TICKS)
			expectModule()
			parkAndCapture("back")
		} finally {
			onClient { if (FreecamBoxPicker.active) FreecamBoxPicker.close(false) }
			context.setScreen { null }
			onClient {
				LocationTracker.applyDevOverride(null)
				LocationTracker.reset()
			}
			restoreConfig()
		}
	}

	// ── Helpers ─────────────────────────────────────────────────────────────

	/** Puts the config back as the target found it. */
	private fun ScreenshotDriver.restoreConfig() {
		onClient {
			configBefore?.let { mod().saveAndApplyConfig(it) }
			configBefore = null
		}
	}

	/** The ClickGUI is shown with Spot Farming selected. */
	private fun ScreenshotDriver.expectModule() {
		val selected = nebula { (it.field("selected") as Enum<*>?)?.name }
		if (selected != SECTION) throw AssertionError("The ClickGUI shows $selected, not Spot Farming")
	}

	private fun ScreenshotDriver.clickModuleTab(label: String) {
		val box = nebula { it.tabBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(2)
		val active = nebula { it.activeTabLabel() }
		if (active != label) throw AssertionError("Expected the \"$label\" tab, found \"$active\"")
	}

	/** Clicks the [index]-th visible row of the editor's list; the compact layout then shows its detail layer. */
	private fun ScreenshotDriver.openRow(index: Int, compact: Boolean) {
		val row = sub { it.listItemBox(index) }
		click(row.centerX, row.centerY)
		waitTicks(if (compact) LAYER_TICKS else SETTLE_TICKS)
		if (compact && sub { Reflect.get(it.screen, "detailOpen") } != true) throw AssertionError("Clicking row $index opened no detail layer")
	}

	private fun ScreenshotDriver.closeLayer() {
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		if (sub { Reflect.get(it.screen, "detailOpen") } != false) throw AssertionError("Escape did not close the detail layer")
	}

	private fun ScreenshotDriver.clickTab(label: String) {
		val box = sub { it.panel().tabBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(2)
		val active = sub { it.panel().activeTabLabel() }
		if (active != label) throw AssertionError("Expected the \"$label\" tab, found \"$active\"")
	}

	/** Clicks the form row labelled [label] (scrolled into view first), e.g. a button. */
	private fun ScreenshotDriver.clickRow(label: String) {
		val box = sub { it.panel().revealRow(label) }
		click(box.centerX, box.centerY)
	}

	private fun ScreenshotDriver.clickFooter(label: String) {
		val box = sub { it.footerBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(LAYER_TICKS)
	}

	/** Client thread: the selected box of the selected spot (the Hub Crypt after the preset) in the live config. */
	private fun selectedBox(): PickedBox {
		val config = mod().config()
		val spot = config.spotFarmSpots.firstOrNull { it.id == config.spotFarmSelectedSpotId }
			?: throw AssertionError("No spot is selected after the preset")
		val box = spot.boxes.getOrNull(spot.selectedBox)?.box() ?: throw AssertionError("${spot.name} has no selected box")
		return PickedBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)
	}

	private fun ScreenshotDriver.expectPicker() {
		waitTicks(2)
		val (active, screen) = onClient { client -> FreecamBoxPicker.active to client.gui.screen()?.javaClass?.simpleName }
		if (!active || screen != null) throw AssertionError("The freecam button did not open the picker (active $active, screen ${screen ?: "none"})")
	}

	private fun ScreenshotDriver.expectStatus(start: String) {
		val status = sub { Reflect.get(it.screen, "status") as String }
		if (!status.startsWith(start)) throw AssertionError("The editor says \"$status\" instead of \"$start…\"")
	}

	private fun ScreenshotDriver.view(): String = sub { (Reflect.get(it.screen, "view") as Enum<*>).name }

	private fun ScreenshotDriver.section(): String = sub { (Reflect.get(it.screen, "section") as Enum<*>).name }

	/** The class of the selected row's object (a rule, spot or box). */
	private fun ScreenshotDriver.selectedKind(): String? = sub { probe ->
		val list = Reflect.get(probe.screen, "list")!!
		(Reflect.get(list, "selected") as? XclipsenNebulaList.Item)?.key?.javaClass?.simpleName
	}

	private fun ScreenshotDriver.menuOpen(): Boolean = sub { Reflect.get(Reflect.get(it.screen, "contextMenu")!!, "isOpen") == true }

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}

	/** Runs [block] on the client thread against the editor; fails the target when another screen is shown. */
	private fun <T> ScreenshotDriver.sub(block: (SubScreenProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? SpotFarmScreen
			?: throw AssertionError("Expected the Spot Farming editor, found ${client.gui.screen()?.javaClass?.simpleName ?: "no screen"}")
		block(SubScreenProbe(screen))
	}

	/** Runs [read] on the client thread against the ClickGUI; fails the target when another screen is shown. */
	private fun <T> ScreenshotDriver.nebula(read: (NebulaProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaScreen
			?: throw AssertionError("Expected the ClickGUI, found ${client.gui.screen()?.javaClass?.simpleName ?: "no screen"}")
		read(NebulaProbe(screen))
	}

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
}
