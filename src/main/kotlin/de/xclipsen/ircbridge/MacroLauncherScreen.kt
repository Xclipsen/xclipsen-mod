package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException

/**
 * The Macros tab, also opened by the launcher's key: a card per entry of [MacroLauncher.macros] with its last run, its
 * profile and loadout and one button ([MacroCanvas], [MacroCard]). Like any open screen it stops a running macro
 * (`BotScreenPolicy`, except the Hideonleaf Macro's trip to Galatea), so the macro it stopped stands on top with its
 * numbers and "Continue". A start, like "Warp there", closes every screen first: the macro starts on the next tick
 * through [MacroLauncher.start]. The screen itself sends nothing but the one `/warp` of a click on "Warp there".
 */
class MacroLauncherScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.MACRO_LAUNCHER, "Macros", hasList = false, menuTab = XclipsenMenuTab.MACROS) {
	private val canvas = MacroCanvas(font, ::onPress)
	private var shown: List<MacroEntry> = emptyList()
	private var ticks = 0

	init {
		setSubtitle("Key: ${MacroLauncher.keyName()}")
		refresh()
	}

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction("Close", style = XclipsenNebulaChrome.ButtonStyle.PRIMARY, tooltip = "Back to the game.") { onClose() },
	)

	override fun detailCanvas(): DetailCanvas = canvas

	override fun save(closing: Boolean): Boolean = true

	/** Opened in game by a key, so it leads back to the game (or the screen it was opened over), not to the ClickGUI. */
	override fun backScreen(): Screen? = parent

	override fun tick() {
		super.tick()
		if (++ticks % REFRESH_TICKS == 0) refresh()
	}

	override fun handleKey(input: KeyEvent): Boolean {
		if (hasKeyboardFocus() || contextMenuOpen()) return false
		when (input.key()) {
			InputConstants.KEY_UP -> canvas.move(0, -1)
			InputConstants.KEY_DOWN -> canvas.move(0, 1)
			InputConstants.KEY_LEFT -> canvas.move(-1, 0)
			InputConstants.KEY_RIGHT -> canvas.move(1, 0)
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> return canvas.pressSelected()
			else -> return false
		}
		return true
	}

	/** What every card shows now; the canvas lays out again only when something differs. */
	private fun refresh() {
		val config = mod.config()
		val onSkyBlock = LocationTracker.isOnHypixelSkyBlock
		val island = LocationTracker.currentIsland
		val interrupted = MacroRuns.interrupted()
		val open = MacroRuns.open
		val next = MacroLauncher.macros.map { macro ->
			val setup = macro.setup.of(config)
			val card = MacroCard.of(
				MacroLauncher.state(macro), on = macro.section.isEnabled(config), paused = macro === interrupted, fits = macro.place.fits(island),
				place = macro.place.name, warp = macro.place.warp != null && onSkyBlock, run = open?.takeIf { it.macro == macro.id }, last = MacroRuns.last(macro),
			)
			MacroEntry(
				macro, card,
				profile = config.activityProfiles.firstOrNull { it.id == setup.profileId }?.let { it.name.ifBlank { "Unnamed profile" } } ?: KEEP,
				loadout = if (setup.loadoutSlot == 0) KEEP else setup.loadoutSlot.toString(),
			)
		}.sortedBy { rank(it.card) }
		if (next == shown) return
		shown = next
		canvas.show(next)
		setIdleStatus(
			when {
				!onSkyBlock -> "Join SkyBlock to start a macro."
				next.first().card.group == MacroGroup.ACTIVE -> ""
				else -> "Click a card to start its macro."
			},
			error = false,
		)
	}

	/** What can start comes first, switched-off modules last; otherwise the order of [MacroLauncher.macros]. */
	private fun rank(card: MacroCard): Int = when (card.action) {
		MacroAction.TURN_ON -> 2
		null -> 1
		else -> 0
	}

	private fun onPress(entry: MacroEntry, part: MacroPart, x: Int, y: Int) {
		clearStatus()
		clearKeyboardFocus()
		when (part) {
			MacroPart.MAIN -> entry.card.action?.let { run(entry.macro, it) }
			MacroPart.FINISH -> MacroRuns.finish()
			MacroPart.PROFILE -> openContextMenu(x, y, profileMenu(entry.macro))
			MacroPart.LOADOUT -> openContextMenu(x, y, loadoutMenu(entry.macro))
			MacroPart.SETTINGS -> openSettings(entry.macro)
			MacroPart.MENU -> openContextMenu(x, y, macroMenu(entry))
		}
		refresh()
	}

	private fun run(macro: LauncherMacro, action: MacroAction) {
		// The card may be a moment old: a start that no longer fits is refused by the launcher, in chat.
		when (action) {
			MacroAction.START, MacroAction.CONTINUE -> {
				MacroLauncher.requestStart(macro)
				minecraft.gui.setScreen(null)
			}
			MacroAction.STOP -> macro.stop()
			MacroAction.CANCEL -> MacroLauncher.cancel(macro)
			MacroAction.TURN_ON -> toggleModule(macro)
			MacroAction.WARP -> warp(macro)
		}
	}

	private fun warp(macro: LauncherMacro) {
		val command = macro.place.warp ?: return
		minecraft.gui.setScreen(null)
		minecraft.player?.connection?.sendCommand(command)
	}

	private fun toggleModule(macro: LauncherMacro) = edit { macro.section.toggle(it) }

	private fun openSettings(macro: LauncherMacro) {
		minecraft.gui.setScreen(XclipsenNebulaScreen(parent, mod, macro.section))
	}

	private fun macroMenu(entry: MacroEntry): List<XclipsenContextMenu.Entry> {
		val macro = entry.macro
		val on = macro.section.isEnabled(mod.config())
		val action = entry.card.action
		return buildList {
			if (action != null && action != MacroAction.TURN_ON) add(XclipsenContextMenu.Action(action.label) { run(macro, action) })
			add(XclipsenContextMenu.Action("Open settings") { openSettings(macro) })
			add(XclipsenContextMenu.Separator)
			add(XclipsenContextMenu.Action(if (on) "Turn off" else "Turn on", enabled = action != MacroAction.STOP && action != MacroAction.CANCEL) { toggleModule(macro) })
		}
	}

	private fun profileMenu(macro: LauncherMacro): List<XclipsenContextMenu.Entry> {
		val config = mod.config()
		val current = macro.setup.profileId(config)
		return buildList {
			add(XclipsenContextMenu.Action("Keep the active one", checked = config.activityProfiles.none { it.id == current }) { edit { macro.setup.setProfileId(it, "") } })
			for (profile in config.activityProfiles) {
				add(XclipsenContextMenu.Action(profile.name.ifBlank { "Unnamed profile" }, checked = profile.id == current) { edit { macro.setup.setProfileId(it, profile.id) } })
			}
		}
	}

	private fun loadoutMenu(macro: LauncherMacro): List<XclipsenContextMenu.Entry> {
		val current = macro.setup.loadoutSlot(mod.config())
		return (0..ProfilesFeature.LOADOUT_SLOT_COUNT).map { slot ->
			XclipsenContextMenu.Action(if (slot == 0) "Keep the worn one" else "Loadout $slot", checked = slot == current) { edit { macro.setup.setLoadoutSlot(it, slot) } }
		}
	}

	/** Every choice here is saved at once. */
	private fun edit(change: (BridgeConfig) -> Unit) {
		val config = mod.config().copy()
		change(config)
		try {
			mod.saveAndApplyConfig(config)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save a macro's start settings", exception)
			setStatus("Failed to save the change.", error = true)
			return
		}
		notifyParentConfigChanged()
		refresh()
	}

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_mod/macros")
		const val KEEP = "Keep"
		const val REFRESH_TICKS = 5
	}
}
