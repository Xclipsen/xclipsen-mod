package de.xclipsen.ircbridge.hideonleaf

import com.google.gson.GsonBuilder
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID

/**
 * Uploads the Hideonleaf debug trace (`[HLDBG]` and `[HLTEL]` lines, see [HideonleafDebug] and [HideonleafTelemetry])
 * and the learned spawn spots to the mod backend (`POST /api/hideonleaf/debug`), so a failed run can be read there
 * instead of asking for `latest.log`. Captures only while the debug trace is on and the Hideonleaf Macro module is
 * enabled; player chat in the lines is replaced with `[chat]` ([HideonleafDebugFormat]).
 *
 * Client thread except [capture] (synchronized queue): at most one request in flight on the backend send executor, sent
 * at [FLUSH_LINES] queued lines or every [FLUSH_INTERVAL_MS], [CHUNK_LINES] lines per request; a failed request is
 * retried unchanged (same seq, so the backend can drop a duplicate) with exponential backoff, a rejected one (4xx other
 * than 401/429) is dropped. Nothing runs per frame; the tick check is a few field reads.
 */
internal object HideonleafDebugUpload {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf_upload")

	const val MAX_QUEUED_LINES = 20_000
	const val CHUNK_LINES = 1000
	private const val FLUSH_LINES = 800
	private const val FLUSH_INTERVAL_MS = 30_000L
	private const val BACKOFF_MIN_MS = 30_000L
	private const val BACKOFF_MAX_MS = 300_000L
	private const val MOD_ID = "xclipsen_mod_core"

	private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

	/** Random per client start and account; names the upload session on the backend (not a secret). */
	var sessionId: String = newSessionId()
		private set

	/** Bumped on an account change: a result of the old account's request only frees [inFlight]. */
	private var epoch = 0

	private fun newSessionId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

	private val modVersion: String by lazy {
		FabricLoader.getInstance().getModContainer(MOD_ID)
			.map { container -> container.metadata.version.friendlyString.filter { it.isLetterOrDigit() && it.code < 128 || it in "._+-" }.take(32) }
			.orElse("unknown")
			.ifEmpty { "unknown" }
	}

	private val queue = HideonleafDebugQueue(MAX_QUEUED_LINES)

	/** A built request, kept unchanged for retries. */
	private class Pending(val seq: Int, val lines: List<String>, val spawnPoints: List<String>?, val body: String)

	private var retry: Pending? = null
	private var inFlight = false
	private var seq = 0
	private var sentRequests = 0
	private var sentLines = 0L
	private var droppedChunks = 0
	private var lastResult = "none"
	private var lastResultAtMs = 0L
	private var lastFlushAtMs = 0L
	private var backoffMs = 0L
	private var nextAttemptAtMs = 0L
	private var uploadedSpawnPoints: List<String>? = null
	private val warnedStatuses = HashSet<Int>()

	/** Capture gate; checked before anything is formatted. */
	val capturing: Boolean
		get() = HideonleafDebug.enabled && HideonleafMacroOptions.moduleEnabled

	/** Queues one trace line ([tag] `HLDBG` or `HLTEL`); any thread. */
	fun capture(tag: String, tick: Long, message: String) {
		if (!capturing) return
		queue.add(HideonleafDebugFormat.line(LocalTime.now().format(TIME), tag, tick, message))
	}

	/** End of every client tick (also in menus). */
	fun onTick() {
		if (inFlight) return
		val now = System.currentTimeMillis()
		if (now < nextAttemptAtMs) return
		val queued = queue.size
		val intervalDue = now - lastFlushAtMs >= FLUSH_INTERVAL_MS
		if (retry == null && queued < FLUSH_LINES && !intervalDue) return
		if (retry == null && queued == 0 && !(capturing && spawnPointsChanged())) {
			lastFlushAtMs = now
			return
		}
		flush(now, detached = false)
	}

	/** Play disconnect: sends what is queued once (unless a request is in flight) and clears the backoff. */
	fun onDisconnect() {
		backoffMs = 0L
		nextAttemptAtMs = 0L
		if (!inFlight && (retry != null || queue.size > 0)) flush(System.currentTimeMillis(), detached = false)
	}

	/**
	 * The active Minecraft account changed (after its disconnect reset): drops what the old account captured and starts
	 * a new session (id, seq, spawn upload state, backoff, counters). A request still in flight finishes unseen.
	 */
	fun onAccountChanged() {
		epoch++
		queue.clear()
		retry = null
		sessionId = newSessionId()
		seq = 0
		sentRequests = 0
		sentLines = 0L
		droppedChunks = 0
		lastResult = "none"
		lastResultAtMs = 0L
		lastFlushAtMs = 0L
		backoffMs = 0L
		nextAttemptAtMs = 0L
		uploadedSpawnPoints = null
	}

	/** Client stop: one last chunk without waiting for it, then everything is dropped. */
	fun shutdown() {
		if (!inFlight && (retry != null || queue.size > 0)) flush(System.currentTimeMillis(), detached = true)
		queue.clear()
		retry = null
	}

	private fun flush(now: Long, detached: Boolean) {
		lastFlushAtMs = now
		val bridge = XclipsenIrcBridgeClient.instance?.backendBridge() ?: return
		val pending = retry ?: build() ?: return
		retry = pending
		if (detached) {
			bridge.postHideonleafDebug(pending.body, detached = true)
			return
		}
		inFlight = true
		val requestEpoch = epoch
		val queued = bridge.postHideonleafDebug(pending.body) { status ->
			Minecraft.getInstance().execute { onResult(pending, status, requestEpoch) }
		}
		if (!queued) {
			// No backend, no credential or no executor: keep the request and look again at the next interval.
			inFlight = false
			lastResult = "not sent (no mod backend login)"
			nextAttemptAtMs = now + FLUSH_INTERVAL_MS
		}
	}

	private fun build(): Pending? {
		val lines = queue.take(CHUNK_LINES)
		// With the first uploaded request of the session, and again after every change since the last successful upload.
		val spawnPoints = currentSpawnPoints()?.takeIf { spawnPointsChanged(it) }
		if (lines.isEmpty() && spawnPoints == null) return null
		val nextSeq = ++seq
		val body = HideonleafDebugFormat.payloadJson(sessionId, nextSeq, modVersion, lines, spawnPoints)
		return Pending(nextSeq, lines, spawnPoints, body)
	}

	private fun onResult(pending: Pending, status: Int, requestEpoch: Int) {
		inFlight = false
		if (requestEpoch != epoch) return
		val now = System.currentTimeMillis()
		lastResultAtMs = now
		lastResult = if (status < 0) "no answer" else "HTTP $status"
		if (retry !== pending) return
		when {
			status in 200..299 -> {
				retry = null
				sentRequests++
				sentLines += pending.lines.size
				pending.spawnPoints?.let { uploadedSpawnPoints = it }
				backoffMs = 0L
				nextAttemptAtMs = 0L
			}
			status in 400..499 && status != 401 && status != 429 -> {
				retry = null
				droppedChunks++
				if (warnedStatuses.add(status)) {
					LOGGER.warn("Hideonleaf debug upload rejected with HTTP {}; dropped {} lines (request #{})", status, pending.lines.size, pending.seq)
				} else {
					LOGGER.debug("Hideonleaf debug upload rejected with HTTP {}; dropped {} lines", status, pending.lines.size)
				}
				nextAttemptAtMs = now + FLUSH_INTERVAL_MS
			}
			else -> {
				// No answer, 401 (the login is renewed), 429 or 5xx: retry the same request later.
				backoffMs = if (backoffMs == 0L) BACKOFF_MIN_MS else minOf(backoffMs * 2, BACKOFF_MAX_MS)
				nextAttemptAtMs = now + backoffMs
			}
		}
	}

	private fun spawnPointsChanged(spawn: List<String>? = currentSpawnPoints()): Boolean {
		if (spawn == null) return false
		val uploaded = uploadedSpawnPoints
		return if (uploaded == null) spawn.isNotEmpty() else spawn != uploaded
	}

	/** The learned spawn spots as persisted (`x,y,z`), at most [HideonleafDebugFormat.MAX_SPAWN_POINTS]. */
	private fun currentSpawnPoints(): List<String>? =
		XclipsenIrcBridgeClient.instance?.config()?.hideonleafSpawnPoints?.let(HideonleafDebugFormat::spawnPoints)

	fun statusLines(): List<String> {
		val now = System.currentTimeMillis()
		val age = if (lastResultAtMs == 0L) "" else " ${(now - lastResultAtMs) / 1000}s ago"
		val wait = if (nextAttemptAtMs > now) "${(nextAttemptAtMs - now) / 1000}s" else "none"
		return listOf(
			"capturing=$capturing (debug=${HideonleafDebug.statusText()}, macro module=${HideonleafMacroOptions.moduleEnabled}), session=$sessionId",
			"queued=${queue.size}/$MAX_QUEUED_LINES lines (dropped ${queue.droppedTotal}), inFlight=$inFlight, retry=${retry?.let { "#${it.seq} ${it.lines.size} lines" } ?: "none"}",
			"sent=$sentRequests requests/$sentLines lines, nextSeq=${seq + 1}, rejectedChunks=$droppedChunks, " +
				"spawnUploaded=${uploadedSpawnPoints?.size ?: "never"}",
			"last=$lastResult$age, backoff=${if (backoffMs == 0L) "none" else "${backoffMs / 1000}s"}, nextAttemptIn=$wait",
		)
	}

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

/** Pure formatting of the uploaded lines and request (unit-tested). */
internal object HideonleafDebugFormat {
	const val MAX_LINE_LENGTH = 2000
	const val MAX_SPAWN_POINTS = 1000
	const val REDACTED = "[chat]"

	private val GSON = GsonBuilder().disableHtmlEscaping().create()
	private val SPAWN_POINT = Regex("-?\\d{1,8},-?\\d{1,4},-?\\d{1,8}")
	private val IPV4 = Regex("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?\\b")
	private val FORMATTING = Regex("§.")
	private val CHAT_PREFIXES = listOf("From ", "To ", "Party >", "Guild >", "Co-op >", "Officer >")
	private const val RESP_CHAT = " chat: "
	private const val TEL_CHAT = " chat=\""

	/** `HH:mm:ss.SSS [TAG t=<tick>] message`, chat redacted, control characters removed, at most [MAX_LINE_LENGTH]. */
	fun line(time: String, tag: String, tick: Long, message: String): String {
		val text = sanitize(redact(message))
		return "$time [$tag t=$tick] $text".take(MAX_LINE_LENGTH)
	}

	/**
	 * Replaces a chat message in a trace line: the text after `chat: ` of an HLDBG `RESP` line and the quoted
	 * `chat="+Nt …"` of an HLTEL `TP` line, unless it looks like a server message (no `Name: ` and no private, party,
	 * guild, co-op or officer channel prefix).
	 */
	fun redact(message: String): String {
		if (message.startsWith("RESP ")) {
			val index = message.indexOf(RESP_CHAT)
			if (index < 0) return message
			val text = message.substring(index + RESP_CHAT.length)
			return if (isPlayerChat(text)) message.substring(0, index + RESP_CHAT.length) + REDACTED else message
		}
		val start = message.indexOf(TEL_CHAT)
		if (start < 0) return message
		val contentStart = start + TEL_CHAT.length
		// The chat value is the last quoted field; only a note (internal text without quotes) may follow it.
		val noteAt = message.lastIndexOf("\" note=")
		val end = if (noteAt >= contentStart) noteAt else message.lastIndexOf('"').takeIf { it >= contentStart } ?: message.length
		val content = message.substring(contentStart, end)
		val space = content.indexOf(' ')
		val age = if (content.startsWith("+") && space > 0) content.substring(0, space + 1) else ""
		if (!isPlayerChat(content.substring(age.length))) return message
		return message.substring(0, contentStart) + age + REDACTED + message.substring(end)
	}

	fun isPlayerChat(text: String): Boolean {
		val plain = FORMATTING.replace(text, "").trim()
		return plain.contains(": ") || CHAT_PREFIXES.any { plain.startsWith(it) }
	}

	private fun sanitize(text: String): String {
		val builder = StringBuilder(text.length)
		for (char in text) builder.append(if (char < ' ' || char == '\u007f') ' ' else char)
		var result = builder.toString()
		if (result.count { it == '.' } >= 3) result = IPV4.replace(result, "[ip]")
		return result
	}

	/** Valid `x,y,z` entries, at most [MAX_SPAWN_POINTS]. */
	fun spawnPoints(points: List<String?>): List<String> =
		points.asSequence().filterNotNull().map { it.replace(" ", "") }.filter { SPAWN_POINT.matches(it) }.take(MAX_SPAWN_POINTS).toList()

	fun payloadJson(session: String, seq: Int, modVersion: String, lines: List<String>, spawnPoints: List<String>?): String {
		val payload = LinkedHashMap<String, Any>()
		payload["session"] = session
		payload["seq"] = seq
		payload["modVersion"] = modVersion
		payload["lines"] = lines
		if (spawnPoints != null) payload["spawnPoints"] = spawnPoints
		return GSON.toJson(payload)
	}
}

/**
 * Bounded FIFO of trace lines (thread-safe). Past [maxLines] the oldest line is dropped; the next [take] starts with
 * one `… <n> lines dropped` marker.
 */
internal class HideonleafDebugQueue(private val maxLines: Int) {
	private val lines = ArrayDeque<String>()
	private var dropped = 0
	var droppedTotal = 0L
		@Synchronized get
		private set

	val size: Int
		@Synchronized get() = lines.size + if (dropped > 0) 1 else 0

	@Synchronized
	fun add(line: String) {
		lines.addLast(line)
		while (lines.size > maxLines) {
			lines.removeFirst()
			dropped++
			droppedTotal++
		}
	}

	/** Removes and returns up to [max] lines (the drop marker first, when lines were dropped). */
	@Synchronized
	fun take(max: Int): List<String> {
		if (max <= 0) return emptyList()
		val result = ArrayList<String>(minOf(max, lines.size + 1))
		if (dropped > 0) {
			result += "… $dropped lines dropped"
			dropped = 0
		}
		while (result.size < max) result += lines.pollFirst() ?: break
		return result
	}

	@Synchronized
	fun clear() {
		lines.clear()
		dropped = 0
		droppedTotal = 0
	}
}
