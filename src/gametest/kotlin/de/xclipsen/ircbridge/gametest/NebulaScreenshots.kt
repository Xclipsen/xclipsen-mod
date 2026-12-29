package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ActivityProfile
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenNebulaTabs
import de.xclipsen.ircbridge.settings.SettingsRow
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.EditBox
import java.util.UUID

/**
 * The Nebula ClickGUI: every category with an interesting module selected, a second tab, the search with setting
 * matches and the jump to one, the colour and sound pickers, hover and keyboard focus, and the compact layout (run it
 * at a GUI scale where the window is narrower than the compact width, e.g. GUI scale 3 at 1280x720).
 *
 * Before a target opens, a few modules are switched on in the local config, so the cards show a mix of switches.
 * Positions for clicks come from the screen's own cached layout (through [Reflect]), so they are right at every GUI
 * scale; every scripted step checks that it reached the expected state instead of capturing the wrong one.
 */
object NebulaScreenshots : ScreenshotProvider {
	/** Category (enum name) and the module (`ConfigSection` name) selected when the screen opens. */
	private val CATEGORY_TARGETS = listOf(
		"MINING" to "COMMISSIONS",
		"GARDEN" to "PEST_TIMER",
		"GALATEA" to "HIDEONLEAF_MACRO",
		"SAFARI" to "DUPLICO_ESP",
		"DUNGEON" to "DUNGEON_AUTOKICK",
		"SKYBLOCK" to "SLAYER",
		"VISUALS" to "CROSSHAIR",
		"CONTROLS" to "PROFILES",
		"SOCIAL" to "IRC_BRIDGE",
		"SYSTEM" to "INTERFACE",
	)

	/** Second-tab shots of tabbed modules, keyed by the category target that shows the module. */
	private val SECOND_TABS = mapOf("GALATEA" to "Safety", "DUNGEON" to "Limits")

	private const val FLASH_CAPTURE_TICKS = 2
	private const val HOVER_TICKS = 6
	private const val OVERLAY_TICKS = 8

	override fun registerScreenshots(screens: ScreenshotScreens) {
		for ((category, section) in CATEGORY_TARGETS) {
			val tab = SECOND_TABS[category]
			screens.register(
				name = "nebula-${category.lowercase()}",
				description = "Nebula ClickGUI, $category with $section selected" + (tab?.let { "; also its \"$it\" tab" } ?: "") +
					(if (section == "INTERFACE") "; also the accent colour picker" else ""),
				needsWorld = true,
				script = categoryScript(section, tab),
			) { client -> openNebula(client, category, section) }
		}

		screens.register(
			name = "nebula-main",
			description = "Nebula ClickGUI with its default selection (first category, first module with settings)",
			needsWorld = true,
		) { client -> openNebula(client, "MINING", "COMMISSIONS") }

		screens.register(
			name = "nebula-fairysouls",
			description = "SkyBlock with Auto Fairy Souls selected: its settings, the Islands tab with All Islands off and on, then its card found by the search; in the compact layout the detail overlay instead of the tab",
			needsWorld = true,
			script = {
				soulIslands()
				searchedCard("fairy", "AUTO_FAIRY_SOULS")
			},
		) { client -> openNebula(client, "SKYBLOCK", "AUTO_FAIRY_SOULS") }

		screens.register(
			name = "nebula-search",
			description = "Nebula search for \"sound\" with setting matches under the cards, then the jump to one (mid-flash)",
			needsWorld = true,
			script = { searchAndJump() },
		) { client -> openNebula(client, "MINING", "COMMISSIONS") }

		screens.register(
			name = "nebula-pickaxe",
			description = "Pickaxe Cooldown: a hovered card, a keyboard-focused row and the alert sound picker",
			needsWorld = true,
			script = { hoverFocusAndSound() },
		) { client -> openNebula(client, "MINING", "PICKAXE_COOLDOWN") }

		screens.register(
			name = "nebula-mineshaftwarp",
			description = "Mining with Mineshaft AutoWarp selected: the corpse rule with its syntax help, delay and window",
			needsWorld = true,
		) { client -> openNebula(client, "MINING", "MINESHAFT_AUTOWARP") }

		screens.register(
			name = "nebula-autominer",
			description = "Mining with Auto Miner selected: its Start tab, then the Mining tab",
			needsWorld = true,
			script = { selectTab("Mining") },
		) { client -> openNebula(client, "MINING", "AUTO_MINER") }

		screens.register(
			name = "nebula-commissionmacro",
			description = "Mining with Commission Macro selected: its Start tab, then the Events tab (pigeon, Stop at Mineshaft)",
			needsWorld = true,
			script = { selectTab("Events") },
		) { client -> openNebula(client, "MINING", "COMMISSION_MACRO") }

		screens.register(
			name = "nebula-routeminer",
			description = "Mining with Route Miner selected: its Start tab, then the Ores tab (one switch per ore)",
			needsWorld = true,
			script = { selectTab("Ores") },
		) { client -> openNebula(client, "MINING", "ROUTE_MINER") }

		screens.register(
			name = "nebula-chscanner",
			description = "Mining with CH Scanner selected: the four target groups, box style, tracer, chat and title",
			needsWorld = true,
		) { client -> openNebula(client, "MINING", "CH_SCANNER") }

		screens.register(
			name = "nebula-divan",
			description = "Mining with Divan Treasure Macro selected: start setup, end mode, backpack range, safety and display",
			needsWorld = true,
		) { client -> openNebula(client, "MINING", "DIVAN_TREASURE_MACRO") }

		screens.register(
			name = "nebula-sven",
			description = "SkyBlock with Sven Solver selected: its toggles, box style, colour and fight log",
			needsWorld = true,
		) { client -> openNebula(client, "SKYBLOCK", "SVEN_SOLVER") }

		screens.register(
			name = "nebula-spotify",
			description = "Visuals with Spotify Lyrics selected: Lyrics Offset, Visible Lines and Show Cover",
			needsWorld = true,
		) { client -> openNebula(client, "VISUALS", "SPOTIFY_LYRICS") }

		screens.register(
			name = "nebula-macro-start",
			description = "Hideonleaf Macro's Start group with two sample profiles: Profile on Start and Loadout on Start set, then the profile dropdown open",
			needsWorld = true,
			script = { restoringConfig { openRowPopup("Profile on Start", "dropdownPopup", "profiles") } },
		) { client -> openMacroStart(client) }

		screens.register(
			name = "nebula-compact",
			description = "Compact Nebula layout (icon sidebar, one card column): an icon tooltip and the detail overlay",
			needsWorld = true,
			script = { compactOverlay() },
		) { client -> openNebula(client, "MINING", "COMMISSIONS") }
	}

	private fun categoryScript(section: String, tab: String?): (ScreenshotDriver.() -> Unit)? = when {
		tab != null -> { -> selectTab(tab) }
		section == "INTERFACE" -> { -> openRowPopup("Accent Color", "colorRow", "color") }
		else -> null
	}

	/** Switches a few modules on (local config only) and opens the screen on [category] with [section] selected. */
	private fun openNebula(client: Minecraft, category: String, section: String): XclipsenNebulaScreen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		val config = mod.config().copy()
		enableShowcaseModules(config)
		config.uiLastCategory = category
		config.uiLastSection = section
		mod.saveAndApplyConfig(config)
		return XclipsenNebulaScreen(client.gui.screen(), mod)
	}

	/** The config before [openMacroStart] added its sample profiles; [restoringConfig] puts it back. */
	private var savedConfig: BridgeConfig? = null

	/** Two sample Profiles profiles, one picked as the Hideonleaf Macro's "Profile on Start", with loadout 3 (local config only). */
	private fun openMacroStart(client: Minecraft): XclipsenNebulaScreen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		savedConfig = mod.config().copy()
		val config = mod.config().copy()
		enableShowcaseModules(config)
		val profiles = listOf("Hideonleaf", "Farming").map { name -> ActivityProfile().also { it.id = UUID.randomUUID().toString(); it.name = name } }
		config.activityProfiles = (config.activityProfiles + profiles).toMutableList()
		config.hideonleafMacroStartProfileId = profiles.first().id
		config.hideonleafMacroStartLoadoutSlot = 3
		config.uiLastCategory = "GALATEA"
		config.uiLastSection = "HIDEONLEAF_MACRO"
		mod.saveAndApplyConfig(config)
		return try {
			XclipsenNebulaScreen(client.gui.screen(), mod)
		} catch (exception: RuntimeException) {
			// The script that restores the config never runs then.
			savedConfig?.let(mod::saveAndApplyConfig)
			savedConfig = null
			throw exception
		}
	}

	private fun ScreenshotDriver.restoringConfig(block: ScreenshotDriver.() -> Unit) {
		try {
			block()
		} finally {
			onClient { _ ->
				savedConfig?.let { saved -> XclipsenIrcBridgeClient.instance?.saveAndApplyConfig(saved) }
				savedConfig = null
			}
		}
	}

	/** Modules that only render or alert locally; nothing here connects, sends commands or moves the player. */
	private fun enableShowcaseModules(config: BridgeConfig) {
		config.pickaxeAbilityCooldownModuleEnabled = true
		config.pickaxeAbilityCooldownAlertEnabled = true
		config.commissionsModuleEnabled = true
		config.corpseEspModuleEnabled = true
		config.pestTimerModuleEnabled = true
		config.visitorHelperModuleEnabled = true
		config.duplicoEspModuleEnabled = true
		config.m5ModuleEnabled = true
		config.slayerModuleEnabled = true
		config.fireFreezeModuleEnabled = true
		config.customCrosshairModuleEnabled = true
		config.waypointsModuleEnabled = true
		config.profilesModuleEnabled = true
		config.chatModuleEnabled = true
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.selectTab(label: String) {
		val box = nebula { it.tabBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(2)
		val active = nebula { it.activeTabLabel() }
		if (active != label) throw AssertionError("Expected the \"$label\" tab, found \"$active\"")
		parkAndCapture("tab-${label.lowercase()}")
	}

	/** Clicks the settings row labelled [label] and captures the popup that opens (the screen field [popupField]). */
	private fun ScreenshotDriver.openRowPopup(label: String, popupField: String, captureLabel: String) {
		val box = nebula { it.rowBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(3)
		if (nebula { it.panelField(popupField) } == null) throw AssertionError("Clicking \"$label\" opened no popup ($popupField is null)")
		parkAndCapture(captureLabel)
	}

	private fun ScreenshotDriver.searchAndJump() {
		clickWidget { it is EditBox }
		type("sound")
		waitTicks(3)
		parkAndCapture("results")

		val line = nebula { probe -> probe.firstVisibleMatchLine() }
		click(line.centerX, line.centerY)
		waitTicks(FLASH_CAPTURE_TICKS)
		context.input.setCursorPos(-1.0, -1.0)
		if (nebula { it.panelField("flashSetting") } == null) throw AssertionError("Clicking a setting match started no flash")
		capture("jump")
	}

	private fun ScreenshotDriver.hoverFocusAndSound() {
		// Hover the text of a card that is not selected (the switch would only add its own hover).
		val card = nebula { it.cardBox("COMMISSIONS") }
		hover(card.left + 12.0, card.centerY + 6.0)
		waitTicks(HOVER_TICKS)
		capture("hover")

		// Up from no focus goes to the last focusable row; a second press to the one above it.
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(1)
		pressKey(InputConstants.KEY_UP)
		pressKey(InputConstants.KEY_UP)
		waitTicks(3)
		if (nebula { it.focusedRowLabel() } == null) throw AssertionError("The arrow keys focused no settings row")
		capture("focus")

		openRowPopup("Alert Sound", "soundRow", "sound")
	}

	private fun ScreenshotDriver.compactOverlay() {
		if (nebula { it.field("compact") } != true) throw AssertionError("The window is not compact; run this target at a larger GUI scale")
		val icon = nebula { it.categoryBox(2) }
		hover(icon.centerX, icon.centerY)
		waitTicks(HOVER_TICKS)
		capture("tooltip")
		openOverlay("COMMISSIONS")
	}

	/** The switches of the islands, dimmed and, with All Islands on for a moment, usable. */
	private fun ScreenshotDriver.soulIslands() {
		if (nebula { it.field("compact") } == true) return
		selectTab("Islands")
		repeat(2) { count ->
			val box = nebula { it.rowBox("All Islands") }
			click(box.centerX, box.centerY)
			waitTicks(3)
			if (count == 0) parkAndCapture("all-islands")
		}
	}

	/** Searches for [text], which must show the card of [section], and opens it where the settings are an overlay. */
	private fun ScreenshotDriver.searchedCard(text: String, section: String) {
		clickWidget { it is EditBox }
		type(text)
		waitTicks(3)
		if (section !in nebula { it.cardSections() }) throw AssertionError("Searching \"$text\" does not show $section")
		parkAndCapture("card")
		if (nebula { it.field("compact") } == true) openOverlay(section)
	}

	private fun ScreenshotDriver.openOverlay(section: String) {
		val card = nebula { it.cardBox(section) }
		click(card.left + 12.0, card.centerY + 6.0)
		waitTicks(OVERLAY_TICKS)
		if (nebula { it.field("overlayOpen") } != true) throw AssertionError("Clicking the card opened no detail overlay")
		parkAndCapture("overlay")
	}

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}

	private fun <T> ScreenshotDriver.nebula(block: (NebulaProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaScreen
			?: throw AssertionError("Expected the Nebula screen, found ${client.gui.screen()?.javaClass?.name}")
		block(NebulaProbe(screen))
	}
}

/**
 * Reads the cached layout of a [XclipsenNebulaScreen] (and of its shared settings panel) through [Reflect]: the
 * gametest source set cannot see their private members. Client thread only; a renamed member fails the target with the
 * missing name.
 */
internal class NebulaProbe(private val screen: XclipsenNebulaScreen) {
	private val pad = constant("PAD")
	private val panel: Any = Reflect.get(screen, "panel")!!

	fun field(name: String): Any? = Reflect.get(screen, name)

	fun panelField(name: String): Any? = Reflect.get(panel, name)

	private fun int(name: String): Int = Reflect.int(screen, name)

	private fun constant(name: String): Int = Reflect.constant(XclipsenNebulaScreen::class.java, name) as Int

	private fun cards(): List<Any> = (field("cards") as List<*>).filterNotNull()

	/** `ConfigSection` names of the module cards shown (e.g. the search results). */
	fun cardSections(): List<String> = cards().mapNotNull { (Reflect.get(it, "section") as Enum<*>?)?.name }

	/** The on-screen box of the card of the module [section] (a `ConfigSection` name). */
	fun cardBox(section: String): Box {
		val card = cards().firstOrNull { (Reflect.get(it, "section") as Enum<*>?)?.name == section }
			?: throw AssertionError("No card for $section")
		return boxOf(card)
	}

	private fun boxOf(card: Any): Box {
		val left = int("midLeft") + pad + Reflect.int(card, "x")
		val top = cardsTop() + Reflect.int(card, "y") - int("cardScroll")
		return Box(left, top, left + Reflect.int(card, "width"), top + Reflect.int(card, "height"))
	}

	private fun cardsTop(): Int = Reflect.call(screen, "cardsTop") as Int

	/** The first setting match line (one that jumps) lying fully inside the visible card area. */
	fun firstVisibleMatchLine(): Box {
		val areaTop = cardsTop()
		val areaBottom = int("winBottom") - pad
		for (card in cards()) {
			if (Reflect.get(card, "section") == null) continue
			val box = boxOf(card)
			for (line in (Reflect.get(card, "matchLines") as List<*>).filterNotNull()) {
				if (Reflect.get(line, "entry") == null) continue
				val top = box.top + Reflect.int(line, "offset")
				if (top < areaTop || top + 9 > areaBottom) continue
				return Box(box.left + constant("CARD_PAD"), top, box.right - constant("CARD_PAD"), top + 8)
			}
		}
		throw AssertionError("The search shows no visible setting match")
	}

	fun categoryBox(index: Int): Box {
		val top = Reflect.call(screen, "categoryTop", index) as Int
		return Box(int("winLeft") + 4, top, int("sideRight") - 4, top + int("categoryRowHeight"))
	}

	fun tabBox(label: String): Box = PanelProbe(panel).tabBox(label)

	fun activeTabLabel(): String? = PanelProbe(panel).activeTabLabel()

	fun rowBox(label: String): Box = PanelProbe(panel).rowBox(label)

	fun focusedRowLabel(): String? = PanelProbe(panel).focusedRowLabel()
}

/** Reads the shared settings panel (`XclipsenSettingsPanel`) of a Nebula screen or sub-screen through [Reflect]. */
internal class PanelProbe(private val panel: Any) {
	private fun tabs(): XclipsenNebulaTabs = Reflect.get(panel, "tabs") as XclipsenNebulaTabs

	/** The on-screen box of the tab labelled [label]. */
	fun tabBox(label: String): Box {
		val tabs = tabs()
		val index = tabs.labels.indexOf(label)
		if (index < 0) throw AssertionError("No tab \"$label\" (tabs: ${tabs.labels.joinToString()})")
		val left = Reflect.int(panel, "left")
		val top = Reflect.int(panel, "top")
		return Box(left + tabs.left(index), top, left + tabs.right(index), top + XclipsenNebulaTabs.HEIGHT)
	}

	fun activeTabLabel(): String? = tabs().labels.getOrNull(Reflect.int(panel, "tab"))

	/** The box of the visible settings row labelled [label] (the [occurrence]-th one, counting from 0). */
	fun rowBox(label: String, occurrence: Int = 0): Box {
		val bounds = Reflect.call(panel, "rowBounds", row(label, occurrence))!!
		return Box(Reflect.int(bounds, "left"), Reflect.int(bounds, "top"), Reflect.int(bounds, "right"), Reflect.int(bounds, "bottom"))
	}

	/** Scrolls the row labelled [label] fully into view (as keyboard focus does) and returns its box. */
	fun revealRow(label: String, occurrence: Int = 0): Box {
		Reflect.call(panel, "ensureVisible", row(label, occurrence))
		return rowBox(label, occurrence)
	}

	private fun row(label: String, occurrence: Int): SettingsRow {
		val layout = Reflect.call(panel, "ensureLayout") ?: throw AssertionError("No settings layout")
		return (Reflect.call(layout, "getRows") as List<*>).filterIsInstance<SettingsRow>()
			.filter { it.setting?.label == label }
			.getOrNull(occurrence)
			?: throw AssertionError("No visible settings row \"$label\" #$occurrence")
	}

	fun focusedRowLabel(): String? = (Reflect.call(panel, "focusedRow") as SettingsRow?)?.setting?.label
}
