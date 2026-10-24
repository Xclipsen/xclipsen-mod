package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.world.scores.DisplaySlot
import java.util.Locale

/**
 * Runs /setspawn in the own Garden before a command takes the player off the island and before a server
 * restart evacuates it, so /warp garden returns to the last position.
 */
object AutoSetSpawnFeature {
	private const val SET_SPAWN_COMMAND = "setspawn"
	private const val SPAWN_SET_MESSAGE = "Your spawn location has been set!"
	private const val SPAWN_REFUSED_MESSAGE = "You cannot set your spawn here!"
	private const val RESTART_MESSAGE_PREFIX = "[Important] This server will restart soon:"
	private const val MAX_SERVER_MESSAGE_LENGTH = 128
	private const val MAX_HELD_COMMAND_LENGTH = 256
	/** Hypixel answers /setspawn within a few ticks; the held command is sent anyway after two seconds. */
	private const val REPLY_TIMEOUT_TICKS = 40
	/** Keeps the held command at least 200 ms behind /setspawn. */
	private const val MIN_COMMAND_GAP_TICKS = 4
	private const val SIDEBAR_CHECK_INTERVAL_TICKS = 20
	/** The restart spawn is refreshed once more when the sidebar countdown reaches this many seconds. */
	private const val FINAL_REFRESH_SECONDS = 10
	private const val GARDEN_WARP_TARGET = "garden"
	private val restartCountdownPattern = Regex("Server closing: (\\d{1,2}):(\\d{2})")
	private val leavingCommands = setOf("hub", "is", "lobby", "l")
	private val leavingTargetCommands = setOf("warp", "visit", "play")

	private var heldCommand: String? = null
	private var releasingHeldCommand = false
	private var awaitingReply = false
	private var ticksSinceSetSpawn = 0
	private var sidebarTicks = 0
	private var restartSecondsLeft = -1
	private var restartSpawnSet = false
	private var finalRefreshSent = false

	@Volatile
	private var lastEvent = "none"

	/** Returns false while a Garden-leaving command is held back until /setspawn has been answered. */
	fun allowOutgoingCommand(command: String): Boolean {
		if (releasingHeldCommand) return true
		val trimmed = command.trim()
		if (trimmed.length > MAX_HELD_COMMAND_LENGTH || !isLeavingCommand(trimmed) || !isActive()) return true
		if (heldCommand != null) {
			// /setspawn is already on its way, so only the latest leaving command is sent afterwards.
			heldCommand = trimmed
			lastEvent = "held-replaced:${commandName(trimmed)}"
			return false
		}
		if (!sendSetSpawn()) return true
		heldCommand = trimmed
		lastEvent = "held:${commandName(trimmed)}"
		return false
	}

	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val normalized = ChatFormatting.stripFormatting(message.string).orEmpty()
			.filterNot(Char::isISOControl)
			.trim()
			.take(MAX_SERVER_MESSAGE_LENGTH)
		when {
			normalized == SPAWN_SET_MESSAGE || normalized == SPAWN_REFUSED_MESSAGE -> {
				if (!awaitingReply) return
				awaitingReply = false
				lastEvent = if (normalized == SPAWN_SET_MESSAGE) "spawn-set" else "spawn-refused"
			}
			normalized.startsWith(RESTART_MESSAGE_PREFIX) -> setRestartSpawn("chat")
		}
	}

	fun onTick(client: Minecraft) {
		if (heldCommand != null || awaitingReply) {
			ticksSinceSetSpawn++
			if (awaitingReply && ticksSinceSetSpawn >= REPLY_TIMEOUT_TICKS) {
				awaitingReply = false
				lastEvent = "reply-timeout"
			}
			if (!awaitingReply && ticksSinceSetSpawn >= MIN_COMMAND_GAP_TICKS) releaseHeldCommand(client)
		}

		if (++sidebarTicks < SIDEBAR_CHECK_INTERVAL_TICKS) return
		sidebarTicks = 0
		if (!isActive()) {
			restartSecondsLeft = -1
			return
		}
		restartSecondsLeft = readRestartSecondsLeft(client)
		if (restartSecondsLeft < 0) return
		if (!restartSpawnSet) {
			setRestartSpawn("sidebar")
		} else if (!finalRefreshSent && restartSecondsLeft <= FINAL_REFRESH_SECONDS && !awaitingReply && heldCommand == null) {
			finalRefreshSent = true
			if (sendSetSpawn()) lastEvent = "restart-final-refresh"
		}
	}

	fun onWorldChange() {
		reset("world-change")
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		return "module=${config?.autoSetSpawnModuleEnabled == true}, ownGarden=${LocationTracker.isOnOwnGarden}, " +
			"held=${heldCommand?.let(::commandName) ?: "none"}, awaitingReply=$awaitingReply, " +
			"restartSecondsLeft=$restartSecondsLeft, restartSpawnSet=$restartSpawnSet, finalRefreshSent=$finalRefreshSent, " +
			"lastEvent=$lastEvent"
	}

	private fun setRestartSpawn(source: String) {
		if (restartSpawnSet || !isActive()) return
		restartSpawnSet = true
		// A countdown that is already in its last seconds gets no second refresh.
		if (restartSecondsLeft in 0..FINAL_REFRESH_SECONDS) finalRefreshSent = true
		if (awaitingReply || heldCommand != null) {
			lastEvent = "restart-spawn-already-pending:$source"
			return
		}
		if (sendSetSpawn()) lastEvent = "restart-spawn:$source"
	}

	private fun sendSetSpawn(): Boolean {
		val connection = Minecraft.getInstance().player?.connection ?: return false
		connection.sendCommand(SET_SPAWN_COMMAND)
		awaitingReply = true
		ticksSinceSetSpawn = 0
		return true
	}

	private fun releaseHeldCommand(client: Minecraft) {
		val command = heldCommand ?: return
		heldCommand = null
		val connection = client.player?.connection
		if (connection == null) {
			lastEvent = "held-dropped-no-connection"
			return
		}
		releasingHeldCommand = true
		try {
			connection.sendCommand(command)
		} finally {
			releasingHeldCommand = false
		}
		lastEvent = "released:${commandName(command)}"
	}

	private fun isActive(): Boolean =
		XclipsenIrcBridgeClient.instance?.config()?.autoSetSpawnModuleEnabled == true &&
			LocationTracker.isOnOwnGarden &&
			// Guest Gardens are only recognizable once the scoreboard title has been read.
			LocationTracker.scoreboardTitle.isNotBlank()

	private fun isLeavingCommand(command: String): Boolean {
		val parts = command.lowercase(Locale.ROOT).split(' ').filter(String::isNotEmpty)
		val name = parts.firstOrNull() ?: return false
		return when (name) {
			in leavingCommands -> true
			in leavingTargetCommands -> parts.size > 1 && !(name == "warp" && parts[1] == GARDEN_WARP_TARGET)
			else -> false
		}
	}

	private fun readRestartSecondsLeft(client: Minecraft): Int {
		val scoreboard = client.level?.scoreboard ?: return -1
		val objective = scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR) ?: return -1
		for (entry in scoreboard.listPlayerScores(objective)) {
			val team = scoreboard.getPlayersTeam(entry.owner) ?: continue
			val line = ChatFormatting.stripFormatting(team.playerPrefix.string + team.playerSuffix.string).orEmpty()
				.filterNot(Char::isISOControl)
			val match = restartCountdownPattern.find(line) ?: continue
			return match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt()
		}
		return -1
	}

	private fun commandName(command: String): String = command.substringBefore(' ').lowercase(Locale.ROOT).take(32)

	private fun reset(reason: String) {
		heldCommand = null
		awaitingReply = false
		ticksSinceSetSpawn = 0
		sidebarTicks = 0
		restartSecondsLeft = -1
		restartSpawnSet = false
		finalRefreshSent = false
		lastEvent = reason
	}
}
