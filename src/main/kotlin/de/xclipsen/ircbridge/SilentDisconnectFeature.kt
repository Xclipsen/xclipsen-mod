package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.Connection
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Sets the Hypixel status to offline before a deliberate disconnect and restores the previous status after the next join.
 * Leaving waits (without blocking the client thread) until Hypixel confirms the offline status, and the restore is
 * repeated until Hypixel confirms it. All state is only touched on the client thread.
 */
object SilentDisconnectFeature {
	private val logger: Logger = LoggerFactory.getLogger("xclipsen_mod")
	private val statusCommandPattern = Regex("^status\\s+(online|busy|away|offline)\\s*$", RegexOption.IGNORE_CASE)
	private val statusMessagePattern = Regex("^Your online status has been set to\\s+(.+?)\\s*$", RegexOption.IGNORE_CASE)
	private val statusReminderPattern = Regex("^REMINDER: Your Online Status is currently set to\\s+(.+?)\\s*$", RegexOption.IGNORE_CASE)
	private val validStatuses = setOf("online", "busy", "away", "offline")

	/** How long leaving waits for Hypixel's confirmation before it disconnects anyway. */
	private const val EXIT_WAIT_MS = 1_000L
	/** A postponed exit this far past its deadline means client ticks are not running; stop postponing then. */
	private const val EXIT_OVERDUE_MS = 1_000L
	private const val RESTORE_FIRST_DELAY_MS = 1_000L
	private const val RESTORE_RETRY_MS = 5_000L
	private const val MAX_RESTORE_ATTEMPTS = 3
	private const val CONFIRMATION_WINDOW_MS = 15_000L
	/** Hypixel's login reminder about appearing offline can still arrive after the restore went out. */
	private const val REMINDER_WINDOW_MS = 30_000L

	private sealed interface PendingExit {
		data class Disconnect(val message: Component) : PendingExit
		data object Stop : PendingExit
	}

	/** True while the mod itself sends a status command, so it is not recorded as the player's own choice. */
	private var sendingInternally = false

	private var pendingExit: PendingExit? = null
	private var exitDeadlineMs = 0L
	private var offlineSent = false
	private var offlineConfirmed = false
	private var offlineConfirmationUntilMs = 0L

	private var sessionConnection = WeakReference<Connection>(null)
	private var restoreAttempts = 0
	private var nextRestoreAtMs = 0L
	private var restoreStatus = ""
	private var restoreConfirmationUntilMs = 0L
	private var reminderSuppressedUntilMs = 0L

	fun onOutgoingCommand(command: String) {
		if (sendingInternally) return
		val status = statusCommandPattern.matchEntire(command.trim())?.groupValues?.get(1) ?: return
		updateStoredStatus(normalizeStatus(status))
	}

	/** Called before Minecraft leaves the server; true postpones that until the offline status is confirmed. */
	fun shouldDelayDisconnect(message: Component): Boolean = shouldDelayExit(PendingExit.Disconnect(message))

	/** Called before Minecraft quits; true postpones that until the offline status is confirmed. */
	fun shouldDelayStop(): Boolean = shouldDelayExit(PendingExit.Stop)

	/** Fallback for disconnects that bypass both entry points above: send the offline status without waiting. */
	fun onDisconnectStarting() {
		val client = Minecraft.getInstance()
		if (client.isSameThread) sendOffline(client)
	}

	fun onJoin(handler: ClientPacketListener) {
		// Hypixel server switches fire JOIN again on the same connection; only a new connection starts a new session.
		if (sessionConnection.get() === handler.connection) return
		sessionConnection = WeakReference(handler.connection)
		pendingExit = null
		offlineSent = false
		offlineConfirmed = false
		offlineConfirmationUntilMs = 0L
		restoreAttempts = 0
		restoreStatus = ""
		restoreConfirmationUntilMs = 0L
		val now = System.currentTimeMillis()
		// Not sent from here: Fabric's client command dispatcher may not exist yet and would swallow the command.
		nextRestoreAtMs = now + RESTORE_FIRST_DELAY_MS
		val config = XclipsenIrcBridgeClient.instance?.config()
		reminderSuppressedUntilMs = if (config != null && config.silentDisconnectModuleEnabled && config.silentDisconnectRestorePending) {
			now + REMINDER_WINDOW_MS
		} else {
			0L
		}
	}

	fun onPlayDisconnect() {
		offlineConfirmationUntilMs = 0L
		restoreConfirmationUntilMs = 0L
		reminderSuppressedUntilMs = 0L
	}

	fun onTick(client: Minecraft) {
		if (pendingExit != null) tickExit(client) else tickRestore(client)
	}

	/** Handles Hypixel's status messages; true hides the ones caused by this module. */
	fun shouldSuppressStatusMessage(message: Component?): Boolean {
		val raw = ChatFormatting.stripFormatting(message?.string.orEmpty()).orEmpty().trim()
		if (raw.isEmpty()) return false
		val reminder = statusReminderPattern.matchEntire(raw)
		val match = reminder ?: statusMessagePattern.matchEntire(raw) ?: return false
		if (!isOnHypixel(Minecraft.getInstance())) return false
		val status = parseReportedStatus(match.groupValues[1]) ?: return false
		val now = System.currentTimeMillis()

		if (reminder != null) {
			if (now <= reminderSuppressedUntilMs) return true
			// The status was changed somewhere else (another client or Hypixel's menu); follow it.
			updateStoredStatus(status)
			return false
		}
		if (status == "offline" && now <= offlineConfirmationUntilMs) {
			offlineConfirmed = true
			return true
		}
		if (status == restoreStatus && now <= restoreConfirmationUntilMs) {
			val config = XclipsenIrcBridgeClient.instance?.config()
			if (config != null && config.silentDisconnectRestorePending) {
				config.silentDisconnectRestorePending = false
				persistConfig("persist silent disconnect restore state")
			}
			return true
		}
		updateStoredStatus(status)
		return false
	}

	fun statusLine(config: BridgeConfig): String {
		val exit = when (pendingExit) {
			null -> "none"
			is PendingExit.Disconnect -> "disconnect"
			PendingExit.Stop -> "quit"
		}
		return "enabled=${config.silentDisconnectModuleEnabled}, hypixel=${isOnHypixel(Minecraft.getInstance())}, " +
			"last=${normalizeStatus(config.silentDisconnectLastStatus)}, restorePending=${config.silentDisconnectRestorePending}, " +
			"restoreAttempts=$restoreAttempts/$MAX_RESTORE_ATTEMPTS, offlineSent=$offlineSent, offlineConfirmed=$offlineConfirmed, " +
			"pendingExit=$exit"
	}

	private fun shouldDelayExit(exit: PendingExit): Boolean {
		val client = Minecraft.getInstance()
		if (!client.isSameThread) return false
		if (pendingExit != null) {
			if (System.currentTimeMillis() > exitDeadlineMs + EXIT_OVERDUE_MS) {
				pendingExit = null
				return false
			}
			// Quitting the game outranks a disconnect that is still waiting.
			if (exit is PendingExit.Stop) pendingExit = exit
			return true
		}
		if (!sendOffline(client)) return false
		pendingExit = exit
		exitDeadlineMs = System.currentTimeMillis() + EXIT_WAIT_MS
		return true
	}

	/** Sends the offline status once per session and marks the restore as pending; false when nothing was sent. */
	private fun sendOffline(client: Minecraft): Boolean {
		if (offlineSent) return false
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (!config.silentDisconnectModuleEnabled) return false
		val handler = client.connection ?: return false
		if (client.player == null || !handler.connection.isConnected || !isOnHypixel(client)) return false
		// Appearing offline by choice: nothing to hide and nothing to restore.
		if (normalizeStatus(config.silentDisconnectLastStatus) == "offline") return false
		if (!sendStatusCommand(handler, "offline")) return false

		offlineSent = true
		offlineConfirmed = false
		offlineConfirmationUntilMs = System.currentTimeMillis() + CONFIRMATION_WINDOW_MS
		if (!config.silentDisconnectRestorePending) {
			config.silentDisconnectRestorePending = true
			persistConfig("persist silent disconnect pending state")
		}
		return true
	}

	private fun tickExit(client: Minecraft) {
		val exit = pendingExit ?: return
		val connected = client.connection?.connection?.isConnected == true
		if (!offlineConfirmed && connected && System.currentTimeMillis() < exitDeadlineMs) return
		pendingExit = null
		when (exit) {
			// Like the Disconnect button, leave between ticks instead of inside the tick callbacks.
			is PendingExit.Disconnect -> client.schedule {
				if (client.level != null) client.disconnectFromWorld(exit.message)
			}
			PendingExit.Stop -> client.stop()
		}
	}

	private fun tickRestore(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.silentDisconnectModuleEnabled || !config.silentDisconnectRestorePending) return
		if (offlineSent || restoreAttempts >= MAX_RESTORE_ATTEMPTS) return
		val now = System.currentTimeMillis()
		if (now < nextRestoreAtMs) return
		val handler = client.connection ?: return
		if (client.player == null || !handler.connection.isConnected || !isOnHypixel(client)) return

		val status = normalizeStatus(config.silentDisconnectLastStatus)
		if (status == "offline") {
			config.silentDisconnectRestorePending = false
			persistConfig("persist silent disconnect restore state")
			return
		}
		// The restore stays pending until Hypixel confirms it, so a swallowed or rejected command is sent again.
		restoreAttempts++
		nextRestoreAtMs = now + RESTORE_RETRY_MS
		if (sendStatusCommand(handler, status)) {
			restoreStatus = status
			restoreConfirmationUntilMs = now + CONFIRMATION_WINDOW_MS
		}
	}

	private fun updateStoredStatus(status: String) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (config.silentDisconnectLastStatus == status) return
		config.silentDisconnectLastStatus = status
		persistConfig("persist silent disconnect status")
	}

	private fun sendStatusCommand(handler: ClientPacketListener, status: String): Boolean {
		sendingInternally = true
		return try {
			handler.sendCommand("status $status")
			true
		} catch (exception: RuntimeException) {
			logger.warn("Failed to send silent disconnect status command.", exception)
			false
		} finally {
			sendingInternally = false
		}
	}

	private fun persistConfig(action: String) {
		val mod = XclipsenIrcBridgeClient.instance ?: return
		try {
			mod.saveCurrentConfig()
		} catch (exception: IOException) {
			logger.warn("Failed to {}.", action, exception)
		}
	}

	private fun normalizeStatus(value: String): String {
		val normalized = value.trim().lowercase(Locale.ROOT)
		return if (normalized in validStatuses) normalized else "online"
	}

	/** Hypixel names the offline status "Appear Offline" in its messages. */
	private fun parseReportedStatus(value: String): String? {
		val normalized = value.trim().lowercase(Locale.ROOT)
		return when {
			normalized == "appear offline" -> "offline"
			normalized in validStatuses -> normalized
			else -> null
		}
	}

	private fun isOnHypixel(client: Minecraft): Boolean =
		LocationTracker.isOnHypixel || isHypixelAddress(client.currentServer?.ip) || isHypixelAddress(client.connection?.serverData?.ip)

	private fun isHypixelAddress(address: String?): Boolean {
		val normalized = address?.trim()?.lowercase(Locale.ROOT) ?: return false
		return normalized == "hypixel.net" || normalized.endsWith(".hypixel.net")
	}
}
