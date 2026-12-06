package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipCommentary
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipFleetEditor
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipLayout
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipView
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAction
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.cell
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipState
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Battleship board reads the views the rules produce, and its editor and layout behave (UI test, not core harness). */
class BattleshipViewTest {
	private val fleetA = listOf(Ship(0, 0, 5, true), Ship(0, 2, 4, true), Ship(0, 4, 3, true), Ship(0, 6, 3, true), Ship(0, 8, 2, true))
	private val fleetB = listOf(Ship(9, 0, 5, false), Ship(7, 0, 4, false), Ship(5, 5, 3, false), Ship(3, 7, 3, false), Ship(1, 8, 2, false))

	private fun snapshot(state: BattleshipState, mySeat: Int = 0, pending: JsonObject? = null): MatchSnapshot {
		val outcome = BattleshipRules.outcome(state)
		return MatchSnapshot(
			gameId = BattleshipRules.id,
			mode = MatchMode.COMPUTER,
			revision = 1L,
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = mySeat,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			view = BattleshipRules.view(state, mySeat),
			actors = BattleshipRules.actors(state),
			canAct = pending == null && mySeat in BattleshipRules.actors(state),
			pendingAction = pending,
			result = outcome?.let { MatchResult(it.winnerSeat, it.draw, it.reason, it.highlight) },
			turnDeadlineMillis = null,
			lastAction = null,
			lastActionSeat = null,
			round = 1,
			rematchVotes = emptyList(),
			difficulty = null,
			opponentLeft = false,
		)
	}

	private fun play(state: BattleshipState, seat: Int, action: BattleshipAction): BattleshipState {
		assertNull(BattleshipRules.validate(state, seat, action), "rejected $action")
		return BattleshipRules.apply(state, seat, action)
	}

	private fun battle(): BattleshipState {
		val setup = BattleshipRules.initialState(JsonObject(), 0, Random(1))
		return play(play(setup, 0, BattleshipAction.Place(fleetA)), 1, BattleshipAction.Place(fleetB))
	}

	@Test
	fun `setup view reports readiness without ships`() {
		val setup = BattleshipRules.initialState(JsonObject(), 0, Random(1))
		val placed = play(setup, 1, BattleshipAction.Place(fleetB))
		val view = BattleshipView.parse(snapshot(placed))
		assertFalse(view.battle)
		assertFalse(view.isReady(0))
		assertTrue(view.isReady(1))
		assertTrue(view.ownShips.isEmpty())
		assertEquals("placing", view.seatStatus(0, mySeat = 0))
		assertEquals("ready", view.seatStatus(1, mySeat = 0))
	}

	@Test
	fun `battle view splits shots by board and names the shooter`() {
		// Seat 0 hits B's destroyer at (1,8) and keeps the turn, sinks it at (1,9), then misses at (4,4).
		var state = battle()
		state = play(state, 0, BattleshipAction.Fire(1, 8))
		state = play(state, 0, BattleshipAction.Fire(1, 9))
		state = play(state, 0, BattleshipAction.Fire(4, 4))
		state = play(state, 1, BattleshipAction.Fire(0, 0))
		val mine = BattleshipView.parse(snapshot(state, mySeat = 0))
		assertTrue(mine.battle)
		assertEquals(BattleshipView.HIT, mine.outgoing[cell(1, 8)])
		assertEquals(BattleshipView.MISS, mine.outgoing[cell(4, 4)])
		assertEquals(BattleshipView.HIT, mine.incoming[cell(0, 0)])
		assertEquals(listOf(Ship(1, 8, 2, false)), mine.enemySunk)
		assertTrue(mine.enemyWreckCells[cell(1, 9)])
		assertContentEquals(booleanArrayOf(false, false, false, false, true), mine.enemySunkSlots)
		assertEquals(5, mine.ownShips.size)
		assertEquals(4, mine.enemyAfloat)
		assertEquals("4 afloat", mine.seatStatus(1, mySeat = 0))
		assertFalse(mine.lastShotMine)
		assertTrue(mine.revealed.isEmpty())

		val theirs = BattleshipView.parse(snapshot(state, mySeat = 1))
		assertTrue(theirs.lastShotMine)
		assertEquals(BattleshipView.HIT, theirs.outgoing[cell(0, 0)])
		assertTrue(theirs.ownShips.first { it.ship.length == 2 }.sunk)
		assertEquals(4, theirs.ownAfloat)
	}

	@Test
	fun `a lost game reveals the surviving enemy ships`() {
		var state = battle()
		state = play(state, 0, BattleshipAction.Fire(1, 8))
		state = play(state, 0, BattleshipAction.Fire(1, 9))
		state = play(state, 0, BattleshipAction.Fire(4, 4))
		// Seat 1 hits every cell of fleet A in turn; hits keep its turn.
		for (ship in fleetA) for (covered in ship.cells()) state = play(state, 1, BattleshipAction.Fire(covered % 10, covered / 10))
		val lost = snapshot(state, mySeat = 0)
		assertEquals(MatchStatus.FINISHED, lost.status)
		val view = BattleshipView.parse(lost)
		assertEquals(fleetB.filter { it.length != 2 }.toSet(), view.revealed.toSet())
		assertEquals(0, view.ownAfloat)
	}

	@Test
	fun `pending actions are parsed as ghosts`() {
		val fire = BattleshipView.parse(snapshot(battle(), pending = BattleshipRules.actionToJson(BattleshipAction.Fire(3, 6))))
		assertEquals(cell(3, 6), fire.pendingFire)
		assertNull(fire.pendingFleet)
		val setup = BattleshipRules.initialState(JsonObject(), 0, Random(1))
		val place = BattleshipView.parse(snapshot(setup, pending = BattleshipRules.actionToJson(BattleshipAction.Place(fleetA))))
		assertEquals(fleetA, place.pendingFleet)
		assertEquals(-1, place.pendingFire)
	}

	@Test
	fun `views are parsed once per snapshot`() {
		val current = snapshot(battle())
		assertSame(BattleshipView.of(current), BattleshipView.of(current))
	}

	@Test
	fun `editor places the fleet in order and rejects overlaps`() {
		val editor = BattleshipFleetEditor()
		assertEquals(0, editor.held)
		// The carrier hangs on its middle cell, so a click near the right edge is pushed back onto the board.
		assertEquals(Ship(5, 0, 5, true), editor.ghostAt(cell(9, 0)))
		assertEquals(0, editor.placeAt(cell(9, 0)))
		assertEquals(1, editor.held)
		assertEquals(-1, editor.placeAt(cell(6, 0)), "the battleship would overlap the carrier")
		assertEquals(1, editor.placeAt(cell(2, 2)))
		assertEquals(2, editor.placeAt(cell(2, 4)))
		assertEquals(3, editor.placeAt(cell(2, 6)))
		assertTrue(editor.rotateHeld())
		assertEquals(Ship(9, 6, 2, false), editor.ghostAt(cell(9, 7)))
		assertEquals(4, editor.placeAt(cell(9, 7)))
		assertEquals(-1, editor.held)
		assertTrue(editor.isComplete)
		assertTrue(BattleshipRules.isValidFleet(editor.ships()))
	}

	@Test
	fun `a picked up ship returns to its spot when another ship is taken`() {
		val editor = BattleshipFleetEditor()
		editor.replaceWith(fleetA)
		assertEquals(-1, editor.held)
		assertEquals(1, editor.pickUpAt(cell(3, 2)))
		assertNull(editor.ship(1))
		// Grabbed at its fourth cell, so the ghost keeps that cell under the cursor.
		assertEquals(Ship(2, 9, 4, true), editor.ghostAt(cell(5, 9)))
		editor.select(4)
		assertEquals(fleetA[1], editor.ship(1))
		assertNull(editor.ship(4))
		editor.select(4)
		assertEquals(fleetA[4], editor.ship(4), "selecting the held ship again puts it back")
		assertTrue(editor.isComplete)
	}

	@Test
	fun `placed ships rotate around the clicked cell when there is room`() {
		val editor = BattleshipFleetEditor()
		editor.replaceWith(fleetA)
		assertFalse(editor.rotatePlacedAt(cell(0, 0)), "turning the carrier down would hit the battleship")
		// The destroyer at (0,8)-(1,8) turns around (1,8): that cell stays covered.
		assertTrue(editor.rotatePlacedAt(cell(1, 8)))
		assertEquals(Ship(1, 7, 2, false), editor.ship(4))
	}

	@Test
	fun `random fleets fill every slot and clear empties the board`() {
		val editor = BattleshipFleetEditor()
		editor.replaceWith(BattleshipRules.randomFleet(Random(7)))
		assertTrue(editor.isComplete)
		assertEquals(FLEET, FLEET.indices.map { editor.ship(it)!!.length })
		editor.clear()
		assertEquals(0, editor.placedCount)
		assertEquals(0, editor.held)
	}

	@Test
	fun `commentary names own ships as they were placed`() {
		val editor = BattleshipFleetEditor()
		// The 3-long ship at y=4 is placed as the Submarine although fleet order would call it the Cruiser.
		editor.replaceWith(listOf(fleetA[0], fleetA[1], fleetA[3], fleetA[2], fleetA[4]))
		val commentary = BattleshipCommentary(editor)
		var state = battle()
		state = play(state, 0, BattleshipAction.Fire(4, 4))
		state = play(state, 1, BattleshipAction.Fire(1, 4))
		val current = snapshot(state)
		commentary.update(current, BattleshipView.of(current))
		assertEquals("Computer hit your Submarine at B5", commentary.log)
	}

	@Test
	fun `commentary hints follow the editor and the last own shot`() {
		val editor = BattleshipFleetEditor()
		val commentary = BattleshipCommentary(editor)
		val setup = BattleshipRules.initialState(JsonObject(), 0, Random(1))
		assertEquals("Place your Carrier (5) — R rotates", commentary.hint(BattleshipView.parse(snapshot(setup))))
		editor.replaceWith(fleetA)
		assertEquals("Fleet set — press Enter or Ready", commentary.hint(BattleshipView.parse(snapshot(setup))))

		var state = battle()
		state = play(state, 0, BattleshipAction.Fire(3, 7))
		state = play(state, 0, BattleshipAction.Fire(3, 8))
		assertEquals("Hit! Fire again", commentary.hint(BattleshipView.parse(snapshot(state))))
		state = play(state, 0, BattleshipAction.Fire(3, 9))
		val current = snapshot(state)
		assertEquals("Sunk their Cruiser! Fire again", commentary.hint(BattleshipView.of(current)))
		commentary.update(current, BattleshipView.of(current))
		assertEquals("You sank their Cruiser at D10!", commentary.log)
	}

	@Test
	fun `battle layout fits both grids side by side`() {
		val layout = BattleshipLayout()
		layout.fit(10, 70, 460, 205)
		assertEquals(16, layout.ownGrid.cellSize, "default match window gets item-sized cells")
		assertTrue(layout.battleChrome.titles && layout.battleChrome.labels && layout.battleChrome.log)
		assertTrue(layout.ownGrid.right < layout.enemyGrid.left)
		assertTrue(layout.ownGrid.left - layout.battleChrome.side >= 10)
		assertTrue(layout.enemyGrid.right + BattleshipLayout.FRAME <= 470)
		assertTrue(layout.ownGrid.top - layout.battleChrome.above >= 70)
		assertTrue(layout.ownGrid.bottom + layout.battleChrome.below <= 275)
	}

	@Test
	fun `small windows drop decorations before shrinking cells`() {
		val layout = BattleshipLayout()
		layout.fit(0, 0, 300, 130)
		assertTrue(layout.ownGrid.cellSize >= 9)
		assertFalse(layout.battleChrome.log)
		assertTrue(layout.ownGrid.bottom + layout.battleChrome.below <= 130)
		assertTrue(layout.setupGrid.right < layout.panelLeft)
		assertTrue(layout.panelRight <= 300)
	}

	@Test
	fun `setup panel rows and buttons stay inside the panel`() {
		val layout = BattleshipLayout()
		layout.fit(10, 70, 460, 205)
		assertTrue(layout.rowsTop + layout.rowHeight * FLEET.size <= layout.buttonTop)
		assertTrue(layout.buttonTop + BattleshipLayout.BUTTON_HEIGHT * 2 + BattleshipLayout.BUTTON_GAP <= layout.panelBottom)
		assertNotNull(layout.setupChrome)
	}
}
