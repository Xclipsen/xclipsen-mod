package de.xclipsen.ircbridge.minigame.games.battleship

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipFleetPanel.Command
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipFleetPanel.Mode
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAction
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.CELLS
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.cell
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import kotlin.random.Random

/**
 * Battleship's [BoardView].
 *
 * Setup: your grid with the fleet editor. Take a ship from the panel (or press 1-5, or click a placed ship), drop it
 * with a click or Enter, rotate with R or a right-click; X places a random fleet, C clears, Enter or Ready confirms.
 * Battle: your fleet on the left, the enemy waters on the right. Click a cell, or aim with the arrow keys / WASD and
 * press Enter, to fire. Shots land with a ripple, hits burn until their ship sinks, sunk enemy ships surface, and the
 * surviving enemy fleet is revealed when the game is lost.
 */
class BattleshipBoard : BoardView {
	private val layout = BattleshipLayout()
	private val editor = BattleshipFleetEditor()
	private val panel = BattleshipFleetPanel(layout, editor)
	private val commentary = BattleshipCommentary(editor)

	// The pointer is the mouse until an arrow key is pressed, then the keyboard cursor until the mouse moves.
	private var mouseX = Int.MIN_VALUE
	private var mouseY = Int.MIN_VALUE
	private var keyboard = false
	private var setupCursor = START_CELL
	private var battleCursor = START_CELL

	// Animation start times (XclipsenMotion.now()); 0 means idle.
	private val placedAt = LongArray(FLEET.size)
	private var battleAt = 0L
	private var revealAt = 0L
	private var impactAt = 0L
	private var impactCell = -1
	private var impactOnEnemy = false
	private var impactHit = false
	private var sinkAt = 0L
	private var sunkShip: Ship? = null
	private var sunkOnEnemy = false

	// Derived once per snapshot (or editor change), never per frame.
	private var seen: BattleshipView? = null
	private var hintSnapshot: MatchSnapshot? = null
	private var hintVersion = -1
	private var hintText = ""
	private var ghostCell = -1
	private var ghostVersion = -1
	private var ghost: Ship? = null
	private var ghostFits = false

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		layout.fit(left, top, width, height)
		panel.layout()
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val view = BattleshipView.of(current)
		val newRound = previous != null && previous.round != current.round
		val before = seen?.takeIf { previous != null && !newRound }
		seen = view
		if (newRound) editor.clear()
		if (before == null) resetAnimations() else animate(before, view, XclipsenMotion.now())
		commentary.update(current, view)
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		trackMouse(mouseX, mouseY)
		val view = BattleshipView.of(snapshot)
		val now = XclipsenMotion.now()
		if (view.battle) renderBattle(context, font, snapshot, view, now) else renderSetup(context, font, snapshot, view, partialTick, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		keyboard = false
		// A click outside the footer moves attention to the board: Enter must not press a footer button clicked earlier.
		releaseWidgetFocus()
		val view = BattleshipView.of(snapshot)
		val left = button == InputConstants.MOUSE_BUTTON_LEFT
		if (view.battle) {
			return if (left) fireAt(layout.enemyGrid.cellAt(mouseX, mouseY), snapshot, view) else null
		}
		if (!snapshot.canAct) return null
		if (left) {
			panel.commandAt(mouseX, mouseY)?.let { return run(it) }
			val slot = panel.slotAt(mouseX, mouseY)
			if (slot >= 0) {
				select(slot)
				return null
			}
		}
		val cell = layout.setupGrid.cellAt(mouseX, mouseY)
		if (cell < 0) return null
		when (button) {
			InputConstants.MOUSE_BUTTON_LEFT -> if (editor.held < 0 || !place(cell)) editor.pickUpAt(cell)
			InputConstants.MOUSE_BUTTON_RIGHT -> rotate(cell)
		}
		return null
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		val view = BattleshipView.of(snapshot)
		val step = direction(keyCode)
		if (step != null) {
			if (cursorAvailable(snapshot, view)) moveCursor(view.battle, step)
			return null
		}
		if (view.battle) {
			return if (isConfirm(keyCode) && !widgetFocused()) fireAt(pointerCell(layout.enemyGrid, battleCursor), snapshot, view) else null
		}
		if (!snapshot.canAct) return null
		when (keyCode) {
			InputConstants.KEY_R -> rotate(pointerCell(layout.setupGrid, setupCursor))
			InputConstants.KEY_X -> run(Command.RANDOM)
			InputConstants.KEY_C -> run(Command.CLEAR)
			else -> {
				val slot = slotForKey(keyCode)
				if (slot >= 0) select(slot)
				if (isConfirm(keyCode) && !widgetFocused()) return confirm()
			}
		}
		return null
	}

	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean {
		val view = BattleshipView.of(snapshot)
		if (direction(keyCode) != null) return cursorAvailable(snapshot, view)
		if (!snapshot.canAct) return false
		if (isConfirm(keyCode)) return !widgetFocused()
		return !view.battle && (keyCode in SETUP_KEYS || slotForKey(keyCode) >= 0)
	}

	override fun hint(snapshot: MatchSnapshot): String {
		if (hintSnapshot !== snapshot || hintVersion != editor.version) {
			hintText = commentary.hint(BattleshipView.of(snapshot))
			hintSnapshot = snapshot
			hintVersion = editor.version
		}
		return hintText
	}

	// ---- Setup ----

	private fun renderSetup(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: BattleshipView, partialTick: Float, now: Long) {
		val grid = layout.setupGrid
		val chrome = layout.setupChrome
		val mode = when {
			view.isReady(snapshot.mySeat) -> Mode.READY
			snapshot.canAct -> Mode.EDIT
			else -> Mode.LOCKED
		}
		val editing = mode == Mode.EDIT
		val pointer = if (editing) pointerCell(grid, setupCursor) else -1
		BattleshipPainter.water(context, grid, BoardPainter.MARKER, 0f)
		if (chrome.titles) BattleshipPainter.title(context, font, OWN_TITLE, grid, chrome, editing, OWN_HULL, OWN_WRECK, null)
		if (chrome.labels) BattleshipPainter.coordinates(context, font, grid, pointer)
		val pending = view.pendingFleet
		when {
			mode == Mode.READY -> for (mark in view.ownShips) BattleshipPainter.hull(context, grid, mark.ship, OWN_HULL)
			pending != null -> for (ship in pending) BattleshipPainter.hull(context, grid, ship, PENDING_HULL)
			else -> drawEditedFleet(context, grid, pointer, editing, now)
		}
		if (editing) drawGhost(context, grid, pointer)
		if (editing && keyboard) BattleshipPainter.brackets(context, grid, setupCursor, BoardPainter.MARKER)
		panel.render(context, font, mode, commentary.waiting, mouseX, mouseY, partialTick)
	}

	private fun drawEditedFleet(context: GuiGraphicsExtractor, grid: BoardGrid, pointer: Int, editing: Boolean, now: Long) {
		// A placed ship under the pointer lights up when a click would pick it up.
		val pickable = if (editing && pointer >= 0 && (ghostAt(pointer) == null || !ghostFits)) editor.slotAt(pointer) else -1
		for (slot in FLEET.indices) {
			val ship = editor.ship(slot) ?: continue
			BattleshipPainter.hull(context, grid, ship, if (slot == pickable) OWN_HULL_HOVER else OWN_HULL, popScale(placedAt[slot], now))
		}
	}

	private fun drawGhost(context: GuiGraphicsExtractor, grid: BoardGrid, pointer: Int) {
		val ghost = ghostAt(pointer) ?: return
		BattleshipPainter.hull(context, grid, ghost, if (ghostFits) GHOST_HULL else BLOCKED_HULL)
	}

	/** The ghost of the ship in hand at [pointer], recomputed only when the pointer or the editor changed. */
	private fun ghostAt(pointer: Int): Ship? {
		if (pointer != ghostCell || editor.version != ghostVersion) {
			ghostCell = pointer
			ghostVersion = editor.version
			ghost = if (pointer >= 0) editor.ghostAt(pointer) else null
			ghostFits = ghost?.let(editor::fits) == true
		}
		return ghost
	}

	private fun place(cell: Int): Boolean {
		val slot = editor.placeAt(cell)
		if (slot < 0) return false
		placedAt[slot] = XclipsenMotion.now()
		return true
	}

	private fun rotate(cell: Int) {
		if (editor.rotateHeld() || cell < 0) return
		val slot = editor.slotAt(cell)
		if (slot >= 0 && editor.rotatePlacedAt(cell)) placedAt[slot] = XclipsenMotion.now()
	}

	/** Takes [slot] into hand; with the keyboard the cursor jumps onto it so it stays where it was. */
	private fun select(slot: Int) {
		val origin = editor.ship(slot)
		editor.select(slot)
		if (editor.ship(slot) != null) {
			placedAt[slot] = XclipsenMotion.now()
		} else if (origin != null && keyboard) {
			val grab = FLEET[slot] / 2
			setupCursor = if (origin.horizontal) cell(origin.x + grab, origin.y) else cell(origin.x, origin.y + grab)
		}
	}

	/** Enter: drop the ship in hand at the pointer, or confirm a complete fleet. */
	private fun confirm(): JsonObject? {
		if (editor.held >= 0) {
			val pointer = pointerCell(layout.setupGrid, setupCursor)
			if (pointer >= 0) place(pointer)
			return null
		}
		return run(Command.READY)
	}

	private fun run(command: Command): JsonObject? {
		when (command) {
			Command.ROTATE -> editor.rotateHeld()
			Command.RANDOM -> {
				editor.replaceWith(BattleshipRules.randomFleet(Random.Default))
				// The ships drop in one after another.
				val now = XclipsenMotion.now()
				for (slot in FLEET.indices) placedAt[slot] = now + slot * RANDOM_STAGGER_MILLIS
			}
			Command.CLEAR -> editor.clear()
			Command.READY -> {
				val ships = editor.ships()
				if (!editor.isComplete || !BattleshipRules.isValidFleet(ships)) return null
				return BattleshipRules.actionToJson(BattleshipAction.Place(ships))
			}
		}
		return null
	}

	// ---- Battle ----

	private fun renderBattle(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: BattleshipView, now: Long) {
		val chrome = layout.battleChrome
		val own = layout.ownGrid
		val enemy = layout.enemyGrid
		val active = snapshot.status == MatchStatus.ACTIVE
		val myTurn = active && snapshot.isMyTurn
		val underFire = active && snapshot.opponentSeat in snapshot.actors
		val pulse = XclipsenMotion.lerp(TURN_PULSE_MIN, TURN_PULSE_MAX, XclipsenMotion.pulse(now))

		BattleshipPainter.water(context, own, BattleshipPainter.HIT, if (underFire) pulse else 0f)
		if (chrome.titles) BattleshipPainter.title(context, font, OWN_TITLE, own, chrome, underFire, OWN_HULL, OWN_WRECK, commentary.ownSunkSlots)
		if (chrome.labels) BattleshipPainter.coordinates(context, font, own, -1)
		drawOwnWaters(context, own, view, now)

		val pointer = if (active) pointerCell(enemy, battleCursor) else -1
		BattleshipPainter.water(context, enemy, BoardPainter.MARKER, if (myTurn) pulse else 0f)
		if (chrome.titles) BattleshipPainter.title(context, font, ENEMY_TITLE, enemy, chrome, myTurn, ENEMY_HULL, ENEMY_WRECK, view.enemySunkSlots)
		if (chrome.labels) BattleshipPainter.coordinates(context, font, enemy, pointer)
		val aim = if (snapshot.canAct && pointer >= 0 && view.outgoing[pointer] == BattleshipView.NONE) pointer else -1
		drawEnemyWaters(context, enemy, view, aim, now)
		if (keyboard && active) BattleshipPainter.brackets(context, enemy, battleCursor, BoardPainter.MARKER)

		if (chrome.log && commentary.log.isNotEmpty()) {
			val text = XclipsenControlRenderer.trimToWidth(font, commentary.log, layout.battleWidth)
			context.text(font, text, layout.battleCenterX - font.width(text) / 2, layout.logY, commentary.logColor, false)
		}
		// The enemy waters fade in when the battle begins.
		val intro = XclipsenMotion.progress(battleAt, XclipsenMotion.SLOW_MILLIS, now)
		if (intro < 1f) {
			val veil = XclipsenMotion.fade(XclipsenUiTokens.SURFACE_PANEL_BODY, 1f - XclipsenMotion.easeOutCubic(intro))
			context.fill(enemy.left - chrome.side, enemy.top - chrome.above, enemy.right + BattleshipLayout.FRAME, enemy.bottom + BattleshipLayout.FRAME, veil)
		}
	}

	private fun drawOwnWaters(context: GuiGraphicsExtractor, grid: BoardGrid, view: BattleshipView, now: Long) {
		for (mark in view.ownShips) BattleshipPainter.hull(context, grid, mark.ship, if (mark.sunk) OWN_WRECK else OWN_HULL)
		drawSinkFlash(context, grid, onEnemy = false, now)
		drawShots(context, grid, view.incoming, view.ownWreckCells, onEnemy = false, now)
		view.lastShot?.takeIf { !view.lastShotMine }?.let { BattleshipPainter.brackets(context, grid, cell(it.x, it.y), if (it.hit) LAST_HIT else LAST_MISS) }
		drawRipple(context, grid, onEnemy = false, now)
	}

	private fun drawEnemyWaters(context: GuiGraphicsExtractor, grid: BoardGrid, view: BattleshipView, aim: Int, now: Long) {
		for (cell in 0 until CELLS) {
			if (view.outgoing[cell] == BattleshipView.HIT && !view.enemyWreckCells[cell]) BoardPainter.cell(context, grid, cell, BattleshipPainter.HIT_WATER)
		}
		if (aim >= 0) {
			BattleshipPainter.band(context, grid, aim, AIM_BAND)
			BoardPainter.cell(context, grid, aim, BoardPainter.CELL_HOVER)
		}
		if (view.revealed.isNotEmpty()) {
			val reveal = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(revealAt, XclipsenMotion.SLOW_MILLIS, now))
			val color = XclipsenMotion.fade(REVEALED_HULL, reveal)
			for (ship in view.revealed) BattleshipPainter.hull(context, grid, ship, color)
		}
		for (ship in view.enemySunk) {
			// The newest wreck surfaces instead of popping up.
			val surfacing = if (sunkOnEnemy && ship == sunkShip) XclipsenMotion.easeOutCubic(XclipsenMotion.progress(sinkAt, XclipsenMotion.SLOW_MILLIS, now)) else 1f
			BattleshipPainter.hull(context, grid, ship, XclipsenMotion.fade(ENEMY_WRECK, surfacing))
		}
		drawSinkFlash(context, grid, onEnemy = true, now)
		drawShots(context, grid, view.outgoing, view.enemyWreckCells, onEnemy = true, now)
		if (view.pendingFire >= 0) {
			val strength = XclipsenMotion.lerp(PENDING_PULSE_MIN, 1f, XclipsenMotion.pulse(now, PENDING_PULSE_MILLIS))
			BattleshipPainter.reticle(context, grid, view.pendingFire, XclipsenMotion.fade(XclipsenUiTokens.TEXT_WHITE, strength))
		}
		if (aim >= 0) BattleshipPainter.reticle(context, grid, aim, AIM_RETICLE)
		view.lastShot?.takeIf { view.lastShotMine }?.let { BattleshipPainter.brackets(context, grid, cell(it.x, it.y), if (it.hit) LAST_HIT else LAST_MISS) }
		drawRipple(context, grid, onEnemy = true, now)
	}

	/** Misses as splashes, hits as fires, hits on wrecks as embers; the newest marker pops in. */
	private fun drawShots(context: GuiGraphicsExtractor, grid: BoardGrid, shots: IntArray, wrecks: BooleanArray, onEnemy: Boolean, now: Long) {
		val newest = if (impactOnEnemy == onEnemy) impactCell else -1
		val pop = popScale(impactAt, now)
		for (cell in 0 until CELLS) {
			val scale = if (cell == newest) pop else 1f
			when (shots[cell]) {
				BattleshipView.MISS -> BattleshipPainter.miss(context, grid, cell, scale)
				BattleshipView.HIT -> if (wrecks[cell]) BattleshipPainter.ember(context, grid, cell) else BattleshipPainter.fire(context, grid, cell, scale)
			}
		}
	}

	private fun drawRipple(context: GuiGraphicsExtractor, grid: BoardGrid, onEnemy: Boolean, now: Long) {
		if (impactCell < 0 || impactOnEnemy != onEnemy) return
		val progress = XclipsenMotion.progress(impactAt, XclipsenMotion.SLOW_MILLIS, now)
		if (progress < 1f) BattleshipPainter.ripple(context, grid, impactCell, if (impactHit) BattleshipPainter.HIT else BattleshipPainter.MISS, progress)
	}

	/** A warm flash over a ship that just sank. */
	private fun drawSinkFlash(context: GuiGraphicsExtractor, grid: BoardGrid, onEnemy: Boolean, now: Long) {
		val ship = sunkShip ?: return
		if (sunkOnEnemy != onEnemy) return
		val progress = XclipsenMotion.progress(sinkAt, XclipsenMotion.SLOW_MILLIS, now)
		if (progress >= 1f) return
		val color = XclipsenMotion.fade(SINK_FLASH, SINK_FLASH_ALPHA * (1f - XclipsenMotion.easeOutCubic(progress)))
		for (segment in 0 until ship.length) {
			val cell = if (ship.horizontal) cell(ship.x + segment, ship.y) else cell(ship.x, ship.y + segment)
			BoardPainter.cell(context, grid, cell, color)
		}
	}

	private fun fireAt(cell: Int, snapshot: MatchSnapshot, view: BattleshipView): JsonObject? {
		if (cell < 0 || !snapshot.canAct || view.outgoing[cell] != BattleshipView.NONE) return null
		battleCursor = cell
		return BattleshipRules.actionToJson(BattleshipAction.Fire(cell % SIZE, cell / SIZE))
	}

	// ---- Pointer and keys ----

	private fun trackMouse(x: Int, y: Int) {
		if (x == mouseX && y == mouseY) return
		if (mouseX != Int.MIN_VALUE) keyboard = false
		mouseX = x
		mouseY = y
		// The keyboard cursor follows the mouse, so switching to the keys continues from there.
		val enemyCell = layout.enemyGrid.cellAt(x, y)
		if (enemyCell >= 0) battleCursor = enemyCell
		val setupCell = layout.setupGrid.cellAt(x, y)
		if (setupCell >= 0) setupCursor = setupCell
	}

	private fun pointerCell(grid: BoardGrid, cursor: Int): Int = if (keyboard) cursor else grid.cellAt(mouseX, mouseY)

	private fun cursorAvailable(snapshot: MatchSnapshot, view: BattleshipView): Boolean =
		if (view.battle) snapshot.status == MatchStatus.ACTIVE else snapshot.canAct

	/**
	 * The first arrow press only shows the cursor. Steering the board also takes the keyboard focus away from a
	 * footer button, so Enter fires (or places) instead of pressing that button.
	 */
	private fun moveCursor(battle: Boolean, step: Int) {
		releaseWidgetFocus()
		if (!keyboard) {
			keyboard = true
			return
		}
		val cursor = if (battle) battleCursor else setupCursor
		val x = (cursor % SIZE + stepX(step)).coerceIn(0, SIZE - 1)
		val y = (cursor / SIZE + stepY(step)).coerceIn(0, SIZE - 1)
		if (battle) battleCursor = cell(x, y) else setupCursor = cell(x, y)
	}

	private fun widgetFocused(): Boolean {
		val focused = Minecraft.getInstance().gui.screen()?.focused as? AbstractWidget ?: return false
		return focused.visible && focused.active
	}

	private fun releaseWidgetFocus() {
		Minecraft.getInstance().gui.screen()?.focused = null
	}

	// ---- Animation bookkeeping ----

	private fun resetAnimations() {
		placedAt.fill(0L)
		battleAt = 0L
		revealAt = 0L
		impactAt = 0L
		impactCell = -1
		sinkAt = 0L
		sunkShip = null
	}

	private fun animate(before: BattleshipView, view: BattleshipView, now: Long) {
		if (!before.battle && view.battle) battleAt = now
		if (before.revealed.isEmpty() && view.revealed.isNotEmpty()) revealAt = now
		val shot = view.lastShot ?: return
		if (view.shotCount <= before.shotCount) return
		impactAt = now
		impactCell = cell(shot.x, shot.y)
		impactOnEnemy = view.lastShotMine
		impactHit = shot.hit
		if (shot.sunk) {
			sinkAt = now
			sunkOnEnemy = view.lastShotMine
			sunkShip = if (view.lastShotMine) view.enemySunkAt(impactCell) else view.ownShipAt(impactCell)?.ship
		}
	}

	private companion object {
		const val OWN_TITLE = "YOUR FLEET"
		const val ENEMY_TITLE = "ENEMY WATERS"
		val START_CELL = cell(SIZE / 2 - 1, SIZE / 2 - 1)

		const val STEP_UP = 0
		const val STEP_DOWN = 1
		const val STEP_LEFT = 2
		const val STEP_RIGHT = 3

		val OWN_HULL = BattleshipPainter.OWN_HULL
		val OWN_WRECK = BattleshipPainter.OWN_WRECK
		val ENEMY_HULL = BattleshipPainter.ENEMY_HULL
		val ENEMY_WRECK = BattleshipPainter.ENEMY_WRECK
		val OWN_HULL_HOVER = XclipsenMotion.lerpColor(OWN_HULL, XclipsenUiTokens.TEXT_WHITE, 0.25f)
		val GHOST_HULL = BattleshipPainter.withAlpha(BattleshipGame.FRIENDLY_COLOR, 0.5f)
		val BLOCKED_HULL = BattleshipPainter.withAlpha(BattleshipPainter.HIT, 0.45f)
		val PENDING_HULL = BattleshipPainter.withAlpha(OWN_HULL, 0.6f)
		val REVEALED_HULL = BattleshipPainter.withAlpha(ENEMY_HULL, 0.55f)
		val AIM_RETICLE = BattleshipPainter.withAlpha(XclipsenUiTokens.TEXT_WHITE, 0.85f)
		const val AIM_BAND = XclipsenUiTokens.SURFACE_HOVER
		// The last shot is framed in its own colour, so it never looks like the white keyboard cursor.
		val LAST_HIT = BattleshipPainter.withAlpha(BattleshipPainter.HIT, 0.9f)
		val LAST_MISS = BattleshipPainter.withAlpha(BattleshipPainter.MISS, 0.8f)
		const val SINK_FLASH = BattleshipPainter.HIT_CORE
		const val SINK_FLASH_ALPHA = 0.7f

		const val TURN_PULSE_MIN = 0.35f
		const val TURN_PULSE_MAX = 0.85f
		const val PENDING_PULSE_MIN = 0.45f
		const val PENDING_PULSE_MILLIS = 700L
		const val POP_START_SCALE = 0.55f
		const val RANDOM_STAGGER_MILLIS = 45L

		val SETUP_KEYS = setOf(InputConstants.KEY_R, InputConstants.KEY_X, InputConstants.KEY_C)

		fun popScale(start: Long, now: Long): Float =
			XclipsenMotion.lerp(POP_START_SCALE, 1f, XclipsenMotion.easeOutBack(XclipsenMotion.progress(start, XclipsenMotion.STANDARD_MILLIS, now)))

		fun direction(keyCode: Int): Int? = when (keyCode) {
			InputConstants.KEY_UP, InputConstants.KEY_W -> STEP_UP
			InputConstants.KEY_DOWN, InputConstants.KEY_S -> STEP_DOWN
			InputConstants.KEY_LEFT, InputConstants.KEY_A -> STEP_LEFT
			InputConstants.KEY_RIGHT, InputConstants.KEY_D -> STEP_RIGHT
			else -> null
		}

		fun stepX(step: Int): Int = when (step) {
			STEP_LEFT -> -1
			STEP_RIGHT -> 1
			else -> 0
		}

		fun stepY(step: Int): Int = when (step) {
			STEP_UP -> -1
			STEP_DOWN -> 1
			else -> 0
		}

		fun isConfirm(keyCode: Int): Boolean =
			keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER || keyCode == InputConstants.KEY_SPACE

		fun slotForKey(keyCode: Int): Int = when (keyCode) {
			in InputConstants.KEY_1 until InputConstants.KEY_1 + FLEET.size -> keyCode - InputConstants.KEY_1
			in InputConstants.KEY_NUMPAD1 until InputConstants.KEY_NUMPAD1 + FLEET.size -> keyCode - InputConstants.KEY_NUMPAD1
			else -> -1
		}
	}
}
