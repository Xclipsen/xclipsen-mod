package de.xclipsen.ircbridge

import com.google.gson.Gson
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.InputWithModifiers
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.SpawnEggItem
import com.mojang.blaze3d.platform.InputConstants
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.time.Duration
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class CustomEspScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Custom ESP")) {
	private var moduleEnabled = mod.config().espModuleEnabled
	private val rules = mod.config().espRules.map(EspRule::copy).toMutableList()
	private val categories = mod.config().espCategories.map(EspCategory::copy).toMutableList()
	private var selectedIndex = rules.indices.firstOrNull() ?: -1
	private var selectedCategory: EspCategory? = null
	private var listEntries: List<ListEntry> = emptyList()
	private var uncategorizedCollapsed = false
	private var ruleQuery = ""
	private var drag: DragState? = null
	private var dragScrollTicks = 0
	private var categoryNameError: String? = null
	private var islandQuery = ""
	private var pendingIsland: IslandType? = null
	private var sheet = if (rules.isEmpty()) Sheet.TEMPLATES else Sheet.NONE
	private var listScroll = 0
	private var editorScroll = 0
	private var formScroll = 0
	private var editorContentHeight = 0
	private var status = ""
	private var statusError = false
	private var confirmDelete = false
	private var loadingFields = false
	private var savedSnapshot = snapshot()
	private var suggestionIndex = -1
	private var suggestionKey = ""
	private var suggestionValues: List<Suggestion> = emptyList()
	private val iconCache = HashMap<String, ItemStack>()
	private val editorTexts = ArrayList<EditorText>()
	private val colorPicker = XclipsenColorPickerPopup("RULE COLOR", { colorField.value }, { colorField.value = it })

	private lateinit var moduleToggle: XclipsenToggleButton
	private lateinit var newButton: XclipsenChipButton
	private lateinit var copyButton: XclipsenChipButton
	private lateinit var deleteButton: XclipsenChipButton
	private lateinit var upButton: XclipsenChipButton
	private lateinit var downButton: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton
	private lateinit var searchField: EditBox
	private val listRows = ArrayList<ListRowButton>()

	private lateinit var nameField: EditBox
	private lateinit var enabledToggle: XclipsenToggleButton
	private lateinit var categoryButton: XclipsenChipButton
	private lateinit var categoryNameField: EditBox
	private lateinit var categoryEnabledToggle: XclipsenToggleButton
	private lateinit var categoryAllOnButton: XclipsenChipButton
	private lateinit var categoryAllOffButton: XclipsenChipButton
	private val kindChips = ArrayList<XclipsenChipButton>()
	private val groupChips = ArrayList<XclipsenChipButton>()
	private lateinit var filterField: EditBox
	private lateinit var skinPickButton: XclipsenChipButton
	private val matchChips = ArrayList<XclipsenChipButton>()
	private lateinit var caseToggle: XclipsenToggleButton
	private lateinit var nametagToggle: XclipsenToggleButton
	private lateinit var islandsButton: XclipsenChipButton
	private lateinit var conditionsButton: XclipsenChipButton
	private val styleChips = ArrayList<XclipsenChipButton>()
	private lateinit var colorButton: XclipsenChipButton
	private lateinit var colorField: EditBox
	private lateinit var fillToggle: XclipsenToggleButton
	private lateinit var tracerToggle: XclipsenToggleButton
	private lateinit var labelToggle: XclipsenToggleButton
	private lateinit var rangeSlider: XclipsenSlider
	private lateinit var limitSlider: XclipsenSlider
	private lateinit var soundToggle: XclipsenToggleButton
	private lateinit var previewButton: XclipsenChipButton
	private lateinit var soundField: EditBox
	private lateinit var volumeSlider: XclipsenSlider
	private lateinit var pitchSlider: XclipsenSlider
	private val formWidgets = ArrayList<AbstractWidget>()
	private val sheetWidgets = ArrayList<AbstractWidget>()
	private val sheetFooter = ArrayList<AbstractWidget>()
	private val islandChips = ArrayList<Pair<IslandType, XclipsenChipButton>>()
	private val skinChips = ArrayList<Pair<EspSkins.Group, XclipsenChipButton>>()
	private var islandSearchField: EditBox? = null
	private var newCategoryChip: XclipsenChipButton? = null

	override fun init() {
		super.init()
		listRows.clear()
		formWidgets.clear()
		sheetWidgets.clear()
		kindChips.clear()
		groupChips.clear()
		matchChips.clear()
		styleChips.clear()

		moduleToggle = addRenderableWidget(XclipsenToggleButton({ "ESP Module" }, { moduleEnabled }, { moduleEnabled = it }, "Master switch for every Custom ESP rule."))
		searchField = addRenderableWidget(EditBox(font, 0, 0, 100, SEARCH_HEIGHT, Component.literal("Search rules"))).also {
			it.setMaxLength(48)
			it.setHint(Component.literal("Search rules (Ctrl+F)"))
			it.value = ruleQuery
			it.setResponder { value ->
				ruleQuery = value
				listScroll = 0
				layoutAll()
			}
		}
		upButton = addRenderableWidget(XclipsenChipButton({ "↑" }, { moveSelected(-1) }, tooltip = "Move up. When several rules match, the higher rule wins."))
		downButton = addRenderableWidget(XclipsenChipButton({ "↓" }, { moveSelected(1) }, tooltip = "Move down. When several rules match, the higher rule wins."))
		repeat(visibleRuleRows(bounds())) { listRows += addRenderableWidget(ListRowButton(it)) }
		newButton = addRenderableWidget(
			XclipsenChipButton({ "+ New" }, { openSheet(Sheet.TEMPLATES) }, selected = { sheet == Sheet.TEMPLATES }, style = XclipsenChipButton.Style.PRIMARY),
		)
		copyButton = addRenderableWidget(XclipsenChipButton({ "Copy" }, ::duplicateRule, tooltip = "Duplicate the selected rule."))
		deleteButton = addRenderableWidget(
			XclipsenChipButton(
				{ if (confirmDelete) "Sure?" else "Delete" },
				{ if (selectedCategory != null) deleteCategory() else deleteRule() },
				style = XclipsenChipButton.Style.DANGER,
			),
		)

		nameField = formField(EspRule.MAX_NAME_LENGTH, "Rule name") { value -> selectedRule()?.name = EspRule.cleanText(value, EspRule.MAX_NAME_LENGTH) }
		enabledToggle = formToggle("Enabled", { it.enabled }, { rule, value -> rule.enabled = value })
		categoryButton = formChip(
			label = { "Category: ${selectedRule()?.let(::categoryOf)?.name ?: "None"}" },
			press = { openSheet(Sheet.CATEGORY) },
			icon = { cachedIcon("category") { ItemStack(Items.CHEST) } },
			tooltip = "Put this rule into a category. You can also drag it in the list.",
		)
		categoryNameField = formField(EspCategory.MAX_NAME_LENGTH, "Category name", ::renameCategory)
		categoryEnabledToggle = formWidget(
			XclipsenToggleButton(
				{ "Enabled" },
				{ selectedCategory?.enabled == true },
				{ value -> selectedCategory?.enabled = value; layoutAll() },
				"Off pauses every rule in this category. Their own switches stay as they are.",
			),
		)
		categoryAllOnButton = formChip(label = { "All rules on" }, press = { setCategoryRules(true) })
		categoryAllOffButton = formChip(label = { "All rules off" }, press = { setCategoryRules(false) })
		EspTargetKind.selectable.forEach { kind ->
			kindChips += formChip(
				label = { kind.displayName },
				press = { selectKind(kind) },
				selected = { selectedRule()?.kind() == kind },
				icon = { cachedIcon("kind:${kind.name}") { ItemStack(kindItem(kind)) } },
				tooltip = kind.description,
			)
		}
		EspHypixelMobGroup.entries.forEach { group ->
			groupChips += formChip(
				label = { group.displayName },
				press = { selectedRule()?.filterValue = group.id },
				selected = { selectedRule()?.filterValue == group.id },
				icon = { cachedIcon("group:${group.id}") { ItemStack(groupItem(group)) } },
				tooltip = "Matches: ${group.mobNames.joinToString()}",
			)
		}
		filterField = formField(128, "") { value ->
			selectedRule()?.let { it.filterValue = EspRule.normalizeFilter(it.kind(), value) }
			suggestionIndex = -1
		}
		skinPickButton = formChip(
			label = { "Pick a skin nearby" },
			press = { openSheet(Sheet.SKINS) },
			icon = { cachedIcon("kind:SKIN") { ItemStack(kindItem(EspTargetKind.SKIN)) } },
			tooltip = "Shows the NPC and mob skins around you with a head preview.",
		)
		EspNameMatchMode.entries.forEach { mode ->
			matchChips += formChip(
				label = { matchModeLabel(mode) },
				press = { selectedRule()?.nameMatchMode = mode },
				selected = { selectedRule()?.matchMode() == mode },
			)
		}
		caseToggle = formToggle("Case sensitive", { it.caseSensitive }, { rule, value -> rule.caseSensitive = value })
		nametagToggle = formToggle(
			"Nametags above",
			{ it.associateNearbyLabels },
			{ rule, value -> rule.associateNearbyLabels = value },
			"Also match the floating nametag that belongs to an entity.",
		)
		islandsButton = formChip(label = { "Islands: ${islandSummary()}" }, press = { openSheet(Sheet.ISLANDS) }, tooltip = "Limit this rule to specific islands.")
		conditionsButton = formChip(
			label = { "When: ${conditionSummary()}" },
			press = { openSheet(Sheet.CONDITIONS) },
			tooltip = "Only show targets while selected commissions or events are active.",
		)
		styleChips += formChip(
			label = { "Box" },
			press = { selectedRule()?.renderMode = EspRenderMode.BOX },
			selected = { selectedRule()?.mode() == EspRenderMode.BOX },
			tooltip = "Draw an X-ray box around each target.",
		)
		styleChips += formChip(
			label = { "Glow" },
			press = { selectedRule()?.renderMode = EspRenderMode.GLOW },
			selected = { selectedRule()?.mode() == EspRenderMode.GLOW },
			tooltip = "Use Minecraft's glowing outline. Entities only.",
		)
		colorButton = formChip(
			label = { "Color" },
			press = { colorPicker.toggle() },
			selected = { colorPicker.isOpen },
			swatch = { ClientColor.parseRgb(colorField.value) ?: ClientColor.parseRgb(selectedRule()?.colorHex) ?: DEFAULT_COLOR },
		)
		colorField = formField(7, "#RRGGBB") { value ->
			val rgb = ClientColor.parseRgb(value)
			if (rgb != null) selectedRule()?.colorHex = ClientColor.formatRgb(rgb)
			colorField.setTextColor(if (rgb != null) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
		}
		fillToggle = formToggle("Fill", { it.fillEnabled }, { rule, value -> rule.fillEnabled = value }, "Shade the inside of boxes.")
		tracerToggle = formToggle("Tracer", { it.tracerEnabled }, { rule, value -> rule.tracerEnabled = value }, "Draw a line from your crosshair to each target.")
		labelToggle = formToggle("Label", { it.labelEnabled }, { rule, value -> rule.labelEnabled = value }, "Show the target name above it.")
		rangeSlider = formWidget(
			XclipsenSlider(
				"Range",
				{ 1.0..maxDistanceFor(selectedRule()).toDouble() },
				1.0,
				{ selectedRule()?.maxDistance?.toDouble() ?: 1.0 },
				{ value -> selectedRule()?.maxDistance = value.roundToInt() },
				{ "${it.roundToInt()}m" },
			),
		)
		limitSlider = formWidget(
			XclipsenSlider(
				"Max targets",
				{ 1.0..maxResultsFor(selectedRule()).toDouble() },
				1.0,
				{ selectedRule()?.maxResults?.toDouble() ?: 1.0 },
				{ value -> selectedRule()?.maxResults = value.roundToInt() },
				{ it.roundToInt().toString() },
			),
		)
		soundToggle = formToggle("Sound on new target", { it.soundEnabled }, { rule, value -> rule.soundEnabled = value })
		previewButton = formChip(label = { "Test" }, press = ::previewSound, tooltip = "Play the selected sound.")
		soundField = formField(128, "Search sounds or enter an ID") { value ->
			selectedRule()?.soundId = value.trim()
			soundField.setTextColor(if (isKnownSound(value)) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
			suggestionIndex = -1
		}
		volumeSlider = formWidget(
			XclipsenSlider("Volume", { 0.0..2.0 }, 0.05, { selectedRule()?.soundVolume?.toDouble() ?: 1.0 }, { value -> selectedRule()?.soundVolume = value.toFloat() }),
		)
		pitchSlider = formWidget(
			XclipsenSlider("Pitch", { 0.1..2.0 }, 0.05, { selectedRule()?.soundPitch?.toDouble() ?: 1.0 }, { value -> selectedRule()?.soundPitch = value.toFloat() }),
		)

		doneButton = addRenderableWidget(
			XclipsenChipButton({ "Done" }, ::onClose, style = XclipsenChipButton.Style.PRIMARY, tooltip = "Changes save automatically when you close. Ctrl+S saves right away."),
		)

		if (sheet != Sheet.NONE) buildSheet()
		loadSelectedRule()
		loadSelectedCategory()
		layoutAll()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		if (!persist(closing = true)) return
		minecraft.gui.setScreen(parent)
	}

	/** Catches every other way out, such as a disconnect or another screen opening, so edits are never lost. */
	override fun removed() {
		persist(closing = true)
		super.removed()
	}

	private fun snapshot(): String = "$moduleEnabled|${SNAPSHOT_GSON.toJson(rules)}|${SNAPSHOT_GSON.toJson(categories)}"

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val b = bounds()
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		val summary = "${rules.size} rule${if (rules.size == 1) "" else "s"} · ${rules.count { it.enabled }} enabled"
		val summaryLeft = b.frameLeft + 18 + font.width(TITLE.uppercase())
		XclipsenScreenChrome.drawWindow(
			context,
			font,
			b.frameLeft,
			b.top,
			b.frameRight,
			b.frameBottom,
			TITLE,
			XclipsenControlRenderer.trimToWidth(font, summary, moduleToggle.x - summaryLeft - 8),
		)
		XclipsenScreenChrome.drawPane(context, font, b.left, b.bodyTop, b.listRight, b.bodyBottom)
		XclipsenScreenChrome.drawPane(context, font, b.editorLeft, b.bodyTop, b.right, b.bodyBottom)
		XclipsenScreenChrome.drawFooterDivider(context, b.frameLeft, b.frameRight, b.footerTop)
		if (rules.isEmpty() && categories.isEmpty()) {
			context.centeredText(font, "No rules yet", (b.left + b.listRight) / 2, b.listTop + 16, XclipsenUiTokens.TEXT_PRIMARY)
			context.centeredText(font, "Press + New", (b.left + b.listRight) / 2, b.listTop + 30, XclipsenUiTokens.TEXT_MUTED)
		} else if (listEntries.isEmpty()) {
			context.centeredText(font, "No matching rules", (b.left + b.listRight) / 2, b.listTop + 16, XclipsenUiTokens.TEXT_MUTED)
		}
		val visibleRows = visibleRuleRows(b)
		XclipsenScreenChrome.drawScrollbar(context, b.listRight - 3, b.listTop, b.listBottom, listScroll, (listEntries.size - visibleRows).coerceAtLeast(0), visibleRows, listEntries.size)

		context.enableScissor(b.editorLeft, b.editorTop, b.right, b.editorBottom)
		for (text in editorTexts) {
			context.text(font, XclipsenControlRenderer.trimToWidth(font, text.text, b.right - text.x - EDITOR_PADDING), text.x, text.y, text.color, text.shadow)
		}
		context.disableScissor()
		if (selectedRule() == null && selectedCategory == null && sheet == Sheet.NONE) {
			context.centeredText(font, "Select a rule or create one", (b.editorLeft + b.right) / 2, (b.editorTop + b.editorBottom) / 2 - 6, XclipsenUiTokens.TEXT_MUTED)
		}
		val viewport = b.editorBottom - b.editorTop
		XclipsenScreenChrome.drawScrollbar(context, b.right - 3, b.editorTop, b.editorBottom, editorScroll, (editorContentHeight - viewport).coerceAtLeast(0), viewport, editorContentHeight)

		XclipsenScreenChrome.drawStatus(
			context,
			font,
			status,
			b.left + 2,
			b.footerTop + (XclipsenScreenChrome.FOOTER_HEIGHT - font.lineHeight) / 2 + 1,
			doneButton.x - b.left - 12,
			statusError,
		)

		super.extractRenderState(context, mouseX, mouseY, delta)

		context.nextStratum()
		drawDropIndicator(context, b)
		drawSuggestions(context, mouseX, mouseY)
		colorPicker.draw(context, font, colorPopupBounds())
		drawDragGhost(context)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		drag = null
		if (colorPicker.mouseClicked(mouseX, mouseY, colorPopupBounds())) return true
		if (handleSuggestionClick(mouseX, mouseY)) return true
		if (click.button() == InputConstants.MOUSE_BUTTON_LEFT) armDrag(mouseX, mouseY)
		return super.mouseClicked(click, doubled)
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (colorPicker.mouseDragged(click.button(), click.x().toInt(), click.y().toInt(), colorPopupBounds())) return true
		val current = drag
		if (current != null && click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			current.mouseX = click.x().toInt()
			current.mouseY = click.y().toInt()
			if (!current.active && abs(current.mouseX - current.startX) + abs(current.mouseY - current.startY) >= DRAG_THRESHOLD) {
				current.active = true
				dragScrollTicks = 0
			}
			if (current.active) return true
		}
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		colorPicker.mouseReleased()
		val current = drag
		drag = null
		if (current != null && current.active) {
			finishDrag(current)
			return true
		}
		return super.mouseReleased(click)
	}

	override fun tick() {
		super.tick()
		val current = drag?.takeIf { it.active } ?: return
		val b = bounds()
		val direction = when {
			current.mouseY < b.listTop + DRAG_SCROLL_EDGE -> -1
			current.mouseY > b.listBottom - DRAG_SCROLL_EDGE -> 1
			else -> 0
		}
		if (direction == 0 || dragScrollTicks++ % DRAG_SCROLL_INTERVAL_TICKS != 0) return
		listScroll = (listScroll + direction).coerceIn(0, (listEntries.size - visibleRuleRows(b)).coerceAtLeast(0))
		layoutAll()
	}

	override fun charTyped(event: CharacterEvent): Boolean {
		val field = islandSearchField
		if (sheet == Sheet.ISLANDS && field != null && focused !== field && !colorPicker.isOpen) {
			setFocused(field)
			return field.charTyped(event)
		}
		return super.charTyped(event)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		if (colorPicker.isOpen) return true
		val b = bounds()
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		if (y !in b.bodyTop until b.bodyBottom) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		val direction = when {
			verticalAmount > 0.0 -> -1
			verticalAmount < 0.0 -> 1
			else -> 0
		}
		if (x in b.left until b.listRight) {
			listScroll = (listScroll + direction).coerceIn(0, (listEntries.size - visibleRuleRows(b)).coerceAtLeast(0))
		} else if (x in b.editorLeft until b.right) {
			editorScroll += direction * SCROLL_STEP
		}
		layoutAll()
		return true
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_ESCAPE) {
			if (drag?.active == true) {
				drag = null
				return true
			}
			if (colorPicker.close()) return true
			if (sheet != Sheet.NONE) {
				closeSheet()
				return true
			}
			if (ruleQuery.isNotEmpty()) {
				searchField.value = ""
				return true
			}
		}
		if (input.key() == InputConstants.KEY_S && input.hasControlDown()) {
			setStatus("", error = false)
			if (persist(closing = false) && !statusError) setStatus("Saved.", error = false)
			return true
		}
		if (input.key() == InputConstants.KEY_F && input.hasControlDown()) {
			setFocused(searchField)
			searchField.moveCursorToEnd(false)
			searchField.setHighlightPos(0)
			return true
		}
		if (searchField.isFocused && (input.key() == InputConstants.KEY_RETURN || input.key() == InputConstants.KEY_NUMPADENTER)) {
			listEntries.firstNotNullOfOrNull { it as? ListEntry.RuleRow }?.let { selectRule(it.index) }
			return true
		}
		val islandField = islandSearchField
		if (sheet == Sheet.ISLANDS && islandField != null) {
			when (input.key()) {
				InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> if (islandField.isFocused) {
					if (commitPendingIsland()) islandField.value = ""
					return true
				}
				InputConstants.KEY_BACKSPACE -> if (focused !== islandField) {
					setFocused(islandField)
					return islandField.keyPressed(input)
				}
			}
		}
		val suggestions = visibleSuggestions()
		if (suggestions.isNotEmpty()) {
			when (input.key()) {
				InputConstants.KEY_DOWN -> {
					suggestionIndex = (suggestionIndex + 1).coerceAtMost(suggestions.lastIndex)
					return true
				}
				InputConstants.KEY_UP -> {
					suggestionIndex = (suggestionIndex - 1).coerceAtLeast(-1)
					return true
				}
				InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> if (suggestionIndex in suggestions.indices) {
					applySuggestion(suggestions[suggestionIndex])
					return true
				}
			}
		}
		return super.keyPressed(input)
	}

	private fun formField(maxLength: Int, hint: String, onChange: (String) -> Unit): EditBox {
		val field = EditBox(font, 0, 0, 150, XclipsenUiTokens.CONTROL_HEIGHT, Component.empty())
		field.setMaxLength(maxLength)
		field.setHint(Component.literal(hint))
		field.setBordered(true)
		field.setResponder { value -> if (!loadingFields) onChange(value) }
		return formWidget(field)
	}

	private fun formToggle(
		label: String,
		getter: (EspRule) -> Boolean,
		setter: (EspRule, Boolean) -> Unit,
		tooltip: String? = null,
	): XclipsenToggleButton = formWidget(
		XclipsenToggleButton(
			{ label },
			{ selectedRule()?.let(getter) == true },
			{ value -> selectedRule()?.let { setter(it, value) }; layoutAll() },
			tooltip,
		),
	)

	private fun formChip(
		label: () -> String,
		press: () -> Unit,
		selected: () -> Boolean = { false },
		icon: () -> ItemStack? = { null },
		swatch: () -> Int? = { null },
		tooltip: String? = null,
	): XclipsenChipButton = formWidget(XclipsenChipButton(label, { press(); layoutAll() }, selected, icon, swatch, tooltip = tooltip))

	private fun <T : AbstractWidget> formWidget(widget: T): T {
		formWidgets += widget
		return addRenderableWidget(widget)
	}

	private fun sheetChip(
		label: () -> String,
		press: () -> Unit,
		selected: () -> Boolean = { false },
		icon: () -> ItemStack? = { null },
		style: XclipsenChipButton.Style = XclipsenChipButton.Style.NORMAL,
		tooltip: String? = null,
	): XclipsenChipButton {
		val chip = XclipsenChipButton(label, { press(); layoutAll() }, selected, icon, style = style, tooltip = tooltip)
		sheetWidgets += chip
		return addRenderableWidget(chip)
	}

	private fun sheetToggle(label: String, getter: (EspRule) -> Boolean, setter: (EspRule, Boolean) -> Unit, tooltip: String? = null): XclipsenToggleButton {
		val toggle = XclipsenToggleButton({ label }, { selectedRule()?.let(getter) == true }, { value -> selectedRule()?.let { setter(it, value) } }, tooltip)
		sheetWidgets += toggle
		return addRenderableWidget(toggle)
	}

	private fun layoutAll() {
		val b = bounds()
		moduleToggle.setRectangle(MODULE_TOGGLE_WIDTH, 18, b.right - MODULE_TOGGLE_WIDTH, b.top + 4)
		searchField.setRectangle(b.listRight - b.left - 54, SEARCH_HEIGHT, b.left + 4, b.bodyTop + 4)
		upButton.setRectangle(18, 16, b.listRight - 44, b.bodyTop + 4)
		downButton.setRectangle(18, 16, b.listRight - 24, b.bodyTop + 4)

		listEntries = buildListEntries()
		val visibleRows = visibleRuleRows(b)
		listScroll = listScroll.coerceIn(0, (listEntries.size - visibleRows).coerceAtLeast(0))
		listRows.forEach { row ->
			row.setRectangle(b.listRight - b.left - 12, RULE_ROW_HEIGHT, b.left + 4, b.listTop + row.slot * ROW_PITCH)
			row.visible = row.slot < visibleRows && row.entry() != null
		}
		val actionWidth = (b.listRight - b.left - 8 - GAP * 2) / 3
		listOf(newButton, copyButton, deleteButton).forEachIndexed { index, button ->
			button.setRectangle(actionWidth, XclipsenUiTokens.CONTROL_HEIGHT, b.left + 4 + index * (actionWidth + GAP), b.bodyBottom - XclipsenUiTokens.CONTROL_HEIGHT - 4)
		}
		XclipsenScreenChrome.layoutFooter(b.frameRight, b.frameBottom, doneButton)

		val rule = selectedRule()
		newButton.active = rules.size < EspRule.MAX_RULES
		copyButton.active = rule != null && rules.size < EspRule.MAX_RULES
		deleteButton.active = rule != null || selectedCategory != null
		upButton.active = moveTarget(-1) != null
		downButton.active = moveTarget(1) != null

		layoutEditor(b)
		val maxScroll = (editorContentHeight - (b.editorBottom - b.editorTop)).coerceAtLeast(0)
		if (editorScroll !in 0..maxScroll) {
			editorScroll = editorScroll.coerceIn(0, maxScroll)
			layoutEditor(b)
		}
		if (colorPicker.isOpen && !colorButton.visible) colorPicker.close()
	}

	private fun layoutEditor(b: Layout) {
		val rule = selectedRule()
		val left = b.editorLeft + EDITOR_PADDING
		val contentWidth = b.right - EDITOR_PADDING - 4 - left
		var y = b.editorTop + 4 - editorScroll
		editorTexts.clear()
		val placed = HashSet<AbstractWidget>()

		fun place(widget: AbstractWidget, x: Int, top: Int, width: Int, height: Int = XclipsenUiTokens.CONTROL_HEIGHT) {
			widget.setRectangle(width.coerceAtLeast(1), height, x, top)
			placed += widget
		}
		fun heading(text: String) {
			y += 4
			editorTexts += EditorText(text, left, y + 2, XclipsenUiTokens.ACCENT, shadow = false)
			y += HEADING_HEIGHT
		}
		fun note(text: String, color: Int = XclipsenUiTokens.TEXT_MUTED) {
			editorTexts += EditorText(text, left, y + 1, color, shadow = false)
			y += NOTE_HEIGHT
		}
		fun flow(widgets: List<AbstractWidget>, minWidth: Int, height: Int = XclipsenUiTokens.CONTROL_HEIGHT) {
			if (widgets.isEmpty()) return
			val maxColumns = ((contentWidth + GAP) / (minWidth + GAP)).coerceIn(1, widgets.size)
			val rows = (widgets.size + maxColumns - 1) / maxColumns
			val columns = (widgets.size + rows - 1) / rows
			val cellWidth = (contentWidth - GAP * (columns - 1)) / columns
			widgets.forEachIndexed { index, widget ->
				place(widget, left + (index % columns) * (cellWidth + GAP), y + (index / columns) * (height + GAP), cellWidth, height)
			}
			y += ((widgets.size + columns - 1) / columns) * (height + GAP)
		}
		fun split(main: AbstractWidget, side: AbstractWidget, sideWidth: Int) {
			place(main, left, y, contentWidth - sideWidth - GAP)
			place(side, left + contentWidth - sideWidth, y, sideWidth)
			y += XclipsenUiTokens.CONTROL_HEIGHT + GAP
		}

		if (sheet == Sheet.NONE && rule != null) {
			heading("RULE")
			split(nameField, enabledToggle, 96)
			flow(listOf(categoryButton), 1)
			if (categoryOf(rule)?.enabled == false) note("This category is off, so the rule is paused.", XclipsenUiTokens.TEXT_ERROR)
			heading("TARGET")
			flow(kindChips, 96)
			when (rule.kind()) {
				EspTargetKind.HYPIXEL_MOB -> flow(groupChips, 96)
				EspTargetKind.PLAYER -> note("Every player entity nearby, including Hypixel NPCs.")
				EspTargetKind.SKIN -> {
					flow(listOf(skinPickButton), 1)
					flow(listOf(filterField), 1)
				}
				EspTargetKind.NAME -> {
					flow(listOf(filterField), 1)
					flow(matchChips, 72)
					flow(listOf(caseToggle, nametagToggle), 128)
				}
				else -> flow(listOf(filterField), 1)
			}
			rule.validationError()?.let { note(it, XclipsenUiTokens.TEXT_ERROR) }
			heading("WHERE")
			flow(listOf(islandsButton, conditionsButton), 150)
			heading("LOOK")
			flow(styleChips + colorButton + colorField, 66)
			flow(listOf(fillToggle, tracerToggle, labelToggle), 80)
			flow(listOf(rangeSlider, limitSlider), 130)
			heading("SOUND ALERT")
			split(soundToggle, previewButton, 56)
			flow(listOf(soundField), 1)
			flow(listOf(volumeSlider, pitchSlider), 120)
		} else if (sheet == Sheet.NONE && selectedCategory != null) {
			val category = selectedCategory!!
			val members = rules.filter { categoryOf(it) === category }
			heading("CATEGORY")
			split(categoryNameField, categoryEnabledToggle, 96)
			categoryNameError?.let { note(it, XclipsenUiTokens.TEXT_ERROR) }
			note("${members.size} rule${if (members.size == 1) "" else "s"} · ${members.count { it.enabled }} switched on")
			flow(listOf(categoryAllOnButton, categoryAllOffButton), 110)
			heading("ORGANIZE")
			note("Drag rules onto this header to move them in.")
			note("Drag the header to reorder categories.")
			note("Delete keeps the rules and moves them out.")
		} else if (sheet != Sheet.NONE) {
			layoutSheet(::heading, ::note, ::flow)
		}
		editorContentHeight = y + editorScroll - b.editorTop

		for (widget in formWidgets + sheetWidgets) {
			widget.visible = widget in placed && widget.y >= b.editorTop && widget.bottom <= b.editorBottom
		}
		categoryAllOnButton.active = selectedCategory?.let { category -> rules.any { categoryOf(it) === category && !it.enabled } } == true
		categoryAllOffButton.active = selectedCategory?.let { category -> rules.any { categoryOf(it) === category && it.enabled } } == true
		if (rule != null) {
			val boxMode = rule.mode() == EspRenderMode.BOX
			styleChips[1].active = rule.kind() != EspTargetKind.BLOCK
			fillToggle.active = boxMode
			filterField.setHint(Component.literal(filterHint(rule.kind())))
			listOf(previewButton, soundField, volumeSlider, pitchSlider).forEach { it.active = rule.soundEnabled }
			soundField.setEditable(rule.soundEnabled)
		}
	}

	private fun layoutSheet(heading: (String) -> Unit, note: (String, Int) -> Unit, flow: (List<AbstractWidget>, Int, Int) -> Unit) {
		val chips = sheetWidgets.filterNot { it in sheetFooter || it === newCategoryChip }
		when (sheet) {
			Sheet.TEMPLATES -> {
				heading("NEW RULE")
				note("Pick a starting point. Everything can be changed afterwards.", XclipsenUiTokens.TEXT_MUTED)
				contextCategory()?.let { note("The rule goes into ${it.name}.", XclipsenUiTokens.TEXT_MUTED) }
				flow(chips, 140, TEMPLATE_HEIGHT)
				newCategoryChip?.let {
					heading("NEW CATEGORY")
					note("Group rules and switch them on or off together.", XclipsenUiTokens.TEXT_MUTED)
					flow(listOf(it), 140, TEMPLATE_HEIGHT)
				}
			}
			Sheet.ISLANDS -> {
				heading("ISLANDS")
				note("Nothing selected = every island. You are on: ${islandName(LocationTracker.currentIsland)}", XclipsenUiTokens.TEXT_MUTED)
				islandSearchField?.let { flow(listOf(it), 1, XclipsenUiTokens.CONTROL_HEIGHT) }
				val matches = islandChips.filter { (island, _) -> islandMatches(island, islandQuery) }.map { it.second }
				val pending = pendingIsland
				when {
					matches.isEmpty() -> note("No island matches \"${islandQuery.trim()}\".", XclipsenUiTokens.TEXT_ERROR)
					pending != null && selectedRule()?.islands?.contains(pending.name) == true -> note("${islandName(pending)} is already selected.", XclipsenUiTokens.TEXT_MUTED)
					pending != null -> note("Enter or Esc adds ${islandName(pending)}.", XclipsenUiTokens.TEXT_SUCCESS)
					else -> note("Type to filter. One match is picked for you.", XclipsenUiTokens.TEXT_MUTED)
				}
				flow(matches, 104, XclipsenUiTokens.CONTROL_HEIGHT)
			}
			Sheet.SKINS -> {
				heading("SKINS NEARBY")
				note("Click a skin to use it. Heads load from Mojang, so a few can stay blank at first.", XclipsenUiTokens.TEXT_MUTED)
				EspSkins.Group.entries.forEach { group ->
					val groupChips = skinChips.filter { it.first == group }.map { it.second }
					heading(group.displayName.uppercase(Locale.ROOT))
					if (groupChips.isEmpty()) note("None in sight.", XclipsenUiTokens.TEXT_MUTED) else flow(groupChips, 120, TEMPLATE_HEIGHT)
				}
			}
			Sheet.CATEGORY -> {
				heading("CATEGORY")
				note("Pick where this rule lives. Dragging it in the list works too.", XclipsenUiTokens.TEXT_MUTED)
				flow(chips, 120, XclipsenUiTokens.CONTROL_HEIGHT)
			}
			Sheet.CONDITIONS -> {
				val commissionChips = chips.filterIsInstance<XclipsenChipButton>()
				heading("COMMISSIONS")
				note("Active while any selected commission is unfinished. None = always.", XclipsenUiTokens.TEXT_MUTED)
				flow(commissionChips, 140, XclipsenUiTokens.CONTROL_HEIGHT)
				heading("EVENTS & ZONE")
				flow(chips.filterIsInstance<XclipsenToggleButton>(), 160, XclipsenUiTokens.CONTROL_HEIGHT)
			}
			Sheet.NONE -> Unit
		}
		flow(sheetFooter, 96, XclipsenUiTokens.CONTROL_HEIGHT)
	}

	private fun openSheet(target: Sheet) {
		if (sheet == target) {
			closeSheet()
			return
		}
		if (target != Sheet.TEMPLATES && selectedRule() == null) return
		colorPicker.close()
		confirmDelete = false
		if (sheet == Sheet.NONE) formScroll = editorScroll
		if (sheet == Sheet.ISLANDS) commitPendingIsland()
		sheet = target
		editorScroll = 0
		islandQuery = ""
		clearFocus()
		buildSheet()
		layoutAll()
		islandSearchField?.let { setFocused(it) }
	}

	/** Closing the island sheet keeps the island a search narrowed down to, so typing a name and pressing Esc adds it. */
	private fun closeSheet() {
		if (sheet == Sheet.NONE) return
		if (sheet == Sheet.ISLANDS) commitPendingIsland()
		clearSheetWidgets()
		sheet = Sheet.NONE
		editorScroll = formScroll
		clearFocus()
		layoutAll()
	}

	private fun clearSheetWidgets() {
		sheetWidgets.forEach(::removeWidget)
		sheetWidgets.clear()
		sheetFooter.clear()
		islandChips.clear()
		skinChips.clear()
		islandSearchField = null
		newCategoryChip = null
		pendingIsland = null
	}

	private fun buildSheet() {
		clearSheetWidgets()
		when (sheet) {
			Sheet.TEMPLATES -> {
				EspRuleTemplate.entries.forEach { template ->
					sheetChip(
						label = { template.displayName },
						press = { addRule(template.create()) },
						icon = { cachedIcon("template:${template.name}") { ItemStack(templateItem(template)) } },
						tooltip = template.description,
					)
				}
				newCategoryChip = sheetChip(
					label = { "Category" },
					press = { createCategory(null) },
					icon = { cachedIcon("category") { ItemStack(Items.CHEST) } },
					tooltip = "Create an empty category, then drag rules onto its header.",
				).also { it.active = categories.size < EspCategory.MAX_CATEGORIES }
				if (rules.isNotEmpty() || categories.isNotEmpty()) sheetFooter += sheetChip(label = { "Cancel" }, press = ::closeSheet)
			}
			Sheet.ISLANDS -> {
				val field = EditBox(font, 0, 0, 150, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Search islands"))
				field.setMaxLength(32)
				field.setHint(Component.literal("Type an island name"))
				field.value = islandQuery
				field.setResponder { value ->
					islandQuery = value
					updatePendingIsland()
					layoutAll()
				}
				sheetWidgets += field
				islandSearchField = addRenderableWidget(field)
				EspRule.selectableIslands.forEach { island ->
					islandChips += island to sheetChip(
						label = { islandName(island) },
						press = { selectedRule()?.let { if (!it.islands.remove(island.name)) it.islands += island.name } },
						selected = { selectedRule()?.islands?.contains(island.name) == true || pendingIsland == island },
					)
				}
				updatePendingIsland()
				sheetFooter += sheetChip(
					label = { "All islands" },
					press = {
						selectedRule()?.islands?.clear()
						islandSearchField?.value = ""
					},
					tooltip = "Clear the selection so the rule works everywhere.",
				)
				sheetFooter += sheetChip(label = { "Done" }, press = ::closeSheet, style = XclipsenChipButton.Style.PRIMARY)
			}
			Sheet.SKINS -> {
				EspSkins.nearbySkins().forEach { sample ->
					skinChips += sample.group to sheetChip(
						label = { sample.label },
						press = { pickSkin(sample) },
						selected = { selectedRule()?.filterValue == sample.texture },
						icon = { cachedIcon("skin:${sample.texture}") { EspSkins.headStack(sample.texture) } },
						tooltip = "${sample.label} · ${"%.0f".format(sample.distance)} blocks away · texture ${sample.texture.take(16)}…",
					)
				}
				sheetFooter += sheetChip(label = { "Refresh" }, press = ::buildSheet, tooltip = "Look again for skins around you.")
				sheetFooter += sheetChip(label = { "Done" }, press = ::closeSheet, style = XclipsenChipButton.Style.PRIMARY)
			}
			Sheet.CATEGORY -> {
				sheetChip(
					label = { "No category" },
					press = { selectedRule()?.let { moveRuleTo(it, null, null) } },
					selected = { selectedRule()?.let(::categoryOf) == null },
				)
				categories.forEach { category ->
					sheetChip(
						label = { category.name },
						press = { selectedRule()?.let { moveRuleTo(it, category, null) } },
						selected = { selectedRule()?.let(::categoryOf) === category },
					)
				}
				if (categories.size < EspCategory.MAX_CATEGORIES) {
					sheetFooter += sheetChip(label = { "+ New category" }, press = { createCategory(selectedRule()) })
				}
				sheetFooter += sheetChip(label = { "Done" }, press = ::closeSheet, style = XclipsenChipButton.Style.PRIMARY)
			}
			Sheet.CONDITIONS -> {
				val commissions = (EspRule.selectableCommissions + selectedRule()?.commissions.orEmpty()).distinct()
				commissions.forEach { commission ->
					sheetChip(
						label = { commission },
						press = { selectedRule()?.let { if (!it.commissions.remove(commission)) it.commissions += commission } },
						selected = { selectedRule()?.commissions?.contains(commission) == true },
					)
				}
				sheetToggle("Only during Goblin Raid", { it.goblinRaidRequired }, { rule, value -> rule.goblinRaidRequired = value })
				sheetToggle("Only during Raffle", { it.raffleRequired }, { rule, value -> rule.raffleRequired = value })
				sheetToggle(
					"Zone of active commission",
					{ it.zoneSpecific },
					{ rule, value -> rule.zoneSpecific = value },
					"Only while you stand in the Dwarven Mines zone named by an unfinished commission.",
				)
				sheetFooter += sheetChip(
					label = { "Clear" },
					press = {
						selectedRule()?.let {
							it.commissions.clear()
							it.goblinRaidRequired = false
							it.raffleRequired = false
							it.zoneSpecific = false
						}
					},
				)
				sheetFooter += sheetChip(label = { "Done" }, press = ::closeSheet, style = XclipsenChipButton.Style.PRIMARY)
			}
			Sheet.NONE -> Unit
		}
	}

	private fun loadSelectedRule() {
		val rule = selectedRule() ?: return
		loadingFields = true
		nameField.value = rule.name
		filterField.value = if (rule.kind() == EspTargetKind.HYPIXEL_MOB) "" else rule.filterValue
		colorField.value = rule.colorHex
		soundField.value = rule.soundId
		loadingFields = false
		colorField.setTextColor(XclipsenUiTokens.TEXT_PRIMARY)
		soundField.setTextColor(if (isKnownSound(rule.soundId)) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
		listOf(rangeSlider, limitSlider, volumeSlider, pitchSlider).forEach(XclipsenSlider::syncFromSource)
		listOf(nameField, filterField, colorField, soundField).forEach { it.moveCursorToStart(false) }
	}

	private fun loadSelectedCategory() {
		val category = selectedCategory ?: return
		loadingFields = true
		categoryNameField.value = category.name
		loadingFields = false
		categoryNameError = null
		categoryNameField.setTextColor(XclipsenUiTokens.TEXT_PRIMARY)
		categoryNameField.moveCursorToStart(false)
	}

	private fun selectRule(index: Int) {
		if (index !in rules.indices) return
		if (index != selectedIndex || selectedCategory != null) {
			selectedIndex = index
			selectedCategory = null
			confirmDelete = false
			editorScroll = 0
			formScroll = 0
			colorPicker.close()
			if (sheet != Sheet.NONE) closeSheetSilently()
			loadSelectedRule()
		}
		ensureSelectedVisible()
		layoutAll()
	}

	private fun selectCategory(category: EspCategory) {
		if (selectedCategory !== category) {
			selectedCategory = category
			selectedIndex = -1
			confirmDelete = false
			editorScroll = 0
			formScroll = 0
			colorPicker.close()
			if (sheet != Sheet.NONE) closeSheetSilently()
			loadSelectedCategory()
		}
		layoutAll()
	}

	private fun selectKind(kind: EspTargetKind) {
		val rule = selectedRule() ?: return
		val previous = rule.kind()
		if (previous == kind) return
		val previousFilter = rule.filterValue
		rule.targetKind = kind
		rule.filterValue = when {
			kind == EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.GOBLIN.id
			kind == EspTargetKind.NAME || kind == EspTargetKind.PLAYER -> ""
			previous in REGISTRY_KINDS && previousFilter.isNotBlank() && EspRule.isValidRegistryFilter(kind, previousFilter) -> previousFilter
			else -> ""
		}
		if (kind == EspTargetKind.BLOCK) {
			rule.maxDistance = EspRule.BLOCK_DEFAULT_DISTANCE
			rule.maxResults = EspRule.BLOCK_DEFAULT_RESULTS
			rule.renderMode = EspRenderMode.BOX
		} else if (previous == EspTargetKind.BLOCK) {
			rule.maxDistance = EspRule.ENTITY_DEFAULT_DISTANCE
			rule.maxResults = EspRule.ENTITY_DEFAULT_RESULTS
		}
		if (rule.name == "New ${previous.displayName} Rule") rule.name = "New ${kind.displayName} Rule"
		loadSelectedRule()
	}

	private fun addRule(rule: EspRule) {
		if (rules.size >= EspRule.MAX_RULES) {
			setStatus("Maximum of ${EspRule.MAX_RULES} rules reached.", error = true)
			return
		}
		contextCategory()?.let {
			rule.category = it.name
			it.collapsed = false
		}
		rules += rule
		regroup()
		selectedIndex = rules.indexOf(rule)
		selectedCategory = null
		sheet = Sheet.NONE
		editorScroll = 0
		formScroll = 0
		confirmDelete = false
		setStatus("Added ${rule.name}.", error = false)
		rebuildWidgets()
		ensureSelectedVisible()
		layoutAll()
		setFocused(nameField)
	}

	private fun duplicateRule() {
		val rule = selectedRule() ?: return
		if (rules.size >= EspRule.MAX_RULES) return
		rules.add(selectedIndex + 1, EspRule.duplicate(rule))
		selectedIndex++
		confirmDelete = false
		rebuildWidgets()
		ensureSelectedVisible()
		layoutAll()
	}

	private fun deleteRule() {
		val rule = selectedRule() ?: return
		if (!confirmDelete) {
			confirmDelete = true
			return
		}
		rules.removeAt(selectedIndex)
		selectedIndex = selectedIndex.coerceAtMost(rules.lastIndex)
		confirmDelete = false
		closeSheetSilently()
		if (rules.isEmpty()) sheet = Sheet.TEMPLATES
		setStatus("Deleted ${rule.name}.", error = false)
		rebuildWidgets()
		ensureSelectedVisible()
		layoutAll()
	}

	private fun closeSheetSilently() {
		clearSheetWidgets()
		sheet = Sheet.NONE
	}

	private fun categoryOf(rule: EspRule): EspCategory? = EspCategory.find(categories, rule.category)

	/** The category a new rule lands in: the selected category, or the one of the selected rule. */
	private fun contextCategory(): EspCategory? = selectedCategory ?: selectedRule()?.let(::categoryOf)

	/** Keeps [rules] in list order so the higher rule still wins exactly as the list shows it. */
	private fun regroup() {
		val selected = selectedRule()
		val ordered = EspCategory.ordered(rules, categories)
		rules.clear()
		rules += ordered
		selectedIndex = selected?.let(rules::indexOf) ?: -1
	}

	/** Moves [rule] into [category] right before [before], or to the end of that category without one. */
	private fun moveRuleTo(rule: EspRule, category: EspCategory?, before: EspRule?) {
		if (before === rule) return
		val selected = selectedRule()
		rules.remove(rule)
		rule.category = category?.name.orEmpty()
		rules.add(before?.let(rules::indexOf)?.takeIf { it >= 0 } ?: rules.size, rule)
		regroup()
		selectedIndex = selected?.let(rules::indexOf) ?: -1
		layoutAll()
	}

	private fun moveCategoryTo(category: EspCategory, position: Int) {
		val from = categories.indexOf(category)
		if (from < 0) return
		val target = (if (position > from) position - 1 else position).coerceIn(0, categories.lastIndex)
		if (target == from) return
		categories.add(target, categories.removeAt(from))
		regroup()
		layoutAll()
	}

	private fun moveSelected(offset: Int) {
		when (val target = moveTarget(offset)) {
			is Drop.IntoCategory -> selectedRule()?.let { moveRuleTo(it, target.category, target.before) }
			is Drop.CategoryAt -> selectedCategory?.let { moveCategoryTo(it, target.position) }
			null -> return
		}
		ensureSelectedVisible()
		layoutAll()
	}

	/** Where the arrow buttons move the selection: past the neighbouring row, crossing into the next category at its edge. */
	private fun moveTarget(offset: Int): Drop? {
		selectedCategory?.let { category ->
			val index = categories.indexOf(category)
			val target = index + if (offset < 0) -1 else 2
			return if (index >= 0 && target in 0..categories.size && (offset < 0 || index < categories.lastIndex)) Drop.CategoryAt(target, -1) else null
		}
		val rule = selectedRule() ?: return null
		val position = listEntries.indexOfFirst { it is ListEntry.RuleRow && rules.getOrNull(it.index) === rule }
		if (position < 0) return null
		return if (offset < 0) {
			if (position == 0 || (position == 1 && listEntries[0] is ListEntry.Header)) null else ruleDropAtGap(position - 1)
		} else {
			if (position >= listEntries.lastIndex) null else ruleDropAtGap(position + 2)
		}
	}

	private fun createCategory(assign: EspRule?) {
		if (categories.size >= EspCategory.MAX_CATEGORIES) {
			setStatus("Maximum of ${EspCategory.MAX_CATEGORIES} categories reached.", error = true)
			return
		}
		val name = generateSequence(categories.size + 1) { it + 1 }.map { "Category $it" }.first { EspCategory.find(categories, it) == null }
		val category = EspCategory.named(name)
		categories += category
		assign?.let { it.category = name }
		regroup()
		closeSheetSilently()
		selectedCategory = null
		selectCategory(category)
		ensureSelectedVisible()
		layoutAll()
		setFocused(categoryNameField)
		categoryNameField.moveCursorToEnd(false)
		categoryNameField.setHighlightPos(0)
		setStatus(if (assign != null) "Moved ${assign.name} into $name. Name the category." else "Added $name. Name it, then drag rules onto it.", error = false)
	}

	private fun renameCategory(value: String) {
		val category = selectedCategory ?: return
		val name = EspRule.cleanText(value, EspCategory.MAX_NAME_LENGTH)
		categoryNameError = when {
			name.isBlank() -> "Category name is required."
			categories.any { it !== category && it.name.equals(name, ignoreCase = true) } -> "Another category already uses that name."
			else -> null
		}
		categoryNameField.setTextColor(if (categoryNameError == null) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
		if (categoryNameError == null) {
			rules.filter { categoryOf(it) === category }.forEach { it.category = name }
			category.name = name
		}
		layoutAll()
	}

	private fun setCategoryRules(enabled: Boolean) {
		val category = selectedCategory ?: return
		rules.filter { categoryOf(it) === category }.forEach { it.enabled = enabled }
		if (enabled) category.enabled = true
	}

	private fun deleteCategory() {
		val category = selectedCategory ?: return
		if (!confirmDelete) {
			confirmDelete = true
			return
		}
		val members = rules.filter { categoryOf(it) === category }
		members.forEach { it.category = "" }
		categories.remove(category)
		regroup()
		selectedCategory = null
		confirmDelete = false
		members.firstOrNull()?.let { selectRule(rules.indexOf(it)) }
		setStatus("Deleted ${category.name}. Its ${members.size} rule${if (members.size == 1) "" else "s"} kept.", error = false)
		layoutAll()
	}

	private fun toggleCollapsed(category: EspCategory?) {
		if (category == null) uncategorizedCollapsed = !uncategorizedCollapsed else category.collapsed = !category.collapsed
		layoutAll()
	}

	private fun buildListEntries(): List<ListEntry> {
		val query = ruleQuery.trim().lowercase(Locale.ROOT)
		val searching = query.isNotEmpty()
		val entries = ArrayList<ListEntry>()
		fun section(category: EspCategory?) {
			val members = rules.indices.filter { categoryOf(rules[it]) === category }
			val shown = if (searching) members.filter { ruleMatches(rules[it], query) } else members
			if (searching && shown.isEmpty()) return
			if (category != null || categories.isNotEmpty()) entries += ListEntry.Header(category, members.size)
			val collapsed = !searching && (category?.collapsed ?: uncategorizedCollapsed)
			if (!collapsed) shown.forEach { entries += ListEntry.RuleRow(it) }
		}
		section(null)
		categories.forEach(::section)
		return entries
	}

	private fun ruleMatches(rule: EspRule, query: String): Boolean =
		rule.name.lowercase(Locale.ROOT).contains(query) ||
			ruleSubtitle(rule).lowercase(Locale.ROOT).contains(query) ||
			rule.category.lowercase(Locale.ROOT).contains(query)

	private fun armDrag(mouseX: Int, mouseY: Int) {
		val row = listRows.firstOrNull { it.visible && it.isMouseOver(mouseX.toDouble(), mouseY.toDouble()) } ?: return
		if (mouseX >= row.switchLeft() - 4) return
		drag = when (val entry = row.entry()) {
			is ListEntry.RuleRow -> rules.getOrNull(entry.index)?.let { DragState(rule = it, category = null, startX = mouseX, startY = mouseY) }
			is ListEntry.Header -> entry.category?.takeIf { ruleQuery.isBlank() }?.let { DragState(rule = null, category = it, startX = mouseX, startY = mouseY) }
			null -> null
		}
	}

	private fun finishDrag(state: DragState) {
		val target = dropTarget(state) ?: return
		val rule = state.rule
		val category = state.category
		when {
			rule != null && target is Drop.IntoCategory -> {
				val before = categoryOf(rule)
				moveRuleTo(rule, target.category, target.before)
				if (before !== target.category) setStatus("Moved ${rule.name} to ${target.category?.name ?: "Uncategorized"}.", error = false)
			}
			category != null && target is Drop.CategoryAt -> moveCategoryTo(category, target.position)
		}
	}

	/** The row slot under the cursor, clamped to the list so dragging past its edge still targets the first or last row. */
	private fun dropTarget(state: DragState): Drop? {
		val b = bounds()
		val relativeY = (state.mouseY - b.listTop).coerceIn(0, visibleRuleRows(b) * ROW_PITCH - 1)
		val entryIndex = listScroll + relativeY / ROW_PITCH
		val upperHalf = relativeY % ROW_PITCH < ROW_PITCH / 2
		val entry = listEntries.getOrNull(entryIndex)
		if (state.category != null) {
			val section = when (entry) {
				is ListEntry.Header -> if (upperHalf && entry.category != null) return Drop.CategoryAt(categories.indexOf(entry.category), entryIndex) else entry.category
				is ListEntry.RuleRow -> categoryOf(rules[entry.index])
				null -> return Drop.CategoryAt(categories.size, listEntries.size)
			}
			val position = if (section == null) 0 else categories.indexOf(section) + 1
			val line = categories.getOrNull(position)
				?.let { next -> listEntries.indexOfFirst { it is ListEntry.Header && it.category === next } }
				?.takeIf { it >= 0 } ?: listEntries.size
			return Drop.CategoryAt(position, line)
		}
		return when (entry) {
			is ListEntry.Header -> Drop.IntoCategory(entry.category, null, gap = -1, header = entryIndex)
			is ListEntry.RuleRow -> ruleDropAtGap(if (upperHalf) entryIndex else entryIndex + 1)
			null -> ruleDropAtGap(listEntries.size)
		}
	}

	/** A drop between row `gap - 1` and row `gap` joins the group of the row above it. */
	private fun ruleDropAtGap(gap: Int): Drop.IntoCategory {
		val previous = listEntries.getOrNull(gap - 1)
		val category = when (previous) {
			is ListEntry.Header -> previous.category
			is ListEntry.RuleRow -> categoryOf(rules[previous.index])
			null -> null
		}
		if (previous is ListEntry.Header && (previous.category?.collapsed ?: uncategorizedCollapsed) && ruleQuery.isBlank()) {
			return Drop.IntoCategory(category, null, gap = -1, header = gap - 1)
		}
		val before = (listEntries.getOrNull(gap) as? ListEntry.RuleRow)?.let { rules[it.index] }?.takeIf { categoryOf(it) === category }
		return Drop.IntoCategory(category, before, gap = gap, header = -1)
	}

	private fun drawDropIndicator(context: GuiGraphicsExtractor, b: Layout) {
		val state = drag?.takeIf { it.active } ?: return
		val target = dropTarget(state) ?: return
		val (gap, header) = when (target) {
			is Drop.IntoCategory -> target.gap to target.header
			is Drop.CategoryAt -> target.line to -1
		}
		context.enableScissor(b.left, b.listTop - 2, b.listRight, b.listBottom + 2)
		if (header >= 0) {
			val top = b.listTop + (header - listScroll) * ROW_PITCH
			context.outline(b.left + 4, top, b.listRight - b.left - 12, RULE_ROW_HEIGHT, XclipsenUiTokens.ACCENT)
		} else if (gap >= 0) {
			val y = b.listTop + (gap - listScroll) * ROW_PITCH - 1
			context.fill(b.left + 4, y - 1, b.listRight - 8, y + 1, XclipsenUiTokens.ACCENT)
		}
		context.disableScissor()
	}

	private fun drawDragGhost(context: GuiGraphicsExtractor) {
		val state = drag?.takeIf { it.active } ?: return
		val label = state.rule?.name ?: state.category?.name ?: return
		val text = XclipsenControlRenderer.trimToWidth(font, label, 140)
		val left = state.mouseX + 8
		val top = state.mouseY + 4
		context.fill(left, top, left + font.width(text) + 10, top + 14, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(left + 1, top + 1, left + font.width(text) + 9, top + 13, XclipsenUiTokens.SURFACE_POPUP)
		context.text(font, text, left + 5, top + 3, XclipsenUiTokens.TEXT_WHITE, false)
	}

	private fun islandMatches(island: IslandType, query: String): Boolean {
		val needle = query.trim().lowercase(Locale.ROOT)
		if (needle.isEmpty()) return true
		val name = islandName(island).lowercase(Locale.ROOT)
		val initials = name.split(' ').joinToString("") { it.take(1) }
		return name.contains(needle) || initials.startsWith(needle.replace(" ", ""))
	}

	private fun updatePendingIsland() {
		pendingIsland = if (islandQuery.isBlank()) null else EspRule.selectableIslands.filter { islandMatches(it, islandQuery) }.singleOrNull()
	}

	/** Adds the island a search narrowed down to; returns whether the search had exactly one match. */
	private fun commitPendingIsland(): Boolean {
		val island = pendingIsland ?: return false
		val rule = selectedRule() ?: return false
		if (island.name !in rule.islands) {
			rule.islands += island.name
			setStatus("Added ${islandName(island)} to ${rule.name}.", error = false)
		}
		pendingIsland = null
		return true
	}

	/**
	 * Saves the working copy unless it is unchanged. Enabled rules that are still incomplete, and block rules over the
	 * limit, are switched off rather than blocking the save; the notes go to chat when closing and to the status line otherwise.
	 */
	private fun persist(closing: Boolean): Boolean {
		if (snapshot() == savedSnapshot) return true
		val notes = ArrayList<String>()
		rules.filter { it.enabled && it.validationError() != null }.forEach { rule ->
			notes += "${rule.name.ifBlank { "Unnamed rule" }} was switched off: ${rule.validationError()}"
			rule.enabled = false
		}
		val ordered = EspCategory.ordered(rules, categories)
		val extraBlocks = ordered.filter { it.enabled && it.kind() == EspTargetKind.BLOCK }.drop(EspRule.MAX_ACTIVE_BLOCK_RULES)
		if (extraBlocks.isNotEmpty()) {
			extraBlocks.forEach { it.enabled = false }
			notes += "Only ${EspRule.MAX_ACTIVE_BLOCK_RULES} block rules may be on; switched off: ${extraBlocks.joinToString { it.name }}"
		}
		val candidate = mod.config().copy()
		candidate.espModuleEnabled = moduleEnabled
		val normalizedRules = EspRule.normalizeRules(rules)
		candidate.espCategories = EspCategory.normalize(categories, normalizedRules)
		candidate.espRules = EspCategory.ordered(normalizedRules, candidate.espCategories)
		try {
			mod.saveAndApplyConfig(candidate)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save Custom ESP rules", exception)
			setStatus("Failed to save ESP rules.", error = true)
			return false
		}
		savedSnapshot = snapshot()
		(parent as? XclipsenConfigRefreshable)?.refreshAfterExternalConfigChange()
		if (notes.isNotEmpty()) {
			if (closing) {
				notes.forEach { minecraft.player?.sendSystemMessage(Component.literal("Custom ESP: $it").withStyle(ChatFormatting.YELLOW)) }
			} else {
				setStatus(notes.joinToString(" · "), error = true)
			}
		}
		layoutAll()
		return true
	}

	private fun previewSound() {
		val rule = selectedRule() ?: return
		XclipsenSoundPickerRenderer.preview(rule.soundId, rule.soundVolume, rule.soundPitch)
	}

	private fun setStatus(message: String, error: Boolean) {
		status = message
		statusError = error
	}

	/** Scrolls the list to the selected rule or category, opening a collapsed category that hides the selected rule. */
	private fun ensureSelectedVisible() {
		val rule = selectedRule()
		val category = selectedCategory
		if (rule == null && category == null) return
		if (rule != null) {
			categoryOf(rule)?.collapsed = false
			if (categoryOf(rule) == null) uncategorizedCollapsed = false
		}
		listEntries = buildListEntries()
		val position = listEntries.indexOfFirst {
			(it is ListEntry.RuleRow && rule != null && rules.getOrNull(it.index) === rule) || (it is ListEntry.Header && category != null && it.category === category)
		}
		if (position < 0) return
		val visible = visibleRuleRows(bounds())
		if (position < listScroll) listScroll = position
		if (position >= listScroll + visible) listScroll = position - visible + 1
	}

	private fun activeSuggestionField(): EditBox? {
		val rule = selectedRule() ?: return null
		if (sheet != Sheet.NONE || colorPicker.isOpen) return null
		return when {
			filterField.isFocused && filterField.visible && rule.kind() in REGISTRY_KINDS -> filterField
			soundField.isFocused && soundField.visible && soundField.active -> soundField
			else -> null
		}
	}

	private fun visibleSuggestions(): List<Suggestion> {
		val field = activeSuggestionField() ?: return emptyList()
		val kind = selectedRule()?.kind() ?: return emptyList()
		val key = "${if (field === soundField) "sound" else kind.name}|${field.value}"
		if (key != suggestionKey) {
			suggestionKey = key
			suggestionValues = if (field === soundField) {
				XclipsenSoundPickerRenderer.suggestions(field.value, MAX_SUGGESTIONS).map { Suggestion(it.id, it.name, null) }
			} else {
				registrySuggestions(kind, field.value)
			}
			suggestionIndex = suggestionIndex.coerceAtMost(suggestionValues.lastIndex)
		}
		val current = if (field === soundField) field.value.trim() else EspRule.normalizeRegistryText(field.value)
		return if (suggestionValues.any { it.value == current }) emptyList() else suggestionValues
	}

	private fun registrySuggestions(kind: EspTargetKind, raw: String): List<Suggestion> {
		val query = raw.trim().lowercase(Locale.ROOT).removePrefix("minecraft:")
		val ids: Sequence<Identifier> = when (kind) {
			EspTargetKind.MOB -> BuiltInRegistries.ENTITY_TYPE.keySet().asSequence()
			EspTargetKind.DROPPED_ITEM -> BuiltInRegistries.ITEM.keySet().asSequence()
			EspTargetKind.BLOCK -> BuiltInRegistries.BLOCK.keySet().asSequence()
			EspTargetKind.DISPLAY -> (BuiltInRegistries.BLOCK.keySet().asSequence() + BuiltInRegistries.ITEM.keySet().asSequence()).distinct()
			else -> emptySequence()
		}
		return ids
			.filter { query.isEmpty() || it.path.contains(query) || it.toString().contains(query) }
			.sortedWith(compareBy<Identifier>({ !it.path.startsWith(query) }, { it.path.length }, { it.toString() }))
			.take(MAX_SUGGESTIONS)
			.map { id ->
				val value = id.toString()
				Suggestion(value, if (id.namespace == "minecraft") id.path else value, cachedIcon("${kind.name}|$value") { resolveIcon(kind, value) })
			}
			.toList()
	}

	private fun suggestionBounds(field: EditBox, count: Int): XclipsenPickerBounds {
		val height = count * SUGGESTION_ROW_HEIGHT + 2
		val below = field.bottom + 1
		val top = if (below + height <= this.height - XclipsenUiTokens.SCREEN_MARGIN) below else (field.y - 1 - height).coerceAtLeast(0)
		return XclipsenPickerBounds(field.x, top, field.right, top + height)
	}

	private fun drawSuggestions(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
		val suggestions = visibleSuggestions()
		val field = activeSuggestionField() ?: return
		if (suggestions.isEmpty()) return
		val popup = suggestionBounds(field, suggestions.size)
		context.fill(popup.left, popup.top, popup.right, popup.bottom, XclipsenUiTokens.BORDER_SUBTLE)
		context.fill(popup.left + 1, popup.top + 1, popup.right - 1, popup.bottom - 1, XclipsenUiTokens.SURFACE_POPUP)
		suggestions.forEachIndexed { index, suggestion ->
			val top = popup.top + 1 + index * SUGGESTION_ROW_HEIGHT
			val hovered = mouseX in popup.left until popup.right && mouseY in top until top + SUGGESTION_ROW_HEIGHT
			if (hovered || index == suggestionIndex) context.fill(popup.left + 1, top, popup.right - 1, top + SUGGESTION_ROW_HEIGHT, XclipsenUiTokens.SURFACE_HOVER)
			if (index == suggestionIndex) context.fill(popup.left + 1, top, popup.left + 3, top + SUGGESTION_ROW_HEIGHT, XclipsenUiTokens.ACCENT)
			var textLeft = popup.left + 6
			suggestion.icon?.let {
				context.item(it, popup.left + 4, top)
				textLeft = popup.left + 24
			}
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, suggestion.label, popup.right - textLeft - 4),
				textLeft,
				top + 4,
				if (hovered || index == suggestionIndex) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY,
				false,
			)
		}
	}

	private fun handleSuggestionClick(mouseX: Int, mouseY: Int): Boolean {
		val suggestions = visibleSuggestions()
		val field = activeSuggestionField() ?: return false
		if (suggestions.isEmpty()) return false
		val popup = suggestionBounds(field, suggestions.size)
		if (!popup.contains(mouseX, mouseY)) return false
		val suggestion = suggestions.getOrNull((mouseY - popup.top - 1) / SUGGESTION_ROW_HEIGHT) ?: return true
		applySuggestion(suggestion)
		return true
	}

	private fun applySuggestion(suggestion: Suggestion) {
		val field = activeSuggestionField() ?: return
		field.value = suggestion.value
		field.moveCursorToEnd(false)
		suggestionIndex = -1
		if (field === soundField) previewSound()
		layoutAll()
	}

	private fun colorPopupBounds(): XclipsenPickerBounds {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val popupWidth = COLOR_POPUP_WIDTH.coerceAtMost(width - margin * 2)
		val popupHeight = COLOR_POPUP_HEIGHT.coerceAtMost(height - margin * 2)
		val left = colorButton.x.coerceIn(margin, (width - margin - popupWidth).coerceAtLeast(margin))
		val below = colorButton.bottom + 4
		val top = if (below + popupHeight <= height - margin) below else (colorButton.y - 4 - popupHeight).coerceAtLeast(margin)
		return XclipsenPickerBounds(left, top, left + popupWidth, top + popupHeight)
	}

	private fun bounds(): Layout {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val frameLeft = margin
		val frameRight = (width - margin).coerceAtLeast(frameLeft + 300)
		val top = margin
		val frameBottom = (height - margin).coerceAtLeast(top + 200)
		val left = frameLeft + PANE_INSET
		val right = frameRight - PANE_INSET
		val headerBottom = top + XclipsenScreenChrome.HEADER_HEIGHT
		val footerTop = frameBottom - XclipsenScreenChrome.FOOTER_HEIGHT
		val totalWidth = right - left
		val listWidth = (totalWidth * 0.3).toInt().coerceIn(140, 230).coerceAtMost(totalWidth - 160)
		val bodyTop = headerBottom + PANE_INSET
		val bodyBottom = footerTop - PANE_INSET
		return Layout(
			frameLeft = frameLeft,
			frameRight = frameRight,
			frameBottom = frameBottom,
			left = left,
			right = right,
			top = top,
			headerBottom = headerBottom,
			bodyTop = bodyTop,
			bodyBottom = bodyBottom,
			footerTop = footerTop,
			listRight = left + listWidth,
			listTop = bodyTop + 24,
			listBottom = bodyBottom - XclipsenUiTokens.CONTROL_HEIGHT - 8,
			editorLeft = left + listWidth + 6,
			editorTop = bodyTop + 4,
			editorBottom = bodyBottom - 4,
		)
	}

	private fun visibleRuleRows(b: Layout): Int = ((b.listBottom - b.listTop + RULE_ROW_GAP) / ROW_PITCH).coerceAtLeast(1)

	private fun selectedRule(): EspRule? = rules.getOrNull(selectedIndex)

	private fun islandSummary(): String {
		val islands = selectedRule()?.islands.orEmpty()
		return when (islands.size) {
			0 -> "All"
			1 -> islandName(islands.first())
			else -> "${islandName(islands.first())} +${islands.size - 1}"
		}
	}

	private fun conditionSummary(): String {
		val rule = selectedRule() ?: return "Always"
		val conditions = buildList {
			addAll(rule.commissions)
			if (rule.goblinRaidRequired) add("Goblin Raid")
			if (rule.raffleRequired) add("Raffle")
			if (rule.zoneSpecific) add("Zone")
		}
		return when (conditions.size) {
			0 -> "Always"
			1 -> conditions.first()
			else -> "${conditions.size} conditions"
		}
	}

	/** Uses a nearby skin for the selected rule; a still default rule name takes the skin's label. */
	private fun pickSkin(sample: EspSkins.Sample) {
		val rule = selectedRule() ?: return
		rule.filterValue = sample.texture
		if (rule.name == "New ${EspTargetKind.SKIN.displayName} Rule" || rule.name.isBlank()) rule.name = EspRule.cleanText(sample.label, EspRule.MAX_NAME_LENGTH)
		closeSheet()
		loadSelectedRule()
		setStatus("Using the skin of ${sample.label}.", error = false)
	}

	private fun ruleSubtitle(rule: EspRule): String {
		val target = when (rule.kind()) {
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(rule.filterValue)?.displayName ?: "?"
			EspTargetKind.NAME -> "\"${rule.filterValue}\""
			EspTargetKind.PLAYER -> "all"
			EspTargetKind.SKIN -> rule.filterValue.take(SKIN_SUBTITLE_CHARS).ifBlank { "?" }
			EspTargetKind.MOB -> rule.filterValue.removePrefix("minecraft:").ifBlank { "all" }
			else -> rule.filterValue.removePrefix("minecraft:").ifBlank { "?" }
		}
		return "${rule.kind().displayName} · $target"
	}

	private fun isKnownSound(raw: String): Boolean = Identifier.tryParse(raw.trim())?.toString() == SoundCatalog.normalizeSoundId(raw)

	private fun maxDistanceFor(rule: EspRule?): Int = if (rule?.kind() == EspTargetKind.BLOCK) EspRule.BLOCK_MAX_DISTANCE else EspRule.ENTITY_MAX_DISTANCE

	private fun maxResultsFor(rule: EspRule?): Int = if (rule?.kind() == EspTargetKind.BLOCK) EspRule.BLOCK_MAX_RESULTS else EspRule.ENTITY_MAX_RESULTS

	private fun filterHint(kind: EspTargetKind): String = when (kind) {
		EspTargetKind.NAME -> "Text to look for, e.g. Goblin"
		EspTargetKind.MOB -> "Empty = every mob, or e.g. zombie"
		EspTargetKind.DROPPED_ITEM -> "Item ID, e.g. paper"
		EspTargetKind.BLOCK -> "Block ID, e.g. polished_diorite"
		EspTargetKind.DISPLAY -> "Block or item ID, e.g. player_head"
		EspTargetKind.SKIN -> "Texture ID or textures.minecraft.net URL"
		else -> ""
	}

	private fun matchModeLabel(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "Contains"
		EspNameMatchMode.EXACT -> "Exact"
		EspNameMatchMode.STARTS_WITH -> "Starts with"
	}

	private fun islandName(raw: String): String = IslandType.entries.firstOrNull { it.name == raw }?.let(::islandName) ?: raw

	private fun islandName(island: IslandType): String = island.name.lowercase(Locale.ROOT)
		.split('_')
		.joinToString(" ") { part -> part.replaceFirstChar { it.titlecase(Locale.ROOT) } }

	private fun cachedIcon(key: String, create: () -> ItemStack): ItemStack {
		iconCache[key]?.let { return it }
		if (iconCache.size >= MAX_CACHED_ICONS) iconCache.clear()
		return create().also { iconCache[key] = it }
	}

	private fun ruleIcon(rule: EspRule): ItemStack = cachedIcon("${rule.kind().name}|${rule.filterValue}") { resolveIcon(rule.kind(), rule.filterValue) }

	private fun resolveIcon(kind: EspTargetKind, filter: String): ItemStack {
		if (kind == EspTargetKind.SKIN) return if (EspSkins.isTextureId(filter)) EspSkins.headStack(filter) else ItemStack(kindItem(kind))
		val id = Identifier.tryParse(filter)
		val item: Item? = when (kind) {
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(filter)?.let(::groupItem)
			EspTargetKind.MOB -> id?.takeIf(BuiltInRegistries.ENTITY_TYPE::containsKey)
				?.let { SpawnEggItem.byId(BuiltInRegistries.ENTITY_TYPE.getValue(it)).map { holder -> holder.value() }.orElse(null) }
			EspTargetKind.DROPPED_ITEM -> id?.takeIf(BuiltInRegistries.ITEM::containsKey)?.let { BuiltInRegistries.ITEM.getValue(it) }
			EspTargetKind.BLOCK -> id?.takeIf(BuiltInRegistries.BLOCK::containsKey)?.let { BuiltInRegistries.BLOCK.getValue(it).asItem() }
			EspTargetKind.DISPLAY -> id?.let {
				when {
					BuiltInRegistries.ITEM.containsKey(it) -> BuiltInRegistries.ITEM.getValue(it)
					BuiltInRegistries.BLOCK.containsKey(it) -> BuiltInRegistries.BLOCK.getValue(it).asItem()
					else -> null
				}
			}
			else -> null
		}
		return ItemStack(item?.takeIf { it != Items.AIR } ?: kindItem(kind))
	}

	private fun kindItem(kind: EspTargetKind): Item = when (kind.canonical()) {
		EspTargetKind.HYPIXEL_MOB -> Items.NETHER_STAR
		EspTargetKind.NAME -> Items.NAME_TAG
		EspTargetKind.MOB -> Items.ZOMBIE_HEAD
		EspTargetKind.PLAYER -> Items.PLAYER_HEAD
		EspTargetKind.DROPPED_ITEM -> Items.DIAMOND
		EspTargetKind.BLOCK -> Items.GRASS_BLOCK
		EspTargetKind.SKIN -> Items.PAINTING
		else -> Items.ITEM_FRAME
	}

	private fun groupItem(group: EspHypixelMobGroup): Item = when (group) {
		EspHypixelMobGroup.GOBLIN -> Items.GOLD_NUGGET
		EspHypixelMobGroup.PESTS -> Items.SILVERFISH_SPAWN_EGG
	}

	private fun templateItem(template: EspRuleTemplate): Item = when (template) {
		EspRuleTemplate.BLANK -> Items.PAPER
		EspRuleTemplate.GOBLINS -> Items.GOLD_NUGGET
		EspRuleTemplate.PESTS -> Items.SILVERFISH_SPAWN_EGG
		EspRuleTemplate.TITANIUM -> Items.POLISHED_DIORITE
		EspRuleTemplate.PLAYERS -> Items.PLAYER_HEAD
	}

	/**
	 * One slot of the rule list showing whichever entry is scrolled into it. Rule rows select on click and toggle at the
	 * switch; category headers collapse at the arrow or on double-click, select otherwise, and switch the whole category.
	 */
	private inner class ListRowButton(val slot: Int) : AbstractButton(0, 0, 100, RULE_ROW_HEIGHT, Component.empty()) {
		init {
			setTooltip(Tooltip.create(Component.literal("Drag to reorder or to move a rule into a category.")))
			setTooltipDelay(Duration.ofMillis(ROW_TOOLTIP_DELAY_MS))
		}

		fun entry(): ListEntry? = listEntries.getOrNull(listScroll + slot)

		fun switchLeft(): Int = right - XclipsenControlRenderer.SWITCH_WIDTH - 6

		override fun onPress(input: InputWithModifiers) {
			when (val entry = entry()) {
				is ListEntry.RuleRow -> selectRule(entry.index)
				is ListEntry.Header -> entry.category?.let(::selectCategory) ?: toggleCollapsed(null)
				null -> Unit
			}
		}

		override fun onClick(event: MouseButtonEvent, doubled: Boolean) {
			val onSwitch = event.x() >= switchLeft() - 4
			when (val entry = entry()) {
				is ListEntry.RuleRow -> {
					val rule = rules.getOrNull(entry.index) ?: return
					if (onSwitch) {
						rule.enabled = !rule.enabled
						layoutAll()
					} else {
						selectRule(entry.index)
					}
				}
				is ListEntry.Header -> {
					val category = entry.category
					when {
						category != null && onSwitch -> {
							category.enabled = !category.enabled
							layoutAll()
						}
						category == null || doubled || event.x() < x + HEADER_ARROW_WIDTH -> toggleCollapsed(category)
						else -> selectCategory(category)
					}
				}
				null -> Unit
			}
		}

		override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
			when (val entry = entry()) {
				is ListEntry.RuleRow -> rules.getOrNull(entry.index)?.let { drawRule(context, it, entry.index) }
				is ListEntry.Header -> drawHeader(context, entry)
				null -> Unit
			}
		}

		private fun drawRule(context: GuiGraphicsExtractor, rule: EspRule, index: Int) {
			val indent = if (categories.isEmpty()) 0 else RULE_INDENT
			val categoryOn = categoryOf(rule)?.enabled ?: true
			val left = x + indent
			XclipsenControlRenderer.drawSurface(context, this, selected = index == selectedIndex)
			context.fill(left, y, left + 2, bottom, ClientColor.argb(ClientColor.parseRgb(rule.colorHex) ?: DEFAULT_COLOR, 255))
			context.item(ruleIcon(rule), left + 5, y + (height - 16) / 2)
			val textLeft = left + 25
			val textWidth = switchLeft() - textLeft - 10
			val invalid = rule.validationError() != null
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, rule.name, textWidth),
				textLeft,
				y + 4,
				if (rule.enabled && categoryOn) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_DISABLED,
				false,
			)
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, ruleSubtitle(rule), textWidth),
				textLeft,
				y + 15,
				if (invalid) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED,
				false,
			)
			XclipsenControlRenderer.drawSwitch(context, switchLeft(), y + (height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, rule.enabled, enabled = categoryOn)
			if (drag?.let { it.active && it.rule === rule } == true) context.fill(x, y, right, bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		}

		private fun drawHeader(context: GuiGraphicsExtractor, entry: ListEntry.Header) {
			val category = entry.category
			val collapsed = ruleQuery.isBlank() && (category?.collapsed ?: uncategorizedCollapsed)
			XclipsenScreenChrome.drawRow(context, x, y, right, bottom, selected = category != null && category === selectedCategory, hovered = isHovered())
			context.fill(x, bottom - 1, right, bottom, XclipsenUiTokens.BORDER_SUBTLE)
			val textY = y + (height - font.lineHeight) / 2 + 1
			context.text(font, if (collapsed) "▸" else "▾", x + 5, textY, XclipsenUiTokens.TEXT_MUTED, false)
			val count = " ${entry.ruleCount}"
			val nameRight = if (category != null) switchLeft() - 8 else right - 6
			val name = XclipsenControlRenderer.trimToWidth(font, (category?.name ?: "Uncategorized").uppercase(Locale.ROOT), nameRight - x - HEADER_ARROW_WIDTH - font.width(count))
			val on = category?.enabled ?: true
			context.text(font, name, x + HEADER_ARROW_WIDTH, textY, if (on) XclipsenUiTokens.ACCENT else XclipsenUiTokens.TEXT_DISABLED, false)
			context.text(font, count, x + HEADER_ARROW_WIDTH + font.width(name), textY, XclipsenUiTokens.TEXT_MUTED, false)
			if (category != null) {
				XclipsenControlRenderer.drawSwitch(context, switchLeft(), y + (height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, category.enabled, enabled = true)
			}
			if (isFocused && Minecraft.getInstance().lastInputType.isKeyboard) context.outline(x, y, width, height, XclipsenUiTokens.ACCENT)
			if (drag?.let { it.active && it.category != null && it.category === category } == true) {
				context.fill(x, y, right, bottom, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
			}
		}

		override fun updateWidgetNarration(output: NarrationElementOutput) {
			message = Component.literal(
				when (val entry = entry()) {
					is ListEntry.RuleRow -> rules.getOrNull(entry.index)?.name.orEmpty()
					is ListEntry.Header -> "Category ${entry.category?.name ?: "Uncategorized"}, ${entry.ruleCount} rules"
					null -> ""
				},
			)
			defaultButtonNarrationText(output)
		}
	}

	private sealed interface ListEntry {
		data class Header(val category: EspCategory?, val ruleCount: Int) : ListEntry
		data class RuleRow(val index: Int) : ListEntry
	}

	/** Where a dragged row would land; [IntoCategory.gap] and [CategoryAt.line] are list positions for the drop line. */
	private sealed interface Drop {
		data class IntoCategory(val category: EspCategory?, val before: EspRule?, val gap: Int, val header: Int) : Drop
		data class CategoryAt(val position: Int, val line: Int) : Drop
	}

	private class DragState(val rule: EspRule?, val category: EspCategory?, val startX: Int, val startY: Int) {
		var mouseX = startX
		var mouseY = startY
		var active = false
	}

	private enum class Sheet { NONE, TEMPLATES, ISLANDS, CONDITIONS, CATEGORY, SKINS }

	private data class Suggestion(val value: String, val label: String, val icon: ItemStack?)

	private data class EditorText(val text: String, val x: Int, val y: Int, val color: Int, val shadow: Boolean)

	/** The window spans the frame fields; [left]/[right] are the inset content edges used by the panes. */
	private data class Layout(
		val frameLeft: Int,
		val frameRight: Int,
		val frameBottom: Int,
		val left: Int,
		val right: Int,
		val top: Int,
		val headerBottom: Int,
		val bodyTop: Int,
		val bodyBottom: Int,
		val footerTop: Int,
		val listRight: Int,
		val listTop: Int,
		val listBottom: Int,
		val editorLeft: Int,
		val editorTop: Int,
		val editorBottom: Int,
	)

	private companion object {
		const val DEFAULT_COLOR = 0x36C5F0
		const val TITLE = "Custom ESP"
		const val PANE_INSET = 6
		const val MODULE_TOGGLE_WIDTH = 120
		const val RULE_ROW_HEIGHT = 26
		const val RULE_ROW_GAP = 2
		const val ROW_PITCH = RULE_ROW_HEIGHT + RULE_ROW_GAP
		const val RULE_INDENT = 6
		const val HEADER_ARROW_WIDTH = 16
		const val SEARCH_HEIGHT = 16
		const val DRAG_THRESHOLD = 4
		const val DRAG_SCROLL_EDGE = 10
		const val DRAG_SCROLL_INTERVAL_TICKS = 3
		const val ROW_TOOLTIP_DELAY_MS = 700L
		const val EDITOR_PADDING = 8
		const val GAP = 4
		const val HEADING_HEIGHT = 14
		const val NOTE_HEIGHT = 13
		const val TEMPLATE_HEIGHT = 24
		const val SCROLL_STEP = 18
		const val SUGGESTION_ROW_HEIGHT = 16
		const val MAX_SUGGESTIONS = 6
		const val MAX_CACHED_ICONS = 256
		const val COLOR_POPUP_WIDTH = 180
		const val COLOR_POPUP_HEIGHT = 140
		val SNAPSHOT_GSON = Gson()
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenCustomEsp")
		const val SKIN_SUBTITLE_CHARS = 10
		val REGISTRY_KINDS = setOf(EspTargetKind.MOB, EspTargetKind.DROPPED_ITEM, EspTargetKind.BLOCK, EspTargetKind.DISPLAY)
	}
}
