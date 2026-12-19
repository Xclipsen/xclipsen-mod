package de.xclipsen.ircbridge

import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.item.ItemStack

/**
 * The Macro Launcher on the Nebula sub-screen base, as a list-only screen: one row per [MacroLauncher.macros] entry
 * with its state. A click or Enter starts a ready macro (it starts once the launcher has closed, after its profile and
 * loadout), stops the running one or cancels a start that waits for its loadout, and closes the launcher; a macro that
 * cannot start is dimmed, names the reason and takes no input. Right-click
 * opens the macro's module in the ClickGUI. Like any open screen, the launcher stops the Hideonleaf Macro except on its
 * trip to Galatea (`HideonleafScreenPolicy`), so the bot shows as running here only during that trip. The launcher is opened by a key in game, so Back, Close and
 * Escape return to the game ([parent], usually null) instead of the ClickGUI. The screen itself sends nothing; only the
 * started macro acts, after the screen has closed.
 */
class MacroLauncherScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.MACRO_LAUNCHER, "Macros", hasDetail = false) {
	private class Row(val macro: LauncherMacro, val item: XclipsenNebulaList.Item) {
		/** The state the row's texts were built for; null until the first refresh. */
		var shown: MacroRowState? = null
	}

	private val rows = MacroLauncher.macros.map { macro ->
		Row(macro, XclipsenNebulaList.Item(macro).apply {
			title = macro.label
			itemIcon = ItemStack(macro.icon)
		})
	}

	init {
		list.setItems(rows.map(Row::item))
		setSubtitle("Key: ${MacroLauncher.keyName()}")
		refreshRows()
	}

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction("Close", style = XclipsenNebulaChrome.ButtonStyle.PRIMARY, tooltip = "Back to the game.") { onClose() },
	)

	override fun listCaption(): String = "Click to start or stop"

	override fun emptyListText(): String = "No macros yet"

	override fun save(closing: Boolean): Boolean = true

	/** Opened in game by a key, so it leads back to the game (or the screen it was opened over), not to the ClickGUI. */
	override fun backScreen(): Screen? = parent

	override fun tick() {
		super.tick()
		refreshRows()
	}

	override fun onListActivate(item: XclipsenNebulaList.Item) {
		val macro = item.key as? LauncherMacro ?: return
		when (val state = MacroLauncher.state(macro)) {
			MacroRowState.Running -> {
				macro.stop()
				onClose()
			}
			MacroRowState.Ready -> {
				MacroLauncher.requestStart(macro)
				onClose()
			}
			MacroRowState.Starting -> {
				MacroLauncher.cancel(macro)
				onClose()
			}
			// A dimmed row is disabled: its subtitle already names the reason.
			is MacroRowState.Blocked -> Unit
		}
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		val macro = item.key as? LauncherMacro ?: return
		val state = MacroLauncher.state(macro)
		openContextMenu(
			mouseX, mouseY,
			listOf(
				XclipsenContextMenu.Action(
					when (state) {
						MacroRowState.Running -> "Stop"
						MacroRowState.Starting -> "Cancel start"
						else -> "Start"
					},
					enabled = state !is MacroRowState.Blocked,
				) {
					onListActivate(item)
				},
				XclipsenContextMenu.Action("Open ${macro.section.label} settings") {
					minecraft.gui.setScreen(XclipsenNebulaScreen(parent, mod, macro.section))
				},
			),
		)
	}

	/** Rebuilds a row's texts only when its state changed; runs every tick, never per frame. */
	private fun refreshRows() {
		var changed = false
		var running: LauncherMacro? = null
		var starting: LauncherMacro? = null
		for (row in rows) {
			val state = MacroLauncher.state(row.macro)
			if (state == MacroRowState.Running) running = row.macro
			if (state == MacroRowState.Starting) starting = row.macro
			if (state == row.shown) continue
			row.shown = state
			changed = true
			val item = row.item
			item.subtitle = when (state) {
				MacroRowState.Running -> "Running, click to stop"
				MacroRowState.Ready -> "Ready, click to start"
				MacroRowState.Starting -> "Equipping loadout, click to cancel"
				is MacroRowState.Blocked -> state.reason
			}
			item.marker = when (state) {
				MacroRowState.Running -> "Running"
				MacroRowState.Starting -> "Starting"
				else -> ""
			}
			item.dimmed = state is MacroRowState.Blocked
		}
		if (changed) {
			list.invalidateText()
			val status = running?.let { "${it.label} is running." } ?: starting?.let { "${it.label} is starting." } ?: "Nothing is running."
			setIdleStatus(status, error = false)
		}
	}
}
