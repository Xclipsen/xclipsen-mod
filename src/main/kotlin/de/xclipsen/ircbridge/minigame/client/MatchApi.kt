package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import de.xclipsen.ircbridge.minigame.core.GameRules
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.item.ItemStack

/*
 * Contracts between the minigame runtime (controller, local and online matches) and the UI
 * (hub, match screen, boards). docs/minigames.md, section 6. Everything here is read on the client thread.
 */

enum class MatchMode { COMPUTER, ONLINE }

enum class MatchStatus { ACTIVE, FINISHED, CANCELLED }

/** How a finished match ended for one seat. */
enum class SeatOutcome { WON, LOST, DRAW }

/** [kind] is `minecraft`, `web` or [KIND_COMPUTER]. */
data class MatchPlayer(val name: String, val kind: String, val online: Boolean) {
	companion object {
		const val KIND_MINECRAFT = "minecraft"
		const val KIND_WEB = "web"
		const val KIND_COMPUTER = "computer"
	}
}

/**
 * [reason] is `win`, `draw`, `resign`, `timeout` or `disconnect`; a CANCELLED online match also `left` or `error`.
 * [highlight] is game specific (e.g. the winning line).
 * [rated]: whether an online match counted for stats and rating (docs/minigames.md, section 4.3); the backend sends
 * false e.g. for an aborted game or a web guest, and always for CANCELLED. Games against the computer keep the default.
 */
data class MatchResult(val winnerSeat: Int?, val draw: Boolean, val reason: String, val highlight: JsonElement? = null, val rated: Boolean = true) {
	fun outcomeFor(seat: Int): SeatOutcome = when {
		draw || winnerSeat == null -> SeatOutcome.DRAW
		winnerSeat == seat -> SeatOutcome.WON
		else -> SeatOutcome.LOST
	}

	companion object {
		const val REASON_WIN = "win"
		const val REASON_DRAW = "draw"
		const val REASON_RESIGN = "resign"
		const val REASON_TIMEOUT = "timeout"
		const val REASON_DISCONNECT = "disconnect"
		/** A rematch round CANCELLED because a seat left the previous round just as it started (docs section 4.7). */
		const val REASON_LEFT = "left"
	}
}

/** A short message for the match screen's status line, e.g. why an action was rejected. */
data class MatchNotice(val message: String, val error: Boolean, val atMillis: Long)

/**
 * Immutable picture of a match for rendering. A new instance is built on every change, so screens can compare
 * snapshots by identity or [revision]. [view] and [lastAction] must be treated as read-only.
 */
data class MatchSnapshot(
	val gameId: String,
	val mode: MatchMode,
	val revision: Long,
	val status: MatchStatus,
	val mySeat: Int,
	val players: List<MatchPlayer>,
	/** The engine view for [mySeat] (docs/minigames.md, section 5). */
	val view: JsonObject,
	val actors: List<Int>,
	/** True when [mySeat] may act now: in [actors], status ACTIVE and no action awaiting confirmation. */
	val canAct: Boolean,
	/** Optimistic action not yet confirmed by the server (online only); boards draw it as a ghost. */
	val pendingAction: JsonObject?,
	val result: MatchResult?,
	/** Deadline of the current turn on the local clock (server time corrected); null without a turn clock. */
	val turnDeadlineMillis: Long?,
	val lastAction: JsonObject?,
	val lastActionSeat: Int?,
	/** 1 for the first game, +1 for every rematch. */
	val round: Int,
	val rematchVotes: List<Int>,
	/** Computer difficulty, null online. */
	val difficulty: Difficulty?,
	/** The opponent left the finished match; a rematch is no longer possible. */
	val opponentLeft: Boolean,
	val matchId: String? = null,
	val options: JsonObject = JsonObject(),
	/** The player waits while the computer chooses its move (false while the player may act too, e.g. simultaneous phases). */
	val thinking: Boolean = false,
	val notice: MatchNotice? = null,
	/** When a disconnected opponent forfeits (local clock), while they are offline in an active match. */
	val reconnectDeadlineMillis: Long? = null,
	/** Full length of the turn that ends at [turnDeadlineMillis], for drawing the remaining fraction; null when unknown. */
	val turnDurationMillis: Long? = null,
	/** The backend dropped the finished match after its retention (online only); [opponentLeft] is true as well. */
	val rematchExpired: Boolean = false,
) {
	val opponentSeat: Int get() = 1 - mySeat
	val isMyTurn: Boolean get() = status == MatchStatus.ACTIVE && mySeat in actors
	val finished: Boolean get() = status != MatchStatus.ACTIVE
	val me: MatchPlayer? get() = players.getOrNull(mySeat)
	val opponent: MatchPlayer? get() = players.getOrNull(opponentSeat)
	val myOutcome: SeatOutcome? get() = result?.outcomeFor(mySeat)
	val rematchRequestedByMe: Boolean get() = mySeat in rematchVotes
	val rematchRequestedByOpponent: Boolean get() = opponentSeat in rematchVotes
}

/**
 * A running or finished match. Handles keep their identity across rematches: after a rematch the same handle
 * reports the new game (higher [MatchSnapshot.round]). Every method must be called on the client thread.
 */
interface MatchHandle {
	val snapshot: MatchSnapshot

	/** Submits [action] for the local seat; invalid or premature actions only set a [MatchNotice]. */
	fun submit(action: JsonObject)

	fun resign()

	/** Vs computer: starts the next game at once. Online: votes for a rematch. */
	fun rematch()

	/** Leaves the match (resigning first when it is still active) and forgets it. */
	fun close()
}

/** Renders one game's board inside the shared match screen and turns input into actions. */
interface BoardView {
	fun layout(left: Int, top: Int, width: Int, height: Int)

	fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float)

	/** Returns an action to submit, or null. Must not submit itself. */
	fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject?

	fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? = null

	/**
	 * True for keys the board uses itself even when [keyPressed] returns no action (e.g. arrow keys moving a
	 * cursor); the match screen then does not use them for widget focus navigation.
	 */
	fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean = false

	/** Short instruction for the status line, e.g. "Select a piece". */
	fun hint(snapshot: MatchSnapshot): String? = null

	/** Called when a new snapshot arrives; start animations here. */
	fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {}
}

/** One option the hub offers as chips, e.g. "Board" with 3×3 / 4×4 / 5×5 mapping to `{"size": 3|4|5}`. */
data class OptionChoice(val key: String, val label: String, val values: List<OptionValue>, val defaultIndex: Int = 0) {
	data class OptionValue(val label: String, val value: JsonElement)

	/** Returns a copy of [options] with this choice set to [values]`[index]`. */
	fun applyTo(options: JsonObject, index: Int): JsonObject = options.deepCopy().also { copy ->
		values.getOrNull(index)?.let { copy.add(key, it.value.deepCopy()) }
	}
}

interface MinigameDefinition {
	/** Permanent id shared with the backend (docs/minigames.md, section 2). */
	val id: String
	val displayName: String
	val tagline: String
	/** Short rule lines shown in the hub details pane. */
	val ruleLines: List<String>
	/** Named ARGB accent of the game, used sparingly in the hub. */
	val accent: Int
	val solo: Boolean

	fun icon(): ItemStack
}

interface VersusGameDefinition<S : Any, A : Any> : MinigameDefinition {
	override val solo: Boolean get() = false
	val rules: GameRules<S, A>
	val ai: GameAi<S, A>

	fun createBoard(): BoardView

	/** "X"/"O", "Red"/"Yellow", … */
	fun seatLabel(seat: Int): String

	/** ARGB, a named constant in the game's file. */
	fun seatColor(seat: Int): Int

	/** Override when the label depends on the match, e.g. X is always the starting seat. */
	fun seatLabel(seat: Int, snapshot: MatchSnapshot): String = seatLabel(seat)

	fun seatColor(seat: Int, snapshot: MatchSnapshot): Int = seatColor(seat)

	fun defaultOptions(): JsonObject = JsonObject()

	/** Options the hub offers as chips (board size, pairs, …). */
	fun optionChoices(): List<OptionChoice> = emptyList()

	/**
	 * Per-seat scores for the match screen's player bar, or null for games without a score. Called once per
	 * snapshot. The default reads the view's `scores` array; override for e.g. Reversi's `counts`.
	 */
	fun scores(snapshot: MatchSnapshot): IntArray? {
		val array = snapshot.view.get("scores")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
		if (array.size() != 2) return null
		return IntArray(2) { seat -> array.get(seat).takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0 }
	}
}

interface SoloGameDefinition : MinigameDefinition {
	override val solo: Boolean get() = true

	fun createScreen(parent: Screen?, controller: MinigameController): Screen

	/** The hub's best-result line, e.g. "Best: Beginner 0:42 · Intermediate 3:10"; null when nothing was recorded. */
	fun bestSummary(controller: MinigameController): String? = null

	/**
	 * Forgets the unfinished game kept for resuming and its best-score bookkeeping. Called when the Minecraft account
	 * changes, so a run never carries over to (or is recorded as the best of) another account.
	 */
	fun resetSession() {}
}

/**
 * Marker for screens of the minigame UI. The controller may replace such a screen with the match screen when an
 * online match starts, and shows notices inline instead of in chat while one is open.
 */
interface MinigameUiScreen {
	/** True when this screen already shows [handle], so a new round of it needs no screen change. */
	fun showsMatch(handle: MatchHandle): Boolean = false
}
