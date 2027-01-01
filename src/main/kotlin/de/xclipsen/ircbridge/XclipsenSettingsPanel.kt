package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.effects.SoundManagerFeature
import de.xclipsen.ircbridge.settings.ActionValueSetting
import de.xclipsen.ircbridge.settings.ButtonSetting
import de.xclipsen.ircbridge.settings.CaptionSetting
import de.xclipsen.ircbridge.settings.CellGridSetting
import de.xclipsen.ircbridge.settings.ChipListSetting
import de.xclipsen.ircbridge.settings.ChipRowSetting
import de.xclipsen.ircbridge.settings.ColorSetting
import de.xclipsen.ircbridge.settings.DropdownSetting
import de.xclipsen.ircbridge.settings.ExpanderSetting
import de.xclipsen.ircbridge.settings.KeyTextSetting
import de.xclipsen.ircbridge.settings.KeybindSetting
import de.xclipsen.ircbridge.settings.ModuleSettings
import de.xclipsen.ircbridge.settings.NoteSetting
import de.xclipsen.ircbridge.settings.ParagraphSetting
import de.xclipsen.ircbridge.settings.NumberSetting
import de.xclipsen.ircbridge.settings.SearchListSetting
import de.xclipsen.ircbridge.settings.Setting
import de.xclipsen.ircbridge.settings.SettingsActionContext
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.SettingsLayout
import de.xclipsen.ircbridge.settings.SettingsRow
import de.xclipsen.ircbridge.settings.SliderSetting
import de.xclipsen.ircbridge.settings.SoundSetting
import de.xclipsen.ircbridge.settings.SummarySetting
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.ToggleSetting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The shared renderer and input handler of a declarative [SettingsForm]: the rows of every setting kind in columns
 * (the label left, a visible field for the value right), the shared pickers (colour, sound, searchable list, dropdown),
 * key capture, two-step buttons, text fields and keyboard focus. The menu shows a module's settings through it, every
 * sub-screen its forms, so a form row looks and behaves the same everywhere.
 *
 * The panel scrolls its rows itself, unless it is embedded ([setBounds] with a clip): then the screen scrolls it as a
 * whole and shows a row on [Host.reveal].
 *
 * The [Host] (the screen) supplies the working copy, registers the text fields as widgets and shows status messages.
 * The layout is cached (see [SettingsLayout]) and rebuilt only when the form, width or visible rows change.
 */
internal class XclipsenSettingsPanel(private val font: Font, private val host: Host) {
	/** What the panel needs from its screen. */
	interface Host {
		/** The working copy the settings read and write (a sub-screen form may ignore it, see `settingsForm`). */
		val config: BridgeConfig
		val actions: SettingsActionContext
		val animationsEnabled: Boolean
		/** True while the last input came from the keyboard; focus rings are drawn only then. */
		val keyboardFocusVisible: Boolean
		var focusedWidget: GuiEventListener?

		/** Registers a text field as a screen widget (`Screen.addWidget` is protected). */
		fun addTextBox(box: EditBox)

		fun removeTextBox(box: EditBox)

		fun showStatus(message: String, error: Boolean)

		/** Clears the status line if it shows an error (a text field became valid again). */
		fun clearErrorStatus()

		/** After every value change, before the panel re-checks which rows are visible (e.g. to refresh derived notes). */
		fun onFormValueChanged() {}

		/** An embedded panel wants its content from [top] to [bottom] (relative to the panel's top) scrolled into view. */
		fun reveal(top: Int, bottom: Int) {}

		/** A click on the path of a search result (see [showResults]): open the module of [setting] there. */
		fun openResult(setting: Setting) {}
	}

	var form: SettingsForm? = null
		private set
	var scroll = 0
		private set
	/** The keyboard focus inside the panel: an index into the focusable rows; -1 = none. The screen keeps it in sync. */
	var focus = -1

	private var layout: SettingsLayout? = null
	private var layoutStamp = 0L
	private var left = 0
	private var top = 0
	private var right = 0
	private var bottom = 0
	private var viewport = XclipsenPickerBounds(0, 0, 0, 0)
	/** The visible area of an embedded panel; null for a panel that scrolls by itself. */
	private var clip: XclipsenPickerBounds? = null
	/** For search results: where each setting belongs (`Module › Group`), shown in the row; null for a normal form. */
	private var resultPaths: Map<Setting, String>? = null

	private val soundPopup = XclipsenSoundPickerPopup(font)
	private var soundRow: SettingsRow? = null
	/** The searchable list of a [SearchListSetting]; typed per opened setting. */
	private val listPopup = XclipsenSearchListPopup<Any?>(font, "Search...", "No matches")
	private var listRow: SettingsRow? = null
	/** Where the list of a [ChipListSetting] opened; null for a list that belongs to its row's field. */
	private var listAnchor: XclipsenPickerBounds? = null
	private var colorPopup: XclipsenColorPickerPopup? = null
	private var colorRow: SettingsRow? = null
	private var dropdownPopup: XclipsenDropdownPopup<*>? = null
	private var dropdownRow: SettingsRow? = null
	private var dragRow: SettingsRow? = null
	private var capture: Capture? = null
	/** The two-step button waiting for its confirming click; any other click disarms it. */
	private var armedButton: ButtonSetting? = null
	private var armedAt = 0L
	/** The keyboard cursor cell of a focused [CellGridSetting] (Left/Right move it, Enter toggles it). */
	private var gridCursor = 0
	private val textBoxes = IdentityHashMap<TextSetting, EditBox>()
	/** A text field to focus on the next tick (after a key capture, so the key's character is not typed into it). */
	private var pendingTextFocus: TextSetting? = null
	/** Trimmed row labels per laid-out row, cleared with every new layout. */
	private val rowLabels = IdentityHashMap<SettingsRow, String>()
	private val resultPathText = IdentityHashMap<SettingsRow, String>()
	private val tooltips = IdentityHashMap<Setting, Component>()
	private val switchMotion = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private var flashSetting: Setting? = null
	private var flashStart = 0L

	/** The slider row pressed last, so only two quick clicks on the same one reset it. */
	private var pressedSlider: SettingsRow? = null
	private val sliderDefaults = IdentityHashMap<SliderSetting, Double>()
	/** A pressed chip or key that could be dragged out of the form. */
	private var held: Held? = null
	/** A held press on a switch: every other switch it is wiped over gets the same state. */
	private var wipe: Wipe? = null
	/** The slider or number under the resting pointer, and since when; only then the wheel changes it. */
	private var restRow: SettingsRow? = null
	private var restSince = 0L
	/** Where the pointer was when the wheel last scrolled the page: what scrolls under it there stays unchanged. */
	private var scrolledX = Int.MIN_VALUE
	private var scrolledY = Int.MIN_VALUE
	/** Wheel turns smaller than a full step, from touchpads. */
	private var wheelRemainder = 0.0

	private val config: BridgeConfig get() = host.config

	/** [settings]: the switches that were there at the press; ones that appear while wiping stay as they are. */
	private class Wipe(val on: Boolean, val settings: Set<Setting>, var x: Int, var y: Int)

	/** The key being bound and the row it stands in. */
	private class Capture(val row: SettingsRow, val key: KeybindSetting)

	/** A press that becomes a drag of [option] once the pointer moves, or else [click] with the release. */
	private class Held(val option: Any, val label: String, val x: Double, val y: Double, val click: () -> Unit) {
		var moving = false
	}

	/** The popup search fields; the screen registers them as widgets once. */
	val popupSearchFields: List<EditBox> = listOf(soundPopup.searchField, listPopup.searchField)

	// region Form and geometry

	/**
	 * Shows [next]. A different form closes popups and capture and drops its text fields; [keepState] keeps the scroll
	 * position (the same object's form rebuilt after a structural change), otherwise it resets.
	 */
	fun setForm(next: SettingsForm?, keepState: Boolean = false) {
		if (next === form) return
		resultPaths = null
		closePopups()
		cancelCaptureSilently()
		armedButton = null
		held = null
		gridCursor = 0
		focus = -1
		flashSetting = null
		pendingTextFocus = null
		removeTextBoxes()
		form = next
		if (!keepState) scroll = 0
		layout = null
		refreshStamp()
	}

	/** Shows [results] (settings of several modules) as a list, each row with its path from [paths] and its value. */
	fun showResults(results: SettingsForm, paths: Map<Setting, String>) {
		setForm(results)
		resultPaths = paths
		layout = null
	}

	/** Reads the working copy again (it was replaced): text fields are recreated with the next layout. */
	fun reload() {
		closePopups()
		cancelCaptureSilently()
		removeTextBoxes()
		layout = null
		refreshStamp()
	}

	/**
	 * The panel's content rectangle, with a scrollbar inside [right]. Popups stay within [viewport] (usually the window).
	 * With a [clip] the panel is embedded in content its screen scrolls: it is as tall as its rows, has no scrollbar and
	 * only the part inside [clip] shows. Cheap; call it on every resize and whenever the area changes.
	 */
	fun setBounds(left: Int, top: Int, right: Int, bottom: Int, viewport: XclipsenPickerBounds, clip: XclipsenPickerBounds? = null) {
		this.clip = clip
		if (clip != null) scroll = 0
		this.left = left
		this.top = top
		this.right = right
		this.bottom = bottom
		this.viewport = viewport
	}

	/** Forces a new layout, e.g. after a resize; open popups close because they are anchored to rows. */
	fun invalidateLayout() {
		layout = null
		closePopups()
	}

	private fun visibleTop(): Int = clip?.let { maxOf(it.top, top) } ?: top

	private fun visibleBottom(): Int = clip?.let { minOf(it.bottom, bottom) } ?: bottom

	fun contentHeight(): Int = layout?.contentHeight ?: 0

	fun maxScroll(): Int = if (clip != null) 0 else (contentHeight() - (bottom - top)).coerceAtLeast(0)

	private fun contentWidth(): Int = right - left - if (clip != null) 0 else XclipsenNebulaChrome.SCROLLBAR_SPACE

	/** The width of a settings row: of one column. */
	fun rowWidth(): Int {
		val width = contentWidth()
		if (resultPaths != null) return width
		val columns = SettingsLayout.columnsFor(width)
		return (width - SettingsLayout.COLUMN_GAP * (columns - 1)) / columns
	}

	fun ensureLayout(): SettingsLayout? {
		val current = form
		if (current == null) {
			layout = null
			return null
		}
		val width = contentWidth()
		val listRows = resultPaths != null
		val cached = layout
		if (cached != null && cached.matches(current, width, listRows, layoutStamp)) return cached
		for (setting in current.settings) {
			if (setting is ChipRowSetting) setting.textWidth = font::width
			if (setting is ParagraphSetting) setting.textWidth = font::width
		}
		val built = SettingsLayout.build(current, width, config, listRows)
		layout = built
		rowLabels.clear()
		resultPathText.clear()
		for (row in built.rows) {
			val setting = row.setting as? TextSetting ?: continue
			textBoxes.getOrPut(setting) { createTextBox(setting) }
		}
		// Hidden until drawn; a field that is still laid out keeps its focus, so typing survives a re-layout.
		for ((setting, box) in textBoxes) {
			box.visible = false
			if (box.isFocused && built.rowOf(setting) == null) dropFocus(box)
		}
		scroll = scroll.coerceIn(0, maxScroll())
		return built
	}

	fun rowOf(setting: Setting): SettingsRow? = ensureLayout()?.rowOf(setting)

	// endregion

	// region Rendering

	/** Draws the visible rows (scissored) and the scrollbar; [hover] is the screen's hover slot. */
	fun draw(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float, hover: XclipsenMotionSlot) {
		val currentLayout = ensureLayout() ?: return
		trackRest(mouseX, mouseY)
		val keyboard = host.keyboardFocusVisible
		val visibleTop = visibleTop()
		val visibleBottom = visibleBottom()
		val focusedRow = focusedRow()
		if (visibleBottom > visibleTop) context.enableScissor(left - 2, visibleTop, right + 2, visibleBottom)
		val rows = currentLayout.rows
		for (rowIndex in rows.indices) {
			val row = rows[rowIndex]
			val rowTop = top + row.top - scroll
			if (visibleBottom <= visibleTop || rowTop + row.height < visibleTop || rowTop > visibleBottom) {
				hideTextBox(row)
				continue
			}
			val rowLeft = left + row.left
			val rowRight = left + row.right
			drawRow(context, accent, row, rowLeft, rowTop, rowRight, mouseX, mouseY, delta, hover)
			if (keyboard && row === focusedRow) XclipsenNebulaControls.drawFocus(context, rowLeft, rowTop, rowRight, rowTop + row.height, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		if (visibleBottom > visibleTop) context.disableScissor()
		if (clip == null) XclipsenNebulaChrome.drawScrollbar(context, right - 2, top, bottom, scroll, maxScroll(), currentLayout.contentHeight, accent)
	}

	private fun drawRow(
		context: GuiGraphicsExtractor,
		accent: XclipsenAccentPalette,
		row: SettingsRow,
		left: Int,
		top: Int,
		right: Int,
		mouseX: Int,
		mouseY: Int,
		delta: Float,
		hoverSlot: XclipsenMotionSlot,
	) {
		val caption = row.caption
		if (caption != null) {
			val text = rowLabels.getOrPut(row) { XclipsenNebulaChrome.trim(font, caption, row.width - ROW_PAD) }
			context.text(font, text, left + ROW_PAD, top + 1, accent.hover, false)
			val lineLeft = left + ROW_PAD + font.width(text) + 6
			if (lineLeft < right) context.fill(lineLeft, top + 5, right - ROW_PAD, top + 6, XclipsenUiTokens.NEBULA_DIVIDER)
			return
		}
		val setting = row.setting ?: return
		if (setting is NoteSetting) {
			drawNote(context, row, setting, left, top, right)
			return
		}
		if (setting is ParagraphSetting) {
			for ((index, line) in setting.lines.withIndex()) {
				context.text(font, line, left + SettingsLayout.PARAGRAPH_PAD, top + 1 + index * SettingsLayout.PARAGRAPH_LINE, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			}
			return
		}
		val enabled = setting.isEnabled(config)
		val bottom = top + row.height
		val hover = if (enabled) hoverSlot.amount(row) else 0f
		if (setting is SummarySetting) {
			drawSummary(context, accent, row, setting, left, top, right, hover)
			return
		}
		val active = row === colorRow || row === soundRow || row === listRow || row === dropdownRow || row === capture?.row
		val paths = resultPaths
		if (paths != null) XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_CARD)
		if (hover > 0f && setting !is ChipRowSetting) XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_CARD, hover))
		if (setting === flashSetting && XclipsenMotion.isRunning(flashStart, FLASH_MILLIS)) {
			val alpha = 1f - XclipsenMotion.progress(flashStart, FLASH_MILLIS)
			XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(accent.selectedBorder, alpha))
		}
		val labelColor = when {
			!enabled -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
			hover > 0f || active || paths != null -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
		}
		val valueColor = if (enabled) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_DISABLED
		if (setting is CellGridSetting) {
			drawCellGrid(context, accent, row, setting, left, top, right, mouseX, mouseY, enabled, labelColor, valueColor, hoverSlot)
			return
		}
		val textY = top + (row.height - font.lineHeight) / 2 + 1
		val labelX = left + ROW_PAD + if (paths != null) RESULT_LABEL_INDENT else 0
		val valueRight = right - ROW_PAD
		if (setting is ChipRowSetting) {
			drawChips(context, accent, row, setting, left, top, mouseX, mouseY, enabled, hover, labelColor)
			return
		}
		if (setting is ExpanderSetting) {
			XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_CARD)
			XclipsenIcons.draw(context, if (setting.isOpen()) XclipsenIcon.CHEVRON_DOWN else XclipsenIcon.CHEVRON_RIGHT, labelX, top + (row.height - XclipsenIcons.SIZE) / 2, labelColor)
			val textLeft = labelX + XclipsenIcons.SIZE + 4
			context.text(font, setting.label, textLeft, textY, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
			if (!setting.isOpen()) {
				val hintLeft = textLeft + font.width(setting.label) + 10
				if (row.cachedKey !== setting) {
					row.cachedKey = setting
					row.cachedText = XclipsenNebulaChrome.trim(font, setting.hint, valueRight - hintLeft)
				}
				context.text(font, row.cachedText, hintLeft, textY, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			}
			return
		}
		if (setting is ButtonSetting && paths == null) {
			drawFormButton(context, accent, row, setting, left, top, right, enabled, hover, textY)
			return
		}
		val fieldLeft = fieldLeft(row, setting)
		val fieldTop = top + (row.height - FIELD_HEIGHT) / 2
		val fieldBottom = fieldTop + FIELD_HEIGHT
		val labelRight = when {
			paths != null && row.width >= RESULT_PATH_MIN_ROW -> pathLeft(row) - 6
			setting is ToggleSetting -> valueRight - XclipsenNebulaControls.SWITCH_WIDTH - 6
			setting is ColorSetting -> valueRight - COLOR_FIELD_WIDTH - 6
			else -> fieldLeft - 6
		}
		if (setting !is KeyTextSetting) context.text(font, label(row, setting.label, labelRight - labelX), labelX, textY, labelColor, false)
		if (paths != null && row.width >= RESULT_PATH_MIN_ROW) {
			val path = resultPathText.getOrPut(row) { XclipsenNebulaChrome.trim(font, paths[setting].orEmpty(), pathRight(row, setting) - pathLeft(row)) }
			val pathHovered = hover > 0f && mouseX in pathLeft(row) until pathRight(row, setting)
			context.text(font, path, pathLeft(row), textY, if (pathHovered) accent.hover else XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		}
		when (setting) {
			is ToggleSetting -> XclipsenNebulaControls.drawSwitch(
				context, valueRight - XclipsenNebulaControls.SWITCH_WIDTH, top + (row.height - XclipsenNebulaControls.SWITCH_HEIGHT) / 2,
				switchMotion.knob(setting, setting.get(config)), enabled, hover > 0f, accent,
			)
			is SliderSetting -> {
				val value = setting.get(config)
				if (value != row.cachedValue || row.cachedKey !== setting) {
					if (row.cachedKey !== setting) row.valueWidth = maxOf(font.width(setting.format(setting.min)), font.width(setting.format(setting.max)))
					row.cachedValue = value
					row.cachedKey = setting
					row.cachedText = XclipsenNebulaChrome.trim(font, setting.format(value), (valueRight - fieldLeft) * 2 / 3)
					row.valueWidth = maxOf(row.valueWidth, font.width(row.cachedText)).coerceAtMost((valueRight - fieldLeft) * 2 / 3)
				}
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
				XclipsenNebulaControls.drawSlider(context, railLeft(row), railRight(row), top + row.height / 2, setting.progress(config), enabled, hover > 0f || row === dragRow, accent, defaultOf(setting)?.let(setting::progressOf) ?: -1f)
			}
			is ColorSetting -> {
				val value = setting.get(config)
				if (row.cachedKey != value) {
					row.cachedKey = value
					row.cachedText = value
				}
				val swatchLeft = valueRight - XclipsenNebulaControls.SWATCH_SIZE - 2
				XclipsenNebulaControls.drawSwatch(context, swatchLeft, top + (row.height - XclipsenNebulaControls.SWATCH_SIZE) / 2, ClientColor.parseRgb(value) ?: 0, enabled)
				context.text(font, row.cachedText, swatchLeft - 5 - font.width(row.cachedText), textY, if (enabled) XclipsenUiTokens.NEBULA_TEXT_MUTED else valueColor, false)
			}
			is SoundSetting -> {
				val id = setting.getId(config)
				val muted = isMuted(setting)
				val mutedFlag = if (muted) 1.0 else 0.0
				val playLeft = valueRight - PLAY_WIDTH
				if (row.cachedKey != id || row.cachedValue != mutedFlag) {
					row.cachedKey = id
					row.cachedValue = mutedFlag
					val name = SoundCatalog.displayName(id)
					row.cachedText = fieldText(if (muted) "Muted: $name" else name, fieldLeft, playLeft - PLAY_GAP)
				}
				drawField(context, accent, fieldLeft, fieldTop, playLeft - PLAY_GAP, fieldBottom, enabled, hover, active)
				context.text(font, row.cachedText, fieldLeft + FIELD_PAD, textY, if (muted) XclipsenUiTokens.NEBULA_DANGER else valueColor, false)
				drawFieldChevron(context, playLeft - PLAY_GAP, fieldTop, enabled)
				val playHovered = hover > 0f && mouseX >= playLeft
				XclipsenNebulaControls.drawPlayButton(context, playLeft, fieldTop, valueRight, fieldBottom, playHovered, enabled, accent)
			}
			is DropdownSetting<*> -> drawChoice(context, accent, row, currentOptionLabel(setting), fieldLeft, fieldTop, valueRight, fieldBottom, textY, valueColor, enabled, hover, active)
			is SearchListSetting<*> -> {
				val value = setting.get(config)
				// A null value (e.g. an "add" list without a current pick) still gets its label once.
				val key = value ?: NO_VALUE
				if (row.cachedKey != key) {
					row.cachedKey = key
					row.cachedText = fieldText(searchListLabel(setting, value), fieldLeft, valueRight)
				}
				drawField(context, accent, fieldLeft, fieldTop, valueRight, fieldBottom, enabled, hover, active)
				context.text(font, row.cachedText, fieldLeft + FIELD_PAD, textY, valueColor, false)
				drawFieldChevron(context, valueRight, fieldTop, enabled)
			}
			is KeybindSetting -> {
				cacheKeyText(row, setting, valueRight - fieldLeft - FIELD_PAD * 2)
				val keyLeft = valueRight - maxOf(MIN_KEY_WIDTH, font.width(row.cachedText) + FIELD_PAD * 2)
				drawField(context, accent, keyLeft, fieldTop, valueRight, fieldBottom, enabled, hover, active)
				context.text(font, row.cachedText, (keyLeft + valueRight - font.width(row.cachedText)) / 2 + 1, textY, if (active) accent.hover else valueColor, false)
			}
			is TextSetting -> {
				val box = textBoxes[setting]
				val fieldRight = valueRight - if (setting is KeyTextSetting) REMOVE_WIDTH else 0
				if (setting is KeyTextSetting) {
					val part = if (hover > 0f) keyTextPart(row, mouseX) else null
					cacheKeyText(row, setting.key, KEY_TEXT_KEY_WIDTH - FIELD_PAD * 2)
					drawField(context, accent, labelX, fieldTop, labelX + KEY_TEXT_KEY_WIDTH, fieldBottom, enabled, if (part == KeyTextPart.KEY) hover else 0f, active)
					context.text(font, row.cachedText, labelX + (KEY_TEXT_KEY_WIDTH - font.width(row.cachedText)) / 2 + 1, textY, if (active) accent.hover else valueColor, false)
					val removeColor = if (part == KeyTextPart.REMOVE) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
					XclipsenIcons.draw(context, XclipsenIcon.CROSS, valueRight - XclipsenIcons.SIZE, top + (row.height - XclipsenIcons.SIZE) / 2, removeColor)
				}
				drawField(context, accent, fieldLeft, fieldTop, fieldRight, fieldBottom, enabled, hover, box != null && box.isFocused)
				if (box != null) {
					box.visible = true
					box.setEditable(enabled)
					if (!enabled && box.isFocused) dropFocus(box)
					box.setRectangle(fieldRight - fieldLeft - FIELD_PAD * 2 + 2, font.lineHeight + 1, fieldLeft + FIELD_PAD, textY)
					box.extractRenderState(context, mouseX, mouseY, delta)
				}
			}
			is ActionValueSetting -> {
				val stamp = setting.stateKey(config)
				if (row.cachedStamp != stamp || row.cachedKey !== setting) {
					row.cachedStamp = stamp
					row.cachedKey = setting
					row.cachedText = XclipsenNebulaChrome.trim(font, setting.valueText(config), valueRight - fieldLeft - FIELD_PAD * 2)
				}
				val selectedValue = enabled && setting.selected(config)
				drawField(context, accent, fieldLeft, fieldTop, valueRight, fieldBottom, enabled, hover, false)
				context.text(font, row.cachedText, (fieldLeft + valueRight - font.width(row.cachedText)) / 2 + 1, textY, if (selectedValue) accent.hover else valueColor, false)
			}
			is ButtonSetting -> {
				val armed = setting === armedButton
				val text = if (armed) setting.confirmLabel ?: setting.label else if (setting.label.startsWith("Open")) "Open" else "Run"
				if (row.cachedKey != text) {
					row.cachedKey = text
					row.cachedText = XclipsenNebulaChrome.trim(font, text, valueRight - fieldLeft - FIELD_PAD * 2)
				}
				drawField(context, accent, fieldLeft, fieldTop, valueRight, fieldBottom, enabled, hover, false)
				val color = if (enabled && (setting.danger || armed)) XclipsenUiTokens.NEBULA_DANGER else valueColor
				context.text(font, row.cachedText, (fieldLeft + valueRight - font.width(row.cachedText)) / 2 + 1, textY, color, false)
			}
			is CellGridSetting, is NoteSetting, is ParagraphSetting, is CaptionSetting, is ChipRowSetting, is SummarySetting, is ExpanderSetting -> Unit
		}
	}

	private fun drawChoice(
		context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, row: SettingsRow, value: String,
		fieldLeft: Int, fieldTop: Int, fieldRight: Int, fieldBottom: Int, textY: Int, color: Int, enabled: Boolean, hover: Float, active: Boolean,
	) {
		if (row.cachedKey != value) {
			row.cachedKey = value
			row.cachedText = fieldText(value, fieldLeft, fieldRight)
		}
		drawField(context, accent, fieldLeft, fieldTop, fieldRight, fieldBottom, enabled, hover, active)
		context.text(font, row.cachedText, fieldLeft + FIELD_PAD, textY, color, false)
		drawFieldChevron(context, fieldRight, fieldTop, enabled)
	}

	/** The visible box of a changeable value: brighter border while hovered, in the accent while its picker is open. */
	private fun drawField(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, left: Int, top: Int, right: Int, bottom: Int, enabled: Boolean, hover: Float, active: Boolean) {
		XclipsenShapes.roundedRect(context, left, top, right, bottom, FIELD_RADIUS, XclipsenUiTokens.NEBULA_INPUT)
		val border = when {
			!enabled -> XclipsenUiTokens.NEBULA_BORDER
			active -> accent.hover
			else -> XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_BORDER_STRONG, accent.selectedBorder, hover)
		}
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, FIELD_RADIUS, border)
	}

	private fun drawFieldChevron(context: GuiGraphicsExtractor, fieldRight: Int, fieldTop: Int, enabled: Boolean) {
		XclipsenIcons.draw(context, XclipsenIcon.CHEVRON_DOWN, fieldRight - CHEVRON_WIDTH + 1, fieldTop + 2, if (enabled) XclipsenUiTokens.NEBULA_TEXT_MUTED else XclipsenUiTokens.NEBULA_TEXT_DISABLED)
	}

	private fun fieldText(text: String, fieldLeft: Int, fieldRight: Int): String =
		XclipsenNebulaChrome.trim(font, text, fieldRight - fieldLeft - FIELD_PAD - CHEVRON_WIDTH)

	private fun drawFormButton(
		context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, row: SettingsRow, setting: ButtonSetting,
		left: Int, top: Int, right: Int, enabled: Boolean, hover: Float, textY: Int,
	) {
		val armed = setting === armedButton
		val source = if (armed) setting.confirmLabel ?: setting.label else setting.label
		if (row.cachedKey !== source) {
			row.cachedKey = source
			row.cachedText = XclipsenNebulaChrome.trim(font, source, row.width - ROW_PAD * 4)
		}
		XclipsenShapes.roundedRect(context, left + ROW_PAD, top, right - ROW_PAD, top + row.height, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_CARD)
		val border = if (enabled) XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_BORDER_STRONG, accent.selectedBorder, hover) else XclipsenUiTokens.NEBULA_BORDER
		XclipsenShapes.roundedFrame(context, left + ROW_PAD, top, right - ROW_PAD, top + row.height, XclipsenUiTokens.RADIUS_CONTROL, border)
		val color = when {
			!enabled -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
			setting.danger || armed -> XclipsenUiTokens.NEBULA_DANGER
			else -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
		}
		context.text(font, row.cachedText, (left + right - font.width(row.cachedText)) / 2, textY, color, false)
	}

	private fun drawNote(context: GuiGraphicsExtractor, row: SettingsRow, setting: NoteSetting, left: Int, top: Int, right: Int) {
		val text = setting.text(config) ?: return
		if (row.cachedKey !== text) {
			row.cachedKey = text
			row.cachedText = XclipsenNebulaChrome.trim(font, text, right - left - ROW_PAD * 2)
		}
		val color = if (setting.error(config)) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
		context.text(font, row.cachedText, left + ROW_PAD, top + 1, color, false)
	}

	private fun drawChips(
		context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, row: SettingsRow, setting: ChipRowSetting,
		left: Int, top: Int, mouseX: Int, mouseY: Int, enabled: Boolean, hover: Float, labelColor: Int,
	) {
		val paths = resultPaths
		if (paths != null) {
			val textY = top + (SettingsLayout.LIST_ROW_HEIGHT - font.lineHeight) / 2 + 1
			val pathLeft = resultPathLeft(row, setting)
			context.text(font, label(row, setting.label, pathLeft - 6 - left - ROW_PAD - RESULT_LABEL_INDENT), left + ROW_PAD + RESULT_LABEL_INDENT, textY, labelColor, false)
			val path = resultPathText.getOrPut(row) { XclipsenNebulaChrome.trim(font, paths[setting].orEmpty(), pathRight(row, setting) - pathLeft) }
			val pathHovered = hover > 0f && mouseX in pathLeft until pathRight(row, setting) && mouseY < top + SettingsLayout.LIST_ROW_HEIGHT
			context.text(font, path, pathLeft, textY, if (pathHovered) accent.hover else XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		} else if (setting.label.isNotEmpty()) {
			context.text(font, label(row, setting.label, row.width - ROW_PAD * 2), left + ROW_PAD, top + if (setting.labelAbove) 1 else 3, labelColor, false)
		}
		val hoveredChip = if (hover > 0f) setting.chipAt(mouseX - left, mouseY - top) else -1
		val cursor = if (host.keyboardFocusVisible && row === focusedRow()) gridCursor.coerceAtMost(setting.chips.lastIndex) else -1
		for (index in setting.chips.indices) {
			val chip = setting.chips[index]
			val capturing = chip.key != null && chip.key === capture?.key
			val on = capturing || chip.isOn(config)
			val usable = enabled && chip.isEnabled(config)
			val hovered = usable && index == hoveredChip
			val chipLeft = left + chip.left
			val chipTop = top + chip.top
			val chipRight = chipLeft + chip.width
			val chipBottom = chipTop + ChipRowSetting.HEIGHT
			XclipsenShapes.roundedRect(context, chipLeft, chipTop, chipRight, chipBottom, CHIP_RADIUS, if (on && usable) accent.selectedSurface else XclipsenUiTokens.NEBULA_INPUT)
			val border = when {
				!usable -> XclipsenUiTokens.NEBULA_BORDER
				on -> accent.hover
				hovered -> accent.selectedBorder
				else -> XclipsenUiTokens.NEBULA_BORDER_STRONG
			}
			XclipsenShapes.roundedFrame(context, chipLeft, chipTop, chipRight, chipBottom, CHIP_RADIUS, border)
			val color = when {
				!usable -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
				chip.danger -> XclipsenUiTokens.NEBULA_DANGER
				on || hovered || chip.kind == ChipRowSetting.ChipKind.ACTION -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
				else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
			}
			val iconTop = chipTop + (ChipRowSetting.HEIGHT - XclipsenIcons.SIZE) / 2
			var textLeft = chipLeft + ChipRowSetting.TEXT_PAD
			if (chip.kind == ChipRowSetting.ChipKind.ADD) {
				XclipsenIcons.draw(context, XclipsenIcon.PLUS, chipLeft + 4, iconTop, color)
				textLeft += ChipRowSetting.ICON_WIDTH
			} else if (chip.kind == ChipRowSetting.ChipKind.CHOSEN) {
				XclipsenIcons.draw(context, XclipsenIcon.CROSS, chipRight - XclipsenIcons.SIZE - 3, iconTop, if (hovered) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED)
			}
			if (chip.value.isNotEmpty() && !capturing) {
				context.text(font, chip.value, textLeft + font.width(chip.label) + ChipRowSetting.VALUE_GAP, chipTop + 3, color, false)
				context.text(font, chip.label, textLeft, chipTop + 3, if (enabled) XclipsenUiTokens.NEBULA_TEXT_MUTED else color, false)
			} else {
				context.text(font, chip.label, textLeft, chipTop + 3, if (capturing) accent.hover else color, false)
			}
			if (index == cursor) XclipsenNebulaControls.drawFocus(context, chipLeft, chipTop, chipRight, chipBottom, CHIP_RADIUS, accent)
		}
	}

	private fun drawSummary(
		context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, row: SettingsRow, setting: SummarySetting, left: Int, top: Int, right: Int, hover: Float,
	) {
		val action = setting.actionLabel()
		val buttonLeft = right - ROW_PAD - XclipsenNebulaChrome.buttonWidth(font, action, null)
		var textLeft = left + ROW_PAD
		setting.icon()?.let {
			context.item(it, textLeft, top + (row.height - XclipsenNebulaList.ITEM_ICON_SIZE) / 2)
			textLeft += XclipsenNebulaList.ITEM_ICON_SIZE + 6
		}
		val title = setting.title()
		if (row.cachedKey != title) {
			row.cachedKey = title
			row.cachedText = XclipsenNebulaChrome.trim(font, title, buttonLeft - 6 - textLeft)
		}
		val detail = setting.detail()
		if (row.cachedDetailKey != detail) {
			row.cachedDetailKey = detail
			row.cachedDetail = XclipsenNebulaChrome.trim(font, detail, buttonLeft - 6 - textLeft)
		}
		context.text(font, row.cachedText, textLeft, top + 4, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		context.text(font, row.cachedDetail, textLeft, top + 15, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		val buttonTop = top + (row.height - XclipsenNebulaChrome.BUTTON_HEIGHT) / 2
		XclipsenNebulaChrome.drawButton(
			context, font, buttonLeft, buttonTop, right - ROW_PAD, buttonTop + XclipsenNebulaChrome.BUTTON_HEIGHT, action, null,
			XclipsenNebulaChrome.ButtonStyle.SECONDARY, hover, true, false, accent,
		)
	}

	private fun drawCellGrid(
		context: GuiGraphicsExtractor,
		accent: XclipsenAccentPalette,
		row: SettingsRow,
		setting: CellGridSetting,
		left: Int,
		top: Int,
		right: Int,
		mouseX: Int,
		mouseY: Int,
		enabled: Boolean,
		labelColor: Int,
		valueColor: Int,
		hoverSlot: XclipsenMotionSlot,
	) {
		val width = right - left
		val labelX = left + ROW_PAD
		val hintKey = setting.hintKey(config)
		if (row.cachedStamp != hintKey || row.cachedKey !== setting) {
			row.cachedStamp = hintKey
			row.cachedKey = setting
			rowLabels[row] = XclipsenNebulaChrome.trim(font, setting.label, (width - ROW_PAD * 2) / 2)
			row.cachedText = XclipsenNebulaChrome.trim(font, setting.hint(config), width - ROW_PAD * 2 - font.width(rowLabels[row].orEmpty()) - 6)
		}
		context.text(font, rowLabels[row] ?: setting.label, labelX, top + 3, labelColor, false)
		context.text(font, row.cachedText, right - ROW_PAD - font.width(row.cachedText), top + 3, valueColor, false)
		val size = setting.cellSize(width)
		val gridLeft = left + setting.gridLeft(width)
		val gridTop = top + CellGridSetting.LABEL_HEIGHT
		val hoveredCell = if (enabled && hoverSlot.target === row) setting.cellAt(mouseX - left, mouseY - top, width) else -1
		val markedCell = setting.markedCell()
		val cursorCell = if (host.keyboardFocusVisible && row === focusedRow()) gridCursor else -1
		for (index in 0 until setting.cellCount) {
			val x = gridLeft + (index % setting.gridSize) * size
			val y = gridTop + (index / setting.gridSize) * size
			val active = setting.isActive(config, index)
			val hovered = index == hoveredCell
			XclipsenNebulaControls.drawCell(context, x, y, size, active, hovered, index == markedCell, enabled, accent)
			val cellLabel = setting.cellLabels[index]
			if (cellLabel != null) {
				val color = when {
					!enabled -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
					active || hovered -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
					else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
				}
				context.text(font, cellLabel, x + (size - font.width(cellLabel)) / 2 + 1, y + (size - font.lineHeight) / 2 + 1, color, false)
			}
			if (index == cursorCell) XclipsenNebulaControls.drawFocus(context, x, y, x + size - 1, y + size - 1, XclipsenUiTokens.RADIUS_CONTROL / 2, accent)
		}
	}

	/** Draws the open popup; call after `nextStratum`, so it covers everything else. */
	fun drawPopups(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		colorRow?.let { row -> colorPopup?.draw(context, font, popupBounds(row, COLOR_POPUP_WIDTH, COLOR_POPUP_HEIGHT)) }
		soundRow?.let { row -> soundPopup.draw(context, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT), mouseX, mouseY, delta) }
		listRow?.let { row -> listPopup.draw(context, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT), mouseX, mouseY, delta) }
		dropdownRow?.let { row -> dropdownPopup?.draw(context, font, fieldBounds(row), viewport, mouseX, mouseY) }
	}

	/** Whether the Sound Manager keeps the chosen sound silent, so the alert would go unheard. */
	private fun isMuted(setting: SoundSetting): Boolean =
		SoundManagerFeature.percent(setting.getId(config), setting.pitch.get(config).toFloat()) == 0

	/** The tooltip of a hovered row (its setting's description), cached per setting; null for anything else. */
	fun tooltipFor(target: Any?): Component? {
		val row = target as? SettingsRow ?: return null
		val setting = row.setting ?: return null
		// On the control itself the tooltip would cover the value that the wheel or the drag is changing.
		if (row === restRow || row === dragRow) return null
		if (setting is SoundSetting && isMuted(setting)) return MUTED_SOUND_TOOLTIP
		// A label that did not fit is shown whole here.
		val cut = rowLabels[row]?.let { it != setting.label } == true
		val text = if (cut) listOfNotNull(setting.label, setting.description).joinToString("\n") else setting.description ?: return null
		return tooltips.getOrPut(setting) { Component.literal(text) }
	}

	// endregion

	// region Input

	/** True while a popup or a key capture owns the pointer; the screen then has no hover targets. */
	fun blocksPointer(): Boolean = anyPopupOpen() || capture != null

	/** What lies under the pointer inside the panel: a focusable row, or null. */
	fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (form == null) return null
		val currentLayout = layout ?: return null
		if (mouseY < visibleTop() || mouseY >= visibleBottom()) return null
		return currentLayout.rowAt(mouseX - left, mouseY - top + scroll)
	}

	/**
	 * Clicks that belong to the panel before anything else: a running key capture and open popups. True when the click
	 * was used up; a capture that takes no mouse button is cancelled and the click goes on (unless it hit the same key).
	 */
	fun clickFirst(click: MouseButtonEvent): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		capture?.let { capture ->
			if (capture.key.acceptsMouse) {
				// While capturing, the next mouse button anywhere becomes the binding, like a key press.
				finishCapture(capture, InputConstants.Type.MOUSE.getOrCreate(click.button()))
				return true
			}
			cancelCapture(CAPTURE_CANCELED)
			return (targetAt(mouseX, mouseY) as? SettingsRow)?.let { keyAt(it, mouseX, mouseY) } === capture.key
		}
		colorRow?.let { row ->
			val popup = colorPopup
			if (popup != null && popup.isOpen) {
				popup.mouseClicked(mouseX, mouseY, popupBounds(row, COLOR_POPUP_WIDTH, COLOR_POPUP_HEIGHT))
				if (popup.isOpen) onValueChanged() else closePopups()
				return true
			}
		}
		soundRow?.let { row -> if (handleListPopupClick(soundPopup, row, click, mouseX, mouseY)) return true }
		listRow?.let { row -> if (handleListPopupClick(listPopup, row, click, mouseX, mouseY)) return true }
		dropdownRow?.let { row ->
			val popup = dropdownPopup
			if (popup != null && popup.isOpen) {
				if (!popup.mouseClicked(mouseX, mouseY, fieldBounds(row), viewport)) popup.close()
				if (!popup.isOpen) closePopups()
				onValueChanged()
				return true
			}
		}
		return false
	}

	/** Every click disarms a two-step button, unless it is that button's confirming click. */
	fun disarmUnless(target: Any?) {
		if (armedButton != null && (target as? SettingsRow)?.setting !== armedButton) armedButton = null
	}

	/** A click on a [target] from [targetAt] activates the row; right-click on a key row unbinds it. */
	fun click(target: Any?, click: MouseButtonEvent, doubled: Boolean): Boolean {
		when (target) {
			is SettingsRow -> when (click.button()) {
				InputConstants.MOUSE_BUTTON_LEFT -> activateRow(target, click, doubled)
				InputConstants.MOUSE_BUTTON_RIGHT -> keyAt(target, click.x().toInt(), click.y().toInt())
					?.takeIf { target.setting?.isEnabled(config) == true }?.let { assignKey(target, it, it.unboundValue) }
			}
			else -> return false
		}
		return true
	}

	fun mouseDragged(click: MouseButtonEvent): Boolean {
		colorRow?.let { row ->
			if (colorPopup?.mouseDragged(click.button(), click.x().toInt(), click.y().toInt(), popupBounds(row, COLOR_POPUP_WIDTH, COLOR_POPUP_HEIGHT)) == true) {
				onValueChanged()
				return true
			}
		}
		wipe?.let {
			wipeTo(it, click.x().toInt(), click.y().toInt())
			return true
		}
		held?.let {
			if (hypot(click.x() - it.x, click.y() - it.y) >= XclipsenNebulaList.DRAG_THRESHOLD) it.moving = true
			return true
		}
		val row = dragRow
		val slider = row?.setting as? SliderSetting
		if (row != null && slider != null) {
			setSliderFromMouse(row, slider, click.x().toInt())
			return true
		}
		return false
	}

	/** Gives every switch between the last place of the pointer and this one the state of the first; quick moves skip none. */
	private fun wipeTo(wipe: Wipe, mouseX: Int, mouseY: Int) {
		val steps = (maxOf(abs(mouseX - wipe.x), abs(mouseY - wipe.y)) / WIPE_STEP).coerceAtLeast(1)
		var changed = false
		for (step in 1..steps) {
			val row = targetAt(wipe.x + (mouseX - wipe.x) * step / steps, wipe.y + (mouseY - wipe.y) * step / steps) as? SettingsRow ?: continue
			val setting = row.setting as? ToggleSetting ?: continue
			if (setting !in wipe.settings || !setting.isEnabled(config) || setting.get(config) == wipe.on) continue
			setting.set(config, wipe.on)
			switchMotion.start(setting, host.animationsEnabled)
			changed = true
		}
		wipe.x = mouseX
		wipe.y = mouseY
		if (changed) onValueChanged()
	}

	fun mouseReleased() {
		dragRow = null
		wipe = null
		colorPopup?.mouseReleased()
		val pressed = held ?: return
		held = null
		if (!pressed.moving) pressed.click()
	}

	/** What is being dragged out of the form ([ChipRowSetting.Chip.option], [KeyTextSetting.dragOption]), or null. */
	fun draggedOption(): Any? = held?.takeIf { it.moving }?.option

	/** The dragged chip's text, for the label at the pointer; "" without a drag. */
	fun dragLabel(): String = held?.takeIf { it.moving }?.label.orEmpty()

	/** Ends a drag without a drop; true when one was running. */
	fun cancelDrag(): Boolean = (draggedOption() != null).also { held = null }

	/** Runs [click] now, or with the release when [option] can be dragged away. */
	private fun pressOrHold(option: Any?, label: String, click: MouseButtonEvent?, action: () -> Unit) {
		if (option == null || click == null) action() else held = Held(option, label, click.x(), click.y(), action)
	}

	/** The key under the pointer in [row]: of a keybind row, a chip or a [KeyTextSetting]. */
	private fun keyAt(row: SettingsRow, mouseX: Int, mouseY: Int): KeybindSetting? = when (val setting = row.setting) {
		is KeybindSetting -> setting
		is KeyTextSetting -> setting.key.takeIf { keyTextPart(row, mouseX) == KeyTextPart.KEY }
		is ChipRowSetting -> setting.chips.getOrNull(setting.chipAt(mouseX - left - row.left, mouseY - (top + row.top - scroll)))?.key
		else -> null
	}

	private enum class KeyTextPart { KEY, TEXT, REMOVE }

	private fun keyTextPart(row: SettingsRow, mouseX: Int): KeyTextPart {
		val x = mouseX - left - row.left
		return when {
			x < ROW_PAD + KEY_TEXT_KEY_WIDTH -> KeyTextPart.KEY
			x >= row.width - ROW_PAD - REMOVE_WIDTH -> KeyTextPart.REMOVE
			else -> KeyTextPart.TEXT
		}
	}

	/** Formats the key's name into [row] when it changed. */
	private fun cacheKeyText(row: SettingsRow, key: KeybindSetting, maxWidth: Int) {
		val name = if (key === capture?.key) CAPTURE_PROMPT else key.get(config)
		if (row.cachedKey == name) return
		row.cachedKey = name
		row.cachedText = XclipsenNebulaChrome.trim(font, if (key === capture?.key) CAPTURE_PROMPT else key.displayName(name), maxWidth)
	}

	/**
	 * What the wheel would change at this place: a slider on its rail or value, or a number field. Labels never, so most
	 * of the page is free for scrolling.
	 */
	private fun wheelRowAt(mouseX: Int, mouseY: Int): SettingsRow? {
		if (blocksPointer()) return null
		val row = targetAt(mouseX, mouseY) as? SettingsRow ?: return null
		val setting = row.setting ?: return null
		val from = when (setting) {
			is SliderSetting -> railLeft(row) - SLIDER_GRAB
			is NumberSetting -> fieldLeft(row, setting)
			else -> return null
		}
		return row.takeIf { mouseX >= from && setting.isEnabled(config) }
	}

	private fun trackRest(mouseX: Int, mouseY: Int) {
		val scrolledHere = scrolledX != Int.MIN_VALUE && abs(mouseX - scrolledX) <= REST_RADIUS && abs(mouseY - scrolledY) <= REST_RADIUS
		if (!scrolledHere) scrolledX = Int.MIN_VALUE
		val row = if (scrolledHere) null else wheelRowAt(mouseX, mouseY)
		if (row === restRow) return
		restRow = row
		restSince = XclipsenMotion.now()
		wheelRemainder = 0.0
	}

	/** The wheel scrolled the page with the pointer there: until the pointer moves on, what comes under it is not changed. */
	fun onPageScrolled(mouseX: Int, mouseY: Int) {
		scrolledX = mouseX
		scrolledY = mouseY
		restRow = null
	}

	/** Steps the slider or number the pointer rests on, ten steps at once with Shift; false when the wheel is for the page. */
	private fun wheelValue(mouseX: Int, mouseY: Int, amount: Double): Boolean {
		val row = restRow ?: return false
		if (row !== wheelRowAt(mouseX, mouseY) || XclipsenMotion.now() - restSince < REST_MILLIS) return false
		wheelRemainder += amount
		val turns = wheelRemainder.toInt()
		if (turns == 0) return true
		wheelRemainder -= turns
		val steps = if (Minecraft.getInstance().hasShiftDown()) turns * SHIFT_STEPS else turns
		when (val setting = row.setting) {
			is SliderSetting -> {
				setting.stepBy(config, steps)
				onValueChanged()
			}
			is NumberSetting -> {
				val box = textBoxes[setting] ?: return true
				// The field's own responder stores the value.
				box.value = setting.stepped(config, steps.toLong())
				if (!box.isFocused) box.moveCursorToStart(false)
			}
			else -> Unit
		}
		return true
	}

	/** Scrolls an open popup (any open popup swallows the wheel), changes the value under the resting pointer or scrolls the rows. */
	fun mouseScrolled(mouseX: Int, mouseY: Int, verticalAmount: Double): Boolean {
		soundRow?.let { row ->
			if (soundPopup.mouseScrolled(mouseX, mouseY, verticalAmount, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT))) return true
		}
		listRow?.let { row ->
			if (listPopup.mouseScrolled(mouseX, mouseY, verticalAmount, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT))) return true
		}
		dropdownRow?.let { row ->
			if (dropdownPopup?.mouseScrolled(mouseX, mouseY, verticalAmount, fieldBounds(row), viewport) == true) return true
		}
		if (anyPopupOpen() || wheelValue(mouseX, mouseY, verticalAmount)) return true
		if (form != null && clip == null && mouseX >= left && mouseX < right + XclipsenNebulaChrome.PAD && mouseY >= top && mouseY < bottom) {
			scroll = (scroll - (verticalAmount * XclipsenNebulaChrome.SCROLL_STEP).toInt()).coerceIn(0, maxScroll())
			onPageScrolled(mouseX, mouseY)
			return true
		}
		return false
	}

	/**
	 * Keys that belong to the panel first: every key while capturing (Escape cancels, Backspace/Delete unbind), the
	 * open popup's keys, and Escape closing a popup. False when the screen should handle the key.
	 */
	fun keyPressed(input: KeyEvent): Boolean {
		capture?.let { capture ->
			when (input.key()) {
				InputConstants.KEY_ESCAPE -> cancelCapture(CAPTURE_CANCELED)
				InputConstants.KEY_BACKSPACE, InputConstants.KEY_DELETE -> assignKey(capture.row, capture.key, capture.key.unboundValue)
				else -> finishCapture(capture, InputConstants.getKey(input))
			}
			return true
		}
		if (soundPopup.isOpen && soundPopup.keyPressed(input)) {
			if (!soundPopup.isOpen) closePopups()
			return true
		}
		if (listPopup.isOpen && listPopup.keyPressed(input)) {
			if (!listPopup.isOpen) closePopups()
			return true
		}
		if (dropdownPopup?.isOpen == true && dropdownPopup?.keyPressed(input) == true) {
			if (dropdownPopup?.isOpen != true) closePopups()
			return true
		}
		if (input.key() == InputConstants.KEY_ESCAPE && anyPopupOpen()) {
			closePopups()
			return true
		}
		if (input.key() == InputConstants.KEY_DELETE) {
			val slider = focusedRow()?.setting as? SliderSetting
			if (slider != null && host.keyboardFocusVisible && slider.isEnabled(config) && resetSlider(slider)) return true
		}
		if (input.key() == InputConstants.KEY_RETURN || input.key() == InputConstants.KEY_NUMPADENTER) {
			for ((setting, box) in textBoxes) {
				val submit = setting.onSubmit ?: continue
				if (!box.isFocused || !box.visible || !setting.isEnabled(config)) continue
				submit(host.actions)
				onValueChanged()
				return true
			}
		}
		return false
	}

	/** A click while a searchable list (sound or [SearchListSetting]) is open: its search field, a row, or outside to close. */
	private fun handleListPopupClick(popup: XclipsenSearchListPopup<*>, row: SettingsRow, click: MouseButtonEvent, mouseX: Int, mouseY: Int): Boolean {
		if (!popup.isOpen) return false
		val bounds = popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT)
		if (bounds.contains(mouseX, mouseY) && popup.searchField.isMouseOver(click.x(), click.y())) {
			host.focusedWidget = popup.searchField
			popup.searchField.mouseClicked(click, false)
			return true
		}
		popup.mouseClicked(mouseX, mouseY, bounds)
		if (!popup.isOpen) closePopups()
		return true
	}

	private fun activateRow(row: SettingsRow, click: MouseButtonEvent?, doubled: Boolean) {
		val setting = row.setting ?: return
		val again = doubled && row === pressedSlider
		pressedSlider = null
		if (setting !== armedButton) armedButton = null
		val onPath = click != null && resultPaths != null && if (setting is ChipRowSetting) {
			click.y().toInt() < top + row.top - scroll + SettingsLayout.LIST_ROW_HEIGHT && click.x().toInt() >= resultPathLeft(row, setting)
		} else {
			setting !is CellGridSetting && click.x().toInt() in pathLeft(row) until pathRight(row, setting)
		}
		if (onPath) {
			host.openResult(setting)
			return
		}
		if (!setting.isEnabled(config)) return
		when (setting) {
			is ToggleSetting -> {
				setting.set(config, !setting.get(config))
				switchMotion.start(setting, host.animationsEnabled)
				if (click != null) {
					val switches = layout?.rows.orEmpty().mapNotNullTo(HashSet<Setting>()) { it.setting as? ToggleSetting }
					wipe = Wipe(setting.get(config), switches, click.x().toInt(), click.y().toInt())
				}
				onValueChanged()
			}
			is SliderSetting -> if (click != null && click.x().toInt() >= railLeft(row) - SLIDER_GRAB) {
				if (again && resetSlider(setting)) return
				pressedSlider = row
				dragRow = row
				setSliderFromMouse(row, setting, click.x().toInt())
			}
			is ColorSetting -> {
				closePopups()
				colorRow = row
				colorPopup = XclipsenColorPickerPopup(setting.label, { setting.get(config) }, { setting.set(config, it) }).also { it.toggle() }
			}
			is SoundSetting -> {
				if (click != null && click.x().toInt() >= left + row.right - ROW_PAD - PLAY_WIDTH) {
					XclipsenSoundPickerRenderer.preview(setting.getId(config), setting.volume.get(config).toFloat(), setting.pitch.get(config).toFloat())
					return
				}
				closePopups()
				soundRow = row
				soundPopup.open({ setting.getId(config) }) { id ->
					setting.setId(config, id)
					// Like the classic ClickGUI: picking a sound previews it at the configured volume and pitch.
					XclipsenSoundPickerRenderer.preview(id, setting.volume.get(config).toFloat(), setting.pitch.get(config).toFloat())
					closePopups()
				}
				host.focusedWidget = soundPopup.searchField
			}
			is DropdownSetting<*> -> openDropdown(row, setting)
			is SearchListSetting<*> -> openSearchList(row, setting)
			is TextSetting -> {
				if (setting is KeyTextSetting && click != null) {
					when (keyTextPart(row, click.x().toInt())) {
						KeyTextPart.KEY -> {
							pressOrHold(setting.dragOption, setting.get(config).ifBlank { setting.key.label }, click) { startCapture(row, setting.key) }
							return
						}
						KeyTextPart.REMOVE -> {
							setting.onRemove()
							return
						}
						KeyTextPart.TEXT -> Unit
					}
				}
				val box = textBoxes[setting] ?: return
				focusBox(box)
				if (click != null) box.mouseClicked(click, doubled)
			}
			is KeybindSetting -> startCapture(row, setting)
			is ButtonSetting -> {
				if (setting.confirmLabel != null) {
					val now = XclipsenMotion.now()
					if (armedButton !== setting) {
						armedButton = setting
						armedAt = now
						setting.confirmPrompt?.let { host.showStatus(it, false) }
						return
					}
					if (now - armedAt < setting.confirmGuardMillis) return
				}
				armedButton = null
				form?.normalize(config)
				setting.action(host.actions)
			}
			is ActionValueSetting -> {
				form?.normalize(config)
				setting.action(host.actions)
				onValueChanged()
			}
			is CellGridSetting -> {
				val cell = if (click != null) {
					setting.cellAt(click.x().toInt() - left - row.left, click.y().toInt() - (top + row.top - scroll), row.width)
				} else {
					gridCursor.coerceIn(0, setting.cellCount - 1)
				}
				if (cell < 0) return
				setting.toggle(config, cell)
				onValueChanged()
			}
			is ChipRowSetting -> {
				val index = if (click != null) {
					setting.chipAt(click.x().toInt() - left - row.left, click.y().toInt() - (top + row.top - scroll))
				} else {
					gridCursor.coerceAtMost(setting.chips.lastIndex)
				}
				val chip = setting.chips.getOrNull(index)?.takeIf { it.isEnabled(config) } ?: return
				val key = chip.key
				pressOrHold(chip.option, chip.label, click) {
					if (key != null) {
						startCapture(row, key)
					} else if (setting is ChipListSetting<*> && chip.kind == ChipRowSetting.ChipKind.ADD) {
						openChipList(row, setting, chip)
					} else {
						chip.press(config)
						onValueChanged()
					}
				}
			}
			is SummarySetting -> setting.action(host.actions)
			is ExpanderSetting -> {
				setting.toggle()
				onValueChanged()
			}
			is NoteSetting, is ParagraphSetting, is CaptionSetting -> Unit
		}
	}

	private fun <T> openDropdown(row: SettingsRow, setting: DropdownSetting<T>) {
		closePopups()
		dropdownRow = row
		dropdownPopup = XclipsenDropdownPopup(setting.options(config), setting.optionLabel, { setting.get(config) }, { value ->
			setting.select(host.actions, value)
			onValueChanged()
		}).also { it.toggle() }
	}

	private fun <T> cycleDropdown(setting: DropdownSetting<T>, direction: Int) {
		val value = setting.cycle(config, direction) ?: return
		setting.onChange?.invoke(host.actions, value)
	}

	private fun <T> openSearchList(row: SettingsRow, setting: SearchListSetting<T>) {
		closePopups()
		if (setting.options(config).isEmpty()) {
			host.showStatus(setting.emptyMessage, false)
			return
		}
		listRow = row
		@Suppress("UNCHECKED_CAST")
		val popup = listPopup as XclipsenSearchListPopup<T>
		popup.searchField.setHint(XclipsenNebulaChrome.hint(setting.searchHint))
		popup.open({ query -> setting.filter(config, query) }, setting.optionLabel, { it }, { setting.get(config) }, { value ->
			setting.set(config, value)
			closePopups()
			onValueChanged()
		})
		host.focusedWidget = popup.searchField
	}

	private fun <T> openChipList(row: SettingsRow, setting: ChipListSetting<T>, chip: ChipRowSetting.Chip) {
		closePopups()
		listRow = row
		// The row grows while entries are added; the list stays where it opened.
		val bounds = rowBounds(row)
		val chipTop = (top + row.top - scroll + chip.top).coerceIn(visibleTop(), visibleBottom().coerceAtLeast(visibleTop()))
		listAnchor = XclipsenPickerBounds(bounds.left + chip.left, chipTop, bounds.left + chip.left + SOUND_POPUP_WIDTH, chipTop + ChipRowSetting.HEIGHT)
		@Suppress("UNCHECKED_CAST")
		val popup = listPopup as XclipsenSearchListPopup<T>
		popup.searchField.setHint(XclipsenNebulaChrome.hint(setting.searchHint))
		val quick = setting.quickOption(config)
		popup.open(
			{ query -> setting.filter(config, query) }, { setting.entryLabel(it, quick) }, { it }, { null },
			{ option ->
				setting.toggle(config, option)
				onValueChanged()
				ensureLayout()
				gridCursor = setting.chips.lastIndex
			},
			isTicked = { setting.isChosen(config, it) },
		)
		host.focusedWidget = popup.searchField
	}

	/**
	 * What a fresh config holds for [setting]; null in the forms of the sub-screens, which edit an object of their own
	 * instead of the config.
	 */
	private fun defaultOf(setting: SliderSetting): Double? {
		if (resultPaths == null && form !is ModuleSettings) return null
		return sliderDefaults.getOrPut(setting) { setting.get(DEFAULTS).coerceIn(setting.min, setting.max) }
	}

	/** Back to the default; false when there is none. */
	private fun resetSlider(setting: SliderSetting): Boolean {
		val value = defaultOf(setting) ?: return false
		setting.set(config, value)
		onValueChanged()
		host.showStatus("${setting.label} is back at ${setting.format(value)}.", false)
		return true
	}

	private fun setSliderFromMouse(row: SettingsRow, setting: SliderSetting, mouseX: Int) {
		val railLeft = railLeft(row)
		setting.setProgress(config, (mouseX - railLeft).toDouble() / (railRight(row) - railLeft).coerceAtLeast(1))
		onValueChanged()
	}

	/** Starts capturing a key for [setting] (e.g. right after a sub-screen added a keybind row); false when not laid out. */
	fun startCapture(setting: KeybindSetting): Boolean {
		val row = ensureLayout()?.rows?.firstOrNull { it.setting === setting || (it.setting as? KeyTextSetting)?.key === setting } ?: return false
		startCapture(row, setting)
		ensureVisible(row)
		return true
	}

	private fun startCapture(row: SettingsRow, key: KeybindSetting) {
		closePopups()
		host.focusedWidget = null
		pendingTextFocus = null
		capture = Capture(row, key)
		host.showStatus(if (key.acceptsMouse) CAPTURE_HINT else CAPTURE_KEY_HINT, false)
	}

	private fun finishCapture(capture: Capture, key: InputConstants.Key) {
		val setting = capture.key
		val keyName = setting.fromKey(key)
		if (keyName == null) {
			host.showStatus(setting.rejectMessage, true)
			return
		}
		assignKey(capture.row, setting, keyName)
		setting.onAssigned?.invoke(host.actions, keyName)
	}

	private fun assignKey(row: SettingsRow, setting: KeybindSetting, keyName: String) {
		capture = null
		row.cachedKey = null
		setting.set(config, keyName)
		val label = setting.displayName(keyName)
		host.showStatus(if (keyName == setting.unboundValue) "${setting.label} unbound." else "${setting.label} bound to $label.", false)
		onValueChanged()
	}

	private fun cancelCapture(message: String) {
		cancelCaptureSilently()
		host.showStatus(message, false)
	}

	fun isCapturing(): Boolean = capture != null

	fun cancelCaptureSilently() {
		capture?.row?.cachedKey = null
		capture = null
	}

	// endregion

	// region Keyboard focus

	fun focusCount(): Int = layout?.focusableRows?.size ?: 0

	fun focusedRow(): SettingsRow? = layout?.focusableRows?.getOrNull(focus)

	/** After [focus] moved onto the panel: scrolls the row into view and, like the classic ClickGUI, puts the cursor into a text row's field. */
	fun onFocusMoved() {
		val row = focusedRow() ?: return
		ensureVisible(row)
		val text = row.setting as? TextSetting
		if (text != null && text.isEnabled(config)) textBoxes[text]?.let(::focusBox)
	}

	/** Enter or Space on the focused row; false without focus. */
	fun activateFocused(): Boolean {
		val row = focusedRow() ?: return false
		// Sliders change with the arrow keys; a click at the row centre would jump them to the middle.
		if (row.setting !is SliderSetting) activateRow(row, null, false)
		return true
	}

	/** Left/Right on the focused row: steps a slider, cycles a dropdown, plays a sound, moves the cell cursor. */
	fun adjustFocused(direction: Int) {
		val row = focusedRow() ?: return
		val setting = row.setting ?: return
		if (!setting.isEnabled(config)) return
		when (setting) {
			is SliderSetting -> setting.stepBy(config, direction)
			is DropdownSetting<*> -> cycleDropdown(setting, direction)
			is SoundSetting -> {
				XclipsenSoundPickerRenderer.preview(setting.getId(config), setting.volume.get(config).toFloat(), setting.pitch.get(config).toFloat())
				return
			}
			is ChipRowSetting -> {
				val count = setting.chips.size.coerceAtLeast(1)
				gridCursor = Math.floorMod(gridCursor.coerceIn(0, count - 1) + direction, count)
				return
			}
			is CellGridSetting -> {
				gridCursor = Math.floorMod(gridCursor + direction, setting.cellCount)
				return
			}
			else -> return
		}
		onValueChanged()
	}

	private fun ensureVisible(row: SettingsRow) {
		if (clip != null) {
			host.reveal(row.top, row.bottom)
			return
		}
		val visible = bottom - top
		if (row.top < scroll) scroll = row.top
		if (row.bottom > scroll + visible) scroll = row.bottom - visible
		scroll = scroll.coerceIn(0, maxScroll())
	}

	// endregion

	// region State changes

	/** Shows [setting] (scrolled to a third of the height) and flashes its row briefly, e.g. for a search match. */
	fun jumpTo(setting: Setting) {
		val row = rowOf(setting) ?: return
		if (clip != null) host.reveal(row.top, row.bottom) else scroll = (row.top - (bottom - top) / 3).coerceIn(0, maxScroll())
		if (host.animationsEnabled) {
			flashSetting = setting
			flashStart = XclipsenMotion.now()
		}
	}

	/** After every value change: re-lay out when a row appeared or vanished, and close pickers of disabled settings. */
	fun onValueChanged() {
		host.onFormValueChanged()
		refreshStamp()
		colorRow?.setting?.let { if (!it.isEnabled(config)) closePopups() }
		soundRow?.setting?.let { if (!it.isEnabled(config)) closePopups() }
		listRow?.setting?.let { if (!it.isEnabled(config)) closePopups() }
		dropdownRow?.setting?.let { if (!it.isEnabled(config)) closePopups() }
	}

	fun closePopups() {
		colorPopup?.close()
		colorPopup = null
		colorRow = null
		if (soundPopup.close() && host.focusedWidget === soundPopup.searchField) host.focusedWidget = null
		soundRow = null
		if (listPopup.close() && host.focusedWidget === listPopup.searchField) host.focusedWidget = null
		listRow = null
		listAnchor = null
		dropdownPopup?.close()
		dropdownPopup = null
		dropdownRow = null
	}

	fun anyPopupOpen(): Boolean = colorRow != null || soundRow != null || listRow != null || dropdownRow != null

	/** Hides every text field, e.g. while the panel is covered; a focused one loses focus. */
	fun hideTextBoxes() {
		for (box in textBoxes.values) {
			box.visible = false
			if (box.isFocused) dropFocus(box)
		}
	}

	/** Focuses the text field of [setting] on the next [tick] (after a key capture, so the key is not typed into it). */
	fun focusTextLater(setting: TextSetting) {
		pendingTextFocus = setting
	}

	fun tick() {
		// Texts that change by themselves, e.g. a countdown, may need another number of lines or show another row.
		refreshStamp()
		val armed = armedButton
		if (armed != null && armed.confirmTimeoutMillis > 0L && XclipsenMotion.now() - armedAt >= armed.confirmTimeoutMillis) armedButton = null
		val setting = pendingTextFocus ?: return
		pendingTextFocus = null
		if (capture != null) return
		val row = rowOf(setting) ?: return
		val box = textBoxes[setting] ?: return
		ensureVisible(row)
		focusBox(box)
		// What is there is selected, so typing a name replaces it.
		box.moveCursorToEnd(false)
		box.setHighlightPos(0)
	}

	private fun refreshStamp() {
		layoutStamp = form?.let { SettingsLayout.visibilityStamp(it, config) } ?: 0L
	}

	// endregion

	// region Text fields

	private fun createTextBox(setting: TextSetting): EditBox {
		val box = EditBox(font, 0, 0, 100, font.lineHeight + 1, Component.empty())
		box.setMaxLength(setting.maxLength)
		box.setBordered(false)
		box.setTextShadow(false)
		box.setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
		box.setTextColorUneditable(XclipsenUiTokens.NEBULA_TEXT_DISABLED)
		if (setting.placeholder.isNotEmpty()) box.setHint(XclipsenNebulaChrome.hint(setting.placeholder))
		if (setting.masked) box.addFormatter(MASKED_TEXT)
		box.value = setting.get(config)
		// setValue leaves the cursor at the end and scrolls for the 100px start width; show the beginning instead.
		box.moveCursorToStart(false)
		box.setResponder { text ->
			val error = setting.validate?.invoke(text)
			if (error == null) {
				box.setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
				setting.set(config, text)
				host.clearErrorStatus()
				onValueChanged()
			} else {
				box.setTextColor(XclipsenUiTokens.NEBULA_DANGER)
				host.showStatus(error, true)
			}
		}
		box.visible = false
		host.addTextBox(box)
		return box
	}

	private fun focusBox(box: EditBox) {
		host.focusedWidget = box
		box.setFocused(true)
	}

	private fun dropFocus(box: EditBox) {
		box.setFocused(false)
		if (host.focusedWidget === box) host.focusedWidget = null
	}

	private fun hideTextBox(row: SettingsRow) {
		val box = (row.setting as? TextSetting)?.let(textBoxes::get) ?: return
		box.visible = false
	}

	private fun removeTextBoxes() {
		for (box in textBoxes.values) {
			if (box.isFocused) dropFocus(box)
			host.removeTextBox(box)
		}
		textBoxes.clear()
	}

	// endregion

	// region Geometry helpers

	/** A row's on-screen bounds, clamped into the visible area. */
	fun rowBounds(row: SettingsRow): XclipsenPickerBounds {
		val rowTop = (top + row.top - scroll).coerceIn(visibleTop(), visibleBottom().coerceAtLeast(visibleTop()))
		return XclipsenPickerBounds(left + row.left, rowTop, left + row.right, rowTop + row.height)
	}

	/** The value field of a row that has one: popups open below it. */
	private fun fieldBounds(row: SettingsRow): XclipsenPickerBounds {
		val bounds = rowBounds(row)
		return XclipsenPickerBounds(fieldLeft(row, row.setting), bounds.top, bounds.right - ROW_PAD, bounds.bottom)
	}

	/** Where the value field of a row begins: text fields are wider than pickers, both grow with the row. */
	private fun fieldLeft(row: SettingsRow, setting: Setting?): Int {
		if (setting is KeyTextSetting) return left + row.left + ROW_PAD + KEY_TEXT_KEY_WIDTH + KEY_TEXT_GAP
		val fieldWidth = if (setting is TextSetting) {
			(row.width * TEXT_FIELD_SHARE).toInt().coerceAtMost(TEXT_FIELD_MAX_WIDTH)
		} else {
			(row.width * FIELD_SHARE).toInt().coerceAtMost(FIELD_MAX_WIDTH)
		}
		return left + row.right - ROW_PAD - fieldWidth
	}

	private fun railLeft(row: SettingsRow): Int = fieldLeft(row, row.setting) + 1

	private fun railRight(row: SettingsRow): Int = left + row.right - ROW_PAD - row.valueWidth - SLIDER_VALUE_GAP

	/** The path column of a search result; empty in narrow rows, where the label and the field need the room. */
	private fun pathLeft(row: SettingsRow): Int = left + row.left + if (row.width >= RESULT_PATH_MIN_ROW) RESULT_PATH_LEFT else row.width

	private fun pathRight(row: SettingsRow, setting: Setting): Int = fieldLeft(row, setting) - 6

	/** The path of a chip row's search result: where the others have it, in narrow rows the right half of the label's line. */
	private fun resultPathLeft(row: SettingsRow, setting: Setting): Int =
		if (row.width >= RESULT_PATH_MIN_ROW) pathLeft(row) else minOf(left + row.left + row.width / 2, pathRight(row, setting))

	private fun popupBounds(row: SettingsRow, preferredWidth: Int, height: Int): XclipsenPickerBounds {
		val anchor = listAnchor?.takeIf { row === listRow } ?: fieldBounds(row)
		val width = maxOf(preferredWidth, anchor.right - anchor.left).coerceAtMost(viewport.right - viewport.left)
		val popupLeft = (anchor.right - width).coerceIn(viewport.left, (viewport.right - width).coerceAtLeast(viewport.left))
		val below = anchor.bottom + 2
		val popupTop = if (below + height <= viewport.bottom) below else (anchor.top - 2 - height).coerceAtLeast(viewport.top)
		return XclipsenPickerBounds(popupLeft, popupTop, popupLeft + width, (popupTop + height).coerceAtMost(viewport.bottom))
	}

	/** The row label trimmed to [maxWidth], cached on the row for the first width it is drawn at. */
	private fun label(row: SettingsRow, text: String, maxWidth: Int): String =
		rowLabels.getOrPut(row) { XclipsenNebulaChrome.trim(font, text, maxWidth) }

	@Suppress("UNCHECKED_CAST")
	private fun currentOptionLabel(setting: DropdownSetting<*>): String {
		val typed = setting as DropdownSetting<Any?>
		return typed.optionLabel(typed.get(config))
	}

	@Suppress("UNCHECKED_CAST")
	private fun searchListLabel(setting: SearchListSetting<*>, value: Any?): String = (setting as SearchListSetting<Any?>).optionLabel(value)

	// endregion

	companion object {
		private val NO_VALUE = Any()
		/** Read only, for the default of each slider. */
		private val DEFAULTS by lazy { BridgeConfig() }
		/** How long the pointer has to rest on a slider or number before the wheel changes it. */
		const val REST_MILLIS = 200L
		const val REST_RADIUS = 3
		const val SHIFT_STEPS = 10
		/** How far apart the places are that a wipe looks at, in pixels; less than a row. */
		const val WIPE_STEP = 6
		private val MUTED_SOUND_TOOLTIP: Component =
			Component.literal("This sound is at 0% in Visuals > Sound Manager, so you will not hear it. Pick another one or raise it there.")
		const val ROW_PAD = 4
		const val FIELD_HEIGHT = 13
		/** The value fields: a share of the row, so labels keep their room, and no wider than needed. */
		const val FIELD_SHARE = 0.48f
		const val FIELD_MAX_WIDTH = 130
		const val TEXT_FIELD_SHARE = 0.62f
		const val TEXT_FIELD_MAX_WIDTH = 220
		const val FIELD_PAD = 5
		const val FIELD_RADIUS = 3
		const val CHIP_RADIUS = 6
		const val MIN_KEY_WIDTH = 28
		const val KEY_TEXT_KEY_WIDTH = 64
		const val KEY_TEXT_GAP = 4
		/** The cross at the end of a [KeyTextSetting] with the gap before it. */
		const val REMOVE_WIDTH = 13
		const val COLOR_FIELD_WIDTH = 64
		const val CHEVRON_WIDTH = 13
		const val PLAY_WIDTH = 15
		const val PLAY_GAP = 3
		const val SLIDER_VALUE_GAP = 8
		const val SLIDER_GRAB = 5
		const val RESULT_PATH_LEFT = 150
		const val RESULT_PATH_MIN_ROW = 420
		const val RESULT_LABEL_INDENT = 14
		const val COLOR_POPUP_WIDTH = 190
		const val COLOR_POPUP_HEIGHT = 118
		const val SOUND_POPUP_WIDTH = 200
		const val FLASH_MILLIS = 600L
		const val CAPTURE_PROMPT = "Press a key..."
		const val CAPTURE_HINT = "Press a key or mouse button. Esc cancels, Backspace unbinds."
		const val CAPTURE_KEY_HINT = "Press a key to bind. Esc cancels, Backspace clears."
		const val CAPTURE_CANCELED = "Key capture canceled."

		/** Shows a secret field's text as `*`, so a token never appears on screen. */
		val MASKED_TEXT = EditBox.TextFormatter { text, _ -> FormattedCharSequence.forward(text, Style.EMPTY) { '*'.code } }
	}
}
