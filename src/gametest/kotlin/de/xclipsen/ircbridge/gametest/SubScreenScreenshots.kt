package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ActivityProfile
import de.xclipsen.ircbridge.ProfileCommandBinding
import de.xclipsen.ircbridge.ProfileLoadoutBinding
import de.xclipsen.ircbridge.ProfilesScreen
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * The Nebula sub-screens (`XclipsenNebulaSubScreen`). Profiles: the list with a selected profile and its form, a loadout
 * key being captured, a new command, the list of islands, chips dragged onto another profile, Undo, keyboard focus on the
 * list, Escape back to the ClickGUI on the Profiles module, the compact layout (GUI scale 3 at 1280x720) with the detail layer, and the
 * empty state. Profiles are seeded into the local config only; nothing is sent.
 */
object SubScreenScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 3
	private const val LAYER_TICKS = 8
	private const val SAVE_TICKS = 15
	private const val MINING_ID = "00000000-0000-4000-8000-000000000001"

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "profiles",
			description = "Profiles: list and form; then a loadout key, a new command, the list of islands, chips dragged onto another profile, Undo, list focus and Escape back to the ClickGUI",
			script = { profilesTour() },
		) { client -> openProfiles(client, seeded = true) }

		screens.register(
			name = "profiles-compact",
			description = "Profiles in the compact layout (run at GUI scale 3 at 1280x720): the list, then the detail layer of a profile",
			script = { compactDetail() },
		) { client -> openProfiles(client, seeded = true) }

		screens.register(
			name = "profiles-empty",
			description = "Profiles without any profile (empty list and detail)",
		) { client -> openProfiles(client, seeded = false) }
	}

	/** Replaces the local profiles with three showcase profiles (or none) and opens the screen without a parent, as the command does. */
	private fun openProfiles(client: Minecraft, seeded: Boolean): Screen {
		val mod = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }
		val config = mod.config().copy()
		config.profilesModuleEnabled = true
		config.activityProfiles = if (seeded) showcaseProfiles() else mutableListOf()
		config.activeActivityProfileId = if (seeded) MINING_ID else ""
		mod.saveAndApplyConfig(config)
		return ProfilesScreen(null, mod)
	}

	private fun showcaseProfiles(): MutableList<ActivityProfile> = mutableListOf(
		profile(MINING_ID, "Mining", listOf("key.keyboard.g" to "warp forge", "key.keyboard.h" to "")).also {
			it.loadoutBindings = mutableListOf(ProfileLoadoutBinding().apply { loadoutSlot = 1; key = "key.keyboard.r" })
			it.autoIslands = mutableListOf("DWARVEN_MINES", "CRYSTAL_HOLLOWS")
		},
		profile("00000000-0000-4000-8000-000000000002", "Garden", listOf("key.keyboard.j" to "warp garden")).also { it.autoIslands = mutableListOf("GARDEN") },
		profile("00000000-0000-4000-8000-000000000003", "Dungeons", emptyList()),
	)

	private fun profile(id: String, name: String, commands: List<Pair<String, String>>): ActivityProfile = ActivityProfile().also { profile ->
		profile.id = id
		profile.name = name
		profile.commandBindings = commands.map { (key, command) ->
			ProfileCommandBinding().apply {
				this.key = key
				this.command = command
			}
		}.toMutableList()
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.profilesTour() {
		clickChip("", "2")
		if (sub { Reflect.call(it.panelObject, "isCapturing") } != true) throw AssertionError("Clicking a loadout started no capture")
		parkAndCapture("capture")
		pressKey(InputConstants.KEY_T)
		waitTicks(SETTLE_TICKS)
		if (profile("Mining").loadoutBindings.map { it.loadoutSlot } != listOf(1, 2)) throw AssertionError("The key did not go to loadout 2")

		clickChip("", "Command")
		pressKey(InputConstants.KEY_K)
		waitTicks(SETTLE_TICKS)
		type("warp hub")
		waitTicks(SAVE_TICKS)
		parkAndCapture("command")
		if (saved("Mining").commandBindings.none { it.command == "warp hub" && it.key == "key.keyboard.k" }) throw AssertionError("The command was not saved on its own")

		clickChip("Islands", "Add")
		type("gar")
		waitTicks(1)
		parkAndCapture("islands")
		pressKey(InputConstants.KEY_RETURN)
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(SETTLE_TICKS)
		if ("GARDEN" !in profile("Mining").autoIslands || "GARDEN" in profile("Garden").autoIslands) throw AssertionError("The island did not move to the profile")
		undo()
		if ("GARDEN" !in profile("Garden").autoIslands) throw AssertionError("Undo did not give the island back")

		val dungeons = sub { it.listItemBox(2) }
		dragChip("Islands", "Crystal Hollows", dungeons) { capture("chip-drag") }
		if (profile("Dungeons").autoIslands != listOf("CRYSTAL_HOLLOWS") || "CRYSTAL_HOLLOWS" in profile("Mining").autoIslands) {
			throw AssertionError("The dragged island did not move")
		}
		dragChip("", "1", dungeons, InputConstants.MOD_ALT)
		if (listOf("Mining", "Dungeons").any { name -> profile(name).loadoutBindings.none { it.loadoutSlot == 1 } }) throw AssertionError("Alt did not copy the loadout key")
		parkAndCapture("dropped")

		val mining = sub { it.listItemBox(0) }
		drag(mining.centerX to mining.centerY, mining.centerX to dungeons.bottom - 1.0)
		waitTicks(SETTLE_TICKS)
		if (names() != listOf("Garden", "Dungeons", "Mining")) throw AssertionError("The row was not moved: ${names()}")
		undo()

		val delete = sub { it.footerBox("Delete") }
		click(delete.centerX, delete.centerY)
		waitTicks(SETTLE_TICKS)
		if ("Mining" in names()) throw AssertionError("Delete did not delete the profile")
		undo()
		if (names() != listOf("Mining", "Garden", "Dungeons")) throw AssertionError("Undo did not bring the profile back: ${names()}")

		repeat(4) { pressKey(InputConstants.KEY_TAB) }
		waitTicks(SETTLE_TICKS)
		capture("focus")

		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		val back = onClient { client -> client.gui.screen() }
		if (back !is XclipsenNebulaScreen) throw AssertionError("Escape went to ${back?.javaClass?.name}, not the ClickGUI")
		val selected = onClient { (Reflect.get(back, "openSection") as Enum<*>?)?.name }
		if (selected != "PROFILES") throw AssertionError("The ClickGUI opened on $selected, not on Profiles")
		parkAndCapture("back")
	}

	private fun ScreenshotDriver.clickChip(label: String, chip: String) {
		val box = sub { it.panel().chipBox(label, chip) }
		click(box.centerX, box.centerY)
		waitTicks(1)
	}

	private fun ScreenshotDriver.dragChip(label: String, chip: String, to: Box, modifiers: Int = 0, midway: () -> Unit = {}) {
		val from = sub { it.panel().chipBox(label, chip) }
		drag(from.left + 8.0 to from.centerY, to.centerX to to.centerY, modifiers, midway)
		waitTicks(SETTLE_TICKS)
	}

	private fun ScreenshotDriver.undo() {
		pressKeyWith(InputConstants.MOD_CONTROL, InputConstants.KEY_Z, 'z')
		waitTicks(SETTLE_TICKS)
	}

	/** The profiles as the open screen has them. */
	@Suppress("UNCHECKED_CAST")
	private fun ScreenshotDriver.shown(): List<ActivityProfile> = sub { (Reflect.call(it.screen, "getProfiles") as List<ActivityProfile>).toList() }

	private fun ScreenshotDriver.names(): List<String> = shown().map { it.name }

	private fun ScreenshotDriver.profile(name: String): ActivityProfile = shown().firstOrNull { it.name == name } ?: throw AssertionError("No profile $name")

	private fun ScreenshotDriver.saved(name: String): ActivityProfile =
		onClient { XclipsenIrcBridgeClient.instance!!.config().activityProfiles.single { it.name == name } }

	private fun ScreenshotDriver.compactDetail() {
		if (sub { Reflect.get(it.screen, "compact") } != true) throw AssertionError("The window is not compact; run this target at a larger GUI scale")
		val item = sub { it.listItemBox(1) }
		click(item.centerX, item.centerY)
		waitTicks(LAYER_TICKS)
		if (sub { Reflect.get(it.screen, "detailOpen") } != true) throw AssertionError("Clicking a profile opened no detail layer")
		parkAndCapture("detail")
	}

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

/** Reads the cached layout of an `XclipsenNebulaSubScreen` through [Reflect]. Client thread only. */
internal class SubScreenProbe(val screen: XclipsenNebulaSubScreen) {
	val panelObject: Any = Reflect.get(screen, "panel")!!

	fun panel(): PanelProbe = PanelProbe(panelObject)

	/** The on-screen box of the shown footer button labelled [label] (or whose label [matches]). */
	fun footerBox(label: String, matches: (String) -> Boolean = { it == label }): Box {
		val action = footerAction(label, matches)
		val top = Reflect.int(screen, "footerTop") + (Reflect.constant(XclipsenNebulaSubScreen::class.java, "FOOTER_HEIGHT") as Int - 18) / 2
		return Box(Reflect.int(action, "left"), top, Reflect.int(action, "right"), top + 18)
	}

	/** Whether the shown footer button labelled [label] accepts input. */
	fun footerEnabled(label: String, matches: (String) -> Boolean = { it == label }): Boolean =
		(Reflect.get(footerAction(label, matches), "enabled") as Function0<*>).invoke() == true

	private fun footerAction(label: String, matches: (String) -> Boolean): Any =
		(Reflect.get(screen, "footer") as List<*>).filterNotNull()
			.firstOrNull { Reflect.get(it, "shown") == true && matches(Reflect.get(it, "label") as String) }
			?: throw AssertionError("No shown footer button \"$label\" on ${screen.javaClass.simpleName}")

	/** The on-screen box of the list tool labelled [label], or of the icon whose tooltip begins with it. */
	fun toolBox(label: String): Box {
		val tools = (Reflect.get(screen, "tools") as List<*>).filterNotNull()
		val tool = tools.firstOrNull { Reflect.get(it, "label") == label } ?: tools.firstOrNull { (Reflect.get(it, "tooltip") as String).startsWith(label) }
			?: throw AssertionError("No list tool \"$label\" on ${screen.javaClass.simpleName}")
		val top = Reflect.int(tool, "top")
		if (Reflect.get(tool, "label") == null) return Box(Reflect.int(tool, "left"), top, Reflect.int(tool, "left") + XclipsenNebulaSubScreen.TOOL_SIZE, top + XclipsenNebulaSubScreen.TOOL_SIZE)
		return Box(Reflect.int(tool, "left"), top, Reflect.int(tool, "right"), top + XclipsenNebulaSubScreen.LABEL_TOOL_HEIGHT)
	}

	/** The on-screen box of the [index]-th visible list row. */
	fun listItemBox(index: Int): Box {
		val list = Reflect.get(screen, "list") as XclipsenNebulaList
		val top = Reflect.call(screen, "listRowsTop") as Int + index * (list.rowHeight + XclipsenNebulaList.ROW_GAP) - Reflect.int(list, "scroll")
		val left = Reflect.int(screen, "listLeft")
		val right = Reflect.int(screen, "listRight")
		return Box(left + 4, top, right - 10, top + list.rowHeight)
	}
}
