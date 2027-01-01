package de.xclipsen.ircbridge

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.debug.DebugUploadChannel
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** What was backed up last, per Minecraft account (`config/Xclipsen/sync/<uuid>.json`), by [SettingsSnapshot.Kind.id]. */
class PlayerSyncFile {
	@JvmField var hashes: MutableMap<String, String>? = mutableMapOf()
	@JvmField var storedAt: MutableMap<String, Long>? = mutableMapOf()
}

/** A backup in the mod backend, without its data. */
internal class BackupVersion(val id: String, val kind: SettingsSnapshot.Kind, val createdAt: Long, val modVersion: String)

/** The JSON that goes to and comes from the sync routes of the mod backend (README "Backend sync" there). Pure. */
internal object SyncJson {
	const val RUNS_PER_REQUEST = 20
	private const val MAX_STOP_REASON = 200
	private val MOD_VERSION_REST = Regex("[^0-9A-Za-z.+_-]")

	fun runs(runs: List<MacroRun>): JsonObject = JsonObject().apply {
		add("runs", JsonArray().also { list -> runs.forEach { list.add(run(it)) } })
	}

	/** Kills have a field of their own; what other macros count goes as an item under its unit. Nothing measured: left out. */
	private fun run(run: MacroRun): JsonObject = JsonObject().apply {
		addProperty("runId", run.id)
		addProperty("macro", run.macro)
		addProperty("island", run.island)
		addProperty("startedAt", run.startedAt)
		addProperty("endedAt", run.endedAt.coerceAtLeast(run.startedAt))
		addProperty("activeMs", run.activeMs)
		addProperty("stopReason", run.stopReason.take(MAX_STOP_REASON))
		addProperty("modVersion", modVersion(run.modVersion))
		val unit = run.unit
		val count = run.count ?: 0L
		if (unit == "kill") addProperty("kills", count) else if (unit != null) add("items", JsonObject().apply { addProperty(unit, count) })
		run.profit?.takeIf(Double::isFinite)?.let { addProperty("profit", it) }
	}

	fun backup(kind: SettingsSnapshot.Kind, hash: String, version: String, now: Long, data: JsonObject): JsonObject = JsonObject().apply {
		addProperty("kind", kind.id)
		addProperty("hash", hash)
		addProperty("modVersion", modVersion(version))
		addProperty("createdAt", now)
		add("data", data)
	}

	fun modVersion(version: String): String = MOD_VERSION_REST.replace(version, "").take(32).ifEmpty { "0" }

	fun versions(body: String): List<BackupVersion> = JsonParser.parseString(body).asJsonObject.getAsJsonArray("versions").mapNotNull { entry ->
		val version = entry.asJsonObject
		val kind = SettingsSnapshot.Kind.entries.firstOrNull { it.id == version.get("kind").asString } ?: return@mapNotNull null
		BackupVersion(version.get("id").asString, kind, version.get("createdAt").asLong, version.get("modVersion").asString)
	}
}

/**
 * "Backend sync" of the Status module, off by default: finished macro runs, and the settings with the account's progress
 * as a backup, go to the mod backend for the signed-in Minecraft account. Runs wait in their own file until the backend
 * has them. A backup goes up when the files have rested for a while and differ from the last one, or on the button. A
 * backup comes back only on the button, and the next start takes it over. The state is the client thread's; files are
 * read and requests sent on one daemon thread.
 */
internal object PlayerSync {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/sync")
	private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH).withZone(ZoneId.systemDefault())
	private val store = TrackerFileStore(PlayerSyncFile::class.java, LOGGER, "xclipsen-player-sync-save", "sync state")
	private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4)) { task ->
		Thread(task, "xclipsen-player-sync").apply { isDaemon = true }
	}

	private const val TICKS = 20
	private const val CHECK_MS = 60_000L
	/** The files have to rest this long, so a round of changes makes one backup. */
	private const val QUIET_MS = 120_000L
	/** The backend keeps the newest ten; closer together they would all be from one evening. */
	private const val BACKUP_GAP_MS = 3 * 3_600_000L
	private const val RETRY_MS = 60_000L
	private const val MAX_RETRY_MS = 1_800_000L

	private var ticks = 0
	private var busy = false
	private var failures = 0
	private var nextAt = 0L
	private var nextCheckAt = 0L
	private var backUpNow = false
	private var profileId: UUID? = null
	private var file = PlayerSyncFile()
	/** Backups the backend will not take as they are; they wait until something in them changes. */
	private val refused = mutableSetOf<String>()
	/** Why the last request failed, for the settings; null while all is well. */
	private var problem: String? = null

	/** Counts the deletes, so that a backup read before one is not sent after it. */
	private var deletes = 0
	/** How the last delete went, shown while the switch is off. */
	private var deleted: String? = null

	/** The backups the settings offer, newest first; null until they were asked for. */
	var versions: List<BackupVersion>? = null
		private set
	/** The backup picked there, its data, and what it would change. */
	var picked: BackupVersion? = null
		private set
	private var pickedData: JsonObject? = null
	var preview: String? = null
		private set

	fun onTick(client: Minecraft) {
		if (++ticks % TICKS != 0) return
		ensureProfile(client)
		val mod = XclipsenIrcBridgeClient.instance ?: return
		val now = System.currentTimeMillis()
		if (busy || !mod.config().backendSyncEnabled || now < nextAt || mod.backendBridge().modCredential() == null) return
		val runs = MacroRuns.unsent(SyncJson.RUNS_PER_REQUEST)
		when {
			runs.isNotEmpty() -> send(runs)
			backUpNow || now >= nextCheckAt -> {
				nextCheckAt = now + CHECK_MS
				val kinds = SettingsSnapshot.Kind.entries.filter { backUpNow || now - (file.storedAt?.get(it.id) ?: 0L) >= BACKUP_GAP_MS }
				val rested = !backUpNow
				backUpNow = false
				if (kinds.isNotEmpty()) backUp(kinds, rested)
			}
		}
	}

	fun shutdown() {
		worker.shutdownNow()
		store.shutdown()
	}

	// region Settings page

	fun statusText(enabled: Boolean): String {
		val mod = XclipsenIrcBridgeClient.instance
		if (!enabled) return listOfNotNull("Off. Nothing is sent.", deleted).joinToString(" ")
		if (mod == null || mod.backendBridge().modCredential() == null) return "Waiting for the sign-in. ${mod?.modBackendLoginHint().orEmpty()}"
		val waiting = MacroRuns.unsentCount()
		val stored = file.storedAt?.get(SettingsSnapshot.Kind.SETTINGS.id)
		return listOfNotNull(
			problem,
			if (waiting > 0) "$waiting ${if (waiting == 1) "run waits" else "runs wait"} to be sent" else "All runs are sent",
			if (stored == null) "no backup yet" else "last backup ${timeText(stored)}",
		).joinToString(" · ")
	}

	fun timeText(epochMs: Long): String = TIME.format(Instant.ofEpochMilli(epochMs))

	fun requestBackup() {
		backUpNow = true
		nextAt = 0L
	}

	fun loadVersions() = call("GET", "/api/backup", null) { body ->
		versions = SyncJson.versions(body)
		unpick()
	}

	fun pick(version: BackupVersion) {
		val id = profileId ?: return
		unpick()
		picked = version
		call("GET", "/api/backup/${version.id}", null, prepare = { body ->
			val data = SettingsSnapshot.of(version.kind, JsonParser.parseString(body).asJsonObject.getAsJsonObject("data"))
			data to SettingsSnapshot.changes(manager()?.snapshot(version.kind, id) ?: JsonObject(), data)
		}) { (data, changes) ->
			if (picked !== version) return@call
			pickedData = data
			preview = changes
		}
	}

	fun unpick() {
		picked = null
		pickedData = null
		preview = null
	}

	fun canRestore(): Boolean = pickedData != null

	/** Lays the picked backup beside the config for the next start; returns what to tell the player. */
	fun restorePicked(): String {
		val id = profileId
		val version = picked
		val data = pickedData
		if (id == null || version == null || data == null) return "Pick a backup first."
		return try {
			manager()?.stageRestore(version.kind, id, data)
			unpick()
			"The backup is taken over when the game starts the next time. Your files as they are now go to config/Xclipsen/backups."
		} catch (exception: IOException) {
			LOGGER.warn("Could not lay the backup beside the config", exception)
			"The backup could not be saved on this computer."
		}
	}

	/** Deletes all runs and backups of the account in the backend. The switch is off by then, so nothing goes up again. */
	fun deleteAll() {
		deletes++
		backUpNow = false
		deleted = "Deleting your runs and backups..."
		call("DELETE", "/api/sync", null, { it }, { deleted = "Your data in the backend is NOT deleted: $problem. Try again later." }) {
			versions = null
			unpick()
			file = PlayerSyncFile()
			saveFile()
			deleted = "Your runs and backups in the backend are deleted."
		}
	}

	// endregion

	private fun send(runs: List<MacroRun>) {
		val body = SyncJson.runs(runs).toString()
		request("POST", "/api/runs", body) { reply ->
			when {
				reply?.status == 200 -> {
					MacroRuns.markSent(runs.map { it.id })
					succeeded()
				}
				// One run the backend will never take must not hold up the others.
				reply?.status == 400 -> {
					val refused = runCatching { JsonParser.parseString(reply.body).asJsonObject.get("index").asInt }.getOrNull()?.let(runs::getOrNull)
					LOGGER.warn("The mod backend refused {} (HTTP 400)", refused?.let { "a run of ${it.macro}" } ?: "the macro runs")
					MacroRuns.markSent((refused?.let(::listOf) ?: runs).map { it.id })
				}
				else -> failed(reply)
			}
		}
	}

	/** Backs up those of [kinds] that changed since their last backup; with [rested] only files that were left alone for a while. */
	private fun backUp(kinds: List<SettingsSnapshot.Kind>, rested: Boolean) {
		val id = profileId ?: return
		val manager = manager() ?: return
		val known = file.hashes.orEmpty().toMap()
		val skipped = refused.toSet()
		val version = DebugUploadChannel.modVersion
		val deletesBefore = deletes
		// A backup the player asked for is tried again with the next round.
		fun failedBackup(reply: ModBackendReply?) {
			failed(reply)
			if (!rested && deletes == deletesBefore) backUpNow = true
		}
		work({
			kinds.firstNotNullOfOrNull { kind ->
				val source = manager.snapshotSource(kind, id)
				if (!Files.exists(source) || rested && System.currentTimeMillis() - Files.getLastModifiedTime(source).toMillis() < QUIET_MS) return@firstNotNullOfOrNull null
				val data = manager.snapshot(kind, id) ?: return@firstNotNullOfOrNull null
				val hash = SettingsSnapshot.hash(data)
				if (hash == known[kind.id] || hash in skipped) null else Triple(kind, hash, SyncJson.backup(kind, hash, version, System.currentTimeMillis(), data).toString())
			}
		}, { failedBackup(null) }) { backup ->
			val (kind, hash, body) = backup ?: return@work
			// Switched off or deleted while the files were read: nothing goes up any more.
			if (deletes != deletesBefore || XclipsenIrcBridgeClient.instance?.config()?.backendSyncEnabled != true) return@work
			// The other kind follows right away.
			fun goOn() {
				if (!rested) backUpNow = kinds.last() != kind
				nextCheckAt = 0L
			}
			request("POST", "/api/backup", body) { reply ->
				when (reply?.status) {
					200 -> {
						file.hashes = file.hashes.orEmpty().toMutableMap().also { it[kind.id] = hash }
						file.storedAt = file.storedAt.orEmpty().toMutableMap().also { it[kind.id] = System.currentTimeMillis() }
						saveFile()
						versions = null
						succeeded()
						goOn()
					}
					400, 413 -> {
						LOGGER.warn("The mod backend refused the {} backup (HTTP {})", kind.id, reply.status)
						refused += hash
						problem = if (reply.status == 413) "The ${kind.id} are too large for a backup" else "The backend refused the ${kind.id} backup"
						goOn()
					}
					else -> failedBackup(reply)
				}
			}
		}
	}

	/** A request of the settings page: [prepare] reads the answer off the client thread, [done] gets it there, or [onFailure] runs with [problem] set. */
	private fun <T> call(method: String, path: String, body: String?, prepare: (String) -> T, onFailure: () -> Unit = {}, done: (T) -> Unit) {
		val read = { reply: ModBackendReply? -> if (reply?.status == 200) runCatching { prepare(reply.body) }.getOrNull() else null }
		request(method, path, body, read, onFailure) { reply, prepared ->
			if (prepared == null) {
				failed(reply)
				onFailure()
			} else {
				succeeded()
				done(prepared)
			}
		}
	}

	private fun call(method: String, path: String, body: String?, done: (String) -> Unit) = call(method, path, body, { it }, done = done)

	private fun request(method: String, path: String, body: String?, done: (ModBackendReply?) -> Unit) = request(method, path, body, {}, {}) { reply, _ -> done(reply) }

	/** [done] gets the answer, or null without one; [onFailure] runs when the request could not even start. */
	private fun <T> request(method: String, path: String, body: String?, prepare: (ModBackendReply?) -> T, onFailure: () -> Unit, done: (ModBackendReply?, T) -> Unit) {
		val bridge = XclipsenIrcBridgeClient.instance?.backendBridge() ?: return
		val generation = ClientSessionLifecycle.snapshot()
		work({ bridge.callModBackend(method, path, body, generation).let { it to prepare(it) } }, {
			failed(null)
			onFailure()
		}) { (reply, prepared) -> done(reply, prepared) }
	}

	/** Runs [task] on the worker and [done] with its result, or [onFailure], on the client thread, unless the account changed meanwhile. */
	private fun <T> work(task: () -> T, onFailure: () -> Unit, done: (T) -> Unit) {
		val id = profileId
		busy = true
		try {
			worker.execute {
				val result = runCatching(task).onFailure { LOGGER.warn("Backend sync failed", it) }
				Minecraft.getInstance().execute {
					busy = false
					if (id != profileId) return@execute
					result.fold(done) { onFailure() }
				}
			}
		} catch (_: RejectedExecutionException) {
			onFailure()
		}
	}

	private fun succeeded() {
		failures = 0
		problem = null
	}

	private fun failed(reply: ModBackendReply?) {
		problem = if (reply == null) "The backend does not answer" else "The backend refused it (HTTP ${reply.status})"
		nextAt = System.currentTimeMillis() + (RETRY_MS shl failures.coerceAtMost(5)).coerceAtMost(MAX_RETRY_MS)
		failures++
	}

	private fun ensureProfile(client: Minecraft) {
		val id = client.user.profileId
		if (id == profileId) return
		profileId = id
		file = store.load(path(id)) ?: PlayerSyncFile()
		versions = null
		deleted = null
		unpick()
		nextAt = 0L
		nextCheckAt = System.currentTimeMillis() + CHECK_MS
	}

	private fun saveFile() {
		store.save(path(profileId ?: return), file)
	}

	private fun manager(): BridgeConfigManager? = XclipsenIrcBridgeClient.instance?.configManager()

	private fun path(id: UUID): Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("sync").resolve("$id.json")
}
