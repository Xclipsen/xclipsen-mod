package de.xclipsen.ircbridge.spotify

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.XclipsenMotion
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Supplier

/**
 * Spotify Lyrics (Visuals): shows what Spotify plays, read from the snapshot file Spotifast writes, as a card on Hypixel
 * SkyBlock ([SpotifyLyricsHudElement]). No network, no D-Bus: only `$XDG_RUNTIME_DIR/spotifast/now-playing.json`.
 *
 * While the module is on and the player is on SkyBlock, the client tick asks the feature's worker every 250 ms to look
 * at the file's modification time and size; it re-parses only when they changed, checks Spotifast's process about once a
 * second and decodes a new cover. The result is published as one immutable [Live] that the HUD only reads. The cover
 * texture is made and released on the client thread.
 */
internal object SpotifyLyricsFeature {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotify")
	private const val POLL_INTERVAL_TICKS = 5
	private const val PID_CHECK_INTERVAL_MS = 1_000L
	private const val STATUS_TEXT_LENGTH = 60
	val COVER_TEXTURE_ID: Identifier = Identifier.fromNamespaceAndPath("xclipsen", "spotify/cover")

	/** Shows or hides the card by switching the module, so the ClickGUI agrees. Unbound by default (Controls › Xclipsen). */
	private val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.spotify_lyrics", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	private val executor = ThreadPoolExecutor(
		1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-spotify-lyrics").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)

	/** What the worker read last. Immutable and replaced as a whole; the render path and the status command only read it. */
	class Live(
		val fileExists: Boolean,
		val pidAlive: Boolean,
		val snapshot: NowPlayingSnapshot?,
		/** The current cover file's key ([SpotifyCoverDecoder.fileKey]); null without a usable cover file. */
		val coverKey: String?,
		val error: String?,
		val warning: String?,
	) {
		/** Something to show: Spotifast runs and plays (or paused) a track. */
		val showable: Boolean = fileExists && pidAlive && snapshot?.track != null

		fun sameAs(other: Live): Boolean = fileExists == other.fileExists && pidAlive == other.pidAlive && snapshot === other.snapshot &&
			coverKey == other.coverKey && error == other.error && warning == other.warning
	}

	private val IDLE = Live(fileExists = false, pidAlive = false, snapshot = null, coverKey = null, error = null, warning = null)

	/** The worker's memory of the file; only the worker touches the instance it was handed. Replaced to force a fresh read. */
	private class WorkerCache {
		var signature: String? = null
		var snapshot: NowPlayingSnapshot? = null
		var coverKey: String? = null
		var error: String? = null
		var warning: String? = null
		var pidAlive = false
		var pidCheckedAtMs = 0L
		/** A cover whose decode failed: not tried again until the cover file changes (its key does) or the cache is replaced. */
		var failedCoverKey: String? = null
	}

	private val publishLock = Any()
	@Volatile private var live: Live = IDLE
	/** Bumped when polling stops: results of an older read are dropped. */
	@Volatile private var generation = 0L
	@Volatile private var cache = WorkerCache()
	private val pollQueued = AtomicBoolean()
	@Volatile private var shutDown = false
	/** The cover file key the registered texture shows; null without a texture. Written on the client thread. */
	@Volatile private var loadedCoverKey: String? = null
	/** A decoded cover on its way to the client thread; cleared when it is installed or dropped there. */
	@Volatile private var pendingCoverKey: String? = null
	/** A cover whose texture could not be made: not decoded again until another cover was wanted. */
	@Volatile private var textureFailedKey: String? = null
	@Volatile private var coverError: String? = null

	// Client thread only.
	private var active = false
	private var tickCounter = 0
	val pauseTimer = SpotifyPauseTimer()

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() = Unit

	fun onTick(client: Minecraft) {
		var pressed = false
		while (toggleKey.consumeClick()) pressed = true
		if (pressed) toggleFromKey(client)

		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val run = !shutDown && config.spotifyLyricsModuleEnabled && client.player != null && LocationTracker.isOnHypixelSkyBlock
		if (!run) {
			if (active) stopPolling()
			return
		}
		if (!active) {
			active = true
			tickCounter = POLL_INTERVAL_TICKS
		}
		if (++tickCounter >= POLL_INTERVAL_TICKS) {
			tickCounter = 0
			submitPoll(config.spotifyLyricsShowCover)
		}

		val current = live
		val snapshot = current.snapshot
		if (!current.showable || snapshot == null) {
			pauseTimer.reset()
			return
		}
		pauseTimer.update(snapshot.track?.key, snapshot.playback.playing, snapshot.writtenAtMs, XclipsenMotion.now(), hideFadeMillis(config))
		// A cover of another track: drop it; the worker loads the new one.
		val loaded = loadedCoverKey
		if (loaded != null && loaded != current.coverKey) releaseCover()
	}

	/** Field reads only: runs every frame. */
	fun shouldDraw(config: BridgeConfig): Boolean =
		active && live.showable && !pauseTimer.isHidden(XclipsenMotion.now(), hideFadeMillis(config))

	/** The snapshot to draw, or null when there is nothing to show. */
	fun visibleSnapshot(): NowPlayingSnapshot? = live.takeIf { active && it.showable }?.snapshot

	fun coverReady(config: BridgeConfig): Boolean {
		val loaded = loadedCoverKey ?: return false
		return config.spotifyLyricsShowCover && loaded == live.coverKey
	}

	/** The pause hide fades over [XclipsenMotion.SLOW_MILLIS]; with animations off it is immediate. */
	fun hideFadeMillis(config: BridgeConfig): Long = if (config.uiAnimationsEnabled) XclipsenMotion.SLOW_MILLIS else 0L

	fun dimFadeMillis(config: BridgeConfig): Long = if (config.uiAnimationsEnabled) XclipsenMotion.STANDARD_MILLIS else 0L

	fun onConfigChanged(config: BridgeConfig) {
		if (!config.spotifyLyricsModuleEnabled) {
			stopPolling()
			releaseCover()
			coverError = null
			return
		}
		if (!config.spotifyLyricsShowCover) releaseCover()
		// A fresh read picks up a cover that is wanted again (failed ones too); the snapshot stays published meanwhile.
		cache = WorkerCache()
		textureFailedKey = null
	}

	fun onDisconnect() {
		stopPolling()
		releaseCover()
		coverError = null
	}

	fun shutdown() {
		shutDown = true
		stopPolling()
		executor.shutdownNow()
		releaseCover()
	}

	private fun stopPolling() {
		active = false
		tickCounter = 0
		synchronized(publishLock) {
			generation++
			live = IDLE
		}
		cache = WorkerCache()
		textureFailedKey = null
		pauseTimer.reset()
	}

	private fun toggleFromKey(client: Minecraft) {
		val mod = XclipsenIrcBridgeClient.instance ?: return
		val config = mod.config().copy()
		config.spotifyLyricsModuleEnabled = !config.spotifyLyricsModuleEnabled
		try {
			mod.saveAndApplyConfig(config)
		} catch (exception: IOException) {
			LOGGER.warn("Could not save the Spotify Lyrics toggle", exception)
			client.gui.hud.setOverlayMessage(Component.literal("Spotify Lyrics: the setting could not be saved").withStyle(ChatFormatting.RED), false)
			return
		}
		val state = if (config.spotifyLyricsModuleEnabled) "on" else "off"
		client.gui.hud.setOverlayMessage(Component.literal("Spotify Lyrics $state").withStyle(ChatFormatting.GRAY), false)
	}

	// ── Worker ──────────────────────────────────────────────────────────────

	private fun submitPoll(showCover: Boolean) {
		if (!pollQueued.compareAndSet(false, true)) return
		val captured = generation
		val worker = cache
		try {
			executor.execute {
				try {
					poll(captured, worker, showCover)
				} catch (exception: RuntimeException) {
					LOGGER.debug("Spotify Lyrics poll failed", exception)
					worker.error = "read failed"
				} finally {
					pollQueued.set(false)
				}
			}
		} catch (_: RejectedExecutionException) {
			pollQueued.set(false)
		}
	}

	private fun poll(captured: Long, worker: WorkerCache, showCover: Boolean) {
		val path = snapshotPath() ?: run {
			publish(captured, Live(fileExists = false, pidAlive = false, snapshot = null, coverKey = null, error = "XDG_RUNTIME_DIR is not set", warning = null))
			return
		}
		val attributes = try {
			Files.readAttributes(path, BasicFileAttributes::class.java)
		} catch (_: NoSuchFileException) {
			worker.signature = null
			worker.snapshot = null
			worker.coverKey = null
			worker.error = null
			worker.warning = null
			publish(captured, IDLE)
			return
		} catch (_: IOException) {
			publish(captured, Live(fileExists = false, pidAlive = false, snapshot = null, coverKey = null, error = "file not readable", warning = null))
			return
		}
		if (!attributes.isRegularFile || attributes.size() > NowPlayingParser.MAX_FILE_BYTES) {
			worker.signature = null
			publish(captured, Live(fileExists = true, pidAlive = false, snapshot = null, coverKey = null, error = "not a file or too large", warning = null))
			return
		}
		val signature = "${attributes.lastModifiedTime().toMillis()}|${attributes.size()}|${attributes.fileKey()}"
		if (signature != worker.signature) {
			worker.signature = signature
			read(path, worker)
		}

		val snapshot = worker.snapshot
		val now = System.currentTimeMillis()
		if (snapshot != null && now - worker.pidCheckedAtMs >= PID_CHECK_INTERVAL_MS) {
			worker.pidAlive = isAlive(snapshot.pid)
			worker.pidCheckedAtMs = now
		}
		val pidAlive = snapshot != null && worker.pidAlive
		val coverFile = snapshot?.track?.coverFile
		// The cover may land after the snapshot: look again (one stat) until it is there.
		if (showCover && pidAlive && coverFile != null && worker.coverKey == null) worker.coverKey = SpotifyCoverDecoder.fileKey(coverFile)
		publish(captured, Live(fileExists = true, pidAlive = pidAlive, snapshot = snapshot, coverKey = worker.coverKey, error = worker.error, warning = worker.warning))

		if (showCover && pidAlive && coverFile != null) loadCover(captured, worker, coverFile)
	}

	private fun read(path: Path, worker: WorkerCache) {
		val bytes = try {
			Files.newInputStream(path).use { it.readNBytes(NowPlayingParser.MAX_FILE_BYTES + 1) }
		} catch (_: IOException) {
			// Replaced between the size check and the read: the next poll sees the new file.
			worker.signature = null
			return
		}
		if (bytes.size > NowPlayingParser.MAX_FILE_BYTES) {
			worker.snapshot = null
			worker.error = "file too large"
			return
		}
		when (val result = NowPlayingParser.parse(String(bytes, Charsets.UTF_8))) {
			is NowPlayingParser.Parsed -> {
				val previous = worker.snapshot
				// Identical content keeps the old object, so nothing downstream sees a change.
				worker.snapshot = if (previous != null && previous == result.snapshot) previous else result.snapshot
				worker.coverKey = result.snapshot.track?.coverFile?.let(SpotifyCoverDecoder::fileKey)
				worker.error = null
				worker.warning = result.warning
				if (previous?.pid != result.snapshot.pid) worker.pidCheckedAtMs = 0L
			}
			is NowPlayingParser.Rejected -> {
				worker.snapshot = null
				worker.coverKey = null
				worker.error = result.reason
				worker.warning = null
			}
		}
	}

	private fun loadCover(captured: Long, worker: WorkerCache, coverFile: String) {
		val key = worker.coverKey ?: return
		// Only a failed decode blocks a retry: a cover released for another track loads again when its track comes back.
		if (key == loadedCoverKey || key == pendingCoverKey || key == worker.failedCoverKey || key == textureFailedKey) return
		val decoded = try {
			SpotifyCoverDecoder.decode(coverFile)
		} catch (exception: IOException) {
			worker.failedCoverKey = key
			coverError = (exception as? SpotifyCoverDecoder.CoverException)?.message ?: "cover unreadable"
			return
		} catch (exception: RuntimeException) {
			worker.failedCoverKey = key
			LOGGER.debug("Spotify cover could not be decoded", exception)
			coverError = "cover could not be decoded"
			return
		}
		coverError = null
		pendingCoverKey = key
		Minecraft.getInstance().execute { installCover(captured, key, decoded) }
	}

	private fun publish(captured: Long, next: Live) {
		synchronized(publishLock) {
			if (captured != generation || live.sameAs(next)) return
			live = next
		}
	}

	private fun snapshotPath(): Path? {
		val runtimeDir = System.getenv("XDG_RUNTIME_DIR")?.takeIf(String::isNotBlank) ?: return null
		return try {
			Path.of(runtimeDir, "spotifast", "now-playing.json")
		} catch (_: InvalidPathException) {
			null
		}
	}

	private fun isAlive(pid: Long): Boolean = try {
		ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)
	} catch (_: SecurityException) {
		true
	} catch (_: UnsupportedOperationException) {
		true
	}

	// ── Cover texture (client thread) ───────────────────────────────────────

	/** The cover with linear filtering: it is drawn at 32–48 GUI pixels from a 128 px texture at any GUI scale. */
	private class CoverTexture(image: NativeImage) : DynamicTexture(Supplier { "Xclipsen Spotify cover" }, image) {
		init {
			sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
		}
	}

	private fun installCover(captured: Long, key: String, decoded: SpotifyCoverDecoder.Decoded) {
		if (pendingCoverKey == key) pendingCoverKey = null
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (shutDown || captured != generation || !config.spotifyLyricsModuleEnabled || !config.spotifyLyricsShowCover) return
		// The track moved on while the cover was decoded.
		if (live.coverKey != key) return
		textureFailedKey = null
		val image = NativeImage(decoded.size, decoded.size, false)
		val texture = try {
			for (y in 0 until decoded.size) {
				for (x in 0 until decoded.size) image.setPixel(x, y, decoded.argb[y * decoded.size + x])
			}
			CoverTexture(image)
		} catch (exception: RuntimeException) {
			image.close()
			LOGGER.debug("Spotify cover texture failed", exception)
			coverError = "cover texture failed"
			textureFailedKey = key
			return
		}
		// Registering under the same id closes the previous cover.
		Minecraft.getInstance().textureManager.register(COVER_TEXTURE_ID, texture)
		loadedCoverKey = key
	}

	private fun releaseCover() {
		if (loadedCoverKey == null) return
		loadedCoverKey = null
		Minecraft.getInstance().textureManager.release(COVER_TEXTURE_ID)
	}

	// ── Diagnostics ─────────────────────────────────────────────────────────

	/** `/xclipsen dev spotify status`; never contains lyric text. */
	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val current = live
		val snapshot = current.snapshot
		val track = snapshot?.track
		val now = System.currentTimeMillis()
		val coverState = when {
			!config.spotifyLyricsShowCover -> "off"
			coverReady(config) -> "loaded"
			track?.coverFile == null -> "none"
			current.coverKey == null -> "unusable"
			else -> "pending"
		}
		return buildString {
			append("enabled=").append(config.spotifyLyricsModuleEnabled)
			append(", onSkyBlock=").append(LocationTracker.isOnHypixelSkyBlock)
			append(", polling=").append(active)
			append(", path=").append(snapshotPath()?.toString() ?: "none (XDG_RUNTIME_DIR not set, idle)")
			if (!active) {
				append(", file=not read (module off or not on SkyBlock)")
				return@buildString
			}
			append(", exists=").append(current.fileExists)
			append(", pid=").append(snapshot?.pid ?: "none")
			append(", pidAlive=").append(current.pidAlive)
			append(", track=").append(track?.let { statusText("${it.title} - ${it.artists}") } ?: "none")
			append(", playing=").append(snapshot?.playback?.playing ?: false)
			if (snapshot != null) {
				append(", position=").append(formatTime(snapshot.positionAt(now))).append('/').append(formatTime(track?.durationMs ?: 0L))
				append(", reliable=").append(snapshot.playback.positionReliable)
				append(", remote=").append(snapshot.playback.remote)
			}
			append(", lyrics=").append(snapshot?.lyrics?.state?.label ?: "none")
			append(", lines=").append(snapshot?.lyrics?.lines?.size ?: 0)
			append(", mode=").append(if (snapshot?.showsLyrics == true) "lyrics" else "compact")
			append(", paused=").append(pauseTimer.paused)
			append(", hidden=").append(current.showable && pauseTimer.isHidden(XclipsenMotion.now(), hideFadeMillis(config)))
			append(", cover=").append(coverState)
			append(", coverError=").append(coverError ?: "none")
			append(", error=").append(current.error ?: "none")
			current.warning?.let { append(", warning=").append(it) }
		}
	}

	/** Title and artists for the status line: one line, short, without `=` so the status formatter keeps it whole. */
	private fun statusText(value: String): String =
		NowPlayingParser.sanitizeText(value, STATUS_TEXT_LENGTH).replace('=', ':').ifEmpty { "(untitled)" }
}
