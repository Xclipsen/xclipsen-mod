package de.xclipsen.ircbridge.automation.safety

import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.dialog.DialogScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.BookViewScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.gui.screens.multiplayer.ServerReconfigScreen

/**
 * Which open screens a running bot keeps running with, and which [BotStopCause] the others are; also the cause of a
 * disconnect. A screen's [Kind] comes from its type ([kindOf]); the decisions are pure, so they are testable.
 */
internal object BotScreenPolicy {
	enum class Kind {
		/** Opened by the player: the pause menu, chat, the inventory, any mod screen. */
		PLAYER,
		/** A world or server change in progress: the world loading, progress and generic message screens. */
		LOADING,
		/** Shown by the server or the game: a menu, book, sign or dialog, the death or the disconnect screen. */
		SERVER,
	}

	/**
	 * The stop an open screen of [kind] causes, or null while the bot keeps running. [travelling]: a trip to another
	 * island that only waits for warps and steers nothing, so the player may use their own screens meanwhile; [hopping]:
	 * a lobby hop or such a trip, whose world changes show loading screens. A screen the server shows is a failsafe,
	 * except the one menu the bot itself asked for ([expectedMenu]: the bot decides it by its own state, the menu title
	 * and a short time window after its own command; never for any menu).
	 */
	fun stopCause(kind: Kind, travelling: Boolean, hopping: Boolean, expectedMenu: Boolean = false): BotStopCause? = when (kind) {
		Kind.SERVER -> if (expectedMenu) null else BotStopCause.FAILSAFE
		Kind.LOADING -> if (hopping || travelling) null else BotStopCause.FAILSAFE
		Kind.PLAYER -> if (travelling) null else BotStopCause.USER
	}

	/**
	 * A disconnect with the pause menu open (its Disconnect during a trip) is most likely the player's stop; any other
	 * one (a kick, a lost connection) is a failsafe. The bot decides its alert later, by the screen the disconnect ends on
	 * ([BotFailsafeAlert]).
	 */
	fun disconnectCause(pauseMenuOpen: Boolean): BotStopCause =
		if (pauseMenuOpen) BotStopCause.USER else BotStopCause.FAILSAFE

	/** The stop reason for an open [screen] that [stopCause] turned into a stop of [cause]: names a server screen. */
	fun stopReason(screen: Screen, cause: BotStopCause): String =
		if (cause == BotStopCause.FAILSAFE) "${serverScreen(screen) ?: "a screen"} opened" else "a screen opened"

	/** Who opened [screen], told from its type; [stopCause] decides what the bot does about it. */
	fun kindOf(screen: Screen): Kind = when {
		isLoading(screen) -> Kind.LOADING
		serverScreen(screen) != null -> Kind.SERVER
		else -> Kind.PLAYER
	}

	/** A world or server change in progress: the world loading, progress and generic message screens. */
	fun isLoading(screen: Screen): Boolean =
		screen is LevelLoadingScreen || screen is ProgressScreen || screen is GenericMessageScreen

	/** A world change or a connection in progress: [isLoading], connecting, or the server reconfiguring the client. */
	fun isChanging(screen: Screen): Boolean = isLoading(screen) || screen is ConnectScreen || screen is ServerReconfigScreen

	/**
	 * What a screen is when the server (or the game) showed it: a menu, a book, a sign, a dialog, the death, disconnect or
	 * loading screen; a stop for one is a failsafe. Null for a screen the player opened (pause menu, chat, inventory, any
	 * mod screen): a stop by the player.
	 */
	fun serverScreen(screen: Screen): String? = when (screen) {
		is InventoryScreen, is CreativeModeInventoryScreen -> null
		is AbstractContainerScreen<*> -> "a server menu"
		is BookViewScreen -> "a book"
		is AbstractSignEditScreen -> "a sign editor"
		is DialogScreen<*> -> "a server dialog"
		is DeathScreen -> "the death screen"
		is DisconnectedScreen -> "the disconnect screen"
		is LevelLoadingScreen, is ProgressScreen, is GenericMessageScreen -> "a loading screen"
		else -> null
	}
}
