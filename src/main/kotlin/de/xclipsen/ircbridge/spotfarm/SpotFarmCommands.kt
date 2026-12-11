package de.xclipsen.ircbridge.spotfarm

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.DevStatusFormatter
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.loot.LootScope
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import java.util.Locale
import java.util.concurrent.CompletableFuture

/**
 * `/xclipsen spotfarm ...` and `/xclipsen dev spotfarm status` (Brigadier, on the existing `/xclipsen` tree). Edits
 * work on a config copy that is saved and applied as a whole, so a failed save changes nothing.
 */
object SpotFarmCommands {
	private const val MAX_NAME_ARGUMENT = 48
	private const val STATUS_CANDIDATES = 12
	private const val NO_STATS_SPOT = "No farm spot here: go to the spot's island or select it with /xclipsen spotfarm spot select <name>."

	fun command(): LiteralArgumentBuilder<FabricClientCommandSource> = ClientCommandManager.literal("spotfarm")
		.then(ClientCommandManager.literal("start").executes(::start))
		.then(ClientCommandManager.literal("stop").executes(::stop))
		.then(ClientCommandManager.literal("pos1").executes { corner(it, 1) })
		.then(ClientCommandManager.literal("pos2").executes { corner(it, 2) })
		.then(
			ClientCommandManager.literal("spot")
				.executes(::spotInfo)
				.then(ClientCommandManager.literal("list").executes(::spotList))
				.then(ClientCommandManager.literal("select").then(spotArgument().executes(::spotSelect)))
				.then(ClientCommandManager.literal("new").then(ClientCommandManager.argument("name", StringArgumentType.greedyString()).executes(::spotNew)))
				.then(
					ClientCommandManager.literal("delete").then(
						spotArgument()
							.executes(::spotDeleteWarning)
							.then(ClientCommandManager.literal("confirm").executes(::spotDelete)),
					),
				),
		)
		.then(
			ClientCommandManager.literal("editspot").then(spotArgument().then(boxArgument().executes(::editSpot))),
		)
		.then(
			ClientCommandManager.literal("box")
				.then(ClientCommandManager.literal("add").executes(::boxAdd))
				.then(ClientCommandManager.literal("select").then(boxArgument().executes { box(it, remove = false) }))
				.then(ClientCommandManager.literal("remove").then(boxArgument().executes { box(it, remove = true) })),
		)
		.then(
			ClientCommandManager.literal("preset")
				.then(ClientCommandManager.literal(SpotFarmPresets.Preset.GRAVEYARD.id).executes { preset(it, SpotFarmPresets.Preset.GRAVEYARD) })
				.then(ClientCommandManager.literal(SpotFarmPresets.Preset.CRYPT.id).executes { preset(it, SpotFarmPresets.Preset.CRYPT) }),
		)
		.then(
			ClientCommandManager.literal("stats").then(
				ClientCommandManager.literal("reset")
					.then(ClientCommandManager.literal("session").executes(::statsResetSession))
					.then(
						ClientCommandManager.literal("spot")
							.executes { statsResetWarning(it, lifetime = false) }
							.then(ClientCommandManager.literal("confirm").executes { statsReset(it, lifetime = false) }),
					)
					.then(
						ClientCommandManager.literal("lifetime")
							.executes { statsResetWarning(it, lifetime = true) }
							.then(ClientCommandManager.literal("confirm").executes { statsReset(it, lifetime = true) }),
					),
			),
		)

	/**
	 * `/xclipsen dev spotfarm status`: state, target, the fight (one-hit state per rule, the look-ahead chain, pending
	 * hits, the patrol target, path times), the running trip, warp or lobby hop, the failsafe's guards and the scanned
	 * mobs with why they match or not.
	 */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("spotfarm").then(
			ClientCommandManager.literal("status").executes { context ->
				if (!requireDevMode(context)) return@executes 0
				DevStatusFormatter.format("spotfarm", SpotFarmBot.statusLine()).forEach(context.source::sendFeedback)
				DevStatusFormatter.format("spotfarm fight", SpotFarmBot.fightStatusLine()).forEach(context.source::sendFeedback)
				DevStatusFormatter.format("spotfarm trip", SpotFarmTravel.statusLine()).forEach(context.source::sendFeedback)
				DevStatusFormatter.format("spotfarm island", SpotFarmBot.islandStatusLine()).forEach(context.source::sendFeedback)
				DevStatusFormatter.format("spotfarm failsafe", SpotFarmBot.failsafeStatusLine()).forEach(context.source::sendFeedback)
				candidateLines().forEach { context.source.sendFeedback(Component.literal(it)) }
				1
			},
		).then(
			// The Revenant slayer: quest state, own boss with its label stack and ids, minis, weapon measurement, restart.
			ClientCommandManager.literal("slayer").then(
				ClientCommandManager.literal("status").executes { context ->
					if (!requireDevMode(context)) return@executes 0
					DevStatusFormatter.format("spotfarm slayer", SpotFarmBot.slayerStatusLine()).forEach(context.source::sendFeedback)
					1
				},
			),
		)

	private fun start(context: CommandContext<FabricClientCommandSource>): Int {
		if (SpotFarmBot.isRunning) return feedback(context, "Spot Farming is already running. Use /xclipsen spotfarm stop.")
		val reason = SpotFarmBot.start(Minecraft.getInstance()) ?: return 1
		return error(context, "Spot Farming not started: $reason")
	}

	private fun stop(context: CommandContext<FabricClientCommandSource>): Int {
		if (!SpotFarmBot.isRunning) return feedback(context, "Spot Farming is not running.")
		SpotFarmBot.stop("stopped by command", BotStopCause.USER)
		return 1
	}

	private fun corner(context: CommandContext<FabricClientCommandSource>, corner: Int): Int {
		val island = island(context) ?: return 0
		val pos = SpotFarmSpotEditor.cornerBlock(Minecraft.getInstance()) ?: return error(context, "Not in a world.")
		return edit(context) { SpotFarmSpotEditor.setCorner(it, island, corner, pos) }
	}

	private fun spotInfo(context: CommandContext<FabricClientCommandSource>): Int {
		val config = config() ?: return 0
		val island = LocationTracker.currentIsland
		val spot = SpotFarmOptions.spotFor(config, island) ?: return feedback(
			context, "No active spot on this island. Create one with /xclipsen spotfarm spot new <name> or set corners with pos1/pos2.",
		)
		return feedback(context, SpotFarmSpotEditor.describe(spot))
	}

	private fun spotList(context: CommandContext<FabricClientCommandSource>): Int {
		val config = config() ?: return 0
		if (config.spotFarmSpots.isEmpty()) return feedback(context, "No farm spots yet. Create one with /xclipsen spotfarm spot new <name>.")
		config.spotFarmSpots.forEach { spot ->
			val selected = if (spot.id == config.spotFarmSelectedSpotId) " [selected]" else ""
			context.source.sendFeedback(Component.literal("§7- §f${SpotFarmSpotEditor.describe(spot)}$selected"))
		}
		return 1
	}

	private fun spotSelect(context: CommandContext<FabricClientCommandSource>): Int {
		val name = nameArgument(context)
		return edit(context) { config ->
			val spot = SpotFarmSpot.named(config.spotFarmSpots, name) ?: throw SpotFarmSpotEditor.EditError("no spot named $name")
			SpotFarmSpotEditor.selectSpot(config, spot)
		}
	}

	private fun spotNew(context: CommandContext<FabricClientCommandSource>): Int {
		val island = island(context) ?: return 0
		val name = nameArgument(context)
		return edit(context) { config ->
			val spot = SpotFarmSpotEditor.newSpot(config, name, island)
			"created ${spot.name} on ${spot.islandName()} (active); set its first box with /xclipsen spotfarm pos1 and pos2"
		}
	}

	private fun spotDeleteWarning(context: CommandContext<FabricClientCommandSource>): Int {
		val config = config() ?: return 0
		val name = nameArgument(context)
		val spot = SpotFarmSpot.named(config.spotFarmSpots, name) ?: return error(context, "No spot named $name.")
		return feedback(context, "This deletes the spot ${spot.name} with its ${spot.boxes.size} boxes. Run /xclipsen spotfarm spot delete \"${spot.name}\" confirm to do it.")
	}

	private fun spotDelete(context: CommandContext<FabricClientCommandSource>): Int {
		val name = nameArgument(context)
		if (SpotFarmBot.runningSpot()?.name.equals(name, ignoreCase = true)) return error(context, "Stop the bot before deleting the spot it farms.")
		return edit(context) { config ->
			val spot = SpotFarmSpot.named(config.spotFarmSpots, name) ?: throw SpotFarmSpotEditor.EditError("no spot named $name")
			SpotFarmSpotEditor.deleteSpot(config, spot)
		}
	}

	private fun boxAdd(context: CommandContext<FabricClientCommandSource>): Int {
		val island = island(context) ?: return 0
		val pos = Minecraft.getInstance().player?.blockPosition() ?: return error(context, "Not in a world.")
		return edit(context) { SpotFarmSpotEditor.addBox(it, island, pos) }
	}

	private fun box(context: CommandContext<FabricClientCommandSource>, remove: Boolean): Int {
		val island = island(context) ?: return 0
		val index = IntegerArgumentType.getInteger(context, "box") - 1
		return edit(context) { config ->
			val spot = SpotFarmSpot.activeOn(config.spotFarmSpots, island) ?: throw SpotFarmSpotEditor.EditError("no active spot on this island")
			if (remove) SpotFarmSpotEditor.removeBox(spot, index) else SpotFarmSpotEditor.selectBox(spot, index)
		}
	}

	/** The same entry point as the simulation: rules, spot and the module switched on, saved at once. */
	private fun preset(context: CommandContext<FabricClientCommandSource>, preset: SpotFarmPresets.Preset): Int {
		var summary = ""
		val failure = SpotFarmPresets.apply(preset.id) { summary = it }
		return if (failure == null) feedback(context, sentence(summary)) else error(context, sentence(failure))
	}

	private fun sentence(text: String): String = text.replaceFirstChar { it.uppercase(Locale.ROOT) } + "."

	/** The session tally only lives until the client closes: cleared at once. */
	private fun statsResetSession(context: CommandContext<FabricClientCommandSource>): Int {
		SpotFarmStats.reset(LootScope.Session)
		SpotFarmHudElement.invalidate()
		return feedback(context, "Spot Farming session statistics cleared.")
	}

	/** Spot and lifetime tallies are saved per account and cannot be restored: the first call only warns. */
	private fun statsResetWarning(context: CommandContext<FabricClientCommandSource>, lifetime: Boolean): Int {
		if (lifetime) {
			return error(
				context,
				"This deletes the lifetime Spot Farming statistics of this account (kills, coins, drops) and cannot be undone. " +
					"Run /xclipsen spotfarm stats reset lifetime confirm to do it.",
			)
		}
		val spot = statsSpot() ?: return error(context, NO_STATS_SPOT)
		return error(
			context,
			"This deletes all Spot Farming statistics of spot ${spot.name} on this account and cannot be undone. " +
				"Run /xclipsen spotfarm stats reset spot confirm to do it.",
		)
	}

	private fun statsReset(context: CommandContext<FabricClientCommandSource>, lifetime: Boolean): Int {
		if (lifetime) {
			SpotFarmStats.reset(LootScope.Lifetime)
			SpotFarmHudElement.invalidate()
			return feedback(context, "Lifetime Spot Farming statistics deleted.")
		}
		val spot = statsSpot() ?: return error(context, NO_STATS_SPOT)
		val id = LootScope.spotId(spot.id) ?: return error(context, "Spot ${spot.name} has no usable id.")
		SpotFarmStats.reset(LootScope.Spot(id))
		SpotFarmHudElement.invalidate()
		return feedback(context, "Spot Farming statistics of ${spot.name} deleted.")
	}

	/** The spot a spot reset applies to: the running bot's, else the one the bot would farm here. */
	private fun statsSpot(): SpotFarmSpot? {
		SpotFarmBot.runningSpot()?.let { return it }
		val config = config() ?: return null
		return SpotFarmOptions.spotFor(config, LocationTracker.currentIsland)
	}

	/** Runs [change] on a copy of the live config and saves it; the chat line is its result, or the error. */
	private fun edit(context: CommandContext<FabricClientCommandSource>, change: (BridgeConfig) -> String): Int {
		val outcome = SpotFarmSpotEditor.saveLive(change)
		return if (outcome.failed) error(context, sentence(outcome.text)) else feedback(context, sentence(outcome.text))
	}

	/**
	 * `/xclipsen spotfarm editspot <spot> <box>`: picks the corners of a box in freecam (box count + 1 adds one). The
	 * picker closes the chat; its outcome comes back as a chat line. pos1 and pos2 stay the fallback.
	 */
	private fun editSpot(context: CommandContext<FabricClientCommandSource>): Int {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return error(context, "The mod is not initialized.")
		val name = StringArgumentType.getString(context, "name").take(MAX_NAME_ARGUMENT)
		val spot = SpotFarmSpot.named(config.spotFarmSpots, name) ?: return error(context, "No spot named $name.")
		val index = IntegerArgumentType.getInteger(context, "box") - 1
		if (index > spot.boxes.size) {
			return error(context, "${spot.name} has ${spot.boxes.size} boxes: pick 1 to ${spot.boxes.size + 1} (the last adds a box).")
		}
		if (!SpotFarmSpotEditor.onSpotIsland(spot)) return error(context, "Go to ${spot.islandName()} to pick the area of ${spot.name}.")
		if (SpotFarmBot.isRunning) return error(context, "Stop the farm bot before picking an area.")
		val source = context.source
		val opened = SpotFarmSpotEditor.openFreecam(null, spot, index) { text, failed ->
			if (failed) source.sendError(Component.literal(sentence(text))) else source.sendFeedback(Component.literal("§b[Spot Farming] §f${sentence(text)}"))
		}
		return if (opened) 1 else 0
	}

	private fun island(context: CommandContext<FabricClientCommandSource>): IslandType? {
		val island = LocationTracker.currentIsland
		if (island == IslandType.NONE || island == IslandType.UNKNOWN || island == IslandType.ANY) {
			error(context, "Not on a known SkyBlock island; wait a moment after joining.")
			return null
		}
		return island
	}

	private fun spotArgument() = ClientCommandManager.argument("name", StringArgumentType.string()).suggests(::suggestSpots)

	private fun boxArgument() = ClientCommandManager.argument("box", IntegerArgumentType.integer(1, SpotFarmSpot.MAX_BOXES))

	private fun nameArgument(context: CommandContext<FabricClientCommandSource>): String =
		StringArgumentType.getString(context, "name").filterNot(Char::isISOControl).trim().take(MAX_NAME_ARGUMENT)

	private fun suggestSpots(context: CommandContext<FabricClientCommandSource>, builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
		val names = XclipsenIrcBridgeClient.instance?.config()?.spotFarmSpots.orEmpty().map { it.name }
		val typed = builder.remaining.lowercase(Locale.ROOT).trimStart('"')
		names.filter { it.lowercase(Locale.ROOT).startsWith(typed) }
			.forEach { builder.suggest(if (it.any { char -> !StringReaderChars.isAllowedInUnquotedString(char) }) "\"$it\"" else it) }
		return builder.buildFuture()
	}

	/** Up to [STATUS_CANDIDATES] scanned mobs, nearest first, with their rule or why none matches. */
	private fun candidateLines(): List<String> {
		val client = Minecraft.getInstance()
		val player = client.player ?: return listOf("not in a world")
		val level = client.level ?: return listOf("not in a world")
		val config = config() ?: return emptyList()
		if (!SpotFarmBot.isRunning) {
			val area = SpotFarmOptions.spotFor(config, LocationTracker.currentIsland)?.area()
			SpotFarmScanner.tick(level, player, config.spotFarmRules, area, 0L, force = true, aroundPlayer = true)
		}
		val seen = SpotFarmScanner.seen.sortedBy { it.entity.distanceToSqr(player) }.take(STATUS_CANDIDATES)
		if (seen.isEmpty()) return listOf("§7no living entities scanned nearby")
		return seen.map { entry ->
			val distance = String.format(Locale.ROOT, "%.1f", entry.entity.distanceTo(player))
			val where = if (entry.inArea) "in area" else "outside"
			val result = entry.rule?.let { "§amatches ${it.label} (priority ${it.priority})" } ?: "§c${entry.why}"
			"§7- §f${SpotFarmMatcher.displayName(entry.facts)} §7id=${entry.entity.id} ${entry.facts.typeId.substringAfter(':')} " +
				"armor=${entry.facts.armorIds.joinToString(",") { it.substringAfter(':') }.ifEmpty { "none" }} d=$distance $where: $result"
		}
	}

	private fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	private fun feedback(context: CommandContext<FabricClientCommandSource>, text: String): Int {
		context.source.sendFeedback(Component.literal("§b[Spot Farming] §f$text"))
		return 1
	}

	private fun error(context: CommandContext<FabricClientCommandSource>, text: String): Int {
		context.source.sendError(Component.literal(text))
		return 0
	}

	/** Brigadier's unquoted-string characters (so names with spaces are suggested quoted). */
	private object StringReaderChars {
		fun isAllowedInUnquotedString(char: Char): Boolean = com.mojang.brigadier.StringReader.isAllowedInUnquotedString(char)
	}
}
