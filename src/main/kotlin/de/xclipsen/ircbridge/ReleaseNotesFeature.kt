package de.xclipsen.ircbridge

import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.TextColor
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files

/**
 * Posts the running core version's release notes ([ReleaseNotes]) in chat: once per connection, a few seconds after the
 * player first reaches Hypixel SkyBlock (System › Status › Release Notes on Join), and on `/xclipsen changelog`.
 * Leaving SkyBlock for a lobby does not post it again; a reconnect does.
 */
object ReleaseNotesFeature {
	private const val CORE_MOD_ID = "xclipsen_mod_core"
	/** Lets Hypixel's own join lines pass first, so the block ends up at the bottom of the chat. */
	private const val JOIN_DELAY_TICKS = 60
	/** Strikethrough spaces on each side of the header line; the closing bar spans the whole header line. */
	private const val HEADER_BAR_SPACES = 6
	private const val MAX_FILE_BYTES = 65_536L
	private val logger = LoggerFactory.getLogger("xclipsen_mod")

	@Volatile
	private var notes: ReleaseNotes.Notes = ReleaseNotes.Notes.EMPTY
	private var shownThisConnection = false
	private var skyBlockTicks = 0

	fun init() {
		notes = load()
	}

	fun onTick(client: Minecraft) {
		if (shownThisConnection) return
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config?.releaseNotesOnJoinEnabled != true || client.player == null || !LocationTracker.isOnHypixelSkyBlock) {
			skyBlockTicks = 0
			return
		}
		if (++skyBlockTicks < JOIN_DELAY_TICKS) return
		shownThisConnection = true
		chatMessage(config.uiAccentColor)?.let { client.player?.sendSystemMessage(it) }
	}

	/** An island warp only restarts the delay; the block comes again on the next connection. */
	fun onWorldChange() {
		skyBlockTicks = 0
	}

	fun onDisconnect() {
		skyBlockTicks = 0
		shownThisConnection = false
	}

	fun showChangelog(context: CommandContext<FabricClientCommandSource>): Int {
		val message = chatMessage(XclipsenIrcBridgeClient.instance?.config()?.uiAccentColor)
		if (message == null) {
			context.source.sendFeedback(Component.literal("No release notes for Xclipsen Mod ${LoaderBridge.coreVersion()}.").withStyle(ChatFormatting.GRAY))
			return 0
		}
		context.source.sendFeedback(message)
		return 1
	}

	fun statusLine(): String {
		val version = LoaderBridge.coreVersion()
		val section = ReleaseNotes.sectionFor(notes, version)
		val config = XclipsenIrcBridgeClient.instance?.config()
		return "version=$version, section=${section?.title ?: "none"}, entries=${section?.entries?.size ?: 0}, " +
			"sections=${notes.sections.size}, errors=${notes.errors.size}, onJoin=${config?.releaseNotesOnJoinEnabled == true}, " +
			"shown=$shownThisConnection, skyblock=${LocationTracker.isOnHypixelSkyBlock}, waitTicks=$skyBlockTicks"
	}

	/** The chat block for the running version, in the configured accent; null when the version has no notes. */
	fun chatMessage(accentHex: String?): Component? {
		val version = LoaderBridge.coreVersion()
		val section = ReleaseNotes.sectionFor(notes, version) ?: return null
		val palette = XclipsenUiTokens.accentPalette(accentHex)
		val accent = TextColor.fromRgb(palette.rgb)
		val moduleColor = TextColor.fromRgb(palette.hover and 0xFFFFFF)
		fun bar(spaces: Int) = Component.literal(" ".repeat(spaces)).withStyle { it.withColor(accent).withStrikethrough(true) }
		// The children carry their own styles; the empty root only holds the hover, so nothing inherits the bold name.
		val header = Component.empty()
			.append(Component.literal("Xclipsen").withStyle { it.withColor(accent).withBold(true) })
			.append(Component.literal(" " + ReleaseNotes.headline(notes, version, section)).withStyle(ChatFormatting.WHITE))
			.append(Component.literal(if (ReleaseNotes.isDevBuild(version)) " (dev build)" else "").withStyle(ChatFormatting.GRAY))
			.withStyle { style ->
				style.withHoverEvent(
					HoverEvent.ShowText(
						Component.literal("Shown once per connection when you join SkyBlock;\n/xclipsen changelog shows it again. Turn it off in System › Status.")
							.withStyle(ChatFormatting.GRAY),
					),
				)
			}
		// The header sits inside the opening bar, so the whole block fits the open chat; the closing bar is as wide.
		val headerLine = Component.empty().append(bar(HEADER_BAR_SPACES)).append(" ").append(header).append(" ").append(bar(HEADER_BAR_SPACES))
		val font = Minecraft.getInstance().font
		val closingSpaces = (font.width(headerLine) + font.width(" ") - 1) / font.width(" ").coerceAtLeast(1)
		val message = Component.empty().append(headerLine)
		section.entries.forEach { entry -> message.append("\n").append(entryLine(entry, moduleColor)) }
		return message.append("\n").append(bar(closingSpaces))
	}

	private fun entryLine(entry: ReleaseNotes.Entry, moduleColor: TextColor): MutableComponent {
		val line = Component.literal(entry.kind.label).withStyle(kindColor(entry.kind))
		entry.module?.let { module -> line.append(Component.literal(" $module").withStyle { it.withColor(moduleColor) }) }
		return line.append(Component.literal(": ").withStyle(ChatFormatting.DARK_GRAY))
			.append(Component.literal(entry.text).withStyle(ChatFormatting.WHITE))
	}

	private fun kindColor(kind: ReleaseNotes.Kind): ChatFormatting = when (kind) {
		ReleaseNotes.Kind.NEW -> ChatFormatting.GREEN
		ReleaseNotes.Kind.CHANGE -> ChatFormatting.AQUA
		ReleaseNotes.Kind.FIX -> ChatFormatting.GOLD
		ReleaseNotes.Kind.REMOVED -> ChatFormatting.RED
	}

	private fun load(): ReleaseNotes.Notes {
		val path = FabricLoader.getInstance().getModContainer(CORE_MOD_ID)
			.flatMap { it.findPath(ReleaseNotes.RESOURCE_PATH) }
			.orElse(null)
		if (path == null) {
			logger.warn("Release notes {} are missing from the core JAR", ReleaseNotes.RESOURCE_PATH)
			return ReleaseNotes.Notes.EMPTY
		}
		return try {
			if (Files.size(path) > MAX_FILE_BYTES) {
				logger.warn("Release notes {} are larger than {} bytes; skipped", ReleaseNotes.RESOURCE_PATH, MAX_FILE_BYTES)
				return ReleaseNotes.Notes.EMPTY
			}
			ReleaseNotes.parse(Files.readString(path)).also { parsed ->
				parsed.errors.forEach { logger.warn("Release notes: {}", it) }
			}
		} catch (exception: IOException) {
			logger.warn("Failed to read the release notes {}", ReleaseNotes.RESOURCE_PATH, exception)
			ReleaseNotes.Notes.EMPTY
		}
	}
}
