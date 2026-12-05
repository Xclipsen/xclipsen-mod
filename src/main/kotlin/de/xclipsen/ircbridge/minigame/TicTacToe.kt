package de.xclipsen.ircbridge.minigame

import net.minecraft.world.item.Items
import net.minecraft.network.chat.Component
import java.util.UUID
import kotlin.random.Random
import net.minecraft.world.item.DyeColor

object TicTacToeMinigame : Minigame {
	override val id: String = "tictactoe"
	override val displayName: String = "Tic-Tac-Toe"
	override val icon = Items.IRON_SWORD
	override val description: List<String> = listOf("Get three marks in a row.", "Play against AI or another player.")
	override val supportedModes: Set<GameType> = setOf(GameType.AI, GameType.MULTIPLAYER)

	override fun openModeMenu(parent: net.minecraft.client.gui.screens.Screen, controller: MinigameController) {
		controller.client().gui.setScreen(GameModeSelectionScreen(parent, controller, this))
	}

	override fun startAiGame(controller: MinigameController) {
		controller.startAiTicTacToe()
	}

	override fun startMultiplayerGame(controller: MinigameController, targetUsername: String) {
		controller.invite(targetUsername, id)
	}
}

class TicTacToeBoard {
	val cells: MutableList<String> = MutableList(9) { "" }

	fun reset() {
		cells.indices.forEach { cells[it] = "" }
	}

	fun winningCombination(): List<Int> =
		WINNING_COMBINATIONS.firstOrNull { (a, b, c) -> cells[a].isNotBlank() && cells[a] == cells[b] && cells[a] == cells[c] }.orEmpty()

	fun isDraw(): Boolean = cells.all(String::isNotBlank) && winningCombination().isEmpty()

	companion object {
		val WINNING_COMBINATIONS = listOf(
			listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8),
			listOf(0, 3, 6), listOf(1, 4, 7), listOf(2, 5, 8),
			listOf(0, 4, 8), listOf(2, 4, 6),
		)
	}
}

object TicTacToeAI {
	fun chooseMove(board: List<String>): Int? {
		val free = board.indices.filter { board[it].isBlank() }
		return winningMove(board, "O")
			?: winningMove(board, "X")
			?: 4.takeIf(free::contains)
			?: listOf(0, 2, 6, 8).filter(free::contains).randomOrNull()
			?: free.randomOrNull(Random.Default)
	}

	private fun winningMove(board: List<String>, symbol: String): Int? {
		for (field in board.indices.filter { board[it].isBlank() }) {
			val candidate = board.toMutableList().apply { this[field] = symbol }
			if (TicTacToeBoard.WINNING_COMBINATIONS.any { (a, b, c) -> candidate[a] == symbol && candidate[b] == symbol && candidate[c] == symbol }) {
				return field
			}
		}
		return null
	}
}

class TicTacToeMatchController private constructor(
	val owner: MinigameController,
	val mode: GameType,
) {
	private val localBoard = TicTacToeBoard()
	var multiplayerMatch: MinigameMatch? = null
		private set
	var pendingMove: PendingMove? = null
		private set
	var leaveRequested: Boolean = false
		private set
	var aiThinkingUntil: Long = 0L
		private set
	var localWinner: String? = null
		private set
	var localDraw: Boolean = false
		private set

	val board: List<String>
		get() {
			val confirmedBoard = multiplayerMatch?.state?.board ?: return localBoard.cells
			val pending = pendingMove ?: return confirmedBoard
			return confirmedBoard.toMutableList().apply {
				if (pending.fieldIndex in indices && this[pending.fieldIndex].isBlank()) {
					this[pending.fieldIndex] = localSymbol()
				}
			}
		}
	val winningCombination: List<Int>
		get() = multiplayerMatch?.state?.winningCombination ?: localBoard.winningCombination()
	val finished: Boolean
		get() = if (mode == GameType.MULTIPLAYER) multiplayerMatch?.status?.let { it != "ACTIVE" } ?: false else localWinner != null || localDraw

	fun updateMatch(match: MinigameMatch) {
		val current = multiplayerMatch
		if (current != null && (current.matchId != match.matchId || match.revision < current.revision)) return
		multiplayerMatch = match
		val pending = pendingMove
		if (pending != null && (
				match.acceptedRequestId == pending.requestId ||
					match.status != "ACTIVE"
				)
		) {
			pendingMove = null
		}
	}

	fun clickField(index: Int) {
		if (!canClickField(index)) return
		if (mode == GameType.MULTIPLAYER) {
			val match = multiplayerMatch ?: return
			val pending = PendingMove(index, UUID.randomUUID().toString(), match.revision)
			pendingMove = pending
			owner.submitMove(match.matchId, index, pending.requestId, pending.expectedRevision)
			return
		}
		localBoard.cells[index] = "X"
		evaluateLocal()
		if (!finished) aiThinkingUntil = System.currentTimeMillis() + 450L
	}

	fun canClickField(index: Int): Boolean {
		if (index !in 0..8 || finished || leaveRequested || board[index].isNotBlank()) return false
		if (mode == GameType.AI) return aiThinkingUntil == 0L
		val match = multiplayerMatch ?: return false
		return pendingMove == null && match.status == "ACTIVE" && match.state.currentTurnUuid == owner.localUuid()
	}

	fun rejectPendingMove(requestId: String, authoritativeMatch: MinigameMatch?): Boolean {
		val matchesPending = pendingMove?.requestId == requestId
		if (authoritativeMatch != null) updateMatch(authoritativeMatch)
		if (matchesPending) pendingMove = null
		return matchesPending
	}

	fun tick() {
		if (mode != GameType.AI || aiThinkingUntil == 0L || System.currentTimeMillis() < aiThinkingUntil || finished) return
		aiThinkingUntil = 0L
		TicTacToeAI.chooseMove(localBoard.cells)?.let { localBoard.cells[it] = "O" }
		evaluateLocal()
	}

	fun rematch() {
		if (mode == GameType.AI) {
			localBoard.reset()
			localWinner = null
			localDraw = false
			aiThinkingUntil = 0L
		} else {
			multiplayerMatch?.let { owner.requestRematch(it.matchId) }
		}
	}

	fun hasRequestedRematch(): Boolean =
		mode == GameType.MULTIPLAYER && owner.localUuid() in (multiplayerMatch?.state?.rematchVotes ?: emptyList())

	fun opponentRequestedRematch(): Boolean {
		val match = multiplayerMatch ?: return false
		if (mode != GameType.MULTIPLAYER || hasRequestedRematch()) return false
		val opponentUuid = if (match.playerOneUuid == owner.localUuid()) match.playerTwoUuid else match.playerOneUuid
		return opponentUuid in match.state.rematchVotes
	}

	fun leave() {
		if (finished) {
			owner.clearActiveGame()
			owner.openMainMenu()
			return
		}
		if (mode == GameType.MULTIPLAYER) {
			if (leaveRequested) return
			leaveRequested = true
			multiplayerMatch?.let { owner.leaveMatch(it.matchId) }
		} else {
			owner.clearActiveGame()
			owner.openMainMenu()
		}
	}

	fun onLeaveFailed() {
		leaveRequested = false
	}

	fun visualState(): TicTacToeVisualState {
		if (mode == GameType.AI) {
			return when {
				localWinner == "X" -> TicTacToeVisualState.won()
				localWinner == "O" -> TicTacToeVisualState.lost()
				localDraw -> TicTacToeVisualState.draw()
				aiThinkingUntil > 0L -> TicTacToeVisualState.aiTurn()
				else -> TicTacToeVisualState.localTurn()
			}
		}
		val match = multiplayerMatch ?: return TicTacToeVisualState.waiting("Connecting...")
		return when {
			match.state.winnerUuid == owner.localUuid() -> TicTacToeVisualState.won()
			match.state.winnerUuid != null -> TicTacToeVisualState.lost()
			match.state.isDraw -> TicTacToeVisualState.draw()
			match.status == "CANCELLED" -> TicTacToeVisualState.waiting("Match cancelled")
			pendingMove != null -> TicTacToeVisualState.pending()
			match.state.currentTurnUuid == owner.localUuid() -> TicTacToeVisualState.localTurn()
			else -> TicTacToeVisualState.opponentTurn(opponentUsername(match))
		}
	}

	private fun localSymbol(): String {
		val match = multiplayerMatch ?: return ""
		return if (match.state.playerXUuid == owner.localUuid()) "X" else "O"
	}

	private fun opponentUsername(match: MinigameMatch): String =
		if (match.playerOneUuid == owner.localUuid()) match.playerTwoUsername else match.playerOneUsername

	private fun evaluateLocal() {
		val winning = localBoard.winningCombination()
		if (winning.isNotEmpty()) {
			localWinner = localBoard.cells[winning.first()]
		} else if (localBoard.isDraw()) {
			localDraw = true
		}
	}

	companion object {
		fun ai(owner: MinigameController): TicTacToeMatchController = TicTacToeMatchController(owner, GameType.AI)
		fun multiplayer(owner: MinigameController, match: MinigameMatch): TicTacToeMatchController =
			TicTacToeMatchController(owner, GameType.MULTIPLAYER).apply { updateMatch(match) }
	}
}

data class TicTacToeVisualState(
	val backgroundItem: net.minecraft.world.item.Item,
	val backgroundName: String,
	val statusItem: net.minecraft.world.item.Item,
	val statusName: String,
	val statusLore: List<String>,
) {
	companion object {
		fun localTurn() = TicTacToeVisualState(
			Items.STAINED_GLASS_PANE.pick(DyeColor.LIME),
			"Your turn",
			Items.DYE.pick(DyeColor.LIME),
			"Your turn",
			listOf("Choose an empty field."),
		)

		fun opponentTurn(username: String) = TicTacToeVisualState(
			Items.STAINED_GLASS_PANE.pick(DyeColor.RED),
			"$username's turn",
			Items.DYE.pick(DyeColor.RED),
			"$username's turn",
			listOf("Waiting for your opponent's move."),
		)

		fun pending() = TicTacToeVisualState(
			Items.STAINED_GLASS_PANE.pick(DyeColor.YELLOW),
			"Confirming move",
			Items.CLOCK,
			"Confirming move",
			listOf("Please wait a moment."),
		)

		fun aiTurn() = TicTacToeVisualState(
			Items.STAINED_GLASS_PANE.pick(DyeColor.YELLOW),
			"AI's turn",
			Items.CLOCK,
			"AI's turn",
			listOf("Please wait a moment."),
		)

		fun won() = finished(Items.STAINED_GLASS_PANE.pick(DyeColor.GREEN), Items.DYE.pick(DyeColor.LIME), "You won!")
		fun lost() = finished(Items.STAINED_GLASS_PANE.pick(DyeColor.RED), Items.DYE.pick(DyeColor.RED), "You lost!")
		fun draw() = finished(Items.STAINED_GLASS_PANE.pick(DyeColor.YELLOW), Items.DYE.pick(DyeColor.GRAY), "Draw!")
		fun waiting(status: String) = finished(Items.STAINED_GLASS_PANE.pick(DyeColor.GRAY), Items.CLOCK, status)

		private fun finished(background: net.minecraft.world.item.Item, statusItem: net.minecraft.world.item.Item, status: String) =
			TicTacToeVisualState(background, status, statusItem, status, emptyList())
	}
}

class TicTacToeScreen(
	private val parent: net.minecraft.client.gui.screens.Screen,
	private val game: TicTacToeMatchController,
) : ChestLikeScreen(parent, Component.literal(titleFor(game))) {
	override fun slots(): Map<Int, MenuSlot> {
		val entries = mutableMapOf<Int, MenuSlot>()
		val visualState = game.visualState()
		DECORATIVE_SLOTS.forEach { slot ->
			entries[slot] = MenuSlot(item = visualState.backgroundItem, name = visualState.backgroundName)
		}
		BOARD_SLOTS.forEachIndexed { index, slot ->
			val symbol = game.board[index]
			val winning = index in game.winningCombination
			entries[slot] = MenuSlot(
				item = when {
					winning -> Items.CONCRETE.pick(DyeColor.LIME)
					symbol == "X" -> Items.CONCRETE.pick(DyeColor.RED)
					symbol == "O" -> Items.CONCRETE.pick(DyeColor.BLUE)
					else -> Items.STAINED_GLASS_PANE.pick(DyeColor.LIGHT_GRAY)
				},
				name = if (symbol.isBlank()) "Empty field" else symbol,
				lore = if (winning) listOf("Winning field") else emptyList(),
				enabled = game.canClickField(index),
				highlighted = winning,
				action = { game.clickField(index) },
			)
		}
		entries[8] = MenuSlot(item = visualState.statusItem, name = visualState.statusName, lore = visualState.statusLore)
		entries[18] = MenuSlot(
			item = if (game.finished) Items.ARROW else Items.BARRIER,
			name = if (game.finished) "Back to mini-game menu" else "Leave match",
			enabled = !game.leaveRequested,
			action = {
				if (game.finished) {
					game.owner.clearActiveGame()
					minecraft.gui.setScreen(parent)
				} else if (game.mode == GameType.AI) {
					game.owner.clearActiveGame()
					minecraft.gui.setScreen(parent)
				} else {
					game.leave()
				}
			},
		)
		entries[26] = rematchSlot()
		return entries
	}

	override fun containerTick() {
		game.tick()
	}

	override fun onClose() {
		if (!game.finished) {
			game.owner.feedback("The match is still running. Open it again with /xclipsen game.")
		}
		super.onClose()
	}

	fun belongsTo(matchId: String): Boolean = game.multiplayerMatch?.matchId == matchId

	companion object {
		private val BOARD_SLOTS = listOf(3, 4, 5, 12, 13, 14, 21, 22, 23)
		private val DECORATIVE_SLOTS = (0 until 27).filter { it !in BOARD_SLOTS && it !in setOf(8, 18, 26) }

		private fun titleFor(game: TicTacToeMatchController): String {
			val match = game.multiplayerMatch
			return if (match == null) "Tic-Tac-Toe: vs AI" else "Tic-Tac-Toe: ${match.playerOneUsername} vs ${match.playerTwoUsername}"
		}
	}

	private fun rematchSlot(): MenuSlot =
		when {
			!game.finished -> MenuSlot(
				item = Items.DYE.pick(DyeColor.GRAY),
				name = "Not available yet",
				enabled = false,
			)
			game.mode == GameType.AI -> MenuSlot(
				item = Items.SLIME_BALL,
				name = "Play again",
				enabled = true,
				action = { game.rematch() },
			)
			game.hasRequestedRematch() -> MenuSlot(
				item = Items.CLOCK,
				name = "Rematch request sent",
				lore = listOf("Waiting for your opponent to accept."),
				enabled = false,
			)
			else -> MenuSlot(
				item = Items.SLIME_BALL,
				name = "Request rematch",
				lore = if (game.opponentRequestedRematch()) {
					listOf("Your opponent wants a rematch.")
				} else {
					listOf("Ask your opponent to play again.")
				},
				enabled = true,
				action = { game.rematch() },
			)
		}
}
