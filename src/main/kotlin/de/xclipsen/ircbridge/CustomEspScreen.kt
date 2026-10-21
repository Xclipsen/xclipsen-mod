package de.xclipsen.ircbridge

import com.google.gson.Gson
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.screens.Screen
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
import org.lwjgl.glfw.GLFW
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

class CustomEspScreen(
	private val parent: Screen?,
	private val mod: XclipsenIrcBridgeClient,
) : Screen(Component.literal("Custom ESP")) {
	private var moduleEnabled = mod.config().espModuleEnabled
	private val rules = mod.config().espRules.map(EspRule::copy).toMutableList()
	private var selectedIndex = rules.indices.firstOrNull() ?: -1
	private var sheet = if (rules.isEmpty()) Sheet.TEMPLATES else Sheet.NONE
	private var listScroll = 0
	private var editorScroll = 0
	private var formScroll = 0
	private var editorContentHeight = 0
	private var status = ""
	private var statusError = false
	private var confirmDelete = false
	private var loadingFields = false
	private var discardArmed = false
	private val initialSnapshot = snapshot()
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
	private lateinit var saveButton: XclipsenChipButton
	private lateinit var cancelButton: XclipsenChipButton
	private val ruleRows = ArrayList<RuleRowButton>()

	private lateinit var nameField: EditBox
	private lateinit var enabledToggle: XclipsenToggleButton
	private val kindChips = ArrayList<XclipsenChipButton>()
	private val groupChips = ArrayList<XclipsenChipButton>()
	private lateinit var filterField: EditBox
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

	override fun init() {
		super.init()
		ruleRows.clear()
		formWidgets.clear()
		sheetWidgets.clear()
		kindChips.clear()
		groupChips.clear()
		matchChips.clear()
		styleChips.clear()

		moduleToggle = addRenderableWidget(XclipsenToggleButton({ "ESP Module" }, { moduleEnabled }, { moduleEnabled = it }, "Master switch for every Custom ESP rule."))
		upButton = addRenderableWidget(XclipsenChipButton({ "↑" }, { moveRule(-1) }, tooltip = "Move up. When several rules match, the higher rule wins."))
		downButton = addRenderableWidget(XclipsenChipButton({ "↓" }, { moveRule(1) }, tooltip = "Move down. When several rules match, the higher rule wins."))
		rules.indices.forEach { ruleRows += addRenderableWidget(RuleRowButton(it)) }
		newButton = addRenderableWidget(
			XclipsenChipButton({ "+ New" }, { openSheet(Sheet.TEMPLATES) }, selected = { sheet == Sheet.TEMPLATES }, style = XclipsenChipButton.Style.PRIMARY),
		)
		copyButton = addRenderableWidget(XclipsenChipButton({ "Copy" }, ::duplicateRule, tooltip = "Duplicate the selected rule."))
		deleteButton = addRenderableWidget(
			XclipsenChipButton({ if (confirmDelete) "Sure?" else "Delete" }, ::deleteRule, style = XclipsenChipButton.Style.DANGER),
		)

		nameField = formField(EspRule.MAX_NAME_LENGTH, "Rule name") { value -> selectedRule()?.name = EspRule.cleanText(value, EspRule.MAX_NAME_LENGTH) }
		enabledToggle = formToggle("Enabled", { it.enabled }, { rule, value -> rule.enabled = value })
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

		cancelButton = addRenderableWidget(XclipsenChipButton({ "Cancel" }, ::onClose, tooltip = "Discard changes."))
		saveButton = addRenderableWidget(XclipsenChipButton({ "Save" }, ::save, style = XclipsenChipButton.Style.PRIMARY, tooltip = "Save and apply (Ctrl+S)."))

		if (sheet != Sheet.NONE) buildSheet()
		loadSelectedRule()
		layoutAll()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		if (!discardArmed && snapshot() != initialSnapshot) {
			discardArmed = true
			setStatus("Unsaved changes. Press Esc or Cancel again to discard them.", error = true)
			return
		}
		minecraft.setScreen(parent)
	}

	private fun snapshot(): String = "$moduleEnabled|${SNAPSHOT_GSON.toJson(rules)}"

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val b = bounds()
		context.fill(0, 0, width, height, XclipsenUiTokens.SURFACE_EDITOR_OVERLAY)
		context.fill(b.left, b.top, b.right, b.headerBottom, XclipsenUiTokens.SURFACE_PANEL_HEADER)
		context.fill(b.left, b.top, b.left + 3, b.headerBottom, XclipsenUiTokens.ACCENT)
		context.text(font, "CUSTOM ESP", b.left + 10, b.top + 8, XclipsenUiTokens.TEXT_WHITE, true)
		val summary = "${rules.size} rule${if (rules.size == 1) "" else "s"} · ${rules.count { it.enabled }} enabled"
		val summaryLeft = b.left + 18 + font.width("CUSTOM ESP")
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, summary, moduleToggle.x - summaryLeft - 8),
			summaryLeft,
			b.top + 8,
			XclipsenUiTokens.TEXT_MUTED,
			false,
		)

		context.fill(b.left, b.bodyTop, b.listRight, b.bodyBottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(b.editorLeft, b.bodyTop, b.right, b.bodyBottom, XclipsenUiTokens.SURFACE_PANEL_BODY)
		context.fill(b.left, b.bodyTop, b.listRight, b.bodyTop + 1, XclipsenUiTokens.ACCENT)
		context.fill(b.editorLeft, b.bodyTop, b.right, b.bodyTop + 1, XclipsenUiTokens.ACCENT)
		context.text(font, "RULES", b.left + 8, b.bodyTop + 8, XclipsenUiTokens.TEXT_MUTED, false)
		if (rules.isEmpty()) {
			context.centeredText(font, "No rules yet", (b.left + b.listRight) / 2, b.listTop + 16, XclipsenUiTokens.TEXT_PRIMARY)
			context.centeredText(font, "Press + New", (b.left + b.listRight) / 2, b.listTop + 30, XclipsenUiTokens.TEXT_MUTED)
		}
		drawScrollbar(context, b.listRight - 3, b.listTop, b.listBottom, listScroll, (rules.size - visibleRuleRows(b)).coerceAtLeast(0), visibleRuleRows(b), rules.size)

		context.enableScissor(b.editorLeft, b.editorTop, b.right, b.editorBottom)
		for (text in editorTexts) {
			context.text(font, XclipsenControlRenderer.trimToWidth(font, text.text, b.right - text.x - EDITOR_PADDING), text.x, text.y, text.color, text.shadow)
		}
		context.disableScissor()
		if (selectedRule() == null && sheet == Sheet.NONE) {
			context.centeredText(font, "Select a rule or create one", (b.editorLeft + b.right) / 2, (b.editorTop + b.editorBottom) / 2 - 6, XclipsenUiTokens.TEXT_MUTED)
		}
		val viewport = b.editorBottom - b.editorTop
		drawScrollbar(context, b.right - 3, b.editorTop, b.editorBottom, editorScroll, (editorContentHeight - viewport).coerceAtLeast(0), viewport, editorContentHeight)

		if (status.isNotBlank()) {
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, status, cancelButton.x - b.left - 12),
				b.left + 4,
				b.footerTop + 8,
				if (statusError) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_SUCCESS,
				true,
			)
		}

		super.extractRenderState(context, mouseX, mouseY, delta)

		context.nextStratum()
		drawSuggestions(context, mouseX, mouseY)
		colorPicker.draw(context, font, colorPopupBounds())
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		val mouseX = click.x().toInt()
		val mouseY = click.y().toInt()
		if (colorPicker.mouseClicked(mouseX, mouseY, colorPopupBounds())) return true
		if (handleSuggestionClick(mouseX, mouseY)) return true
		return super.mouseClicked(click, doubled)
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		if (colorPicker.mouseDragged(click.button(), click.x().toInt(), click.y().toInt(), colorPopupBounds())) return true
		return super.mouseDragged(click, offsetX, offsetY)
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		colorPicker.mouseReleased()
		return super.mouseReleased(click)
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
			listScroll = (listScroll + direction).coerceIn(0, (rules.size - visibleRuleRows(b)).coerceAtLeast(0))
		} else if (x in b.editorLeft until b.right) {
			editorScroll += direction * SCROLL_STEP
		}
		layoutAll()
		return true
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (input.key() == GLFW.GLFW_KEY_ESCAPE) {
			if (colorPicker.close()) return true
			if (sheet != Sheet.NONE) {
				closeSheet()
				return true
			}
		}
		if (input.key() == GLFW.GLFW_KEY_S && input.hasControlDown()) {
			save()
			return true
		}
		val suggestions = visibleSuggestions()
		if (suggestions.isNotEmpty()) {
			when (input.key()) {
				GLFW.GLFW_KEY_DOWN -> {
					suggestionIndex = (suggestionIndex + 1).coerceAtMost(suggestions.lastIndex)
					return true
				}
				GLFW.GLFW_KEY_UP -> {
					suggestionIndex = (suggestionIndex - 1).coerceAtLeast(-1)
					return true
				}
				GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> if (suggestionIndex in suggestions.indices) {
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
		discardArmed = false
		val b = bounds()
		moduleToggle.setRectangle(MODULE_TOGGLE_WIDTH, 18, b.right - MODULE_TOGGLE_WIDTH - 4, b.top + 3)
		upButton.setRectangle(18, 16, b.listRight - 44, b.bodyTop + 4)
		downButton.setRectangle(18, 16, b.listRight - 24, b.bodyTop + 4)

		val visibleRows = visibleRuleRows(b)
		listScroll = listScroll.coerceIn(0, (rules.size - visibleRows).coerceAtLeast(0))
		ruleRows.forEachIndexed { index, row ->
			val slot = index - listScroll
			row.setRectangle(b.listRight - b.left - 12, RULE_ROW_HEIGHT, b.left + 4, b.listTop + slot * (RULE_ROW_HEIGHT + RULE_ROW_GAP))
			row.visible = slot in 0 until visibleRows
		}
		val actionWidth = (b.listRight - b.left - 8 - GAP * 2) / 3
		listOf(newButton, copyButton, deleteButton).forEachIndexed { index, button ->
			button.setRectangle(actionWidth, XclipsenUiTokens.CONTROL_HEIGHT, b.left + 4 + index * (actionWidth + GAP), b.bodyBottom - XclipsenUiTokens.CONTROL_HEIGHT - 4)
		}
		saveButton.setRectangle(FOOTER_BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, b.right - FOOTER_BUTTON_WIDTH, b.footerTop + 2)
		cancelButton.setRectangle(FOOTER_BUTTON_WIDTH, XclipsenUiTokens.CONTROL_HEIGHT, b.right - FOOTER_BUTTON_WIDTH * 2 - GAP, b.footerTop + 2)

		val rule = selectedRule()
		newButton.active = rules.size < EspRule.MAX_RULES
		copyButton.active = rule != null && rules.size < EspRule.MAX_RULES
		deleteButton.active = rule != null
		upButton.active = selectedIndex > 0
		downButton.active = selectedIndex in 0 until rules.lastIndex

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
			heading("TARGET")
			flow(kindChips, 96)
			when (rule.kind()) {
				EspTargetKind.HYPIXEL_MOB -> flow(groupChips, 96)
				EspTargetKind.PLAYER -> note("Every player entity nearby, including Hypixel NPCs.")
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
		} else if (sheet != Sheet.NONE) {
			layoutSheet(::heading, ::note, ::flow)
		}
		editorContentHeight = y + editorScroll - b.editorTop

		for (widget in formWidgets + sheetWidgets) {
			widget.visible = widget in placed && widget.y >= b.editorTop && widget.bottom <= b.editorBottom
		}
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
		val chips = sheetWidgets.filterNot { it in sheetFooter }
		when (sheet) {
			Sheet.TEMPLATES -> {
				heading("NEW RULE")
				note("Pick a starting point. Everything can be changed afterwards.", XclipsenUiTokens.TEXT_MUTED)
				flow(chips, 140, TEMPLATE_HEIGHT)
			}
			Sheet.ISLANDS -> {
				heading("ISLANDS")
				note("Nothing selected = every island. You are on: ${islandName(LocationTracker.currentIsland)}", XclipsenUiTokens.TEXT_MUTED)
				flow(chips, 104, XclipsenUiTokens.CONTROL_HEIGHT)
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
		sheet = target
		editorScroll = 0
		clearFocus()
		buildSheet()
		layoutAll()
	}

	private fun closeSheet() {
		if (sheet == Sheet.NONE) return
		sheetWidgets.forEach(::removeWidget)
		sheetWidgets.clear()
		sheetFooter.clear()
		sheet = Sheet.NONE
		editorScroll = formScroll
		clearFocus()
		layoutAll()
	}

	private fun buildSheet() {
		sheetWidgets.forEach(::removeWidget)
		sheetWidgets.clear()
		sheetFooter.clear()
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
				if (rules.isNotEmpty()) sheetFooter += sheetChip(label = { "Cancel" }, press = ::closeSheet)
			}
			Sheet.ISLANDS -> {
				EspRule.selectableIslands.forEach { island ->
					sheetChip(
						label = { islandName(island) },
						press = { selectedRule()?.let { if (!it.islands.remove(island.name)) it.islands += island.name } },
						selected = { selectedRule()?.islands?.contains(island.name) == true },
					)
				}
				sheetFooter += sheetChip(label = { "All islands" }, press = { selectedRule()?.islands?.clear() }, tooltip = "Clear the selection so the rule works everywhere.")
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

	private fun selectRule(index: Int) {
		if (index !in rules.indices) return
		if (index != selectedIndex) {
			selectedIndex = index
			confirmDelete = false
			editorScroll = 0
			formScroll = 0
			colorPicker.close()
			if (sheet != Sheet.NONE) {
				sheetWidgets.forEach(::removeWidget)
				sheetWidgets.clear()
				sheetFooter.clear()
				sheet = Sheet.NONE
			}
			loadSelectedRule()
		}
		ensureSelectedVisible()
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
		rules += rule
		selectedIndex = rules.lastIndex
		sheet = Sheet.NONE
		editorScroll = 0
		formScroll = 0
		confirmDelete = false
		setStatus("Added ${rule.name}. Remember to save.", error = false)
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

	private fun moveRule(offset: Int) {
		val target = selectedIndex + offset
		if (selectedIndex !in rules.indices || target !in rules.indices) return
		rules.add(target, rules.removeAt(selectedIndex))
		selectedIndex = target
		ensureSelectedVisible()
		layoutAll()
	}

	private fun closeSheetSilently() {
		sheetWidgets.clear()
		sheetFooter.clear()
		sheet = Sheet.NONE
	}

	private fun save() {
		rules.forEachIndexed { index, rule ->
			if (!rule.enabled) return@forEachIndexed
			rule.validationError()?.let {
				selectRule(index)
				setStatus("${rule.name.ifBlank { "Rule ${index + 1}" }}: $it", error = true)
				return
			}
		}
		if (rules.count { it.enabled && it.kind() == EspTargetKind.BLOCK } > EspRule.MAX_ACTIVE_BLOCK_RULES) {
			setStatus("At most ${EspRule.MAX_ACTIVE_BLOCK_RULES} block rules may be enabled.", error = true)
			return
		}
		val candidate = mod.config().copy()
		candidate.espModuleEnabled = moduleEnabled
		candidate.espRules = EspRule.normalizeRules(rules)
		try {
			mod.saveAndApplyConfig(candidate)
			(parent as? XclipsenConfigScreen)?.refreshAfterExternalConfigChange()
			minecraft.setScreen(parent)
		} catch (_: IOException) {
			setStatus("Failed to save ESP rules.", error = true)
		}
	}

	private fun previewSound() {
		val rule = selectedRule() ?: return
		XclipsenSoundPickerRenderer.preview(rule.soundId, rule.soundVolume, rule.soundPitch)
	}

	private fun setStatus(message: String, error: Boolean) {
		status = message
		statusError = error
	}

	private fun ensureSelectedVisible() {
		val visible = visibleRuleRows(bounds())
		if (selectedIndex < 0) return
		if (selectedIndex < listScroll) listScroll = selectedIndex
		if (selectedIndex >= listScroll + visible) listScroll = selectedIndex - visible + 1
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

	private fun drawScrollbar(context: GuiGraphicsExtractor, x: Int, top: Int, bottom: Int, scroll: Int, maxScroll: Int, visible: Int, total: Int) {
		if (maxScroll <= 0 || total <= 0) return
		val trackHeight = bottom - top
		val thumbHeight = (trackHeight * visible / total).coerceIn(8, trackHeight)
		val thumbTop = top + (trackHeight - thumbHeight) * scroll / maxScroll
		context.fill(x, top, x + 2, bottom, XclipsenUiTokens.SURFACE_SETTING)
		context.fill(x, thumbTop, x + 2, thumbTop + thumbHeight, XclipsenUiTokens.ACCENT)
	}

	private fun bounds(): Layout {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val left = margin
		val right = (width - margin).coerceAtLeast(left + 300)
		val top = margin
		val bottom = (height - margin).coerceAtLeast(top + 200)
		val headerBottom = top + HEADER_HEIGHT
		val footerTop = bottom - FOOTER_HEIGHT
		val totalWidth = right - left
		val listWidth = (totalWidth * 0.3).toInt().coerceIn(140, 230).coerceAtMost(totalWidth - 160)
		val bodyTop = headerBottom + 4
		val bodyBottom = footerTop - 4
		return Layout(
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

	private fun visibleRuleRows(b: Layout): Int = ((b.listBottom - b.listTop + RULE_ROW_GAP) / (RULE_ROW_HEIGHT + RULE_ROW_GAP)).coerceAtLeast(1)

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

	private fun ruleSubtitle(rule: EspRule): String {
		val target = when (rule.kind()) {
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(rule.filterValue)?.displayName ?: "?"
			EspTargetKind.NAME -> "\"${rule.filterValue}\""
			EspTargetKind.PLAYER -> "all"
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

	/** One focusable rule entry; clicking the switch toggles the rule, anything else selects it. */
	private inner class RuleRowButton(private val index: Int) :
		AbstractButton(0, 0, 100, RULE_ROW_HEIGHT, Component.empty()) {
		override fun onPress(input: InputWithModifiers) {
			selectRule(index)
		}

		override fun onClick(event: MouseButtonEvent, doubled: Boolean) {
			val rule = rules.getOrNull(index) ?: return
			if (event.x() >= switchLeft() - 4) {
				rule.enabled = !rule.enabled
				layoutAll()
				return
			}
			selectRule(index)
		}

		override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
			val rule = rules.getOrNull(index) ?: return
			XclipsenControlRenderer.drawSurface(context, this, selected = index == selectedIndex)
			context.fill(x, y, x + 2, bottom, ClientColor.argb(ClientColor.parseRgb(rule.colorHex) ?: DEFAULT_COLOR, 255))
			context.item(ruleIcon(rule), x + 5, y + (height - 16) / 2)
			val textLeft = x + 25
			val textWidth = switchLeft() - textLeft - 10
			val invalid = rule.validationError() != null
			context.text(
				font,
				XclipsenControlRenderer.trimToWidth(font, rule.name, textWidth),
				textLeft,
				y + 4,
				if (rule.enabled) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_DISABLED,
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
			XclipsenControlRenderer.drawSwitch(context, switchLeft(), y + (height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, rule.enabled, enabled = true)
		}

		override fun updateWidgetNarration(output: NarrationElementOutput) {
			message = Component.literal(rules.getOrNull(index)?.name.orEmpty())
			defaultButtonNarrationText(output)
		}

		private fun switchLeft(): Int = right - XclipsenControlRenderer.SWITCH_WIDTH - 6
	}

	private enum class Sheet { NONE, TEMPLATES, ISLANDS, CONDITIONS }

	private data class Suggestion(val value: String, val label: String, val icon: ItemStack?)

	private data class EditorText(val text: String, val x: Int, val y: Int, val color: Int, val shadow: Boolean)

	private data class Layout(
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
		const val HEADER_HEIGHT = 24
		const val FOOTER_HEIGHT = 24
		const val FOOTER_BUTTON_WIDTH = 72
		const val MODULE_TOGGLE_WIDTH = 120
		const val RULE_ROW_HEIGHT = 26
		const val RULE_ROW_GAP = 2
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
		val REGISTRY_KINDS = setOf(EspTargetKind.MOB, EspTargetKind.DROPPED_ITEM, EspTargetKind.BLOCK, EspTargetKind.DISPLAY)
	}
}
