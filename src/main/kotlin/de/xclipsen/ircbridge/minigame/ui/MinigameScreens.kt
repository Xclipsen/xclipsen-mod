package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MinigameController
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/** Entry points of the minigame UI; the controller and commands open screens only through these. */
object MinigameScreens {
	fun hub(parent: Screen?, controller: MinigameController, selectedGameId: String? = null): Screen {
		val target = returnTarget(parent)
		if (target is MinigameHubScreen) return target.also { hub -> selectedGameId?.let(hub::select) }
		return MinigameHubScreen(target, controller, selectedGameId)
	}

	fun match(parent: Screen?, controller: MinigameController, handle: MatchHandle): Screen {
		val target = returnTarget(parent)
		val definition = MinigameCatalog.versus(handle.snapshot.gameId)
			?: return MinigameHubScreen(target, controller, null, "This client does not know the game of that match. Update the mod to play it.")
		return MatchScreen(target, controller, handle, definition)
	}

	/**
	 * Returns from [from] to the hub: the existing hub when [parent] is one (so its selection and typed text
	 * survive), else a new hub that returns to [parent].
	 */
	internal fun openHub(from: Screen, parent: Screen?, controller: MinigameController, gameId: String?, notice: String? = null) {
		val hub = parent as? MinigameHubScreen
		val target = hub?.also { existing ->
			gameId?.let(existing::select)
			notice?.let(existing::showNotice)
		} ?: MinigameHubScreen(returnTarget(parent), controller, gameId, notice)
		if (Minecraft.getInstance().gui.screen() === from) Minecraft.getInstance().gui.setScreen(target)
	}

	/** Match and invite screens never become the parent of another minigame screen; Escape skips past them. */
	private fun returnTarget(parent: Screen?): Screen? = when (parent) {
		is MatchScreen -> parent.returnScreen
		is MinigameInvitesScreen -> parent.returnScreen
		else -> parent
	}
}
