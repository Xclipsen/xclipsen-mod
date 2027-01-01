package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.settings.ModuleSettings
import de.xclipsen.ircbridge.settings.ModuleSettingsRegistry
import de.xclipsen.ircbridge.settings.Setting
import de.xclipsen.ircbridge.settings.SettingGroup
import de.xclipsen.ircbridge.settings.SettingsActionContext
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.SettingsSearchIndex
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.io.IOException
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * The Modules tab of the Xclipsen menu: the menu bar, the search, the filter chips and one list of modules. A click on a
 * module opens its settings right below its row; only one module is open at a time. Typing anywhere searches: the list
 * then shows the modules that match, what other tabs have under that name ([MenuEntries]) and every matching setting
 * with its value, ready to change. Modules with a star, or dragged to the top, stand above the others ([ModuleFavorites]).
 *
 * The window comes from [XclipsenNebulaChrome], the tabs from [XclipsenMenuBar] and the settings from the shared
 * [XclipsenSettingsPanel], embedded in the list and scrolled with it. Rows and chips are laid out when the size, filter,
 * query, open module or the height of its settings changes; drawing, hit-testing, keyboard focus and scrolling read the
 * cached positions, so a frame formats no strings and builds no lists.
 *
 * It edits a working copy and saves it on close; module switches save at once.
 */
class XclipsenNebulaScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Xclipsen")), XclipsenConfigRefreshable {
	private var workingCopy: BridgeConfig = mod.config().copy()
	private var filter: ModuleFilter = ModuleFilter.ALL
	/** The module whose settings show below its row; kept while a search runs. */
	private var openSection: ConfigSection? = null
	private var statusText = ""
	private var statusError = false
	private var reloadOnReturn = false
	/** A key the panel just captured also arrives as a typed character, which must not start a search. */
	private var swallowChar = false

	private val searchField: EditBox = EditBox(font, 0, 0, 100, 10, Component.empty()).apply {
		setMaxLength(MAX_QUERY_LENGTH)
		setBordered(false)
		setTextShadow(false)
		setHint(XclipsenNebulaChrome.hint("Type to search all modules and settings"))
		setTextColor(XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
		setResponder { onQueryChanged() }
	}

	private val searchIndex = SettingsSearchIndex(
		ConfigSection.entries.map { section ->
			val module = ModuleSettingsRegistry.of(section)
			SettingsSearchIndex.Module(section, section.label, section.summary + "\n" + section.description, module?.let(SettingsSearchIndex.Companion::entriesOf).orEmpty())
		},
	)
	private var matches: List<SettingsSearchIndex.Match<ConfigSection>> = emptyList()
	private var matchedQuery = ""
	private val resultSections = IdentityHashMap<Setting, ConfigSection>()
	/** Everything of the other tabs, read when a search starts, and what matches now. */
	private var entries: List<MenuEntry> = emptyList()
	private var entryMatches: List<MenuEntry> = emptyList()

	// Window geometry, recomputed on init and resize.
	private var window = XclipsenPickerBounds(0, 0, 0, 0)
	private var popupViewport = XclipsenPickerBounds(0, 0, 0, 0)
	private var listClip = XclipsenPickerBounds(0, 0, 0, 0)
	private var contentLeft = 0
	private var contentRight = 0
	private var searchTop = 0
	private var chipsTop = 0
	private val menuBar = XclipsenMenuBar(font)

	// Chips and rows, rebuilt when the size, filter, query or open module changes.
	private val chips = ArrayList<Chip>()
	private var chipsBottom = 0
	private var hereCategory: ConfigCategory? = null
	/** What was switched on when the On filter was chosen, so a module does not vanish while it is switched off. */
	private var switchedOn: Set<ConfigSection> = emptySet()
	private val rows = ArrayList<Row>()
	/** The [rows] without the captions, in order; keyboard focus counts them. */
	private val itemRows = ArrayList<Row>()
	private var rowsValid = false
	private var scroll = 0
	private var contentHeight = 0
	/** The panel's top in the scrolled content, and the height the rows were placed for. */
	private var panelTop = 0
	private var panelHeight = 0

	// Animations (XclipsenMotion); a start of 0 means idle.
	private val openStart = XclipsenNebulaChrome.openAnimationStart()
	private val hover = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private val switchMotion = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)

	private val grips = XclipsenMenuGrips(object : XclipsenMenuGrips.Host {
		override val layout: MutableMap<String, Double> get() = workingCopy.menuLayout

		override fun relayout() = computeGeometry()

		override fun saveLayout() {
			saveWorkingCopy("Failed to save the window size.")
		}
	})

	/** A held press on a module's switch, see [wipeTo]. */
	private var wipe: Wipe? = null

	/** A held press on a module's row: it opens the module when released, or drags it to the favorites. */
	private var press: Press? = null
	/** Where the favorites end in the scrolled content; 0 without any. */
	private var favoritesBottom = 0

	/** Keyboard focus: an index over the tabs, the chips, and the rows with the panel's rows after the open one. */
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
			if (statusError) clearStatus()
		}

		override fun reveal(top: Int, bottom: Int) = this@XclipsenNebulaScreen.reveal(panelTop + top, panelTop + bottom)

		override fun openResult(setting: Setting) = showInModule(setting)
	})

	init {
		hereCategory = currentCategory()
		val remembered = ModuleFilter.fromId(workingCopy.uiLastCategory)
		selectFilter(if (remembered == null || remembered === ModuleFilter.HERE && hereCategory == null) ModuleFilter.ALL else remembered)
		val section = ConfigSection.entries.firstOrNull { it.name == workingCopy.uiLastSection }
		if (section != null && ModuleSettingsRegistry.of(section) != null && section in filtered()) open(section)
	}

	/** Opens the menu with the settings of [section], e.g. when a sub-screen opened by a command goes back. */
	internal constructor(parent: Screen?, mod: XclipsenIrcBridgeClient, section: ConfigSection) : this(parent, mod) {
		show(section)
	}

	override fun init() {
		addWidget(searchField)
		panel.popupSearchFields.forEach { addWidget(it) }
		computeGeometry()
		revealOpenModule()
	}

	/** Resizing or returning from a sub-screen keeps the widgets and only re-lays out; a sub-screen's save is reloaded. */
	override fun repositionElements() {
		if (reloadOnReturn) {
			reloadOnReturn = false
			reload()
		}
		computeGeometry()
		revealOpenModule()
	}

	override fun refreshAfterExternalConfigChange() {
		reloadOnReturn = true
	}

	override fun isPauseScreen(): Boolean = false

	override fun tick() {
		super.tick()
		panel.tick()
		val category = currentCategory()
		if (category != hereCategory) {
			hereCategory = category
			if (filter === ModuleFilter.HERE && category == null) selectFilter(ModuleFilter.ALL)
			if (openSection != null && openSection !in filtered()) open(null)
			layoutChips()
			rowsValid = false
		}
	}

	override fun onClose() {
		saveWorkingCopy(null)
		minecraft.gui.setScreen(parent)
	}

	// region Rendering

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val accent = XclipsenUiTokens.accentPalette(workingCopy.uiAccentColor)
		ensureRows()
		panel.focus = panelFocus()
		hover.track(targetAt(mouseX, mouseY), animationsEnabled())

		XclipsenNebulaChrome.beginWindow(context, width, height, window, eased(openStart))
		menuBar.draw(context, accent, XclipsenMenuTab.MODULES, hover, if (keyboardFocus()) XclipsenMenuTab.entries.getOrNull(focusIndex) else null)
		drawSearch(context, accent, mouseX, mouseY, delta)
		drawChips(context, accent)
		drawRows(context, accent, mouseX, mouseY, delta)
		press?.takeIf { it.dragging }?.let { drawDrag(context, accent, it, mouseX, mouseY) }
		if (statusText.isNotEmpty()) {
			val color = if (statusError) XclipsenUiTokens.NEBULA_DANGER else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, statusText, contentLeft, window.bottom - EDGE - font.lineHeight + 2, color, false)
		}
		grips.draw(context, accent, mouseX, mouseY, enabled = !panel.blocksPointer())
		XclipsenNebulaChrome.endWindow(context)

		context.nextStratum()
		panel.drawPopups(context, mouseX, mouseY, delta)
		if (!panel.anyPopupOpen()) {
			val target = hover.target
			val tooltip = when {
				press?.dragging == true -> null
				target is Row && onStar(target, mouseX) -> STAR_TOOLTIP
				target is Row -> target.tooltip
				else -> panel.tooltipFor(target)
			}
			if (tooltip != null) context.setTooltipForNextFrame(font, tooltip, mouseX, mouseY)
		}
	}

	private fun drawSearch(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenNebulaChrome.drawSearchBox(context, contentLeft, searchTop, contentRight, searchField.isFocused, accent)
		val lensX = contentLeft + 10f
		val lensY = searchTop + XclipsenNebulaChrome.SEARCH_HEIGHT / 2f - 1f
		XclipsenShapes.ring(context, lensX, lensY, 3.5f, 1f, XclipsenUiTokens.NEBULA_TEXT_MUTED)
		XclipsenShapes.line(context, lensX + 2.5f, lensY + 2.5f, lensX + 5f, lensY + 5f, 1f, XclipsenUiTokens.NEBULA_TEXT_MUTED)
		searchField.extractRenderState(context, mouseX, mouseY, delta)
	}

	private fun drawChips(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette) {
		val searching = searching()
		val focused = if (keyboardFocus()) focusIndex - chipFocusStart() else -1
		for (index in chips.indices) {
			val chip = chips[index]
			val active = chip.filter === filter && !searching
			val hoverAmount = hover.amount(chip)
			val surface = if (active) accent.accent else XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_CARD, XclipsenUiTokens.NEBULA_CARD_HOVER, hoverAmount)
			XclipsenShapes.roundedRect(context, chip.left, chip.top, chip.right, chip.top + CHIP_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, surface)
			val textColor = when {
				active -> accent.onAccent
				hoverAmount > 0f -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
				else -> XclipsenUiTokens.NEBULA_TEXT_MUTED
			}
			val textY = chip.top + (CHIP_HEIGHT - font.lineHeight) / 2 + 1
			context.text(font, chip.filter.label, chip.left + CHIP_PAD, textY, textColor, false)
			context.text(font, chip.count, chip.right - CHIP_PAD - font.width(chip.count), textY, if (active) textColor else XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			if (index == focused) XclipsenNebulaControls.drawFocus(context, chip.left, chip.top, chip.right, chip.top + CHIP_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
	}

	private fun drawRows(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		val top = listClip.top
		val bottom = listClip.bottom
		if (bottom <= top) return
		if (rows.isEmpty()) {
			val text = if (searching()) NO_MATCHES else NO_MODULES
			context.text(font, text, (contentLeft + contentRight - font.width(text)) / 2, top + 14, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			return
		}
		val right = rowRight()
		val focused = if (keyboardFocus()) focusedRow() else null
		context.enableScissor(contentLeft - 1, top, contentRight, bottom)
		for (index in rows.indices) {
			val row = rows[index]
			val y = top + row.top - scroll
			if (y + row.height < top || y > bottom) continue
			val section = row.section
			if (row.entry != null) {
				drawEntryRow(context, row, y, right, hover.amount(row))
				if (row === focused) XclipsenNebulaControls.drawFocus(context, contentLeft, y, right, y + ROW_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
				continue
			}
			if (section == null) {
				context.text(font, row.name, contentLeft + 2, y + 4, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
				continue
			}
			val open = row.open
			val hoverAmount = hover.amount(row)
			XclipsenShapes.roundedRect(context, contentLeft, y, right, y + row.height, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_CARD, XclipsenUiTokens.NEBULA_CARD_HOVER, if (open) 0.4f else hoverAmount))
			if (open) XclipsenShapes.roundedFrame(context, contentLeft, y, right, y + row.height, XclipsenUiTokens.RADIUS_CONTROL, accent.accent)
			val enabled = section.isEnabled(workingCopy)
			val textY = y + (ROW_HEIGHT - font.lineHeight) / 2 + 1
			if (row.hasSettings) {
				val icon = if (open) XclipsenIcon.CHEVRON_DOWN else XclipsenIcon.CHEVRON_RIGHT
				XclipsenIcons.draw(context, icon, contentLeft + 3, y + (ROW_HEIGHT - XclipsenIcons.SIZE) / 2, if (open || hoverAmount > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED)
			}
			context.text(font, row.name, contentLeft + NAME_LEFT, textY, if (enabled || open) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			if (!open && row.summary.isNotEmpty()) context.text(font, row.summary, contentLeft + SUMMARY_LEFT, textY, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			if (section.toggleable) {
				XclipsenNebulaControls.drawSwitch(
					context, right - SWITCH_RIGHT - XclipsenNebulaControls.SWITCH_WIDTH, y + (ROW_HEIGHT - XclipsenNebulaControls.SWITCH_HEIGHT) / 2,
					switchMotion.knob(section, enabled), true, hoverAmount > 0f, accent,
				)
			}
			if (row.favorite || hoverAmount > 0f) {
				val color = if (row.favorite) accent.accent else XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_TEXT_MUTED and 0xFFFFFF, XclipsenUiTokens.NEBULA_TEXT_MUTED, hoverAmount)
				XclipsenIcons.draw(context, XclipsenIcon.STAR, starLeft(), y + (ROW_HEIGHT - XclipsenIcons.SIZE) / 2, color)
			}
			for (line in row.description.indices) {
				context.text(font, row.description[line], contentLeft + NAME_LEFT, y + ROW_HEIGHT + line * LINE_HEIGHT, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			}
			if (row === focused) XclipsenNebulaControls.drawFocus(context, contentLeft, y, right, y + ROW_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		panel.draw(context, accent, mouseX, mouseY, delta, hover)
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, contentRight - 2, top, bottom, scroll, maxScroll(), contentHeight, accent)
	}

	/** Something of another tab: its name, what it is, and an arrow that says that it leads there. */
	private fun drawEntryRow(context: GuiGraphicsExtractor, row: Row, y: Int, right: Int, hoverAmount: Float) {
		XclipsenShapes.roundedRect(context, contentLeft, y, right, y + row.height, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.lerpColor(XclipsenUiTokens.NEBULA_CARD, XclipsenUiTokens.NEBULA_CARD_HOVER, hoverAmount))
		val textY = y + (ROW_HEIGHT - font.lineHeight) / 2 + 1
		context.text(font, row.name, contentLeft + NAME_LEFT, textY, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		if (row.summary.isNotEmpty()) context.text(font, row.summary, contentLeft + SUMMARY_LEFT, textY, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		XclipsenIcons.draw(context, XclipsenIcon.CHEVRON_RIGHT, right - SWITCH_RIGHT - XclipsenIcons.SIZE, y + (ROW_HEIGHT - XclipsenIcons.SIZE) / 2, XclipsenUiTokens.NEBULA_TEXT_MUTED)
	}

	/** The dragged module at the pointer, and where it lands: between two favorites, or in the field above the list. */
	private fun drawDrag(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, drag: Press, mouseX: Int, mouseY: Int) {
		val slot = dropSlot(mouseX, mouseY)
		val right = rowRight()
		if (dropFieldShown()) {
			val bottom = listClip.top + DROP_FIELD_HEIGHT
			XclipsenShapes.roundedRect(context, contentLeft, listClip.top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_POPUP)
			if (slot >= 0) XclipsenShapes.roundedRect(context, contentLeft, listClip.top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, accent.selectedSurface)
			XclipsenShapes.roundedFrame(context, contentLeft, listClip.top, right, bottom, XclipsenUiTokens.RADIUS_CONTROL, if (slot >= 0) accent.accent else accent.translucent)
			XclipsenIcons.draw(context, XclipsenIcon.STAR, contentLeft + 4, listClip.top + (DROP_FIELD_HEIGHT - XclipsenIcons.SIZE) / 2, accent.accent)
			context.text(font, DROP_FIELD_TEXT, contentLeft + NAME_LEFT, listClip.top + (DROP_FIELD_HEIGHT - font.lineHeight) / 2 + 1, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		} else if (slot >= 0) {
			val favorites = rows.filter { it.favorite }
			val line = listClip.top - scroll + (favorites.getOrNull(slot)?.let { it.top - 2 } ?: (favorites.last().top + favorites.last().height + 1))
			context.fill(contentLeft, line, right, line + 1, accent.accent)
		}
		val left = mouseX + 8
		val top = mouseY + 8
		XclipsenShapes.roundedRect(context, left, top, left + font.width(drag.section.label) + CHIP_PAD * 2, top + ROW_HEIGHT - 3, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_POPUP)
		context.text(font, drag.section.label, left + CHIP_PAD, top + (ROW_HEIGHT - 3 - font.lineHeight) / 2 + 1, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
	}

	// endregion

	// region Input

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val button = click.button()
		if (button < 0) return false
		// Mouse use hides the keyboard focus ring.
		focusIndex = -1
		if (panel.clickFirst(click)) return true
		if (button == InputConstants.MOUSE_BUTTON_LEFT && grips.press(click.x(), click.y(), doubled)) return true
		val mouseX = click.x().toInt()
		val target = targetAt(mouseX, click.y().toInt())
		panel.disarmUnless(target)
		// A click elsewhere leaves a text field; a text row takes the focus back when it is activated.
		if (target !== SEARCH_TARGET) setFocused(null)
		when (target) {
			is XclipsenMenuTab -> if (button == InputConstants.MOUSE_BUTTON_LEFT) openTab(target)
			is Chip -> if (button == InputConstants.MOUSE_BUTTON_LEFT) chooseFilter(target.filter)
			SEARCH_TARGET -> {
				if (button == InputConstants.MOUSE_BUTTON_RIGHT) searchField.value = ""
				setFocused(searchField)
				searchField.mouseClicked(click, doubled)
			}
			is Row -> clickRow(target, mouseX, click.y().toInt(), button)
			else -> if (!panel.click(target, click, doubled)) return super.mouseClicked(click, doubled)
		}
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) return false
		if (grips.drag(click.x(), click.y()) || panel.mouseDragged(click)) return true
		press?.let {
			// Within its row a press stays a click, so a hand that slips moves nothing.
			if (!searching() && (targetAt(contentLeft, click.y().toInt()) as? Row)?.section != it.section) it.dragging = true
			return true
		}
		wipe?.let {
			wipeTo(it, click.x().toInt(), click.y().toInt())
			return true
		}
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		panel.mouseReleased()
		wipe = null
		press?.let {
			press = null
			if (it.dragging) drop(it.section, click.x().toInt(), click.y().toInt())
			else itemRows.firstOrNull { row -> row.section == it.section }?.let(::toggleOpen)
			return true
		}
		if (grips.release()) return true
		if (click.button() < 0) return false
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (panel.mouseScrolled(mouseX.toInt(), mouseY.toInt(), verticalAmount)) return true
		if (!window.contains(mouseX.toInt(), mouseY.toInt())) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		scroll = (scroll - (verticalAmount * SCROLL_STEP).toInt()).coerceIn(0, maxScroll())
		panel.onPageScrolled(mouseX.toInt(), mouseY.toInt())
		return true
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		swallowChar = panel.isCapturing()
		// Key capture and open popups first; Escape then closes a popup before it clears the search or closes the menu.
		if (panel.keyPressed(input)) return true
		val key = input.key()
		if (key == InputConstants.KEY_ESCAPE) {
			if (searchField.value.isNotEmpty()) {
				searchField.value = ""
				setFocused(null)
			} else {
				onClose()
			}
			return true
		}
		if (key == InputConstants.KEY_TAB) {
			setFocused(null)
			moveFocus(if (input.modifiers() and InputConstants.MOD_SHIFT != 0) -1 else 1)
			return true
		}
		if (key == InputConstants.KEY_F && input.hasControlDown()) {
			focusSearch()
			return true
		}
		if (key == InputConstants.KEY_D && input.hasControlDown()) {
			(focusedRow() ?: hover.target as? Row)?.section?.let(::toggleFavorite)
			return true
		}
		if (searchField.isFocused && (key == InputConstants.KEY_DOWN || key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER)) {
			setFocused(null)
			ensureRows()
			if (focusCount() > rowFocusStart()) setFocus(rowFocusStart())
			return true
		}
		// A focused text field takes its keys: Space and the arrows type or move its cursor.
		if ((focused as? EditBox)?.canConsumeInput() == true) return super.keyPressed(input)
		when (key) {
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
				adjustFocused(if (key == InputConstants.KEY_LEFT) -1 else 1)
				return true
			}
			InputConstants.KEY_BACKSPACE -> if (searchField.value.isNotEmpty()) {
				focusSearch()
				return super.keyPressed(input)
			}
		}
		return super.keyPressed(input)
	}

	/** Typing anywhere outside a text field starts or continues the search. */
	override fun charTyped(event: CharacterEvent): Boolean {
		if (swallowChar || panel.isCapturing()) {
			swallowChar = false
			return true
		}
		if ((focused as? EditBox)?.canConsumeInput() != true && !panel.anyPopupOpen() && !Character.isWhitespace(event.codepoint())) focusSearch()
		return super.charTyped(event)
	}

	private fun focusSearch() {
		panel.closePopups()
		focusIndex = -1
		setFocused(searchField)
		searchField.moveCursorToEnd(false)
	}

	private fun clickRow(row: Row, mouseX: Int, mouseY: Int, button: Int) {
		row.entry?.let {
			if (button == InputConstants.MOUSE_BUTTON_LEFT) openEntry(it)
			return
		}
		val section = row.section ?: return
		val onSwitch = section.toggleable && mouseX >= rowRight() - SWITCH_RIGHT - XclipsenNebulaControls.SWITCH_WIDTH - 4
		when {
			button == InputConstants.MOUSE_BUTTON_RIGHT -> toggleModule(section)
			button != InputConstants.MOUSE_BUTTON_LEFT -> Unit
			onStar(row, mouseX) -> toggleFavorite(section)
			onSwitch || !row.hasSettings -> {
				toggleModule(section)
				if (section.toggleable) wipe = Wipe(section.isEnabled(workingCopy), mouseX, mouseY)
			}
			else -> press = Press(section)
		}
	}

	private fun starLeft(): Int = rowRight() - SWITCH_RIGHT - XclipsenNebulaControls.SWITCH_WIDTH - STAR_GAP - XclipsenIcons.SIZE

	private fun onStar(row: Row, mouseX: Int): Boolean = row.section != null && mouseX >= starLeft() - 3 && mouseX < starLeft() + XclipsenIcons.SIZE + 3

	/** While a module is dragged and the favorites are scrolled away or there are none, a field above the list takes it. */
	private fun dropFieldShown(): Boolean = favoritesBottom - scroll < ROW_HEIGHT

	/** Where among the shown favorites a dragged module would land, or -1 where it would not become one. */
	private fun dropSlot(mouseX: Int, mouseY: Int): Int {
		if (mouseX < contentLeft || mouseX >= contentRight || mouseY < listClip.top - ROW_GAP) return -1
		val favorites = rows.filter { it.favorite }
		if (dropFieldShown()) return if (mouseY < listClip.top + DROP_FIELD_HEIGHT) favorites.size else -1
		val y = mouseY - listClip.top + scroll
		return if (y < favoritesBottom) favorites.count { y >= it.top + it.height / 2 } else -1
	}

	/** Drops a dragged module: among the favorites it becomes one, in the list below it is none any more. */
	private fun drop(section: ConfigSection, mouseX: Int, mouseY: Int) {
		ensureRows()
		val slot = dropSlot(mouseX, mouseY)
		if (slot >= 0) {
			changeFavorites { ModuleFavorites.place(workingCopy, section, rows.filter { it.favorite }.getOrNull(slot)?.section) }
		} else if (section.name in workingCopy.menuFavorites && listClip.contains(mouseX, mouseY)) {
			toggleFavorite(section)
		}
	}

	private fun toggleFavorite(section: ConfigSection) = changeFavorites { ModuleFavorites.toggle(workingCopy, section) }

	private fun othersTop(): Int = itemRows.firstOrNull { !it.favorite }?.top ?: contentHeight

	/** The rows below the favorites stay where they are on screen, unless the list stands at its top. */
	private fun changeFavorites(change: () -> Unit) {
		ensureRows()
		val before = othersTop()
		change()
		saveWorkingCopy("Failed to save the favorites.")
		rowsValid = false
		ensureRows()
		if (scroll > 0) scroll = (scroll + othersTop() - before).coerceIn(0, maxScroll())
		focusIndex = -1
	}

	/** A held press on a module's switch gives every module it is wiped over the same state; all of them are saved at once. */
	private fun wipeTo(wipe: Wipe, mouseX: Int, mouseY: Int) {
		val steps = (abs(mouseY - wipe.y) / WIPE_STEP).coerceAtLeast(1)
		var changed = false
		for (step in 1..steps) {
			val section = (targetAt(wipe.x + (mouseX - wipe.x) * step / steps, wipe.y + (mouseY - wipe.y) * step / steps) as? Row)?.section ?: continue
			if (!section.toggleable || section.isEnabled(workingCopy) == wipe.on) continue
			section.toggle(workingCopy)
			switchMotion.start(section, animationsEnabled())
			changed = true
		}
		wipe.x = mouseX
		wipe.y = mouseY
		if (changed && saveWorkingCopy("Failed to save module state.")) layoutChips()
	}

	// endregion

	// region Keyboard focus

	private fun chipFocusStart(): Int = XclipsenMenuTab.entries.size

	private fun rowFocusStart(): Int = chipFocusStart() + chips.size

	/** How many module rows come before the panel's rows: up to the open one, or all of them above search results. */
	private fun rowsBeforePanel(): Int {
		if (searching()) return itemRows.size
		val open = itemRows.indexOfFirst { it.open }
		return if (open < 0) itemRows.size else open + 1
	}

	private fun panelFocusStart(): Int = rowFocusStart() + rowsBeforePanel()

	private fun focusCount(): Int = rowFocusStart() + itemRows.size + panel.focusCount()

	/** [focusIndex] as the panel's own index, or -1 outside the panel. */
	private fun panelFocus(): Int {
		if (focusIndex < 0) return -1
		val local = focusIndex - panelFocusStart()
		return if (local >= 0 && local < panel.focusCount()) local else -1
	}

	private fun focusedRow(): Row? {
		if (focusIndex < rowFocusStart() || panelFocus() >= 0) return null
		val index = focusIndex - rowFocusStart()
		return itemRows.getOrNull(if (index >= rowsBeforePanel()) index - panel.focusCount() else index)
	}

	private fun moveFocus(direction: Int) {
		ensureRows()
		val count = focusCount()
		// The first step goes to the list; the tabs and chips come after it, or with Shift+Tab.
		setFocus(if (focusIndex < 0) (if (direction > 0) rowFocusStart().coerceAtMost(count - 1) else count - 1) else Math.floorMod(focusIndex + direction, count))
	}

	private fun setFocus(index: Int) {
		focusIndex = index
		focusedRow()?.let { reveal(it.top, it.top + ROW_HEIGHT) }
		panel.focus = panelFocus()
		panel.onFocusMoved()
	}

	private fun activateFocused(): Boolean {
		if (focusIndex < 0) return false
		val tab = XclipsenMenuTab.entries.getOrNull(focusIndex)
		val chip = chips.getOrNull(focusIndex - chipFocusStart())
		val row = focusedRow()
		when {
			tab != null -> openTab(tab)
			chip != null -> chooseFilter(chip.filter)
			row?.entry != null -> openEntry(row.entry)
			row != null -> if (row.hasSettings) toggleOpen(row) else row.section?.let(::toggleModule)
			else -> {
				panel.focus = panelFocus()
				return panel.activateFocused()
			}
		}
		return true
	}

	/** Left and Right: along the tabs and chips, close and open a module, or change the focused setting. */
	private fun adjustFocused(direction: Int) {
		if (focusIndex < 0) return
		if (focusIndex < rowFocusStart()) {
			setFocus((focusIndex + direction).coerceIn(0, rowFocusStart() - 1))
			return
		}
		val row = focusedRow()
		if (row != null) {
			if (row.hasSettings && row.open != (direction > 0)) toggleOpen(row)
			return
		}
		panel.focus = panelFocus()
		panel.adjustFocused(direction)
	}

	// endregion

	// region State changes

	private fun openTab(tab: XclipsenMenuTab) {
		if (tab == XclipsenMenuTab.MODULES) {
			searchField.value = ""
			return
		}
		val blocked = tab.blockedReason(mod)
		if (blocked != null) setStatus(blocked, true) else actions.saveAndOpen { parent -> tab.open(mod, parent) }
	}

	private fun openEntry(entry: MenuEntry) {
		val blocked = entry.tab.blockedReason(mod)
		if (blocked != null) setStatus(blocked, true) else actions.saveAndOpen { parent -> entry.open(mod, parent) }
	}

	private fun chooseFilter(next: ModuleFilter) {
		if (searchField.value.isNotEmpty()) searchField.value = ""
		selectFilter(next)
		if (openSection !in filtered()) open(null)
	}

	private fun selectFilter(next: ModuleFilter) {
		filter = next
		if (next === ModuleFilter.ON) switchedOn = ConfigSection.entries.filterTo(HashSet()) { it.toggleable && it.isEnabled(workingCopy) }
		workingCopy.uiLastCategory = next.id
		scroll = 0
		rowsValid = false
	}

	/** Opens the settings of [section] below its row, or closes the open ones with null. */
	private fun open(section: ConfigSection?) {
		openSection = section
		workingCopy.uiLastSection = section?.name.orEmpty()
		clearStatus()
		if (!searching()) panel.setForm(moduleOf(section))
		rowsValid = false
	}

	/** Leaves a search and shows [section], switching to its category when the filter hides it. */
	private fun show(section: ConfigSection) {
		if (searchField.value.isNotEmpty()) searchField.value = ""
		if (section !in filtered()) selectFilter(ModuleFilter.of(section.category))
		if (ModuleSettingsRegistry.of(section) != null) open(section)
	}

	private fun toggleOpen(row: Row) {
		val section = row.section ?: return
		if (searching()) {
			show(section)
			revealOpenModule()
			return
		}
		// The clicked row stays under the pointer although an open module above it closes.
		val offset = row.top - scroll
		open(if (row.open) null else section)
		ensureRows()
		val placed = itemRows.firstOrNull { it.section == section } ?: return
		scroll = (placed.top - offset).coerceIn(0, maxScroll())
		if (placed.open) reveal(placed.top, placed.top + placed.height)
		focusIndex = if (focusIndex < 0) -1 else rowFocusStart() + itemRows.indexOf(placed)
	}

	/** Shows [setting], a search result, among the other settings of its module. */
	private fun showInModule(setting: Setting) {
		val section = resultSections[setting] ?: return
		show(section)
		ensureRows()
		panel.jumpTo(setting)
	}

	private fun toggleModule(section: ConfigSection) {
		if (!section.toggleable) return
		section.toggle(workingCopy)
		switchMotion.start(section, animationsEnabled())
		if (saveWorkingCopy("Failed to save module state.")) layoutChips()
	}

	private fun onQueryChanged() {
		val wasSearching = matchedQuery.isNotBlank()
		matchedQuery = searchField.value
		matches = searchIndex.filter(searchField.value)
		if (!wasSearching && searching()) entries = MenuEntries.all(workingCopy, DailiesFeature.selectedTasks())
		entryMatches = MenuEntries.find(entries, searchField.value)
		resultSections.clear()
		if (searchField.value.isBlank()) {
			if (wasSearching || panel.form == null) panel.setForm(moduleOf(openSection))
		} else {
			showMatchingSettings()
		}
		scroll = 0
		rowsValid = false
		focusIndex = -1
	}

	private fun showMatchingSettings() {
		val paths = IdentityHashMap<Setting, String>()
		val found = ArrayList<Setting>()
		for (match in matches) for (entry in match.settings) {
			val setting = entry.setting ?: continue
			found += setting
			resultSections[setting] = match.key
			paths[setting] = if (entry.group.isBlank()) match.key.label else "${match.key.label} › ${entry.group}"
		}
		panel.showResults(SettingsForm(listOf(SettingGroup("", found))), paths)
	}

	private fun setStatus(message: String, error: Boolean) {
		statusText = XclipsenNebulaChrome.trim(font, message, contentRight - contentLeft)
		statusError = error
		computeListClip()
	}

	private fun clearStatus() {
		statusText = ""
		statusError = false
		computeListClip()
	}

	/** Normalizes every module, adopts live runtime state and saves; on success the copy is detached again. */
	private fun saveWorkingCopy(failure: String?): Boolean {
		adoptLiveRuntimeState(workingCopy)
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
		workingCopy.uiLastCategory = filter.id
		workingCopy.uiLastSection = openSection?.name.orEmpty()
		panel.reload()
		rowsValid = false
	}

	// endregion

	// region Layout and caches

	private fun computeGeometry() {
		window = XclipsenNebulaChrome.windowBounds(width, height, workingCopy.menuLayout)
		grips.layoutWindow(width, height, window)
		popupViewport = XclipsenPickerBounds(window.left + 4, window.top + 4, window.right - 4, window.bottom - 4)
		menuBar.layout(window)
		contentLeft = window.left + EDGE
		contentRight = window.right - EDGE
		searchTop = window.top + XclipsenMenuBar.HEIGHT + 8
		chipsTop = searchTop + XclipsenNebulaChrome.SEARCH_HEIGHT + 6
		searchField.setRectangle(contentRight - contentLeft - SEARCH_TEXT_LEFT - 6, font.lineHeight + 1, contentLeft + SEARCH_TEXT_LEFT, searchTop + (XclipsenNebulaChrome.SEARCH_HEIGHT - font.lineHeight) / 2 + 1)
		layoutChips()
		rowsValid = false
		panel.invalidateLayout()
	}

	/** The chips in lines as wide as the window; the search and the list keep their place while counts change. */
	private fun layoutChips() {
		chips.clear()
		var x = contentLeft
		var y = chipsTop
		for (entry in ModuleFilter.entries) {
			if (entry === ModuleFilter.HERE && hereCategory == null) continue
			val count = when (entry) {
				ModuleFilter.ON -> ConfigSection.entries.count { it.toggleable && it.isEnabled(workingCopy) }
				ModuleFilter.ALL -> ConfigSection.entries.size
				else -> ConfigSection.entries.count { it.category == (entry.category ?: hereCategory) }
			}.toString()
			val chipWidth = font.width(entry.label) + CHIP_COUNT_GAP + font.width(count) + CHIP_PAD * 2
			if (x > contentLeft && x + chipWidth > contentRight) {
				x = contentLeft
				y += CHIP_HEIGHT + CHIP_GAP
			}
			chips += Chip(entry, count, x, y, x + chipWidth)
			x += chipWidth + CHIP_GAP
		}
		chipsBottom = y + CHIP_HEIGHT
		computeListClip()
	}

	private fun computeListClip() {
		val bottom = window.bottom - EDGE + 2 - if (statusText.isNotEmpty()) STATUS_HEIGHT else 0
		listClip = XclipsenPickerBounds(contentLeft, chipsBottom + 7, contentRight, bottom)
	}

	private fun rowRight(): Int = contentRight - XclipsenNebulaChrome.SCROLLBAR_SPACE

	/** The modules [filter] shows, in category order. */
	private fun filtered(): List<ConfigSection> {
		val sections = ConfigSection.entries.sortedBy { it.category }
		return when (filter) {
			ModuleFilter.ALL -> sections
			ModuleFilter.ON -> sections.filter { it in switchedOn }
			else -> sections.filter { it.category == (filter.category ?: hereCategory) }
		}
	}

	/** Rows, panel and scroll for the current state; places the rows again when the open settings changed their height. */
	private fun ensureRows() {
		val rebuilt = !rowsValid
		if (rebuilt) buildRows()
		placePanel()
		panel.ensureLayout()
		val height = panel.contentHeight()
		if (rebuilt || height != panelHeight) {
			panelHeight = height
			placeRows()
		}
		scroll = scroll.coerceIn(0, maxScroll())
		placePanel()
	}

	private fun placePanel() {
		val left = if (searching()) contentLeft else contentLeft + NAME_LEFT - XclipsenSettingsPanel.ROW_PAD
		val right = if (searching()) rowRight() else rowRight() - SWITCH_RIGHT - 2
		val top = listClip.top + panelTop - scroll
		panel.setBounds(left, top, right, top + panelHeight, popupViewport, listClip)
	}

	private fun buildRows() {
		rowsValid = true
		rows.clear()
		itemRows.clear()
		if (searching()) {
			val modules = matches.filter { it.moduleMatches }
			if (modules.isNotEmpty()) rows += Row(null, MODULES_CAPTION)
			for (match in modules) addModuleRow(match.key, open = false)
			if (entryMatches.isNotEmpty()) {
				val shown = entryMatches.take(MenuEntries.LIMIT)
				rows += Row(null, if (entryMatches.size > shown.size) "$ENTRIES_CAPTION · ${shown.size} of ${entryMatches.size}" else ENTRIES_CAPTION)
				for (entry in shown) addEntryRow(entry)
			}
			if (resultSections.isNotEmpty()) rows += Row(null, SETTINGS_CAPTION)
			return
		}
		val sections = filtered()
		val favorites = ModuleFavorites.of(workingCopy).filter { it in sections }
		if (favorites.isNotEmpty()) {
			rows += Row(null, FAVORITES_CAPTION)
			for (section in favorites) addModuleRow(section, section == openSection)
			if (favorites.size < sections.size) rows += Row(null, OTHERS_CAPTION)
		}
		for (section in sections) if (section !in favorites) addModuleRow(section, section == openSection)
	}

	private fun addEntryRow(entry: MenuEntry) {
		val room = rowRight() - SWITCH_RIGHT - XclipsenIcons.SIZE - 6 - contentLeft
		val showDetail = room - SUMMARY_LEFT >= SUMMARY_MIN_WIDTH
		val row = Row(null, XclipsenNebulaChrome.trim(font, entry.name, (if (showDetail) SUMMARY_LEFT - 8 else room) - NAME_LEFT), entry)
		if (showDetail) row.summary = XclipsenNebulaChrome.trim(font, entry.detail, room - SUMMARY_LEFT) else row.tooltip = Component.literal(entry.detail)
		rows += row
		itemRows += row
	}

	private fun addModuleRow(section: ConfigSection, open: Boolean) {
		val textRight = starLeft() - 6
		val summaryRoom = textRight - contentLeft - SUMMARY_LEFT
		val showSummary = summaryRoom >= SUMMARY_MIN_WIDTH
		val nameRight = if (showSummary) contentLeft + SUMMARY_LEFT - 8 else textRight
		val row = Row(section, XclipsenNebulaChrome.trim(font, section.label, nameRight - contentLeft - NAME_LEFT))
		row.open = open
		row.favorite = section.name in workingCopy.menuFavorites
		row.hasSettings = ModuleSettingsRegistry.of(section) != null
		if (showSummary) row.summary = XclipsenNebulaChrome.trim(font, section.summary, summaryRoom)
		if (open) {
			val width = (rowRight() - SWITCH_RIGHT - contentLeft - NAME_LEFT).coerceAtLeast(1)
			row.description = font.splitIgnoringLanguage(Component.literal(section.description), width).map { it.string }
		} else if (!row.hasSettings) {
			row.tooltip = Component.literal(section.description)
		}
		rows += row
		itemRows += row
	}

	private fun placeRows() {
		var y = 0
		panelTop = 0
		favoritesBottom = 0
		for (row in rows) {
			row.top = y
			row.height = when {
				row.isCaption -> CAPTION_HEIGHT
				row.open -> ROW_HEIGHT + row.description.size * LINE_HEIGHT + PANEL_GAP + panelHeight + PANEL_BOTTOM
				else -> ROW_HEIGHT
			}
			if (row.open) panelTop = y + row.height - PANEL_BOTTOM - panelHeight
			y += row.height + if (row.isCaption) 0 else ROW_GAP
			if (row.favorite && !searching()) favoritesBottom = y
		}
		if (searching() && resultSections.isNotEmpty()) {
			panelTop = y
			y += panelHeight + ROW_GAP
		}
		contentHeight = (y - ROW_GAP).coerceAtLeast(0)
	}

	private fun maxScroll(): Int = (contentHeight - (listClip.bottom - listClip.top)).coerceAtLeast(0)

	/** Scrolls the content from [top] to [bottom] into view; when it does not fit, its top wins. */
	private fun reveal(top: Int, bottom: Int) {
		val visible = listClip.bottom - listClip.top
		if (bottom > scroll + visible) scroll = bottom - visible
		if (top < scroll) scroll = top
		scroll = scroll.coerceIn(0, maxScroll())
		placePanel()
	}

	private fun revealOpenModule() {
		ensureRows()
		itemRows.firstOrNull { it.open }?.let { reveal(it.top, it.top + it.height) }
	}

	/** What lies under the pointer: a tab, the search, a chip, a module's row or a row of the panel. */
	private fun targetAt(mouseX: Int, mouseY: Int): Any? {
		if (panel.blocksPointer() || !window.contains(mouseX, mouseY) || grips.hits(mouseX.toDouble(), mouseY.toDouble())) return null
		menuBar.targetAt(mouseX, mouseY)?.let { return it }
		if (mouseX < contentLeft || mouseX >= contentRight) return null
		if (mouseY >= searchTop && mouseY < searchTop + XclipsenNebulaChrome.SEARCH_HEIGHT) return SEARCH_TARGET
		for (index in chips.indices) {
			val chip = chips[index]
			if (mouseX >= chip.left && mouseX < chip.right && mouseY >= chip.top && mouseY < chip.top + CHIP_HEIGHT) return chip
		}
		if (!listClip.contains(mouseX, mouseY) || mouseX >= rowRight()) return null
		panel.targetAt(mouseX, mouseY)?.let { return it }
		val contentY = mouseY - listClip.top + scroll
		for (index in itemRows.indices) {
			val row = itemRows[index]
			if (contentY >= row.top && contentY < row.top + ROW_HEIGHT) return row
		}
		return null
	}

	private fun currentCategory(): ConfigCategory? = if (LocationTracker.isOnHypixelSkyBlock) ModuleFilter.categoryFor(LocationTracker.currentIsland) else null

	private fun moduleOf(section: ConfigSection?): ModuleSettings? = section?.let(ModuleSettingsRegistry::of)

	// endregion

	private fun searching(): Boolean = searchField.value.isNotBlank()

	private fun animationsEnabled(): Boolean = workingCopy.uiAnimationsEnabled

	private fun keyboardFocus(): Boolean = minecraft.lastInputType.isKeyboard

	private fun eased(start: Long): Float =
		if (!animationsEnabled()) 1f else XclipsenMotion.easeOutCubic(XclipsenMotion.progress(start, XclipsenMotion.STANDARD_MILLIS))

	/** One filter chip with its place on screen. */
	private class Chip(val filter: ModuleFilter, val count: String, val left: Int, val top: Int, val right: Int)

	/** One row of the list: a module, an [entry] of another tab, or a caption; [top] is relative to the scrolled content. */
	private class Row(val section: ConfigSection?, val name: String, val entry: MenuEntry? = null) {
		val isCaption: Boolean get() = section == null && entry == null
		var favorite = false
		var summary = ""
		var description: List<String> = emptyList()
		var tooltip: Component? = null
		var hasSettings = false
		var open = false
		var top = 0
		var height = 0
	}

	private class Wipe(val on: Boolean, var x: Int, var y: Int)

	private class Press(val section: ConfigSection) {
		var dragging = false
	}

	private companion object {
		val SEARCH_TARGET = Any()
		/** How far apart the places are that a wipe looks at, in pixels; less than a row. */
		const val WIPE_STEP = 6

		const val NO_MATCHES = "No module or setting matches"
		const val NO_MODULES = "No modules are on"
		const val MODULES_CAPTION = "Modules"
		const val ENTRIES_CAPTION = "On other tabs"
		const val FAVORITES_CAPTION = "Favorites"
		const val OTHERS_CAPTION = "Other modules"
		const val DROP_FIELD_TEXT = "Drop it here to keep it on top"
		val STAR_TOOLTIP: Component = Component.literal("Favorites stay on top of the list. Ctrl+D or dragging the module up does the same.")
		const val SETTINGS_CAPTION = "Settings"

		const val MAX_QUERY_LENGTH = 64
		const val EDGE = 14
		const val SEARCH_TEXT_LEFT = 21
		const val CHIP_HEIGHT = 15
		const val CHIP_GAP = 5
		const val CHIP_PAD = 5
		const val CHIP_COUNT_GAP = 4
		const val ROW_HEIGHT = 19
		const val ROW_GAP = 3
		const val CAPTION_HEIGHT = 16
		const val NAME_LEFT = 17
		const val SUMMARY_LEFT = 149
		/** With less room the one-line summary is left out. */
		const val SUMMARY_MIN_WIDTH = 120
		const val SWITCH_RIGHT = 8
		const val STAR_GAP = 7
		const val DROP_FIELD_HEIGHT = 22
		const val LINE_HEIGHT = 10
		const val PANEL_GAP = 5
		const val PANEL_BOTTOM = 9
		const val STATUS_HEIGHT = 11
		const val SCROLL_STEP = 24
	}
}
