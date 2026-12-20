package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.PestTimerHudElement
import de.xclipsen.ircbridge.CustomEspScreen
import de.xclipsen.ircbridge.DailiesCatalog
import de.xclipsen.ircbridge.DailiesFeature
import de.xclipsen.ircbridge.DailiesScreen
import de.xclipsen.ircbridge.EspCategory
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.EspRuleTemplate
import de.xclipsen.ircbridge.EspTargetKind
import de.xclipsen.ircbridge.XclipsenHudEditorScreen
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen

/**
 * The editors moved onto the Nebula sub-screen base: Custom ESP (the rule tree and a rule's tabs, the colour picker, a
 * category, the templates, an armed Delete, a rule's menu and Escape back to the ClickGUI), the Dailies (the overview,
 * a task's form and Timer tab, Choose mode) and the full-canvas HUD editor (elements, a selection, scaling with the wheel,
 * a drag with the chrome hidden, an element's menu); the ESP and Dailies also in the compact layout (GUI scale 3 at
 * 1280x720). Everything is seeded into the local config only; nothing is sent.
 */
object EditorScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 3
	private const val LAYER_TICKS = 8
	/** The rows of the seeded ESP list: the Uncategorized group, two rules, Mining with two rules, Garden with one. */
	private const val GOBLINS_ROW = 4
	/** The incomplete rule, still visible in the compact list. */
	private const val TREASURE_ROW = 2
	private const val MINING_ROW = 3
	/** The Honey Trees task in the seeded Dailies overview (below Garden, Pest Traps and the Galatea group). */
	private const val HONEY_TREES_ROW = 3

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "esp",
			description = "Custom ESP: the rule tree with a rule's Rule tab; Target, Islands, Look with the colour picker, an armed Delete, " +
				"a rule's menu, a category, the templates and Escape back to the ClickGUI",
			needsWorld = true,
			script = { espTour() },
		) { openEsp() }

		screens.register(
			name = "esp-compact",
			description = "Custom ESP in the compact layout (run at GUI scale 3 at 1280x720): the list, then a rule's detail layer",
			needsWorld = true,
			script = { compactDetail(TREASURE_ROW) },
		) { openEsp() }

		screens.register(
			name = "dailies",
			description = "Dailies: the overview with a task's Status form; another task with its Timer tab, Choose mode and Escape back to the ClickGUI",
			needsWorld = true,
			script = { dailiesTour() },
		) { openDailies() }

		screens.register(
			name = "dailies-compact",
			description = "Dailies in the compact layout (run at GUI scale 3 at 1280x720): the list, then a task's detail layer",
			needsWorld = true,
			script = { compactDetail(HONEY_TREES_ROW) },
		) { openDailies() }

		screens.register(
			name = "hud-editor",
			description = "HUD editor over a world: the enabled elements, one selected, scaled with the wheel, dragged (chrome hidden), " +
				"its menu, and Escape back to the ClickGUI on Interface",
			needsWorld = true,
			script = { hudEditorTour() },
		) { openHudEditor() }

		screens.register(
			name = "hud-spotify-lyrics",
			description = "HUD editor with the Spotify Lyrics card's sample song: 5 lines, 2 s later, then 7 lines, then 3 lines without the cover",
			needsWorld = true,
			script = { spotifyLyricsTour() },
		) { openSpotifyLyricsEditor() }
	}

	// ── Seeds ───────────────────────────────────────────────────────────────

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }

	/** Two categories (Garden switched off), rules in and outside them, one incomplete; opened without a parent, as the command does. */
	private fun openEsp(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.espModuleEnabled = true
		val categories = mutableListOf(EspCategory.named("Mining"), EspCategory.named("Garden").also { it.enabled = false })
		val rules = mutableListOf(
			EspRuleTemplate.PLAYERS.create(),
			EspRule.newRule(EspTargetKind.NAME).also {
				it.name = "Treasure chest"
				it.enabled = false
			},
			EspRuleTemplate.GOBLINS.create().also {
				it.category = "Mining"
				it.tracerEnabled = true
			},
			EspRuleTemplate.TITANIUM.create().also { it.category = "Mining" },
			EspRuleTemplate.PESTS.create().also { it.category = "Garden" },
		)
		config.espCategories = categories
		config.espRules = EspCategory.ordered(EspRule.normalizeRules(rules), categories)
		mod.saveAndApplyConfig(config)
		return CustomEspScreen(null, mod)
	}

	/** Eight chosen dailies, two of them done and one partly; opened without a parent. */
	private fun openDailies(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.dailiesModuleEnabled = true
		config.dailiesHudEnabled = true
		config.dailiesSelectedTasks = mutableListOf(
			DailiesCatalog.EXPERIMENT, DailiesCatalog.COMMISSIONS, DailiesCatalog.PUZZLER, DailiesCatalog.FETCHUR,
			DailiesCatalog.STARLYN, DailiesCatalog.HONEY_TREES, DailiesCatalog.PEST_TRAPS, DailiesCatalog.UBIK,
		)
		mod.saveAndApplyConfig(config)
		for (id in config.dailiesSelectedTasks) DailiesFeature.task(id)?.let(DailiesFeature::clearProgress)
		DailiesFeature.task(DailiesCatalog.PUZZLER)?.let { DailiesFeature.toggleComplete(it) }
		DailiesFeature.task(DailiesCatalog.FETCHUR)?.let { DailiesFeature.toggleComplete(it) }
		DailiesFeature.task(DailiesCatalog.COMMISSIONS)?.let { DailiesFeature.setProgress(it, 2) }
		return DailiesScreen(null, mod)
	}

	/** Commissions, the pickaxe cooldown and the pest timer at their default places (not the Dailies HUD, which shares the commissions' place). */
	private fun openHudEditor(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.commissionsModuleEnabled = true
		config.commissionsHudEnabled = true
		config.pickaxeAbilityCooldownModuleEnabled = true
		config.pestTimerModuleEnabled = true
		config.pestTimerHudEnabled = true
		config.dailiesHudEnabled = false
		config.hudElements = mutableMapOf()
		mod.saveAndApplyConfig(config)
		return XclipsenHudEditorScreen(null, mod)
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.espTour() {
		clickRow(GOBLINS_ROW)
		clickTab("Target")
		parkAndCapture("target")
		clickTab("Islands")
		parkAndCapture("islands")

		clickTab("Look")
		val color = sub { it.panel().rowBox("Color") }
		click(color.centerX, color.centerY)
		waitTicks(SETTLE_TICKS)
		if (sub { Reflect.get(it.panelObject, "colorRow") } == null) throw AssertionError("Clicking Color opened no colour picker")
		parkAndCapture("color-picker")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (sub { Reflect.get(it.panelObject, "colorRow") } != null) throw AssertionError("Escape did not close the colour picker")

		clickFooter("Delete")
		if (field("armedAction") == null) throw AssertionError("Delete did not arm")
		parkAndCapture("delete-armed")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (field("armedAction") != null) throw AssertionError("Escape did not disarm Delete")

		val row = sub { it.listItemBox(GOBLINS_ROW) }
		click(row.centerX, row.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
		waitTicks(SETTLE_TICKS)
		if (!menuOpen()) throw AssertionError("Right-clicking a rule opened no menu")
		capture("menu")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)

		clickRow(MINING_ROW)
		parkAndCapture("category")

		clickFooter("New")
		if (view() != "TEMPLATES") throw AssertionError("New did not show the templates")
		parkAndCapture("templates")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (view() != "DETAILS") throw AssertionError("Escape did not leave the templates")

		escapeToClickGui("CUSTOM_ESP")
	}

	private fun ScreenshotDriver.dailiesTour() {
		clickRow(HONEY_TREES_ROW)
		parkAndCapture("task")
		clickTab("Timer")
		parkAndCapture("task-timer")
		clickFooter("Choose")
		if ((field("mode") as Enum<*>).name != "CHOOSE") throw AssertionError("Choose did not switch the mode")
		parkAndCapture("choose")
		escapeToClickGui("DAILIES")
	}

	private fun ScreenshotDriver.compactDetail(row: Int) {
		if (field("compact") != true) throw AssertionError("The window is not compact; run this target at a larger GUI scale")
		clickRow(row)
		waitTicks(LAYER_TICKS)
		if (field("detailOpen") != true) throw AssertionError("Clicking a row opened no detail layer")
		parkAndCapture("detail")
	}

	/** The Spotify Lyrics card (module on, default settings) at its default place in the HUD editor; the sample song plays. */
	private fun openSpotifyLyricsEditor(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.spotifyLyricsModuleEnabled = true
		config.spotifyLyricsVisibleLines = 5
		config.spotifyLyricsShowCover = true
		config.commissionsHudEnabled = false
		config.pestTimerHudEnabled = false
		config.dailiesHudEnabled = false
		config.hudElements = mutableMapOf()
		mod.saveAndApplyConfig(config)
		return XclipsenHudEditorScreen(null, mod)
	}

	private fun ScreenshotDriver.spotifyLyricsTour() {
		waitTicks(40)
		parkAndCapture("later")
		setSpotifyLyrics(visibleLines = 7, showCover = true)
		parkAndCapture("seven")
		setSpotifyLyrics(visibleLines = 3, showCover = false)
		parkAndCapture("three-nocover")
		// The next GUI scale and target start from the defaults again.
		setSpotifyLyrics(visibleLines = 5, showCover = true)
	}

	private fun ScreenshotDriver.setSpotifyLyrics(visibleLines: Int, showCover: Boolean) {
		onClient {
			val mod = mod()
			val config = mod.config().copy()
			config.spotifyLyricsVisibleLines = visibleLines
			config.spotifyLyricsShowCover = showCover
			mod.saveAndApplyConfig(config)
		}
		// The card morphs to the new height over 400 ms.
		waitTicks(12)
	}

	private fun ScreenshotDriver.hudEditorTour() {
		val element = PestTimerHudElement
		val box = elementBox(element)
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
		if (field("selected") !== element) throw AssertionError("Clicking ${element.displayName} did not select it")
		parkAndCapture("selected")

		hover(box.centerX, box.centerY)
		repeat(3) {
			context.input.scroll(1.0)
			waitTicks(1)
		}
		val scale = onClient { element.editorPlacement(lastContext()).scale }
		if (scale < 1.25f) throw AssertionError("The wheel did not scale ${element.displayName} (scale $scale)")
		capture("scaled")

		val scaled = elementBox(element)
		hover(scaled.centerX, scaled.centerY)
		context.input.holdMouse(InputConstants.MOUSE_BUTTON_LEFT)
		waitTicks(1)
		repeat(4) {
			context.input.moveCursor(24.0, 16.0)
			waitTicks(1)
		}
		if (!onClient { element.isDragging }) throw AssertionError("Holding the mouse on ${element.displayName} started no drag")
		capture("dragging")
		context.input.releaseMouse(InputConstants.MOUSE_BUTTON_LEFT)
		waitTicks(SETTLE_TICKS)

		val moved = elementBox(element)
		click(moved.centerX, moved.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
		waitTicks(SETTLE_TICKS)
		if (!menuOpen()) throw AssertionError("Right-clicking an element opened no menu")
		capture("menu")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)

		escapeToClickGui("INTERFACE")
	}

	// ── Helpers ─────────────────────────────────────────────────────────────

	/** The on-screen box of [element] in the HUD editor, from the frame context the editor keeps. */
	private fun ScreenshotDriver.elementBox(element: XclipsenHudElement): Box = onClient {
		val placement = element.editorPlacement(lastContext())
		Box(
			placement.x.toInt(),
			placement.y.toInt(),
			(placement.x + element.width * placement.scale).toInt(),
			(placement.y + element.height * placement.scale).toInt(),
		)
	}

	private fun lastContext(): GuiGraphicsExtractor {
		val screen = Minecraft.getInstance().gui.screen() ?: throw AssertionError("No screen open")
		return Reflect.get(screen, "lastContext") as GuiGraphicsExtractor? ?: throw AssertionError("The HUD editor has drawn no frame yet")
	}

	private fun ScreenshotDriver.escapeToClickGui(section: String) {
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		val back = onClient { client -> client.gui.screen() }
		if (back !is XclipsenNebulaScreen) throw AssertionError("Escape went to ${back?.javaClass?.name}, not the ClickGUI")
		val selected = onClient { (Reflect.get(back, "selected") as Enum<*>?)?.name }
		if (selected != section) throw AssertionError("The ClickGUI opened on $selected, not on $section")
		parkAndCapture("back")
	}

	private fun ScreenshotDriver.clickRow(index: Int) {
		val row = sub { it.listItemBox(index) }
		click(row.centerX, row.centerY)
		waitTicks(SETTLE_TICKS)
	}

	private fun ScreenshotDriver.clickTab(label: String) {
		val box = sub { it.panel().tabBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(2)
		val active = sub { it.panel().activeTabLabel() }
		if (active != label) throw AssertionError("Expected the \"$label\" tab, found \"$active\"")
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

	private fun <T> ScreenshotDriver.sub(block: (SubScreenProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaSubScreen
			?: throw AssertionError("Expected a Nebula sub-screen, found ${client.gui.screen()?.javaClass?.name}")
		block(SubScreenProbe(screen))
	}
}
