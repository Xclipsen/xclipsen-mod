package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.mobkill.MobKillingRule
import de.xclipsen.ircbridge.mobkill.MobTemplate
import de.xclipsen.ircbridge.settings.SettingsForm
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * Mob Killing. Its module in the Nebula ClickGUI (SkyBlock) with every tab, and Open Mob List with Escape back to it. The mob list with
 * the Rift Vampires template: an entry's form with its filters, an entry that names no mob yet, the Armor dropdown, the add view with
 * mobs around the player (husks and a spider put into the singleplayer world, with a label, with armor and with neither), one of them
 * added, an armed Delete. And the empty list, which opens with the add view.
 *
 * Run them at GUI scales 2 and 3: at 3 (1280x720) the windows are compact and the form opens as a layer. The targets put the config
 * back as they found it.
 */
object MobKillingScreenshots : ScreenshotProvider {
	private const val SECTION = "MOB_KILLING"
	private const val SETTLE_TICKS = 3
	private const val LAYER_TICKS = 8

	/** The live config before a target changed it; client thread. */
	private var configBefore: BridgeConfig? = null

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "config-mobkilling",
			description = "Mob Killing in the Nebula ClickGUI (SkyBlock): every tab, then Open Mob List and Escape back to the module",
			needsWorld = true,
			script = { settingsTour() },
		) { client -> openSettings(client) }
		screens.register(
			name = "mobkilling",
			description = "Mob list with the Rift Vampires template: forms, an entry without a mob, the Armor dropdown, the add view with mobs around, an added one, Delete",
			needsWorld = true,
			script = { listTour() },
		) { client -> openList(client) { MobTemplate.RIFT_VAMPIRES.addTo(it) } }
		screens.register(
			name = "mobkilling-empty",
			description = "Mob list without any mob: it opens with the add view; then the Rift Vampires template added there",
			needsWorld = true,
			script = { emptyTour() },
		) { client -> openList(client) { } }
	}

	// ── Opening ─────────────────────────────────────────────────────────────

	/** Client thread: the ClickGUI with Mob Killing selected, a heal item set. */
	private fun openSettings(client: Minecraft): Screen {
		change {
			it.uiLastCategory = "SKYBLOCK"
			it.uiLastSection = SECTION
			it.mobKillingHealSlot = 6
			it.mobKillingSlayerEnabled = true
		}
		return XclipsenNebulaScreen(client.gui.screen(), mod())
	}

	/** Client thread: the mob list as the command opens it, with the mobs [fill] puts in. */
	private fun openList(client: Minecraft, fill: (MutableList<MobKillingRule>) -> Unit): Screen {
		change { it.mobKillingRules = mutableListOf<MobKillingRule>().also(fill) }
		mod().openMobKillingScreen(null)
		return checkNotNull(client.gui.screen()) { "The mob list did not open" }
	}

	/** Client thread: saves a changed copy of the config; [restoring] puts the old one back. */
	private fun change(edit: (BridgeConfig) -> Unit) {
		val mod = mod()
		if (configBefore == null) configBefore = mod.config().copy()
		mod.saveAndApplyConfig(mod.config().copy().also(edit))
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.settingsTour() = restoring {
		if (nebula { it.field("compact") } == true) {
			// The compact ClickGUI shows the selected module's settings in an overlay once its card is clicked.
			val card = revealCard()
			click(card.left + 12.0, card.centerY + 6.0)
			waitTicks(LAYER_TICKS)
			if (nebula { it.field("overlayOpen") } != true) throw AssertionError("Clicking the Mob Killing card opened no detail overlay")
			parkAndCapture("overlay")
		}
		expectModule()
		for (tab in listOf("Slayer", "Healing", "Safety")) {
			clickModuleTab(tab)
			parkAndCapture("tab-${tab.lowercase()}")
		}
		clickModuleTab("Mobs")
		val button = nebula { it.rowBox("Open Mob List") }
		click(button.centerX, button.centerY)
		waitTicks(LAYER_TICKS)
		sub { it.panel() }
		parkAndCapture("list")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		// The empty list shows its add view: the compact one is a layer of its own.
		if (onClient { it.gui.screen() } !is XclipsenNebulaScreen) {
			pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(LAYER_TICKS)
		}
		expectModule()
	}

	private fun ScreenshotDriver.listTour() = restoring {
		val compact = sub { Reflect.get(it.screen, "compact") } == true
		openRow(2, compact)
		parkAndCapture("splatter")
		val armor = sub { it.panel().revealRow("Armor") }
		click(armor.centerX, armor.centerY)
		waitTicks(SETTLE_TICKS)
		if (sub { Reflect.get(it.panelObject, "dropdownRow") } == null) throw AssertionError("Clicking \"Armor\" opened no dropdown")
		parkAndCapture("armor-dropdown")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(2)
		// An entry that fits no mob says so in its row and in its form.
		onClient { rules().last().let { it.name = ""; it.entityTypeId = "zombi"; it.weaponSlot = 3 } }
		if (compact) closeLayer()
		openRow(0, compact)
		if (compact) closeLayer()
		openRow(2, compact)
		parkAndCapture("problem")
		if (compact) closeLayer()

		mobsAround {
			clickFooter("New")
			if (sub { Reflect.get(it.screen, "adding") } != true) throw AssertionError("New did not open the add view")
			parkAndCapture("new")
			val around = sub { probe -> (Reflect.get(probe.screen, "suggestions") as List<*>).map { Reflect.get(it!!, "label") as String } }
			val wanted = setOf("Crypt Ghoul", "Thrall", "husk in golden armor", "cave spider")
			if (around.toSet() != wanted) throw AssertionError("The add view shows $around around the player, not $wanted")
			sub { it.panel().revealRow(templateLabel()) }
			parkAndCapture("new-end")
			val ghoul = sub { probe -> probe.panel().revealRow(rowLabel(probe, "Crypt Ghoul")) }
			click(ghoul.centerX, ghoul.centerY)
			waitTicks(LAYER_TICKS)
			if (onClient { rules().last().name } != "Crypt Ghoul") throw AssertionError("Clicking Crypt Ghoul did not add it")
			parkAndCapture("added")
		}
		clickFooter("Delete")
		if (sub { Reflect.get(it.screen, "armedAction") } == null) throw AssertionError("Delete did not arm")
		parkAndCapture("delete-armed")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
	}

	private fun ScreenshotDriver.emptyTour() = restoring {
		if (sub { Reflect.get(it.screen, "adding") } != true) throw AssertionError("The empty list does not start with the add view")
		if (sub { Reflect.get(it.screen, "compact") == true && Reflect.get(it.screen, "detailOpen") != true }) {
			clickFooter("New")
			parkAndCapture("new")
		}
		val template = sub { it.panel().revealRow(templateLabel()) }
		click(template.centerX, template.centerY)
		waitTicks(LAYER_TICKS)
		val names = onClient { rules().map { it.name } }
		if (names != listOf("Thrall", "Fledgling", "Splatter")) throw AssertionError("The template gave $names")
		parkAndCapture("template")
	}

	// ── The world ───────────────────────────────────────────────────────────

	/** Runs [block] with a few mobs around the player: with a label of their own, with one above them, with armor and with neither. */
	private fun ScreenshotDriver.mobsAround(block: () -> Unit) {
		val still = "NoAI:1b,Silent:1b,Invulnerable:1b,PersistenceRequired:1b"
		// The default test world is peaceful, which takes monsters away at once.
		serverCommands(
			"difficulty easy",
			"summon husk ~3 ~ ~4 {$still,CustomName:\"[Lv30] Crypt Ghoul 2,000/2,000❤\"}",
			"summon husk ~-3 ~ ~4 {$still,CustomName:\"[Lv30] Crypt Ghoul 1,200/2,000❤\"}",
			"summon husk ~ ~ ~6 {$still,equipment:{head:{id:\"golden_helmet\"},chest:{id:\"golden_chestplate\"}}}",
			"summon cave_spider ~5 ~ ~-3 {$still}",
			"summon husk ~-5 ~ ~-4 {$still}",
			"summon armor_stand ~-5 ~2.2 ~-4 {Marker:1b,Invisible:1b,NoGravity:1b,CustomNameVisible:1b,CustomName:\"[Lv12] Thrall 5/5❤\"}",
		)
		waitTicks(10)
		try {
			block()
		} finally {
			serverCommands("kill @e[type=!player]", "difficulty peaceful")
		}
	}

	/** Runs commands on the integrated server where the player stands. */
	private fun ScreenshotDriver.serverCommands(vararg commands: String) {
		onClient { client ->
			val server = checkNotNull(client.singleplayerServer) { "No singleplayer server" }
			val uuid = checkNotNull(client.player).uuid
			server.execute {
				// The server's own source: the player may use no commands.
				val player = checkNotNull(server.playerList.getPlayer(uuid))
				val source = server.createCommandSourceStack().withLevel(player.level()).withPosition(player.position())
				for (command in commands) server.commands.performPrefixedCommand(source, command)
			}
		}
		waitTicks(2)
	}

	// ── Helpers ─────────────────────────────────────────────────────────────

	/** Runs [block]; then closes the screen, which may save, and puts the config back. */
	private fun ScreenshotDriver.restoring(block: ScreenshotDriver.() -> Unit) {
		try {
			block()
		} finally {
			context.setScreen { null }
			onClient {
				configBefore?.let { mod().saveAndApplyConfig(it) }
				configBefore = null
			}
		}
	}

	/** Client thread: the list the screen edits. */
	@Suppress("UNCHECKED_CAST")
	private fun rules(): MutableList<MobKillingRule> = Reflect.call(checkNotNull(Minecraft.getInstance().gui.screen()), "getRules") as MutableList<MobKillingRule>

	private fun templateLabel(): String = MobTemplate.RIFT_VAMPIRES.label

	/** The label of the add view's button for the mob [name]: it goes on with how many there are and how far the nearest is. */
	private fun rowLabel(probe: SubScreenProbe, name: String): String {
		val form = Reflect.get(probe.panelObject, "form") as? SettingsForm ?: throw AssertionError("The add view has no form")
		return form.settings.first { it.label.startsWith("$name ") }.label
	}

	/** Turns the wheel over the ClickGUI's cards until the module's is there in full. */
	private fun ScreenshotDriver.revealCard(): Box {
		repeat(40) {
			val card = nebula { it.cardBox(SECTION) }
			val bottom = nebula { it.field("winBottom") as Int } - XclipsenNebulaChrome.PAD
			if (card.bottom <= bottom) return card
			hover(card.centerX, bottom - XclipsenNebulaChrome.PAD.toDouble())
			context.input.scroll(-1.0)
			waitTicks(1)
		}
		throw AssertionError("The Mob Killing card does not scroll into view")
	}

	private fun ScreenshotDriver.expectModule() {
		val selected = nebula { (it.field("selected") as Enum<*>?)?.name }
		if (selected != SECTION) throw AssertionError("The ClickGUI shows $selected, not Mob Killing")
	}

	private fun ScreenshotDriver.clickModuleTab(label: String) {
		val box = nebula { it.tabBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(2)
		val active = nebula { it.activeTabLabel() }
		if (active != label) throw AssertionError("Expected the \"$label\" tab, found \"$active\"")
	}

	/** Clicks the [index]-th row of the list; the compact layout then shows its form as a layer. */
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

	private fun ScreenshotDriver.clickFooter(label: String) {
		val box = sub { it.footerBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(LAYER_TICKS)
	}

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}

	private fun <T> ScreenshotDriver.sub(block: (SubScreenProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaSubScreen
			?: throw AssertionError("Expected the mob list, found ${client.gui.screen()?.javaClass?.simpleName ?: "no screen"}")
		block(SubScreenProbe(screen))
	}

	private fun <T> ScreenshotDriver.nebula(read: (NebulaProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaScreen
			?: throw AssertionError("Expected the ClickGUI, found ${client.gui.screen()?.javaClass?.simpleName ?: "no screen"}")
		read(NebulaProbe(screen))
	}

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
}
