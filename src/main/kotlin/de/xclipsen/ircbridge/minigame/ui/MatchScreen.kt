package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.util.WeakHashMap

/**
 * The shared screen of every versus game: header, player bar with turn clock, the game's [BoardView] centred in
 * the remaining space, a status line and the footer actions. The board only renders and turns input into actions;
 * this screen submits them through the [MatchHandle] and keeps every text up to date.
 *
 * Keyboard: the board owns the keys. Enter, Space and keypad Enter press a footer button only while it shows the
 * keyboard focus (reached with Tab, where Resign comes last); opening the screen focuses nothing.
 */
class MatchScreen(
	private val parent: Screen?,
	private val controller: MinigameController,
	private val handle: MatchHandle,
	private val definition: VersusGameDefinition<*, *>,
) : Screen(Component.literal(definition.displayName)), MinigameUiScreen {
	private val board = boardFor(handle, definition)
	private val playerBar = MatchPlayerBar()
	private val listener = MinigameController.Listener(::onEvent)

	private var snapshot: MatchSnapshot = handle.snapshot
	private var synced: MatchSnapshot? = null
	private var scores: IntArray? = null
	private var box = WindowBox(0, 0, 0, 0)
	private var boardLeft = 0
	private var boardTop = 0
	private var boardRight = 0
	private var boardBottom = 0
	private var statusY = 0

	private var subtitle = ""
	private var status = MatchPresentation.Line("", MatchPresentation.Tone.NEUTRAL)
	private var statusText = ""
	private var resultShownAt = 0L
	private var footerText = ""
	private var footerError = false
	private var screenNotice: String? = null
	private var screenNoticeAt = 0L
	private var resignArmedAt = 0L
	private var leaving = false

	// Selection keys pressed and not released yet. Key repeats arrive as presses too, and a held Enter must not arm
	// and then confirm Resign once the repeat delay passes the minimum gap.
	private val heldSelectionKeys = HashSet<Int>(4)

	private lateinit var resignButton: XclipsenChipButton
	private lateinit var rematchButton: XclipsenChipButton
	private lateinit var hubButton: XclipsenChipButton

	val gameId: String get() = definition.id

	/** The screen to return to; a match screen never returns to another match screen. */
	internal val returnScreen: Screen? get() = parent

	override fun showsMatch(handle: MatchHandle): Boolean = handle === this.handle

	override fun init() {
		super.init()
		resignButton = addRenderableWidget(
			XclipsenChipButton(
				{ resignLabel() },
				::resignOrLeave,
				style = XclipsenChipButton.Style.DANGER,
				tooltip = "Resign a running game, or leave a finished match.",
			),
		)
		rematchButton = addRenderableWidget(
			XclipsenChipButton(
				{ MatchPresentation.rematchState(snapshot).label },
				{ handle.rematch() },
				selected = { MatchPresentation.rematchState(snapshot).highlighted },
				style = XclipsenChipButton.Style.PRIMARY,
			),
		)
		hubButton = addRenderableWidget(
			XclipsenChipButton.text("Hub", tooltip = "Back to the Minigame Hub; a running game keeps going.") { openHub() },
		)
		// Tab reaches Rematch and Hub before Resign.
		resignButton.tabOrderGroup = 1
		layoutAll()
		sync(handle.snapshot, playSounds = false)
	}

	// Vanilla focuses the first button when the screen opens after keyboard use; here Enter and Space start on the board.
	override fun setInitialFocus() = Unit

	override fun added() {
		super.added()
		controller.addListener(listener)
		heldSelectionKeys.clear()
	}

	override fun removed() {
		controller.removeListener(listener)
		super.removed()
	}

	override fun isPauseScreen(): Boolean = false

	override fun repositionElements() {
		layoutAll()
	}

	override fun onClose() {
		minecraft.gui.setScreen(parent)
	}

	override fun tick() {
		super.tick()
		sync(handle.snapshot, playSounds = true)
		refreshTexts()
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val now = XclipsenMotion.now()
		MinigameUi.drawFrame(context, font, width, height, box, title.string, subtitle)
		playerBar.render(context, font, now)
		context.enableScissor(boardLeft, boardTop, boardRight, boardBottom)
		board.render(context, font, snapshot, mouseX, mouseY, delta)
		context.disableScissor()
		drawStatus(context, now)
		XclipsenScreenChrome.drawStatus(
			context,
			font,
			footerText,
			box.innerLeft,
			MinigameUi.footerTextY(font, box),
			footerButtonsLeft() - box.innerLeft - XclipsenUiTokens.SPACING_SM,
			footerError,
		)
		super.extractRenderState(context, mouseX, mouseY, delta)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (super.mouseClicked(click, doubled)) return true
		// A click beside the footer returns the keyboard to the board: a button clicked earlier must not take Enter.
		clearFocus()
		val action = board.mouseClicked(click.x(), click.y(), click.button(), snapshot) ?: return false
		submit(action)
		return true
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		val key = input.key()
		if (input.isEscape || key == InputConstants.KEY_TAB || focused is EditBox) return super.keyPressed(input)
		val repeated = input.isSelection && !heldSelectionKeys.add(key)
		// Only a fresh press reaches a footer button; a repeat of a held key is swallowed there.
		if (input.isSelection && footerHasKeyboardFocus()) return repeated || super.keyPressed(input)
		// The board answers keyPressed before consumesKey (Ultimate Tic-Tac-Toe relies on that order).
		val action = board.keyPressed(key, snapshot)
		if (action != null || board.consumesKey(key, snapshot)) {
			// Steering or playing on the board takes the keyboard back from a footer button.
			clearFocus()
			action?.let(::submit)
			return true
		}
		// A button that holds the focus only from a click shows no focus, so Enter and Space do not press it.
		if (input.isSelection) return false
		return super.keyPressed(input)
	}

	override fun keyReleased(input: KeyEvent): Boolean {
		heldSelectionKeys.remove(input.key())
		return super.keyReleased(input)
	}

	/** A footer button shows the keyboard focus, exactly when the shared chip renderer draws its focus ring. */
	private fun footerHasKeyboardFocus(): Boolean {
		val button = focused as? AbstractWidget ?: return false
		return button.visible && button.active && minecraft.lastInputType.isKeyboard
	}

	private fun submit(action: JsonObject) {
		handle.submit(action)
		sync(handle.snapshot, playSounds = true)
	}

	private fun onEvent(event: MinigameController.Event) {
		when (event) {
			is MinigameController.Event.MatchChanged -> if (event.handle === handle) sync(event.current, playSounds = true)
			is MinigameController.Event.MatchClosed -> if (event.handle === handle && !leaving) {
				MinigameScreens.openHub(this, parent, controller, gameId, "The match was closed.")
			}
			is MinigameController.Event.Notice -> {
				screenNotice = event.message
				screenNoticeAt = XclipsenMotion.now()
				refreshTexts()
			}
			else -> Unit
		}
	}

	/** Applies a new snapshot: board animations, sounds, texts and button states. */
	private fun sync(next: MatchSnapshot, playSounds: Boolean) {
		val previous = synced
		if (previous === next) return
		synced = next
		snapshot = next
		scores = definition.scores(next)
		board.onSnapshotChanged(previous, next)
		if (playSounds) MatchPresentation.cueFor(previous, next)?.let(MinigameSounds::play)
		if (previous?.status == MatchStatus.ACTIVE && next.status != MatchStatus.ACTIVE) resultShownAt = XclipsenMotion.now()
		if (previous != null && previous.round != next.round) resignArmedAt = 0L
		if (box.width > 0) layoutFooter()
		refreshTexts()
	}

	private fun refreshTexts() {
		val now = XclipsenMotion.now()
		subtitle = MatchPresentation.subtitle(snapshot)
		status = MatchPresentation.status(snapshot, board.hint(snapshot), XclipsenMotion.step(now, THINKING_STEP_MILLIS, 4))
		statusText = XclipsenControlRenderer.trimToWidth(font, status.text, box.width - XclipsenUiTokens.SPACING_MD * 2)
		playerBar.refresh(font, snapshot, definition, scores, now)
		val notice = snapshot.notice?.takeIf { now - it.atMillis < MinigameUi.NOTICE_MILLIS }
		val ownNotice = screenNotice?.takeIf { now - screenNoticeAt < MinigameUi.NOTICE_MILLIS }
		val connection = if (snapshot.mode == MatchMode.ONLINE && snapshot.status == MatchStatus.ACTIVE && !controller.isOnline()) {
			"Connection lost · ${controller.connectionSummary(now)}"
		} else {
			null
		}
		footerText = notice?.message ?: ownNotice ?: connection ?: MatchPresentation.opponentNote(snapshot, now).orEmpty()
		footerError = notice?.error == true || (notice == null && ownNotice == null && connection != null)
	}

	private fun drawStatus(context: GuiGraphicsExtractor, now: Long) {
		val color = MinigameUi.toneColor(status.tone)
		val centerX = (box.left + box.right) / 2
		val text = statusText
		val progress = XclipsenMotion.progress(resultShownAt, XclipsenMotion.SLOW_MILLIS, now)
		if (progress < 1f && snapshot.finished) {
			val scale = XclipsenMotion.lerp(RESULT_START_SCALE, 1f, XclipsenMotion.easeOutBack(progress))
			MinigameUi.drawScaledCentered(context, font, text, centerX, statusY, scale, XclipsenMotion.fade(color, XclipsenMotion.easeOutCubic(progress)))
		} else {
			context.centeredText(font, text, centerX, statusY, color)
		}
	}

	private fun layoutAll() {
		box = MinigameUi.window(width, height, MinigameUi.MATCH_WIDTH, MinigameUi.MATCH_HEIGHT)
		val barTop = box.bodyTop + XclipsenUiTokens.SPACING_SM + 1
		playerBar.layout(box.innerLeft, barTop, box.innerRight, snapshot.mode)
		statusY = box.footerTop - XclipsenUiTokens.SPACING_SM - font.lineHeight - 1
		boardLeft = box.innerLeft
		boardRight = box.innerRight
		boardTop = barTop + playerBar.height + XclipsenUiTokens.SPACING_MD
		boardBottom = (statusY - XclipsenUiTokens.SPACING_SM - 1).coerceAtLeast(boardTop + 1)
		board.layout(boardLeft, boardTop, boardRight - boardLeft, boardBottom - boardTop)
		layoutFooter()
		refreshTexts()
	}

	private fun layoutFooter() {
		val rematch = MatchPresentation.rematchState(snapshot)
		rematchButton.visible = snapshot.finished
		rematchButton.active = rematch.enabled
		if (snapshot.finished) {
			XclipsenScreenChrome.layoutFooter(box.right, box.bottom, resignButton, rematchButton, hubButton)
		} else {
			XclipsenScreenChrome.layoutFooter(box.right, box.bottom, resignButton, hubButton)
		}
	}

	private fun footerButtonsLeft(): Int = resignButton.x

	private fun resignLabel(): String = when {
		snapshot.finished -> "Leave"
		XclipsenMotion.now() - resignArmedAt < MatchPresentation.RESIGN_CONFIRM_MILLIS -> "Confirm?"
		else -> "Resign"
	}

	private fun resignOrLeave() {
		if (snapshot.finished) {
			leaving = true
			handle.close()
			MinigameScreens.openHub(this, parent, controller, gameId)
			return
		}
		val now = XclipsenMotion.now()
		when (MatchPresentation.resignPress(now, resignArmedAt)) {
			MatchPresentation.ResignPress.ARM -> resignArmedAt = now
			MatchPresentation.ResignPress.IGNORE -> Unit
			MatchPresentation.ResignPress.CONFIRM -> {
				resignArmedAt = 0L
				handle.resign()
				sync(handle.snapshot, playSounds = true)
			}
		}
	}

	private fun openHub() {
		MinigameScreens.openHub(this, parent, controller, gameId)
	}

	private companion object {
		const val THINKING_STEP_MILLIS = 400L
		const val RESULT_START_SCALE = 0.8f

		/**
		 * Boards by match, so UI state in progress (e.g. Battleship's fleet placement) survives leaving the match
		 * screen for the hub and coming back. The keys are weak: a board is dropped together with its match handle.
		 */
		val boards = WeakHashMap<MatchHandle, BoardView>()

		fun boardFor(handle: MatchHandle, definition: VersusGameDefinition<*, *>): BoardView = boards.getOrPut(handle) { definition.createBoard() }
	}
}
