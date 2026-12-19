package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.settings.ActionValueSetting
import de.xclipsen.ircbridge.settings.ButtonSetting
import de.xclipsen.ircbridge.settings.CaptionSetting
import de.xclipsen.ircbridge.settings.CellGridSetting
import de.xclipsen.ircbridge.settings.ColorSetting
import de.xclipsen.ircbridge.settings.DropdownSetting
import de.xclipsen.ircbridge.settings.KeybindSetting
import de.xclipsen.ircbridge.settings.MultiSelectSetting
import de.xclipsen.ircbridge.settings.NoteSetting
import de.xclipsen.ircbridge.settings.SearchListSetting
import de.xclipsen.ircbridge.settings.Setting
import de.xclipsen.ircbridge.settings.SettingsActionContext
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.SettingsLayout
import de.xclipsen.ircbridge.settings.SettingsRow
import de.xclipsen.ircbridge.settings.SliderSetting
import de.xclipsen.ircbridge.settings.SoundSetting
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.ToggleSetting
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
import java.util.Locale

/**
 * The shared renderer and input handler of a declarative [SettingsForm]: the tab strip, the scrolled rows of every
 * setting kind, the shared pickers (colour, sound, searchable list, dropdown), key capture, two-step buttons, text
 * fields and keyboard focus. The Nebula ClickGUI shows a module's settings through it, every Nebula sub-screen its
 * forms, so a form row looks and behaves the same everywhere.
 *
 * The [Host] (the screen) supplies the working copy, registers the text fields as widgets and shows status messages.
 * The layout is cached (see [SettingsLayout]) and rebuilt only when the form, tab, width or visibility mask change.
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
	}

	var form: SettingsForm? = null
		private set
	var tab = 0
		private set
	var scroll = 0
		private set
	val tabs = XclipsenNebulaTabs()
	/** The keyboard focus inside the panel: tabs first, then the focusable rows; -1 = none. The screen keeps it in sync. */
	var focus = -1

	private var layout: SettingsLayout? = null
	private var layoutMask = 0L
	private var left = 0
	private var top = 0
	private var right = 0
	private var bottom = 0
	private var viewport = XclipsenPickerBounds(0, 0, 0, 0)

	private val soundPopup = XclipsenSoundPickerPopup(font)
	private var soundRow: SettingsRow? = null
	/** The searchable list of a [SearchListSetting]; typed per opened setting. */
	private val listPopup = XclipsenSearchListPopup<Any?>(font, "Search...", "No matches")
	private var listRow: SettingsRow? = null
	private var colorPopup: XclipsenColorPickerPopup? = null
	private var colorRow: SettingsRow? = null
	private var dropdownPopup: XclipsenDropdownPopup<*>? = null
	private var dropdownRow: SettingsRow? = null
	private var dragRow: SettingsRow? = null
	private var captureRow: SettingsRow? = null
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
	private val tooltips = IdentityHashMap<Setting, Component>()
	private val switchMotion = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private var flashSetting: Setting? = null
	private var flashStart = 0L

	private val config: BridgeConfig get() = host.config

	/** The popup search fields; the screen registers them as widgets once. */
	val popupSearchFields: List<EditBox> = listOf(soundPopup.searchField, listPopup.searchField)

	// region Form and geometry

	/**
	 * Shows [next]. A different form closes popups and capture and drops its text fields; [keepState] keeps the tab and
	 * scroll position (the same object's form rebuilt after a structural change), otherwise both reset.
	 */
	fun setForm(next: SettingsForm?, keepState: Boolean = false) {
		if (next === form) return
		closePopups()
		cancelCaptureSilently()
		armedButton = null
		gridCursor = 0
		focus = -1
		flashSetting = null
		pendingTextFocus = null
		removeTextBoxes()
		form = next
		if (keepState && next != null && next.usesTabs) {
			tab = tab.coerceIn(0, next.groups.lastIndex)
		} else {
			tab = 0
			if (!keepState) scroll = 0
		}
		layout = null
		refreshMask()
	}

	/** Reads the working copy again (it was replaced): text fields are recreated with the next layout. */
	fun reload() {
		closePopups()
		cancelCaptureSilently()
		removeTextBoxes()
		layout = null
		refreshMask()
	}

	/**
	 * The panel's content rectangle: tabs at [top], rows below, a scrollbar inside [right]. Popups stay within [viewport]
	 * (usually the window). Cheap; call it on every resize and whenever the area changes.
	 */
	fun setBounds(left: Int, top: Int, right: Int, bottom: Int, viewport: XclipsenPickerBounds) {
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

	fun bodyTop(): Int = top + if (tabs.count > 0) XclipsenNebulaTabs.HEIGHT + XclipsenNebulaChrome.PAD else 0

	fun bodyBottom(): Int = bottom

	fun contentHeight(): Int = layout?.contentHeight ?: 0

	fun maxScroll(): Int = (contentHeight() - (bodyBottom() - bodyTop())).coerceAtLeast(0)

	/** The width of a settings row, as the layout was built for. */
	fun rowWidth(): Int = right - XclipsenNebulaChrome.SCROLLBAR_SPACE - left

	fun ensureLayout(): SettingsLayout? {
		val current = form
		if (current == null) {
			layout = null
			if (tabs.count > 0) tabs.layout(font, emptyList(), 0)
			return null
		}
		val width = rowWidth()
		val cached = layout
		if (cached != null && cached.matches(current, tab, width, layoutMask)) return cached
		val built = SettingsLayout.build(current, tab, width, config)
		layout = built
		rowLabels.clear()
		for (row in built.rows) {
			val setting = row.setting as? TextSetting ?: continue
			textBoxes.getOrPut(setting) { createTextBox(setting) }
		}
		// Hidden until drawn; a field that is still laid out keeps its focus, so typing survives a re-layout.
		for ((setting, box) in textBoxes) {
			box.visible = false
			if (box.isFocused && built.rowOf(setting) == null) dropFocus(box)
		}
		tabs.layout(font, built.tabs, right - left)
		scroll = scroll.coerceIn(0, maxScroll())
		return built
	}

	fun rowOf(setting: Setting): SettingsRow? = ensureLayout()?.rowOf(setting)

	// endregion

	// region Rendering

	/** Draws the tabs, the visible rows (scissored) and the scrollbar; [hover] is the screen's hover slot. */
	fun draw(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float, hover: XclipsenMotionSlot) {
		val currentLayout = ensureLayout() ?: return
		val keyboard = host.keyboardFocusVisible
		tabs.draw(context, font, left, top, tab, hover.target as? XclipsenNebulaTabs.Target, if (keyboard && focus in 0 until tabs.count) focus else -1, accent)
		val bodyTop = bodyTop()
		val bodyBottom = bodyBottom()
		val rowLeft = left
		val rowRight = right - XclipsenNebulaChrome.SCROLLBAR_SPACE
		val focusedRow = focusedRow()
		context.enableScissor(left - 2, bodyTop, right + 2, bodyBottom)
		val rows = currentLayout.rows
		for (rowIndex in rows.indices) {
			val row = rows[rowIndex]
			val rowTop = bodyTop + row.top - scroll
			if (rowTop + row.height < bodyTop || rowTop > bodyBottom) {
				hideTextBox(row)
				continue
			}
			drawRow(context, accent, row, rowLeft, rowTop, rowRight, mouseX, mouseY, delta, hover)
			if (keyboard && row === focusedRow) XclipsenNebulaControls.drawFocus(context, rowLeft, rowTop, rowRight, rowTop + row.height, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, right - 2, bodyTop, bodyBottom, scroll, maxScroll(), currentLayout.contentHeight, accent)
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
			context.text(font, captionText(row, caption), left + 2, top + 3, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			context.fill(left + 2, top + row.height - 2, right, top + row.height - 1, XclipsenUiTokens.NEBULA_DIVIDER)
			return
		}
		val setting = row.setting ?: return
		if (setting is NoteSetting) {
			drawNote(context, row, setting, left, top, right)
			return
		}
		val enabled = setting.isEnabled(config)
		val bottom = top + row.height
		val hover = if (enabled) hoverSlot.amount(row) else 0f
		val active = row === colorRow || row === soundRow || row === listRow || row === dropdownRow || row === captureRow
		if (active) {
			XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, accent.selectedSurface)
		} else if (hover > 0f) {
			XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_CARD_HOVER, hover))
		}
		if (setting === flashSetting && XclipsenMotion.isRunning(flashStart, FLASH_MILLIS)) {
			val alpha = 1f - XclipsenMotion.progress(flashStart, FLASH_MILLIS)
			XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(accent.selectedBorder, alpha))
		}
		val labelColor = when {
			!enabled -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
			hover > 0f || active -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
		}
		val valueColor = if (enabled) XclipsenUiTokens.NEBULA_TEXT_MUTED else XclipsenUiTokens.NEBULA_TEXT_DISABLED
		val textY = top + (ROW_TEXT_HEIGHT - font.lineHeight) / 2 + 1
		val labelX = left + ROW_PAD
		val valueRight = right - ROW_PAD
		val labelWidth = right - left - ROW_PAD * 2
		when (setting) {
			is ToggleSetting -> {
				val switchX = valueRight - XclipsenNebulaControls.SWITCH_WIDTH
				context.text(font, label(row, setting.label, switchX - labelX - 4), labelX, textY, labelColor, false)
				XclipsenNebulaControls.drawSwitch(context, switchX, top + (row.height - XclipsenNebulaControls.SWITCH_HEIGHT) / 2, switchMotion.knob(setting, setting.get(config)), enabled, hover > 0f, accent)
			}
			is SliderSetting -> {
				val value = setting.get(config)
				if (value != row.cachedValue || row.cachedKey !== setting) {
					row.cachedValue = value
					row.cachedKey = setting
					val valueText = setting.format(value)
					val labelText = XclipsenNebulaChrome.trim(font, setting.label, labelWidth - font.width(valueText) - 6)
					row.cachedText = valueText
					rowLabels[row] = labelText
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, top + 3, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), top + 3, valueColor, false)
				XclipsenNebulaControls.drawSlider(context, labelX + 1, valueRight - 1, bottom - 6, setting.progress(config), enabled, hover > 0f || row === dragRow, accent)
			}
			is ColorSetting -> {
				val swatchX = valueRight - XclipsenNebulaControls.SWATCH_SIZE
				context.text(font, label(row, setting.label, swatchX - labelX - 4), labelX, textY, labelColor, false)
				XclipsenNebulaControls.drawSwatch(context, swatchX, top + (row.height - XclipsenNebulaControls.SWATCH_SIZE) / 2, ClientColor.parseRgb(setting.get(config)) ?: 0, enabled)
			}
			is SoundSetting -> {
				val id = setting.getId(config)
				if (row.cachedKey != id) {
					row.cachedKey = id
					row.cachedText = SoundCatalog.displayName(id)
					rowLabels[row] = XclipsenNebulaChrome.trim(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenNebulaChrome.trim(font, row.cachedText, labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is DropdownSetting<*> -> {
				val value = currentOptionLabel(setting)
				if (row.cachedKey != value) {
					row.cachedKey = value
					rowLabels[row] = XclipsenNebulaChrome.trim(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenNebulaChrome.trim(font, value, labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is MultiSelectSetting<*> -> {
				// A new list on every change (MultiSelectSetting.toggle), so comparing it is cheap and the summary is built once.
				val selected = setting.get(config)
				if (row.cachedKey != selected) {
					row.cachedKey = selected
					rowLabels[row] = XclipsenNebulaChrome.trim(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenNebulaChrome.trim(font, multiSelectSummary(setting), labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is SearchListSetting<*> -> {
				val value = setting.get(config)
				// A null value (e.g. an "add" list without a current pick) still gets its label once.
				val key = value ?: NO_VALUE
				if (row.cachedKey != key) {
					row.cachedKey = key
					rowLabels[row] = XclipsenNebulaChrome.trim(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenNebulaChrome.trim(font, searchListLabel(setting, value), labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is KeybindSetting -> {
				val keyName = if (row === captureRow) CAPTURE_PROMPT else setting.get(config)
				if (row.cachedKey != keyName) {
					row.cachedKey = keyName
					row.cachedText = if (row === captureRow) CAPTURE_PROMPT else setting.displayName(keyName)
				}
				context.text(font, label(row, setting.label, labelWidth / 2), labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, if (row === captureRow) accent.hover else valueColor, false)
			}
			is TextSetting -> {
				context.text(font, label(row, setting.label, labelWidth), labelX, top + 3, labelColor, false)
				val boxTop = top + 14
				val boxBottom = bottom - 2
				val box = textBoxes[setting]
				XclipsenShapes.roundedRect(context, labelX, boxTop, valueRight, boxBottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_INPUT)
				val focused = box != null && box.isFocused
				XclipsenShapes.roundedFrame(context, labelX, boxTop, valueRight, boxBottom, XclipsenUiTokens.RADIUS_CONTROL, if (focused) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER)
				if (box != null) {
					box.visible = true
					box.setEditable(enabled)
					if (!enabled && box.isFocused) dropFocus(box)
					box.setRectangle(valueRight - labelX - 8, font.lineHeight + 1, labelX + 4, boxTop + (boxBottom - boxTop - font.lineHeight) / 2 + 1)
					box.extractRenderState(context, mouseX, mouseY, delta)
				}
			}
			is ButtonSetting -> {
				XclipsenShapes.roundedFrame(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, if (enabled) XclipsenUiTokens.NEBULA_BORDER_STRONG else XclipsenUiTokens.NEBULA_BORDER)
				val armed = setting === armedButton
				val source = if (armed) setting.confirmLabel ?: setting.label else setting.label
				if (row.cachedKey !== source) {
					row.cachedKey = source
					row.cachedText = XclipsenNebulaChrome.trim(font, source, labelWidth)
				}
				val text = row.cachedText
				val color = when {
					!enabled -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
					setting.danger || armed -> XclipsenUiTokens.NEBULA_DANGER
					else -> labelColor
				}
				context.text(font, text, (left + right - font.width(text)) / 2, textY, color, false)
			}
			is ActionValueSetting -> {
				val stamp = setting.stateKey(config)
				if (row.cachedStamp != stamp || row.cachedKey !== setting) {
					row.cachedStamp = stamp
					row.cachedKey = setting
					rowLabels[row] = XclipsenNebulaChrome.trim(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenNebulaChrome.trim(font, setting.valueText(config), labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				val selectedValue = enabled && setting.selected(config)
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, if (selectedValue) accent.hover else valueColor, false)
			}
			is CellGridSetting -> drawCellGrid(context, accent, row, setting, left, top, right, mouseX, mouseY, enabled, labelColor, valueColor, hoverSlot)
			is NoteSetting, is CaptionSetting -> Unit
		}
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
		dropdownRow?.let { row -> dropdownPopup?.draw(context, font, rowBounds(row), viewport, mouseX, mouseY) }
	}

	/** The tooltip of a hovered row (its setting's description), cached per setting; null for anything else. */
	fun tooltipFor(target: Any?): Component? {
		val row = target as? SettingsRow ?: return null
		val setting = row.setting ?: return null
		val description = setting.description ?: return null
		return tooltips.getOrPut(setting) { Component.literal(description) }
	}

	// endregion

	// region Input

	/** True while a popup or a key capture owns the pointer; the screen then has no hover targets. */
	fun blocksPointer(): Boolean = anyPopupOpen() || captureRow != null

	/** What lies under the pointer inside the panel: a tab ([XclipsenNebulaTabs.Target]) or a focusable row. */
	fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (form == null) return null
		tabs.targetAt(left, top, mouseX, mouseY)?.let { return it }
		val currentLayout = layout ?: return null
		if (mouseY < bodyTop() || mouseY >= bodyBottom()) return null
		if (mouseX < left || mouseX >= right - XclipsenNebulaChrome.SCROLLBAR_SPACE) return null
		return currentLayout.rowAt(mouseY - bodyTop() + scroll)
	}

	/**
	 * Clicks that belong to the panel before anything else: a running key capture and open popups. True when the click
	 * was used up; a capture that takes no mouse button is cancelled and the click goes on (unless it hit the same row).
	 */
	fun clickFirst(click: MouseButtonEvent): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		captureRow?.let { row ->
			val setting = row.setting as KeybindSetting
			if (setting.acceptsMouse) {
				// While capturing, the next mouse button anywhere becomes the binding, like a key press.
				finishCapture(row, InputConstants.Type.MOUSE.getOrCreate(click.button()))
				return true
			}
			cancelCapture(CAPTURE_CANCELED)
			return targetAt(mouseX, mouseY) === row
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
				if (!popup.mouseClicked(mouseX, mouseY, rowBounds(row), viewport)) popup.close()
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

	/** A click on a [target] from [targetAt]: selects a tab or activates a row; right-click on a key row unbinds it. */
	fun click(target: Any?, click: MouseButtonEvent, doubled: Boolean): Boolean {
		when (target) {
			is XclipsenNebulaTabs.Target -> selectTab(target.index)
			is SettingsRow -> {
				val setting = target.setting
				when (click.button()) {
					InputConstants.MOUSE_BUTTON_LEFT -> activateRow(target, click, doubled)
					InputConstants.MOUSE_BUTTON_RIGHT -> if (setting is KeybindSetting && setting.isEnabled(config)) assignKey(target, setting, setting.unboundValue)
				}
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
		val row = dragRow
		val slider = row?.setting as? SliderSetting
		if (row != null && slider != null) {
			setSliderFromMouse(slider, click.x().toInt())
			return true
		}
		return false
	}

	fun mouseReleased() {
		dragRow = null
		colorPopup?.mouseReleased()
	}

	/** Scrolls an open popup (any open popup swallows the wheel) or the rows under the pointer. */
	fun mouseScrolled(mouseX: Int, mouseY: Int, verticalAmount: Double): Boolean {
		soundRow?.let { row ->
			if (soundPopup.mouseScrolled(mouseX, mouseY, verticalAmount, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT))) return true
		}
		listRow?.let { row ->
			if (listPopup.mouseScrolled(mouseX, mouseY, verticalAmount, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT))) return true
		}
		dropdownRow?.let { row ->
			if (dropdownPopup?.mouseScrolled(mouseX, mouseY, verticalAmount, rowBounds(row), viewport) == true) return true
		}
		if (anyPopupOpen()) return true
		if (form != null && mouseX >= left && mouseX < right + XclipsenNebulaChrome.PAD && mouseY >= bodyTop() && mouseY < bodyBottom()) {
			scroll = (scroll - (verticalAmount * XclipsenNebulaChrome.SCROLL_STEP).toInt()).coerceIn(0, maxScroll())
			return true
		}
		return false
	}

	/**
	 * Keys that belong to the panel first: every key while capturing (Escape cancels, Backspace/Delete unbind), the
	 * open popup's keys, and Escape closing a popup. False when the screen should handle the key.
	 */
	fun keyPressed(input: KeyEvent): Boolean {
		captureRow?.let { row ->
			val setting = row.setting as KeybindSetting
			when (input.key()) {
				InputConstants.KEY_ESCAPE -> cancelCapture(CAPTURE_CANCELED)
				InputConstants.KEY_BACKSPACE, InputConstants.KEY_DELETE -> assignKey(row, setting, setting.unboundValue)
				else -> finishCapture(row, InputConstants.getKey(input))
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
		if (setting !== armedButton) armedButton = null
		if (!setting.isEnabled(config)) return
		when (setting) {
			is ToggleSetting -> {
				setting.set(config, !setting.get(config))
				switchMotion.start(setting, host.animationsEnabled)
				onValueChanged()
			}
			is SliderSetting -> if (click != null) {
				dragRow = row
				setSliderFromMouse(setting, click.x().toInt())
			}
			is ColorSetting -> {
				closePopups()
				colorRow = row
				colorPopup = XclipsenColorPickerPopup(setting.label, { setting.get(config) }, { setting.set(config, it) }).also { it.toggle() }
			}
			is SoundSetting -> {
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
			is MultiSelectSetting<*> -> openMultiSelect(row, setting)
			is SearchListSetting<*> -> openSearchList(row, setting)
			is TextSetting -> {
				val box = textBoxes[setting] ?: return
				focusBox(box)
				if (click != null) box.mouseClicked(click, doubled)
			}
			is KeybindSetting -> startCapture(row)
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
					setting.cellAt(click.x().toInt() - left, click.y().toInt() - (bodyTop() + row.top - scroll), rowWidth())
				} else {
					gridCursor.coerceIn(0, setting.cellCount - 1)
				}
				if (cell < 0) return
				setting.toggle(config, cell)
				onValueChanged()
			}
			is NoteSetting, is CaptionSetting -> Unit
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

	private fun <T> openMultiSelect(row: SettingsRow, setting: MultiSelectSetting<T>) {
		closePopups()
		dropdownRow = row
		dropdownPopup = XclipsenDropdownPopup(
			setting.options(config), setting.optionLabel, { setting.get(config).firstOrNull() },
			{ value ->
				setting.toggle(config, value)
				onValueChanged()
			},
			isChecked = { setting.isSelected(config, it) },
		).also { it.toggle() }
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
		popup.searchField.setHint(Component.literal(setting.searchHint))
		popup.open({ query -> setting.filter(config, query) }, setting.optionLabel, { it }, { setting.get(config) }, { value ->
			setting.set(config, value)
			closePopups()
			onValueChanged()
		})
		host.focusedWidget = popup.searchField
	}

	private fun setSliderFromMouse(setting: SliderSetting, mouseX: Int) {
		val railLeft = left + ROW_PAD
		val railRight = right - XclipsenNebulaChrome.SCROLLBAR_SPACE - ROW_PAD
		setting.setProgress(config, (mouseX - railLeft).toDouble() / (railRight - railLeft).coerceAtLeast(1))
		onValueChanged()
	}

	/** Starts capturing a key for [setting] (e.g. right after a sub-screen added a keybind row); false when not laid out. */
	fun startCapture(setting: KeybindSetting): Boolean {
		val row = rowOf(setting) ?: return false
		startCapture(row)
		ensureVisible(row)
		return true
	}

	private fun startCapture(row: SettingsRow) {
		closePopups()
		host.focusedWidget = null
		pendingTextFocus = null
		captureRow = row
		host.showStatus(if ((row.setting as? KeybindSetting)?.acceptsMouse == false) CAPTURE_KEY_HINT else CAPTURE_HINT, false)
	}

	private fun finishCapture(row: SettingsRow, key: InputConstants.Key) {
		val setting = row.setting as? KeybindSetting ?: return
		val keyName = setting.fromKey(key)
		if (keyName == null) {
			host.showStatus(setting.rejectMessage, true)
			return
		}
		assignKey(row, setting, keyName)
		setting.onAssigned?.invoke(host.actions, keyName)
	}

	private fun assignKey(row: SettingsRow, setting: KeybindSetting, keyName: String) {
		captureRow = null
		row.cachedKey = null
		setting.set(config, keyName)
		val label = setting.displayName(keyName)
		host.showStatus(if (keyName == setting.unboundValue) "${setting.label} unbound." else "${setting.label} bound to $label.", false)
		onValueChanged()
	}

	private fun cancelCapture(message: String) {
		captureRow?.cachedKey = null
		captureRow = null
		host.showStatus(message, false)
	}

	fun isCapturing(): Boolean = captureRow != null

	fun cancelCaptureSilently() {
		captureRow?.cachedKey = null
		captureRow = null
	}

	// endregion

	// region Keyboard focus

	fun focusCount(): Int = tabs.count + (layout?.focusableRows?.size ?: 0)

	fun focusedRow(): SettingsRow? {
		if (focus < tabs.count) return null
		return layout?.focusableRows?.getOrNull(focus - tabs.count)
	}

	/** After [focus] moved onto the panel: scrolls the row into view and, like the classic ClickGUI, puts the cursor into a text row's field. */
	fun onFocusMoved() {
		val row = focusedRow() ?: return
		ensureVisible(row)
		val text = row.setting as? TextSetting
		if (text != null && text.isEnabled(config)) textBoxes[text]?.let(::focusBox)
	}

	/** Enter or Space on the focused tab or row; false without focus. */
	fun activateFocused(): Boolean {
		if (focus < 0) return false
		if (focus < tabs.count) {
			selectTab(focus)
			return true
		}
		val row = focusedRow() ?: return false
		// Sliders change with the arrow keys; a click at the row centre would jump them to the middle.
		if (row.setting !is SliderSetting) activateRow(row, null, false)
		return true
	}

	/** Left/Right on the focused row: steps a slider, cycles a dropdown, moves the cell cursor. */
	fun adjustFocused(direction: Int) {
		val row = focusedRow() ?: return
		val setting = row.setting ?: return
		if (!setting.isEnabled(config)) return
		when (setting) {
			is SliderSetting -> setting.stepBy(config, direction)
			is DropdownSetting<*> -> cycleDropdown(setting, direction)
			is CellGridSetting -> {
				gridCursor = Math.floorMod(gridCursor + direction, setting.cellCount)
				return
			}
			else -> return
		}
		onValueChanged()
	}

	private fun ensureVisible(row: SettingsRow) {
		val visible = bodyBottom() - bodyTop()
		if (row.top < scroll) scroll = row.top
		if (row.bottom > scroll + visible) scroll = row.bottom - visible
		scroll = scroll.coerceIn(0, maxScroll())
	}

	// endregion

	// region State changes

	fun selectTab(index: Int) {
		if (index == tab) return
		closePopups()
		cancelCaptureSilently()
		tab = index
		scroll = 0
		gridCursor = 0
		armedButton = null
		refreshMask()
	}

	/** Shows [setting] (its tab, scrolled to a third of the height) and flashes its row briefly, e.g. for a search match. */
	fun jumpTo(setting: Setting) {
		val current = form ?: return
		if (current.usesTabs) {
			val index = current.groupIndexOf(setting).coerceAtLeast(0)
			if (index != tab) selectTab(index)
		}
		val row = rowOf(setting) ?: return
		scroll = (row.top - (bodyBottom() - bodyTop()) / 3).coerceIn(0, maxScroll())
		if (host.animationsEnabled) {
			flashSetting = setting
			flashStart = XclipsenMotion.now()
		}
	}

	/** After every value change: re-lay out when a row appeared or vanished, and close pickers of disabled settings. */
	fun onValueChanged() {
		host.onFormValueChanged()
		refreshMask()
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
		val armed = armedButton
		if (armed != null && armed.confirmTimeoutMillis > 0L && XclipsenMotion.now() - armedAt >= armed.confirmTimeoutMillis) armedButton = null
		val setting = pendingTextFocus ?: return
		pendingTextFocus = null
		if (captureRow != null) return
		val row = rowOf(setting) ?: return
		val box = textBoxes[setting] ?: return
		ensureVisible(row)
		focusBox(box)
		box.moveCursorToEnd(false)
	}

	private fun refreshMask() {
		layoutMask = form?.let { SettingsLayout.visibilityMask(it, config, tab) } ?: 0L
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
		if (setting.placeholder.isNotEmpty()) box.setHint(Component.literal(setting.placeholder))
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

	/** A row's on-screen bounds, clamped into the visible body. */
	fun rowBounds(row: SettingsRow): XclipsenPickerBounds {
		val rowTop = (bodyTop() + row.top - scroll).coerceIn(bodyTop(), bodyBottom())
		return XclipsenPickerBounds(left, rowTop, right - XclipsenNebulaChrome.SCROLLBAR_SPACE, rowTop + row.height)
	}

	private fun popupBounds(row: SettingsRow, preferredWidth: Int, height: Int): XclipsenPickerBounds {
		val anchor = rowBounds(row)
		// At least as wide as its row, so no control of the rows below peeks out beside the popup.
		val width = maxOf(preferredWidth, anchor.right - anchor.left).coerceAtMost(viewport.right - viewport.left)
		val popupLeft = anchor.left.coerceIn(viewport.left, (viewport.right - width).coerceAtLeast(viewport.left))
		val below = anchor.bottom + 2
		val popupTop = if (below + height <= viewport.bottom) below else (anchor.top - 2 - height).coerceAtLeast(viewport.top)
		return XclipsenPickerBounds(popupLeft, popupTop, popupLeft + width, (popupTop + height).coerceAtMost(viewport.bottom))
	}

	/** The row label trimmed to [maxWidth], cached on the row for the first width it is drawn at. */
	private fun label(row: SettingsRow, text: String, maxWidth: Int): String =
		rowLabels.getOrPut(row) { XclipsenNebulaChrome.trim(font, text, maxWidth) }

	private fun captionText(row: SettingsRow, caption: String): String =
		rowLabels.getOrPut(row) { caption.uppercase(Locale.ROOT) }

	@Suppress("UNCHECKED_CAST")
	private fun currentOptionLabel(setting: DropdownSetting<*>): String {
		val typed = setting as DropdownSetting<Any?>
		return typed.optionLabel(typed.get(config))
	}

	@Suppress("UNCHECKED_CAST")
	private fun multiSelectSummary(setting: MultiSelectSetting<*>): String {
		val typed = setting as MultiSelectSetting<Any?>
		return typed.summary(typed.get(config))
	}

	@Suppress("UNCHECKED_CAST")
	private fun searchListLabel(setting: SearchListSetting<*>, value: Any?): String = (setting as SearchListSetting<Any?>).optionLabel(value)

	// endregion

	companion object {
		private val NO_VALUE = Any()
		const val ROW_PAD = 6
		const val ROW_TEXT_HEIGHT = SettingsLayout.ROW_HEIGHT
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
