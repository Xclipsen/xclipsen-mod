package de.xclipsen.ircbridge.minigame.games.rps

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsMotion.Phase
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsView.Outcome
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs

/**
 * The Rock Paper Scissors [BoardView]. An arena shows your card (left, cyan) and the opponent's (right, coral) with
 * score pips and a caption; below it the [history][RockPaperScissorsHistory] of past rounds and the three choice
 * [tiles][RockPaperScissorsTiles]. Your card previews the tile you point at as a ghost, the opponent's face-down card
 * shows a check once they have locked in, and every resolved round plays out as a reveal ([RockPaperScissorsMotion]).
 */
class RockPaperScissorsBoard : BoardView {
	private val layout = RockPaperScissorsLayout()
	private val motion = RockPaperScissorsMotion()
	private val painter = RockPaperScissorsPainter()
	private val tiles = RockPaperScissorsTiles(layout, painter)
	private val history = RockPaperScissorsHistory(layout, painter)
	private val mine = CardBox()
	private val theirs = CardBox()
	private val caption = FittedText()
	private var versusWidth = 0

	override fun layout(left: Int, top: Int, width: Int, height: Int) {
		val minecraft = Minecraft.getInstance()
		val font = minecraft.font
		val labelWidth = CHOICES.maxOf { font.width(it.label) }
		tiles.measure(font)
		versusWidth = font.width(VERSUS)
		layout.fit(left, top, width, height, font.lineHeight, minecraft.window.guiScale, labelWidth, font.width(WIDEST_KEY))
		painter.resize(layout, font)
	}

	override fun onSnapshotChanged(previous: MatchSnapshot?, current: MatchSnapshot) {
		if (previous == null || previous.round != current.round) {
			motion.clear()
			tiles.clearPress()
			return
		}
		val after = RockPaperScissorsView.of(current)
		motion.update(RockPaperScissorsView.parse(previous), after, current.finished || after.decided, XclipsenMotion.now())
	}

	override fun render(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, partialTick: Float) {
		val view = RockPaperScissorsView.of(snapshot)
		val now = XclipsenMotion.now()
		tiles.track(snapshot, mouseX, mouseY, now)
		motion.advance(view, snapshot.finished, now)
		if (layout.showCards) drawArena(context, font, snapshot, view, now)
		if (layout.showArena) drawCaption(context, font, snapshot, view)
		if (layout.showHistory) history.draw(context, font, view, motion, mouseX, mouseY)
		tiles.draw(context, font, snapshot, view, now)
		painter.flushOverlays(context)
	}

	override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, snapshot: MatchSnapshot): JsonObject? {
		if (button != InputConstants.MOUSE_BUTTON_LEFT) return null
		val tile = tiles.clicked(mouseX, mouseY)
		return if (tile >= 0) choose(tile, snapshot) else null
	}

	override fun keyPressed(keyCode: Int, snapshot: MatchSnapshot): JsonObject? {
		if (snapshot.status != MatchStatus.ACTIVE) return null
		val tile = tiles.keyPressed(keyCode)
		return if (tile >= 0) choose(tile, snapshot) else null
	}

	override fun consumesKey(keyCode: Int, snapshot: MatchSnapshot): Boolean = snapshot.status == MatchStatus.ACTIVE && tiles.usesKey(keyCode)

	override fun hint(snapshot: MatchSnapshot): String = RockPaperScissorsView.of(snapshot).hint

	/** A pick is only sent while you may act; the match screen submits it (and keeps it pending online). */
	private fun choose(tile: Int, snapshot: MatchSnapshot): JsonObject? {
		if (!snapshot.canAct) return null
		tiles.press(tile, XclipsenMotion.now())
		return jsonObjectOf("choice" to CHOICES[tile].id)
	}

	// ── Arena ────────────────────────────────────────────────────────────────

	private fun drawArena(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: RockPaperScissorsView, now: Long) {
		BoardPainter.frame(context, layout.arenaLeft, layout.arenaTop, layout.arenaRight, layout.arenaBottom)
		val last = view.last
		if (last == null) {
			drawRound(context, font, snapshot, view, squash = 1f, now)
		} else {
			when (motion.phase) {
				Phase.BUILD_UP -> {
					val rise = motion.bob * layout.cardHeight * BOB_SHARE
					place(mine, 0, 1f, motion.minePop(now), rise)
					painter.face(context, font, mine, last.mine, RockPaperScissorsGame.YOU_COLOR)
					place(theirs, 1, 1f, 1f, rise)
					painter.back(context, font, theirs, motion.readyPop(now), waitingStep = NONE)
				}
				Phase.FLIP -> {
					place(mine, 0, 1f, motion.minePop(now), 0f)
					painter.face(context, font, mine, last.mine, RockPaperScissorsGame.YOU_COLOR)
					place(theirs, 1, turnSquash(motion.flip), 1f, 0f)
					if (motion.flip < 0.5f) {
						painter.back(context, font, theirs, motion.readyPop(now), waitingStep = NONE)
					} else {
						painter.face(context, font, theirs, last.theirs, RockPaperScissorsGame.RIVAL_COLOR)
					}
				}
				Phase.RESULT -> drawResult(context, font, snapshot, last, squash = 1f, now)
				Phase.RESET -> if (motion.showsResult) {
					drawResult(context, font, snapshot, last, turnSquash(motion.reset), now)
				} else {
					drawRound(context, font, snapshot, view, turnSquash(motion.reset), now)
				}
				Phase.CURRENT -> drawRound(context, font, snapshot, view, squash = 1f, now)
			}
		}
		drawPips(context, view, now)
		drawCenterMark(context, font, view)
	}

	/** Both choices of [round] face-up; once settled the winner's card punches out with a halo and the loser's dims. */
	private fun drawResult(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, round: RockPaperScissorsView.Round, squash: Float, now: Long) {
		val winner = when (round.outcome) {
			Outcome.WON -> 0
			Outcome.LOST -> 1
			Outcome.TIE -> NONE
		}
		val decorated = squash >= 1f && winner != NONE
		val punch = if (decorated) 1f + PUNCH_SCALE * motion.punch else 1f
		place(mine, 0, squash, if (winner == 0) punch else 1f, 0f)
		place(theirs, 1, squash, if (winner == 1) punch else 1f, 0f)
		if (decorated) {
			// A finished match keeps the deciding card glowing; during play the halo just stays lit until the turn-over.
			val strength = if (snapshot.finished) XclipsenMotion.lerp(GLOW_MIN, GLOW_MAX, XclipsenMotion.pulse(now)) else GLOW_MAX
			val color = XclipsenMotion.fade(RockPaperScissorsPainter.sideColor(winner), strength * motion.result)
			painter.halo(context, if (winner == 0) mine else theirs, HALO_WIDTH, color)
		}
		painter.face(context, font, mine, round.mine, RockPaperScissorsGame.YOU_COLOR)
		painter.face(context, font, theirs, round.theirs, RockPaperScissorsGame.RIVAL_COLOR)
		if (decorated) painter.dim(if (winner == 0) theirs else mine, XclipsenMotion.fade(RockPaperScissorsPainter.VEIL, LOSER_DIM * motion.result))
	}

	/** The running round: your pick, the ghost of the tile you point at, or the empty slot; the opponent's back. */
	private fun drawRound(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: RockPaperScissorsView, squash: Float, now: Long) {
		val active = snapshot.status == MatchStatus.ACTIVE
		val choice = if (active) view.myChoice else null
		val target = tiles.target
		val pulse = XclipsenMotion.pulse(now)
		when {
			choice != null -> {
				place(mine, 0, squash, if (squash < 1f) 1f else motion.minePop(now), 0f)
				if (view.pending) painter.halo(context, mine, HALO_WIDTH, XclipsenMotion.fade(RockPaperScissorsGame.YOU_COLOR, XclipsenMotion.lerp(GLOW_MIN, GLOW_MAX, pulse)))
				painter.face(context, font, mine, choice, RockPaperScissorsGame.YOU_COLOR)
				if (view.pending) painter.dim(mine, PENDING_VEIL)
			}
			target != NONE -> {
				place(mine, 0, squash, XclipsenMotion.lerp(GHOST_FROM, 1f, tiles.hover(now)), 0f)
				painter.face(context, font, mine, CHOICES[target], RockPaperScissorsGame.YOU_COLOR)
				painter.dim(mine, GHOST_VEIL)
			}
			else -> {
				place(mine, 0, squash, 1f, 0f)
				val outline = if (active && snapshot.canAct) XclipsenMotion.fade(RockPaperScissorsGame.YOU_COLOR, XclipsenMotion.lerp(GLOW_MIN, GLOW_MAX, pulse)) else BoardPainter.GRID_LINE
				painter.slot(context, font, mine, outline)
			}
		}
		place(theirs, 1, squash, 1f, 0f)
		val ready = active && view.opponentReady
		val waiting = if (active && !ready) XclipsenMotion.step(now, DOT_STEP_MILLIS, 3) else NONE
		painter.back(context, font, theirs, if (ready) motion.readyPop(now) else 0f, waiting)
	}

	/** Score pips under each card; a point won in a reveal appears with the flip and pops in. */
	private fun drawPips(context: GuiGraphicsExtractor, view: RockPaperScissorsView, now: Long) {
		val count = view.winsNeeded.coerceAtMost(MAX_PIPS)
		val size = RockPaperScissorsLayout.PIP_SIZE
		val spacing = RockPaperScissorsLayout.PIP_SPACING
		val rowWidth = count * size + (count - 1) * spacing
		val scorer = when (view.last?.outcome) {
			Outcome.WON -> 0
			Outcome.LOST -> 1
			else -> NONE
		}
		val top = layout.pipTop.toFloat()
		for (side in 0..1) {
			val shown = view.scores[side] - if (side == scorer && motion.hidesNewest) 1 else 0
			val left = layout.cardLeft[side] + (layout.cardWidth - rowWidth) / 2
			for (index in 0 until count) {
				val x = (left + index * (size + spacing)).toFloat()
				if (index >= shown) {
					BoardPainter.roundedRect(context, x, top, x + size, top + size, 1f, BoardPainter.GRID_LINE)
					BoardPainter.roundedRect(context, x + 1f, top + 1f, x + size - 1f, top + size - 1f, 0f, BoardPainter.BOARD_BACKGROUND)
					continue
				}
				val half = size * (if (side == scorer && index == shown - 1) motion.pipPop(now) else 1f) / 2f
				val centerX = x + size / 2f
				val centerY = top + size / 2f
				BoardPainter.roundedRect(context, centerX - half, centerY - half, centerX + half, centerY + half, 1f, RockPaperScissorsPainter.sideColor(side))
			}
		}
	}

	/** "VS" between the cards, or after a reveal an arrow towards the round's winner ("=" for a tie). */
	private fun drawCenterMark(context: GuiGraphicsExtractor, font: Font, view: RockPaperScissorsView) {
		val last = view.last
		if (last == null || !motion.showsResult) {
			context.text(font, VERSUS, layout.centerX - versusWidth / 2, layout.cardCenterY - font.lineHeight / 2, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			return
		}
		val centerX = layout.centerX.toFloat()
		val centerY = layout.cardCenterY.toFloat()
		val size = (RockPaperScissorsLayout.centerGap(layout.cardWidth) * MARK_SHARE).coerceIn(MIN_MARK, MAX_MARK)
		val thickness = (size * MARK_STROKE_SHARE).coerceAtLeast(1.5f)
		val color = XclipsenMotion.fade(RockPaperScissorsPainter.outcomeColor(last.outcome), motion.result)
		when (last.outcome) {
			Outcome.WON -> painter.arrow(context, centerX, centerY, size, pointsLeft = true, thickness, color)
			Outcome.LOST -> painter.arrow(context, centerX, centerY, size, pointsLeft = false, thickness, color)
			Outcome.TIE -> {
				BoardPainter.line(context, centerX - size, centerY - size * TIE_BAR_OFFSET, centerX + size, centerY - size * TIE_BAR_OFFSET, thickness, color)
				BoardPainter.line(context, centerX - size, centerY + size * TIE_BAR_OFFSET, centerX + size, centerY + size * TIE_BAR_OFFSET, thickness, color)
			}
		}
	}

	/** The round being revealed or played, or the result on display in the colour of who scored, faded in after the flip. */
	private fun drawCaption(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: RockPaperScissorsView) {
		val last = view.last
		val text: String
		var color = XclipsenUiTokens.NEBULA_TEXT_MUTED
		when {
			last != null && motion.hidesNewest -> text = last.heading
			last != null && motion.showsResult -> {
				text = last.caption
				color = XclipsenMotion.fade(RockPaperScissorsPainter.outcomeColor(last.outcome), motion.result.coerceAtLeast(MIN_TEXT_ALPHA))
			}
			snapshot.finished -> return
			else -> text = view.roundCaption
		}
		val maxWidth = layout.arenaRight - layout.arenaLeft - RockPaperScissorsLayout.ARENA_PADDING * 2
		val fitted = caption.fit(font, text, maxWidth)
		context.text(font, fitted, layout.centerX - caption.width / 2, layout.captionY, color, false)
	}

	private fun place(box: CardBox, side: Int, squash: Float, scale: Float, rise: Float) {
		box.place(layout.cardLeft[side], layout.cardTop, layout.cardWidth, layout.cardHeight, squash, scale, rise)
	}

	/** Width factor of a card turned by [turn] 0..1: flat at both ends, edge-on half way. */
	private fun turnSquash(turn: Float): Float = abs(2f * turn - 1f).coerceAtLeast(MIN_SQUASH)

	/** A caption trimmed to a width, recomputed only when the text or the width changes. */
	private class FittedText {
		private var source: String? = null
		private var maxWidth = -1
		private var text = ""
		var width: Int = 0
			private set

		fun fit(font: Font, source: String, maxWidth: Int): String {
			if (source !== this.source || maxWidth != this.maxWidth) {
				this.source = source
				this.maxWidth = maxWidth
				text = XclipsenNebulaChrome.trim(font, source, maxWidth)
				width = font.width(text)
			}
			return text
		}
	}

	private companion object {
		const val NONE = -1
		const val VERSUS = "VS"
		const val WIDEST_KEY = "3"
		val CHOICES: List<RpsChoice> = RpsChoice.entries

		val GHOST_VEIL = XclipsenMotion.fade(RockPaperScissorsPainter.VEIL, 0.55f)
		val PENDING_VEIL = XclipsenMotion.fade(RockPaperScissorsPainter.VEIL, 0.3f)
		const val LOSER_DIM = 0.5f
		const val GHOST_FROM = 0.94f
		const val MIN_SQUASH = 0.02f

		const val BOB_SHARE = 0.08f
		const val PUNCH_SCALE = 0.08f
		const val HALO_WIDTH = 2f
		const val GLOW_MIN = 0.35f
		const val GLOW_MAX = 0.9f
		const val DOT_STEP_MILLIS = 280L
		const val MAX_PIPS = 9
		const val MIN_TEXT_ALPHA = 0.1f

		const val MARK_SHARE = 0.16f
		const val MIN_MARK = 4f
		const val MAX_MARK = 8f
		const val MARK_STROKE_SHARE = 0.3f
		const val TIE_BAR_OFFSET = 0.4f
	}
}
