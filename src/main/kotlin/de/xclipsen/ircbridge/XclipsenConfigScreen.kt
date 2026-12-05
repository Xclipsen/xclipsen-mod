package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import org.lwjgl.glfw.GLFW
import java.io.IOException
import java.util.Locale

/**
 * The Xclipsen ClickGUI: a sidebar with search, an "Enabled" filter, and the categories, next to a scrollable list of
 * module cards that expand inline to their options.
 *
 * Everything module-specific lives in [ClickGuiModules]; this screen only interprets the option descriptors. The layout
 * is a flat list of [Row] records rebuilt on structural changes (expand/collapse, search, category, resize), and the
 * value text of each row is cached and refreshed only when the config changes. Drawing, hit testing, keyboard focus,
 * and dragging all derive their geometry from the same rows and [computePart], so what is drawn is what is clicked;
 * scrolling only offsets the rows.
 */
class XclipsenConfigScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Xclipsen Settings")) {
	private var workingCopy: BridgeConfig = mod.config().copy()
	private val modules: List<ClickGuiModule> = ClickGuiModules.create()
	private val actions = ScreenActions()

	// View state
	private var selectedEntry = lastSidebarEntry
	private var enabledSnapshot: Set<String> = emptySet()
	private var query = ""
	private val expandedModules = HashSet<String>()
	private val searchExpandedModules = HashSet<String>()
	private val groupExpanded = HashMap<ClickGuiOption.Group, Boolean>()
	private val searchExpandedGroups = HashSet<ClickGuiOption.Group>()
	private val expandedPickers = HashSet<ClickGuiOption>()

	// Inputs and per-option state
	private lateinit var searchField: EditBox
	private val inputBoxes = HashMap<ClickGuiOption, EditBox>()
	private val textErrors = LinkedHashMap<ClickGuiOption.Text, String>()
	private val soundLists = HashMap<ClickGuiOption.Sound, XclipsenSearchListState<SoundEventRegistration>>()
	private val selectLists = HashMap<ClickGuiOption.Select, XclipsenSearchListState<ClickGuiListEntry>>()
	private val hueMemories = HashMap<ClickGuiOption.Color, XclipsenHueMemory>()
	private val dropdowns = HashMap<ClickGuiOption.Choice, XclipsenDropdownPopup<Int>>()
	private val tooltipLines = HashMap<String, List<FormattedCharSequence>>()
	private var openDropdown: XclipsenDropdownPopup<Int>? = null
	private var dropdownAnchor = XclipsenPickerBounds(0, 0, 0, 0)
	private var openDropdownRow = -1
	private var armedButton: ClickGuiOption.Button? = null
	private var suppressResponders = false
	private var ticks = 0

	// Status bar
	private var statusText = ""
	private var statusSeverity = ClickGuiSeverity.INFO
	private var statusOwner: Any? = null
	private var statusTrimmed = ""

	// Geometry, recomputed on init and resize
	private var frameLeft = 0
	private var frameTop = 0
	private var frameRight = 0
	private var frameBottom = 0
	private var headerBottom = 0
	private var statusTop = 0
	private var sidebarRight = 0
	private var searchLeft = 0
	private var searchTop = 0
	private var searchRight = 0
	private var searchBottom = 0
	private var sidebarListTop = 0
	private var sidebarListBottom = 0
	private var sidebarScroll = 0
	private var viewportLeft = 0
	private var viewportTop = 0
	private var viewportRight = 0
	private var viewportBottom = 0
	private var cardLeft = 0
	private var cardRight = 0
	private var viewportBounds = XclipsenPickerBounds(0, 0, 0, 0)
	private var previewButtonWidth = 0
	private var expandedMarkWidth = 0
	private var collapsedMarkWidth = 0
	private var subtitle = ""

	// Sidebar entries: index 0 is the virtual "Enabled" filter, then one entry per category.
	private val sidebarCategories: Array<ClickGuiCategory?> = arrayOf<ClickGuiCategory?>(null) + ClickGuiCategory.entries
	private val sidebarLabels = arrayOfNulls<String>(sidebarCategories.size)
	private val sidebarCounts = arrayOfNulls<String>(sidebarCategories.size)
	private val sidebarCountWidths = IntArray(sidebarCategories.size)

	// Layout
	private val rows = ArrayList<Row>()
	private var contentHeight = 0
	private var scroll = 0
	private var focusTargets = IntArray(64)
	private var focusCount = 0
	private var focusIndex = -1
	private var dragRow = -1
	private var dragPart = -1
	private var dragColorTarget = XclipsenColorPickerRenderer.INLINE_NONE
	private val part = IntArray(4)

	private val viewportHeight: Int get() = (viewportBottom - viewportTop).coerceAtLeast(0)
	private val maxScroll: Int get() = (contentHeight - viewportHeight).coerceAtLeast(0)
	private val sidebarMaxScroll: Int
		get() = (sidebarCategories.size * XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT - (sidebarListBottom - sidebarListTop)).coerceAtLeast(0)

	override fun init() {
		super.init()
		computeGeometry()
		if (!::searchField.isInitialized) {
			searchField = createBox("Search modules...", SEARCH_MAX_LENGTH)
			searchField.setResponder { onSearchChanged(it) }
		} else {
			addWidget(searchField)
			for (box in inputBoxes.values) addWidget(box)
		}
		searchField.setRectangle(
			(searchRight - searchLeft - INPUT_TEXT_INSET * 2).coerceAtLeast(1),
			XclipsenUiTokens.SEARCH_FIELD_HEIGHT - inputInset(XclipsenUiTokens.SEARCH_FIELD_HEIGHT),
			searchLeft + INPUT_TEXT_INSET,
			searchTop + inputInset(XclipsenUiTokens.SEARCH_FIELD_HEIGHT),
		)
		searchField.visible = true
		previewButtonWidth = font.width(XclipsenSoundPickerRenderer.PREVIEW_LABEL) + PREVIEW_PADDING * 2
		expandedMarkWidth = font.width(EXPANDED_MARK)
		collapsedMarkWidth = font.width(COLLAPSED_MARK)
		updateSubtitle()
		trimStatus()
		rebuildLayout()
	}

	override fun onClose() {
		saveCandidate(validateText = false, validateModel = true, report = false)?.let {
			try {
				mod.saveAndApplyConfig(it)
			} catch (_: IOException) {
			}
		}
		minecraft.setScreen(parent)
	}

	override fun isPauseScreen(): Boolean = false

	/** No automatic focus: typing starts a search, and Tab moves through sidebar, cards, and options in order. */
	override fun setInitialFocus() {
	}

	override fun tick() {
		super.tick()
		if (++ticks % SUMMARY_REFRESH_TICKS == 0) {
			for (row in rows) if (row.kind == RowKind.CARD && row.module?.summary != null) refreshRow(row)
		}
	}

	/** Called by sub-screens (Waypoints, Custom ESP, Profiles) after they saved the live config. */
	fun refreshAfterExternalConfigChange() {
		workingCopy = mod.config().copy()
		clearStatus()
		textErrors.clear()
		suppressResponders = true
		for ((option, box) in inputBoxes) {
			if (option is ClickGuiOption.Text) box.value = option.get(workingCopy)
		}
		suppressResponders = false
		rebuildLayout()
	}

	// region Geometry

	private fun computeGeometry() {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val frameWidth = (width - margin * 2).coerceAtMost(XclipsenUiTokens.WINDOW_MAX_WIDTH).coerceAtLeast(1)
		val frameHeight = (height - margin * 2).coerceAtMost(XclipsenUiTokens.WINDOW_MAX_HEIGHT).coerceAtLeast(1)
		frameLeft = (width - frameWidth) / 2
		frameTop = (height - frameHeight) / 2
		frameRight = frameLeft + frameWidth
		frameBottom = frameTop + frameHeight
		headerBottom = (frameTop + XclipsenUiTokens.WINDOW_HEADER_HEIGHT).coerceAtMost(frameBottom)
		statusTop = (frameBottom - XclipsenUiTokens.STATUS_BAR_HEIGHT).coerceAtLeast(headerBottom)
		val sidebarWidth = (frameWidth * SIDEBAR_FRACTION).toInt()
			.coerceIn(XclipsenUiTokens.SIDEBAR_MIN_WIDTH, XclipsenUiTokens.SIDEBAR_MAX_WIDTH)
			.coerceAtMost(frameWidth / 2)
		sidebarRight = frameLeft + sidebarWidth
		searchLeft = frameLeft + SIDEBAR_PADDING
		searchRight = (sidebarRight - SIDEBAR_PADDING).coerceAtLeast(searchLeft + 1)
		searchTop = headerBottom + SIDEBAR_PADDING
		searchBottom = searchTop + XclipsenUiTokens.SEARCH_FIELD_HEIGHT
		sidebarListTop = (searchBottom + SIDEBAR_PADDING).coerceAtMost(statusTop)
		sidebarListBottom = (statusTop - XclipsenUiTokens.SPACING_XS).coerceAtLeast(sidebarListTop)
		sidebarScroll = sidebarScroll.coerceIn(0, sidebarMaxScroll)
		viewportLeft = sidebarRight + XclipsenUiTokens.BORDER_WIDTH
		viewportTop = headerBottom
		viewportRight = (frameRight - XclipsenUiTokens.BORDER_WIDTH).coerceAtLeast(viewportLeft)
		viewportBottom = statusTop
		cardLeft = viewportLeft + CONTENT_PADDING
		cardRight = (viewportRight - CONTENT_PADDING - XclipsenUiTokens.SCROLLBAR_WIDTH).coerceAtLeast(cardLeft + 1)
		viewportBounds = XclipsenPickerBounds(viewportLeft, viewportTop, viewportRight, viewportBottom)
		trimSidebarLabels()
	}

	private fun inputInset(height: Int): Int = ((height - font.lineHeight) / 2 + 1).coerceAtLeast(0)

	private fun screenY(contentY: Int): Int = viewportTop + contentY - scroll

	private fun contentY(screenY: Int): Int = screenY - viewportTop + scroll

	private fun inViewport(x: Int, y: Int): Boolean = x in viewportLeft until viewportRight && y in viewportTop until viewportBottom

	private fun inSidebarList(x: Int, y: Int): Boolean = x in frameLeft until sidebarRight && y in sidebarListTop until sidebarListBottom

	private fun sidebarItemTop(index: Int): Int = sidebarListTop + index * XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT - sidebarScroll

	private fun sidebarItemAt(x: Int, y: Int): Int {
		if (!inSidebarList(x, y)) return -1
		val index = (y - sidebarListTop + sidebarScroll) / XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT
		return if (index in sidebarCategories.indices) index else -1
	}

	private fun inSearchField(x: Int, y: Int): Boolean = x in searchLeft until searchRight && y in searchTop until searchBottom

	// endregion

	// region Layout

	private fun rebuildLayout(resetScroll: Boolean = false) {
		val focusKey = focusKey()
		val focusPartBefore = currentTarget().let { if (it >= 0) it % PART_STRIDE else 0 }
		closeDropdown()
		rows.clear()
		val config = workingCopy
		val grouped = query.isNotEmpty() || selectedEntry == ENABLED_ENTRY
		val category = sidebarCategories[selectedEntry]
		var lastCategory: ClickGuiCategory? = null
		var y = XclipsenUiTokens.CARD_GAP
		for (module in modules) {
			if (!module.available(config)) continue
			val included = when {
				query.isNotEmpty() -> module.searchText.contains(query) || module.options.any { optionMatches(it, query) }
				selectedEntry == ENABLED_ENTRY -> module.id in enabledSnapshot
				else -> module.category == category
			}
			if (!included) continue
			if (grouped && module.category != lastCategory) {
				rows += Row(RowKind.HEADING, null, null, module.category.label.uppercase(Locale.ROOT), y, HEADING_HEIGHT, cardLeft, cardRight, false)
				y += HEADING_HEIGHT
				lastCategory = module.category
			}
			y = addCard(module, y) + XclipsenUiTokens.CARD_GAP
		}
		if (rows.isEmpty()) {
			val message = when {
				query.isNotEmpty() -> "No modules match \"${searchField.value.trim()}\"."
				selectedEntry == ENABLED_ENTRY -> "No modules are enabled."
				else -> "No modules in this category."
			}
			rows += Row(RowKind.EMPTY, null, null, message, y, HEADING_HEIGHT, cardLeft, cardRight, false)
			y += HEADING_HEIGHT
		}
		contentHeight = y
		scroll = if (resetScroll) 0 else scroll.coerceIn(0, maxScroll)
		buildFocusTargets()
		restoreFocus(focusKey, focusPartBefore)
		assignInputs()
		refreshAll()
		positionInputs()
	}

	private fun addCard(module: ClickGuiModule, top: Int): Int {
		val expanded = module.expandable && (module.id in expandedModules || module.id in searchExpandedModules)
		val header = Row(RowKind.CARD, module, null, "", top, XclipsenUiTokens.CARD_HEADER_HEIGHT, cardLeft, cardRight, expanded)
		rows += header
		var y = top + XclipsenUiTokens.CARD_HEADER_HEIGHT
		if (expanded) {
			y += XclipsenUiTokens.OPTION_GAP
			for (option in module.options) y = addOption(option, 0, y)
			y += XclipsenUiTokens.CARD_INSET - XclipsenUiTokens.OPTION_GAP
		}
		header.cardBottom = y
		return y
	}

	private fun addOption(option: ClickGuiOption, depth: Int, top: Int): Int {
		val left = cardLeft + XclipsenUiTokens.CARD_INSET + depth * XclipsenUiTokens.OPTION_INDENT
		val right = (cardRight - XclipsenUiTokens.CARD_INSET).coerceAtLeast(left + 1)
		val rowHeight = XclipsenUiTokens.OPTION_ROW_HEIGHT
		val pickerOpen = option in expandedPickers
		val (kind, height, expanded) = when (option) {
			is ClickGuiOption.Toggle -> Triple(RowKind.TOGGLE, rowHeight, false)
			is ClickGuiOption.Slider -> Triple(RowKind.SLIDER, XclipsenUiTokens.OPTION_SLIDER_HEIGHT, false)
			is ClickGuiOption.Choice -> Triple(RowKind.CHOICE, rowHeight, false)
			is ClickGuiOption.Color -> Triple(
				RowKind.COLOR,
				rowHeight + if (pickerOpen) XclipsenUiTokens.OPTION_GAP + XclipsenUiTokens.COLOR_PICKER_INLINE_HEIGHT else 0,
				pickerOpen,
			)
			is ClickGuiOption.Sound -> Triple(RowKind.SOUND, rowHeight + if (pickerOpen) XclipsenSoundPickerRenderer.expandedHeight() else 0, pickerOpen)
			is ClickGuiOption.Text -> Triple(RowKind.TEXT, XclipsenUiTokens.OPTION_TEXT_HEIGHT, false)
			is ClickGuiOption.Button -> Triple(RowKind.BUTTON, rowHeight, false)
			is ClickGuiOption.Group -> Triple(RowKind.GROUP, XclipsenUiTokens.OPTION_GROUP_HEIGHT, isGroupExpanded(option))
			is ClickGuiOption.Select -> Triple(RowKind.SELECT, rowHeight + if (pickerOpen) selectExpandedHeight() else 0, pickerOpen)
			is ClickGuiOption.Custom -> Triple(RowKind.CUSTOM, rowHeight + option.component.height(right - left), false)
		}
		rows += Row(kind, null, option, "", top, height, left, right, expanded)
		var y = top + height + XclipsenUiTokens.OPTION_GAP
		if (option is ClickGuiOption.Group && expanded) {
			for (child in option.children) y = addOption(child, depth + 1, y)
		}
		return y
	}

	private fun isGroupExpanded(group: ClickGuiOption.Group): Boolean =
		(groupExpanded[group] ?: group.expandedByDefault) || group in searchExpandedGroups

	private fun optionMatches(option: ClickGuiOption, query: String): Boolean =
		option.searchLabel.contains(query) || (option is ClickGuiOption.Group && option.children.any { optionMatches(it, query) })

	private fun selectExpandedHeight(): Int =
		PICKER_GAP + XclipsenUiTokens.SEARCH_FIELD_HEIGHT + PICKER_GAP + SELECT_VISIBLE_ROWS * XclipsenUiTokens.LIST_ROW_HEIGHT + PICKER_GAP

	private fun selectSearchTop(rowTop: Int): Int = rowTop + XclipsenUiTokens.OPTION_ROW_HEIGHT + PICKER_GAP
	private fun selectSearchBottom(rowTop: Int): Int = selectSearchTop(rowTop) + XclipsenUiTokens.SEARCH_FIELD_HEIGHT
	private fun selectListTop(rowTop: Int): Int = selectSearchBottom(rowTop) + PICKER_GAP

	private fun soundExpandedTop(rowTop: Int): Int = rowTop + XclipsenUiTokens.OPTION_ROW_HEIGHT

	private fun textInputTop(rowTop: Int): Int = rowTop + TEXT_INPUT_OFFSET
	private fun textInputBottom(row: Row, rowTop: Int): Int = rowTop + row.height - 2

	private fun previewLeft(row: Row): Int = row.right - previewButtonWidth - 2

	/**
	 * Fills [part] with the bounds of a row's focusable/clickable part: left, top (content y), right, bottom (content y).
	 * Drawing, hit testing, focus outlines, and keyboard scrolling all use this, so they always agree.
	 */
	private fun computePart(row: Row, index: Int): Boolean {
		var left = row.left
		var top = row.top
		var right = row.right
		var bottom = row.bottom
		val header = row.top + XclipsenUiTokens.OPTION_ROW_HEIGHT
		when (row.kind) {
			RowKind.CARD -> {
				val module = row.module ?: return false
				val split = module.toggleable && module.expandable
				val chevronLeft = row.right - XclipsenUiTokens.CHEVRON_WIDTH
				when {
					index == 0 && split -> right = chevronLeft
					index == 1 && split -> left = chevronLeft
					index != 0 -> return false
				}
			}
			RowKind.COLOR -> when (index) {
				0 -> bottom = header
				1 -> top = header + XclipsenUiTokens.OPTION_GAP
				else -> return false
			}
			RowKind.SOUND -> {
				val expandedTop = soundExpandedTop(row.top)
				when (index) {
					0 -> {
						right = previewLeft(row) - 2
						bottom = header
					}
					1 -> {
						left = previewLeft(row)
						right = row.right - 2
						top = row.top + 2
						bottom = header - 2
					}
					2 -> {
						top = XclipsenSoundPickerRenderer.searchTop(expandedTop)
						bottom = XclipsenSoundPickerRenderer.searchBottom(expandedTop)
					}
					3 -> {
						top = XclipsenSoundPickerRenderer.listTop(expandedTop)
						bottom = XclipsenSoundPickerRenderer.listBottom(expandedTop)
					}
					4 -> {
						top = XclipsenSoundPickerRenderer.volumeTop(expandedTop)
						bottom = XclipsenSoundPickerRenderer.volumeBottom(expandedTop)
					}
					5 -> {
						top = XclipsenSoundPickerRenderer.pitchTop(expandedTop)
						bottom = XclipsenSoundPickerRenderer.pitchBottom(expandedTop)
					}
					else -> return false
				}
			}
			RowKind.SELECT -> when (index) {
				0 -> bottom = header
				1 -> {
					top = selectSearchTop(row.top)
					bottom = selectSearchBottom(row.top)
				}
				2 -> {
					top = selectListTop(row.top)
					bottom = top + SELECT_VISIBLE_ROWS * XclipsenUiTokens.LIST_ROW_HEIGHT
				}
				else -> return false
			}
			RowKind.HEADING, RowKind.EMPTY -> return false
			else -> if (index != 0) return false
		}
		part[0] = left
		part[1] = top
		part[2] = right
		part[3] = bottom
		return true
	}

	private fun partCount(row: Row): Int = when (row.kind) {
		RowKind.CARD -> {
			val module = row.module
			when {
				module == null -> 0
				module.toggleable && module.expandable -> 2
				module.toggleable || module.expandable -> 1
				else -> 0
			}
		}
		RowKind.COLOR -> if (row.expanded) 2 else 1
		RowKind.SOUND -> if (row.expanded) 6 else 2
		RowKind.SELECT -> if (row.expanded) 3 else 1
		RowKind.HEADING, RowKind.EMPTY -> 0
		else -> 1
	}

	/** The part of [row] under the pointer (content y), or -1. */
	private fun partAt(row: Row, x: Int, y: Int): Int {
		for (index in 0 until partCount(row)) {
			if (computePart(row, index) && x >= part[0] && x < part[2] && y >= part[1] && y < part[3]) return index
		}
		return -1
	}

	/** Binary search over the rows, which are sorted by top. */
	private fun rowAt(contentY: Int): Int {
		var low = 0
		var high = rows.lastIndex
		var found = -1
		while (low <= high) {
			val mid = (low + high) ushr 1
			if (rows[mid].top <= contentY) {
				found = mid
				low = mid + 1
			} else {
				high = mid - 1
			}
		}
		return if (found >= 0 && contentY < rows[found].bottom) found else -1
	}

	// endregion

	// region Values

	private fun refreshAll() {
		for (row in rows) refreshRow(row)
		refreshSidebarCounts()
	}

	/** Recomputes a row's cached value text, state, and trimmed labels; called on config changes, never per frame. */
	private fun refreshRow(row: Row) {
		val config = workingCopy
		val width = row.right - row.left
		when (row.kind) {
			RowKind.HEADING, RowKind.EMPTY -> row.label = trim(row.heading, width - 4)
			RowKind.CARD -> {
				val module = row.module ?: return
				row.on = module.isEnabled(config)
				val textLeft = cardTextLeft(row)
				val textWidth = cardTextRight(row) - textLeft
				row.label = trim(module.label, textWidth)
				val secondary = module.summary?.invoke() ?: module.description
				row.value = trim(secondary, textWidth)
				row.secondaryTrimmed = row.value != secondary || module.summary != null
			}
			RowKind.TOGGLE -> {
				val option = row.option as ClickGuiOption.Toggle
				row.enabled = option.isEnabled(config)
				row.on = option.get(config)
				row.label = trim(option.label, width - XclipsenControlRenderer.SWITCH_WIDTH - LABEL_INSET * 2 - 4)
			}
			RowKind.SLIDER -> {
				val option = row.option as ClickGuiOption.Slider
				row.enabled = option.isEnabled(config)
				val value = option.get(config).coerceIn(option.min, option.max)
				row.value = option.format(value)
				row.valueWidth = font.width(row.value)
				row.progress = XclipsenSliderMath.progress(value, option.min, option.max)
				row.label = trim(option.label, width - row.valueWidth - LABEL_INSET * 2 - 8)
			}
			RowKind.CHOICE -> {
				val option = row.option as ClickGuiOption.Choice
				row.enabled = option.isEnabled(config)
				val index = option.get(config)
				val current = option.currentLabel?.invoke(config) ?: option.display(index.coerceIn(0, option.count - 1))
				setLabelValue(row, option.label, current, row.right - LABEL_INSET)
			}
			RowKind.COLOR -> {
				val option = row.option as ClickGuiOption.Color
				row.enabled = option.isEnabled(config)
				row.rgb = ClientColor.parseRgb(option.get(config)) ?: DEFAULT_COLOR
				row.hue = hueMemory(option).hueFor(row.rgb)
				row.value = ClientColor.formatRgb(row.rgb)
				row.valueWidth = font.width(row.value)
				row.label = trim(option.label, colorSwatchLeft(row) - row.valueWidth - LABEL_INSET * 2 - row.left - 6)
			}
			RowKind.SOUND -> {
				val option = row.option as ClickGuiOption.Sound
				row.enabled = option.isEnabled(config)
				val soundId = SoundCatalog.normalizeSoundId(option.getId(config))
				setLabelValue(row, option.label, SoundCatalog.displayName(soundId), previewLeft(row) - LABEL_INSET)
				val volume = option.getVolume(config).coerceIn(XclipsenSoundPickerRenderer.MIN_VOLUME, XclipsenSoundPickerRenderer.MAX_VOLUME)
				val pitch = option.getPitch(config).coerceIn(XclipsenSoundPickerRenderer.MIN_PITCH, XclipsenSoundPickerRenderer.MAX_PITCH)
				row.volume = twoDecimals(volume)
				row.volumeWidth = font.width(row.volume)
				row.volumeProgress = XclipsenSliderMath.progress(volume, XclipsenSoundPickerRenderer.MIN_VOLUME, XclipsenSoundPickerRenderer.MAX_VOLUME)
				row.pitch = twoDecimals(pitch)
				row.pitchWidth = font.width(row.pitch)
				row.pitchProgress = XclipsenSliderMath.progress(pitch, XclipsenSoundPickerRenderer.MIN_PITCH, XclipsenSoundPickerRenderer.MAX_PITCH)
				row.selectedIndex = if (row.expanded) soundList(option).indexOfFirst { it.id == soundId } else -1
			}
			RowKind.TEXT -> {
				val option = row.option as ClickGuiOption.Text
				row.enabled = option.isEnabled(config)
				row.label = trim(option.label, width - LABEL_INSET * 2)
				row.error = textErrors.containsKey(option)
				row.input?.let { box ->
					box.setEditable(row.enabled)
					if (!row.enabled && box.isFocused) setFocused(null)
				}
			}
			RowKind.BUTTON -> {
				val option = row.option as ClickGuiOption.Button
				row.enabled = option.isEnabled(config)
				row.label = trim(if (armedButton === option) "Confirm ${option.label}" else option.label, width - LABEL_INSET * 2)
				row.valueWidth = font.width(row.label)
			}
			RowKind.GROUP -> row.label = trim(row.option!!.label.uppercase(Locale.ROOT), width - GROUP_LABEL_OFFSET - LABEL_INSET)
			RowKind.SELECT -> {
				val option = row.option as ClickGuiOption.Select
				row.enabled = option.isEnabled(config)
				setLabelValue(row, option.label, option.valueLabel(config), row.right - LABEL_INSET)
				row.selectedIndex = if (row.expanded) selectList(option).indexOfFirst { option.isSelected(config, it.id) } else -1
			}
			RowKind.CUSTOM -> {
				row.enabled = row.option!!.isEnabled(config)
				row.label = trim(row.option.label, width - LABEL_INSET * 2)
			}
		}
	}

	/** Label on the left and value right-aligned at [valueRight], trimming the value first so they never overlap. */
	private fun setLabelValue(row: Row, label: String, value: String, valueRight: Int) {
		val labelLeft = row.left + LABEL_INSET
		row.label = trim(label, valueRight - labelLeft)
		row.value = trim(value, valueRight - labelLeft - font.width(row.label) - 8)
		row.valueWidth = font.width(row.value)
	}

	private fun cardTextLeft(row: Row): Int =
		row.left + LABEL_INSET + if (row.module?.toggleable == true) XclipsenControlRenderer.SWITCH_WIDTH + LABEL_INSET else 0

	private fun cardTextRight(row: Row): Int =
		row.right - if (row.module?.expandable == true) XclipsenUiTokens.CHEVRON_WIDTH else LABEL_INSET

	private fun colorSwatchLeft(row: Row): Int = row.right - LABEL_INSET - COLOR_SWATCH_SIZE

	private fun refreshSidebarCounts() {
		val config = workingCopy
		var total = 0
		val counts = IntArray(sidebarCategories.size)
		for (module in modules) {
			if (!module.toggleable || !module.available(config) || !module.isEnabled(config)) continue
			total++
			counts[module.category.ordinal + 1]++
		}
		counts[ENABLED_ENTRY] = total
		for (index in sidebarCategories.indices) {
			val text = counts[index].toString()
			if (text != sidebarCounts[index]) {
				sidebarCounts[index] = text
				sidebarCountWidths[index] = font.width(text)
			}
		}
		trimSidebarLabels()
	}

	private fun trimSidebarLabels() {
		val available = sidebarRight - frameLeft - SIDEBAR_PADDING * 2 - SIDEBAR_TEXT_INSET * 2
		for (index in sidebarCategories.indices) {
			val label = sidebarCategories[index]?.label ?: ENABLED_LABEL
			sidebarLabels[index] = trim(label, available - sidebarCountWidths[index] - 4)
		}
	}

	private fun updateSubtitle() {
		subtitle = when {
			query.isNotEmpty() -> "Search"
			selectedEntry == ENABLED_ENTRY -> "Enabled modules"
			else -> sidebarCategories[selectedEntry]?.label.orEmpty()
		}
	}

	private fun trim(text: String, maxWidth: Int): String = XclipsenControlRenderer.trimToWidth(font, text, maxWidth)

	private fun hueMemory(option: ClickGuiOption.Color): XclipsenHueMemory = hueMemories.getOrPut(option) { XclipsenHueMemory() }

	private fun soundList(option: ClickGuiOption.Sound): XclipsenSearchListState<SoundEventRegistration> = soundLists.getOrPut(option) {
		XclipsenSearchListState(
			XclipsenSoundPickerRenderer.VISIBLE_ROWS,
			{ SoundCatalog.entries },
			{ it.name },
			{ entry, query -> entry.name.contains(query, ignoreCase = true) || entry.id.contains(query, ignoreCase = true) },
		)
	}

	private fun selectList(option: ClickGuiOption.Select): XclipsenSearchListState<ClickGuiListEntry> = selectLists.getOrPut(option) {
		XclipsenSearchListState(
			SELECT_VISIBLE_ROWS,
			{ option.entries(workingCopy) },
			{ it.label },
			{ entry, query -> entry.label.contains(query, ignoreCase = true) || entry.id.contains(query, ignoreCase = true) },
		)
	}

	// endregion

	// region Inputs

	private fun createBox(hint: String, maxLength: Int): EditBox {
		val box = EditBox(font, 0, 0, 1, 1, Component.empty())
		box.setMaxLength(maxLength)
		box.setHint(Component.literal(hint))
		box.setBordered(false)
		box.setTextShadow(false)
		box.setTextColor(XclipsenUiTokens.TEXT_PRIMARY)
		box.setTextColorUneditable(XclipsenUiTokens.TEXT_DISABLED)
		box.visible = false
		addWidget(box)
		return box
	}

	private fun inputFor(option: ClickGuiOption): EditBox = inputBoxes.getOrPut(option) {
		when (option) {
			is ClickGuiOption.Text -> createBox(option.placeholder, option.maxLength).also { box ->
				box.value = option.get(workingCopy)
				box.setResponder { onTextChanged(option, it) }
			}
			is ClickGuiOption.Sound -> createBox("Search sounds...", SEARCH_MAX_LENGTH).also { box ->
				box.setResponder { value ->
					soundList(option).setQuery(value)
					refreshAll()
				}
			}
			is ClickGuiOption.Select -> createBox("Search...", SEARCH_MAX_LENGTH).also { box ->
				box.setResponder { value ->
					selectList(option).setQuery(value)
					refreshAll()
				}
			}
			else -> error("Option ${option.label} has no input")
		}
	}

	/** Binds edit boxes to the rows that show them; boxes of rows that are gone are hidden and lose focus. */
	private fun assignInputs() {
		for (box in inputBoxes.values) box.visible = false
		for (row in rows) {
			val option = row.option ?: continue
			row.input = when {
				row.kind == RowKind.TEXT -> inputFor(option)
				(row.kind == RowKind.SOUND || row.kind == RowKind.SELECT) && row.expanded -> inputFor(option)
				else -> null
			}
			row.input?.visible = true
		}
		val focusedBox = focused as? EditBox
		if (focusedBox != null && focusedBox !== searchField && !focusedBox.visible) setFocused(null)
	}

	/** Moves the edit boxes with the scrolled rows and hides those outside the viewport; also re-anchors an open dropdown. */
	private fun positionInputs() {
		for (row in rows) {
			val box = row.input ?: continue
			val top: Int
			val bottom: Int
			when (row.kind) {
				RowKind.TEXT -> {
					top = textInputTop(row.top)
					bottom = textInputBottom(row, row.top)
				}
				RowKind.SOUND -> {
					val expandedTop = soundExpandedTop(row.top)
					top = XclipsenSoundPickerRenderer.searchTop(expandedTop)
					bottom = XclipsenSoundPickerRenderer.searchBottom(expandedTop)
				}
				else -> {
					top = selectSearchTop(row.top)
					bottom = selectSearchBottom(row.top)
				}
			}
			val left = inputLeft(row)
			val right = inputRight(row)
			val screenTop = screenY(top)
			val inset = inputInset(bottom - top)
			box.setRectangle((right - left - INPUT_TEXT_INSET * 2).coerceAtLeast(1), (bottom - top - inset).coerceAtLeast(1), left + INPUT_TEXT_INSET, screenTop + inset)
			box.visible = screenTop + (bottom - top) > viewportTop && screenTop < viewportBottom
			if (!box.visible && box.isFocused) setFocused(null)
		}
		if (openDropdown?.isOpen == true) {
			val row = rows.getOrNull(openDropdownRow)
			if (row == null) {
				closeDropdown()
			} else {
				val top = screenY(row.top)
				dropdownAnchor = XclipsenPickerBounds(row.left, top, row.right, top + row.height)
			}
		}
	}

	private fun inputLeft(row: Row): Int = if (row.kind == RowKind.TEXT) row.left + TEXT_INPUT_INSET else row.left

	private fun inputRight(row: Row): Int = if (row.kind == RowKind.TEXT) row.right - TEXT_INPUT_INSET else row.right

	private fun onSearchChanged(value: String) {
		val normalized = value.trim().lowercase(Locale.ROOT)
		if (normalized == query) return
		query = normalized
		searchExpandedModules.clear()
		searchExpandedGroups.clear()
		if (query.isNotEmpty()) {
			for (module in modules) {
				var optionHit = false
				for (option in module.options) if (markSearchMatches(option)) optionHit = true
				if (optionHit) searchExpandedModules += module.id
			}
		}
		updateSubtitle()
		rebuildLayout(resetScroll = true)
	}

	/** Auto-expands groups on the path to a matching option label; returns whether [option] or a child matches. */
	private fun markSearchMatches(option: ClickGuiOption): Boolean {
		var matched = option.searchLabel.contains(query)
		if (option is ClickGuiOption.Group) {
			var childMatched = false
			for (child in option.children) if (markSearchMatches(child)) childMatched = true
			if (childMatched) searchExpandedGroups += option
			matched = matched || childMatched
		}
		return matched
	}

	private fun onTextChanged(option: ClickGuiOption.Text, value: String) {
		if (suppressResponders || !option.isEnabled(workingCopy)) return
		val error = option.apply(workingCopy, value)
		if (error == null) {
			if (textErrors.remove(option) != null && statusOwner === option) clearStatus()
		} else {
			textErrors[option] = error
			setStatus(error, ClickGuiSeverity.ERROR, option)
		}
		refreshAll()
	}

	// endregion

	// region Rendering

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		XclipsenScreenChrome.drawWindow(context, font, frameLeft, frameTop, frameRight, frameBottom, TITLE, subtitle)
		drawSidebar(context, mouseX, mouseY, delta)
		drawContent(context, mouseX, mouseY, delta)
		drawStatusBar(context)
		val dropdown = openDropdown
		if (dropdown != null && dropdown.isOpen) dropdown.draw(context, font, dropdownAnchor, viewportBounds, mouseX, mouseY)
		super.extractRenderState(context, mouseX, mouseY, delta)
		drawHoverTooltip(context, mouseX, mouseY)
	}

	private fun focusVisible(): Boolean = XclipsenControlRenderer.keyboardFocusVisible()

	private fun drawSidebar(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		context.fill(frameLeft + 1, headerBottom, sidebarRight, statusTop, XclipsenUiTokens.SURFACE_SIDEBAR)
		context.fill(sidebarRight, headerBottom, sidebarRight + 1, statusTop, XclipsenUiTokens.BORDER_SUBTLE)
		val target = currentTarget()
		val showFocus = focusVisible()
		XclipsenControlRenderer.drawInputSurface(context, searchLeft, searchTop, searchRight, searchBottom, searchField.isFocused, enabled = true)
		if (showFocus && target == SIDEBAR_SEARCH && !searchField.isFocused) {
			XclipsenControlRenderer.drawFocusOutline(context, searchLeft, searchTop, searchRight, searchBottom)
		}
		searchField.extractRenderState(context, mouseX, mouseY, delta)

		val hovered = if (openDropdown?.isOpen == true) -1 else sidebarItemAt(mouseX, mouseY)
		val itemLeft = frameLeft + SIDEBAR_PADDING
		val itemRight = sidebarRight - SIDEBAR_PADDING
		context.enableScissor(frameLeft, sidebarListTop, sidebarRight, sidebarListBottom)
		for (index in sidebarCategories.indices) {
			val top = sidebarItemTop(index)
			val bottom = top + XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT
			if (bottom <= sidebarListTop || top >= sidebarListBottom) continue
			val selected = query.isEmpty() && index == selectedEntry
			XclipsenScreenChrome.drawRow(context, itemLeft, top, itemRight, bottom, selected, index == hovered)
			if (showFocus && target == sidebarTarget(index)) XclipsenControlRenderer.drawFocusOutline(context, itemLeft, top, itemRight, bottom)
			val textY = top + (XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT - font.lineHeight) / 2 + 1
			val color = if (selected || index == hovered) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY
			context.text(font, sidebarLabels[index] ?: "", itemLeft + SIDEBAR_TEXT_INSET, textY, color, false)
			context.text(font, sidebarCounts[index] ?: "", itemRight - SIDEBAR_TEXT_INSET - sidebarCountWidths[index], textY, XclipsenUiTokens.TEXT_MUTED, false)
		}
		context.disableScissor()
	}

	private fun drawContent(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val pointerActive = openDropdown?.isOpen != true && dragRow < 0 && inViewport(mouseX, mouseY)
		val pointerContentY = contentY(mouseY)
		val hoverRow = if (pointerActive) rowAt(pointerContentY) else -1
		val hoverPart = if (hoverRow >= 0) partAt(rows[hoverRow], mouseX, pointerContentY) else -1
		val target = currentTarget()
		val focusRow = if (target >= 0 && focusVisible()) target / PART_STRIDE else -1
		val focusPart = if (focusRow >= 0) target % PART_STRIDE else -1

		context.enableScissor(viewportLeft, viewportTop, viewportRight, viewportBottom)
		for (row in rows) {
			if (row.kind != RowKind.CARD) continue
			val top = screenY(row.top)
			val bottom = screenY(row.cardBottom)
			if (bottom <= viewportTop || top >= viewportBottom) continue
			context.fill(row.left, top, row.right, bottom, XclipsenUiTokens.SURFACE_CARD)
			context.outline(row.left, top, row.right - row.left, bottom - top, XclipsenUiTokens.BORDER_SUBTLE)
			if (row.module?.toggleable == true && row.on) context.fill(row.left, top, row.left + 2, bottom, XclipsenUiTokens.ACCENT)
		}
		for (index in rows.indices) {
			val row = rows[index]
			val top = screenY(row.top)
			if (top + row.height <= viewportTop || top >= viewportBottom) continue
			drawRow(
				context,
				row,
				top,
				if (index == hoverRow) hoverPart else -1,
				if (index == focusRow) focusPart else -1,
				mouseX,
				mouseY,
				delta,
			)
		}
		context.disableScissor()
		if (maxScroll > 0 && viewportHeight - 4 >= MIN_SCROLLBAR_TRACK) {
			XclipsenScreenChrome.drawScrollbar(
				context,
				viewportRight - XclipsenUiTokens.SCROLLBAR_WIDTH - 2,
				viewportTop + 2,
				viewportBottom - 2,
				scroll,
				maxScroll,
				viewportHeight,
				contentHeight,
			)
		}
	}

	private fun centeredTextY(top: Int, height: Int): Int = top + (height - font.lineHeight) / 2 + 1

	private fun drawRow(context: GuiGraphicsExtractor, row: Row, top: Int, hoverPart: Int, focusPart: Int, mouseX: Int, mouseY: Int, delta: Float) {
		val bottom = top + row.height
		val rowHeight = XclipsenUiTokens.OPTION_ROW_HEIGHT
		when (row.kind) {
			RowKind.HEADING -> context.text(font, row.label, row.left + 2, top + 4, XclipsenUiTokens.TEXT_MUTED, false)
			RowKind.EMPTY -> context.text(font, row.label, row.left + 2, top + 4, XclipsenUiTokens.TEXT_MUTED, false)
			RowKind.CARD -> drawCard(context, row, top, hoverPart, focusPart)
			RowKind.TOGGLE -> {
				val hovered = hoverPart == 0 && row.enabled
				XclipsenControlRenderer.drawRowSurface(context, row.left, top, row.right, bottom, hovered, row.enabled, focused = focusPart == 0)
				context.text(font, row.label, row.left + LABEL_INSET, centeredTextY(top, row.height), XclipsenControlRenderer.textColor(hovered, row.enabled), false)
				XclipsenControlRenderer.drawSwitch(
					context,
					row.right - XclipsenControlRenderer.SWITCH_WIDTH - LABEL_INSET,
					top + (row.height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2,
					row.on,
					row.enabled,
				)
			}
			RowKind.SLIDER -> XclipsenSliderMath.draw(
				context, font, row.left, top, row.right, bottom, row.label, row.value, row.valueWidth, row.progress,
				hoverPart == 0 && row.enabled, row.enabled, focusPart == 0,
			)
			RowKind.CHOICE -> {
				val hovered = hoverPart == 0 && row.enabled
				val open = openDropdown?.isOpen == true && rows.getOrNull(openDropdownRow) === row
				drawLabelValueRow(context, row, top, bottom, row.right - LABEL_INSET, hovered, open, focusPart == 0)
			}
			RowKind.COLOR -> {
				val hovered = hoverPart == 0 && row.enabled
				XclipsenControlRenderer.drawRowSurface(context, row.left, top, row.right, top + rowHeight, hovered, row.enabled, selected = row.expanded, focused = focusPart == 0)
				val textY = centeredTextY(top, rowHeight)
				context.text(font, row.label, row.left + LABEL_INSET, textY, XclipsenControlRenderer.textColor(hovered, row.enabled, row.expanded), false)
				val swatchLeft = colorSwatchLeft(row)
				context.text(font, row.value, swatchLeft - 6 - row.valueWidth, textY, if (row.enabled) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_DISABLED, false)
				XclipsenControlRenderer.drawSwatch(context, swatchLeft, top + (rowHeight - COLOR_SWATCH_SIZE) / 2, COLOR_SWATCH_SIZE, row.rgb)
				if (row.expanded) {
					val pickerTop = top + rowHeight + XclipsenUiTokens.OPTION_GAP
					XclipsenColorPickerRenderer.drawInline(context, row.left, pickerTop, row.right, bottom, row.rgb, row.hue, row.enabled)
					if (focusPart == 1) XclipsenControlRenderer.drawFocusOutline(context, row.left, pickerTop, row.right, bottom)
				}
			}
			RowKind.SOUND -> drawSound(context, row, top, hoverPart, focusPart, mouseX, mouseY, delta)
			RowKind.TEXT -> {
				val box = row.input
				val hovered = hoverPart == 0 && row.enabled
				XclipsenControlRenderer.drawRowSurface(context, row.left, top, row.right, bottom, hovered, row.enabled, focused = focusPart == 0 && box?.isFocused != true)
				context.text(font, row.label, row.left + LABEL_INSET, top + 3, XclipsenControlRenderer.textColor(hovered, row.enabled), false)
				XclipsenControlRenderer.drawInputSurface(
					context,
					inputLeft(row),
					textInputTop(top),
					inputRight(row),
					textInputBottom(row, top),
					box?.isFocused == true,
					row.enabled,
					row.error,
				)
				box?.extractRenderState(context, mouseX, mouseY, delta)
			}
			RowKind.BUTTON -> {
				val option = row.option as ClickGuiOption.Button
				val hovered = hoverPart == 0 && row.enabled
				val armed = armedButton === option
				XclipsenControlRenderer.drawRowSurface(
					context, row.left, top, row.right, bottom, hovered, row.enabled,
					focused = focusPart == 0, base = XclipsenUiTokens.SURFACE_PRIMARY,
				)
				val color = if (armed && option.danger && row.enabled) XclipsenUiTokens.TEXT_ERROR else XclipsenControlRenderer.textColor(hovered, row.enabled, armed)
				context.text(font, row.label, (row.left + row.right - row.valueWidth) / 2, centeredTextY(top, row.height), color, false)
			}
			RowKind.GROUP -> {
				val hovered = hoverPart == 0
				if (hovered) context.fill(row.left, top, row.right, bottom, XclipsenUiTokens.SURFACE_HOVER)
				if (focusPart == 0) XclipsenControlRenderer.drawFocusOutline(context, row.left, top, row.right, bottom)
				val color = if (hovered) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_MUTED
				val textY = centeredTextY(top, row.height)
				context.text(font, if (row.expanded) EXPANDED_MARK else COLLAPSED_MARK, row.left + LABEL_INSET, textY, color, false)
				context.text(font, row.label, row.left + GROUP_LABEL_OFFSET, textY, color, false)
			}
			RowKind.SELECT -> {
				val hovered = hoverPart == 0 && row.enabled
				drawLabelValueRow(context, row, top, top + rowHeight, row.right - LABEL_INSET, hovered, row.expanded, focusPart == 0)
				if (row.expanded) {
					val option = row.option as ClickGuiOption.Select
					val box = row.input
					val searchTop = screenY(selectSearchTop(row.top))
					XclipsenControlRenderer.drawInputSurface(context, row.left, searchTop, row.right, searchTop + XclipsenUiTokens.SEARCH_FIELD_HEIGHT, box?.isFocused == true, row.enabled)
					if (focusPart == 1 && box?.isFocused != true) {
						XclipsenControlRenderer.drawFocusOutline(context, row.left, searchTop, row.right, searchTop + XclipsenUiTokens.SEARCH_FIELD_HEIGHT)
					}
					box?.extractRenderState(context, mouseX, mouseY, delta)
					val listTop = screenY(selectListTop(row.top))
					XclipsenSearchListRenderer.draw(
						context, font, row.left, listTop, row.right, selectList(option), SELECT_VISIBLE_ROWS, row.selectedIndex,
						if (hoverPart == 2) XclipsenSearchListRenderer.slotAt(mouseX, mouseY, row.left, listTop, row.right, SELECT_VISIBLE_ROWS) else -1,
						focusPart == 2 || box?.isFocused == true,
						row.enabled,
					)
				}
			}
			RowKind.CUSTOM -> {
				val option = row.option as ClickGuiOption.Custom
				val hovered = hoverPart == 0 && row.enabled
				XclipsenControlRenderer.drawRowSurface(context, row.left, top, row.right, bottom, hovered, row.enabled, focused = focusPart == 0)
				context.text(font, row.label, row.left + LABEL_INSET, top + 5, XclipsenControlRenderer.textColor(hovered, row.enabled), false)
				option.component.draw(context, font, row.left, top + rowHeight, row.right, mouseX, mouseY, workingCopy, row.enabled, focusPart == 0)
			}
		}
	}

	private fun drawLabelValueRow(context: GuiGraphicsExtractor, row: Row, top: Int, bottom: Int, valueRight: Int, hovered: Boolean, selected: Boolean, focused: Boolean) {
		XclipsenControlRenderer.drawRowSurface(context, row.left, top, row.right, bottom, hovered, row.enabled, selected = selected, focused = focused)
		val textY = centeredTextY(top, bottom - top)
		context.text(font, row.label, row.left + LABEL_INSET, textY, XclipsenControlRenderer.textColor(hovered, row.enabled, selected), false)
		context.text(font, row.value, valueRight - row.valueWidth, textY, if (row.enabled) XclipsenUiTokens.TEXT_MUTED else XclipsenUiTokens.TEXT_DISABLED, false)
	}

	private fun drawCard(context: GuiGraphicsExtractor, row: Row, top: Int, hoverPart: Int, focusPart: Int) {
		val module = row.module ?: return
		val bottom = top + row.height
		val split = module.toggleable && module.expandable
		val chevronLeft = row.right - XclipsenUiTokens.CHEVRON_WIDTH
		if (hoverPart == 0) {
			context.fill(row.left, top, if (split) chevronLeft else row.right, bottom, XclipsenUiTokens.SURFACE_HOVER)
		} else if (hoverPart == 1) {
			context.fill(chevronLeft, top, row.right, bottom, XclipsenUiTokens.SURFACE_HOVER)
		}
		if (focusPart >= 0 && computePart(row, focusPart)) {
			XclipsenControlRenderer.drawFocusOutline(context, part[0], screenY(part[1]), part[2], screenY(part[3]))
		}
		if (module.toggleable) {
			XclipsenControlRenderer.drawSwitch(context, row.left + LABEL_INSET, top + CARD_LABEL_Y + 1, row.on, enabled = true)
		}
		val textLeft = cardTextLeft(row)
		val labelColor = if (!module.toggleable || row.on || hoverPart == 0) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY
		context.text(font, row.label, textLeft, top + CARD_LABEL_Y, labelColor, false)
		context.text(font, row.value, textLeft, top + CARD_DESCRIPTION_Y, XclipsenUiTokens.TEXT_MUTED, false)
		if (module.expandable) {
			val chevronHovered = hoverPart == (if (split) 1 else 0)
			val mark = if (row.expanded) EXPANDED_MARK else COLLAPSED_MARK
			val markWidth = if (row.expanded) expandedMarkWidth else collapsedMarkWidth
			context.text(
				font,
				mark,
				chevronLeft + (XclipsenUiTokens.CHEVRON_WIDTH - markWidth) / 2,
				centeredTextY(top, row.height),
				if (chevronHovered || row.expanded) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_MUTED,
				false,
			)
		}
	}

	private fun drawSound(context: GuiGraphicsExtractor, row: Row, top: Int, hoverPart: Int, focusPart: Int, mouseX: Int, mouseY: Int, delta: Float) {
		val option = row.option as ClickGuiOption.Sound
		val rowHeight = XclipsenUiTokens.OPTION_ROW_HEIGHT
		val headerHovered = hoverPart == 0 && row.enabled
		drawLabelValueRow(context, row, top, top + rowHeight, previewLeft(row) - LABEL_INSET, headerHovered, row.expanded, focusPart == 0)
		val previewLeft = previewLeft(row)
		val previewHovered = hoverPart == 1 && row.enabled
		XclipsenControlRenderer.drawRowSurface(
			context, previewLeft, top + 2, row.right - 2, top + rowHeight - 2, previewHovered, row.enabled,
			focused = focusPart == 1, base = XclipsenUiTokens.SURFACE_PRIMARY,
		)
		context.text(
			font,
			XclipsenSoundPickerRenderer.PREVIEW_LABEL,
			previewLeft + PREVIEW_PADDING - 1,
			centeredTextY(top, rowHeight),
			XclipsenControlRenderer.textColor(previewHovered, row.enabled),
			false,
		)
		if (!row.expanded) return
		val expandedTop = top + rowHeight
		val box = row.input
		val searchTop = XclipsenSoundPickerRenderer.searchTop(expandedTop)
		val searchBottom = XclipsenSoundPickerRenderer.searchBottom(expandedTop)
		XclipsenControlRenderer.drawInputSurface(context, row.left, searchTop, row.right, searchBottom, box?.isFocused == true, row.enabled)
		if (focusPart == 2 && box?.isFocused != true) XclipsenControlRenderer.drawFocusOutline(context, row.left, searchTop, row.right, searchBottom)
		box?.extractRenderState(context, mouseX, mouseY, delta)
		val listTop = XclipsenSoundPickerRenderer.listTop(expandedTop)
		XclipsenSearchListRenderer.draw(
			context, font, row.left, listTop, row.right, soundList(option), XclipsenSoundPickerRenderer.VISIBLE_ROWS, row.selectedIndex,
			if (hoverPart == 3) XclipsenSearchListRenderer.slotAt(mouseX, mouseY, row.left, listTop, row.right, XclipsenSoundPickerRenderer.VISIBLE_ROWS) else -1,
			focusPart == 3 || box?.isFocused == true,
			row.enabled,
		)
		XclipsenSliderMath.draw(
			context, font, row.left, XclipsenSoundPickerRenderer.volumeTop(expandedTop), row.right, XclipsenSoundPickerRenderer.volumeBottom(expandedTop),
			VOLUME_LABEL, row.volume, row.volumeWidth, row.volumeProgress, hoverPart == 4 && row.enabled, row.enabled, focusPart == 4,
		)
		XclipsenSliderMath.draw(
			context, font, row.left, XclipsenSoundPickerRenderer.pitchTop(expandedTop), row.right, XclipsenSoundPickerRenderer.pitchBottom(expandedTop),
			PITCH_LABEL, row.pitch, row.pitchWidth, row.pitchProgress, hoverPart == 5 && row.enabled, row.enabled, focusPart == 5,
		)
	}

	private fun drawStatusBar(context: GuiGraphicsExtractor) {
		XclipsenScreenChrome.drawFooterDivider(context, frameLeft, frameRight, statusTop)
		val textY = statusTop + (XclipsenUiTokens.STATUS_BAR_HEIGHT - font.lineHeight) / 2 + 1
		val color = when {
			statusText.isEmpty() -> XclipsenUiTokens.TEXT_DISABLED
			statusSeverity == ClickGuiSeverity.ERROR -> XclipsenUiTokens.TEXT_ERROR
			statusSeverity == ClickGuiSeverity.SUCCESS -> XclipsenUiTokens.TEXT_SUCCESS
			else -> XclipsenUiTokens.TEXT_PRIMARY
		}
		if (statusText.isNotEmpty()) context.fill(frameLeft + 4, statusTop + 4, frameLeft + 6, frameBottom - 4, color)
		context.text(font, statusTrimmed, frameLeft + STATUS_TEXT_INSET, textY, color, false)
	}

	private fun drawHoverTooltip(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		if (openDropdown?.isOpen == true || dragRow >= 0 || !inViewport(mouseX, mouseY)) return
		val index = rowAt(contentY(mouseY))
		val row = rows.getOrNull(index) ?: return
		val module = row.module
		if (row.kind != RowKind.CARD || module == null || !row.secondaryTrimmed) return
		if (mouseX < cardTextLeft(row) || mouseX >= cardTextRight(row)) return
		val lines = tooltipLines.getOrPut(module.id) { font.split(Component.literal(module.description), TOOLTIP_WIDTH) }
		context.setTooltipForNextFrame(font, lines, mouseX, mouseY)
	}

	// endregion

	// region Mouse

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val button = click.button()
		if (button < 0) return false
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		val dropdown = openDropdown
		if (dropdown != null && dropdown.isOpen && dropdown.mouseClicked(mouseX, mouseY, dropdownAnchor, viewportBounds)) {
			if (!dropdown.isOpen) closeDropdown()
			return true
		}
		val armed = armedButton
		armedButton = null
		setFocused(null)
		val handled = when {
			inSearchField(mouseX, mouseY) -> {
				focusTarget(SIDEBAR_SEARCH)
				searchField.mouseClicked(click, doubled)
				true
			}
			sidebarItemAt(mouseX, mouseY) >= 0 -> {
				val index = sidebarItemAt(mouseX, mouseY)
				focusTarget(sidebarTarget(index))
				selectSidebarEntry(index)
				true
			}
			inViewport(mouseX, mouseY) -> clickContent(click, doubled, mouseX, mouseY, button, armed)
			else -> false
		}
		if (armed != null && armedButton !== armed) refreshAll()
		return handled
	}

	private fun clickContent(click: MouseButtonEvent, doubled: Boolean, mouseX: Int, mouseY: Int, button: Int, armed: ClickGuiOption.Button?): Boolean {
		val y = contentY(mouseY)
		val index = rowAt(y)
		val row = rows.getOrNull(index) ?: return true
		val partIndex = partAt(row, mouseX, y)
		if (partIndex < 0) return true
		focusTarget(index * PART_STRIDE + partIndex)
		if (button == RIGHT_MOUSE_BUTTON) {
			when {
				row.kind == RowKind.CARD && row.module?.expandable == true -> toggleExpanded(row.module)
				row.kind == RowKind.CHOICE && row.enabled && !(row.option as ClickGuiOption.Choice).dropdown -> cycleChoice(row.option, -1)
			}
			return true
		}
		if (button != LEFT_MOUSE_BUTTON) return true
		if (row.kind != RowKind.CARD && row.kind != RowKind.GROUP && !row.enabled) return true
		when (row.kind) {
			RowKind.SLIDER -> startDrag(index, partIndex, mouseX, y)
			RowKind.COLOR -> if (partIndex == 1) startDrag(index, partIndex, mouseX, y) else activate(index, partIndex, armed)
			RowKind.SOUND -> when (partIndex) {
				2 -> focusInput(row, click, doubled)
				3 -> {
					val slot = (y - XclipsenSoundPickerRenderer.listTop(soundExpandedTop(row.top))) / XclipsenUiTokens.LIST_ROW_HEIGHT
					val list = soundList(row.option as ClickGuiOption.Sound)
					selectSound(row.option, list.scroll + slot)
				}
				4, 5 -> startDrag(index, partIndex, mouseX, y)
				else -> activate(index, partIndex, armed)
			}
			RowKind.SELECT -> when (partIndex) {
				1 -> focusInput(row, click, doubled)
				2 -> {
					val slot = (y - selectListTop(row.top)) / XclipsenUiTokens.LIST_ROW_HEIGHT
					selectEntry(row.option as ClickGuiOption.Select, selectList(row.option).scroll + slot)
				}
				else -> activate(index, partIndex, armed)
			}
			RowKind.TEXT -> focusInput(row, click, doubled)
			RowKind.CUSTOM -> {
				val option = row.option as ClickGuiOption.Custom
				if (option.component.mouseClicked(mouseX, y, row.left, row.top + XclipsenUiTokens.OPTION_ROW_HEIGHT, row.right, workingCopy)) onConfigChanged()
			}
			else -> activate(index, partIndex, armed)
		}
		return true
	}

	private fun focusInput(row: Row, click: MouseButtonEvent, doubled: Boolean) {
		val box = row.input ?: return
		if (!row.enabled) return
		setFocused(box)
		box.mouseClicked(click, doubled)
	}

	private fun startDrag(index: Int, partIndex: Int, mouseX: Int, contentY: Int) {
		val row = rows[index]
		dragRow = index
		dragPart = partIndex
		dragColorTarget = XclipsenColorPickerRenderer.INLINE_NONE
		if (row.kind == RowKind.COLOR) {
			val pickerTop = row.top + XclipsenUiTokens.OPTION_ROW_HEIGHT + XclipsenUiTokens.OPTION_GAP
			dragColorTarget = XclipsenColorPickerRenderer.inlineTargetAt(mouseX, contentY, row.left, pickerTop, row.right, row.bottom)
			if (dragColorTarget == XclipsenColorPickerRenderer.INLINE_NONE) {
				dragRow = -1
				return
			}
		}
		applyDrag(mouseX, contentY)
	}

	/** Writes the dragged value straight into the working copy and refreshes only the dragged row. */
	private fun applyDrag(mouseX: Int, contentY: Int) {
		val row = rows.getOrNull(dragRow) ?: return
		val config = workingCopy
		when (val option = row.option) {
			is ClickGuiOption.Slider -> option.set(config, XclipsenSliderMath.valueAt(mouseX, row.left, row.right, option.min, option.max, option.step))
			is ClickGuiOption.Sound -> if (dragPart == 4) {
				option.setVolume(
					config,
					XclipsenSliderMath.valueAt(mouseX, row.left, row.right, XclipsenSoundPickerRenderer.MIN_VOLUME, XclipsenSoundPickerRenderer.MAX_VOLUME, XclipsenSoundPickerRenderer.VALUE_STEP),
				)
			} else {
				option.setPitch(
					config,
					XclipsenSliderMath.valueAt(mouseX, row.left, row.right, XclipsenSoundPickerRenderer.MIN_PITCH, XclipsenSoundPickerRenderer.MAX_PITCH, XclipsenSoundPickerRenderer.VALUE_STEP),
				)
			}
			is ClickGuiOption.Color -> {
				val pickerTop = row.top + XclipsenUiTokens.OPTION_ROW_HEIGHT + XclipsenUiTokens.OPTION_GAP
				val rgb = XclipsenColorPickerRenderer.inlineColorAt(dragColorTarget, row.rgb, hueMemory(option), mouseX, contentY, row.left, pickerTop, row.right, row.bottom)
				option.set(config, ClientColor.formatRgb(rgb))
			}
			else -> return
		}
		refreshRow(row)
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (click.button() < 0) return false
		if (dragRow >= 0) {
			applyDrag(click.x().toInt(), contentY(click.y().toInt()))
			return true
		}
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		if (dragRow >= 0) {
			dragRow = -1
			refreshAll()
		}
		if (click.button() < 0) return false
		return super.mouseReleased(click)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		val dropdown = openDropdown
		if (dropdown != null && dropdown.isOpen) {
			if (dropdown.mouseScrolled(x, y, verticalAmount, dropdownAnchor, viewportBounds)) return true
		}
		val pixels = (verticalAmount * XclipsenUiTokens.SCROLL_STEP).toInt()
		if (inSidebarList(x, y)) {
			sidebarScroll = (sidebarScroll - pixels).coerceIn(0, sidebarMaxScroll)
			return true
		}
		if (!inViewport(x, y)) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		val contentY = contentY(y)
		val row = rows.getOrNull(rowAt(contentY))
		if (row != null && row.expanded) {
			val listPart = when (row.kind) {
				RowKind.SOUND -> 3
				RowKind.SELECT -> 2
				else -> -1
			}
			if (listPart >= 0 && partAt(row, x, contentY) == listPart) {
				val rowsDelta = if (verticalAmount > 0.0) -1 else 1
				when (val option = row.option) {
					is ClickGuiOption.Sound -> soundList(option).scrollBy(rowsDelta)
					is ClickGuiOption.Select -> selectList(option).scrollBy(rowsDelta)
					else -> Unit
				}
				return true
			}
		}
		scrollTo(scroll - pixels)
		return true
	}

	private fun scrollTo(value: Int) {
		val next = value.coerceIn(0, maxScroll)
		if (next == scroll) return
		scroll = next
		positionInputs()
	}

	// endregion

	// region Keyboard and focus

	override fun keyPressed(input: KeyEvent): Boolean {
		val key = input.key()
		val dropdown = openDropdown
		if (dropdown != null && dropdown.isOpen) {
			val handled = dropdown.keyPressed(input)
			if (!dropdown.isOpen) closeDropdown()
			if (handled) return true
		}
		if (key == GLFW.GLFW_KEY_ESCAPE) {
			handleEscape()
			return true
		}
		if (key == GLFW.GLFW_KEY_TAB) {
			moveFocus(if (input.hasShiftDown()) -1 else 1)
			return true
		}
		val box = focused as? EditBox
		if (box != null) return handleBoxKey(box, input)
		val target = currentTarget()
		if (target == NO_TARGET) return false
		val armed = armedButton
		return when (key) {
			GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
				armedButton = null
				activateTarget(target, armed)
				if (armed != null && armedButton !== armed) refreshAll()
				true
			}
			GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_DOWN -> adjustTarget(target, key, input.hasShiftDown())
			else -> false
		}
	}

	override fun charTyped(event: CharacterEvent): Boolean {
		// Typing while no input is focused starts a module search; Space stays the activation key.
		if (focused == null && event.isAllowedChatCharacter && event.codepoint() != ' '.code) focusTarget(SIDEBAR_SEARCH)
		return super.charTyped(event)
	}

	private fun handleBoxKey(box: EditBox, input: KeyEvent): Boolean {
		val key = input.key()
		val pickerRow = rows.firstOrNull { it.input === box && it.kind != RowKind.TEXT }
		when {
			key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER -> {
				when (val option = pickerRow?.option) {
					is ClickGuiOption.Sound -> selectSound(option, soundList(option).highlight)
					is ClickGuiOption.Select -> selectEntry(option, selectList(option).highlight)
					else -> setFocused(null)
				}
				return true
			}
			pickerRow != null && (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) -> {
				val delta = if (key == GLFW.GLFW_KEY_UP) -1 else 1
				when (val option = pickerRow.option) {
					is ClickGuiOption.Sound -> soundList(option).moveHighlight(delta)
					is ClickGuiOption.Select -> selectList(option).moveHighlight(delta)
					else -> Unit
				}
				return true
			}
		}
		box.keyPressed(input)
		return true
	}

	private fun handleEscape() {
		when {
			focused is EditBox -> setFocused(null)
			expandedPickers.isNotEmpty() -> {
				expandedPickers.clear()
				rebuildLayout()
			}
			else -> onClose()
		}
	}

	private fun currentTarget(): Int = if (focusIndex in 0 until focusCount) focusTargets[focusIndex] else NO_TARGET

	private fun sidebarTarget(index: Int): Int = SIDEBAR_SEARCH - 1 - index

	private fun buildFocusTargets() {
		focusCount = 0
		addFocusTarget(SIDEBAR_SEARCH)
		for (index in sidebarCategories.indices) addFocusTarget(sidebarTarget(index))
		for (index in rows.indices) {
			for (partIndex in 0 until partCount(rows[index])) addFocusTarget(index * PART_STRIDE + partIndex)
		}
	}

	private fun addFocusTarget(target: Int) {
		if (focusCount == focusTargets.size) focusTargets = focusTargets.copyOf(focusTargets.size * 2)
		focusTargets[focusCount++] = target
	}

	/** The object behind the focused target, so focus survives layout rebuilds that shift row indices. */
	private fun focusKey(): Any? {
		val target = currentTarget()
		if (target == NO_TARGET) return null
		if (target < 0) return target
		val row = rows.getOrNull(target / PART_STRIDE) ?: return null
		return row.option ?: row.module
	}

	private fun restoreFocus(key: Any?, partIndex: Int) {
		focusIndex = -1
		if (key == null) return
		val target = if (key is Int) {
			key
		} else {
			val rowIndex = rows.indexOfFirst { (it.option ?: it.module) === key }
			if (rowIndex < 0) return
			rowIndex * PART_STRIDE + partIndex.coerceIn(0, (partCount(rows[rowIndex]) - 1).coerceAtLeast(0))
		}
		for (index in 0 until focusCount) {
			if (focusTargets[index] == target) {
				focusIndex = index
				return
			}
		}
	}

	private fun focusTarget(target: Int) {
		for (index in 0 until focusCount) {
			if (focusTargets[index] == target) {
				focusIndex = index
				applyInputFocus(target)
				return
			}
		}
	}

	private fun isTargetEnabled(target: Int): Boolean {
		if (target < 0) return true
		val row = rows.getOrNull(target / PART_STRIDE) ?: return false
		return row.kind == RowKind.CARD || row.kind == RowKind.GROUP || row.enabled
	}

	private fun moveFocus(direction: Int) {
		closeDropdown()
		if (focusCount == 0) return
		var index = focusIndex
		repeat(focusCount) {
			index = when {
				index < 0 -> if (direction > 0) 0 else focusCount - 1
				else -> (index + direction + focusCount) % focusCount
			}
			if (isTargetEnabled(focusTargets[index])) {
				focusIndex = index
				applyInputFocus(focusTargets[index])
				ensureTargetVisible(focusTargets[index])
				return
			}
		}
	}

	/** Gives keyboard input to the edit box behind [target], or takes it away from any box. */
	private fun applyInputFocus(target: Int) {
		val box = when {
			target == SIDEBAR_SEARCH -> searchField
			target >= 0 -> {
				val row = rows.getOrNull(target / PART_STRIDE)
				val partIndex = target % PART_STRIDE
				when {
					row == null || !row.enabled -> null
					row.kind == RowKind.TEXT -> row.input
					row.kind == RowKind.SOUND && partIndex == 2 -> row.input
					row.kind == RowKind.SELECT && partIndex == 1 -> row.input
					else -> null
				}
			}
			else -> null
		}
		setFocused(box)
	}

	private fun ensureTargetVisible(target: Int) {
		if (target < SIDEBAR_SEARCH) {
			val index = SIDEBAR_SEARCH - 1 - target
			val top = sidebarListTop + index * XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT
			val bottom = top + XclipsenUiTokens.SIDEBAR_ITEM_HEIGHT
			sidebarScroll = when {
				top - sidebarScroll < sidebarListTop -> top - sidebarListTop
				bottom - sidebarScroll > sidebarListBottom -> bottom - sidebarListBottom
				else -> sidebarScroll
			}.coerceIn(0, sidebarMaxScroll)
			return
		}
		if (target < 0) return
		val row = rows.getOrNull(target / PART_STRIDE) ?: return
		if (!computePart(row, target % PART_STRIDE)) return
		val top = part[1]
		val bottom = part[3]
		when {
			top < scroll -> scrollTo(top - XclipsenUiTokens.CARD_GAP)
			bottom > scroll + viewportHeight -> scrollTo(bottom - viewportHeight + XclipsenUiTokens.CARD_GAP)
		}
	}

	private fun activateTarget(target: Int, armed: ClickGuiOption.Button?) {
		when {
			target == SIDEBAR_SEARCH -> setFocused(searchField)
			target < 0 -> selectSidebarEntry(SIDEBAR_SEARCH - 1 - target)
			else -> {
				val index = target / PART_STRIDE
				val partIndex = target % PART_STRIDE
				val row = rows.getOrNull(index) ?: return
				if (row.kind == RowKind.CUSTOM) {
					if (row.enabled && (row.option as ClickGuiOption.Custom).component.keyPressed(GLFW.GLFW_KEY_ENTER, workingCopy)) onConfigChanged()
					return
				}
				activate(index, partIndex, armed)
			}
		}
	}

	/** The pointer-independent action of a row part, shared by clicks and Enter/Space. */
	private fun activate(index: Int, partIndex: Int, armed: ClickGuiOption.Button?) {
		val row = rows.getOrNull(index) ?: return
		if (row.kind != RowKind.CARD && row.kind != RowKind.GROUP && !row.enabled) return
		val config = workingCopy
		when (val option = row.option) {
			null -> {
				val module = row.module ?: return
				if (module.toggleable && partIndex == 0) toggleModule(module) else if (module.expandable) toggleExpanded(module)
			}
			is ClickGuiOption.Toggle -> {
				option.set(config, !option.get(config))
				onConfigChanged()
			}
			is ClickGuiOption.Choice -> if (option.dropdown) toggleDropdown(index, option) else cycleChoice(option, 1)
			is ClickGuiOption.Color -> if (partIndex == 0) togglePicker(option)
			is ClickGuiOption.Sound -> when (partIndex) {
				0 -> togglePicker(option)
				1 -> previewSound(option)
				2 -> applyInputFocus(index * PART_STRIDE + partIndex)
				3 -> selectSound(option, soundList(option).highlight)
			}
			is ClickGuiOption.Text -> applyInputFocus(index * PART_STRIDE)
			is ClickGuiOption.Button -> pressButton(option, armed)
			is ClickGuiOption.Group -> toggleGroup(option)
			is ClickGuiOption.Select -> when (partIndex) {
				0 -> openSelect(option)
				1 -> applyInputFocus(index * PART_STRIDE + partIndex)
				2 -> selectEntry(option, selectList(option).highlight)
			}
			is ClickGuiOption.Slider, is ClickGuiOption.Custom -> Unit
		}
	}

	private fun adjustTarget(target: Int, key: Int, shift: Boolean): Boolean {
		val horizontal = if (key == GLFW.GLFW_KEY_LEFT) -1 else if (key == GLFW.GLFW_KEY_RIGHT) 1 else 0
		val vertical = if (key == GLFW.GLFW_KEY_UP) -1 else if (key == GLFW.GLFW_KEY_DOWN) 1 else 0
		if (target < SIDEBAR_SEARCH) {
			// Up and Down move between sidebar entries; Enter or Space selects the focused one.
			if (vertical == 0) return false
			val index = (SIDEBAR_SEARCH - 1 - target + vertical).coerceIn(0, sidebarCategories.lastIndex)
			focusTarget(sidebarTarget(index))
			ensureTargetVisible(sidebarTarget(index))
			return true
		}
		if (target < 0) return false
		val row = rows.getOrNull(target / PART_STRIDE) ?: return false
		val partIndex = target % PART_STRIDE
		if (row.kind == RowKind.CARD || row.kind == RowKind.GROUP) {
			if (horizontal == 0) return false
			val expand = horizontal > 0
			if (row.expanded != expand) {
				when (val option = row.option) {
					is ClickGuiOption.Group -> toggleGroup(option)
					else -> row.module?.takeIf { it.expandable }?.let(::toggleExpanded)
				}
			}
			return true
		}
		if (!row.enabled) return false
		val config = workingCopy
		when (val option = row.option) {
			is ClickGuiOption.Slider -> {
				if (horizontal == 0) return false
				option.set(config, XclipsenSliderMath.stepped(option.get(config) + horizontal * option.step, option.min, option.max, option.step))
				onConfigChanged()
			}
			is ClickGuiOption.Choice -> {
				if (horizontal == 0) return false
				cycleChoice(option, horizontal)
			}
			is ClickGuiOption.Color -> {
				if (partIndex != 1) return false
				val memory = hueMemory(option)
				val rgb = when {
					horizontal != 0 && shift -> XclipsenColorPickerRenderer.adjusted(row.rgb, memory, 0f, horizontal * COLOR_KEY_STEP, 0f)
					horizontal != 0 -> XclipsenColorPickerRenderer.adjusted(row.rgb, memory, horizontal * HUE_KEY_STEP, 0f, 0f)
					else -> XclipsenColorPickerRenderer.adjusted(row.rgb, memory, 0f, 0f, -vertical * COLOR_KEY_STEP)
				}
				option.set(config, ClientColor.formatRgb(rgb))
				onConfigChanged()
			}
			is ClickGuiOption.Sound -> when (partIndex) {
				3 -> {
					if (vertical == 0) return false
					soundList(option).moveHighlight(vertical)
				}
				4 -> {
					if (horizontal == 0) return false
					option.setVolume(config, XclipsenSoundPickerRenderer.steppedVolume(option.getVolume(config) + horizontal * XclipsenSoundPickerRenderer.VALUE_STEP))
					onConfigChanged()
				}
				5 -> {
					if (horizontal == 0) return false
					option.setPitch(config, XclipsenSoundPickerRenderer.steppedPitch(option.getPitch(config) + horizontal * XclipsenSoundPickerRenderer.VALUE_STEP))
					onConfigChanged()
				}
				else -> return false
			}
			is ClickGuiOption.Select -> {
				if (partIndex != 2 || vertical == 0) return false
				selectList(option).moveHighlight(vertical)
			}
			is ClickGuiOption.Custom -> {
				if (!option.component.keyPressed(key, config)) return false
				onConfigChanged()
			}
			else -> return false
		}
		return true
	}

	// endregion

	// region Actions

	private fun selectSidebarEntry(index: Int) {
		if (index !in sidebarCategories.indices) return
		selectedEntry = index
		lastSidebarEntry = index
		if (index == ENABLED_ENTRY) {
			// A snapshot keeps the list stable while modules are switched off from this view.
			enabledSnapshot = modules.filter { it.toggleable && it.isEnabled(workingCopy) }.mapTo(HashSet()) { it.id }
		}
		if (searchField.value.isNotEmpty()) {
			searchField.value = ""
		}
		updateSubtitle()
		rebuildLayout(resetScroll = true)
	}

	private fun toggleModule(module: ClickGuiModule) {
		module.toggle(workingCopy)
		saveModuleState()
		onConfigChanged()
	}

	private fun toggleExpanded(module: ClickGuiModule) {
		if (module.id in expandedModules || module.id in searchExpandedModules) {
			expandedModules -= module.id
			searchExpandedModules -= module.id
		} else {
			expandedModules += module.id
		}
		rebuildLayout()
	}

	private fun toggleGroup(group: ClickGuiOption.Group) {
		val expanded = isGroupExpanded(group)
		groupExpanded[group] = !expanded
		if (expanded) searchExpandedGroups -= group
		rebuildLayout()
	}

	private fun togglePicker(option: ClickGuiOption) {
		if (!expandedPickers.remove(option)) {
			expandedPickers += option
			when (option) {
				is ClickGuiOption.Sound -> soundList(option).let { list ->
					val current = SoundCatalog.normalizeSoundId(option.getId(workingCopy))
					list.focusIndex(list.indexOfFirst { it.id == current })
				}
				is ClickGuiOption.Select -> selectList(option).let { list ->
					list.refilter()
					list.focusIndex(list.indexOfFirst { option.isSelected(workingCopy, it.id) })
				}
				else -> Unit
			}
		}
		rebuildLayout()
	}

	private fun openSelect(option: ClickGuiOption.Select) {
		if (option !in expandedPickers) {
			option.unavailable?.invoke(workingCopy)?.let {
				setStatus(it, ClickGuiSeverity.INFO)
				return
			}
		}
		togglePicker(option)
	}

	private fun cycleChoice(option: ClickGuiOption.Choice, direction: Int) {
		val current = option.get(workingCopy)
		option.set(workingCopy, ((current + direction) % option.count + option.count) % option.count)
		onConfigChanged()
	}

	private fun toggleDropdown(index: Int, option: ClickGuiOption.Choice) {
		val popup = dropdowns.getOrPut(option) {
			val labels = List(option.count) { option.display(it) }
			XclipsenDropdownPopup(
				List(option.count) { it },
				{ labels[it] },
				{ option.get(workingCopy) },
				{ value ->
					option.set(workingCopy, value)
					onConfigChanged()
				},
			)
		}
		if (popup.isOpen) {
			closeDropdown()
			return
		}
		closeDropdown()
		popup.toggle()
		openDropdown = popup
		openDropdownRow = index
		positionInputs()
	}

	private fun closeDropdown() {
		openDropdown?.close()
		openDropdown = null
		openDropdownRow = -1
	}

	private fun previewSound(option: ClickGuiOption.Sound) {
		val preview = option.preview
		if (preview != null) {
			preview(workingCopy, actions)
		} else {
			XclipsenSoundPickerRenderer.preview(option.getId(workingCopy), option.getVolume(workingCopy), option.getPitch(workingCopy))
		}
	}

	/** Picks a catalog sound and previews it with the option's current volume and pitch. */
	private fun selectSound(option: ClickGuiOption.Sound, index: Int) {
		if (!option.isEnabled(workingCopy)) return
		val entry = soundList(option).entryAt(index) ?: return
		option.setId(workingCopy, entry.id)
		XclipsenSoundPickerRenderer.preview(entry.id, option.getVolume(workingCopy), option.getPitch(workingCopy))
		onConfigChanged()
	}

	private fun selectEntry(option: ClickGuiOption.Select, index: Int) {
		if (!option.isEnabled(workingCopy)) return
		val entry = selectList(option).entryAt(index) ?: return
		option.select(workingCopy, entry.id)
		inputBoxes[option]?.let { box ->
			suppressResponders = true
			box.value = ""
			suppressResponders = false
			selectList(option).setQuery("")
		}
		// Other lists may depend on this choice (variants follow the selected mob).
		for ((other, list) in selectLists) if (other !== option) list.refilter()
		expandedPickers -= option
		setFocused(null)
		rebuildLayout()
	}

	private fun pressButton(option: ClickGuiOption.Button, armed: ClickGuiOption.Button?) {
		if (option.confirm && armed !== option) {
			armedButton = option
			setStatus(option.confirmMessage, ClickGuiSeverity.INFO)
			refreshAll()
			return
		}
		option.action(workingCopy, actions)
		onConfigChanged()
	}

	/** Refreshes cached row values after a config change; collapses pickers whose option became disabled. */
	private fun onConfigChanged() {
		if (expandedPickers.removeIf { !it.isEnabled(workingCopy) }) rebuildLayout() else refreshAll()
	}

	private fun setStatus(text: String, severity: ClickGuiSeverity, owner: Any? = null) {
		statusText = text
		statusSeverity = severity
		statusOwner = owner
		trimStatus()
	}

	private fun clearStatus() = setStatus("", ClickGuiSeverity.INFO)

	private fun trimStatus() {
		statusTrimmed = trim(statusText.ifEmpty { STATUS_HINT }, frameRight - frameLeft - STATUS_TEXT_INSET * 2)
	}

	private fun saveModuleState() {
		val candidate = saveCandidate(validateText = false, validateModel = false) ?: return
		try {
			mod.saveAndApplyConfig(candidate)
		} catch (_: IOException) {
			setStatus("Failed to save module state.", ClickGuiSeverity.ERROR)
		}
	}

	private fun testIrcConnection() {
		val candidate = saveCandidate(validateText = true, validateModel = true) ?: return
		setStatus("Testing connection...", ClickGuiSeverity.INFO)
		mod.testBackendConnection(candidate) { status ->
			if (minecraft.screen === this) {
				setStatus(
					XclipsenIrcBridgeClient.formatStatus(status),
					if (status.lastError.isBlank()) ClickGuiSeverity.SUCCESS else ClickGuiSeverity.ERROR,
				)
			}
		}
	}

	private fun checkForUpdatesNow() {
		val candidate = saveCandidate(validateText = true, validateModel = true) ?: return
		try {
			mod.saveAndApplyConfig(candidate)
			if (ModUpdateChecker.requestCheckNow()) {
				setStatus("Started update check.", ClickGuiSeverity.SUCCESS)
			} else {
				setStatus("Update check already running or disabled.", ClickGuiSeverity.INFO)
			}
		} catch (_: IOException) {
			setStatus("Failed to save config.", ClickGuiSeverity.ERROR)
		}
	}

	/**
	 * Builds the config to save from the working copy: normalizes sound IDs, colors, modes, and the crosshair pattern,
	 * keeps account- and HUD-editor-owned data from the live config, and validates the mob model. Invalid text input is
	 * never written to the working copy; [validateText] additionally refuses to continue while such input is pending.
	 */
	private fun saveCandidate(validateText: Boolean, validateModel: Boolean, report: Boolean = true): BridgeConfig? {
		fun fail(message: String): BridgeConfig? {
			if (report) setStatus(message, ClickGuiSeverity.ERROR)
			return null
		}
		if (validateText) textErrors.values.firstOrNull()?.let { return fail(it) }
		val live = mod.config()
		val candidate = workingCopy.copy()
		candidate.backendBaseUrl = BridgeConfigManager.MOD_BACKEND_BASE_URL
		candidate.shulkerTracerLineMode = candidate.shulkerTracerLineMode.coerceIn(0, 3)
		candidate.shulkerTracerLineEnabled = candidate.shulkerTracerLineMode > 0
		candidate.hideonleafLostFightAlertSoundId = SoundCatalog.normalizeSoundId(candidate.hideonleafLostFightAlertSoundId)
		candidate.wormholeDepartureAlertSoundId = SoundCatalog.normalizeSoundId(candidate.wormholeDepartureAlertSoundId)
		candidate.slayerSpawnAnnouncerSoundId = SoundCatalog.normalizeSoundId(candidate.slayerSpawnAnnouncerSoundId)
		candidate.chimeraBookDropEffectsSoundId = SoundCatalog.normalizeSoundId(candidate.chimeraBookDropEffectsSoundId)
		candidate.pestTimerSoundId = SoundCatalog.normalizeSoundId(candidate.pestTimerSoundId)
		candidate.pickaxeAbilityCooldownAlertSoundId = SoundCatalog.normalizeSoundId(candidate.pickaxeAbilityCooldownAlertSoundId)
		candidate.fireFreezeRefreezeAlertSoundId = SoundCatalog.normalizeSoundId(candidate.fireFreezeRefreezeAlertSoundId)
		candidate.timeChangerMode = candidate.timeChangerMode.coerceIn(0, ClientTimeChanger.modeCount - 1)
		candidate.slayerRngMeterMagicFind = candidate.slayerRngMeterMagicFind.coerceIn(0, 900)
		candidate.dungeonDoorMode = candidate.dungeonDoorMode.coerceIn(0, MortDoorBarrierFeature.modeCount - 1)
		candidate.safariEspMode = SafariEspMode.normalize(candidate.safariEspMode)
		candidate.customCrosshairPattern = CustomCrosshairFeature.normalizePattern(candidate.customCrosshairPattern)
		candidate.fireFreezeCircleLineWidth = candidate.fireFreezeCircleLineWidth.coerceIn(1.0f, 8.0f)
		if (candidate.pickaxeAbilityCooldownAlertText.isBlank()) candidate.pickaxeAbilityCooldownAlertText = PickaxeAbilityCooldownFeature.DEFAULT_ALERT_TEXT
		if (candidate.slayerSpawnAnnouncerText.isBlank()) candidate.slayerSpawnAnnouncerText = SlayerFeature.DEFAULT_ANNOUNCER_TEXT
		// Visitor progress belongs to the account and HUD placements to the HUD editor; both may change while this screen is open.
		candidate.visitorLogbookProgress = live.visitorLogbookProgress.toMutableMap()
		candidate.visitorSpokenTo = live.visitorSpokenTo.toMutableList()
		candidate.hudElements = live.hudElements.mapValues { entry -> entry.value.copy() }.toMutableMap()

		candidate.shulkerGlowColorHex = normalizedColor(candidate.shulkerGlowColorHex, validateModel) ?: return fail("Glow color must be #RRGGBB.")
		candidate.shulkerProjectileGlowColorHex = normalizedColor(candidate.shulkerProjectileGlowColorHex, validateModel) ?: return fail("Projectile color must be #RRGGBB.")
		candidate.shulkerTracerLineColorHex = normalizedColor(candidate.shulkerTracerLineColorHex, validateModel) ?: return fail("Line color must be #RRGGBB.")
		candidate.purpleTerracottaHighlightColorHex = normalizedColor(candidate.purpleTerracottaHighlightColorHex, validateModel)
			?: return fail("Purple terracotta color must be #RRGGBB.")
		candidate.fireFreezeCircleColorHex = normalizedColor(candidate.fireFreezeCircleColorHex, validateModel) ?: return fail("Fire Freeze circle color must be #RRGGBB.")

		val normalizedEntity = MobModelCatalog.normalize(candidate.mobModelEntityType)
		val resolvedEntity = normalizedEntity?.let(MobModelCatalog::resolve)
		candidate.mobModelEntityType = when {
			resolvedEntity != null -> normalizedEntity
			!candidate.mobModelModuleEnabled -> "minecraft:zombie"
			!validateModel -> candidate.mobModelEntityType
			normalizedEntity == null -> return fail("Mob model id must be a valid entity like minecraft:zombie.")
			else -> return fail("Mob model entity must be a living mob on this client.")
		}
		candidate.mobModelVariant = MobModelVariantCatalog.normalize(candidate.mobModelVariant)
		candidate.mobModelScale = candidate.mobModelScale.coerceIn(0.25f, 4.0f)
		if (validateModel) MobModelVariantCatalog.validate(candidate.mobModelEntityType, candidate.mobModelVariant)?.let { return fail(it) }
		return candidate
	}

	/** Canonical `#RRGGBB`, or the raw value when not validating (so a lenient save never drops a color). */
	private fun normalizedColor(value: String, validate: Boolean): String? =
		ClientColor.parseRgb(value)?.let(ClientColor::formatRgb) ?: if (validate) null else value

	private fun twoDecimals(value: Float): String = String.format(Locale.ROOT, "%.2f", value)

	private inner class ScreenActions : ClickGuiActions {
		override val mod: XclipsenIrcBridgeClient
			get() = this@XclipsenConfigScreen.mod

		override fun status(message: String, severity: ClickGuiSeverity) = setStatus(message, severity)

		override fun saveAndOpen(open: (Screen) -> Unit) {
			val candidate = saveCandidate(validateText = false, validateModel = false) ?: return
			try {
				mod.saveAndApplyConfig(candidate)
				open(this@XclipsenConfigScreen)
			} catch (_: IOException) {
				setStatus("Failed to save module state.", ClickGuiSeverity.ERROR)
			}
		}

		override fun testIrcConnection() = this@XclipsenConfigScreen.testIrcConnection()

		override fun checkForUpdatesNow() = this@XclipsenConfigScreen.checkForUpdatesNow()
	}

	// endregion

	private enum class RowKind { HEADING, EMPTY, CARD, TOGGLE, SLIDER, CHOICE, COLOR, SOUND, TEXT, BUTTON, GROUP, SELECT, CUSTOM }

	/**
	 * One laid-out row. Geometry is fixed per layout ([top] is in content coordinates); the cached display fields are
	 * refreshed by [refreshRow] when the config changes, so drawing only reads them.
	 */
	private class Row(
		val kind: RowKind,
		val module: ClickGuiModule?,
		val option: ClickGuiOption?,
		val heading: String,
		val top: Int,
		val height: Int,
		val left: Int,
		val right: Int,
		val expanded: Boolean,
	) {
		val bottom: Int get() = top + height
		var cardBottom = 0
		var label = ""
		var value = ""
		var valueWidth = 0
		var secondaryTrimmed = false
		var enabled = true
		var on = false
		var error = false
		var progress = 0f
		var rgb = 0
		var hue = 0f
		var volume = ""
		var volumeWidth = 0
		var volumeProgress = 0f
		var pitch = ""
		var pitchWidth = 0
		var pitchProgress = 0f
		var selectedIndex = -1
		var input: EditBox? = null
	}

	companion object {
		/** The sidebar entry shown when the ClickGUI is opened again in this session. */
		private var lastSidebarEntry = 1

		/** Already upper case, so the shared window chrome does not allocate a new title string every frame. */
		private const val TITLE = "XCLIPSEN"
		private const val ENABLED_LABEL = "Enabled"
		private const val ENABLED_ENTRY = 0
		private const val STATUS_HINT = "Click a module to toggle it; > or right-click shows its options. Tab, Enter, arrows, Esc."
		private const val VOLUME_LABEL = "Volume"
		private const val PITCH_LABEL = "Pitch"
		private const val EXPANDED_MARK = "v"
		private const val COLLAPSED_MARK = ">"
		private const val LEFT_MOUSE_BUTTON = 0
		private const val RIGHT_MOUSE_BUTTON = 1
		private const val PART_STRIDE = 8
		private const val NO_TARGET = Int.MIN_VALUE
		private const val SIDEBAR_SEARCH = -1
		private const val SIDEBAR_FRACTION = 0.24f
		private const val SIDEBAR_PADDING = XclipsenUiTokens.SPACING_XS
		private const val SIDEBAR_TEXT_INSET = XclipsenUiTokens.SPACING_SM
		private const val CONTENT_PADDING = XclipsenUiTokens.SPACING_MD
		private const val HEADING_HEIGHT = 16
		private const val LABEL_INSET = 8
		private const val GROUP_LABEL_OFFSET = 20
		private const val CARD_LABEL_Y = 6
		private const val CARD_DESCRIPTION_Y = 18
		private const val TEXT_INPUT_OFFSET = 14
		private const val TEXT_INPUT_INSET = 6
		private const val INPUT_TEXT_INSET = XclipsenUiTokens.SPACING_XS
		private const val PICKER_GAP = XclipsenUiTokens.OPTION_GAP + 2
		private const val SELECT_VISIBLE_ROWS = 7
		private const val PREVIEW_PADDING = 6
		private const val COLOR_SWATCH_SIZE = 10
		private const val STATUS_TEXT_INSET = 10
		private const val MIN_SCROLLBAR_TRACK = 8
		private const val TOOLTIP_WIDTH = 220
		private const val SEARCH_MAX_LENGTH = 64
		private const val SUMMARY_REFRESH_TICKS = 20
		private const val HUE_KEY_STEP = 1f / 72f
		private const val COLOR_KEY_STEP = 0.05f
		private const val DEFAULT_COLOR = XclipsenUiTokens.ACCENT and 0xFFFFFF
	}
}
