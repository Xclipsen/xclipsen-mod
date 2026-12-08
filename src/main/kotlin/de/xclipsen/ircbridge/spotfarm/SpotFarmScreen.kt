package de.xclipsen.ircbridge.spotfarm

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EspHypixelMobGroup
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenConfigScreen
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenPickerBounds
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenSlider
import de.xclipsen.ircbridge.XclipsenToggleButton
import de.xclipsen.ircbridge.XclipsenUiTokens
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
import net.minecraft.util.FormattedCharSequence
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The Spot Farming editor, opened from the ClickGUI with the ClickGUI as [parent]. Two pages share the window: Mob
 * Rules (the rule list with Custom ESP import and presets, and the editor of the selected rule) and Spots (the spot
 * list and the boxes of the selected spot).
 *
 * It edits a working copy of the config. Adding, deleting and importing rules, presets, and every spot and box action
 * save at once, as the `/xclipsen spotfarm` commands do; edits inside a rule (fields, switches, chips, sliders) save
 * with the next such action, Ctrl+S, or on close, since every save re-applies the whole config. A save writes only the
 * Spot Farming rules, spots and selected spot onto a fresh copy of the live config. Shown again after another screen
 * replaced it (the freecam picker), it reloads those lists when they changed meanwhile. Purely local: no packets.
 */
class SpotFarmScreen(
	private val parent: Screen?,
	initialSection: Section = Section.RULES,
) : Screen(Component.literal("Spot Farming")) {
	/** The two pages of the editor. */
	enum class Section { RULES, SPOTS }

	private val mod = XclipsenIrcBridgeClient.instance!!
	private var work: BridgeConfig = mod.config().copy()
	private var section = initialSection
	private var ruleIndex = if (work.spotFarmRules.isEmpty()) -1 else 0
	private var spotIndex = initialSpotIndex()
	private var loadedRuleId: String? = null
	private var editorScroll = 0
	private var editorContentHeight = 0
	private var status = ""
	private var statusError = false
	/** The delete or remove button that waits for its confirming second click. */
	private var armed: AbstractWidget? = null
	private var ready = false
	private var loadingFields = false
	private var reloadOnInit = false
	private var lastIsland = LocationTracker.currentIsland
	private var spotNameDraft = ""
	private var savedSnapshot = snapshotOf(work)
	/** The live config's Spot Farming lists at the last load or save; different on return means another screen changed them. */
	private var liveSnapshot = savedSnapshot
	private var importBelow = true
	private var boxHintLines: List<FormattedCharSequence> = emptyList()
	private val importMenu = XclipsenContextMenu()
	private val editorTexts = ArrayList<EditorText>()
	private val knownTypes = HashMap<String, Boolean>()
	private val editorWidgets = ArrayList<AbstractWidget>()
	private val rulePageWidgets = ArrayList<AbstractWidget>()
	private val spotPageWidgets = ArrayList<AbstractWidget>()
	private val boxWidgets = ArrayList<AbstractWidget>()

	private lateinit var rulesTab: XclipsenChipButton
	private lateinit var spotsTab: XclipsenChipButton
	private lateinit var doneButton: XclipsenChipButton
	private lateinit var addRuleButton: XclipsenChipButton
	private lateinit var deleteRuleButton: XclipsenChipButton
	private lateinit var importButton: XclipsenChipButton
	private lateinit var graveyardButton: XclipsenChipButton
	private lateinit var cryptButton: XclipsenChipButton
	private lateinit var labelField: EditBox
	private lateinit var enabledToggle: XclipsenToggleButton
	private lateinit var nameField: EditBox
	private lateinit var matchChip: XclipsenChipButton
	private lateinit var typeField: EditBox
	private lateinit var groupChip: XclipsenChipButton
	private lateinit var armorChip: XclipsenChipButton
	private lateinit var piecesSlider: XclipsenSlider
	private lateinit var armorItemField: EditBox
	private lateinit var prioritySlider: XclipsenSlider
	private lateinit var overrideToggle: XclipsenToggleButton
	private lateinit var slotSlider: XclipsenSlider
	private lateinit var attackChip: XclipsenChipButton
	private lateinit var spotNameField: EditBox
	private lateinit var newSpotButton: XclipsenChipButton
	private lateinit var renameSpotButton: XclipsenChipButton
	private lateinit var deleteSpotButton: XclipsenChipButton
	private lateinit var activateSpotButton: XclipsenChipButton
	private lateinit var addBoxButton: XclipsenChipButton
	private lateinit var removeBoxButton: XclipsenChipButton
	private lateinit var freecamButton: XclipsenChipButton

	private val ruleList = object : RowList(hasSwitch = true) {
		override fun count(): Int = work.spotFarmRules.size
		override fun select(index: Int) = selectRuleRow(index)
		override fun toggle(index: Int) = toggleRule(index)
		override fun drawRow(context: GuiGraphicsExtractor, row: RowButton, index: Int) = drawRuleRow(context, row, index)
		override fun narration(index: Int): String = work.spotFarmRules.getOrNull(index)
			?.let { "${it.label}, ${if (it.enabled) "on" else "off"}, priority ${it.priority}" }.orEmpty()
	}

	private val spotList = object : RowList() {
		override fun count(): Int = work.spotFarmSpots.size
		override fun select(index: Int) = selectSpotRow(index)
		override fun drawRow(context: GuiGraphicsExtractor, row: RowButton, index: Int) = drawSpotRow(context, row, index)
		override fun narration(index: Int): String = work.spotFarmSpots.getOrNull(index)
			?.let { "${it.name} on ${it.islandName()}${if (it.active) ", active" else ""}, ${it.boxes.size} boxes" }.orEmpty()
	}

	private val boxList = object : RowList() {
		override fun count(): Int = selectedSpot()?.boxes?.size ?: 0
		override fun select(index: Int) = selectBoxRow(index)
		override fun drawRow(context: GuiGraphicsExtractor, row: RowButton, index: Int) = drawBoxRow(context, row, index)
		override fun narration(index: Int): String = selectedSpot()
			?.let { spot -> spot.boxes.getOrNull(index)?.let { "${SpotFarmSpotEditor.boxName(spot, index)}: ${it.box().describe()}" } }.orEmpty()
	}

	override fun init() {
		super.init()
		ready = false
		if (reloadOnInit) {
			reloadOnInit = false
			if (snapshotOf(mod.config()) != liveSnapshot) reloadFromLive()
		}
		importMenu.close()
		listOf(ruleList, spotList, boxList).forEach { it.rows.clear() }
		listOf(editorWidgets, rulePageWidgets, spotPageWidgets, boxWidgets).forEach { it.clear() }
		placeLists(bounds())

		rulesTab = addRenderableWidget(
			XclipsenChipButton({ "Mob Rules" }, { showSection(Section.RULES) }, selected = { section == Section.RULES }, tooltip = "Which mobs the bot farms."),
		)
		spotsTab = addRenderableWidget(
			XclipsenChipButton({ "Spots" }, { showSection(Section.SPOTS) }, selected = { section == Section.SPOTS }, tooltip = "Where the bot farms: named areas made of boxes."),
		)

		addRows(ruleList)
		addRuleButton = pageWidget(
			rulePageWidgets,
			XclipsenChipButton({ "+ Add" }, ::addBlankRule, style = XclipsenChipButton.Style.PRIMARY, tooltip = "Add an empty mob rule."),
		)
		deleteRuleButton = pageWidget(
			rulePageWidgets,
			XclipsenChipButton(
				{ if (armed === deleteRuleButton) "Sure?" else "Delete" },
				::deleteRule,
				style = XclipsenChipButton.Style.DANGER,
				tooltip = "Delete the selected rule. Click twice.",
			),
		)
		importButton = pageWidget(
			rulePageWidgets,
			XclipsenChipButton(
				{ "Import…" },
				::openImportMenu,
				selected = { importMenu.isOpen },
				tooltip = "Import from Custom ESP: copies a Name, Mob or Hypixel Mob rule as a mob rule.",
			),
		)
		graveyardButton = pageWidget(
			rulePageWidgets,
			XclipsenChipButton(
				{ "Graveyard Ghouls" },
				{ applyPreset(SpotFarmPresets.Preset.GRAVEYARD) },
				tooltip = "Preset: adds the Golden Ghoul and Crypt Ghoul rules.",
			),
		)
		cryptButton = pageWidget(
			rulePageWidgets,
			XclipsenChipButton(
				{ "Hub Crypt" },
				{ applyPreset(SpotFarmPresets.Preset.CRYPT) },
				tooltip = "Preset: adds the Ghoul rules and the spot Hub Crypt with its crypt boxes, made the active Hub spot.",
			),
		)

		labelField = editorField(SpotFarmMobRule.MAX_LABEL_LENGTH, "Rule name") { rule, value ->
			rule.label = EspRule.cleanText(value, SpotFarmMobRule.MAX_LABEL_LENGTH)
		}
		enabledToggle = editorWidget(
			XclipsenToggleButton({ "Enabled" }, { selectedRule()?.enabled == true }, { value -> changeRule { it.enabled = value } }, "Off: the bot leaves these mobs alone."),
		)
		nameField = editorField(SpotFarmMobRule.MAX_FILTER_LENGTH, "Mob name, e.g. Golden Ghoul") { rule, value ->
			rule.nameFilter = EspRule.cleanText(value, SpotFarmMobRule.MAX_FILTER_LENGTH)
		}
		matchChip = editorChip(
			{ "Match: ${matchModeLabel(selectedRule()?.matchMode() ?: EspNameMatchMode.CONTAINS)}" },
			"How the name filter compares with the mob's name, ignoring case. Click to cycle.",
		) { it.nameMatchMode = nextMatchMode(it.matchMode()) }
		typeField = editorField(SpotFarmMobRule.MAX_FILTER_LENGTH, "Entity type, e.g. zombie") { rule, value ->
			rule.entityTypeId = EspRule.cleanText(value, SpotFarmMobRule.MAX_FILTER_LENGTH)
		}
		groupChip = editorChip(
			{ "Group: ${selectedRule()?.group()?.displayName ?: "None"}" },
			"Hypixel mob group: matches its known mob names, as Custom ESP does. Click to cycle.",
		) { it.hypixelMobGroup = nextGroup(it.group())?.id.orEmpty() }
		armorChip = editorChip(
			{ "Armor: ${(selectedRule()?.armorFilter() ?: SpotFarmArmor.ANY).label}" },
			"The armor the mob must wear. Click to cycle.",
		) { it.armor = it.armorFilter().next() }
		piecesSlider = editorWidget(
			XclipsenSlider(
				"Min pieces",
				{ 1.0..4.0 },
				1.0,
				{ selectedRule()?.minArmorPieces?.toDouble() ?: 1.0 },
				{ value -> selectedRule()?.minArmorPieces = value.roundToInt() },
				::wholeNumber,
			),
		)
		armorItemField = editorField(SpotFarmMobRule.MAX_FILTER_LENGTH, "Part of the item ID, e.g. ghoul") { rule, value ->
			rule.armorItemFilter = EspRule.cleanText(value, SpotFarmMobRule.MAX_FILTER_LENGTH)
		}
		prioritySlider = editorWidget(
			XclipsenSlider(
				"Priority",
				{ SpotFarmMobRule.MIN_PRIORITY.toDouble()..SpotFarmMobRule.MAX_PRIORITY.toDouble() },
				1.0,
				{ (selectedRule()?.priority ?: SpotFarmMobRule.DEFAULT_PRIORITY).toDouble() },
				{ value -> selectedRule()?.priority = value.roundToInt() },
				::wholeNumber,
			),
		)
		overrideToggle = editorWidget(
			XclipsenToggleButton(
				{ "Weapon override" },
				{ selectedRule()?.weaponOverride == true },
				{ value -> changeRule { it.weaponOverride = value } },
				"Use its own hotbar slot and click for this mob instead of the global weapon settings.",
			),
		)
		slotSlider = editorWidget(
			XclipsenSlider(
				"Hotbar slot",
				{ 1.0..9.0 },
				1.0,
				{ selectedRule()?.weaponSlot?.toDouble() ?: 1.0 },
				{ value -> selectedRule()?.weaponSlot = value.roundToInt() },
				::wholeNumber,
			),
		)
		attackChip = editorChip(
			{ "Click: ${(selectedRule()?.attack() ?: SpotFarmAttackMode.LEFT_CLICK).label}" },
			"Left Click for melee weapons, Right Click for ability weapons such as staffs. Click to cycle.",
		) { it.attackMode = it.attack().next() }

		addRows(spotList)
		spotNameField = pageWidget(spotPageWidgets, EditBox(font, 0, 0, 100, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal("Spot name"))).also { field ->
			field.setMaxLength(SpotFarmSpot.MAX_NAME_LENGTH)
			field.setHint(Component.literal("Spot name"))
			field.setBordered(true)
			field.value = spotNameDraft
			field.setResponder { spotNameDraft = it }
		}
		newSpotButton = pageWidget(
			spotPageWidgets,
			XclipsenChipButton(
				{ "+ New" },
				::newSpot,
				style = XclipsenChipButton.Style.PRIMARY,
				tooltip = "Create a spot with this name on the island you are on. It becomes the active spot there.",
			),
		)
		renameSpotButton = pageWidget(spotPageWidgets, XclipsenChipButton({ "Rename" }, ::renameSpot, tooltip = "Give the selected spot the name in the field."))
		deleteSpotButton = pageWidget(
			spotPageWidgets,
			XclipsenChipButton(
				{ if (armed === deleteSpotButton) "Sure?" else "Delete" },
				::deleteSpot,
				style = XclipsenChipButton.Style.DANGER,
				tooltip = "Delete the selected spot with its boxes. Click twice.",
			),
		)
		activateSpotButton = pageWidget(
			spotPageWidgets,
			XclipsenChipButton(
				{ "Set active" },
				::activateSpot,
				tooltip = "The bot farms the active spot of the island it stands on; Auto Warp travels to this spot from elsewhere.",
			),
		)
		addRows(boxList)
		addBoxButton = pageWidget(
			boxWidgets,
			XclipsenChipButton(
				{ "+ Add here" },
				::addBoxHere,
				tooltip = "Add a one-block box at your position. Then set its corners with pos1 and pos2 or in freecam.",
			),
		)
		removeBoxButton = pageWidget(
			boxWidgets,
			XclipsenChipButton(
				{ if (armed === removeBoxButton) "Sure?" else "Remove" },
				::removeBox,
				style = XclipsenChipButton.Style.DANGER,
				tooltip = "Remove the selected box. Click twice.",
			),
		)
		freecamButton = pageWidget(
			boxWidgets,
			XclipsenChipButton(
				{ "Freecam…" },
				::openFreecam,
				tooltip = "Select area in freecam: pick both corners of the selected box (a new box when the spot has none).",
			),
		)

		doneButton = addRenderableWidget(
			XclipsenChipButton(
				{ "Done" },
				::onClose,
				style = XclipsenChipButton.Style.PRIMARY,
				tooltip = "Rule edits save when you close; Ctrl+S saves right away.",
			),
		)
		ready = true
		loadSelectedRule()
		layoutAll()
	}

	override fun isPauseScreen(): Boolean = false

	override fun onClose() {
		if (!persist()) return
		minecraft.gui.setScreen(parent)
		(parent as? XclipsenConfigScreen)?.refreshAfterExternalConfigChange()
	}

	/** Catches every other way out, such as a disconnect or the freecam picker, so edits are never lost. */
	override fun removed() {
		persist()
		reloadOnInit = true
		importMenu.close()
		super.removed()
	}

	override fun tick() {
		super.tick()
		val island = LocationTracker.currentIsland
		if (island != lastIsland) {
			lastIsland = island
			layoutAll()
		}
	}

	override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
		val b = bounds()
		val rulesShown = section == Section.RULES
		XclipsenScreenChrome.drawBackdrop(context, width, height)
		val subtitleLeft = b.frameLeft + 18 + font.width(TITLE.uppercase(Locale.ROOT))
		XclipsenScreenChrome.drawWindow(
			context,
			font,
			b.frameLeft,
			b.top,
			b.frameRight,
			b.frameBottom,
			TITLE,
			XclipsenControlRenderer.trimToWidth(font, subtitle(), rulesTab.x - subtitleLeft - 8),
		)
		val leftCaption = if (rulesShown) {
			"Mob Rules ${work.spotFarmRules.size}/${SpotFarmMobRule.MAX_RULES}"
		} else {
			"Spots ${work.spotFarmSpots.size}/${SpotFarmSpot.MAX_SPOTS}"
		}
		XclipsenScreenChrome.drawPane(context, font, b.left, b.bodyTop, b.listRight, b.bodyBottom, leftCaption)
		val rightCaption = if (rulesShown) null else (selectedSpot()?.let { "Boxes · ${it.name}" } ?: "Boxes")
		XclipsenScreenChrome.drawPane(
			context,
			font,
			b.detailLeft,
			b.bodyTop,
			b.right,
			b.bodyBottom,
			rightCaption?.let { XclipsenControlRenderer.trimToWidth(font, it.uppercase(Locale.ROOT), b.right - b.detailLeft - 16) },
		)
		XclipsenScreenChrome.drawFooterDivider(context, b.frameLeft, b.frameRight, b.footerTop)
		if (rulesShown) drawRulesPage(context, b) else drawSpotsPage(context, b)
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
		importMenu.draw(context, font, importViewport(), mouseX, mouseY)
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		if (importMenu.mouseClicked(click.x().toInt(), click.y().toInt())) return true
		if (armed?.isMouseOver(click.x(), click.y()) != true) armed = null
		return super.mouseClicked(click, doubled)
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
		val x = mouseX.toInt()
		val y = mouseY.toInt()
		if (importMenu.isOpen) return importMenu.mouseScrolled(x, y, verticalAmount)
		val direction = when {
			verticalAmount > 0.0 -> -1
			verticalAmount < 0.0 -> 1
			else -> 0
		}
		val b = bounds()
		val lists = if (section == Section.RULES) listOf(ruleList) else listOf(spotList, boxList)
		val list = lists.firstOrNull { it.contains(x, y) }
		when {
			list != null -> list.scrollBy(direction)
			section == Section.RULES && x in b.detailLeft until b.right && y in b.editorTop until b.editorBottom -> editorScroll += direction * SCROLL_STEP
			else -> return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
		}
		layoutAll()
		return true
	}

	override fun keyPressed(input: KeyEvent): Boolean {
		if (importMenu.keyPressed(input)) return true
		if (input.key() == InputConstants.KEY_S && input.hasControlDown()) {
			if (persist()) setStatus("Saved.", error = false)
			syncFields()
			layoutAll()
			return true
		}
		val enter = input.key() == InputConstants.KEY_RETURN || input.key() == InputConstants.KEY_NUMPADENTER
		if (enter && spotNameField.visible && spotNameField.isFocused) {
			newSpot()
			return true
		}
		return super.keyPressed(input)
	}

	// ---- Mob rules ----

	private fun selectRuleRow(index: Int) {
		if (index !in work.spotFarmRules.indices) return
		if (index != ruleIndex) {
			ruleIndex = index
			editorScroll = 0
			armed = null
		}
		ruleList.reveal(index)
		layoutAll()
	}

	private fun toggleRule(index: Int) {
		val rule = work.spotFarmRules.getOrNull(index) ?: return
		rule.enabled = !rule.enabled
		layoutAll()
	}

	private fun addBlankRule() {
		if (addRule(SpotFarmMobRule(), "added a mob rule: give it a name, group, type or armor")) setFocused(labelField)
	}

	private fun addRule(rule: SpotFarmMobRule, message: String): Boolean {
		armed = null
		if (work.spotFarmRules.size >= SpotFarmMobRule.MAX_RULES) {
			setStatus("At most ${SpotFarmMobRule.MAX_RULES} mob rules.", error = true)
			layoutAll()
			return false
		}
		work.spotFarmRules.add(rule)
		ruleIndex = work.spotFarmRules.lastIndex
		editorScroll = 0
		commit(message)
		ruleList.reveal(ruleIndex)
		layoutAll()
		return true
	}

	private fun deleteRule() {
		val rule = selectedRule() ?: return
		if (confirmed(deleteRuleButton)) {
			work.spotFarmRules.removeAt(ruleIndex)
			editorScroll = 0
			commit("deleted ${rule.label}")
		} else {
			setStatus("Click again to delete ${rule.label}.", error = false)
		}
		layoutAll()
	}

	private fun openImportMenu() {
		if (importMenu.close()) return
		val candidates = mod.config().espRules.filter { SpotFarmMobRule.importable(it) }
		if (candidates.isEmpty()) {
			setStatus("No Custom ESP rule to import: only Name, Mob and Hypixel Mob rules with a filter work.", error = true)
			return
		}
		val rules = work.spotFarmRules
		val entries = candidates.map { espRule ->
			val farmRule = SpotFarmMobRule.fromEspRule(espRule)
			val added = farmRule != null && rules.any { SpotFarmPresets.equalRule(it, farmRule) }
			val name = EspRule.cleanText(espRule.name, SpotFarmMobRule.MAX_LABEL_LENGTH).ifBlank { "Unnamed rule" }
			XclipsenContextMenu.Action(
				"$name · ${espRule.kind().displayName}${if (added) " (added)" else ""}",
				enabled = farmRule != null && !added && rules.size < SpotFarmMobRule.MAX_RULES,
			) { importRule(espRule) }
		}
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		importBelow = height - margin - importButton.bottom >= importButton.y - margin
		importMenu.open(importButton.x, if (importBelow) importButton.bottom + 2 else importButton.y - 2, entries)
	}

	private fun importRule(espRule: EspRule) {
		val rule = SpotFarmMobRule.fromEspRule(espRule) ?: return
		addRule(rule, "imported ${rule.label} from Custom ESP")
	}

	private fun applyPreset(preset: SpotFarmPresets.Preset) {
		armed = null
		if (edit { SpotFarmSpotEditor.applyPreset(work, preset) }) {
			SpotFarmPresets.spot(preset)?.let { template ->
				val index = work.spotFarmSpots.indexOfFirst { it.island == template.island.name && it.name.equals(template.name, ignoreCase = true) }
				if (index >= 0) spotIndex = index
			}
		}
		layoutAll()
	}

	/** Applies a switch or cycling chip to the selected rule; it saves with the next save point like typed text. */
	private fun changeRule(change: (SpotFarmMobRule) -> Unit) {
		val rule = selectedRule() ?: return
		change(rule)
		layoutAll()
	}

	// ---- Spots and boxes ----

	private fun selectSpotRow(index: Int) {
		if (index !in work.spotFarmSpots.indices) return
		if (index != spotIndex) {
			spotIndex = index
			armed = null
			boxList.scroll = 0
		}
		spotList.reveal(index)
		selectedSpot()?.let { boxList.reveal(it.selectedBox) }
		layoutAll()
	}

	private fun newSpot() {
		armed = null
		val island = LocationTracker.currentIsland
		if (island in UNPLACEABLE_ISLANDS && !devWorld()) {
			setStatus("Not on a known SkyBlock island: a new spot belongs to the island you stand on.", error = true)
			layoutAll()
			return
		}
		val created = edit {
			val spot = SpotFarmSpotEditor.newSpot(work, spotNameDraft, island)
			spotIndex = work.spotFarmSpots.indexOf(spot)
			"created ${spot.name} on ${spot.islandName()}, now the active spot there"
		}
		if (created) {
			spotNameField.value = ""
			spotList.reveal(spotIndex)
		}
		layoutAll()
	}

	private fun renameSpot() {
		armed = null
		val spot = selectedSpot() ?: return
		if (edit { SpotFarmSpotEditor.renameSpot(work, spot, spotNameDraft) }) spotNameField.value = ""
		layoutAll()
	}

	private fun deleteSpot() {
		val spot = selectedSpot() ?: return
		when {
			SpotFarmBot.runningSpot()?.id == spot.id -> {
				armed = null
				setStatus("Stop the bot before deleting the spot it farms.", error = true)
			}
			confirmed(deleteSpotButton) -> edit { SpotFarmSpotEditor.deleteSpot(work, spot) }
			else -> setStatus("Click again to delete ${spot.name} with its ${spot.boxes.size} boxes.", error = false)
		}
		layoutAll()
	}

	private fun activateSpot() {
		armed = null
		val spot = selectedSpot() ?: return
		edit { SpotFarmSpotEditor.selectSpot(work, spot) }
		layoutAll()
	}

	private fun selectBoxRow(index: Int) {
		val spot = selectedSpot() ?: return
		if (index !in spot.boxes.indices) return
		armed = null
		if (index != spot.selectedBox) edit { SpotFarmSpotEditor.selectBox(spot, index) }
		boxList.reveal(index)
		layoutAll()
	}

	private fun addBoxHere() {
		armed = null
		val spot = selectedSpot() ?: return
		val pos = minecraft.player?.blockPosition()
		when {
			pos == null -> setStatus("Join a world first.", error = true)
			!onSpotIsland(spot) -> setStatus("Go to ${spot.islandName()} to add a box at your position.", error = true)
			edit { SpotFarmSpotEditor.addBoxAt(spot, pos) } -> selectedSpot()?.let { boxList.reveal(it.selectedBox) }
		}
		layoutAll()
	}

	private fun removeBox() {
		val spot = selectedSpot() ?: return
		if (spot.boxes.isEmpty()) return
		val index = spot.selectedBox.coerceIn(0, spot.boxes.lastIndex)
		if (confirmed(removeBoxButton)) {
			edit { SpotFarmSpotEditor.removeBox(spot, index) }
		} else {
			setStatus("Click again to remove ${SpotFarmSpotEditor.boxName(spot, index)}.", error = false)
		}
		layoutAll()
	}

	/** Saves first, then hands the selected box (a new one when the spot has none) to the freecam picker. */
	private fun openFreecam() {
		armed = null
		val spot = selectedSpot() ?: return
		if (!onSpotIsland(spot)) {
			setStatus("Go to ${spot.islandName()} to select its area in freecam.", error = true)
			layoutAll()
			return
		}
		if (SpotFarmBot.isRunning) {
			setStatus("Stop the farm bot before picking an area in freecam.", error = true)
			layoutAll()
			return
		}
		if (!persist()) {
			layoutAll()
			return
		}
		val saved = selectedSpot() ?: return
		val index = if (saved.boxes.isEmpty()) 0 else saved.selectedBox.coerceIn(0, saved.boxes.lastIndex)
		val opened = SpotFarmSpotEditor.openFreecam(this, saved, index) { text, failed ->
			setStatus(sentence(text), error = failed)
			layoutAll()
		}
		if (!opened) {
			setStatus("The freecam picker did not open; the chat says why. /xclipsen spotfarm pos1 and pos2 still work.", error = true)
			layoutAll()
		}
	}

	private fun boxHint(spot: SpotFarmSpot): String = when {
		!onSpotIsland(spot) -> "Go to ${spot.islandName()} to add boxes; there /xclipsen spotfarm pos1 and pos2 set the selected box's corners."
		!spot.active -> "/xclipsen spotfarm pos1 and pos2 set the selected box's corners once this spot is active."
		else -> "/xclipsen spotfarm pos1 and pos2 set the selected box's corners to the block you look at."
	}

	private fun devWorld(): Boolean = LocationTracker.isDevOverride

	/** Whether the player stands on [spot]'s island (anywhere in the dev world), so boxes can be placed at their position. */
	private fun onSpotIsland(spot: SpotFarmSpot): Boolean = SpotFarmSpotEditor.onSpotIsland(spot)

	// ---- Saving ----

	/** Runs [change] on the working copy and saves it; its text, or the edit error, becomes the status. */
	private fun edit(change: () -> String): Boolean {
		val message = try {
			change()
		} catch (failure: SpotFarmSpotEditor.EditError) {
			setStatus(sentence(failure.message.orEmpty()), error = true)
			return false
		}
		commit(message)
		return true
	}

	private fun commit(message: String) {
		if (persist()) setStatus(sentence(message), error = false)
		syncFields()
	}

	/**
	 * Normalizes the working copy and saves it when it changed, writing only the Spot Farming lists onto a fresh copy of
	 * the live config. False, with the reason in the status, when the file could not be written.
	 */
	private fun persist(): Boolean {
		if (snapshotOf(work) == savedSnapshot) return true
		normalizeWork()
		val snapshot = snapshotOf(work)
		if (snapshot == savedSnapshot) return true
		val candidate = mod.config().copy()
		candidate.spotFarmRules = work.spotFarmRules.map(SpotFarmMobRule::copy).toMutableList()
		candidate.spotFarmSpots = work.spotFarmSpots.map(SpotFarmSpot::copy).toMutableList()
		candidate.spotFarmSelectedSpotId = work.spotFarmSelectedSpotId
		try {
			mod.saveAndApplyConfig(candidate)
		} catch (exception: IOException) {
			LOGGER.warn("Could not save the Spot Farming editor changes", exception)
			setStatus("Could not save the changes; they stay here. Ctrl+S tries again.", error = true)
			return false
		}
		savedSnapshot = snapshot
		liveSnapshot = snapshotOf(mod.config())
		SpotFarmRenderer.invalidate()
		return true
	}

	private fun normalizeWork() {
		work.spotFarmRules = SpotFarmMobRule.normalize(work.spotFarmRules)
		work.spotFarmSpots = SpotFarmSpot.normalize(work.spotFarmSpots)
		val selectedId = work.spotFarmSelectedSpotId.orEmpty()
		work.spotFarmSelectedSpotId = selectedId.takeIf { id -> work.spotFarmSpots.any { it.id == id } }.orEmpty()
	}

	private fun reloadFromLive() {
		val ruleId = selectedRule()?.id
		val spotId = selectedSpot()?.id
		work = mod.config().copy()
		ruleIndex = work.spotFarmRules.indexOfFirst { it.id == ruleId }.takeIf { it >= 0 } ?: ruleIndex
		spotIndex = work.spotFarmSpots.indexOfFirst { it.id == spotId }.takeIf { it >= 0 } ?: spotIndex
		loadedRuleId = null
		savedSnapshot = snapshotOf(work)
		liveSnapshot = savedSnapshot
	}

	private fun snapshotOf(config: BridgeConfig): String =
		"${GSON.toJson(config.spotFarmRules)}|${GSON.toJson(config.spotFarmSpots)}|${config.spotFarmSelectedSpotId}"

	private fun initialSpotIndex(): Int {
		val spots = work.spotFarmSpots
		if (spots.isEmpty()) return -1
		val island = LocationTracker.currentIsland.name
		spots.indexOfFirst { it.active && it.island == island }.takeIf { it >= 0 }?.let { return it }
		spots.indexOfFirst { it.id == work.spotFarmSelectedSpotId }.takeIf { it >= 0 }?.let { return it }
		return 0
	}

	// ---- Selection and fields ----

	private fun selectedRule(): SpotFarmMobRule? = work.spotFarmRules.getOrNull(ruleIndex)

	private fun selectedSpot(): SpotFarmSpot? = work.spotFarmSpots.getOrNull(spotIndex)

	/** Keeps both selections inside their lists and loads the editor when the selected rule changed. */
	private fun fixSelection() {
		val rules = work.spotFarmRules
		ruleIndex = if (rules.isEmpty()) -1 else ruleIndex.coerceIn(0, rules.lastIndex)
		val spots = work.spotFarmSpots
		spotIndex = if (spots.isEmpty()) -1 else spotIndex.coerceIn(0, spots.lastIndex)
		if (selectedRule()?.id != loadedRuleId) loadSelectedRule()
	}

	private fun loadSelectedRule() {
		val rule = selectedRule()
		loadedRuleId = rule?.id
		loadingFields = true
		labelField.value = rule?.label.orEmpty()
		nameField.value = rule?.nameFilter.orEmpty()
		typeField.value = rule?.entityTypeId.orEmpty()
		armorItemField.value = rule?.armorItemFilter.orEmpty()
		loadingFields = false
		listOf(labelField, nameField, typeField, armorItemField).forEach { it.moveCursorToStart(false) }
		listOf(prioritySlider, piecesSlider, slotSlider).forEach(XclipsenSlider::syncFromSource)
	}

	/** After a save normalized the rule: updates only the fields whose text now means something else (a blank label became "Mob"). */
	private fun syncFields() {
		if (!ready) return
		val rule = selectedRule() ?: return
		if (rule.id != loadedRuleId) return
		loadingFields = true
		syncField(labelField, rule.label, SpotFarmMobRule.MAX_LABEL_LENGTH)
		syncField(nameField, rule.nameFilter, SpotFarmMobRule.MAX_FILTER_LENGTH)
		if (EspRule.normalizeRegistryText(EspRule.cleanText(typeField.value, SpotFarmMobRule.MAX_FILTER_LENGTH)) != rule.entityTypeId) {
			typeField.value = rule.entityTypeId
		}
		syncField(armorItemField, rule.armorItemFilter, SpotFarmMobRule.MAX_FILTER_LENGTH)
		loadingFields = false
		listOf(prioritySlider, piecesSlider, slotSlider).forEach(XclipsenSlider::syncFromSource)
	}

	private fun syncField(field: EditBox, value: String, limit: Int) {
		if (EspRule.cleanText(field.value, limit) != value) field.value = value
	}

	private fun confirmed(button: AbstractWidget): Boolean {
		if (armed === button) {
			armed = null
			return true
		}
		armed = button
		return false
	}

	private fun showSection(next: Section) {
		if (section == next) return
		section = next
		armed = null
		importMenu.close()
		layoutAll()
	}

	private fun setStatus(message: String, error: Boolean) {
		status = message
		statusError = error
	}

	private fun sentence(text: String): String {
		val capitalized = text.replaceFirstChar { it.uppercase(Locale.ROOT) }
		return if (capitalized.endsWith(".")) capitalized else "$capitalized."
	}

	// ---- Widgets and layout ----

	private fun editorField(maxLength: Int, hint: String, onChange: (SpotFarmMobRule, String) -> Unit): EditBox {
		val field = EditBox(font, 0, 0, 150, XclipsenUiTokens.CONTROL_HEIGHT, Component.literal(hint))
		field.setMaxLength(maxLength)
		field.setHint(Component.literal(hint))
		field.setBordered(true)
		field.setResponder { value ->
			val rule = selectedRule()
			if (!loadingFields && rule != null) {
				onChange(rule, value)
				layoutAll()
			}
		}
		return editorWidget(field)
	}

	private fun editorChip(label: () -> String, tooltip: String, change: (SpotFarmMobRule) -> Unit): XclipsenChipButton =
		editorWidget(XclipsenChipButton(label, { changeRule(change) }, tooltip = tooltip))

	private fun <T : AbstractWidget> editorWidget(widget: T): T {
		editorWidgets += widget
		return addRenderableWidget(widget)
	}

	private fun <T : AbstractWidget> pageWidget(group: MutableList<AbstractWidget>, widget: T): T {
		group += widget
		return addRenderableWidget(widget)
	}

	private fun addRows(list: RowList) {
		repeat(list.capacity()) { slot -> list.rows += addRenderableWidget(RowButton(list, slot)) }
	}

	private fun placeLists(b: Layout) {
		val listLeft = b.left + PANE_PADDING
		val listRight = b.listRight - SCROLLBAR_GUTTER
		val listBottom = b.controlRowA - GAP
		ruleList.setBounds(listLeft, b.bodyTop + LIST_TOP, listRight, listBottom)
		spotList.setBounds(listLeft, b.bodyTop + LIST_TOP, listRight, listBottom)
		boxList.setBounds(b.detailLeft + PANE_PADDING, b.bodyTop + BOX_LIST_TOP, b.right - SCROLLBAR_GUTTER, b.hintTop - GAP)
	}

	private fun placeRow(widgets: List<AbstractWidget>, left: Int, right: Int, y: Int) {
		val width = ((right - left - GAP * (widgets.size - 1)) / widgets.size).coerceAtLeast(1)
		widgets.forEachIndexed { index, widget -> widget.setRectangle(width, XclipsenUiTokens.CONTROL_HEIGHT, left + index * (width + GAP), y) }
	}

	private fun layoutAll() {
		if (!ready) return
		val b = bounds()
		fixSelection()
		val rulesShown = section == Section.RULES
		val spot = selectedSpot()
		spotsTab.setRectangle(TAB_WIDTH, TAB_HEIGHT, b.right - TAB_WIDTH, b.top + TAB_TOP)
		rulesTab.setRectangle(TAB_WIDTH, TAB_HEIGHT, b.right - TAB_WIDTH * 2 - GAP, b.top + TAB_TOP)
		XclipsenScreenChrome.layoutFooter(b.frameRight, b.frameBottom, doneButton)

		placeLists(b)
		ruleList.layout(rulesShown)
		spotList.layout(!rulesShown)
		boxList.layout(!rulesShown && spot != null)
		val paneLeft = b.left + PANE_PADDING
		val paneRight = b.listRight - PANE_PADDING
		placeRow(listOf(addRuleButton, deleteRuleButton, importButton), paneLeft, paneRight, b.controlRowA)
		placeRow(listOf(graveyardButton, cryptButton), paneLeft, paneRight, b.controlRowB)
		val newWidth = NEW_BUTTON_WIDTH.coerceAtMost((paneRight - paneLeft - GAP) / 2)
		spotNameField.setRectangle(paneRight - paneLeft - newWidth - GAP, XclipsenUiTokens.CONTROL_HEIGHT, paneLeft, b.controlRowA)
		newSpotButton.setRectangle(newWidth, XclipsenUiTokens.CONTROL_HEIGHT, paneRight - newWidth, b.controlRowA)
		placeRow(listOf(renameSpotButton, deleteSpotButton, activateSpotButton), paneLeft, paneRight, b.controlRowB)
		placeRow(listOf(addBoxButton, removeBoxButton, freecamButton), b.detailLeft + PANE_PADDING, b.right - PANE_PADDING, b.controlRowB)

		rulePageWidgets.forEach { it.visible = rulesShown }
		spotPageWidgets.forEach { it.visible = !rulesShown }
		boxWidgets.forEach { it.visible = !rulesShown && spot != null }
		val ruleCount = work.spotFarmRules.size
		addRuleButton.active = ruleCount < SpotFarmMobRule.MAX_RULES
		deleteRuleButton.active = selectedRule() != null
		importButton.active = ruleCount < SpotFarmMobRule.MAX_RULES
		newSpotButton.active = work.spotFarmSpots.size < SpotFarmSpot.MAX_SPOTS
		renameSpotButton.active = spot != null
		deleteSpotButton.active = spot != null
		activateSpotButton.active = spot != null && !(spot.active && work.spotFarmSelectedSpotId == spot.id)
		val here = spot != null && onSpotIsland(spot)
		addBoxButton.active = here && (spot?.boxes?.size ?: 0) < SpotFarmSpot.MAX_BOXES
		removeBoxButton.active = spot != null && spot.boxes.isNotEmpty()
		freecamButton.active = here
		boxHintLines = if (!rulesShown && spot != null) {
			font.split(Component.literal(boxHint(spot)), (b.right - b.detailLeft - 16).coerceAtLeast(1)).take(HINT_LINES)
		} else {
			emptyList()
		}
		if (armed?.let { !it.visible || !it.active } == true) armed = null

		layoutEditor(b)
		val maxScroll = (editorContentHeight - (b.editorBottom - b.editorTop)).coerceAtLeast(0)
		if (editorScroll !in 0..maxScroll) {
			editorScroll = editorScroll.coerceIn(0, maxScroll)
			layoutEditor(b)
		}
		(focused as? AbstractWidget)?.let { if (!it.visible || !it.active) setFocused(null) }
		if (!rulesShown || !importButton.active) importMenu.close()
	}

	/** The rule editor: one scrolling column; widgets outside the viewport are hidden, texts are drawn scissored. */
	private fun layoutEditor(b: Layout) {
		editorTexts.clear()
		val rule = selectedRule()
		if (section != Section.RULES || rule == null) {
			editorWidgets.forEach { it.visible = false }
			editorContentHeight = 0
			return
		}
		val left = b.detailLeft + EDITOR_PADDING
		val contentWidth = (b.right - EDITOR_PADDING - left).coerceAtLeast(1)
		var y = b.editorTop - editorScroll
		val placed = HashSet<AbstractWidget>()

		fun place(widget: AbstractWidget, x: Int, top: Int, width: Int) {
			widget.setRectangle(width.coerceAtLeast(1), XclipsenUiTokens.CONTROL_HEIGHT, x, top)
			placed += widget
		}
		fun heading(text: String) {
			y += GAP
			editorTexts += EditorText(text, left, y + 2, XclipsenUiTokens.ACCENT)
			y += HEADING_HEIGHT
		}
		fun note(text: String, color: Int = XclipsenUiTokens.TEXT_MUTED) {
			editorTexts += EditorText(XclipsenControlRenderer.trimToWidth(font, text, contentWidth), left, y + 1, color)
			y += NOTE_HEIGHT
		}
		fun flow(widgets: List<AbstractWidget>, minWidth: Int) {
			val maxColumns = ((contentWidth + GAP) / (minWidth + GAP)).coerceIn(1, widgets.size)
			val rows = (widgets.size + maxColumns - 1) / maxColumns
			val columns = (widgets.size + rows - 1) / rows
			val cellWidth = (contentWidth - GAP * (columns - 1)) / columns
			widgets.forEachIndexed { index, widget ->
				place(widget, left + (index % columns) * (cellWidth + GAP), y + (index / columns) * (XclipsenUiTokens.CONTROL_HEIGHT + GAP), cellWidth)
			}
			y += rows * (XclipsenUiTokens.CONTROL_HEIGHT + GAP)
		}
		fun split(main: AbstractWidget, side: AbstractWidget, sideWidth: Int) {
			if (contentWidth - sideWidth - GAP < MIN_FIELD_WIDTH) {
				flow(listOf(main, side), contentWidth)
				return
			}
			place(main, left, y, contentWidth - sideWidth - GAP)
			place(side, left + contentWidth - sideWidth, y, sideWidth)
			y += XclipsenUiTokens.CONTROL_HEIGHT + GAP
		}

		val armor = rule.armorFilter()
		heading("RULE")
		split(labelField, enabledToggle, TOGGLE_WIDTH)
		val problem = ruleProblem(rule)
		note(problem ?: "Matches: ${ruleSummary(rule)}", if (problem != null) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED)
		heading("MATCH")
		split(nameField, matchChip, SIDE_WIDTH)
		split(typeField, groupChip, SIDE_WIDTH)
		heading("ARMOR")
		flow(listOf(armorChip, piecesSlider), SIDE_WIDTH)
		if (armor == SpotFarmArmor.ITEM_ID) flow(listOf(armorItemField), 1)
		heading("PRIORITY")
		flow(listOf(prioritySlider), 1)
		note("When several mobs match, the higher priority wins over distance.")
		heading("WEAPON")
		flow(listOf(overrideToggle), 1)
		flow(listOf(slotSlider, attackChip), SIDE_WIDTH)
		note(if (rule.weaponOverride) "This mob gets its own hotbar slot and click." else "Off: the global weapon slot and click apply.")
		editorContentHeight = y + editorScroll - b.editorTop

		for (widget in editorWidgets) {
			widget.visible = widget in placed && widget.y >= b.editorTop && widget.bottom <= b.editorBottom
		}
		piecesSlider.active = armor != SpotFarmArmor.ANY && armor != SpotFarmArmor.NONE
		slotSlider.active = rule.weaponOverride
		attackChip.active = rule.weaponOverride
		typeField.setTextColor(if (knownType(typeField.value)) XclipsenUiTokens.TEXT_PRIMARY else XclipsenUiTokens.TEXT_ERROR)
	}

	private fun bounds(): Layout {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		val frameLeft = margin
		val frameRight = (width - margin).coerceAtLeast(frameLeft + MIN_FRAME_WIDTH)
		val top = margin
		val frameBottom = (height - margin).coerceAtLeast(top + MIN_FRAME_HEIGHT)
		val left = frameLeft + PANE_INSET
		val right = frameRight - PANE_INSET
		val footerTop = frameBottom - XclipsenScreenChrome.FOOTER_HEIGHT
		val bodyTop = top + XclipsenScreenChrome.HEADER_HEIGHT + PANE_INSET
		val bodyBottom = footerTop - PANE_INSET
		val total = right - left
		val listWidth = (total * LIST_SHARE).toInt().coerceIn(MIN_LIST_WIDTH, MAX_LIST_WIDTH).coerceAtMost(total - MIN_DETAIL_WIDTH)
		return Layout(
			frameLeft = frameLeft,
			frameRight = frameRight,
			top = top,
			frameBottom = frameBottom,
			left = left,
			right = right,
			bodyTop = bodyTop,
			bodyBottom = bodyBottom,
			footerTop = footerTop,
			listRight = left + listWidth,
			detailLeft = left + listWidth + PANE_INSET,
		)
	}

	private fun importViewport(): XclipsenPickerBounds {
		val margin = XclipsenUiTokens.SCREEN_MARGIN
		return if (importBelow) {
			XclipsenPickerBounds(margin, importButton.bottom + 2, width - margin, height - margin)
		} else {
			XclipsenPickerBounds(margin, margin, width - margin, importButton.y - 2)
		}
	}

	// ---- Drawing ----

	private fun drawRulesPage(context: GuiGraphicsExtractor, b: Layout) {
		val listWidth = b.listRight - b.left
		if (work.spotFarmRules.isEmpty()) {
			centered(context, "No mob rules yet", (b.left + b.listRight) / 2, ruleList.top + 12, listWidth, XclipsenUiTokens.TEXT_PRIMARY)
			centered(context, "Add one, import one or pick a preset", (b.left + b.listRight) / 2, ruleList.top + 26, listWidth, XclipsenUiTokens.TEXT_MUTED)
		}
		ruleList.drawScrollbar(context)
		context.enableScissor(b.detailLeft, b.editorTop, b.right, b.editorBottom)
		for (text in editorTexts) context.text(font, text.text, text.x, text.y, text.color, false)
		context.disableScissor()
		if (selectedRule() == null) {
			centered(context, "Select a rule or add one", (b.detailLeft + b.right) / 2, (b.editorTop + b.editorBottom) / 2 - 4, b.right - b.detailLeft, XclipsenUiTokens.TEXT_MUTED)
		}
		val viewport = b.editorBottom - b.editorTop
		XclipsenScreenChrome.drawScrollbar(
			context,
			b.right - 4,
			b.editorTop,
			b.editorBottom,
			editorScroll,
			(editorContentHeight - viewport).coerceAtLeast(0),
			viewport,
			editorContentHeight,
		)
	}

	private fun drawSpotsPage(context: GuiGraphicsExtractor, b: Layout) {
		val listWidth = b.listRight - b.left
		if (work.spotFarmSpots.isEmpty()) {
			centered(context, "No spots yet", (b.left + b.listRight) / 2, spotList.top + 12, listWidth, XclipsenUiTokens.TEXT_PRIMARY)
			centered(context, "Name one below and press + New", (b.left + b.listRight) / 2, spotList.top + 26, listWidth, XclipsenUiTokens.TEXT_MUTED)
		}
		spotList.drawScrollbar(context)
		val spot = selectedSpot()
		val paneWidth = b.right - b.detailLeft
		val center = (b.detailLeft + b.right) / 2
		if (spot == null) {
			centered(context, "Select a spot or create one", center, (b.bodyTop + b.bodyBottom) / 2 - 4, paneWidth, XclipsenUiTokens.TEXT_MUTED)
			return
		}
		val textLeft = b.detailLeft + 8
		val summary = "${spot.islandName()} · ${if (spot.active) "active" else "not active"} · ${spot.boxes.size}/${SpotFarmSpot.MAX_BOXES} boxes"
		context.text(font, XclipsenControlRenderer.trimToWidth(font, summary, b.right - textLeft - 8), textLeft, b.bodyTop + SUMMARY_Y, XclipsenUiTokens.TEXT_MUTED, false)
		if (spot.boxes.isEmpty()) {
			centered(context, "No boxes yet", center, boxList.top + 8, paneWidth, XclipsenUiTokens.TEXT_PRIMARY)
		}
		boxList.drawScrollbar(context)
		boxHintLines.forEachIndexed { index, line -> context.text(font, line, textLeft, b.hintTop + index * NOTE_HEIGHT, XclipsenUiTokens.TEXT_MUTED, false) }
	}

	private fun drawRuleRow(context: GuiGraphicsExtractor, row: RowButton, index: Int) {
		val rule = work.spotFarmRules.getOrNull(index) ?: return
		XclipsenControlRenderer.drawSurface(context, row, selected = index == ruleIndex)
		val switchLeft = row.switchLeft()
		val textLeft = row.x + ROW_TEXT_INSET
		val priority = "prio ${rule.priority}"
		val priorityLeft = switchLeft - ROW_TEXT_INSET - font.width(priority)
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, rule.label, priorityLeft - textLeft - GAP),
			textLeft,
			row.y + 4,
			if (rule.enabled) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_DISABLED,
			false,
		)
		context.text(font, priority, priorityLeft, row.y + 4, XclipsenUiTokens.TEXT_MUTED, false)
		val problem = ruleProblem(rule)
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, problem ?: ruleSummary(rule), switchLeft - textLeft - GAP),
			textLeft,
			row.y + 15,
			if (problem != null) XclipsenUiTokens.TEXT_ERROR else XclipsenUiTokens.TEXT_MUTED,
			false,
		)
		XclipsenControlRenderer.drawSwitch(context, switchLeft, row.y + (row.height - XclipsenControlRenderer.SWITCH_HEIGHT) / 2, rule.enabled, enabled = true)
	}

	private fun drawSpotRow(context: GuiGraphicsExtractor, row: RowButton, index: Int) {
		val spot = work.spotFarmSpots.getOrNull(index) ?: return
		XclipsenControlRenderer.drawSurface(context, row, selected = index == spotIndex)
		val textLeft = row.x + ROW_TEXT_INSET
		val textRight = row.right - ROW_TEXT_INSET
		val nameRight = if (spot.active) drawTag(context, ACTIVE_TAG, textRight, row.y + 4) - GAP else textRight
		context.text(font, XclipsenControlRenderer.trimToWidth(font, spot.name, nameRight - textLeft), textLeft, row.y + 4, XclipsenUiTokens.TEXT_WHITE, false)
		val here = if (spot.island == LocationTracker.currentIsland.name) " (here)" else ""
		val boxes = "${spot.boxes.size} ${if (spot.boxes.size == 1) "box" else "boxes"}"
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, "${spot.islandName()}$here · $boxes", textRight - textLeft),
			textLeft,
			row.y + 15,
			XclipsenUiTokens.TEXT_MUTED,
			false,
		)
	}

	private fun drawBoxRow(context: GuiGraphicsExtractor, row: RowButton, index: Int) {
		val spot = selectedSpot() ?: return
		val box = spot.boxes.getOrNull(index) ?: return
		val selected = index == spot.selectedBox.coerceIn(0, spot.boxes.lastIndex)
		XclipsenControlRenderer.drawSurface(context, row, selected = selected)
		val textLeft = row.x + ROW_TEXT_INSET
		val textRight = row.right - ROW_TEXT_INSET
		val nameRight = if (selected) drawTag(context, SELECTED_TAG, textRight, row.y + 4) - GAP else textRight
		context.text(
			font,
			XclipsenControlRenderer.trimToWidth(font, SpotFarmSpotEditor.boxName(spot, index), nameRight - textLeft),
			textLeft,
			row.y + 4,
			XclipsenUiTokens.TEXT_WHITE,
			false,
		)
		context.text(font, XclipsenControlRenderer.trimToWidth(font, box.box().describe(), textRight - textLeft), textLeft, row.y + 15, XclipsenUiTokens.TEXT_MUTED, false)
	}

	/** Draws [tag] right-aligned at [right] in the accent color and returns its left edge. */
	private fun drawTag(context: GuiGraphicsExtractor, tag: String, right: Int, y: Int): Int {
		val left = right - font.width(tag)
		context.text(font, tag, left, y, XclipsenUiTokens.ACCENT, false)
		return left
	}

	private fun centered(context: GuiGraphicsExtractor, text: String, centerX: Int, y: Int, width: Int, color: Int) {
		context.centeredText(font, XclipsenControlRenderer.trimToWidth(font, text, width - 12), centerX, y, color)
	}

	// ---- Texts ----

	private fun subtitle(): String {
		val rules = work.spotFarmRules.size
		val spots = work.spotFarmSpots.size
		val running = if (SpotFarmBot.isRunning) " · bot running" else ""
		return "$rules ${if (rules == 1) "rule" else "rules"} · $spots ${if (spots == 1) "spot" else "spots"}$running"
	}

	/** Why [rule] cannot match any mob, or null. */
	private fun ruleProblem(rule: SpotFarmMobRule): String? = when {
		!rule.hasFilter() -> "No filter yet: this rule matches nothing"
		rule.armorFilter() == SpotFarmArmor.ITEM_ID && rule.armorItemFilter.isBlank() -> "No armor item ID part yet: matches nothing"
		!knownType(rule.entityTypeId) -> "Unknown entity type: matches nothing"
		else -> null
	}

	/** The filters of [rule] in short: name, group, entity type and armor. */
	private fun ruleSummary(rule: SpotFarmMobRule): String = buildList {
		if (rule.nameFilter.isNotBlank()) {
			add(
				when (rule.matchMode()) {
					EspNameMatchMode.CONTAINS -> "\"${rule.nameFilter}\""
					EspNameMatchMode.EXACT -> "=\"${rule.nameFilter}\""
					EspNameMatchMode.STARTS_WITH -> "\"${rule.nameFilter}…\""
				},
			)
		}
		rule.group()?.let { add("${it.displayName} group") }
		if (rule.entityTypeId.isNotBlank()) add(rule.entityTypeId.removePrefix("minecraft:"))
		val pieces = if (rule.minArmorPieces > 1) " x${rule.minArmorPieces}" else ""
		when (val armor = rule.armorFilter()) {
			SpotFarmArmor.ANY -> Unit
			SpotFarmArmor.NONE -> add("no armor")
			SpotFarmArmor.ITEM_ID -> add("armor \"${rule.armorItemFilter}\"$pieces")
			else -> add("${armor.label.lowercase(Locale.ROOT)} armor$pieces")
		}
	}.joinToString(" · ")

	/** Whether [raw] is blank (any mob) or names a registered entity type; cached, as rows ask every frame. */
	private fun knownType(raw: String): Boolean {
		val id = EspRule.normalizeRegistryText(EspRule.cleanText(raw, SpotFarmMobRule.MAX_FILTER_LENGTH))
		if (id.isEmpty()) return true
		return knownTypes.getOrPut(id) {
			if (knownTypes.size >= MAX_CACHED_TYPES) knownTypes.clear()
			Identifier.tryParse(id)?.let(BuiltInRegistries.ENTITY_TYPE::containsKey) == true
		}
	}

	private fun matchModeLabel(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "Contains"
		EspNameMatchMode.EXACT -> "Exact"
		EspNameMatchMode.STARTS_WITH -> "Starts with"
	}

	private fun nextMatchMode(mode: EspNameMatchMode): EspNameMatchMode = EspNameMatchMode.entries[(mode.ordinal + 1) % EspNameMatchMode.entries.size]

	/** The group after [group], with "none" before the first and after the last. */
	private fun nextGroup(group: EspHypixelMobGroup?): EspHypixelMobGroup? =
		EspHypixelMobGroup.entries.getOrNull(if (group == null) 0 else group.ordinal + 1)

	private fun wholeNumber(value: Double): String = value.roundToInt().toString()

	/** One scrolling list of two-line rows: [rows] are slot buttons that show whichever entry is scrolled into them. */
	private abstract inner class RowList(val hasSwitch: Boolean = false) {
		val rows = ArrayList<RowButton>()
		var scroll = 0
		var left = 0
		var top = 0
		var right = 0
		var bottom = 0

		abstract fun count(): Int
		abstract fun select(index: Int)
		abstract fun drawRow(context: GuiGraphicsExtractor, row: RowButton, index: Int)
		abstract fun narration(index: Int): String
		open fun toggle(index: Int) {}

		fun capacity(): Int = ((bottom - top + ROW_GAP) / ROW_PITCH).coerceAtLeast(1)

		fun maxScroll(): Int = (count() - capacity()).coerceAtLeast(0)

		fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

		fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
			this.left = left
			this.top = top
			this.right = right
			this.bottom = bottom
		}

		fun layout(shown: Boolean) {
			scroll = scroll.coerceIn(0, maxScroll())
			val capacity = capacity()
			rows.forEach { row ->
				row.setRectangle((right - left).coerceAtLeast(1), ROW_HEIGHT, left, top + row.slot * ROW_PITCH)
				row.visible = shown && row.slot < capacity && scroll + row.slot < count()
			}
		}

		fun scrollBy(direction: Int) {
			scroll = (scroll + direction).coerceIn(0, maxScroll())
		}

		fun reveal(index: Int) {
			if (index < 0) return
			if (index < scroll) scroll = index
			if (index >= scroll + capacity()) scroll = index - capacity() + 1
			scroll = scroll.coerceIn(0, maxScroll())
		}

		fun drawScrollbar(context: GuiGraphicsExtractor) {
			XclipsenScreenChrome.drawScrollbar(context, right + 2, top, bottom, scroll, maxScroll(), capacity(), count())
		}
	}

	/** One slot of a [RowList]: a click selects its entry; on a list with switches, a click on the switch toggles it. */
	private inner class RowButton(val list: RowList, val slot: Int) : AbstractButton(0, 0, 100, ROW_HEIGHT, Component.empty()) {
		fun index(): Int = list.scroll + slot

		fun switchLeft(): Int = right - XclipsenControlRenderer.SWITCH_WIDTH - ROW_TEXT_INSET

		override fun onPress(input: InputWithModifiers) {
			list.select(index())
		}

		override fun onClick(event: MouseButtonEvent, doubled: Boolean) {
			val index = index()
			if (index !in 0 until list.count()) return
			if (list.hasSwitch && event.x() >= switchLeft() - SWITCH_HIT_SLACK) list.toggle(index) else list.select(index)
		}

		override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
			val index = index()
			if (index in 0 until list.count()) list.drawRow(context, this, index)
		}

		override fun updateWidgetNarration(output: NarrationElementOutput) {
			message = Component.literal(list.narration(index()))
			defaultButtonNarrationText(output)
		}
	}

	private data class EditorText(val text: String, val x: Int, val y: Int, val color: Int)

	/** The window spans the frame fields; [left]/[right] are the inset content edges of the two panes. */
	private data class Layout(
		val frameLeft: Int,
		val frameRight: Int,
		val top: Int,
		val frameBottom: Int,
		val left: Int,
		val right: Int,
		val bodyTop: Int,
		val bodyBottom: Int,
		val footerTop: Int,
		val listRight: Int,
		val detailLeft: Int,
	) {
		/** The lower and upper button rows at the bottom of both panes. */
		val controlRowB: Int get() = bodyBottom - PANE_PADDING - XclipsenUiTokens.CONTROL_HEIGHT
		val controlRowA: Int get() = controlRowB - GAP - XclipsenUiTokens.CONTROL_HEIGHT
		/** The box hint lines sit above the box buttons. */
		val hintTop: Int get() = controlRowB - GAP - HINT_LINES * NOTE_HEIGHT
		val editorTop: Int get() = bodyTop + PANE_PADDING
		val editorBottom: Int get() = bodyBottom - PANE_PADDING
	}

	private companion object {
		const val TITLE = "Spot Farming"
		const val MIN_FRAME_WIDTH = 300
		const val MIN_FRAME_HEIGHT = 200
		const val PANE_INSET = XclipsenUiTokens.SPACING_SM
		const val PANE_PADDING = XclipsenUiTokens.SPACING_XS
		const val GAP = XclipsenUiTokens.SPACING_XS
		const val LIST_SHARE = 0.42
		const val MIN_LIST_WIDTH = 150
		const val MAX_LIST_WIDTH = 280
		const val MIN_DETAIL_WIDTH = 150
		const val TAB_WIDTH = 78
		const val TAB_HEIGHT = 18
		const val TAB_TOP = 4
		const val NEW_BUTTON_WIDTH = 64
		const val ROW_HEIGHT = 26
		const val ROW_GAP = 2
		const val ROW_PITCH = ROW_HEIGHT + ROW_GAP
		const val ROW_TEXT_INSET = 6
		const val SWITCH_HIT_SLACK = 4
		const val SCROLLBAR_GUTTER = 8
		const val LIST_TOP = 20
		const val SUMMARY_Y = 19
		const val BOX_LIST_TOP = 32
		const val HINT_LINES = 3
		const val NOTE_HEIGHT = 11
		const val HEADING_HEIGHT = 14
		const val EDITOR_PADDING = 8
		const val SIDE_WIDTH = 112
		const val TOGGLE_WIDTH = 96
		const val MIN_FIELD_WIDTH = 90
		const val SCROLL_STEP = 18
		const val MAX_CACHED_TYPES = 64
		const val ACTIVE_TAG = "ACTIVE"
		const val SELECTED_TAG = "SELECTED"
		val UNPLACEABLE_ISLANDS = setOf(IslandType.NONE, IslandType.UNKNOWN, IslandType.ANY)
		val GSON = Gson()
		val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_mod/spotfarm")
	}
}
