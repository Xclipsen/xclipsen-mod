package de.xclipsen.ircbridge

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The core's side of the Xclipsen Loader (loader/, docs/loader-plan.md): the start result the loader publishes in
 * Fabric's ObjectShare, the chat notice about it, and the loader settings in `config/Xclipsen/loader.json`
 * (release channel and updates on/off) that the loader reads on the next start.
 */
object LoaderBridge {
	enum class Channel(val id: String, val label: String) {
		STABLE("stable", "Stable"),
		DEV("dev", "Dev"),
		PRIVAT("privat", "Privat"),
		;

		fun next(): Channel = entries[(ordinal + 1) % entries.size]

		companion object {
			fun fromId(id: String?): Channel = entries.firstOrNull { it.id == id } ?: STABLE
		}
	}

	private const val STATUS_KEY = "xclipsen_loader:status"
	private val logger = LoggerFactory.getLogger("xclipsen_mod")
	private val gson = GsonBuilder().setPrettyPrinting().create()
	private val settingsPath: Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("loader.json")

	/** The loader's own state file (`LoaderFiles.stateFile`), only read here. */
	private val loaderStatePath: Path =
		FabricLoader.getInstance().gameDir.resolve(".xclipsen").resolve("loader").resolve("state.json")

	@Volatile
	private var noticeShown = false

	/** True when this core was started by the loader (not from mods/ or a dev run). */
	val isLoaded: Boolean get() = status() != null

	/**
	 * True when the loader got its core from the privat channel. The backend serves that channel only to allowlisted
	 * accounts, but anyone can select it, so this looks at what was downloaded, not at the setting. Read once.
	 */
	val hasPrivateBuild: Boolean by lazy {
		isLoaded && LoaderState.channel(readText(loaderStatePath)) == Channel.PRIVAT
	}

	private fun status(): Map<*, *>? = FabricLoader.getInstance().objectShare.get(STATUS_KEY) as? Map<*, *>

	private fun statusString(key: String): String? = status()?.get(key) as? String

	fun coreVersion(): String = FabricLoader.getInstance().getModContainer("xclipsen_mod_core")
		.map { it.metadata.version.friendlyString }
		.orElse("?")

	/** The channel last read from or written to loader.json; only this core writes it while the game runs. */
	@Volatile
	private var cachedChannel: Channel? = null

	/** Channel stored in loader.json (what the next start uses); the file is read once, so the ClickGUI may call this per frame. */
	fun channel(): Channel = cachedChannel ?: Channel.fromId(readSettings()?.get("channel")?.takeIf { it.isJsonPrimitive }?.asString).also { cachedChannel = it }

	fun setChannel(channel: Channel) {
		cachedChannel = channel
		updateSettings { it.addProperty("channel", channel.id) }
	}

	/** Mirrors the ClickGUI "Check for Updates" toggle into loader.json; the loader then starts only its cache. */
	fun setUpdatesEnabled(enabled: Boolean) {
		val current = readSettings()?.get("updates")?.takeIf { it.isJsonPrimitive }?.asBoolean
		if (current != enabled) updateSettings { it.addProperty("updates", enabled) }
	}

	/** Title of the loader status (`/xclipsen dev loader status`): the channel the running core came from. */
	fun statusTitle(): String {
		if (statusString("loaderVersion") == null) return "Core (without loader)"
		val running = statusString("effectiveChannel") ?: statusString("channel") ?: "?"
		val next = channel().id
		return if (statusString("channel") != next) "Core · channel $running → $next next start" else "Core · channel $running"
	}

	/** Value of the loader status: the running core version and a build waiting for the next start. */
	fun statusLine(): String = coreVersion() + statusString("pendingVersion")?.let { " → $it next start" }.orEmpty()

	fun onTick(client: Minecraft) {
		if (noticeShown || client.player == null) return
		noticeShown = true
		val status = status() ?: return
		val prefix = Component.literal("[Xclipsen] ").withStyle(ChatFormatting.AQUA)
		(status["previousVersion"] as? String)?.let { previous ->
			val note = (status["note"] as? String)?.let { " – $it" }.orEmpty()
			client.player?.sendSystemMessage(
				prefix.copy().append(
					Component.literal("Updated to ${coreVersion()} (was $previous, channel ${status["effectiveChannel"] ?: status["channel"]})$note")
						.withStyle(ChatFormatting.WHITE),
				),
			)
		}
		(status["message"] as? String)?.let { message ->
			client.player?.sendSystemMessage(prefix.copy().append(Component.literal(message).withStyle(ChatFormatting.YELLOW)))
		}
	}

	private fun readText(path: Path): String? = try {
		if (Files.isRegularFile(path)) Files.readString(path) else null
	} catch (exception: Exception) {
		logger.warn("Failed to read {}", path, exception)
		null
	}

	private fun readSettings(): JsonObject? = try {
		if (Files.isRegularFile(settingsPath)) {
			Files.newBufferedReader(settingsPath).use { gson.fromJson(it, JsonObject::class.java) }
		} else {
			null
		}
	} catch (exception: Exception) {
		logger.warn("Failed to read {}", settingsPath, exception)
		null
	}

	@Synchronized
	private fun updateSettings(change: (JsonObject) -> Unit) {
		val settings = readSettings() ?: JsonObject().apply {
			addProperty("channel", Channel.STABLE.id)
			addProperty("updates", true)
		}
		change(settings)
		try {
			Files.createDirectories(settingsPath.parent)
			val temporary = settingsPath.resolveSibling("${settingsPath.fileName}.tmp")
			Files.writeString(temporary, gson.toJson(settings))
			try {
				Files.move(temporary, settingsPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, settingsPath, StandardCopyOption.REPLACE_EXISTING)
			}
		} catch (exception: Exception) {
			logger.warn("Failed to write {}", settingsPath, exception)
		}
	}
}

/** Reads the loader's `state.json` (pure, unit-tested). */
internal object LoaderState {
	/** The channel the cached core was downloaded from, or null when unknown. */
	fun channel(json: String?): LoaderBridge.Channel? {
		if (json.isNullOrBlank()) return null
		val id = try {
			JsonParser.parseString(json).asJsonObject.get("channel")?.takeIf { it.isJsonPrimitive }?.asString
		} catch (_: RuntimeException) {
			null
		}
		return LoaderBridge.Channel.entries.firstOrNull { it.id == id }
	}
}
