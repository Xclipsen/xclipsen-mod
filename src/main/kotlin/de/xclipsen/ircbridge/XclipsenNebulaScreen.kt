package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.settings.ActionValueSetting
import de.xclipsen.ircbridge.settings.ButtonSetting
import de.xclipsen.ircbridge.settings.CellGridSetting
import de.xclipsen.ircbridge.settings.ColorSetting
import de.xclipsen.ircbridge.settings.DropdownSetting
import de.xclipsen.ircbridge.settings.KeybindSetting
import de.xclipsen.ircbridge.settings.SearchListSetting
import de.xclipsen.ircbridge.settings.ModuleSettings
import de.xclipsen.ircbridge.settings.ModuleSettingsRegistry
import de.xclipsen.ircbridge.settings.Setting
import de.xclipsen.ircbridge.settings.SettingsActionContext
import de.xclipsen.ircbridge.settings.SettingsLayout
import de.xclipsen.ircbridge.settings.SettingsRow
import de.xclipsen.ircbridge.settings.SettingsSearchIndex
import de.xclipsen.ircbridge.settings.SliderSetting
import de.xclipsen.ircbridge.settings.SoundSetting
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.ToggleSetting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import java.io.IOException
import java.util.IdentityHashMap
import java.util.Locale

/**
 * The Nebula ClickGUI ("Purple Sky"): one window with the category sidebar, the module cards with the search, and a
 * fixed detail column with the selected module's declarative settings (see `docs/nebula-ui-plan.md`).
 *
 * Every layout (window geometry, cards, settings rows, tabs) is computed when the size, selection, tab, query or a
 * visibility-relevant value changes and cached; drawing, hit-testing, keyboard focus and scrolling read the caches, so
 * a frame formats no strings and builds no lists. Like the classic ClickGUI it edits a working copy and saves it on
 * close; module switches save at once.
 */
class XclipsenNebulaScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Xclipsen")), XclipsenConfigRefreshable {
	private var workingCopy: BridgeConfig = mod.config().copy()
	private var category: ConfigCategory = ConfigCategory.fromId(workingCopy.uiLastCategory) ?: ConfigCategory.entries.first()
	private var selected: ConfigSection? = null
	private var tab = 0
	private var detailScroll = 0
	private var cardScroll = 0
	private var overlayOpen = false
	private var statusText = ""
	private var statusError = false
	private var reloadOnReturn = false

	private val searchField: EditBox = EditBox(font, 0, 0, 100, 10, Component.empty()).apply {
		setMaxLength(MAX_QUERY_LENGTH)
		setBordered(false)
		setTextShadow(false)
		setHint(Component.literal("Search modules and settings..."))
		setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
		setResponder { onQueryChanged() }
	}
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
	/** The keyboard cursor cell of a focused [CellGridSetting] (Left/Right move it, Enter toggles it). */
	private var gridCursor = 0
	private val textBoxes = IdentityHashMap<TextSetting, EditBox>()
	/** Trimmed row labels per laid-out row, cleared with every new layout. */
	private val rowLabels = IdentityHashMap<SettingsRow, String>()
	private val tooltips = IdentityHashMap<Setting, Component>()

	private val searchIndex = SettingsSearchIndex(
		ConfigSection.entries.map { section ->
			val module = ModuleSettingsRegistry.of(section)
			SettingsSearchIndex.Module(section, section.label, section.description, module?.let(SettingsSearchIndex.Companion::entriesOf).orEmpty())
		},
	)
	private var matches: List<SettingsSearchIndex.Match<ConfigSection>> = emptyList()

	// Window geometry, recomputed on init and resize.
	private var compact = false
	private var winLeft = 0
	private var winTop = 0
	private var winRight = 0
	private var winBottom = 0
	private var sideRight = 0
	private var midLeft = 0
	private var midRight = 0
	private var detailLeft = 0
	private var categoryRowHeight = CATEGORY_ROW_HEIGHT

	// Cards, rebuilt when the size, category or query changes.
	private val cards = ArrayList<CardSlot>()
	private var cardsValid = false
	private var cardsHeight = 0

	// Detail layout, rebuilt when the module, tab, width or visibility mask changes.
	private var layout: SettingsLayout? = null
	private var layoutMask = 0L
	private var detailTitle = ""
	private var breadcrumb = ""
	private var tabLefts = IntArray(0)
	private var tabRights = IntArray(0)
	private var tabLabels = emptyArray<String>()

	// Animation slots (XclipsenMotion); a start of 0 means idle.
	private val openStart = XclipsenMotion.now()
	private var hoverTarget: Any? = null
	private var hoverStart = 0L
	private var switchTarget: Any? = null
	private var switchStart = 0L
	private var overlayStart = 0L
	private var flashSetting: Setting? = null
	private var flashStart = 0L

	// Keyboard focus: an index into categories, HUD editor, cards, tabs and rows (see focusTargetCount).
	private var focusIndex = -1

	private val actions = object : SettingsActionContext {
		override val config: BridgeConfig get() = workingCopy
		override val mod: XclipsenIrcBridgeClient get() = this@XclipsenNebulaScreen.mod

		override fun saveAndOpen(open: (parent: Screen) -> Unit) {
			if (!saveWorkingCopy("Failed to save module state.")) return
			reloadOnReturn = true
			open(this@XclipsenNebulaScreen)
		}

		override fun save(): Boolean = saveWorkingCopy("Failed to save config.")

		override fun showStatus(message: String, error: Boolean) = setStatus(message, error)
	}

	init {
		val remembered = ConfigSection.entries.firstOrNull { it.name == workingCopy.uiLastSection }
		if (remembered != null && remembered.category == category && ModuleSettingsRegistry.of(remembered) != null) {
			selected = remembered
		} else {
			selected = firstModuleWithSettings(category)
		}
		refreshLayoutMask()
	}

	override fun init() {
		addWidget(searchField)
		addWidget(soundPopup.searchField)
		addWidget(listPopup.searchField)
		textBoxes.values.forEach { addWidget(it) }
		computeGeometry()
	}

	/** Resizing or returning from a sub-screen keeps the widgets and only re-lays out; a sub-screen's save is reloaded. */
	override fun repositionElements() {
		if (reloadOnReturn) {
			reloadOnReturn = false
			reload()
		}
		computeGeometry()
	}

	override fun refreshAfterExternalConfigChange() {
		reloadOnReturn = true
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		saveWorkingCopy(null)
		minecraft.gui.setScreen(parent)
	}

	// region Rendering

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val accent = XclipsenUiTokens.accentPalette(workingCopy.uiAccentColor)
		val open = eased(openStart, XclipsenMotion.STANDARD_MILLIS)
		XclipsenNebulaBackdrop.draw(context, width, height, accent)
		ensureCards()
		val currentLayout = ensureLayout()
		updateHover(targetAt(mouseX, mouseY))

		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(0f, (1f - open) * OPEN_SLIDE)
		XclipsenShapes.roundedRect(context, winLeft, winTop, winRight, winBottom, XclipsenUiTokens.RADIUS_WINDOW, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_WINDOW, open))
		XclipsenShapes.roundedFrame(context, winLeft, winTop, winRight, winBottom, XclipsenUiTokens.RADIUS_WINDOW, XclipsenUiTokens.NEBULA_BORDER)
		drawSidebar(context, accent, mouseX, mouseY)
		drawCards(context, accent, mouseX, mouseY, delta)
		if (!compact) {
			context.fill(detailLeft, winTop + PAD, detailLeft + 1, winBottom - PAD, XclipsenUiTokens.NEBULA_DIVIDER)
			drawDetail(context, accent, currentLayout, detailLeft, mouseX, mouseY, delta)
		} else if (overlayOpen) {
			// The layer slides in through the pose: the rows are laid out (and their trimmed labels cached) at their final
			// position, so a label is never cached at the narrow width of a half-open layer.
			val slide = (1f - eased(overlayStart, XclipsenMotion.STANDARD_MILLIS)) * (winRight - midLeft)
			context.enableScissor(midLeft, winTop, winRight, winBottom)
			pose.pushMatrix()
			pose.translate(slide, 0f)
			XclipsenShapes.roundedRect(context, midLeft, winTop + 4, winRight - 4, winBottom - 4, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_POPUP)
			drawDetail(context, accent, currentLayout, midLeft, mouseX, mouseY, delta)
			pose.popMatrix()
			context.disableScissor()
		}
		pose.popMatrix()

		context.nextStratum()
		drawPopups(context, accent, mouseX, mouseY, delta)
		drawTooltip(context, mouseX, mouseY)
	}

	private fun drawSidebar(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int) {
		val left = winLeft + SIDEBAR_INSET
		val right = sideRight
		XclipsenShapes.roundedRect(context, left, winTop + SIDEBAR_INSET, right, winBottom - SIDEBAR_INSET, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_SIDEBAR)
		val keyboard = minecraft.lastInputType.isKeyboard
		if (compact) {
			XclipsenShapes.disc(context, (left + right) / 2f, winTop + PAD + 4f, 3f, accent.accent)
		} else {
			XclipsenShapes.disc(context, left + 9f, winTop + PAD + 4f, 3f, accent.accent)
			context.text(font, BRAND, left + 16, winTop + PAD, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		}
		val categories = ConfigCategory.entries
		for (index in categories.indices) {
			val entry = categories[index]
			val top = categoryTop(index)
			if (!compact && (index == 0 || entry.group != categories[index - 1].group)) {
				context.text(font, GROUP_CAPTIONS[entry.group.ordinal], left + 8, top - GROUP_CAPTION_HEIGHT + 2, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			}
			val bottom = top + categoryRowHeight
			val active = entry == category && matches.isEmpty()
			val hover = hoverAmount(entry)
			if (active) {
				XclipsenShapes.roundedRectGradient(context, left + 3, top, right - 3, bottom, XclipsenUiTokens.RADIUS_CONTROL, accent.selectedBorder, XclipsenMotion.fade(accent.gradientEnd, 0.08f))
				context.fill(left + 3, top + 3, left + 5, bottom - 3, accent.accent)
			} else if (hover > 0f) {
				XclipsenShapes.roundedRect(context, left + 3, top, right - 3, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_CARD_HOVER, hover))
			}
			val textColor = if (active || hover > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
			val iconY = top + (categoryRowHeight - XclipsenIcons.SIZE) / 2
			if (compact) {
				XclipsenIcons.draw(context, entry.icon, (left + right - XclipsenIcons.SIZE) / 2, iconY, textColor)
			} else {
				XclipsenIcons.draw(context, entry.icon, left + 9, iconY, if (active) accent.hover else textColor)
				val textY = top + (categoryRowHeight - font.lineHeight) / 2 + 1
				context.text(font, entry.label, left + 23, textY, textColor, false)
				val count = CATEGORY_COUNTS[index]
				context.text(font, count, right - 8 - font.width(count), textY, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			}
			if (keyboard && focusIndex == index) XclipsenNebulaControls.drawFocus(context, left + 3, top, right - 3, bottom, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		val hudTop = hudEditorTop()
		val hudBottom = hudTop + categoryRowHeight
		val hudHover = hoverAmount(HUD_EDITOR_TARGET)
		if (hudHover > 0f) XclipsenShapes.roundedRect(context, left + 3, hudTop, right - 3, hudBottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_CARD_HOVER, hudHover))
		context.fill(left + 6, hudTop - 4, right - 6, hudTop - 3, XclipsenUiTokens.NEBULA_DIVIDER)
		val hudColor = if (hudHover > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
		val hudIconY = hudTop + (categoryRowHeight - XclipsenIcons.SIZE) / 2
		if (compact) {
			XclipsenIcons.draw(context, XclipsenIcon.HUD_EDITOR, (left + right - XclipsenIcons.SIZE) / 2, hudIconY, hudColor)
		} else {
			XclipsenIcons.draw(context, XclipsenIcon.HUD_EDITOR, left + 9, hudIconY, hudColor)
			context.text(font, HUD_EDITOR_LABEL, left + 23, hudTop + (categoryRowHeight - font.lineHeight) / 2 + 1, hudColor, false)
		}
		if (keyboard && focusIndex == HUD_FOCUS_INDEX) XclipsenNebulaControls.drawFocus(context, left + 3, hudTop, right - 3, hudBottom, XclipsenUiTokens.RADIUS_CONTROL, accent)
	}

	private fun drawCards(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		val searchLeft = midLeft + PAD
		val searchRight = midRight - PAD
		val searchTop = winTop + PAD
		XclipsenShapes.roundedRect(context, searchLeft, searchTop, searchRight, searchTop + SEARCH_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_INPUT)
		val searchBorder = if (searchField.isFocused) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER
		XclipsenShapes.roundedFrame(context, searchLeft, searchTop, searchRight, searchTop + SEARCH_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, searchBorder)
		searchField.extractRenderState(context, mouseX, mouseY, delta)

		val top = cardsTop()
		val bottom = winBottom - PAD
		if (compact && overlayOpen && !XclipsenMotion.isRunning(overlayStart, XclipsenMotion.STANDARD_MILLIS)) return
		if (cards.isEmpty()) {
			val text = if (matches.isEmpty() && searchField.value.isNotBlank()) NO_MATCHES else NO_MODULES
			context.text(font, text, (midLeft + midRight - font.width(text)) / 2, top + 12, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		val keyboard = minecraft.lastInputType.isKeyboard
		val focusedCard = focusedCardIndex()
		context.enableScissor(midLeft, top, midRight, bottom)
		var cardIndex = 0
		for (slot in cards.indices) {
			val card = cards[slot]
			val x = midLeft + PAD + card.x
			val y = top + card.y - cardScroll
			if (y + card.height < top || y > bottom) {
				if (card.section != null) cardIndex++
				continue
			}
			val section = card.section
			if (section == null) {
				context.text(font, card.name, x + 2, y + 3, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
				continue
			}
			val isSelected = section == selected
			val hover = hoverAmount(card)
			val surface = if (isSelected) accent.selectedSurface else XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_CARD, XclipsenUiTokens.NEBULA_CARD_HOVER, hover)
			XclipsenShapes.roundedRect(context, x, y, x + card.width, y + card.height, XclipsenUiTokens.RADIUS_CARD, surface)
			XclipsenShapes.roundedFrame(context, x, y, x + card.width, y + card.height, XclipsenUiTokens.RADIUS_CARD, if (isSelected) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER)
			val enabled = section.isEnabled(workingCopy)
			val nameColor = if (section.toggleable && !enabled) XclipsenUiTokens.NEBULA_TEXT_MUTED else XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			context.text(font, card.name, x + CARD_PAD, y + CARD_PAD, nameColor, false)
			if (section.toggleable) {
				XclipsenNebulaControls.drawSwitch(context, x + card.width - CARD_PAD - XclipsenNebulaControls.SWITCH_WIDTH, y + CARD_PAD - 1, knob(section, enabled), true, hover > 0f, accent)
			}
			context.text(font, card.line1, x + CARD_PAD, y + CARD_PAD + 13, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			context.text(font, card.line2, x + CARD_PAD, y + CARD_PAD + 23, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			for (lineIndex in card.matchLines.indices) {
				val line = card.matchLines[lineIndex]
				val lineY = y + line.offset
				val lineHover = hoverTarget === line
				val color = when {
					line.entry == null -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
					lineHover -> accent.hover
					else -> accent.accent
				}
				context.text(font, line.text, x + CARD_PAD, lineY, color, false)
			}
			if (keyboard && cardIndex == focusedCard) XclipsenNebulaControls.drawFocus(context, x, y, x + card.width, y + card.height, XclipsenUiTokens.RADIUS_CARD, accent)
			cardIndex++
		}
		context.disableScissor()
		drawScrollbar(context, midRight - 4, top, bottom, cardScroll, maxCardScroll(), cardsHeight, accent)
	}

	private fun drawDetail(
		context: GuiGraphicsExtractor,
		accent: XclipsenAccentPalette,
		currentLayout: SettingsLayout?,
		left: Int,
		mouseX: Int,
		mouseY: Int,
		delta: Float,
	) {
		val right = winRight - PAD
		val section = selected
		if (section == null || currentLayout == null) {
			val text = NO_SELECTION
			context.text(font, text, (left + winRight - font.width(text)) / 2, (winTop + winBottom) / 2, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		val keyboard = minecraft.lastInputType.isKeyboard
		var textLeft = left + PAD
		if (compact) {
			val backHover = hoverAmount(BACK_TARGET)
			val backColor = if (backHover > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, BACK_ARROW, textLeft, winTop + PAD, backColor, false)
			textLeft += BACK_WIDTH
		}
		context.text(font, breadcrumb, textLeft, winTop + PAD, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		context.text(font, detailTitle, left + PAD, winTop + PAD + 13, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		if (section.toggleable) {
			XclipsenNebulaControls.drawSwitch(
				context, right - XclipsenNebulaControls.SWITCH_WIDTH, winTop + PAD + 12,
				knob(section, section.isEnabled(workingCopy)), true, hoverTarget === HEADER_SWITCH_TARGET, accent,
			)
		}
		val tabsTop = winTop + PAD + TITLE_BLOCK_HEIGHT
		for (index in tabLabels.indices) {
			val tabLeft = left + tabLefts[index]
			val tabRight = left + tabRights[index]
			val active = index == tab
			val hovered = hoverTarget == index
			if (active) {
				XclipsenShapes.roundedRectGradient(context, tabLeft, tabsTop, tabRight, tabsTop + TAB_HEIGHT, XclipsenUiTokens.RADIUS_PILL, accent.accent, accent.gradientEnd)
			} else if (hovered) {
				XclipsenShapes.roundedRect(context, tabLeft, tabsTop, tabRight, tabsTop + TAB_HEIGHT, XclipsenUiTokens.RADIUS_PILL, XclipsenUiTokens.NEBULA_CARD_HOVER)
			}
			val color = when {
				active -> XclipsenUiTokens.NEBULA_TEXT_ON_ACCENT
				hovered -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
				else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
			}
			val label = tabLabels[index]
			context.text(font, label, (tabLeft + tabRight - font.width(label)) / 2, tabsTop + (TAB_HEIGHT - font.lineHeight) / 2 + 1, color, false)
			if (keyboard && focusIndex == tabFocusStart() + index) XclipsenNebulaControls.drawFocus(context, tabLeft, tabsTop, tabRight, tabsTop + TAB_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}

		val bodyTop = detailBodyTop()
		val bodyBottom = detailBodyBottom()
		val rowLeft = left + PAD
		val rowRight = right - SCROLLBAR_SPACE
		val focusedRow = focusedRow()
		context.enableScissor(left, bodyTop, winRight, bodyBottom)
		val rows = currentLayout.rows
		for (rowIndex in rows.indices) {
			val row = rows[rowIndex]
			val top = bodyTop + row.top - detailScroll
			if (top + row.height < bodyTop || top > bodyBottom) {
				hideTextBox(row)
				continue
			}
			drawRow(context, accent, row, rowLeft, top, rowRight, mouseX, mouseY, delta)
			if (keyboard && row === focusedRow) XclipsenNebulaControls.drawFocus(context, rowLeft, top, rowRight, top + row.height, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		context.disableScissor()
		drawScrollbar(context, right - 2, bodyTop, bodyBottom, detailScroll, maxDetailScroll(), currentLayout.contentHeight, accent)
		if (statusText.isNotEmpty()) {
			val color = if (statusError) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, statusText, left + PAD, winBottom - PAD - font.lineHeight + 1, color, false)
		}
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
	) {
		val caption = row.caption
		if (caption != null) {
			context.text(font, captionText(row, caption), left + 2, top + 3, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			context.fill(left + 2, top + row.height - 2, right, top + row.height - 1, XclipsenUiTokens.NEBULA_DIVIDER)
			return
		}
		val setting = row.setting ?: return
		val enabled = setting.isEnabled(workingCopy)
		val bottom = top + row.height
		val hover = if (enabled) hoverAmount(row) else 0f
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
				XclipsenNebulaControls.drawSwitch(context, switchX, top + (row.height - XclipsenNebulaControls.SWITCH_HEIGHT) / 2, knob(setting, setting.get(workingCopy)), enabled, hover > 0f, accent)
			}
			is SliderSetting -> {
				val value = setting.get(workingCopy)
				if (value != row.cachedValue || row.cachedKey !== setting) {
					row.cachedValue = value
					row.cachedKey = setting
					val valueText = setting.format(value)
					val labelText = XclipsenControlRenderer.trimToWidth(font, setting.label, labelWidth - font.width(valueText) - 6)
					row.cachedText = valueText
					rowLabels[row] = labelText
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, top + 3, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), top + 3, valueColor, false)
				XclipsenNebulaControls.drawSlider(context, labelX + 1, valueRight - 1, bottom - 6, setting.progress(workingCopy), enabled, hover > 0f || row === dragRow, accent)
			}
			is ColorSetting -> {
				val swatchX = valueRight - XclipsenNebulaControls.SWATCH_SIZE
				context.text(font, label(row, setting.label, swatchX - labelX - 4), labelX, textY, labelColor, false)
				XclipsenNebulaControls.drawSwatch(context, swatchX, top + (row.height - XclipsenNebulaControls.SWATCH_SIZE) / 2, ClientColor.parseRgb(setting.get(workingCopy)) ?: 0, enabled)
			}
			is SoundSetting -> {
				val id = setting.getId(workingCopy)
				if (row.cachedKey != id) {
					row.cachedKey = id
					row.cachedText = SoundCatalog.displayName(id)
					rowLabels[row] = XclipsenControlRenderer.trimToWidth(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenControlRenderer.trimToWidth(font, row.cachedText, labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is DropdownSetting<*> -> {
				val value = currentOptionLabel(setting)
				if (row.cachedKey != value) {
					row.cachedKey = value
					rowLabels[row] = XclipsenControlRenderer.trimToWidth(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenControlRenderer.trimToWidth(font, value, labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is SearchListSetting<*> -> {
				val value = setting.get(workingCopy)
				if (row.cachedKey != value) {
					row.cachedKey = value
					rowLabels[row] = XclipsenControlRenderer.trimToWidth(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenControlRenderer.trimToWidth(font, searchListLabel(setting, value), labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, valueColor, false)
			}
			is KeybindSetting -> {
				val keyName = if (row === captureRow) CAPTURE_PROMPT else setting.get(workingCopy)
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
					if (!enabled && box.isFocused) setFocused(null)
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
					row.cachedText = XclipsenControlRenderer.trimToWidth(font, source, labelWidth)
				}
				val text = row.cachedText
				val color = when {
					!enabled -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
					setting.danger || armed -> XclipsenUiTokens.TEXT_ERROR
					else -> labelColor
				}
				context.text(font, text, (left + right - font.width(text)) / 2, textY, color, false)
			}
			is ActionValueSetting -> {
				val stamp = setting.stateKey(workingCopy)
				if (row.cachedStamp != stamp || row.cachedKey !== setting) {
					row.cachedStamp = stamp
					row.cachedKey = setting
					rowLabels[row] = XclipsenControlRenderer.trimToWidth(font, setting.label, labelWidth / 2)
					row.cachedText = XclipsenControlRenderer.trimToWidth(font, setting.valueText(workingCopy), labelWidth - font.width(rowLabels[row].orEmpty()) - 6)
				}
				val selectedValue = enabled && setting.selected(workingCopy)
				context.text(font, rowLabels[row] ?: setting.label, labelX, textY, labelColor, false)
				context.text(font, row.cachedText, valueRight - font.width(row.cachedText), textY, if (selectedValue) accent.hover else valueColor, false)
			}
			is CellGridSetting -> drawCellGrid(context, accent, row, setting, left, top, right, mouseX, mouseY, enabled, labelColor, valueColor)
		}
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
	) {
		val width = right - left
		val labelX = left + ROW_PAD
		val hintKey = setting.hintKey(workingCopy)
		if (row.cachedStamp != hintKey || row.cachedKey !== setting) {
			row.cachedStamp = hintKey
			row.cachedKey = setting
			rowLabels[row] = XclipsenControlRenderer.trimToWidth(font, setting.label, (width - ROW_PAD * 2) / 2)
			row.cachedText = XclipsenControlRenderer.trimToWidth(font, setting.hint(workingCopy), width - ROW_PAD * 2 - font.width(rowLabels[row].orEmpty()) - 6)
		}
		context.text(font, rowLabels[row] ?: setting.label, labelX, top + 3, labelColor, false)
		context.text(font, row.cachedText, right - ROW_PAD - font.width(row.cachedText), top + 3, valueColor, false)
		val size = setting.cellSize(width)
		val gridLeft = left + setting.gridLeft(width)
		val gridTop = top + CellGridSetting.LABEL_HEIGHT
		val hoveredCell = if (enabled && hoverTarget === row) setting.cellAt(mouseX - left, mouseY - top, width) else -1
		val markedCell = setting.markedCell()
		val cursorCell = if (minecraft.lastInputType.isKeyboard && row === focusedRow()) gridCursor else -1
		for (index in 0 until setting.cellCount) {
			val x = gridLeft + (index % setting.gridSize) * size
			val y = gridTop + (index / setting.gridSize) * size
			val active = setting.isActive(workingCopy, index)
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

	private fun drawPopups(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		colorRow?.let { row -> colorPopup?.draw(context, font, popupBounds(row, COLOR_POPUP_WIDTH, COLOR_POPUP_HEIGHT), XclipsenPopupStyle.NEBULA) }
		soundRow?.let { row -> soundPopup.draw(context, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT), mouseX, mouseY, delta) }
		listRow?.let { row -> listPopup.draw(context, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT), mouseX, mouseY, delta) }
		dropdownRow?.let { row -> dropdownPopup?.draw(context, font, rowBounds(row), windowBounds(), mouseX, mouseY, XclipsenPopupStyle.NEBULA) }
	}

	private fun drawTooltip(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		if (anyPopupOpen()) return
		when (val target = hoverTarget) {
			is ConfigCategory -> if (compact) context.setTooltipForNextFrame(font, CATEGORY_TOOLTIPS[target.ordinal], mouseX, mouseY)
			HUD_EDITOR_TARGET -> if (compact) context.setTooltipForNextFrame(font, HUD_EDITOR_TOOLTIP, mouseX, mouseY)
			is SettingsRow -> {
				val setting = target.setting ?: return
				val description = setting.description ?: return
				context.setTooltipForNextFrame(font, tooltips.getOrPut(setting) { Component.literal(description) }, mouseX, mouseY)
			}
		}
	}

	private fun drawScrollbar(context: GuiGraphicsExtractor, x: Int, top: Int, bottom: Int, scroll: Int, maxScroll: Int, total: Int, accent: XclipsenAccentPalette) {
		val track = bottom - top
		if (maxScroll <= 0 || total <= 0 || track < MIN_THUMB) return
		val thumb = (track * track / total).coerceIn(MIN_THUMB, track)
		val thumbTop = top + (track - thumb) * scroll.coerceIn(0, maxScroll) / maxScroll
		context.fill(x, top, x + 2, bottom, XclipsenUiTokens.NEBULA_TRACK)
		context.fill(x, thumbTop, x + 2, thumbTop + thumb, accent.translucent)
	}

	// endregion

	// region Input

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		val button = click.button()
		if (button < 0) return false
		// Mouse use hides the keyboard focus ring.
		focusIndex = -1
		captureRow?.let { row ->
			// While capturing, the next mouse button anywhere becomes the binding, like a key press.
			finishCapture(row, InputConstants.Type.MOUSE.getOrCreate(button))
			return true
		}
		if (handlePopupClick(click, mouseX, mouseY)) return true
		val target = targetAt(mouseX, mouseY)
		if (armedButton != null && (target as? SettingsRow)?.setting !== armedButton) armedButton = null
		// A click elsewhere leaves a text field; a text row takes the focus back in activateRow.
		if (target !== SEARCH_TARGET) setFocused(null)
		when (target) {
			is ConfigCategory -> selectCategory(target)
			HUD_EDITOR_TARGET -> openHudEditor()
			SEARCH_TARGET -> {
				setFocused(searchField)
				searchField.mouseClicked(click, doubled)
			}
			is CardSlot -> clickCard(target, mouseX, mouseY, button)
			is MatchLine -> target.entry?.let { jumpTo(target.section, it) }
			BACK_TARGET -> closeOverlay()
			HEADER_SWITCH_TARGET -> selected?.let(::toggleModule)
			is Int -> selectTab(target)
			is SettingsRow -> if (button == InputConstants.MOUSE_BUTTON_LEFT) activateRow(target, click, doubled)
			else -> return compact && overlayOpen || super.mouseClicked(click, doubled)
		}
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) return false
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
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		dragRow = null
		colorPopup?.mouseReleased()
		if (click.button() < 0) return false
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		soundRow?.let { row ->
			if (soundPopup.mouseScrolled(x, y, verticalAmount, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT))) return true
		}
		listRow?.let { row ->
			if (listPopup.mouseScrolled(x, y, verticalAmount, popupBounds(row, SOUND_POPUP_WIDTH, XclipsenSearchListPopup.PREFERRED_HEIGHT))) return true
		}
		dropdownRow?.let { row ->
			if (dropdownPopup?.mouseScrolled(x, y, verticalAmount, rowBounds(row), windowBounds()) == true) return true
		}
		if (anyPopupOpen()) return true
		val step = (verticalAmount * SCROLL_STEP).toInt()
		if (detailVisible() && x >= detailRectLeft() && x < winRight && y >= detailBodyTop() && y < detailBodyBottom()) {
			detailScroll = (detailScroll - step).coerceIn(0, maxDetailScroll())
			return true
		}
		if (x >= midLeft && x < midRight && y >= cardsTop() && y < winBottom) {
			cardScroll = (cardScroll - step).coerceIn(0, maxCardScroll())
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		// While capturing, every key press belongs to the capture, including Escape (which then cancels instead of closing).
		captureRow?.let { row ->
			val setting = row.setting as KeybindSetting
			when (input.key()) {
				InputConstants.KEY_ESCAPE -> cancelCapture("Key capture canceled.")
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
		if (input.key() == InputConstants.KEY_ESCAPE) {
			when {
				anyPopupOpen() -> closePopups()
				compact && overlayOpen -> closeOverlay()
				else -> onClose()
			}
			return true
		}
		if (input.key() == InputConstants.KEY_TAB) {
			setFocused(null)
			moveFocus(if (input.modifiers() and InputConstants.MOD_SHIFT != 0) -1 else 1)
			return true
		}
		// A focused text field takes its keys: Space and the arrows type or move its cursor.
		if ((focused as? EditBox)?.canConsumeInput() == true) return super.keyPressed(input)
		when (input.key()) {
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> if (activateFocused()) return true
			InputConstants.KEY_UP -> {
				moveFocus(-1)
				return true
			}
			InputConstants.KEY_DOWN -> {
				moveFocus(1)
				return true
			}
			InputConstants.KEY_LEFT, InputConstants.KEY_RIGHT -> {
				adjustFocused(if (input.key() == InputConstants.KEY_LEFT) -1 else 1)
				return true
			}
		}
		return super.keyPressed(input)
	}

	private fun handlePopupClick(click: MouseButtonEvent, mouseX: Int, mouseY: Int): Boolean {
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
				if (!popup.mouseClicked(mouseX, mouseY, rowBounds(row), windowBounds())) popup.close()
				if (!popup.isOpen) closePopups()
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
			setFocused(popup.searchField)
			popup.searchField.mouseClicked(click, false)
			return true
		}
		popup.mouseClicked(mouseX, mouseY, bounds)
		if (!popup.isOpen) closePopups()
		return true
	}

	private fun clickCard(card: CardSlot, mouseX: Int, mouseY: Int, button: Int) {
		val section = card.section ?: return
		val switchLeft = midLeft + PAD + card.x + card.width - CARD_PAD - XclipsenNebulaControls.SWITCH_WIDTH - 2
		val switchHit = section.toggleable && mouseX >= switchLeft && mouseY <= cardsTop() + card.y - cardScroll + CARD_PAD + XclipsenNebulaControls.SWITCH_HEIGHT + 2
		val hasSettings = ModuleSettingsRegistry.of(section) != null
		when {
			button == InputConstants.MOUSE_BUTTON_RIGHT -> if (section.toggleable) toggleModule(section)
			button != InputConstants.MOUSE_BUTTON_LEFT -> Unit
			switchHit || !hasSettings -> if (section.toggleable) toggleModule(section)
			else -> {
				select(section)
				if (compact) openOverlay()
			}
		}
	}

	private fun activateRow(row: SettingsRow, click: MouseButtonEvent?, doubled: Boolean) {
		val setting = row.setting ?: return
		if (setting !== armedButton) armedButton = null
		if (!setting.isEnabled(workingCopy)) return
		when (setting) {
			is ToggleSetting -> {
				setting.set(workingCopy, !setting.get(workingCopy))
				startSwitchAnimation(setting)
				onValueChanged()
			}
			is SliderSetting -> if (click != null) {
				dragRow = row
				setSliderFromMouse(setting, click.x().toInt())
			}
			is ColorSetting -> {
				closePopups()
				colorRow = row
				colorPopup = XclipsenColorPickerPopup(setting.label, { setting.get(workingCopy) }, { setting.set(workingCopy, it) }).also { it.toggle() }
			}
			is SoundSetting -> {
				closePopups()
				soundRow = row
				soundPopup.open({ setting.getId(workingCopy) }) { id ->
					setting.setId(workingCopy, id)
					// Like the classic ClickGUI: picking a sound previews it at the configured volume and pitch.
					XclipsenSoundPickerRenderer.preview(id, setting.volume.get(workingCopy).toFloat(), setting.pitch.get(workingCopy).toFloat())
					closePopups()
				}
				setFocused(soundPopup.searchField)
			}
			is DropdownSetting<*> -> openDropdown(row, setting)
			is SearchListSetting<*> -> openSearchList(row, setting)
			is TextSetting -> {
				val box = textBoxes[setting] ?: return
				setFocused(box)
				box.setFocused(true)
				if (click != null) box.mouseClicked(click, doubled)
			}
			is KeybindSetting -> {
				closePopups()
				setFocused(null)
				captureRow = row
				setStatus("Press a key or mouse button. Esc cancels, Backspace unbinds.", false)
			}
			is ButtonSetting -> {
				if (setting.confirmLabel != null && armedButton !== setting) {
					armedButton = setting
					setting.confirmPrompt?.let { setStatus(it, false) }
					return
				}
				armedButton = null
				currentModule()?.normalize(workingCopy)
				setting.action(actions)
			}
			is ActionValueSetting -> {
				currentModule()?.normalize(workingCopy)
				setting.action(actions)
				onValueChanged()
			}
			is CellGridSetting -> {
				val cell = if (click != null) {
					setting.cellAt(click.x().toInt() - (detailRectLeft() + PAD), click.y().toInt() - (detailBodyTop() + row.top - detailScroll), rowWidth())
				} else {
					gridCursor.coerceIn(0, setting.cellCount - 1)
				}
				if (cell < 0) return
				setting.toggle(workingCopy, cell)
				onValueChanged()
			}
		}
	}

	/** The width of a settings row, as the layout was built for. */
	private fun rowWidth(): Int = winRight - PAD - SCROLLBAR_SPACE - (detailRectLeft() + PAD)

	private fun <T> openDropdown(row: SettingsRow, setting: DropdownSetting<T>) {
		closePopups()
		dropdownRow = row
		dropdownPopup = XclipsenDropdownPopup(setting.options, setting.optionLabel, { setting.get(workingCopy) }, { value ->
			setting.select(actions, value)
			onValueChanged()
		}).also { it.toggle() }
	}

	private fun <T> cycleDropdown(setting: DropdownSetting<T>, direction: Int) {
		val value = setting.cycle(workingCopy, direction) ?: return
		setting.onChange?.invoke(actions, value)
	}

	private fun <T> openSearchList(row: SettingsRow, setting: SearchListSetting<T>) {
		closePopups()
		if (setting.options(workingCopy).isEmpty()) {
			setStatus(setting.emptyMessage, false)
			return
		}
		listRow = row
		@Suppress("UNCHECKED_CAST")
		val popup = listPopup as XclipsenSearchListPopup<T>
		popup.searchField.setHint(Component.literal(setting.searchHint))
		popup.open({ query -> setting.filter(workingCopy, query) }, setting.optionLabel, { it }, { setting.get(workingCopy) }, { value ->
			setting.set(workingCopy, value)
			closePopups()
			onValueChanged()
		})
		setFocused(popup.searchField)
	}

	private fun setSliderFromMouse(setting: SliderSetting, mouseX: Int) {
		val left = detailRectLeft() + PAD + ROW_PAD
		val right = winRight - PAD - SCROLLBAR_SPACE - ROW_PAD
		setting.setProgress(workingCopy, (mouseX - left).toDouble() / (right - left).coerceAtLeast(1))
		onValueChanged()
	}

	private fun finishCapture(row: SettingsRow, key: InputConstants.Key) {
		val setting = row.setting as? KeybindSetting ?: return
		val keyName = setting.fromKey(key)
		if (keyName == null) {
			setStatus("Failed: use a keyboard key or mouse button. Esc cancels.", true)
			return
		}
		assignKey(row, setting, keyName)
	}

	private fun assignKey(row: SettingsRow, setting: KeybindSetting, keyName: String) {
		captureRow = null
		row.cachedKey = null
		setting.set(workingCopy, keyName)
		val label = setting.displayName(keyName)
		setStatus(if (keyName == setting.unboundValue) "${setting.label} unbound." else "${setting.label} bound to $label.", false)
		onValueChanged()
	}

	private fun cancelCapture(message: String) {
		captureRow?.cachedKey = null
		captureRow = null
		setStatus(message, false)
	}

	// endregion

	// region Keyboard focus

	/** Focus order: categories, HUD editor, then (unless the compact detail layer covers them) cards, then tabs and rows. */
	private fun focusTargetCount(): Int = ConfigCategory.entries.size + 1 + cardFocusCount() + tabLabels.size + (layout?.focusableRows?.size ?: 0)

	private fun cardFocusCount(): Int = if (compact && overlayOpen) 0 else cards.count { it.section != null }

	private fun cardFocusStart(): Int = HUD_FOCUS_INDEX + 1

	private fun tabFocusStart(): Int = cardFocusStart() + cardFocusCount()

	private fun rowFocusStart(): Int = tabFocusStart() + tabLabels.size

	private fun focusedCardIndex(): Int {
		val index = focusIndex - cardFocusStart()
		return if (focusIndex >= 0 && index >= 0 && index < cardFocusCount()) index else -1
	}

	private fun focusedRow(): SettingsRow? {
		if (!detailVisible()) return null
		return layout?.focusableRows?.getOrNull(focusIndex - rowFocusStart())
	}

	private fun moveFocus(direction: Int) {
		val count = focusTargetCount()
		if (count <= 0) return
		var next = if (focusIndex < 0) (if (direction > 0) 0 else count - 1) else Math.floorMod(focusIndex + direction, count)
		// Rows and tabs of a hidden compact detail layer are skipped.
		if (compact && !overlayOpen && next >= tabFocusStart()) next = if (direction > 0) 0 else tabFocusStart() - 1
		focusIndex = next
		ensureFocusVisible()
		// Like the classic ClickGUI, tabbing onto a text row puts the cursor into its field.
		val text = focusedRow()?.setting as? TextSetting
		if (text != null && text.isEnabled(workingCopy)) textBoxes[text]?.let { box ->
			setFocused(box)
			box.setFocused(true)
		}
	}

	private fun ensureFocusVisible() {
		val cardIndex = focusedCardIndex()
		if (cardIndex >= 0) {
			val card = cards.filter { it.section != null }.getOrNull(cardIndex) ?: return
			val visible = winBottom - PAD - cardsTop()
			if (card.y < cardScroll) cardScroll = card.y
			if (card.y + card.height > cardScroll + visible) cardScroll = card.y + card.height - visible
			cardScroll = cardScroll.coerceIn(0, maxCardScroll())
		}
		val row = focusedRow() ?: return
		val visible = detailBodyBottom() - detailBodyTop()
		if (row.top < detailScroll) detailScroll = row.top
		if (row.bottom > detailScroll + visible) detailScroll = row.bottom - visible
		detailScroll = detailScroll.coerceIn(0, maxDetailScroll())
	}

	private fun activateFocused(): Boolean {
		if (focusIndex < 0) return false
		val categories = ConfigCategory.entries
		when {
			focusIndex < categories.size -> selectCategory(categories[focusIndex])
			focusIndex == HUD_FOCUS_INDEX -> openHudEditor()
			focusedCardIndex() >= 0 -> {
				val section = cards.filter { it.section != null }[focusedCardIndex()].section ?: return false
				if (ModuleSettingsRegistry.of(section) == null) {
					if (section.toggleable) toggleModule(section)
				} else {
					select(section)
					if (compact) openOverlay()
				}
			}
			focusIndex - tabFocusStart() in tabLabels.indices -> selectTab(focusIndex - tabFocusStart())
			else -> {
				val row = focusedRow() ?: return false
				// Sliders change with the arrow keys; a click at the row centre would jump them to the middle.
				if (row.setting !is SliderSetting) activateRow(row, null, false)
			}
		}
		return true
	}

	private fun adjustFocused(direction: Int) {
		val row = focusedRow() ?: return
		val setting = row.setting ?: return
		if (!setting.isEnabled(workingCopy)) return
		when (setting) {
			is SliderSetting -> setting.stepBy(workingCopy, direction)
			is DropdownSetting<*> -> cycleDropdown(setting, direction)
			is CellGridSetting -> {
				gridCursor = Math.floorMod(gridCursor + direction, setting.cellCount)
				return
			}
			else -> return
		}
		onValueChanged()
	}

	// endregion

	// region State changes

	private fun selectCategory(target: ConfigCategory) {
		if (searchField.value.isNotEmpty()) searchField.value = ""
		if (target == category && selected?.category == target) return
		category = target
		cardScroll = 0
		cardsValid = false
		closeOverlay()
		select(firstModuleWithSettings(target))
		workingCopy.uiLastCategory = target.name
	}

	private fun select(section: ConfigSection?) {
		if (section != selected) {
			closePopups()
			cancelCaptureSilently()
			selected = section
			tab = 0
			detailScroll = 0
			gridCursor = 0
			armedButton = null
			statusText = ""
			refreshLayoutMask()
		}
		if (section != null) {
			workingCopy.uiLastSection = section.name
			workingCopy.uiLastCategory = section.category.name
		}
	}

	private fun selectTab(index: Int) {
		if (index == tab) return
		closePopups()
		cancelCaptureSilently()
		tab = index
		detailScroll = 0
		gridCursor = 0
		armedButton = null
	}

	private fun jumpTo(section: ConfigSection, entry: SettingsSearchIndex.Entry) {
		category = section.category
		select(section)
		val module = ModuleSettingsRegistry.of(section) ?: return
		val setting = entry.setting ?: return
		if (module.usesTabs) tab = module.groupIndexOf(setting).coerceAtLeast(0)
		if (compact) openOverlay()
		val row = ensureLayout()?.rowOf(setting) ?: return
		detailScroll = (row.top - (detailBodyBottom() - detailBodyTop()) / 3).coerceIn(0, maxDetailScroll())
		if (animationsEnabled()) {
			flashSetting = setting
			flashStart = XclipsenMotion.now()
		}
	}

	private fun toggleModule(section: ConfigSection) {
		if (!section.toggleable) return
		section.toggle(workingCopy)
		startSwitchAnimation(section)
		saveWorkingCopy("Failed to save module state.")
	}

	private fun openOverlay() {
		if (overlayOpen) return
		overlayOpen = true
		overlayStart = if (animationsEnabled()) XclipsenMotion.now() else 0L
		focusIndex = -1
	}

	private fun closeOverlay() {
		if (!overlayOpen) return
		closePopups()
		cancelCaptureSilently()
		overlayOpen = false
		focusIndex = -1
		hideAllTextBoxes()
	}

	private fun openHudEditor() {
		actions.saveAndOpen { parent -> mod.openHudEditorScreen(parent) }
	}

	private fun onQueryChanged() {
		matches = searchIndex.filter(searchField.value)
		cardScroll = 0
		cardsValid = false
		focusIndex = -1
	}

	/** After every value change: re-lay out when a row appeared or vanished, and close pickers of disabled settings. */
	private fun onValueChanged() {
		val module = currentModule() ?: return
		val mask = SettingsLayout.visibilityMask(module, workingCopy)
		if (mask != layoutMask) layoutMask = mask
		colorRow?.setting?.let { if (!it.isEnabled(workingCopy)) closePopups() }
		soundRow?.setting?.let { if (!it.isEnabled(workingCopy)) closePopups() }
		listRow?.setting?.let { if (!it.isEnabled(workingCopy)) closePopups() }
		dropdownRow?.setting?.let { if (!it.isEnabled(workingCopy)) closePopups() }
	}

	private fun closePopups() {
		colorPopup?.close()
		colorPopup = null
		colorRow = null
		if (soundPopup.close() && focused === soundPopup.searchField) setFocused(null)
		soundRow = null
		if (listPopup.close() && focused === listPopup.searchField) setFocused(null)
		listRow = null
		dropdownPopup?.close()
		dropdownPopup = null
		dropdownRow = null
	}

	private fun anyPopupOpen(): Boolean = colorRow != null || soundRow != null || listRow != null || dropdownRow != null

	private fun cancelCaptureSilently() {
		captureRow?.cachedKey = null
		captureRow = null
	}

	private fun setStatus(message: String, error: Boolean) {
		statusText = XclipsenControlRenderer.trimToWidth(font, message, (winRight - detailRectLeft() - PAD * 2).coerceAtLeast(0))
		statusError = error
	}

	/** Normalizes every migrated module, adopts live runtime state and saves; on success the copy is detached again. */
	private fun saveWorkingCopy(failure: String?): Boolean {
		XclipsenConfigScreen.adoptLiveRuntimeState(workingCopy)
		for (section in ConfigSection.entries) ModuleSettingsRegistry.of(section)?.normalize(workingCopy)
		return try {
			mod.saveAndApplyConfig(workingCopy)
			// The saved object is now the live config; further edits go to a copy until the next save.
			workingCopy = workingCopy.copy()
			true
		} catch (_: IOException) {
			if (failure != null) setStatus(failure, true)
			false
		}
	}

	private fun reload() {
		workingCopy = mod.config().copy()
		closePopups()
		cancelCaptureSilently()
		// Text fields show the reloaded values: they are recreated with the next layout.
		textBoxes.values.forEach { removeWidget(it) }
		textBoxes.clear()
		layout = null
		refreshLayoutMask()
		cardsValid = false
	}

	private fun refreshLayoutMask() {
		layoutMask = currentModule()?.let { SettingsLayout.visibilityMask(it, workingCopy) } ?: 0L
	}

	private fun startSwitchAnimation(target: Any) {
		if (!animationsEnabled()) return
		switchTarget = target
		switchStart = XclipsenMotion.now()
	}

	private fun updateHover(target: Any?) {
		if (target === hoverTarget) return
		hoverTarget = target
		hoverStart = if (animationsEnabled()) XclipsenMotion.now() else 0L
	}

	// endregion

	// region Layout and caches

	private fun computeGeometry() {
		val margin = if (width < SMALL_SCREEN_WIDTH || height < SMALL_SCREEN_HEIGHT) SMALL_MARGIN else MARGIN
		val windowWidth = (width - margin * 2).coerceIn(1, WINDOW_MAX_WIDTH)
		val windowHeight = (height - margin * 2).coerceIn(1, WINDOW_MAX_HEIGHT)
		winLeft = (width - windowWidth) / 2
		winTop = (height - windowHeight) / 2
		winRight = winLeft + windowWidth
		winBottom = winTop + windowHeight
		compact = windowWidth < COMPACT_WIDTH
		sideRight = winLeft + if (compact) SIDEBAR_COLLAPSED_WIDTH else SIDEBAR_WIDTH
		midLeft = sideRight
		detailLeft = if (compact) winRight else winRight - DETAIL_WIDTH
		midRight = detailLeft
		if (!compact) overlayOpen = false
		// The categories and the HUD editor row share the sidebar height below the brand and the group captions.
		val captions = if (compact) 0 else GROUP_CAPTION_HEIGHT * ConfigCategoryGroup.entries.size
		val available = winBottom - SIDEBAR_INSET - PAD / 2 - HUD_DIVIDER_GAP - categoriesTop() - captions
		categoryRowHeight = (available / (ConfigCategory.entries.size + 1) - 1).coerceIn(MIN_CATEGORY_ROW_HEIGHT, CATEGORY_ROW_HEIGHT)
		searchField.setRectangle(midRight - midLeft - PAD * 2 - 10, font.lineHeight + 1, midLeft + PAD + 5, winTop + PAD + (SEARCH_HEIGHT - font.lineHeight) / 2 + 1)
		cardsValid = false
		layout = null
		closePopups()
	}

	private fun categoriesTop(): Int = winTop + PAD + BRAND_HEIGHT

	private fun categoryTop(index: Int): Int {
		val groupOffset = if (compact) 0 else GROUP_CAPTION_HEIGHT * (ConfigCategory.entries[index].group.ordinal + 1)
		return categoriesTop() + groupOffset + index * (categoryRowHeight + 1)
	}

	private fun hudEditorTop(): Int = winBottom - SIDEBAR_INSET - PAD / 2 - categoryRowHeight

	private fun cardsTop(): Int = winTop + PAD + SEARCH_HEIGHT + PAD

	private fun detailVisible(): Boolean = !compact || overlayOpen

	private fun detailRectLeft(): Int = if (compact) midLeft else detailLeft

	private fun detailBodyTop(): Int = winTop + PAD + TITLE_BLOCK_HEIGHT + if (tabLabels.isNotEmpty()) TAB_HEIGHT + PAD else 0

	private fun detailBodyBottom(): Int = winBottom - PAD - if (statusText.isNotEmpty()) STATUS_HEIGHT else 0

	private fun maxDetailScroll(): Int = ((layout?.contentHeight ?: 0) - (detailBodyBottom() - detailBodyTop())).coerceAtLeast(0)

	private fun maxCardScroll(): Int = (cardsHeight - (winBottom - PAD - cardsTop())).coerceAtLeast(0)

	private fun currentModule(): ModuleSettings? = selected?.let(ModuleSettingsRegistry::of)

	private fun ensureLayout(): SettingsLayout? {
		val module = currentModule()
		if (module == null) {
			layout = null
			tabLabels = emptyArray()
			return null
		}
		val left = detailRectLeft()
		val width = rowWidth()
		val cached = layout
		if (cached != null && cached.matches(module, tab, width, layoutMask)) return cached
		val built = SettingsLayout.build(module, tab, width, workingCopy)
		layout = built
		rowLabels.clear()
		hideAllTextBoxes()
		for (row in built.rows) {
			val setting = row.setting as? TextSetting ?: continue
			textBoxes.getOrPut(setting) { createTextBox(setting) }
		}
		val section = module.section
		val titleWidth = winRight - PAD - left - PAD - (if (section.toggleable) XclipsenNebulaControls.SWITCH_WIDTH + 6 else 0)
		detailTitle = XclipsenControlRenderer.trimToWidth(font, section.label, titleWidth)
		val crumbWidth = winRight - PAD - left - PAD - (if (compact) BACK_WIDTH else 0)
		breadcrumb = XclipsenControlRenderer.trimToWidth(font, "${section.category.label} › ${section.label}", crumbWidth)
		layoutTabs(built.tabs, winRight - PAD - (left + PAD))
		detailScroll = detailScroll.coerceIn(0, maxDetailScroll())
		return built
	}

	private fun layoutTabs(labels: List<String>, available: Int) {
		if (labels.isEmpty()) {
			tabLabels = emptyArray()
			tabLefts = IntArray(0)
			tabRights = IntArray(0)
			return
		}
		val gaps = TAB_GAP * (labels.size - 1)
		val textWidth = labels.sumOf { font.width(it) }
		// Too wide with the full padding: narrow the padding first, so every label stays whole; trim only below the minimum.
		val textPad = ((available - gaps - textWidth) / (labels.size * 2)).coerceAtMost(TAB_TEXT_PAD)
		val fits = textPad >= MIN_TAB_TEXT_PAD
		val equalWidth = (available - gaps) / labels.size
		tabLefts = IntArray(labels.size)
		tabRights = IntArray(labels.size)
		tabLabels = Array(labels.size) { "" }
		var x = PAD
		for ((index, label) in labels.withIndex()) {
			val tabWidth = if (fits) font.width(label) + textPad * 2 else equalWidth
			tabLefts[index] = x
			tabRights[index] = x + tabWidth
			tabLabels[index] = XclipsenControlRenderer.trimToWidth(font, label, tabWidth - 4)
			x += tabWidth + TAB_GAP
		}
	}

	private fun createTextBox(setting: TextSetting): EditBox {
		val box = EditBox(font, 0, 0, 100, font.lineHeight + 1, Component.empty())
		box.setMaxLength(setting.maxLength)
		box.setBordered(false)
		box.setTextShadow(false)
		box.setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
		box.setTextColorUneditable(XclipsenUiTokens.NEBULA_TEXT_DISABLED)
		if (setting.placeholder.isNotEmpty()) box.setHint(Component.literal(setting.placeholder))
		if (setting.masked) box.addFormatter(MASKED_TEXT)
		box.value = setting.get(workingCopy)
		// setValue leaves the cursor at the end and scrolls for the 100px start width; show the beginning instead.
		box.moveCursorToStart(false)
		box.setResponder { text ->
			val error = setting.validate?.invoke(text)
			if (error == null) {
				box.setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
				setting.set(workingCopy, text)
				if (statusError) statusText = ""
				onValueChanged()
			} else {
				box.setTextColor(XclipsenUiTokens.TEXT_ERROR)
				setStatus(error, true)
			}
		}
		box.visible = false
		addWidget(box)
		return box
	}

	private fun hideTextBox(row: SettingsRow) {
		val box = (row.setting as? TextSetting)?.let(textBoxes::get) ?: return
		box.visible = false
	}

	private fun hideAllTextBoxes() {
		for (box in textBoxes.values) {
			box.visible = false
			if (box.isFocused) setFocused(null)
		}
	}

	private fun ensureCards() {
		if (cardsValid) return
		cardsValid = true
		cards.clear()
		val areaWidth = midRight - midLeft - PAD * 2 - SCROLLBAR_SPACE
		val columns = if (compact || areaWidth < CARD_MIN_WIDTH * 2 + CARD_GAP) 1 else 2
		val cardWidth = ((areaWidth - CARD_GAP * (columns - 1)) / columns).coerceAtLeast(1)
		var y = 0
		if (matches.isEmpty()) {
			if (searchField.value.isBlank()) y = layoutCardGrid(ConfigSection.entries.filter { it.category == category }, null, columns, cardWidth, y)
		} else {
			for (entry in ConfigCategory.entries) {
				val inCategory = matches.filter { it.key.category == entry }
				if (inCategory.isEmpty()) continue
				cards += CardSlot(null, entry.label.uppercase(Locale.ROOT), "", "", emptyList(), 0, y, areaWidth, CAPTION_SLOT_HEIGHT)
				y += CAPTION_SLOT_HEIGHT
				y = layoutCardGrid(inCategory.map { it.key }, inCategory, columns, cardWidth, y) + CARD_GAP
			}
		}
		cardsHeight = y
		cardScroll = cardScroll.coerceIn(0, maxCardScroll())
	}

	private fun layoutCardGrid(
		sections: List<ConfigSection>,
		sectionMatches: List<SettingsSearchIndex.Match<ConfigSection>>?,
		columns: Int,
		cardWidth: Int,
		startY: Int,
	): Int {
		var y = startY
		var index = 0
		while (index < sections.size) {
			var rowHeight = 0
			val rowStart = cards.size
			for (column in 0 until columns) {
				val section = sections.getOrNull(index + column) ?: break
				val card = buildCard(section, sectionMatches?.getOrNull(index + column), column * (cardWidth + CARD_GAP), y, cardWidth)
				cards += card
				rowHeight = maxOf(rowHeight, card.height)
			}
			// Cards of one grid row share its height, so the grid stays even.
			for (slot in rowStart until cards.size) cards[slot] = cards[slot].withHeight(rowHeight)
			y += rowHeight + CARD_GAP
			index += columns
		}
		return y
	}

	private fun buildCard(section: ConfigSection, match: SettingsSearchIndex.Match<ConfigSection>?, x: Int, y: Int, width: Int): CardSlot {
		val textWidth = width - CARD_PAD * 2
		val nameWidth = textWidth - if (section.toggleable) XclipsenNebulaControls.SWITCH_WIDTH + 6 else 0
		val name = XclipsenControlRenderer.trimToWidth(font, section.label, nameWidth)
		val lines = font.splitIgnoringLanguage(Component.literal(section.description), textWidth.coerceAtLeast(1))
		val line1 = lines.getOrNull(0)?.string.orEmpty()
		val line2 = when {
			lines.size > 2 -> XclipsenControlRenderer.trimToWidth(font, lines[1].string + " " + lines[2].string, textWidth)
			else -> lines.getOrNull(1)?.string.orEmpty()
		}
		val matchLines = ArrayList<MatchLine>()
		var height = CARD_HEIGHT
		if (match != null && match.settings.isNotEmpty()) {
			height += 2
			val shown = match.settings.take(MAX_MATCH_LINES)
			for (entry in shown) {
				matchLines += MatchLine(section, entry, XclipsenControlRenderer.trimToWidth(font, entry.path, textWidth), height)
				height += MATCH_LINE_HEIGHT
			}
			val more = match.settings.size - shown.size
			if (more > 0) {
				matchLines += MatchLine(section, null, "+$more more", height)
				height += MATCH_LINE_HEIGHT
			}
		}
		return CardSlot(section, name, line1, line2, matchLines, x, y, width, height)
	}

	private fun popupBounds(row: SettingsRow, preferredWidth: Int, height: Int): XclipsenPickerBounds {
		val rowBounds = rowBounds(row)
		// At least as wide as its row, so no control of the rows below peeks out beside the popup.
		val width = maxOf(preferredWidth, rowBounds.right - rowBounds.left).coerceAtMost(winRight - winLeft - 8)
		val left = rowBounds.left.coerceIn(winLeft + 4, (winRight - 4 - width).coerceAtLeast(winLeft + 4))
		val below = rowBounds.bottom + 2
		val top = if (below + height <= winBottom - 4) below else (rowBounds.top - 2 - height).coerceAtLeast(winTop + 4)
		return XclipsenPickerBounds(left, top, left + width, (top + height).coerceAtMost(winBottom - 4))
	}

	private fun rowBounds(row: SettingsRow): XclipsenPickerBounds {
		val top = (detailBodyTop() + row.top - detailScroll).coerceIn(detailBodyTop(), detailBodyBottom())
		val left = detailRectLeft() + PAD
		return XclipsenPickerBounds(left, top, winRight - PAD - SCROLLBAR_SPACE, top + row.height)
	}

	private fun windowBounds(): XclipsenPickerBounds = XclipsenPickerBounds(winLeft + 4, winTop + 4, winRight - 4, winBottom - 4)

	/** What lies under the pointer: a category, the HUD editor, the search field, a card or match line, a tab, a row. */
	private fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (anyPopupOpen() || captureRow != null) return null
		if (mouseX < winLeft || mouseX >= winRight || mouseY < winTop || mouseY >= winBottom) return null
		if (mouseX < sideRight) {
			val categories = ConfigCategory.entries
			for (index in categories.indices) {
				val top = categoryTop(index)
				if (mouseY >= top && mouseY < top + categoryRowHeight) return categories[index]
			}
			val hudTop = hudEditorTop()
			if (mouseY >= hudTop && mouseY < hudTop + categoryRowHeight) return HUD_EDITOR_TARGET
			return null
		}
		if (detailVisible() && mouseX >= detailRectLeft()) return detailTargetAt(mouseX, mouseY)
		val searchTop = winTop + PAD
		if (mouseX >= midLeft + PAD && mouseX < midRight - PAD && mouseY >= searchTop && mouseY < searchTop + SEARCH_HEIGHT) return SEARCH_TARGET
		if (mouseX >= midRight) return null
		val top = cardsTop()
		if (mouseY < top || mouseY >= winBottom - PAD) return null
		val contentY = mouseY - top + cardScroll
		val contentX = mouseX - midLeft - PAD
		for (slot in cards.indices) {
			val card = cards[slot]
			if (card.section == null) continue
			if (contentX < card.x || contentX >= card.x + card.width || contentY < card.y || contentY >= card.y + card.height) continue
			for (lineIndex in card.matchLines.indices) {
				val line = card.matchLines[lineIndex]
				if (line.entry != null && contentY >= card.y + line.offset - 1 && contentY < card.y + line.offset + MATCH_LINE_HEIGHT - 1) return line
			}
			return card
		}
		return null
	}

	private fun detailTargetAt(mouseX: Int, mouseY: Int): Any? {
		val left = detailRectLeft()
		if (compact && mouseX < left + PAD + BACK_WIDTH && mouseY >= winTop + PAD - 2 && mouseY < winTop + PAD + font.lineHeight + 2) return BACK_TARGET
		val section = selected ?: return null
		if (section.toggleable) {
			val switchLeft = winRight - PAD - XclipsenNebulaControls.SWITCH_WIDTH
			val switchTop = winTop + PAD + 12
			if (mouseX >= switchLeft - 2 && mouseX < winRight - PAD + 2 && mouseY >= switchTop - 2 && mouseY < switchTop + XclipsenNebulaControls.SWITCH_HEIGHT + 2) return HEADER_SWITCH_TARGET
		}
		val tabsTop = winTop + PAD + TITLE_BLOCK_HEIGHT
		if (mouseY >= tabsTop && mouseY < tabsTop + TAB_HEIGHT) {
			for (index in tabLabels.indices) if (mouseX >= left + tabLefts[index] && mouseX < left + tabRights[index]) return index
		}
		val currentLayout = layout ?: return null
		if (mouseY < detailBodyTop() || mouseY >= detailBodyBottom()) return null
		if (mouseX < left + PAD || mouseX >= winRight - PAD - SCROLLBAR_SPACE) return null
		return currentLayout.rowAt(mouseY - detailBodyTop() + detailScroll)
	}

	private fun firstModuleWithSettings(target: ConfigCategory): ConfigSection? =
		ConfigSection.entries.firstOrNull { it.category == target && ModuleSettingsRegistry.of(it) != null }

	// endregion

	// region Small helpers

	private fun animationsEnabled(): Boolean = workingCopy.uiAnimationsEnabled

	private fun eased(start: Long, duration: Long): Float =
		if (!animationsEnabled()) 1f else XclipsenMotion.easeOutCubic(XclipsenMotion.progress(start, duration))

	private fun hoverAmount(target: Any): Float {
		if (target != hoverTarget) return 0f
		return eased(hoverStart, XclipsenMotion.FAST_MILLIS)
	}

	/** The knob position of a switch (0 off, 1 on), sliding for the switch toggled last. */
	private fun knob(target: Any, on: Boolean): Float {
		val end = if (on) 1f else 0f
		if (target != switchTarget || !XclipsenMotion.isRunning(switchStart, XclipsenMotion.FAST_MILLIS)) return end
		val progress = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(switchStart, XclipsenMotion.FAST_MILLIS))
		return if (on) progress else 1f - progress
	}

	/** The row label trimmed to [maxWidth], cached on the row for the first width it is drawn at. */
	private fun label(row: SettingsRow, text: String, maxWidth: Int): String =
		rowLabels.getOrPut(row) { XclipsenControlRenderer.trimToWidth(font, text, maxWidth) }

	private fun captionText(row: SettingsRow, caption: String): String =
		rowLabels.getOrPut(row) { caption.uppercase(Locale.ROOT) }

	@Suppress("UNCHECKED_CAST")
	private fun currentOptionLabel(setting: DropdownSetting<*>): String {
		val typed = setting as DropdownSetting<Any?>
		return typed.optionLabel(typed.get(workingCopy))
	}

	@Suppress("UNCHECKED_CAST")
	private fun searchListLabel(setting: SearchListSetting<*>, value: Any?): String = (setting as SearchListSetting<Any?>).optionLabel(value)

	// endregion

	/** One card (or, without [section], a category caption in search results); positions are relative to the card area. */
	private class CardSlot(
		val section: ConfigSection?,
		val name: String,
		val line1: String,
		val line2: String,
		val matchLines: List<MatchLine>,
		val x: Int,
		val y: Int,
		val width: Int,
		val height: Int,
	) {
		fun withHeight(newHeight: Int): CardSlot =
			if (newHeight == height) this else CardSlot(section, name, line1, line2, matchLines, x, y, width, newHeight)
	}

	/** A setting match listed under a card in search results; [offset] is its y within the card. */
	private class MatchLine(val section: ConfigSection, val entry: SettingsSearchIndex.Entry?, val text: String, val offset: Int)

	private companion object {
		val HUD_EDITOR_TARGET = Any()
		val SEARCH_TARGET = Any()
		val BACK_TARGET = Any()
		val HEADER_SWITCH_TARGET = Any()

		const val BRAND = "Xclipsen"
		const val HUD_EDITOR_LABEL = "HUD Editor"
		const val NO_MATCHES = "No matches"
		const val NO_MODULES = "No modules"
		const val NO_SELECTION = "Select a module"
		const val CAPTURE_PROMPT = "Press a key..."
		const val BACK_ARROW = "<"
		/** Shows a secret field's text as `*`, so a token never appears on screen. */
		val MASKED_TEXT = EditBox.TextFormatter { text, _ -> FormattedCharSequence.forward(text, Style.EMPTY) { '*'.code } }

		val GROUP_CAPTIONS: Array<String> = ConfigCategoryGroup.entries.map { it.label.uppercase(Locale.ROOT) }.toTypedArray()
		val CATEGORY_COUNTS: Array<String> = ConfigCategory.entries.map { category -> ConfigSection.entries.count { it.category == category }.toString() }.toTypedArray()
		val CATEGORY_TOOLTIPS: Array<Component> = ConfigCategory.entries.map { Component.literal(it.label) }.toTypedArray()
		val HUD_EDITOR_TOOLTIP: Component = Component.literal(HUD_EDITOR_LABEL)

		const val MAX_QUERY_LENGTH = 64
		const val WINDOW_MAX_WIDTH = 760
		const val WINDOW_MAX_HEIGHT = 440
		const val MARGIN = 16
		const val SMALL_MARGIN = 6
		const val SMALL_SCREEN_WIDTH = 480
		const val SMALL_SCREEN_HEIGHT = 300
		const val COMPACT_WIDTH = 560
		const val SIDEBAR_WIDTH = 118
		const val SIDEBAR_COLLAPSED_WIDTH = 30
		const val SIDEBAR_INSET = 4
		const val DETAIL_WIDTH = 228
		const val PAD = XclipsenUiTokens.SPACING_MD
		const val BRAND_HEIGHT = 16
		const val GROUP_CAPTION_HEIGHT = 13
		const val CATEGORY_ROW_HEIGHT = 18
		const val MIN_CATEGORY_ROW_HEIGHT = 12
		val HUD_FOCUS_INDEX = ConfigCategory.entries.size
		const val HUD_DIVIDER_GAP = 6
		const val SEARCH_HEIGHT = 18
		const val CARD_MIN_WIDTH = 120
		const val CARD_GAP = 6
		const val CARD_PAD = 8
		const val CARD_HEIGHT = 46
		const val CAPTION_SLOT_HEIGHT = 14
		const val MATCH_LINE_HEIGHT = 11
		const val MAX_MATCH_LINES = 3
		const val TITLE_BLOCK_HEIGHT = 28
		const val TAB_HEIGHT = 16
		const val TAB_GAP = 4
		const val TAB_TEXT_PAD = 8
		const val MIN_TAB_TEXT_PAD = 3
		const val BACK_WIDTH = 12
		const val ROW_PAD = 6
		const val ROW_TEXT_HEIGHT = SettingsLayout.ROW_HEIGHT
		const val SCROLLBAR_SPACE = 6
		const val SCROLL_STEP = 18
		const val STATUS_HEIGHT = 12
		const val MIN_THUMB = 8
		const val COLOR_POPUP_WIDTH = 190
		const val COLOR_POPUP_HEIGHT = 118
		const val SOUND_POPUP_WIDTH = 200
		const val FLASH_MILLIS = 600L
		const val OPEN_SLIDE = 8f
	}
}
