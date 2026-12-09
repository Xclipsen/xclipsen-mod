package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.cell
import de.xclipsen.ircbridge.minigame.games.battleship.logic.LastShot
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import de.xclipsen.ircbridge.minigame.ui.MatchPresentation

/**
 * The words of the Battleship board, derived once per snapshot: the shot log under the grids, the status-line hint
 * and ship names. Own ships keep the names they had in the [editor] (the ship placed as "Submarine" stays the
 * Submarine); two enemy ships of the same length are named by the order they sank in.
 */
internal class BattleshipCommentary(private val editor: BattleshipFleetEditor) {
	/** The shot log, e.g. "Computer hit your Battleship at D4"; empty during setup. */
	var log: String = ""
		private set
	var logColor: Int = XclipsenUiTokens.NEBULA_TEXT_MUTED
		private set

	/** Shown in the setup panel once the local fleet is placed. */
	var waiting: String = ""
		private set

	/** Which of the local player's fleet slots are sunk, for the fleet pills. */
	var ownSunkSlots: BooleanArray = BooleanArray(FLEET.size)
		private set

	fun update(snapshot: MatchSnapshot, view: BattleshipView) {
		ownSunkSlots = BooleanArray(FLEET.size).also { slots ->
			for (mark in view.ownShips) {
				val slot = ownSlotOf(view, mark.ship)
				if (mark.sunk && slot >= 0) slots[slot] = true
			}
		}
		val opponent = MatchPresentation.opponentName(snapshot)
		waiting = if (snapshot.finished) "" else "Waiting for $opponent…"
		val result = snapshot.result
		val shot = view.lastShot
		when {
			result != null && result.reason == MatchResult.REASON_WIN -> describeResult(view, result.winnerSeat == snapshot.mySeat)
			!view.battle -> setLog("", XclipsenUiTokens.NEBULA_TEXT_MUTED)
			shot == null -> setLog(if (view.turn == snapshot.mySeat) "Battle stations! You fire first." else "Battle stations! $opponent fires first.", XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			else -> describeShot(view, shot, opponent)
		}
	}

	/** The status-line hint while the local player may act. */
	fun hint(view: BattleshipView): String {
		if (!view.battle) {
			val held = editor.held
			return when {
				held >= 0 -> "Place your ${shipName(held)} (${FLEET[held]}) — R rotates"
				editor.isComplete -> "Fleet set — press Enter or Ready"
				else -> "Pick a ship from the fleet list"
			}
		}
		val shot = view.lastShot?.takeIf { view.lastShotMine && it.hit } ?: return "Fire at the enemy waters"
		return if (shot.sunk) "Sunk their ${enemyShipName(view, cell(shot.x, shot.y))}! Fire again" else "Hit! Fire again"
	}

	private fun describeResult(view: BattleshipView, won: Boolean) {
		if (won) {
			val accuracy = if (view.myShots > 0) view.myHits * 100 / view.myShots else 0
			setLog("Enemy fleet sunk in ${view.myShots} shots · $accuracy% accuracy", XclipsenUiTokens.NEBULA_SUCCESS)
		} else {
			val left = view.revealed.size
			setLog("Your fleet was sunk · $left enemy ${if (left == 1) "ship" else "ships"} left afloat", XclipsenUiTokens.NEBULA_DANGER)
		}
	}

	private fun describeShot(view: BattleshipView, shot: LastShot, opponent: String) {
		val target = cell(shot.x, shot.y)
		val where = BattleshipPainter.coordinate(target)
		when {
			view.lastShotMine && shot.sunk -> setLog("You sank their ${enemyShipName(view, target)} at $where!", XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			view.lastShotMine && shot.hit -> setLog("You hit a ship at $where", XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			view.lastShotMine -> setLog("You missed at $where", XclipsenUiTokens.NEBULA_TEXT_MUTED)
			shot.sunk -> setLog("$opponent sank your ${ownShipName(view, target)}!", XclipsenUiTokens.NEBULA_DANGER)
			shot.hit -> setLog("$opponent hit your ${ownShipName(view, target)} at $where", XclipsenUiTokens.NEBULA_DANGER)
			else -> setLog("$opponent missed at $where", XclipsenUiTokens.NEBULA_TEXT_MUTED)
		}
	}

	private fun setLog(text: String, color: Int) {
		log = text
		logColor = color
	}

	private fun enemyShipName(view: BattleshipView, target: Int): String {
		val ship = view.enemySunkAt(target) ?: return FALLBACK_NAME
		val ordinal = view.enemySunk.count { it.length == ship.length } - 1
		val slot = FLEET.indices.filter { FLEET[it] == ship.length }.getOrNull(ordinal) ?: return FALLBACK_NAME
		return shipName(slot)
	}

	private fun ownShipName(view: BattleshipView, target: Int): String {
		val ship = view.ownShipAt(target)?.ship ?: return FALLBACK_NAME
		return shipName(ownSlotOf(view, ship))
	}

	/** The slot of an own ship: as placed in the editor when it still holds that fleet, else by fleet order. */
	private fun ownSlotOf(view: BattleshipView, ship: Ship): Int {
		val edited = FLEET.indices.firstOrNull { editor.ship(it) == ship }
		if (edited != null) return edited
		val index = view.ownShips.indexOfFirst { it.ship == ship }
		return BattleshipView.positionalSlots(view.ownShips.map { it.ship.length }).getOrElse(index) { -1 }
	}

	companion object {
		/** Names of the fleet slots, in the order of the logic's `FLEET` lengths `[5, 4, 3, 3, 2]`. */
		val SHIP_NAMES: List<String> = listOf("Carrier", "Battleship", "Cruiser", "Submarine", "Destroyer")

		private const val FALLBACK_NAME = "ship"

		fun shipName(slot: Int): String = SHIP_NAMES.getOrElse(slot) { FALLBACK_NAME }
	}
}
