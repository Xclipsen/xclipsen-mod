package de.xclipsen.ircbridge.hideonleaf

import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.debug.DebugUploadChannel
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.network.chat.Component

/**
 * Uploads the Hideonleaf debug trace (`[HLDBG]` and `[HLTEL]` lines, see [HideonleafDebug] and [HideonleafTelemetry])
 * and the learned spawn spots to the mod backend (`POST /api/hideonleaf/debug`), so a failed run can be read there
 * instead of asking for `latest.log`. Captures only while the debug trace is on and the Hideonleaf Macro module is
 * enabled. Queue, batching, retries and redaction are the shared [DebugUploadChannel].
 */
internal object HideonleafDebugUpload {
	const val MAX_QUEUED_LINES = DebugUploadChannel.MAX_QUEUED_LINES
	const val CHUNK_LINES = DebugUploadChannel.CHUNK_LINES
	const val MAX_SPAWN_POINTS = 1000

	private val SPAWN_POINT = Regex("-?\\d{1,8},-?\\d{1,4},-?\\d{1,8}")

	private val channel = DebugUploadChannel(
		name = "Hideonleaf",
		loggerName = "xclipsen_mod/hideonleaf_upload",
		route = "/api/hideonleaf/debug",
		gate = { HideonleafDebug.enabled && HideonleafMacroOptions.moduleEnabled },
		gateDetail = { " (debug=${HideonleafDebug.statusText()}, macro module=${HideonleafMacroOptions.moduleEnabled})" },
		spawnPoints = ::currentSpawnPoints,
	)

	/** Random per client start and account; names the upload session on the backend (not a secret). */
	val sessionId: String
		get() = channel.sessionId

	/** Capture gate; checked before anything is formatted. */
	val capturing: Boolean
		get() = channel.capturing

	/** Queues one trace line ([tag] `HLDBG` or `HLTEL`); any thread. */
	fun capture(tag: String, tick: Long, message: String) = channel.capture(tag, tick, message)

	/** End of every client tick (also in menus). */
	fun onTick() = channel.onTick()

	/** Play disconnect: sends what is queued once (unless a request is in flight) and clears the backoff. */
	fun onDisconnect() = channel.onDisconnect()

	/** The active Minecraft account changed: drops the old account's lines and starts a new session. */
	fun onAccountChanged() = channel.onAccountChanged()

	/** Client stop: one last chunk without waiting for it, then everything is dropped. */
	fun shutdown() = channel.shutdown()

	fun statusLines(): List<String> = channel.statusLines()

	/** Valid `x,y,z` entries, at most [MAX_SPAWN_POINTS]. */
	fun spawnPoints(points: List<String?>): List<String> =
		points.asSequence().filterNotNull().map { it.replace(" ", "") }.filter { SPAWN_POINT.matches(it) }.take(MAX_SPAWN_POINTS).toList()

	/** The learned spawn spots as persisted (`x,y,z`), at most [MAX_SPAWN_POINTS]. */
	private fun currentSpawnPoints(): List<String>? =
		XclipsenIrcBridgeClient.instance?.config()?.hideonleafSpawnPoints?.let(::spawnPoints)

	/** `/xclipsen dev hideonleaf upload status`; merged into the existing `hideonleaf` dev literal by Brigadier. */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("hideonleaf").then(
			ClientCommandManager.literal("upload").then(
				ClientCommandManager.literal("status").executes { context ->
					if (!requireDevMode(context)) 0 else {
						context.source.sendFeedback(Component.literal("§b[Hideonleaf Upload]"))
						for (line in statusLines()) context.source.sendFeedback(Component.literal("§7$line"))
						1
					}
				},
			),
		)
}
