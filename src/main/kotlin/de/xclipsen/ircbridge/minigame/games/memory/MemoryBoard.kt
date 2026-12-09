package de.xclipsen.ircbridge.minigame.games.memory

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryLayout
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs
import kotlin.math.floor

/**
 * The Memory [BoardView]: a table of violet cards that turn over to show Minecraft items. The first card of a turn
 * is edged in the flipping seat's colour, a mismatch turns red and stays readable for a moment before it turns back,
 * and a pair fades into its taker's colour with a rising "+1". Hovered cards lift on your turn, a pending online flip
 * freezes part-turned, the newest pair carries a dot and the winner's cards glow at the end. Arrows/WASD move a
 * keyboard cursor, Enter or Space flips.
 */
class MemoryBoard : BoardView {
	private val grid = BoardGrid(MemoryLayout.DEFAULT.cols, MemoryLayout.DEFAULT.rows, gap = CARD_GAP)
	private val painter = MemoryCardPainter()
	private val motion = MemoryCardMotion()
	private var areaLeft = 0
	private var areaTop = 0
	private var areaWidth = 0
	private var areaHeight = 0

	// Keyboard cursor; it hides as soon as the mouse moves and then follows the hovered card.
	private var cursor = centreCard(grid.cols, grid.rows)
	private var cursorVisible = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE
	private var hoverCard = NONE
	private var hoverAt = 0L
	private var rejectedCard = NONE
	private var rejectedAt = 0L

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		areaLeft = left
		areaTop = top
		areaWidth = width
		areaHeight = height
		fitGrid()
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		val view = MemoryView.of(current)
		ensureGrid(view)
		if (previous == null || previous.round != current.round) {
			motion.clear()
			rejectedCard = NONE
			if (current.status == MatchStatus.ACTIVE && view.lastPair == null && view.cards.all { it < 0 }) motion.deal(XclipsenMotion.now())
			return
		}
		motion.update(MemoryView.parse(previous), view, XclipsenMotion.now())
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = MemoryView.of(snapshot)
		ensureGrid(view)
		val now = XclipsenMotion.now()
		trackMouse(mouseX, mouseY)
		val target = targetCard(snapshot, view)
		if (target != hoverCard) {
			hoverCard = target
			hoverAt = now
		}
		BoardPainter.frame(context, grid, padding = FRAME_PADDING)
		val pulse = XclipsenMotion.pulse(now)
		for (card in 0 until view.count) drawCard(context, snapshot, view, card, target, pulse, now)
		drawScore(context, font, now)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		val card = cardAt(floor(mouseX).toInt(), floor(mouseY).toInt())
		if (card < 0) return null
		cursor = card
		cursorVisible = false
		return actionFor(card, snapshot)
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (snapshot.status != MatchStatus.ACTIVE) return null
		val dx = stepX(keyCode)
		val dy = stepY(keyCode)
		if (dx != 0 || dy != 0) {
			moveCursor(dx, dy)
			return null
		}
		return if (isFlipKey(keyCode) && cursorVisible) actionFor(cursor, snapshot) else null
	}

	// Arrows only steer the table while a game runs; afterwards they move focus between the footer buttons again.
	// Enter and Space belong to the table only while its cursor shows (a footer button showing the keyboard focus keeps them).
	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean =
		snapshot.status == MatchStatus.ACTIVE && (stepX(keyCode) != 0 || stepY(keyCode) != 0 || (isFlipKey(keyCode) && cursorVisible))

	override fun hint(snapshot: MatchSnapshot): String {
		val view = MemoryView.of(snapshot)
		val pair = view.lastPair
		return when {
			view.firstCard >= 0 -> "now find its match"
			pair != null && pair.matched && pair.seat == snapshot.mySeat && view.revealed.isEmpty() -> "a pair! Flip another card"
			else -> "click a card to flip it, or arrows + Enter"
		}
	}

	private fun actionFor(card: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct) return null
		if (!MemoryView.of(snapshot).isLegal(card)) {
			rejectedCard = card
			rejectedAt = XclipsenMotion.now()
			return null
		}
		return jsonObjectOf("card" to card)
	}

	// ── Layout and input state ───────────────────────────────────────────────

	private fun fitGrid() {
		// Room for the frame's border and the halo around hovered cards.
		val inset = FRAME_PADDING + 1
		grid.fit(areaLeft + inset, areaTop + inset, areaWidth - inset * 2, areaHeight - inset * 2, maxCell = MAX_CELL, minCell = MIN_CELL)
		painter.resize(grid.cellSize, Minecraft.getInstance().window.guiScale)
	}

	/** Adopts the table size of the view (the `pairs` option) once, not per frame. */
	private fun ensureGrid(view: MemoryView) {
		if (view.cols == grid.cols && view.rows == grid.rows) return
		grid.resize(view.cols, view.rows)
		fitGrid()
		cursor = centreCard(view.cols, view.rows)
		cursorVisible = false
	}

	private fun centreCard(cols: Int, rows: Int): Int = (rows / 2) * cols + cols / 2

	/** The card under a point, or -1; cards pushed outside the board area on tiny windows are clipped, so they never count. */
	private fun cardAt(x: Int, y: Int): Int {
		if (x < areaLeft || y < areaTop || x >= areaLeft + areaWidth || y >= areaTop + areaHeight) return NONE
		return grid.cellAt(x, y)
	}

	private fun trackMouse(mouseX: Int, mouseY: Int) {
		if (mouseX == lastMouseX && mouseY == lastMouseY) return
		lastMouseX = mouseX
		lastMouseY = mouseY
		cursorVisible = false
		val hovered = cardAt(mouseX, mouseY)
		if (hovered >= 0) cursor = hovered
	}

	/** The legal card the player points at (keyboard cursor or mouse) while they may flip, else -1. */
	private fun targetCard(snapshot: MatchSnapshot, view: MemoryView): Int {
		if (!snapshot.canAct) return NONE
		val card = if (cursorVisible) cursor else cardAt(lastMouseX, lastMouseY)
		return if (view.isLegal(card)) card else NONE
	}

	/** The first press only reveals the cursor where the mouse last was; later presses move it, clamped to the table. */
	private fun moveCursor(dx: Int, dy: Int) {
		if (!cursorVisible) {
			cursorVisible = true
			return
		}
		val col = (cursor % grid.cols + dx).coerceIn(0, grid.cols - 1)
		val row = (cursor / grid.cols + dy).coerceIn(0, grid.rows - 1)
		cursor = row * grid.cols + col
	}

	private fun stepX(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_LEFT, InputConstants.KEY_A -> -1
		InputConstants.KEY_RIGHT, InputConstants.KEY_D -> 1
		else -> 0
	}

	private fun stepY(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_UP, InputConstants.KEY_W -> -1
		InputConstants.KEY_DOWN, InputConstants.KEY_S -> 1
		else -> 0
	}

	private fun isFlipKey(keyCode: Int): Boolean =
		keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER || keyCode == InputConstants.KEY_SPACE

	// ── Drawing ──────────────────────────────────────────────────────────────

	/**
	 * One card: works out what it shows (face, back, or a face that is already face-down but still held), how far it
	 * is turned, and draws it about its centre with any lift, squash and halo.
	 */
	private fun drawCard(context: GuiGraphicsExtractor, snapshot: MatchSnapshot, view: MemoryView, card: Int, target: Int, pulse: Float, now: Long) {
		val col = card % grid.cols
		val row = card / grid.cols
		val deal = motion.dealScale(col, row, now)
		if (deal <= 0f) return
		val left = grid.cellLeft(col)
		val top = grid.cellTop(row)

		val value = view.cards[card]
		val ghost = if (value < 0) motion.ghost(card, now) else NONE
		val pending = card == view.pendingCard
		// [turn] runs from back (0) to face (1), resting cards sit at either end; the card is edge-on half way. A flip
		// awaiting the server freezes part-way, and the confirmed flip continues from there.
		val turn = when {
			value >= 0 -> motion.flipUp(card, now)
			ghost >= 0 -> 1f - motion.flipDown(card, now)
			pending -> MemoryCardMotion.PENDING_TURN
			else -> 1f
		}
		val shown = when {
			value >= 0 && turn >= 0.5f -> value
			ghost >= 0 && turn >= 0.5f -> ghost
			else -> NONE
		}
		val hover = if (card == target) XclipsenMotion.easeOutCubic(XclipsenMotion.progress(hoverAt, XclipsenMotion.FAST_MILLIS, now)) else 0f
		val squash = abs(2f * turn - 1f).coerceAtLeast(MIN_SQUASH)
		val lift = deal * (1f + FLIP_LIFT * (1f - abs(2f * turn - 1f)) + HOVER_LIFT * hover)

		val pose = context.pose()
		val transformed = lift != 1f || squash != 1f
		if (transformed) {
			val centerX = left + grid.cellSize / 2f
			val centerY = top + grid.cellSize / 2f
			pose.pushMatrix()
			pose.translate(centerX, centerY)
			pose.scale(squash * lift, lift)
			pose.translate(-centerX, -centerY)
		}
		val halo = haloColor(snapshot, view, card, target, hover, pending, pulse, now)
		if (halo != 0) painter.halo(context, left, top, halo)
		if (shown < 0) {
			painter.back(context, left, top, if (pending) 1f else hover)
		} else {
			drawFace(context, view, card, shown, held = value < 0, left, top, now)
		}
		if (transformed) pose.popMatrix()
	}

	private fun drawFace(context: GuiGraphicsExtractor, view: MemoryView, card: Int, value: Int, held: Boolean, left: Int, top: Int, now: Long) {
		val owner = view.matchedBy[card]
		val pair = view.lastPair
		when {
			owner >= 0 -> {
				val fill = XclipsenMotion.lerpColor(MemoryGame.CARD_FACE, MATCHED_FILL[owner], motion.matched(card, now))
				painter.face(context, left, top, value, fill, MemoryGame.seatColor(owner))
				if (pair != null && pair.matched && card in pair) painter.cornerDot(context, left, top, NEWEST_PAIR_DOT)
			}
			held -> painter.face(context, left, top, value, MemoryGame.CARD_FACE, MISMATCH)
			view.showsMismatch && card in view.revealed -> {
				// The edge turns from the flipping seat's colour to red once the second card shows.
				val from = pair?.takeIf { card in it }?.let { MemoryGame.seatColor(it.seat) } ?: MemoryGame.CARD_FACE
				painter.face(context, left, top, value, MemoryGame.CARD_FACE, XclipsenMotion.lerpColor(from, MISMATCH, motion.mismatch(now)))
			}
			card == view.firstCard && view.turn >= 0 -> painter.face(context, left, top, value, MemoryGame.CARD_FACE, MemoryGame.seatColor(view.turn))
			else -> painter.face(context, left, top, value, MemoryGame.CARD_FACE, MemoryGame.CARD_FACE)
		}
	}

	/** The ring around a card, strongest first: rejected click, keyboard cursor, pending flip, hover, winner's glow. */
	private fun haloColor(snapshot: MatchSnapshot, view: MemoryView, card: Int, target: Int, hover: Float, pending: Boolean, pulse: Float, now: Long): Int {
		if (card == rejectedCard) {
			val rejected = XclipsenMotion.progress(rejectedAt, XclipsenMotion.SLOW_MILLIS, now)
			if (rejected < 1f) return XclipsenMotion.fade(XclipsenUiTokens.NEBULA_DANGER, 1f - rejected)
		}
		if (cursorVisible && card == cursor && snapshot.status == MatchStatus.ACTIVE) return BoardPainter.MARKER
		if (pending) return XclipsenMotion.fade(BoardPainter.MARKER, XclipsenMotion.lerp(PENDING_MIN_ALPHA, 1f, pulse))
		if (card == target) return XclipsenMotion.fade(BoardPainter.MARKER, HOVER_HALO_ALPHA * hover)
		val owner = view.matchedBy[card]
		if (view.highlighted[card] && owner >= 0) {
			return XclipsenMotion.fade(MemoryGame.seatColor(owner), XclipsenMotion.lerp(GLOW_MIN_ALPHA, GLOW_MAX_ALPHA, pulse))
		}
		return 0
	}

	/** The "+1" of the newest pair: it rises from the second card in the scorer's colour and fades out. */
	private fun drawScore(context: GuiGraphicsExtractor, font: Font, now: Long) {
		val progress = motion.scoreProgress(now)
		val card = motion.scoreCard
		if (progress < 0f || card !in 0 until grid.cellCount) return
		val alpha = if (progress < SCORE_FADE_FROM) 1f else 1f - (progress - SCORE_FADE_FROM) / (1f - SCORE_FADE_FROM)
		if (alpha < MIN_TEXT_ALPHA) return
		val rise = XclipsenMotion.easeOutCubic(progress) * grid.cellSize * SCORE_RISE_SHARE
		val x = grid.centerXOf(card) - font.width(SCORE_TEXT) / 2f
		val y = grid.centerYOf(card) - font.lineHeight / 2f - rise
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(x, y)
		context.text(font, SCORE_TEXT, 0, 0, XclipsenMotion.fade(MemoryGame.seatColor(motion.scoreSeat), alpha), true)
		pose.popMatrix()
	}

	private companion object {
		const val NONE = -1
		const val CARD_GAP = 3
		const val FRAME_PADDING = 4
		const val MAX_CELL = 52
		const val MIN_CELL = 8

		/** A turning card rises towards the viewer by this share at its edge-on point. */
		const val FLIP_LIFT = 0.08f
		const val HOVER_LIFT = 0.05f
		const val MIN_SQUASH = 0.04f

		const val PENDING_MIN_ALPHA = 0.35f
		const val HOVER_HALO_ALPHA = 0.7f
		const val GLOW_MIN_ALPHA = 0.3f
		const val GLOW_MAX_ALPHA = 0.9f

		const val SCORE_TEXT = "+1"
		const val SCORE_RISE_SHARE = 0.55f
		const val SCORE_FADE_FROM = 0.45f
		const val MIN_TEXT_ALPHA = 0.05f

		/** Mismatches use the shared Nebula danger red, so they read like every other "no" in the UI. */
		const val MISMATCH = XclipsenUiTokens.NEBULA_DANGER

		/** The newest pair's dot, light enough for the dark matched tiles; follows the configured accent. */
		val NEWEST_PAIR_DOT: Int get() = XclipsenMotion.fade(BoardPainter.MARKER, 0.8f)

		/** Matched tiles: the dark base with a fifth of the taker's colour. */
		val MATCHED_FILL = IntArray(2) { seat -> XclipsenMotion.lerpColor(MemoryGame.MATCHED_FACE, MemoryGame.seatColor(seat), 0.22f) }
	}
}
