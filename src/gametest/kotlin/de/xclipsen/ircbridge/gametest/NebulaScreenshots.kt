package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ActivityProfile
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.settings.ChipRowSetting
import de.xclipsen.ircbridge.settings.SettingsRow
import de.xclipsen.ircbridge.settings.SliderSetting
import net.minecraft.client.Minecraft
import java.util.UUID

/**
 * The menu's Modules tab: every category with an interesting module open, a second group of its settings, the search with
 * modules and settings and the jump to one, the colour and sound pickers, hover and keyboard focus.
 *
 * Before a target opens, a few modules are switched on in the local config, so the list shows a mix of switches.
 * Positions for clicks come from the screen's own cached layout (through [Reflect]), so they are right at every window
 * size; every scripted step checks that it reached the expected state instead of capturing the wrong one.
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
	/** Longer than the pointer has to rest on a slider before the wheel changes it. */
	private const val REST_TICKS = 8
	/** So a click before does not count towards a double-click. */
	private const val CLICK_PAUSE_TICKS = 8
	/** In narrower rows a search result shows no path (see `XclipsenSettingsPanel`). */
	private const val RESULT_PATH_MIN_ROW = 420

	override fun registerScreenshots(screens: ScreenshotScreens) {
		for ((category, section) in CATEGORY_TARGETS) {
			val tab = SECOND_TABS[category]
			screens.register(
				name = "nebula-${category.lowercase()}",
				description = "Modules, $category with $section open" + (tab?.let { "; also its \"$it\" group" } ?: "") +
					(if (section == "INTERFACE") "; also the accent colour picker" else ""),
				needsWorld = true,
				script = categoryScript(section, tab),
			) { client -> openNebula(client, category, section) }
		}

		screens.register(
			name = "nebula-main",
			description = "Modules, Mining with Commissions open",
			needsWorld = true,
		) { client -> openNebula(client, "MINING", "COMMISSIONS") }

		screens.register(
			name = "nebula-fairysouls",
			description = "SkyBlock with Auto Fairy Souls selected: its settings, the islands with All Islands off and on, then the module found by the search",
			needsWorld = true,
			script = {
				soulIslands()
				searchedCard("fairy", "AUTO_FAIRY_SOULS")
			},
		) { client -> openNebula(client, "SKYBLOCK", "AUTO_FAIRY_SOULS") }

		screens.register(
			name = "nebula-search",
			description = "The search for \"sound\" with modules and settings, then the jump to one in its module (mid-flash)",
			needsWorld = true,
			script = { searchAndJump() },
		) { client -> openNebula(client, "MINING", "COMMISSIONS") }

		screens.register(
			name = "nebula-pickaxe",
			description = "Pickaxe Cooldown: a hovered module, a keyboard-focused setting and the alert sound picker",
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
			description = "Mining with Auto Miner open, down to its Mining group",
			needsWorld = true,
			script = { selectTab("Mining") },
		) { client -> openNebula(client, "MINING", "AUTO_MINER") }

		screens.register(
			name = "nebula-commissionmacro",
			description = "Mining with Commission Macro open, down to its Events group (pigeon, Stop at Mineshaft)",
			needsWorld = true,
			script = { selectTab("Events") },
		) { client -> openNebula(client, "MINING", "COMMISSION_MACRO") }

		screens.register(
			name = "nebula-routeminer",
			description = "Mining with Route Miner open, down to its Ores group (one switch per ore)",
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
			name = "nebula-gestures",
			description = "The wheel over a slider, a double-click back to its default, and a wipe over several modules' switches",
			needsWorld = true,
			script = { restoringConfig { wheelAndWipe() } },
		) { client -> openNebula(client, "VISUALS", "SPOTIFY_LYRICS") }

		screens.register(
			name = "nebula-macro-start",
			description = "Hideonleaf Macro's Start group with two sample profiles: Profile on Start and Loadout on Start set, then the profile dropdown open",
			needsWorld = true,
			script = { restoringConfig { openRowPopup("Profile on Start", "dropdownPopup", "profiles") } },
		) { client -> openMacroStart(client) }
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

	/** Scrolls the open module to its settings group [label]. */
	private fun ScreenshotDriver.selectTab(label: String) {
		nebula { it.revealGroup(label) }
		waitTicks(2)
		parkAndCapture("group-${label.lowercase()}")
	}

	/** Clicks the settings row labelled [label] and captures the popup that opens (the screen field [popupField]). */
	private fun ScreenshotDriver.openRowPopup(label: String, popupField: String, captureLabel: String) {
		val box = nebula { it.revealSetting(label) }
		click(box.centerX, box.centerY)
		waitTicks(3)
		if (nebula { it.panelField(popupField) } == null) throw AssertionError("Clicking \"$label\" opened no popup ($popupField is null)")
		parkAndCapture(captureLabel)
	}

	private fun ScreenshotDriver.searchAndJump() {
		// Typing starts the search without a click into its field.
		type("sound")
		waitTicks(3)
		if (nebula { it.cardSections() }.isEmpty()) throw AssertionError("Typing started no search")
		parkAndCapture("results")
		if (nebula { it.rowWidth() } < RESULT_PATH_MIN_ROW) return

		val path = nebula { it.resultPathBox("Alert Sound") }
		click(path.centerX, path.centerY)
		waitTicks(FLASH_CAPTURE_TICKS)
		context.input.setCursorPos(-1.0, -1.0)
		if (nebula { it.panelField("flashSetting") } == null) throw AssertionError("Clicking a result's path did not show it in its module")
		capture("jump")
	}

	private fun ScreenshotDriver.wheelAndWipe() {
		fun offset(): String = nebula { it.sliderValue("Lyrics Offset") }
		val row = nebula { it.revealSetting("Lyrics Offset") }
		val initial = offset()
		hover(row.left + 10.0, row.centerY)
		waitTicks(REST_TICKS)
		context.input.scroll(1.0)
		waitTicks(2)
		if (offset() != initial) throw AssertionError("The wheel over the label changed the slider to ${offset()}")
		nebula { it.revealSetting("Lyrics Offset") }
		val rail = nebula { it.railBox("Lyrics Offset") }
		hover(rail.centerX + 1, rail.centerY)
		waitTicks(REST_TICKS)
		context.input.scroll(1.0)
		waitTicks(2)
		if (offset() == initial) throw AssertionError("The wheel over the rail did not change the slider")
		capture("wheel")
		click(rail.left + 1.0, rail.centerY)
		val low = offset()
		waitTicks(CLICK_PAUSE_TICKS)
		doubleClick(rail.left + 1.0, rail.centerY)
		waitTicks(2)
		if (low == initial || offset() != initial) throw AssertionError("The double-click went from $low to ${offset()}, not to the default $initial")
		parkAndCapture("reset")

		val sections = nebula { it.cardSections() }
		val open = sections.indexOf("SPOTIFY_LYRICS")
		val wiped = if (open + 3 < sections.size) sections.subList(open + 1, open + 4) else sections.subList(open - 3, open)
		val from = nebula { it.revealRow(wiped.last()); it.revealRow(wiped.first()) }
		val to = nebula { it.rowBoxOf(wiped.last()) }
		val wanted = !nebula { it.moduleOn(wiped.first()) }
		drag(Pair(from.right - 24.0, from.centerY), Pair(to.right - 24.0, to.centerY)) { capture("wipe") }
		waitTicks(2)
		for (section in wiped) if (nebula { it.moduleOn(section) } != wanted) throw AssertionError("The wipe left $section at ${!wanted}")
	}

	private fun ScreenshotDriver.hoverFocusAndSound() {
		val row = nebula { it.revealRow("COMMISSIONS") }
		hover(row.left + 40.0, row.centerY)
		waitTicks(HOVER_TICKS)
		capture("hover")

		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(1)
		// From the first row down into the settings of the open module.
		repeat(nebula { it.cardSections().indexOf("PICKAXE_COOLDOWN") } + 3) { pressKey(InputConstants.KEY_DOWN) }
		waitTicks(3)
		if (nebula { it.focusedRowLabel() } == null) throw AssertionError("The arrow keys focused no settings row")
		capture("focus")

		openRowPopup("Alert Sound", "soundRow", "sound")
	}

	/** The switches of the islands, dimmed and, with All Islands on for a moment, usable. */
	private fun ScreenshotDriver.soulIslands() {
		selectTab("Islands")
		repeat(2) { count ->
			val box = nebula { it.rowBox("All Islands") }
			click(box.centerX, box.centerY)
			waitTicks(3)
			if (count == 0) parkAndCapture("all-islands")
		}
	}

	/** Searches for [text], which must show the module [section]. */
	private fun ScreenshotDriver.searchedCard(text: String, section: String) {
		type(text)
		waitTicks(3)
		if (section !in nebula { it.cardSections() }) throw AssertionError("Searching \"$text\" does not show $section")
		parkAndCapture("search")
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
	private val panel: Any = Reflect.get(screen, "panel")!!

	fun field(name: String): Any? = Reflect.get(screen, name)

	fun panelField(name: String): Any? = Reflect.get(panel, name)

	private fun rows(): List<Any> {
		Reflect.call(screen, "ensureRows")
		return (field("itemRows") as List<*>).filterNotNull()
	}

	private fun sectionOf(row: Any): String? = (Reflect.get(row, "section") as Enum<*>?)?.name

	/** `ConfigSection` names of the modules listed (e.g. the search results). */
	fun cardSections(): List<String> = rows().mapNotNull(::sectionOf)

	/** Scrolls the row of the module [section] (a `ConfigSection` name) into view and returns the box of its first line. */
	fun revealRow(section: String): Box {
		val row = rows().firstOrNull { sectionOf(it) == section } ?: throw AssertionError("No row for $section")
		val height = Reflect.constant(XclipsenNebulaScreen::class.java, "ROW_HEIGHT") as Int
		val top = Reflect.int(row, "top")
		Reflect.call(screen, "reveal", top, top + height)
		return rowBoxOf(section)
	}

	/** The box of that module's first line where it is now, without scrolling. */
	fun rowBoxOf(section: String): Box {
		val row = rows().firstOrNull { sectionOf(it) == section } ?: throw AssertionError("No row for $section")
		val height = Reflect.constant(XclipsenNebulaScreen::class.java, "ROW_HEIGHT") as Int
		val top = Reflect.int(row, "top")
		val clipTop = Reflect.int(field("listClip")!!, "top")
		val y = clipTop + top - Reflect.int(screen, "scroll")
		return Box(Reflect.int(screen, "contentLeft"), y, Reflect.int(screen, "contentRight"), y + height)
	}

	/** The box of the result of another tab called [name]. */
	fun entryBox(name: String): Box {
		val row = rows().firstOrNull { Reflect.get(it, "entry") != null && Reflect.get(it, "name") == name } ?: throw AssertionError("The search shows no entry \"$name\"")
		val height = Reflect.constant(XclipsenNebulaScreen::class.java, "ROW_HEIGHT") as Int
		val y = Reflect.int(field("listClip")!!, "top") + Reflect.int(row, "top") - Reflect.int(screen, "scroll")
		return Box(Reflect.int(screen, "contentLeft"), y, Reflect.int(screen, "contentRight"), y + height)
	}

	/** The star in the row of [section]. */
	fun starX(): Double = (Reflect.call(screen, "starLeft") as Int) + 4.0

	fun moduleOn(section: String): Boolean {
		val row = rows().first { sectionOf(it) == section }
		return Reflect.call(Reflect.get(row, "section")!!, "isEnabled", field("workingCopy")) as Boolean
	}

	fun railBox(label: String): Box = PanelProbe(panel).railBox(label)

	fun sliderValue(label: String): String = PanelProbe(panel).sliderValue(label, field("workingCopy") as BridgeConfig)

	fun rowWidth(): Int = Reflect.call(panel, "rowWidth") as Int

	/** The path of the search result [label]; a click on it opens the module there. */
	fun resultPathBox(label: String): Box {
		val box = revealSetting(label)
		return Box(box.left + 152, box.top, box.left + 190, box.bottom)
	}

	fun revealGroup(label: String): Box = PanelProbe(panel).revealGroup(label)

	fun revealSetting(label: String): Box = PanelProbe(panel).revealRow(label)

	fun rowBox(label: String): Box = revealSetting(label)

	fun focusedRowLabel(): String? = PanelProbe(panel).focusedRowLabel()
}

/** Reads the shared settings panel (`XclipsenSettingsPanel`) of a Nebula screen or sub-screen through [Reflect]. */
internal class PanelProbe(private val panel: Any) {
	private fun rows(): List<SettingsRow> {
		val layout = Reflect.call(panel, "ensureLayout") ?: throw AssertionError("No settings layout")
		return (Reflect.call(layout, "getRows") as List<*>).filterIsInstance<SettingsRow>()
	}

	/** Scrolls the group captioned [label] into view, its last row first, and returns the caption's box. */
	fun revealGroup(label: String): Box {
		val rows = rows()
		val start = rows.indexOfFirst { it.caption == label }
		if (start < 0) throw AssertionError("No group \"$label\" (groups: ${rows.mapNotNull { it.caption }.joinToString()})")
		val end = (start + 1 until rows.size).firstOrNull { rows[it].caption != null } ?: rows.size
		Reflect.call(panel, "ensureVisible", rows[end - 1])
		Reflect.call(panel, "ensureVisible", rows[start])
		return boxOf(rows[start])
	}

	/** The box of the visible settings row labelled [label] (the [occurrence]-th one, counting from 0). */
	fun rowBox(label: String, occurrence: Int = 0): Box {
		return boxOf(row(label, occurrence))
	}

	/** The rail of the slider [label]; a click on its left edge sets the lowest value. */
	fun railBox(label: String): Box {
		val row = row(label, 0)
		val box = boxOf(row)
		return Box(Reflect.call(panel, "railLeft", row) as Int, box.top, Reflect.call(panel, "railRight", row) as Int, box.bottom)
	}

	fun sliderValue(label: String, config: BridgeConfig): String {
		val setting = row(label, 0).setting as SliderSetting
		return setting.format(setting.get(config))
	}

	private fun boxOf(row: SettingsRow): Box {
		val bounds = Reflect.call(panel, "rowBounds", row)!!
		return Box(Reflect.int(bounds, "left"), Reflect.int(bounds, "top"), Reflect.int(bounds, "right"), Reflect.int(bounds, "bottom"))
	}

	/** Scrolls the row labelled [label] fully into view (as keyboard focus does) and returns its box. */
	fun revealRow(label: String, occurrence: Int = 0): Box {
		Reflect.call(panel, "ensureVisible", row(label, occurrence))
		return rowBox(label, occurrence)
	}

	/** The box of the chip [chip] in the chip row labelled [label], scrolled into view; "" finds the first unlabelled row with it. */
	fun chipBox(label: String, chip: String): Box {
		for (row in rows()) {
			val setting = row.setting as? ChipRowSetting ?: continue
			val shown = setting.chips.firstOrNull { setting.label == label && it.label == chip } ?: continue
			Reflect.call(panel, "ensureVisible", row)
			val box = boxOf(row)
			return Box(box.left + shown.left, box.top + shown.top, box.left + shown.left + shown.width, box.top + shown.top + ChipRowSetting.HEIGHT)
		}
		throw AssertionError("No chip \"$chip\" in a row \"$label\"")
	}

	private fun row(label: String, occurrence: Int): SettingsRow {
		return rows()
			.filter { it.setting?.label == label }
			.getOrNull(occurrence)
			?: throw AssertionError("No visible settings row \"$label\" #$occurrence")
	}

	fun focusedRowLabel(): String? = (Reflect.call(panel, "focusedRow") as SettingsRow?)?.setting?.label
}
