package de.xclipsen.ircbridge.minigame.games.ultimatettt.logic

import de.xclipsen.ircbridge.minigame.core.AiBudget
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Monte Carlo tree search (UCT) with a game-theoretic solver for Hard. Playouts are random except that a
 * side that can win the whole game at once does so. Proven wins and losses propagate up the tree, so forced
 * sequences near the end are played exactly.
 *
 * Nodes live in parallel primitive arrays that grow on demand (one node per iteration, capped at
 * [MAX_NODES]), so a full Hard decision allocates about ten megabytes and no object per node. Each node's
 * statistics are from the point of view of the seat whose move led to it. One instance per decision; not thread-safe.
 */
internal class UltimateTicTacToeMcts(private val budget: AiBudget, private val random: Random) {
	private var capacity = INITIAL_NODES
	private var moveOf = ByteArray(capacity)
	private var firstChild = IntArray(capacity)
	private var nextSibling = IntArray(capacity)
	private var expanded = ByteArray(capacity)
	private var legalCount = ByteArray(capacity)
	private var visits = IntArray(capacity)
	private var halfPoints = IntArray(capacity)
	private var proof = ByteArray(capacity)
	private var size = 0

	private val root = UltimateTicTacToePosition()
	private val position = UltimateTicTacToePosition()
	private val moves = IntArray(81)
	private val path = IntArray(83)

	/** Iterations of the last [bestMove] call (for tests and diagnostics). */
	var iterations: Int = 0
		private set

	/**
	 * Best move for the side to move of [start], searched until the budget runs out, the root is solved, the
	 * choice can no longer change in the remaining time, or [MAX_ITERATIONS] (so an unlimited budget ends too).
	 */
	fun bestMove(start: UltimateTicTacToePosition): Int {
		root.copyFrom(start)
		size = 0
		iterations = 0
		newNode(move = 0, legal = root.moveCount())
		require(legalCount[ROOT] > 0) { "No legal Ultimate Tic-Tac-Toe move" }
		val startedNanos = System.nanoTime()
		while (proof[ROOT].toInt() == UNPROVEN && iterations < MAX_ITERATIONS) {
			iterate()
			iterations++
			if (iterations and 15 == 0 && budget.expired()) break
			if (iterations and 4095 == 0 && isSettled(startedNanos)) break
		}
		return chooseRootMove()
	}

	/** True when no other root move could overtake the most visited one with the iterations still affordable. */
	private fun isSettled(startedNanos: Long): Boolean {
		if (expanded[ROOT] < legalCount[ROOT]) return false
		var first = 0
		var second = 0
		var child = firstChild[ROOT]
		while (child != NONE) {
			val count = if (proof[child].toInt() == PROVEN_LOSS) 0 else visits[child]
			if (count > first) {
				second = first
				first = count
			} else if (count > second) {
				second = count
			}
			child = nextSibling[child]
		}
		val iterationsPerMilli = iterations * 1_000_000.0 / (System.nanoTime() - startedNanos).coerceAtLeast(1L)
		return first - second > iterationsPerMilli * budget.remainingMillis()
	}

	private fun iterate() {
		position.copyFrom(root)
		var node = ROOT
		var length = 0
		path[length++] = ROOT
		val winner: Int
		while (true) {
			val proven = proof[node].toInt()
			if (proven != UNPROVEN) {
				winner = provenWinner(proven, moverAt(length - 1))
				break
			}
			if (expanded[node] < legalCount[node]) {
				if (size == capacity && !grow()) {
					winner = playout()
					break
				}
				node = expand(node)
				path[length++] = node
				winner = if (position.winner != RUNNING) position.winner else playout()
				break
			}
			node = select(node)
			position.play(moveOf[node].toInt())
			path[length++] = node
		}
		backpropagate(length, winner)
	}

	/** The seat whose move led to the node at [depth] of the current path. */
	private fun moverAt(depth: Int): Int = if (depth % 2 == 1) root.toMove else 1 - root.toMove

	private fun provenWinner(proven: Int, mover: Int): Int = when (proven) {
		PROVEN_WIN -> mover
		PROVEN_LOSS -> 1 - mover
		else -> DRAW
	}

	/** Adds the next untried move of [parent] (an immediate game win first), plays it and returns the new node. */
	private fun expand(parent: Int): Int {
		val tried = expanded[parent].toInt()
		val winning = if (tried == 0) position.winningMove() else -1
		val move = if (winning >= 0) {
			winning
		} else {
			val count = position.moves(moves)
			// Rotate the expansion order per node so a short search does not favour low cell indices.
			moves[(tried + (parent * SPREAD ushr 16)) % count]
		}
		position.play(move)
		val child = newNode(move, if (position.winner == RUNNING) position.moveCount() else 0)
		if (position.winner != RUNNING) proof[child] = (if (position.winner == DRAW) PROVEN_DRAW else PROVEN_WIN).toByte()
		nextSibling[child] = firstChild[parent]
		firstChild[parent] = child
		expanded[parent] = (tried + 1).toByte()
		return child
	}

	private fun select(parent: Int): Int {
		val logVisits = ln(visits[parent].toDouble())
		var best = -1
		var bestValue = Double.NEGATIVE_INFINITY
		var child = firstChild[parent]
		while (child != NONE) {
			when (proof[child].toInt()) {
				PROVEN_WIN -> return child
				PROVEN_LOSS -> Unit
				else -> {
					val count = visits[child].toDouble()
					val value = halfPoints[child] / (2.0 * count) + EXPLORATION * sqrt(logVisits / count)
					if (value > bestValue) {
						bestValue = value
						best = child
					}
				}
			}
			child = nextSibling[child]
		}
		return if (best != NONE) best else firstChild[parent]
	}

	/** Random game to the end; a side that can win the whole game at once always does. */
	private fun playout(): Int {
		val board = position
		while (board.winner == RUNNING) {
			val winning = board.winningMove()
			board.play(if (winning >= 0) winning else board.moveAt(random.nextInt(board.moveCount())))
		}
		return board.winner
	}

	private fun backpropagate(length: Int, winner: Int) {
		for (depth in length - 1 downTo 0) {
			val node = path[depth]
			visits[node]++
			halfPoints[node] += when (winner) {
				DRAW -> 1
				moverAt(depth) -> 2
				else -> 0
			}
		}
		for (depth in length - 1 downTo 1) {
			if (!proveParent(path[depth - 1], path[depth])) break
		}
	}

	/** Marks [parent] as proven when [child] settles it; returns true when the parent's proof is new. */
	private fun proveParent(parent: Int, child: Int): Boolean {
		if (proof[parent].toInt() != UNPROVEN) return false
		when (proof[child].toInt()) {
			UNPROVEN -> return false
			PROVEN_WIN -> {
				proof[parent] = PROVEN_LOSS.toByte()
				return true
			}
		}
		if (expanded[parent] < legalCount[parent]) return false
		var anyDraw = false
		var sibling = firstChild[parent]
		while (sibling != NONE) {
			when (proof[sibling].toInt()) {
				UNPROVEN -> return false
				PROVEN_DRAW -> anyDraw = true
			}
			sibling = nextSibling[sibling]
		}
		proof[parent] = (if (anyDraw) PROVEN_DRAW else PROVEN_WIN).toByte()
		return true
	}

	/** A proven win if there is one, else the most visited move that is not a proven loss. */
	private fun chooseRootMove(): Int {
		var best = NONE
		var child = firstChild[ROOT]
		while (child != NONE) {
			val proven = proof[child].toInt()
			if (proven == PROVEN_WIN) return moveOf[child].toInt()
			if (best == NONE || isBetter(child, best)) best = child
			child = nextSibling[child]
		}
		return if (best == NONE) root.moveAt(random.nextInt(root.moveCount())) else moveOf[best].toInt()
	}

	private fun isBetter(candidate: Int, current: Int): Boolean {
		val candidateLost = proof[candidate].toInt() == PROVEN_LOSS
		val currentLost = proof[current].toInt() == PROVEN_LOSS
		if (candidateLost != currentLost) return currentLost
		if (visits[candidate] != visits[current]) return visits[candidate] > visits[current]
		return halfPoints[candidate] > halfPoints[current]
	}

	private fun newNode(move: Int, legal: Int): Int {
		val node = size++
		moveOf[node] = move.toByte()
		firstChild[node] = NONE
		nextSibling[node] = NONE
		expanded[node] = 0
		legalCount[node] = legal.toByte()
		visits[node] = 0
		halfPoints[node] = 0
		proof[node] = UNPROVEN.toByte()
		return node
	}

	/** Doubles the node arrays; false once [MAX_NODES] is reached (the search then only runs playouts). */
	private fun grow(): Boolean {
		if (capacity >= MAX_NODES) return false
		capacity *= 2
		moveOf = moveOf.copyOf(capacity)
		firstChild = firstChild.copyOf(capacity)
		nextSibling = nextSibling.copyOf(capacity)
		expanded = expanded.copyOf(capacity)
		legalCount = legalCount.copyOf(capacity)
		visits = visits.copyOf(capacity)
		halfPoints = halfPoints.copyOf(capacity)
		proof = proof.copyOf(capacity)
		return true
	}

	private companion object {
		const val ROOT = 0
		const val NONE = -1
		const val INITIAL_NODES = 1 shl 14
		const val MAX_NODES = 1 shl 20
		const val MAX_ITERATIONS = 1 shl 21
		const val UNPROVEN = 0
		const val PROVEN_WIN = 1
		const val PROVEN_LOSS = 2
		const val PROVEN_DRAW = 3
		const val EXPLORATION = 1.0
		const val SPREAD = 0x9E37
	}
}
