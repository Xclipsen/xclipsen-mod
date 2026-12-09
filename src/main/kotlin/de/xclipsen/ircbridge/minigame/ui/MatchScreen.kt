package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenAccentPalette
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenPickerBounds
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.client.MinigameUiScreen
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent

/**
 * The shared screen of every versus game on the Nebula sub-screen base: the detail canvas holds the player bar with
 * the turn clock, the game's [BoardView] and the status line; the footer holds Hub, Resign (or Leave once the match is
 * over) and Rematch, and its status line shows notices and the opponent's state. The board only renders and turns
 * input into actions; this screen submits them through the [MatchHandle] and keeps every text up to date.
 *
 * Back, Escape and Hub return to the hub (or whatever opened the match) and leave a running match running; the hub
 * offers Continue. Only Resign ends it: a two-step action that ignores a confirming press within
 * [MatchPresentation.RESIGN_MIN_GAP_MILLIS] (a double click or a held key) and disarms after
 * [MatchPresentation.RESIGN_CONFIRM_MILLIS].
 *
 * Keyboard: the board owns the keys, and Tab is the only way into the footer (Hub comes before Resign). While a footer
 * button shows that keyboard focus, Enter, Space and keypad Enter press it; a held key's repeats never do. Otherwise
 * every key stays with the board, and an arrow key the board does not use never moves the focus. Opening the screen
 * focuses nothing.
 */
class MatchScreen(
	parent: Screen?,
	private val controller: MinigameController,
	private val handle: MatchHandle,
	private val definition: VersusGameDefinition<*, *>,
) : XclipsenNebulaSubScreen(parent, controller.mod, ConfigSection.MINIGAMES, definition.displayName, hasList = false), MinigameUiScreen {
	private val board = MatchBoards.boardFor(handle, definition)
	private val playerBar = MatchPlayerBar()
	private val listener = MinigameController.Listener(::onEvent)
	private val canvas = Canvas()

	private var snapshot: MatchSnapshot = handle.snapshot
	private var synced: MatchSnapshot? = null
	private var scores: IntArray? = null
	private var rematch = MatchPresentation.rematchState(handle.snapshot)
	private var laidOut: XclipsenPickerBounds? = null
	private var boardLeft = 0
	private var boardTop = 0
	private var boardRight = 0
	private var boardBottom = 0
	private var statusY = 0
	private var centerX = 0
	private var statusWidth = 0

	private var status = MatchPresentation.Line("", MatchPresentation.Tone.NEUTRAL)
	private var statusText = ""
	private var statusTextWidth = 0
	/** The status line's muted note with its separator (" · Unrated"), or empty. */
	private var statusNote = ""
	private var statusNoteWidth = 0
	private var resultShownAt = 0L
	private var screenNotice: String? = null
	private var screenNoticeAt = 0L
	private var leaving = false

	// Selection keys pressed and not released yet. Key repeats arrive as presses too, and a held Enter must not arm
	// and then confirm Resign once the repeat delay passes the minimum gap.
	private val heldSelectionKeys = HashSet<Int>(4)

	private val hubAction = FooterAction("Hub", tooltip = "Back to the Minigame Hub; a running game keeps going.") { openHub() }
	private val resignAction = FooterAction(
		"Resign",
		style = XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
		tooltip = "Resign the running game; it counts as a loss.",
		confirmLabel = "Confirm?",
		confirmPrompt = { "Resign this game? Press Confirm? to give up (a loss)." },
		visible = { !snapshot.finished },
		confirmGuardMillis = MatchPresentation.RESIGN_MIN_GAP_MILLIS,
		confirmTimeoutMillis = MatchPresentation.RESIGN_CONFIRM_MILLIS,
	) { resign() }
	private val leaveAction = FooterAction("Leave", tooltip = "Leave the finished match.", visible = { snapshot.finished }) { leave() }
	private val rematchAction = FooterAction(
		rematch.label,
		style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
		enabled = { rematch.enabled },
		selected = { rematch.highlighted },
		visible = { snapshot.finished },
	) { handle.rematch() }

	val gameId: String get() = definition.id

	/** The screen to return to; a match screen never returns to another match screen. */
	internal val returnScreen: Screen? get() = parent

	override fun showsMatch(handle: MatchHandle): Boolean = handle === this.handle

	// region Sub-screen hooks

	override fun footerActions(): List<FooterAction> = listOf(hubAction, resignAction, leaveAction, rematchAction)

	override fun detailCanvas(): DetailCanvas = canvas

	override fun save(closing: Boolean): Boolean = true

	/** Back and Escape return to the hub (or what opened the match); the match keeps running. */
	override fun backScreen(): Screen? = parent

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		if (input.isEscape || isTab(input)) return false
		val repeated = input.isSelection && !heldSelectionKeys.add(key)
		// Only a fresh press reaches a footer button that shows the keyboard focus; a repeat of a held key is swallowed.
		if (input.isSelection && hasKeyboardFocus()) return repeated
		// The board answers keyPressed before consumesKey (Ultimate Tic-Tac-Toe relies on that order).
		val action = board.keyPressed(key, snapshot)
		if (action != null || board.consumesKey(key, snapshot)) {
			// Steering or playing on the board takes the keyboard back from a footer button.
			clearKeyboardFocus()
			action?.let(::submit)
			return true
		}
		// Enter and Space without a focused button, and arrow keys the board does not use, do nothing.
		if (input.isSelection) return true
		return isArrow(input) && !hasKeyboardFocus()
	}

	// endregion

	// region Screen

	override fun init() {
		super.init()
		layoutCanvas(detailArea())
		sync(handle.snapshot, playSounds = false)
	}

	override fun repositionElements() {
		super.repositionElements()
		layoutCanvas(detailArea())
	}

	override fun added() {
		super.added()
		controller.addListener(listener)
		heldSelectionKeys.clear()
	}

	override fun removed() {
		controller.removeListener(listener)
		super.removed()
	}

	override fun tick() {
		super.tick()
		sync(handle.snapshot, playSounds = true)
		refreshTexts()
	}

	override fun keyReleased(input: KeyEvent): Boolean {
		heldSelectionKeys.remove(input.key())
		return super.keyReleased(input)
	}

	// endregion

	// Vanilla navigates by key code while the boards read scan codes; either one marks the key here.
	private fun isTab(input: KeyEvent): Boolean = input.isCycleFocus || input.shortcutKey() == InputConstants.KEYCODE_TAB

	private fun isArrow(input: KeyEvent): Boolean =
		input.isLeft || input.isRight || input.isUp || input.isDown || input.shortcutKey() in ARROW_KEYCODES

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

	/** Applies a new snapshot: board animations, sounds, texts and footer states. */
	private fun sync(next: MatchSnapshot, playSounds: Boolean) {
		val previous = synced
		if (previous === next) return
		synced = next
		snapshot = next
		scores = definition.scores(next)
		board.onSnapshotChanged(previous, next)
		if (playSounds) MatchPresentation.cueFor(previous, next)?.let(MinigameSounds::play)
		if (previous?.status == MatchStatus.ACTIVE && next.status != MatchStatus.ACTIVE) resultShownAt = XclipsenMotion.now()
		// A new round needs a new decision to resign.
		if (previous != null && previous.round != next.round) disarmFooterAction()
		rematch = MatchPresentation.rematchState(next)
		rematchAction.label = rematch.label
		// The clock bar comes and goes with the mode, which moves the board.
		if (previous != null && previous.mode != next.mode) laidOut?.let(::layoutCanvas)
		refreshTexts()
	}

	private fun refreshTexts() {
		val now = XclipsenMotion.now()
		setSubtitle(MatchPresentation.subtitle(snapshot))
		status = MatchPresentation.status(snapshot, board.hint(snapshot), XclipsenMotion.step(now, THINKING_STEP_MILLIS, 4))
		statusNote = status.note?.let { "$NOTE_SEPARATOR$it" }.orEmpty()
		statusNoteWidth = font.width(statusNote)
		statusText = XclipsenNebulaChrome.trim(font, status.text, statusWidth - statusNoteWidth)
		statusTextWidth = font.width(statusText)
		playerBar.refresh(font, snapshot, definition, scores, now)
		val notice = snapshot.notice?.takeIf { now - it.atMillis < MinigameUi.NOTICE_MILLIS }
		val ownNotice = screenNotice?.takeIf { now - screenNoticeAt < MinigameUi.NOTICE_MILLIS }
		val connection = if (snapshot.mode == MatchMode.ONLINE && snapshot.status == MatchStatus.ACTIVE && !controller.isOnline()) {
			"Connection lost · ${controller.connectionSummary(now)}"
		} else {
			null
		}
		val footerText = notice?.message ?: ownNotice ?: connection ?: MatchPresentation.opponentNote(snapshot, now).orEmpty()
		val footerError = notice?.error == true || (notice == null && ownNotice == null && connection != null)
		// The idle status line gives way to a Resign prompt while one is armed.
		setIdleStatus(footerText, footerError)
	}

	/** Places the player bar, the board and the status line in the canvas [area]. */
	private fun layoutCanvas(area: XclipsenPickerBounds) {
		laidOut = area
		val barTop = area.top + 2
		playerBar.layout(area.left, barTop, area.right, snapshot.mode)
		statusY = area.bottom - font.lineHeight - 2
		centerX = (area.left + area.right) / 2
		statusWidth = area.right - area.left - XclipsenUiTokens.SPACING_MD * 2
		boardLeft = area.left
		boardRight = area.right
		boardTop = barTop + playerBar.height + XclipsenUiTokens.SPACING_MD
		boardBottom = (statusY - XclipsenUiTokens.SPACING_SM - 1).coerceAtLeast(boardTop + 1)
		board.layout(boardLeft, boardTop, boardRight - boardLeft, boardBottom - boardTop)
		refreshTexts()
	}

	/** The status line in its tone colour, followed by its muted note; a fresh result grows in. */
	private fun drawStatus(context: GuiGraphicsExtractor, now: Long) {
		val progress = XclipsenMotion.progress(resultShownAt, XclipsenMotion.SLOW_MILLIS, now)
		val growing = progress < 1f && snapshot.finished
		val scale = if (growing) XclipsenMotion.lerp(RESULT_START_SCALE, 1f, XclipsenMotion.easeOutBack(progress)) else 1f
		val alpha = if (growing) XclipsenMotion.easeOutCubic(progress) else 1f
		val left = -(statusTextWidth + statusNoteWidth) / 2
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(centerX.toFloat(), statusY.toFloat())
		pose.scale(scale, scale)
		context.text(font, statusText, left, 0, XclipsenMotion.fade(MinigameUi.toneColor(status.tone), alpha), false)
		if (statusNote.isNotEmpty()) {
			context.text(font, statusNote, left + statusTextWidth, 0, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_MUTED, alpha), false)
		}
		pose.popMatrix()
	}

	private fun resign() {
		if (snapshot.finished) return
		handle.resign()
		sync(handle.snapshot, playSounds = true)
	}

	private fun leave() {
		leaving = true
		handle.close()
		MinigameScreens.openHub(this, parent, controller, gameId)
	}

	private fun openHub() {
		MinigameScreens.openHub(this, parent, controller, gameId)
	}

	/** The detail canvas: player bar, board (clipped) and status line; clicks on the board become actions. */
	private inner class Canvas : DetailCanvas {
		override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
			if (area != laidOut) layoutCanvas(area)
			val now = XclipsenMotion.now()
			playerBar.render(context, font, now, accent)
			context.enableScissor(boardLeft, boardTop, boardRight, boardBottom)
			board.render(context, font, snapshot, mouseX, mouseY, delta)
			context.disableScissor()
			drawStatus(context, now)
		}

		override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
			val action = board.mouseClicked(click.x(), click.y(), click.button(), snapshot) ?: return false
			submit(action)
			return true
		}

		override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean = false

		override fun mouseReleased(click: MouseButtonEvent): Boolean = false

		override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean = false
	}

	private companion object {
		const val THINKING_STEP_MILLIS = 400L
		const val RESULT_START_SCALE = 0.8f
		const val NOTE_SEPARATOR = " · "
		val ARROW_KEYCODES = intArrayOf(InputConstants.KEYCODE_LEFT, InputConstants.KEYCODE_RIGHT, InputConstants.KEYCODE_UP, InputConstants.KEYCODE_DOWN)
	}
}
