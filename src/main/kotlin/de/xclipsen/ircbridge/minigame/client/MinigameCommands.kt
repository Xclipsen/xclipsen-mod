package de.xclipsen.ircbridge.minigame.client

import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import java.util.Locale
import java.util.concurrent.CompletableFuture

/**
 * `/xclipsen game …` (docs/minigames.md, section 6). Arguments are single words that are validated and
 * length-checked here before anything reaches the controller or the network.
 */
class MinigameCommands(private val controller: MinigameController) {
	/** The online match the last `leave` warning named (client thread only). */
	private var warnedMatchId: String? = null

	fun build():LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommands.literal("game")
			.executes { context -> open(context, null) }
			.then(
				ClientCommands.literal("invite").then(
					ClientCommands.argument(PLAYER, StringArgumentType.word())
						.suggests { _, builder -> suggestPlayers(builder) }
						.then(
							ClientCommands.argument(GAME_ID, StringArgumentType.word())
								.suggests { _, builder -> suggest(builder, MinigameCatalog.versusGames.map { it.id }) }
								.executes(::invite),
						),
				),
			)
			.then(inviteResponse("accept", accept = true))
			.then(inviteResponse("deny", accept = false))
			.then(
				ClientCommands.literal("join").then(
					ClientCommands.argument(CODE, StringArgumentType.word()).executes(::join),
				),
			)
			.then(
				ClientCommands.literal("leave")
					.executes { context -> leave(context, confirmed = false) }
					.then(ClientCommands.literal("confirm").executes { context -> leave(context, confirmed = true) }),
			)
			.then(
				ClientCommands.literal("stats")
					.executes { context -> stats(context, null) }
					.then(
						ClientCommands.argument(PLAYER, StringArgumentType.word())
							.suggests { _, builder -> suggest(builder, controller.recentOpponents()) }
							.executes { context -> stats(context, StringArgumentType.getString(context, PLAYER)) },
					),
			)
			.then(
				ClientCommands.argument(GAME_ID, StringArgumentType.word())
					.suggests { _, builder -> suggest(builder, MinigameCatalog.all.map { it.id }) }
					.executes { context -> open(context, StringArgumentType.getString(context, GAME_ID)) },
			)

	private fun inviteResponse(name: String, accept: Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommands.literal(name).then(
			ClientCommands.argument(INVITE_ID, StringArgumentType.word())
				.suggests { _, builder -> suggest(builder, controller.incomingInvites().map { it.inviteId }) }
				.executes { context -> respond(context, accept) },
		)

	private fun open(context: CommandContext<FabricClientCommandSource>, rawGameId: String?): Int {
		val gameId = rawGameId?.let { MinigameController.normalizeGameId(it) ?: return error(context, "Unknown game: ${clip(it)}.") }
		val problem = controller.openFromCommand(gameId) ?: return 1
		return error(context, problem)
	}

	private fun invite(context: CommandContext<FabricClientCommandSource>): Int {
		val target = StringArgumentType.getString(context, PLAYER)
		val gameId = MinigameController.normalizeGameId(StringArgumentType.getString(context, GAME_ID))
		if (!MinigameProtocol.INVITABLE_NAME.matches(target)) return error(context, "Player names have 3-16 letters, digits or underscores.")
		if (gameId == null || MinigameCatalog.versus(gameId) == null) return error(context, "Unknown game. Versus games: ${MinigameCatalog.versusGames.joinToString { it.id }.ifEmpty { "none" }}.")
		controller.invite(target, gameId) { result ->
			when (result) {
				is CallResult.Success -> feedback("Invited ${result.value.to.name} to ${MinigameCatalog.displayName(gameId)}. The invite expires in 60 seconds.")
				is CallResult.Failure -> feedback(result.message, error = true)
			}
		}
		return 1
	}

	private fun respond(context: CommandContext<FabricClientCommandSource>, accept: Boolean): Int {
		val inviteId = StringArgumentType.getString(context, INVITE_ID)
		if (!MinigameProtocol.isIdentifier(inviteId)) return error(context, "Invite ids have up to 128 letters, digits, '-' or '_'.")
		val invite = controller.incomingInvites().firstOrNull { it.inviteId == inviteId } ?: return error(context, "No pending invite has that id.")
		val callback: (CallResult<Unit>) -> Unit = { result ->
			when (result) {
				is CallResult.Success -> if (!accept) feedback("Declined the invite from ${invite.from.name}.")
				is CallResult.Failure -> feedback(result.message, error = true)
			}
		}
		if (accept) controller.acceptInvite(inviteId, callback) else controller.denyInvite(inviteId, callback)
		return 1
	}

	private fun join(context: CommandContext<FabricClientCommandSource>): Int {
		val raw = StringArgumentType.getString(context, CODE)
		if (MinigameProtocol.normalizeLobbyCode(raw) == null) return error(context, "Lobby codes have 6 letters or digits, e.g. K7QF2M.")
		controller.joinLobby(raw) { result ->
			if (result is CallResult.Failure) feedback(result.message, error = true)
		}
		return 1
	}

	/**
	 * Resigning an online match is a loss that cannot be undone, so without `confirm` it only warns (like the
	 * match screen's two-click resign). A computer match is resigned at once. The result is reported once known.
	 * A `confirm` (or its chat button) after a warning only resigns the match that warning named: once that one is
	 * over it resigns nothing, and for another online match it warns again.
	 */
	private fun leave(context: CommandContext<FabricClientCommandSource>, confirmed: Boolean): Int {
		val online = controller.onlineMatch?.snapshot?.takeIf { it.status == MatchStatus.ACTIVE }
		val warned = warnedMatchId
		if (online != null && (!confirmed || (warned != null && warned != online.matchId))) {
			warnedMatchId = online.matchId
			val opponent = online.opponent?.name?.takeIf { it.isNotBlank() } ?: "your opponent"
			context.source.sendFeedback(
				Component.literal("This resigns your online ${MinigameCatalog.displayName(online.gameId)} match against $opponent, so you lose it. ")
					.append(
						Component.literal("[Resign]").withStyle { style ->
							style.withColor(ChatFormatting.RED)
								.withClickEvent(ClickEvent.RunCommand(LEAVE_CONFIRM_COMMAND))
								.withHoverEvent(HoverEvent.ShowText(Component.literal("Resign the match")))
						},
					)
					.append(Component.literal(" or run $LEAVE_CONFIRM_COMMAND.")),
			)
			return 1
		}
		warnedMatchId = null
		// The warned match ended meanwhile: a computer game that still runs must not be resigned in its place.
		if (confirmed && online == null && warned != null) return error(context, "That online match is already over; nothing was resigned.")
		val problem = controller.leaveMatch { result ->
			when (result) {
				is CallResult.Success -> feedback("You resigned the match.")
				is CallResult.Failure -> feedback("Could not resign: ${result.message}", error = true)
			}
		} ?: return 1
		return error(context, problem)
	}

	private fun stats(context: CommandContext<FabricClientCommandSource>, playerName: String?): Int {
		if (playerName != null && !MinigameProtocol.INVITABLE_NAME.matches(playerName)) return error(context, "Player names have 3-16 letters, digits or underscores.")
		// Known problems (online play off, account not linked) end the command here, before "Fetching…" promises a result.
		controller.onlineProblem()?.let { return error(context, it) }
		context.source.sendFeedback(Component.literal("Fetching minigame stats…"))
		controller.fetchStats(playerName) { result ->
			when (result) {
				is CallResult.Success -> statsLines(result.value).forEach { feedback(it) }
				is CallResult.Failure -> feedback(result.message, error = true)
			}
		}
		return 1
	}

	private fun statsLines(stats: PlayerStats): List<String> {
		val played = stats.games.filterValues { it.played > 0 }
		// The backend keeps rated matches only (not e.g. an aborted game or one against a web guest).
		if (played.isEmpty()) return listOf("${stats.playerName} has no rated online matches yet.")
		return listOf("Online stats of ${stats.playerName}:") + played.entries
			.sortedByDescending { it.value.played }
			.map { (gameId, line) ->
				"  ${MinigameCatalog.displayName(gameId)}: ${line.wins}W ${line.losses}L ${line.draws}D · rating ${line.rating} · best streak ${line.bestStreak}"
			}
	}

	private fun suggestPlayers(builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
		val own = controller.ownName()
		val prefix = builder.remainingLowerCase
		// Filter by the typed prefix before capping, so a matching name is never cut off by unrelated tab entries.
		val tabNames = Minecraft.getInstance().connection?.onlinePlayers.orEmpty().asSequence()
			.map { it.profile.name() }
			.filter { MinigameProtocol.INVITABLE_NAME.matches(it) && !it.equals(own, ignoreCase = true) }
			.filter { it.lowercase(Locale.ROOT).startsWith(prefix) }
			.sortedBy { it.lowercase(Locale.ROOT) }
			.take(MAX_TAB_SUGGESTIONS)
			.toList()
		return suggest(builder, controller.recentOpponents() + tabNames)
	}

	private fun suggest(builder: SuggestionsBuilder, values: Iterable<String>): CompletableFuture<Suggestions> {
		val prefix = builder.remainingLowerCase
		values.asSequence()
			.distinctBy { it.lowercase(Locale.ROOT) }
			.filter { it.lowercase(Locale.ROOT).startsWith(prefix) }
			.forEach(builder::suggest)
		return builder.buildFuture()
	}

	private fun error(context: CommandContext<FabricClientCommandSource>, message: String): Int {
		context.source.sendError(Component.literal(message))
		return 0
	}

	/** Async results: the command source may be gone, so they go to chat directly. */
	private fun feedback(message: String, error: Boolean = false) {
		val text = Component.literal(message)
		Minecraft.getInstance().player?.sendSystemMessage(if (error) text.withStyle(ChatFormatting.RED) else text)
	}

	private fun clip(value: String): String = MinigameProtocol.sanitizeText(value, MAX_ECHO_LENGTH)

	private companion object {
		const val PLAYER = "player"
		const val GAME_ID = "gameId"
		const val INVITE_ID = "inviteId"
		const val CODE = "code"
		const val MAX_TAB_SUGGESTIONS = 80
		const val MAX_ECHO_LENGTH = 32
		const val LEAVE_CONFIRM_COMMAND = "/xclipsen game leave confirm"
	}
}
