package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.settings.ModuleSettings
import de.xclipsen.ircbridge.settings.ModuleSettingsRegistry
import de.xclipsen.ircbridge.settings.SettingsActionContext
import de.xclipsen.ircbridge.settings.SettingsSearchIndex
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.io.IOException
import java.util.Locale

/**
 * The Nebula ClickGUI ("Purple Sky"): one window with the category sidebar, the module cards with the search, and a
 * fixed detail column with the selected module's declarative settings (see `docs/nebula-ui-plan.md`).
 *
 * The window chrome comes from [XclipsenNebulaChrome] and the detail column's settings from the shared
 * [XclipsenSettingsPanel], the same pieces the Nebula sub-screens use. Every layout (window geometry, cards, settings
 * rows, tabs) is computed when the size, selection, tab, query or a visibility-relevant value changes and cached;
 * drawing, hit-testing, keyboard focus and scrolling read the caches, so a frame formats no strings and builds no lists.
 * Like the classic ClickGUI it edits a working copy and saves it on close; module switches save at once.
 */
class XclipsenNebulaScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Xclipsen")), XclipsenConfigRefreshable {
	private var workingCopy: BridgeConfig = mod.config().copy()
	private var category: ConfigCategory = ConfigCategory.fromId(workingCopy.uiLastCategory) ?: ConfigCategory.entries.first()
	private var selected: ConfigSection? = null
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

	private val searchIndex = SettingsSearchIndex(
		ConfigSection.entries.map { section ->
			val module = ModuleSettingsRegistry.of(section)
			SettingsSearchIndex.Module(section, section.label, section.description, module?.let(SettingsSearchIndex.Companion::entriesOf).orEmpty())
		},
	)
	private var matches: List<SettingsSearchIndex.Match<ConfigSection>> = emptyList()

	// Window geometry, recomputed on init and resize.
	private var compact = false
	private var window = XclipsenPickerBounds(0, 0, 0, 0)
	private var winLeft = 0
	private var winTop = 0
	private var winRight = 0
	private var winBottom = 0
	private var sideRight = 0
	private var midLeft = 0
	private var midRight = 0
	private var detailLeft = 0
	private var categoryRowHeight = CATEGORY_ROW_HEIGHT
	private var popupViewport = XclipsenPickerBounds(0, 0, 0, 0)

	// Cards, rebuilt when the size, category or query changes.
	private val cards = ArrayList<CardSlot>()
	private var cardsValid = false
	private var cardsHeight = 0

	// Detail header, rebuilt with the detail layout.
	private var detailTitle = ""
	private var breadcrumb = ""
	private var headerFor: ConfigSection? = null
	private var headerLeft = -1

	// Animations (XclipsenMotion); a start of 0 means idle.
	private val openStart = XclipsenMotion.now()
	private val hover = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private val switchMotion = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private var overlayStart = 0L

	// Keyboard focus: an index into categories, HUD editor, cards, then the panel's tabs and rows (see focusTargetCount).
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

	private val panel = XclipsenSettingsPanel(font, object : XclipsenSettingsPanel.Host {
		override val config: BridgeConfig get() = workingCopy
		override val actions: SettingsActionContext get() = this@XclipsenNebulaScreen.actions
		override val animationsEnabled: Boolean get() = animationsEnabled()
		override val keyboardFocusVisible: Boolean get() = minecraft.lastInputType.isKeyboard
		override var focusedWidget: GuiEventListener?
			get() = focused
			set(value) = setFocused(value)

		override fun addTextBox(box: EditBox) {
			addWidget(box)
		}

		override fun removeTextBox(box: EditBox) {
			removeWidget(box)
		}

		override fun showStatus(message: String, error: Boolean) = setStatus(message, error)

		override fun clearErrorStatus() {
			if (statusError) statusText = ""
		}
	})

	init {
		val remembered = ConfigSection.entries.firstOrNull { it.name == workingCopy.uiLastSection }
		if (remembered != null && remembered.category == category && ModuleSettingsRegistry.of(remembered) != null) {
			selected = remembered
		} else {
			selected = firstModuleWithSettings(category)
		}
		panel.setForm(currentModule())
	}

	/** Opens the ClickGUI on [section] (its category, the module selected), e.g. when a sub-screen opened by a command goes back. */
	internal constructor(parent: Screen?, mod: XclipsenIrcBridgeClient, section: ConfigSection) : this(parent, mod) {
		category = section.category
		select(section)
	}

	override fun init() {
		addWidget(searchField)
		panel.popupSearchFields.forEach { addWidget(it) }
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
		ensureCards()
		updatePanelBounds()
		panel.ensureLayout()
		ensureHeader()
		panel.focus = panelFocus()
		hover.track(targetAt(mouseX, mouseY), animationsEnabled())

		XclipsenNebulaChrome.beginWindow(context, width, height, window, accent, open)
		drawSidebar(context, accent)
		drawCards(context, accent, mouseX, mouseY, delta)
		if (!compact) {
			context.fill(detailLeft, winTop + PAD, detailLeft + 1, winBottom - PAD, XclipsenUiTokens.NEBULA_DIVIDER)
			drawDetail(context, accent, detailLeft, mouseX, mouseY, delta)
		} else if (overlayOpen) {
			// The layer slides in through the pose: the rows are laid out (and their trimmed labels cached) at their final
			// position, so a label is never cached at the narrow width of a half-open layer.
			val slide = (1f - eased(overlayStart, XclipsenMotion.STANDARD_MILLIS)) * (winRight - midLeft)
			val pose = context.pose()
			context.enableScissor(midLeft, winTop, winRight, winBottom)
			pose.pushMatrix()
			pose.translate(slide, 0f)
			XclipsenShapes.roundedRect(context, midLeft, winTop + 4, winRight - 4, winBottom - 4, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_POPUP)
			drawDetail(context, accent, midLeft, mouseX, mouseY, delta)
			pose.popMatrix()
			context.disableScissor()
		}
		XclipsenNebulaChrome.endWindow(context)

		context.nextStratum()
		panel.drawPopups(context, mouseX, mouseY, delta)
		drawTooltip(context, mouseX, mouseY)
	}

	private fun drawSidebar(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette) {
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
			val hoverAmount = hover.amount(entry)
			XclipsenNebulaChrome.drawNavRow(context, left + 3, top, right - 3, bottom, active, hoverAmount, accent)
			val textColor = if (active || hoverAmount > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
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
		val hudHover = hover.amount(HUD_EDITOR_TARGET)
		XclipsenNebulaChrome.drawNavRow(context, left + 3, hudTop, right - 3, hudBottom, false, hudHover, accent)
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
		XclipsenNebulaChrome.drawSearchBox(context, midLeft + PAD, winTop + PAD, midRight - PAD, searchField.isFocused, accent)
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
			val hoverAmount = hover.amount(card)
			val surface = if (isSelected) accent.selectedSurface else XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_CARD, XclipsenUiTokens.NEBULA_CARD_HOVER, hoverAmount)
			XclipsenShapes.roundedRect(context, x, y, x + card.width, y + card.height, XclipsenUiTokens.RADIUS_CARD, surface)
			XclipsenShapes.roundedFrame(context, x, y, x + card.width, y + card.height, XclipsenUiTokens.RADIUS_CARD, if (isSelected) accent.selectedBorder else XclipsenUiTokens.NEBULA_BORDER)
			val enabled = section.isEnabled(workingCopy)
			val nameColor = if (section.toggleable && !enabled) XclipsenUiTokens.NEBULA_TEXT_MUTED else XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			context.text(font, card.name, x + CARD_PAD, y + CARD_PAD, nameColor, false)
			if (section.toggleable) {
				XclipsenNebulaControls.drawSwitch(context, x + card.width - CARD_PAD - XclipsenNebulaControls.SWITCH_WIDTH, y + CARD_PAD - 1, switchMotion.knob(section, enabled), true, hoverAmount > 0f, accent)
			}
			context.text(font, card.line1, x + CARD_PAD, y + CARD_PAD + 13, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			context.text(font, card.line2, x + CARD_PAD, y + CARD_PAD + 23, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			for (lineIndex in card.matchLines.indices) {
				val line = card.matchLines[lineIndex]
				val lineY = y + line.offset
				val color = when {
					line.entry == null -> XclipsenUiTokens.NEBULA_TEXT_DISABLED
					hover.target === line -> accent.hover
					else -> accent.accent
				}
				context.text(font, line.text, x + CARD_PAD, lineY, color, false)
			}
			if (keyboard && cardIndex == focusedCard) XclipsenNebulaControls.drawFocus(context, x, y, x + card.width, y + card.height, XclipsenUiTokens.RADIUS_CARD, accent)
			cardIndex++
		}
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, midRight - 4, top, bottom, cardScroll, maxCardScroll(), cardsHeight, accent)
	}

	private fun drawDetail(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, left: Int, mouseX: Int, mouseY: Int, delta: Float) {
		val right = winRight - PAD
		val section = selected
		if (section == null || panel.form == null) {
			val text = NO_SELECTION
			context.text(font, text, (left + winRight - font.width(text)) / 2, (winTop + winBottom) / 2, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		XclipsenNebulaChrome.drawTitleBlock(context, font, left + PAD, winTop + PAD, breadcrumb, detailTitle, if (compact) hover.amount(BACK_TARGET) else -1f)
		if (section.toggleable) {
			XclipsenNebulaControls.drawSwitch(
				context, right - XclipsenNebulaControls.SWITCH_WIDTH, winTop + PAD + 12,
				switchMotion.knob(section, section.isEnabled(workingCopy)), true, hover.target === HEADER_SWITCH_TARGET, accent,
			)
		}
		panel.draw(context, accent, mouseX, mouseY, delta, hover)
		if (statusText.isNotEmpty()) {
			val color = if (statusError) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, statusText, left + PAD, winBottom - PAD - font.lineHeight + 1, color, false)
		}
	}

	private fun drawTooltip(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		if (panel.anyPopupOpen()) return
		when (val target = hover.target) {
			is ConfigCategory -> if (compact) context.setTooltipForNextFrame(font, CATEGORY_TOOLTIPS[target.ordinal], mouseX, mouseY)
			HUD_EDITOR_TARGET -> if (compact) context.setTooltipForNextFrame(font, HUD_EDITOR_TOOLTIP, mouseX, mouseY)
			else -> panel.tooltipFor(target)?.let { context.setTooltipForNextFrame(font, it, mouseX, mouseY) }
		}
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
		if (panel.clickFirst(click)) return true
		val target = targetAt(mouseX, mouseY)
		panel.disarmUnless(target)
		// A click elsewhere leaves a text field; a text row takes the focus back when it is activated.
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
			else -> if (!panel.click(target, click, doubled)) return compact && overlayOpen || super.mouseClicked(click, doubled)
		}
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) return false
		if (panel.mouseDragged(click)) return true
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		panel.mouseReleased()
		if (click.button() < 0) return false
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		if (panel.anyPopupOpen() || detailVisible()) {
			if (panel.mouseScrolled(x, y, verticalAmount)) return true
		}
		val step = (verticalAmount * XclipsenNebulaChrome.SCROLL_STEP).toInt()
		if (x >= midLeft && x < midRight && y >= cardsTop() && y < winBottom) {
			cardScroll = (cardScroll - step).coerceIn(0, maxCardScroll())
			return true
		}
		return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		// Key capture and open popups first; Escape then closes a popup before the layer or the screen.
		if (panel.keyPressed(input)) return true
		if (input.key() == InputConstants.KEY_ESCAPE) {
			if (compact && overlayOpen) closeOverlay() else onClose()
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
				panel.focus = panelFocus()
				panel.adjustFocused(if (input.key() == InputConstants.KEY_LEFT) -1 else 1)
				return true
			}
		}
		return super.keyPressed(input)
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

	// endregion

	// region Keyboard focus

	/** Focus order: categories, HUD editor, then (unless the compact detail layer covers them) cards, then the panel. */
	private fun focusTargetCount(): Int = ConfigCategory.entries.size + 1 + cardFocusCount() + panel.focusCount()

	private fun cardFocusCount(): Int = if (compact && overlayOpen) 0 else cards.count { it.section != null }

	private fun cardFocusStart(): Int = HUD_FOCUS_INDEX + 1

	private fun panelFocusStart(): Int = cardFocusStart() + cardFocusCount()

	/** [focusIndex] as the panel's own index (tabs, then rows), or -1 outside the panel or while it is hidden. */
	private fun panelFocus(): Int {
		if (!detailVisible() || focusIndex < 0) return -1
		val local = focusIndex - panelFocusStart()
		return if (local >= 0 && local < panel.focusCount()) local else -1
	}

	private fun focusedCardIndex(): Int {
		val index = focusIndex - cardFocusStart()
		return if (focusIndex >= 0 && index >= 0 && index < cardFocusCount()) index else -1
	}

	private fun moveFocus(direction: Int) {
		val count = focusTargetCount()
		if (count <= 0) return
		var next = if (focusIndex < 0) (if (direction > 0) 0 else count - 1) else Math.floorMod(focusIndex + direction, count)
		// Rows and tabs of a hidden compact detail layer are skipped.
		if (compact && !overlayOpen && next >= panelFocusStart()) next = if (direction > 0) 0 else panelFocusStart() - 1
		focusIndex = next
		ensureCardFocusVisible()
		panel.focus = panelFocus()
		panel.onFocusMoved()
	}

	private fun ensureCardFocusVisible() {
		val cardIndex = focusedCardIndex()
		if (cardIndex < 0) return
		val card = cards.filter { it.section != null }.getOrNull(cardIndex) ?: return
		val visible = winBottom - PAD - cardsTop()
		if (card.y < cardScroll) cardScroll = card.y
		if (card.y + card.height > cardScroll + visible) cardScroll = card.y + card.height - visible
		cardScroll = cardScroll.coerceIn(0, maxCardScroll())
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
			else -> {
				panel.focus = panelFocus()
				return panel.activateFocused()
			}
		}
		return true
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
			selected = section
			statusText = ""
			panel.setForm(currentModule())
		}
		if (section != null) {
			workingCopy.uiLastSection = section.name
			workingCopy.uiLastCategory = section.category.name
		}
	}

	private fun jumpTo(section: ConfigSection, entry: SettingsSearchIndex.Entry) {
		category = section.category
		select(section)
		val setting = entry.setting ?: return
		if (compact) openOverlay()
		updatePanelBounds()
		panel.jumpTo(setting)
	}

	private fun toggleModule(section: ConfigSection) {
		if (!section.toggleable) return
		section.toggle(workingCopy)
		switchMotion.start(section, animationsEnabled())
		saveWorkingCopy("Failed to save module state.")
	}

	private fun openOverlay() {
		if (overlayOpen) return
		overlayOpen = true
		overlayStart = if (animationsEnabled()) XclipsenMotion.now() else 0L
		focusIndex = -1
		updatePanelBounds()
	}

	private fun closeOverlay() {
		if (!overlayOpen) return
		panel.closePopups()
		panel.cancelCaptureSilently()
		overlayOpen = false
		focusIndex = -1
		panel.hideTextBoxes()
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
		panel.reload()
		cardsValid = false
	}

	// endregion

	// region Layout and caches

	private fun computeGeometry() {
		window = XclipsenNebulaChrome.windowBounds(width, height)
		winLeft = window.left
		winTop = window.top
		winRight = window.right
		winBottom = window.bottom
		val windowWidth = winRight - winLeft
		compact = windowWidth < COMPACT_WIDTH
		sideRight = winLeft + if (compact) SIDEBAR_COLLAPSED_WIDTH else SIDEBAR_WIDTH
		midLeft = sideRight
		detailLeft = if (compact) winRight else winRight - DETAIL_WIDTH
		midRight = detailLeft
		if (!compact) overlayOpen = false
		popupViewport = XclipsenPickerBounds(winLeft + 4, winTop + 4, winRight - 4, winBottom - 4)
		// The categories and the HUD editor row share the sidebar height below the brand and the group captions.
		val captions = if (compact) 0 else GROUP_CAPTION_HEIGHT * ConfigCategoryGroup.entries.size
		val available = winBottom - SIDEBAR_INSET - PAD / 2 - HUD_DIVIDER_GAP - categoriesTop() - captions
		categoryRowHeight = (available / (ConfigCategory.entries.size + 1) - 1).coerceIn(MIN_CATEGORY_ROW_HEIGHT, CATEGORY_ROW_HEIGHT)
		searchField.setRectangle(midRight - midLeft - PAD * 2 - 10, font.lineHeight + 1, midLeft + PAD + 5, winTop + PAD + (XclipsenNebulaChrome.SEARCH_HEIGHT - font.lineHeight) / 2 + 1)
		cardsValid = false
		headerFor = null
		updatePanelBounds()
		panel.invalidateLayout()
	}

	/** The panel spans the detail column below the title block; the status line takes the bottom while it shows. */
	private fun updatePanelBounds() {
		val left = detailRectLeft() + PAD
		val bottom = winBottom - PAD - if (statusText.isNotEmpty()) STATUS_HEIGHT else 0
		panel.setBounds(left, winTop + PAD + XclipsenNebulaChrome.TITLE_BLOCK_HEIGHT, winRight - PAD, bottom, popupViewport)
	}

	/** Trims the detail title and breadcrumb for the selected module, once per selection and geometry. */
	private fun ensureHeader() {
		val section = selected ?: return
		val left = detailRectLeft()
		if (section == headerFor && left == headerLeft) return
		headerFor = section
		headerLeft = left
		val titleWidth = winRight - PAD - left - PAD - (if (section.toggleable) XclipsenNebulaControls.SWITCH_WIDTH + 6 else 0)
		detailTitle = XclipsenControlRenderer.trimToWidth(font, section.label, titleWidth)
		val crumbWidth = winRight - PAD - left - PAD - (if (compact) XclipsenNebulaChrome.BACK_WIDTH else 0)
		breadcrumb = XclipsenControlRenderer.trimToWidth(font, "${section.category.label} › ${section.label}", crumbWidth)
	}

	private fun categoriesTop(): Int = winTop + PAD + BRAND_HEIGHT

	private fun categoryTop(index: Int): Int {
		val groupOffset = if (compact) 0 else GROUP_CAPTION_HEIGHT * (ConfigCategory.entries[index].group.ordinal + 1)
		return categoriesTop() + groupOffset + index * (categoryRowHeight + 1)
	}

	private fun hudEditorTop(): Int = winBottom - SIDEBAR_INSET - PAD / 2 - categoryRowHeight

	private fun cardsTop(): Int = winTop + PAD + XclipsenNebulaChrome.SEARCH_HEIGHT + PAD

	private fun detailVisible(): Boolean = !compact || overlayOpen

	private fun detailRectLeft(): Int = if (compact) midLeft else detailLeft

	private fun maxCardScroll(): Int = (cardsHeight - (winBottom - PAD - cardsTop())).coerceAtLeast(0)

	private fun currentModule(): ModuleSettings? = selected?.let(ModuleSettingsRegistry::of)

	private fun ensureCards() {
		if (cardsValid) return
		cardsValid = true
		cards.clear()
		val areaWidth = midRight - midLeft - PAD * 2 - XclipsenNebulaChrome.SCROLLBAR_SPACE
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

	/** What lies under the pointer: a category, the HUD editor, the search field, a card or match line, a tab, a row. */
	private fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (panel.blocksPointer()) return null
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
		if (mouseX >= midLeft + PAD && mouseX < midRight - PAD && mouseY >= searchTop && mouseY < searchTop + XclipsenNebulaChrome.SEARCH_HEIGHT) return SEARCH_TARGET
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
		if (compact && XclipsenNebulaChrome.backHit(left + PAD, winTop + PAD, mouseX, mouseY)) return BACK_TARGET
		val section = selected ?: return null
		if (section.toggleable) {
			val switchLeft = winRight - PAD - XclipsenNebulaControls.SWITCH_WIDTH
			val switchTop = winTop + PAD + 12
			if (mouseX >= switchLeft - 2 && mouseX < winRight - PAD + 2 && mouseY >= switchTop - 2 && mouseY < switchTop + XclipsenNebulaControls.SWITCH_HEIGHT + 2) return HEADER_SWITCH_TARGET
		}
		return panel.targetAt(mouseX, mouseY)
	}

	private fun firstModuleWithSettings(target: ConfigCategory): ConfigSection? =
		ConfigSection.entries.firstOrNull { it.category == target && ModuleSettingsRegistry.of(it) != null }

	// endregion

	// region Small helpers

	private fun animationsEnabled(): Boolean = workingCopy.uiAnimationsEnabled

	private fun eased(start: Long, duration: Long): Float =
		if (!animationsEnabled()) 1f else XclipsenMotion.easeOutCubic(XclipsenMotion.progress(start, duration))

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

		val GROUP_CAPTIONS: Array<String> = ConfigCategoryGroup.entries.map { it.label.uppercase(Locale.ROOT) }.toTypedArray()
		val CATEGORY_COUNTS: Array<String> = ConfigCategory.entries.map { category -> ConfigSection.entries.count { it.category == category }.toString() }.toTypedArray()
		val CATEGORY_TOOLTIPS: Array<Component> = ConfigCategory.entries.map { Component.literal(it.label) }.toTypedArray()
		val HUD_EDITOR_TOOLTIP: Component = Component.literal(HUD_EDITOR_LABEL)

		const val MAX_QUERY_LENGTH = 64
		const val COMPACT_WIDTH = 560
		const val SIDEBAR_WIDTH = 118
		const val SIDEBAR_COLLAPSED_WIDTH = 30
		const val SIDEBAR_INSET = 4
		const val DETAIL_WIDTH = 228
		const val PAD = XclipsenNebulaChrome.PAD
		const val BRAND_HEIGHT = 16
		const val GROUP_CAPTION_HEIGHT = 13
		const val CATEGORY_ROW_HEIGHT = 18
		const val MIN_CATEGORY_ROW_HEIGHT = 12
		val HUD_FOCUS_INDEX = ConfigCategory.entries.size
		const val HUD_DIVIDER_GAP = 6
		const val CARD_MIN_WIDTH = 120
		const val CARD_GAP = 6
		const val CARD_PAD = 8
		const val CARD_HEIGHT = 46
		const val CAPTION_SLOT_HEIGHT = 14
		const val MATCH_LINE_HEIGHT = 11
		const val MAX_MATCH_LINES = 3
		const val STATUS_HEIGHT = 12
	}
}
