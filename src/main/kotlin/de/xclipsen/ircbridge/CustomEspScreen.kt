package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.SettingsFormBuilder
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.IdentityHashMap
import java.util.Locale

/**
 * The Custom ESP rule editor on the Nebula sub-screen base. The field on top adds rules: while it is in use, the detail
 * pane shows what is around the player and everything that matches the text ([EspFinderCanvas]), and one click makes the
 * finished rule. The list shows the rules under their categories (an "Uncategorized" group first while categories exist):
 * a category row has a chevron and a checkbox that pauses all of its rules, a rule row its target item, its colour and a
 * checkbox that switches it. Rules are dragged between rows and into other categories (Alt copies them), categories
 * dragged to reorder them, results of the field dragged to their place in the list, and a colour onto another rule; the
 * arrow tools move the selection by one step. Several rules can be marked (Ctrl+click, Shift+click, Ctrl+A) and edited
 * together. The detail pane shows the selected rule on one page, with the less used settings under "More", a category's
 * form, or what several marked rules have in common.
 *
 * Edits go into working copies of the rules and categories and are saved shortly after the last one, and on Done, Back,
 * Escape, Ctrl+S or when the screen goes away. Each of them can be undone with Ctrl+Z, also after the editor was closed
 * and opened again. While a switched-on rule is incomplete nothing is saved in between; leaving switches it off with a
 * note, like block rules past the limit. The module switch lives in the module's ClickGUI row. The screen is local and
 * sends no packets.
 */
class CustomEspScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(
	parent, mod, ConfigSection.CUSTOM_ESP, "Custom ESP", menuTab = XclipsenMenuTab.ESP, topFieldHint = "Add: type a mob, player, block or item", singleLineList = true,
) {
	/** The kinds of conditions a rule can wait for; several may be on, and then all of them must hold. */
	private enum class ConditionKind(val label: String) { ALWAYS("Always"), COMMISSION("Commission"), EVENT("Event"), ZONE("Zone") }

	private enum class Event(val label: String) { GOBLIN_RAID("Goblin Raid"), RAFFLE("Raffle") }

	private enum class Alert(val label: String) { SOUND("Sound"), TITLE("Title"), ARROW("Screen edge arrow") }

	private val rules = mod.config().espRules.map(EspRule::copy).toMutableList()
	private val categories = mod.config().espCategories.map(EspCategory::copy).toMutableList()
	/** The undo steps, each what [EspEdits.stateOf] gives; kept after closing while the config still holds the last one. */
	private val history = lastHistory?.takeIf { it.current == EspEdits.stateOf(rules, categories) }
		?: UndoHistory(EspEdits.stateOf(rules, categories), UNDO_STEPS).also { lastHistory = it }
	private var savedState = savedStateOf()
	private var uncategorizedCollapsed = false
	private val items = IdentityHashMap<Any, XclipsenNebulaList.Item>()
	private val icons = EspRuleIcons()
	private val registryIds = HashMap<EspTargetKind, List<String>>()
	private val finder = EspFinderCanvas(font, icons, { rules }, { mod.config().uiAnimationsEnabled }, ::pickResult, ::dragResult, ::focusTopField)
	private var finding = false
	private var finderQuery = ""
	/** The rule that gets another target; null while the finder adds rules. */
	private var retargeting: EspRule? = null
	/** What was selected when the finder opened; it comes back without a pick, and a new rule joins its category. */
	private var selectedBefore: Any? = null
	/** Condition kinds opened by a click while nothing of them is chosen yet. */
	private val openedConditions = IdentityHashMap<EspRule, MutableSet<ConditionKind>>()
	private var moreOpen = false
	/** Set by a pick that rewrites a text field's value (kind, ID list); the fields are recreated after the change. */
	private var reloadFields = false

	// Derived texts and states, refreshed on every change (never per frame).
	private var caption = ""
	private var detailTitle = ""
	private var canMoveUp = false
	private var canMoveDown = false
	private var validationNote: String? = null
	private var pausedNote: String? = null
	private var summaryTitle = ""
	private var summaryDetail = ""
	private var aroundNote: String? = null
	private var aroundCount: Int? = null
	private var countNote = ""
	private var nameSetting: TextSetting? = null
	private var tickCounter = 0
	/** Ticks until the edits are saved; 0 while there are none. */
	private var saveCountdown = 0

	init {
		list.multiSelect = true
		list.colorDrag = true
		list.snapSlot = ::dropSlot
		refreshList()
		rules.firstOrNull()?.let { selectItem(itemFor(it), open = false) }
		if (list.selected == null) panel.setForm(selectionForm())
		refreshDerived()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Undo",
			tooltip = "Take back the last change (Ctrl+Z). Ctrl+Y brings it back.",
			enabled = { saveCountdown > 0 || history.canUndo },
			action = { onUndo(redo = false) },
		),
		FooterAction(
			"Delete",
			XclipsenIcon.TRASH,
			XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Delete what is selected (Delete key); a category keeps its rules. Ctrl+Z brings it back.",
			enabled = { selectedRule() != null || selectedCategory() != null },
			action = ::deleteSelection,
		),
		FooterAction(
			"Duplicate",
			tooltip = "Duplicate the selected rules.",
			enabled = { selectedRule() != null && rules.size < EspRule.MAX_RULES },
			action = ::duplicateRules,
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Changes apply on their own. Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	override fun listTools(): List<ListTool> = listOf(
		ListTool(
			XclipsenIcon.PLUS, "Add a category: it groups rules and switches them on or off together.",
			{ categories.size < EspCategory.MAX_CATEGORIES }, label = "Category",
		) { createCategory(emptyList()) },
		ListTool(XclipsenIcon.CHEVRON_UP, "Move the selection up. When several rules match, the higher rule wins.", { canMoveUp }) { moveSelected(-1) },
		ListTool(XclipsenIcon.CHEVRON_DOWN, "Move the selection down. Rows can also be dragged.", { canMoveDown }) { moveSelected(1) },
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = "No rules yet"

	override fun emptyDetailText(): String = if (rules.isEmpty()) "Type above what you want to see." else "Select a rule or a category."

	override fun detailTitle(): String = detailTitle

	override fun detailCanvas(): DetailCanvas? = if (finding) finder else null

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		if (item != null && finding) stopFinding(restore = false)
		panel.setForm(selectionForm())
		refreshDerived()
	}

	/** A double-click collapses or expands a group row. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		if (item.key !is EspRule) onListExpand(item)
	}

	/** A checkbox of one of several marked rows switches all of them the same way. */
	override fun onListCheck(item: XclipsenNebulaList.Item) {
		val on = when (val key = item.key) {
			is EspRule -> !key.enabled
			is EspCategory -> !key.enabled
			else -> return
		}
		for (row in if (list.isMarked(item)) list.marked() else listOf(item)) {
			(row.key as? EspRule)?.enabled = on
			(row.key as? EspCategory)?.enabled = on
		}
		changed()
	}

	/** A wipe over several checkboxes is one step, made when it ends. */
	override fun onListChecked() {
		if (saveCountdown > 0) commit()
	}

	override fun onListMarksChanged() {
		panel.setForm(selectionForm())
		refreshDerived()
	}

	override fun onListDelete(): Boolean {
		deleteSelection()
		return true
	}

	/** The colour of a rule goes to another one, to every marked one or to a whole category. */
	override fun onListColor(from: XclipsenNebulaList.Item, to: XclipsenNebulaList.Item) {
		val color = (from.key as? EspRule)?.colorHex ?: return
		val targets = rulesOf(if (list.isMarked(to)) list.marked() else listOf(to))
		if (targets.isEmpty()) return
		targets.forEach { it.colorHex = color }
		changed()
		setStatus("${if (targets.size == 1) "${targets[0].shownName()} has" else "${plural(targets.size, "rule")} have"} the color of ${from.title} now.", error = false)
	}

	override fun onListExpand(item: XclipsenNebulaList.Item) {
		when (val key = item.key) {
			is EspCategory -> key.collapsed = !key.collapsed
			UNCATEGORIZED -> uncategorizedCollapsed = !uncategorizedCollapsed
			else -> return
		}
		structureChanged()
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		if (list.marked().size > 1) {
			openMarkedMenu(mouseX, mouseY)
			return
		}
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		val canAddRule = rules.size < EspRule.MAX_RULES
		when (val key = item.key) {
			is EspRule -> {
				entries += XclipsenContextMenu.Action("Enabled", checked = key.enabled) { onListCheck(item) }
				entries += XclipsenContextMenu.Action("Duplicate", enabled = canAddRule, run = ::duplicateRules)
				addMoves(entries, listOf(key))
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", danger = true, run = ::deleteSelection)
			}
			is EspCategory -> {
				entries += XclipsenContextMenu.Action("Enabled", checked = key.enabled) { onListCheck(item) }
				entries += XclipsenContextMenu.Action("Rename") {
					openDetail()
					nameSetting?.let(panel::focusTextLater)
				}
				entries += XclipsenContextMenu.Action("New rule here", enabled = canAddRule) { startFinding() }
				entries += XclipsenContextMenu.Action(if (key.collapsed) "Expand" else "Collapse") { onListExpand(item) }
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", danger = true, run = ::deleteSelection)
			}
			else -> {
				entries += XclipsenContextMenu.Action("New rule here", enabled = canAddRule) { startFinding() }
				entries += XclipsenContextMenu.Action(if (uncategorizedCollapsed) "Expand" else "Collapse") { onListExpand(item) }
			}
		}
		openContextMenu(mouseX, mouseY, entries)
	}

	/** The menu of several marked rows; every entry acts on all of them. */
	private fun openMarkedMenu(mouseX: Int, mouseY: Int) {
		val rows = list.marked()
		val marked = rows.mapNotNull { it.key as? EspRule }
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		val groups = rows.mapNotNull { it.key as? EspCategory }
		val allOn = if (groups.isEmpty()) marked.all(EspRule::enabled) else groups.all(EspCategory::enabled)
		entries += XclipsenContextMenu.Action(if (allOn) "Switch off" else "Switch on") {
			marked.forEach { it.enabled = !allOn }
			groups.forEach { it.enabled = !allOn }
			changed()
		}
		if (groups.isEmpty()) {
			entries += XclipsenContextMenu.Action("Duplicate", enabled = rules.size + marked.size <= EspRule.MAX_RULES, run = ::duplicateRules)
			addMoves(entries, marked)
		}
		entries += XclipsenContextMenu.Separator
		entries += XclipsenContextMenu.Action("Delete ${markedTitle(rows)}", danger = true, run = ::deleteSelection)
		openContextMenu(mouseX, mouseY, entries)
	}

	/** The places [moving] can go to, for those who do not want to drag. */
	private fun addMoves(entries: MutableList<XclipsenContextMenu.Entry>, moving: List<EspRule>) {
		for (category in listOf<EspCategory?>(null) + categories) {
			if (categories.isEmpty() || moving.all { categoryOf(it) === category }) continue
			entries += XclipsenContextMenu.Action(if (category == null) "Move out of the category" else "Move to ${category.name}") { placeRules(moving, category, null) }
		}
		entries += XclipsenContextMenu.Action("Move into a new category", enabled = categories.size < EspCategory.MAX_CATEGORIES) { createCategory(moving) }
	}

	/** Rules and results go below any row, categories only between whole categories. */
	private fun dropSlot(item: XclipsenNebulaList.Item, slot: Int): Int {
		val first = list.visibleItems().indexOfFirst { it.key is EspCategory }
		return if (item.key is EspCategory) list.blockSlot(slot).coerceAtLeast(first) else slot.coerceAtLeast(if (first >= 0) 1 else 0)
	}

	/**
	 * Dropped rules join the group of the row above the drop (a group row: at its start), before the rule below when that
	 * one is in the same group. With [copy] (Alt) copies go there. Dropped categories go before the next category row.
	 */
	override fun onListDrop(items: List<XclipsenNebulaList.Item>, slot: Int, copy: Boolean) {
		val rows = list.visibleItems().map(XclipsenNebulaList.Item::key)
		if (items.first().key is EspCategory) {
			val moving = items.mapNotNull { it.key as? EspCategory }
			EspEdits.moveCategories(rules, categories, moving, rows.drop(slot).firstNotNullOfOrNull { row -> (row as? EspCategory)?.takeIf { moving.none { it === row } } })
			structureChanged()
			return
		}
		val moving = items.mapNotNull { it.key as? EspRule }
		val above = rows.getOrNull(slot - 1)
		val target = above as? EspCategory ?: (above as? EspRule)?.let(::categoryOf)
		val before = rows.drop(slot).takeWhile { it is EspRule && categoryOf(it) === target }.firstOrNull { row -> copy || moving.none { it === row } } as? EspRule
		val result = items.first().key as? EspFinderCanvas.Entry
		if (result != null) {
			result.create?.invoke()?.let { placeRules(listOf(onThisIsland(it)), target, before, added = true) }
		} else if (copy) {
			placeRules(moving.map(EspRule::duplicate), target, before, added = true)
		} else {
			placeRules(moving, target, before)
		}
	}

	/** Puts [placed], which are new with [added], into [category] before [before] (null: at its end) and marks them. */
	private fun placeRules(placed: List<EspRule>, category: EspCategory?, before: EspRule?, added: Boolean = false) {
		if (added && rules.size + placed.size > EspRule.MAX_RULES) {
			setStatus("Maximum of ${EspRule.MAX_RULES} rules reached.", error = true)
			return
		}
		val outside = placed.any { categoryOf(it) !== category }
		EspEdits.move(rules, categories, placed, category, before)
		openGroup(category)
		structureChanged()
		// While results are shown the list has no selection; the next one can be dragged right away.
		if (!finding) markRules(placed)
		val what = placed.singleOrNull()?.shownName() ?: plural(placed.size, "rule")
		val where = if (categories.isEmpty()) "" else " to ${category?.name ?: UNCATEGORIZED_LABEL}"
		if (added || outside) setStatus("${if (added) "Added" else "Moved"} $what$where.", error = false)
	}

	private fun openGroup(category: EspCategory?) {
		if (category == null) uncategorizedCollapsed = false else category.collapsed = false
	}

	private fun markRules(marked: List<EspRule>) {
		list.mark(marked.map(::itemFor))
		list.ensureSelectedVisible()
		onListSelect(list.selected)
	}

	override fun onFormValueChanged() {
		if (reloadFields) {
			reloadFields = false
			panel.reload()
		}
		changed(SAVE_DELAY_TICKS)
	}

	override fun onDetailClosed() {
		if (!finding) return
		if (hasEntries()) stopFinding(restore = true) else onClose()
	}

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		if (input.hasControlDown() && key == InputConstants.KEY_S) {
			clearStatus()
			if (save(closing = false) && !statusIsPrompt()) setStatus("Saved.", error = false)
			return true
		}
		if (input.hasControlDown() && key == InputConstants.KEY_F) {
			focusTopField()
			return true
		}
		if (!finding || topField?.isFocused != true) return false
		when (key) {
			InputConstants.KEY_UP -> finder.moveChoice(-1)
			InputConstants.KEY_DOWN -> finder.moveChoice(1)
			InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
				// Only for text typed since the last look around: a fresh look could put another entry under the choice.
				if (topField.value != finderQuery) refreshFinder()
				finder.pickChosen()
			}
			InputConstants.KEY_ESCAPE -> when {
				hasEntries() -> stopFinding(restore = true)
				topField.value.isNotEmpty() -> topField.value = ""
				// Without a rule the results are all there is; closing them would only open them again.
				else -> onClose()
			}
			else -> return false
		}
		return true
	}

	override fun tick() {
		super.tick()
		tickCounter++
		tickFinder()
		if (!finding && tickCounter % AROUND_CHECK_TICKS == 0) refreshAroundNote()
		if (saveCountdown > 0 && --saveCountdown == 0) commit()
	}

	override fun removed() {
		CustomEspFeature.highlightedEntity = null
		super.removed()
	}

	override fun save(closing: Boolean): Boolean {
		recordStep()
		return persist(closing)
	}

	override fun onUndo(redo: Boolean): Boolean {
		commit()
		val state = if (redo) history.redo() else history.undo()
		if (state == null) {
			setStatus(if (redo) "Nothing to redo." else "Nothing to undo.", error = false)
			return true
		}
		val open = isDetailOpen()
		val selected = list.selected?.key
		val position = categories.indexOf(selected)
		val wanted = retargeting?.id
		val back = EspEdits.restore(state, rules, categories)
		retargeting = rules.firstOrNull { it.id == wanted }
		if (!finding) list.select(null)
		refreshList()
		if (finding) {
			if (wanted != null && retargeting == null) stopFinding(restore = false)
		} else if (back.isNotEmpty()) {
			back.forEach { openGroup(categoryOf(it)) }
			refreshList()
			markRules(back)
		} else {
			val key = when (selected) {
				is EspRule -> rules.firstOrNull { it.id == selected.id }?.let { rule -> if (rule in items) rule else categoryOf(rule) ?: UNCATEGORIZED }
				is EspCategory -> EspCategory.find(categories, selected.name) ?: categories.getOrNull(position)
				else -> selected?.takeIf(items::containsKey)
			} ?: rules.firstOrNull()
			selectItem(key?.let(items::get), open = open)
		}
		if (list.selected == null) panel.setForm(selectionForm())
		changed()
		if (canSave()) persist(closing = false)
		setStatus(if (redo) "Redone." else "Undone. Ctrl+Y brings it back.", error = false)
		return true
	}

	// endregion

	// region Forms

	private fun selectionForm(): SettingsForm? {
		nameSetting = null
		val marked = list.marked()
		if (marked.size > 1) return markedForm(marked)
		return when (val key = list.selected?.key) {
			is EspRule -> ruleForm(key)
			is EspCategory -> categoryForm(key)
			UNCATEGORIZED -> uncategorizedForm()
			else -> null
		}
	}

	private fun ruleForm(rule: EspRule): SettingsForm = settingsForm {
		group {
			summary({ summaryTitle }, { summaryDetail }, { icons.of(rule) }, "Change target", "Look for something else with the same settings.") { startFinding(rule) }
			note({ validationNote }, { true })
			note({ pausedNote }, { true })
			note({ aroundNote })
			toggle("Enabled", { rule.enabled }, { _, value -> rule.enabled = value })
		}
		lookGroup(listOf(rule))
		whereGroup(listOf(rule))
		group("Only when") {
			chips(
				{ ConditionKind.entries },
				ConditionKind::label,
				{ _, kind -> if (kind == ConditionKind.ALWAYS) hasCondition(rule, kind) && openedConditions[rule].isNullOrEmpty() else hasCondition(rule, kind) || kind in openedConditions[rule].orEmpty() },
				{ _, kind -> toggleCondition(rule, kind) },
				description = "With several of them on, all must be true.",
			)
			chipList(
				"Commissions",
				{ (EspRule.selectableCommissions + rule.commissions).distinct() },
				{ it },
				{ _, commission -> commission in rule.commissions },
				{ _, commission, chosen -> if (!chosen) rule.commissions.remove(commission) else if (commission !in rule.commissions) rule.commissions += commission },
				searchHint = "Search commissions...",
				description = "Active while one of these commissions is not done.",
				visibleWhen = { rule.commissions.isNotEmpty() || ConditionKind.COMMISSION in openedConditions[rule].orEmpty() },
			)
			chips(
				{ Event.entries },
				Event::label,
				{ _, event -> if (event == Event.GOBLIN_RAID) rule.goblinRaidRequired else rule.raffleRequired },
				{ _, event -> if (event == Event.GOBLIN_RAID) rule.goblinRaidRequired = !rule.goblinRaidRequired else rule.raffleRequired = !rule.raffleRequired },
				label = "Events",
				description = "Active while the event runs.",
				visibleWhen = { hasCondition(rule, ConditionKind.EVENT) || ConditionKind.EVENT in openedConditions[rule].orEmpty() },
			)
			note({ conditionNote(rule) })
		}
		alertGroup(listOf(rule))
		group {
			expander("More", "own name, category, exact match", { moreOpen }) { moreOpen = !moreOpen }
			val open: (BridgeConfig) -> Boolean = { moreOpen }
			fun openFor(vararg kinds: EspTargetKind): (BridgeConfig) -> Boolean = { moreOpen && rule.kind() in kinds }
			nameSetting = text(
				"Own name",
				{ rule.name },
				{ _, value -> rule.name = EspRule.cleanText(value, EspRule.MAX_NAME_LENGTH) },
				placeholder = "Empty = what it looks for",
				maxLength = EspRule.MAX_NAME_LENGTH,
				visibleWhen = open,
			)
			dropdown(
				"Category",
				listOf<EspCategory?>(null) + categories,
				{ it?.name ?: "None" },
				{ categoryOf(rule) },
				{ _, value ->
					EspEdits.move(rules, categories, listOf(rule), value, null)
					openGroup(value)
					refreshList()
				},
				description = "Put this rule into a category. Dragging it in the list works too.",
				visibleWhen = { moreOpen && categories.isNotEmpty() },
			)
			button(
				"Move into a new category",
				description = "Create a category and put this rule into it.",
				visibleWhen = open,
				enabledWhen = { categories.size < EspCategory.MAX_CATEGORIES },
			) { createCategory(listOf(rule)) }
			for (block in listOf(false, true)) {
				intSlider(
					"Max targets", 1, if (block) EspRule.BLOCK_MAX_RESULTS else EspRule.ENTITY_MAX_RESULTS, 1, { rule.maxResults }, { _, value -> rule.maxResults = value },
					visibleWhen = { moreOpen && !rule.nearestOnly && (rule.kind() == EspTargetKind.BLOCK) == block },
				)
			}
			dropdown(
				"Looks for",
				EspTargetKind.selectable,
				EspTargetKind::displayName,
				{ rule.kind() },
				{ _, value -> selectKind(rule, value) },
				description = "The kind of target. Change target above sets this and the field below for you.",
				visibleWhen = open,
			)
			dropdown(
				"Mob group",
				EspHypixelMobGroup.entries,
				EspHypixelMobGroup::displayName,
				{ EspHypixelMobGroup.fromId(rule.filterValue) ?: EspHypixelMobGroup.GOBLIN },
				{ _, value -> rule.filterValue = value.id },
				description = "Hypixel mobs matched by their names, including disguised ones.",
				visibleWhen = openFor(EspTargetKind.HYPIXEL_MOB),
			)
			for (kind in FILTER_KINDS) {
				text(
					filterLabel(kind),
					{ rule.filterValue },
					{ _, value -> rule.filterValue = EspRule.normalizeFilter(rule.kind(), value) },
					placeholder = filterHint(kind),
					maxLength = if (kind == EspTargetKind.LOOKS_LIKE) EspLook.MAX_TEXT_LENGTH else MAX_FILTER_LENGTH,
					visibleWhen = openFor(kind),
				)
			}
			searchList(
				"Pick an ID",
				{ registryIdsFor(rule.kind()) },
				{ it.removePrefix("minecraft:").ifBlank { "Search" } },
				{ id, query -> id.contains(query) },
				{ rule.filterValue },
				{ _, value ->
					rule.filterValue = value
					reloadFields = true
				},
				searchHint = "Search IDs...",
				description = "Pick the ID from every mob, item or block the game knows.",
				visibleWhen = { moreOpen && rule.kind() in REGISTRY_KINDS },
			)
			dropdown(
				"Match",
				EspNameMatchMode.entries,
				::matchModeLabel,
				{ rule.matchMode() },
				{ _, value -> rule.nameMatchMode = value },
				visibleWhen = openFor(EspTargetKind.NAME),
			)
			toggle("Case sensitive", { rule.caseSensitive }, { _, value -> rule.caseSensitive = value }, visibleWhen = openFor(EspTargetKind.NAME))
			toggle(
				"Name tags above",
				{ rule.associateNearbyLabels },
				{ _, value -> rule.associateNearbyLabels = value },
				description = "Also match the floating name tag that belongs to a mob.",
				visibleWhen = openFor(EspTargetKind.NAME),
			)
		}
	}

	/** What several marked rules have in common; a change goes to all of them. */
	private fun markedForm(rows: List<XclipsenNebulaList.Item>): SettingsForm = settingsForm {
		val groups = rows.mapNotNull { it.key as? EspCategory }
		val marked = rulesOf(rows)
		group(markedTitle(rows)) {
			if (groups.isNotEmpty()) {
				toggle("Enabled", { groups.all(EspCategory::enabled) }, { _, value -> groups.forEach { it.enabled = value } }, description = "Off pauses every rule in these categories.")
			} else {
				toggle("Enabled", { marked.all(EspRule::enabled) }, { _, value -> marked.forEach { it.enabled = value } })
			}
			note({ "A change goes to ${if (groups.isEmpty()) "every marked rule" else "every rule in them"}." })
		}
		if (marked.isEmpty()) return@settingsForm
		lookGroup(marked)
		whereGroup(marked)
		alertGroup(marked)
	}

	/** How [edited] look; the values are those of the first one, a change goes to all. */
	private fun SettingsFormBuilder.lookGroup(edited: List<EspRule>) = group("Look") {
		val first = edited.first()
		fun toggleAll(label: String, get: (EspRule) -> Boolean, set: (EspRule, Boolean) -> Unit, description: String, visibleWhen: ((BridgeConfig) -> Boolean)? = null, enabledWhen: ((BridgeConfig) -> Boolean)? = null) =
			toggle(label, { edited.all(get) }, { _, value -> edited.forEach { set(it, value) } }, description = description, visibleWhen = visibleWhen, enabledWhen = enabledWhen)
		color("Color", { first.colorHex }, { _, value -> edited.forEach { it.colorHex = value } })
		dropdown(
			"Show as",
			EspRenderMode.entries,
			::renderModeLabel,
			{ (edited.firstOrNull { it.kind() != EspTargetKind.BLOCK } ?: first).mode() },
			{ _, value -> edited.forEach { it.renderMode = value } },
			description = "Box draws a box you see through walls. Glow uses the game's outline and does not work on blocks.",
			enabledWhen = { edited.any { it.kind() != EspTargetKind.BLOCK } },
		)
		toggleAll("Fill", EspRule::fillEnabled, { rule, on -> rule.fillEnabled = on }, "Shade the inside of the box.", enabledWhen = { edited.any { it.mode() == EspRenderMode.BOX } })
		toggleAll("Name above", EspRule::labelEnabled, { rule, on -> rule.labelEnabled = on }, "Show the name above each target.")
		toggleAll(
			"Distance and health", EspRule::labelDetailsEnabled, { rule, on -> rule.labelDetailsEnabled = on },
			"Add both to the name above. Health only where the game or the name tag shows it.", visibleWhen = { edited.any(EspRule::labelEnabled) },
		)
		toggleAll("Line to it", EspRule::tracerEnabled, { rule, on -> rule.tracerEnabled = on }, "Draw a line from your crosshair to each target.")
		toggleAll("Nearest only", EspRule::nearestOnly, { rule, on -> rule.nearestOnly = on }, "Mark only the target that is closest to you.")
		for (block in listOf(false, true)) {
			fun some() = edited.filter { (it.kind() == EspTargetKind.BLOCK) == block }
			intSlider(
				if (block && edited.size > 1) "Distance of blocks" else "Distance", 1, if (block) EspRule.BLOCK_MAX_DISTANCE else EspRule.ENTITY_MAX_DISTANCE, 1,
				{ (some().firstOrNull() ?: first).maxDistance }, { _, value -> some().forEach { it.maxDistance = value } },
				format = { "${it}m" }, visibleWhen = { some().isNotEmpty() },
			)
		}
	}

	private fun SettingsFormBuilder.whereGroup(edited: List<EspRule>) = group("Where") {
		chipList(
			"Islands",
			{ ISLANDS },
			::islandName,
			{ _, island -> edited.any { island.name in it.islands } },
			{ _, island, chosen -> edited.forEach { rule -> if (!chosen) rule.islands.remove(island.name) else if (island.name !in rule.islands) rule.islands += island.name } },
			noneLabel = "Everywhere",
			quickLabel = "This island",
			quickOption = { LocationTracker.currentIsland },
			searchHint = "Search islands...",
		)
	}

	private fun SettingsFormBuilder.alertGroup(edited: List<EspRule>) = group("When a new one appears") {
		val first = edited.first()
		chips(
			{ Alert.entries },
			Alert::label,
			{ _, alert -> edited.all { alertOn(it, alert) } },
			{ _, alert ->
				val on = !edited.all { alertOn(it, alert) }
				edited.forEach { rule ->
					when (alert) {
						Alert.SOUND -> rule.soundEnabled = on
						Alert.TITLE -> rule.titleEnabled = on
						Alert.ARROW -> rule.arrowEnabled = on
					}
				}
			},
			description = "The arrow points to the nearest target while you do not see it on your screen.",
		)
		sound(
			"Sound",
			{ first.soundId },
			{ _, value -> edited.forEach { it.soundId = value } },
			{ first.soundVolume },
			{ _, value -> edited.forEach { it.soundVolume = value } },
			{ first.soundPitch },
			{ _, value -> edited.forEach { it.soundPitch = value } },
			visibleWhen = { edited.all(EspRule::soundEnabled) },
		)
	}

	private fun hasCondition(rule: EspRule, kind: ConditionKind): Boolean = when (kind) {
		ConditionKind.ALWAYS -> ConditionKind.entries.none { it != ConditionKind.ALWAYS && hasCondition(rule, it) }
		ConditionKind.COMMISSION -> rule.commissions.isNotEmpty()
		ConditionKind.EVENT -> rule.goblinRaidRequired || rule.raffleRequired
		ConditionKind.ZONE -> rule.zoneSpecific
	}

	/** Opens a kind so that something of it can be chosen, or clears it; "Always" clears all. */
	private fun toggleCondition(rule: EspRule, kind: ConditionKind) {
		val opened = openedConditions.getOrPut(rule) { mutableSetOf() }
		val open = kind in opened || hasCondition(rule, kind)
		val all = kind == ConditionKind.ALWAYS
		if (all || open) {
			if (all || kind == ConditionKind.COMMISSION) rule.commissions.clear()
			if (all || kind == ConditionKind.EVENT) {
				rule.goblinRaidRequired = false
				rule.raffleRequired = false
			}
			if (all || kind == ConditionKind.ZONE) rule.zoneSpecific = false
			if (all) opened.clear() else opened.remove(kind)
		} else if (kind == ConditionKind.ZONE) {
			rule.zoneSpecific = true
		} else {
			opened += kind
		}
	}

	private fun conditionNote(rule: EspRule): String? {
		val opened = openedConditions[rule].orEmpty()
		return when {
			ConditionKind.COMMISSION in opened && rule.commissions.isEmpty() -> "Add a commission, until then it does not matter."
			ConditionKind.EVENT in opened && !hasCondition(rule, ConditionKind.EVENT) -> "Pick an event, until then it does not matter."
			rule.zoneSpecific -> "Zone: while you are where an open commission sends you."
			else -> null
		}
	}

	private fun alertOn(rule: EspRule, alert: Alert): Boolean = when (alert) {
		Alert.SOUND -> rule.soundEnabled
		Alert.TITLE -> rule.titleEnabled
		Alert.ARROW -> rule.arrowEnabled
	}

	private fun categoryForm(category: EspCategory): SettingsForm = settingsForm {
		group("Category") {
			nameSetting = text(
				"Name",
				{ category.name },
				{ _, value -> renameCategory(category, value) },
				placeholder = "Category name",
				maxLength = EspCategory.MAX_NAME_LENGTH,
				validate = { categoryNameError(category, it) },
			)
			toggle(
				"Enabled",
				{ category.enabled },
				{ _, value -> category.enabled = value },
				description = "Off pauses every rule in this category. Their own switches stay as they are.",
			)
			note({ countNote })
			button("All rules on", enabledWhen = { rules.any { categoryOf(it) === category && !it.enabled } }) { setCategoryRules(category, true) }
			button("All rules off", enabledWhen = { rules.any { categoryOf(it) === category && it.enabled } }) { setCategoryRules(category, false) }
			button("New rule here", enabledWhen = { rules.size < EspRule.MAX_RULES }) { startFinding() }
			caption("Organize")
			note({ "Drag rules onto this category to move them in." })
			note({ "Drag the category row to reorder it." })
			note({ "Delete keeps its rules and moves them out. Ctrl+Z brings it back." })
		}
	}

	private fun uncategorizedForm(): SettingsForm = settingsForm {
		group(UNCATEGORIZED_LABEL) {
			note({ countNote })
			button("All rules on", enabledWhen = { rules.any { categoryOf(it) == null && !it.enabled } }) { setCategoryRules(null, true) }
			button("All rules off", enabledWhen = { rules.any { categoryOf(it) == null && it.enabled } }) { setCategoryRules(null, false) }
			button("New rule here", enabledWhen = { rules.size < EspRule.MAX_RULES }) { startFinding() }
			note({ "Rules without a category." })
			note({ "Drag one onto a category to move it." })
		}
	}

	// endregion

	// region Finder

	private fun focusTopField() {
		if (topField?.isFocused == true) return
		clearKeyboardFocus()
		setFocused(topField)
	}

	/** Opens the results in the detail pane: for a new rule, or for another target of [rule]. */
	private fun startFinding(rule: EspRule? = null) {
		if (!finding) selectedBefore = list.selected?.key
		retargeting = rule
		finding = true
		finderQuery = ""
		topField?.value = ""
		focusTopField()
		panel.closePopups()
		if (rule == null) list.select(null)
		finder.open(retargeting = rule != null)
		refreshDerived()
		openDetail()
	}

	/** Back to the forms; with [restore] the former selection comes back. */
	private fun stopFinding(restore: Boolean) {
		if (!finding) return
		finding = false
		retargeting = null
		CustomEspFeature.highlightedEntity = null
		topField?.let {
			it.value = ""
			if (focused === it) setFocused(null)
		}
		if (!restore) return
		val before = items[selectedBefore ?: Unit]
		if (before != null && list.selected !== before) selectItem(before, open = false)
		refreshDerived()
		if (!isDetailOpen()) return
		closeDetail()
	}

	/** The field opens the results once it has the cursor and closes them when it is left empty; they follow the world. */
	private fun tickFinder() {
		val field = topField ?: return
		val wanted = field.isFocused || field.value.isNotBlank()
		when {
			!finding && (wanted || !hasEntries()) -> {
				val typed = field.value
				startFinding()
				field.value = typed
			}
			finding && !wanted && hasEntries() -> {
				stopFinding(restore = true)
				return
			}
		}
		if (!finding) return
		if (field.value != finderQuery || tickCounter % FINDER_SCAN_TICKS == 0) refreshFinder() else finder.tick()
		CustomEspFeature.highlightedEntity = finder.highlightedEntity()
	}

	private fun refreshFinder() {
		finderQuery = topField?.value.orEmpty()
		finder.refresh(finderQuery)
	}

	/** A result that leaves its row with the button held may be dropped anywhere in the list ([onListDrop]). */
	private fun dragResult(entry: EspFinderCanvas.Entry, click: MouseButtonEvent): Boolean {
		val item = XclipsenNebulaList.Item(entry)
		item.title = entry.title
		item.depth = if (categories.isNotEmpty()) 1 else 0
		item.freeDrag = true
		return startListDrag(item, click)
	}

	/** A new rule starts out on the island the player is on, unless it knows better. */
	private fun onThisIsland(rule: EspRule): EspRule = rule.also {
		val island = LocationTracker.currentIsland
		if (it.islands.isEmpty() && island in EspRule.selectableIslands) it.islands += island.name
	}

	private fun pickResult(entry: EspFinderCanvas.Entry) {
		entry.rule?.let { existing ->
			stopFinding(restore = false)
			openGroup(categoryOf(existing))
			refreshList()
			selectItem(itemFor(existing), open = true)
			list.ensureSelectedVisible()
			return
		}
		val made = entry.create?.invoke() ?: return
		val changing = retargeting
		if (changing != null) {
			changing.retarget(made)
			stopFinding(restore = false)
			panel.setForm(selectionForm())
			changed()
			setStatus("This rule looks for ${entry.title} now.", error = false)
			return
		}
		addRule(onThisIsland(made))
	}

	// endregion

	// region Edits

	private fun selectKind(rule: EspRule, kind: EspTargetKind) {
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
		reloadFields = true
	}

	private fun addRule(rule: EspRule) {
		if (rules.size >= EspRule.MAX_RULES) {
			setStatus("Maximum of ${EspRule.MAX_RULES} rules reached.", error = true)
			return
		}
		val category = when (val before = selectedBefore) {
			is EspCategory -> before.takeIf { it in categories }
			is EspRule -> categoryOf(before)
			else -> null
		}
		stopFinding(restore = false)
		EspEdits.move(rules, categories, listOf(rule), category, null)
		openGroup(category)
		refreshList()
		selectItem(itemFor(rule), open = true)
		list.ensureSelectedVisible()
		changed()
		val where = rule.islands.singleOrNull()?.let { name -> ISLANDS.firstOrNull { it.name == name } }?.let { " on ${islandName(it)}" }.orEmpty()
		setStatus("Added ${rule.shownName()}$where.", error = false)
	}

	private fun duplicateRules() {
		val marked = rulesOf(list.marked())
		val last = marked.lastOrNull() ?: return
		val following = rules.getOrNull(rules.indexOf(last) + 1)?.takeIf { categoryOf(it) === categoryOf(last) }
		placeRules(marked.map(EspRule::duplicate), categoryOf(last), following, added = true)
	}

	/** Deletes what is marked at once; rules of a deleted category stay. */
	private fun deleteSelection() {
		val rows = list.marked().filter { it.key is EspRule || it.key is EspCategory }
		if (rows.isEmpty()) return
		stopFinding(restore = false)
		val what = if (rows.size > 1) markedTitle(rows) else rows[0].title
		val gone = rows.mapNotNull { it.key as? EspCategory }
		if (gone.isNotEmpty()) {
			val members = rules.filter { categoryOf(it) in gone }
			EspEdits.move(rules, categories, members, null, null)
			categories.removeAll(gone)
			if (members.isNotEmpty()) uncategorizedCollapsed = false
			refreshList()
			selectItem((members.firstOrNull() ?: rules.firstOrNull())?.let(::itemFor), open = false)
			changed()
			setStatus("Deleted $what. ${if (gone.size == 1) "Its" else "Their"} ${plural(members.size, "rule")} stay. Ctrl+Z takes it back.", error = false)
			return
		}
		val visible = list.visibleItems()
		val last = visible.indexOfLast { row -> rows.any { it === row } }
		val neighbour = (visible.drop(last + 1) + visible.take(last.coerceAtLeast(0)).asReversed()).firstOrNull { row -> row.key is EspRule && rows.none { it === row } }
		rules.removeAll { rule -> rows.any { it.key === rule } }
		selectItem(neighbour, open = false)
		refreshList()
		changed()
		setStatus("Deleted $what. Ctrl+Z takes it back.", error = false)
	}

	private fun createCategory(assign: List<EspRule>) {
		if (categories.size >= EspCategory.MAX_CATEGORIES) {
			setStatus("Maximum of ${EspCategory.MAX_CATEGORIES} categories reached.", error = true)
			return
		}
		val name = generateSequence(categories.size + 1) { it + 1 }.map { "Category $it" }.first { EspCategory.find(categories, it) == null }
		val category = EspCategory.named(name)
		categories += category
		EspEdits.move(rules, categories, assign, category, null)
		stopFinding(restore = false)
		refreshList()
		selectItem(itemFor(category), open = true)
		list.ensureSelectedVisible()
		nameSetting?.let(panel::focusTextLater)
		changed()
		setStatus(if (assign.isNotEmpty()) "Moved ${assign.singleOrNull()?.shownName() ?: plural(assign.size, "rule")} into $name. Name the category." else "Added $name. Name it, then drag rules onto it.", error = false)
	}

	private fun categoryNameError(category: EspCategory, value: String): String? {
		val name = EspRule.cleanText(value, EspCategory.MAX_NAME_LENGTH)
		return when {
			name.isBlank() -> "Category name is required."
			categories.any { it !== category && it.name.equals(name, ignoreCase = true) } -> "Another category already uses that name."
			else -> null
		}
	}

	private fun renameCategory(category: EspCategory, value: String) {
		val name = EspRule.cleanText(value, EspCategory.MAX_NAME_LENGTH)
		if (categoryNameError(category, name) != null) return
		rules.filter { categoryOf(it) === category }.forEach { it.category = name }
		category.name = name
	}

	private fun setCategoryRules(category: EspCategory?, enabled: Boolean) {
		rules.filter { categoryOf(it) === category }.forEach { it.enabled = enabled }
		if (enabled) category?.enabled = true
		panel.onValueChanged()
	}

	private fun moveRuleTo(rule: EspRule, category: EspCategory?, before: EspRule?) = EspEdits.move(rules, categories, listOf(rule), category, before)

	/** One step up or down: a rule within its group and across its edge into the neighbouring one; a category among them. */
	private fun moveSelected(direction: Int) {
		val category = selectedCategory()
		if (category != null) {
			val index = categories.indexOf(category)
			if (index < 0 || index + direction !in categories.indices) return
			categories.add(index + direction, categories.removeAt(index))
			EspEdits.sort(rules, categories)
		} else {
			val rule = selectedRule() ?: return
			val sections = listOf<EspCategory?>(null) + categories
			val sectionIndex = sections.indexOf(categoryOf(rule))
			val section = sections[sectionIndex]
			val members = rules.filter { categoryOf(it) === section }
			val index = members.indexOf(rule)
			when {
				direction < 0 && index > 0 -> moveRuleTo(rule, section, members[index - 1])
				direction > 0 && index < members.lastIndex -> moveRuleTo(rule, section, members.getOrNull(index + 2))
				categories.isEmpty() -> return
				direction < 0 && sectionIndex > 0 -> moveRuleTo(rule, sections[sectionIndex - 1], null)
				direction > 0 && sectionIndex < sections.lastIndex -> {
					val next = sections[sectionIndex + 1]
					moveRuleTo(rule, next, rules.firstOrNull { categoryOf(it) === next })
				}
				else -> return
			}
			openGroup(categoryOf(rule))
		}
		structureChanged()
		list.ensureSelectedVisible()
	}

	// endregion

	// region Rows and derived state

	/**
	 * After any edit: the row texts, the notes and the caption. It is saved and can be undone after [delay] ticks, later
	 * for an edit that may still go on (typing, a slider, a wipe over checkboxes).
	 */
	private fun changed(delay: Int = if (isChecking()) SAVE_DELAY_TICKS else 1) {
		saveCountdown = delay
		refreshItemTexts()
		refreshDerived()
	}

	/** After rules or categories were added, removed, moved or collapsed: the rows first. */
	private fun structureChanged() {
		refreshList()
		changed()
	}

	/** Rebuilds the rows; a rule that vanished into a collapsed group selects the group. */
	private fun refreshList() {
		val previous = list.selected
		val headers = categories.isNotEmpty()
		val rows = ArrayList<XclipsenNebulaList.Item>()
		fun section(category: EspCategory?) {
			if (headers) rows += itemFor(category ?: UNCATEGORIZED)
			val collapsed = headers && (category?.collapsed ?: uncategorizedCollapsed)
			if (!collapsed) for (rule in rules) if (categoryOf(rule) === category) rows += itemFor(rule)
		}
		section(null)
		categories.forEach(::section)
		val live = IdentityHashMap<Any, Boolean>()
		for (row in rows) live[row.key] = true
		items.keys.retainAll { live.containsKey(it) }
		refreshItemTexts()
		list.setItems(rows)
		if (previous != null && list.selected == null) {
			val rule = (previous.key as? EspRule)?.takeIf { it in rules }
			val fallback = rule?.let { items[categoryOf(it) ?: UNCATEGORIZED] }
			if (fallback != null) {
				selectItem(fallback, open = false)
			} else {
				onListSelect(null)
				selectItem(null)
			}
		}
	}

	private fun refreshItemTexts() {
		val headers = categories.isNotEmpty()
		for ((key, item) in items) {
			when (key) {
				is EspRule -> {
					val category = categoryOf(key)
					val invalid = key.validationError()
					item.depth = if (headers) 1 else 0
					item.title = key.shownName()
					item.subtitle = if (invalid != null) "!" else ""
					item.tooltip = Component.literal(invalid ?: "${kindText(key)} · ${islandsText(key)}")
					item.subtitleError = invalid != null
					item.itemIcon = icons.of(key)
					item.check = check(key.enabled)
					item.swatch = ClientColor.parseRgb(key.colorHex) ?: DEFAULT_COLOR
					item.dimmed = !key.enabled || category?.enabled == false
					item.freeDrag = true
				}
				is EspCategory -> {
					val members = rules.count { categoryOf(it) === key }
					val on = rules.count { categoryOf(it) === key && it.enabled }
					item.title = key.name
					item.subtitle = if (key.enabled) "$on/$members" else "Paused"
					item.expanded = !key.collapsed
					item.check = check(key.enabled)
					item.dimmed = !key.enabled
					item.freeDrag = true
				}
				else -> {
					item.title = UNCATEGORIZED_LABEL
					item.subtitle = "${rules.count { categoryOf(it) == null && it.enabled }}/${rules.count { categoryOf(it) == null }}"
					item.expanded = !uncategorizedCollapsed
				}
			}
		}
		list.invalidateText()
	}

	/** Caption, subtitle, the compact layer's title, the move tools and the notes of the shown form. */
	private fun refreshDerived() {
		caption = "RULES ${rules.size}/${EspRule.MAX_RULES}"
		setSubtitle(
			buildString {
				append(plural(rules.size, "rule")).append(" · ").append(rules.count(EspRule::enabled)).append(" on")
				if (categories.isNotEmpty()) append(" · ").append(if (categories.size == 1) "1 category" else "${categories.size} categories")
				if (!mod.config().espModuleEnabled) append(" · module is off")
			},
		)
		val rule = selectedRule()
		detailTitle = when {
			retargeting != null -> "Change target"
			finding -> "Add"
			list.marked().size > 1 -> markedTitle(list.marked())
			else -> list.selected?.title.orEmpty()
		}
		if (rule != null) {
			summaryTitle = rule.shownName()
			summaryDetail = targetDetail(rule)
		}
		validationNote = rule?.validationError()
		pausedNote = if (rule != null && categoryOf(rule)?.enabled == false) PAUSED_NOTE else null
		val key = list.selected?.key
		if (key is EspCategory || key === UNCATEGORIZED) {
			val group = key as? EspCategory
			val members = rules.filter { categoryOf(it) === group }
			countNote = "${plural(members.size, "rule")} · ${members.count(EspRule::enabled)} switched on"
		}
		aroundCount = NOT_COUNTED
		refreshAroundNote()
		canMoveUp = canMove(-1)
		canMoveDown = canMove(1)
	}

	/** What the selected rule finds right now; the text changes only with the number. */
	private fun refreshAroundNote() {
		val rule = selectedRule() ?: return
		val count = CustomEspFeature.matchCount(rule.id)
		if (count == aroundCount) return
		aroundCount = count
		aroundNote = when {
			!mod.config().espModuleEnabled -> "The Custom ESP module is off, so nothing is marked."
			!rule.enabled || pausedNote != null || validationNote != null -> null
			count == null -> "Not active here and now."
			else -> "$count around you now"
		}
	}

	private fun canMove(direction: Int): Boolean {
		if (list.marked().size > 1) return false
		selectedCategory()?.let { return categories.indexOf(it) + direction in categories.indices }
		val rule = selectedRule() ?: return false
		val sections = listOf<EspCategory?>(null) + categories
		val sectionIndex = sections.indexOf(categoryOf(rule))
		val members = rules.filter { categoryOf(it) === sections[sectionIndex] }
		val index = members.indexOf(rule)
		val crosses = categories.isNotEmpty() && if (direction < 0) sectionIndex > 0 else sectionIndex < sections.lastIndex
		return crosses || if (direction < 0) index > 0 else index < members.lastIndex
	}

	private fun check(on: Boolean): XclipsenNebulaControls.Check = if (on) XclipsenNebulaControls.Check.ON else XclipsenNebulaControls.Check.OFF

	private fun itemFor(key: Any): XclipsenNebulaList.Item = items.getOrPut(key) { XclipsenNebulaList.Item(key) }

	private fun selectedRule(): EspRule? = list.selected?.key as? EspRule

	private fun selectedCategory(): EspCategory? = list.selected?.key as? EspCategory

	/** The rules of [rows]: a group row stands for all of its rules. */
	private fun rulesOf(rows: List<XclipsenNebulaList.Item>): List<EspRule> = rows.flatMap { row ->
		when (val key = row.key) {
			is EspRule -> listOf(key)
			is EspCategory -> rules.filter { categoryOf(it) === key }
			else -> rules.filter { categoryOf(it) == null }
		}
	}

	private fun markedTitle(rows: List<XclipsenNebulaList.Item>): String {
		val marked = rows.count { it.key is EspRule }
		return if (marked > 0) plural(marked, "rule") else if (rows.size == 1) "1 category" else "${rows.size} categories"
	}

	private fun categoryOf(rule: EspRule): EspCategory? = EspCategory.find(categories, rule.category)

	private fun hasEntries(): Boolean = rules.isNotEmpty() || categories.isNotEmpty()

	// endregion

	// region Saving

	/** What the last save wrote: the undo state and which categories are closed. */
	private fun savedStateOf(): String = EspEdits.stateOf(rules, categories) + categories.map(EspCategory::collapsed)

	private fun canSave(): Boolean = rules.none { it.enabled && it.validationError() != null }

	/** Makes what changed since the last step an undo step and saves it, unless a switched-on rule is still incomplete. */
	private fun commit() {
		saveCountdown = 0
		recordStep()
		if (canSave()) persist(closing = false)
	}

	private fun recordStep() {
		val state = EspEdits.stateOf(rules, categories)
		if (state != history.current) history.record(state)
	}

	/**
	 * Saves the working copy unless it is unchanged. Enabled rules that are still incomplete, and block rules over the
	 * limit, are switched off rather than blocking the save; the notes go to chat when closing and to the status line otherwise.
	 */
	private fun persist(closing: Boolean): Boolean {
		if (savedStateOf() == savedState) return true
		val notes = ArrayList<String>()
		rules.filter { it.enabled && it.validationError() != null }.forEach { rule ->
			notes += "${rule.shownName()} was switched off: ${rule.validationError()}"
			rule.enabled = false
		}
		val ordered = EspCategory.ordered(rules, categories)
		val extraBlocks = ordered.filter { it.enabled && it.kind() == EspTargetKind.BLOCK }.drop(EspRule.MAX_ACTIVE_BLOCK_RULES)
		if (extraBlocks.isNotEmpty()) {
			extraBlocks.forEach { it.enabled = false }
			notes += "Only ${EspRule.MAX_ACTIVE_BLOCK_RULES} block rules may be on; switched off: ${extraBlocks.joinToString { it.shownName() }}"
		}
		// This belongs to the edit that led to it: as a step of its own, undoing would only switch the rules on and off again.
		if (notes.isNotEmpty()) history.amend(EspEdits.stateOf(rules, categories))
		val candidate = mod.config().copy()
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
		savedState = savedStateOf()
		notifyParentConfigChanged()
		if (notes.isNotEmpty()) {
			if (closing) {
				notes.forEach { minecraft.player?.sendSystemMessage(Component.literal("Custom ESP: $it").withStyle(ChatFormatting.YELLOW)) }
			} else {
				setStatus(notes.joinToString(" · "), error = true)
			}
		}
		if (!closing) {
			refreshItemTexts()
			refreshDerived()
		}
		return true
	}

	// endregion

	// region Texts and icons

	private fun islandsText(rule: EspRule): String =
		ISLANDS.filter { it.name in rule.islands }.joinToString(transform = ::islandName).ifEmpty { "Everywhere" }

	private fun kindText(rule: EspRule): String = when (rule.kind()) {
		EspTargetKind.HYPIXEL_MOB -> "Group"
		EspTargetKind.NAME -> "Name"
		EspTargetKind.PLAYER -> "Players and NPCs"
		EspTargetKind.DROPPED_ITEM -> "Item"
		else -> rule.kind().displayName
	}

	/** The line below the target's name on its page. */
	private fun targetDetail(rule: EspRule): String = when (rule.kind()) {
		EspTargetKind.HYPIXEL_MOB -> "Group of ${EspHypixelMobGroup.fromId(rule.filterValue)?.mobNames?.size ?: 0} kinds"
		EspTargetKind.NAME -> if (rule.filterValue.isBlank()) "No name yet" else "${matchModeLabel(rule.matchMode())} \"${rule.filterValue}\""
		EspTargetKind.PLAYER -> "Every player and NPC around you"
		EspTargetKind.SKIN -> "Everything with this skin or head"
		EspTargetKind.LOOKS_LIKE -> "Looks like ${EspLook.parse(rule.filterValue)?.summary() ?: "nothing yet"}"
		else -> "${kindText(rule)} · ${rule.filterValue.removePrefix("minecraft:").ifBlank { "all" }}"
	}

	/** Every ID of the kind's registries, vanilla first; built once per kind when the picker first opens. */
	private fun registryIdsFor(kind: EspTargetKind): List<String> = registryIds.getOrPut(kind) {
		val ids: Sequence<Identifier> = when (kind) {
			EspTargetKind.MOB -> BuiltInRegistries.ENTITY_TYPE.keySet().asSequence()
			EspTargetKind.DROPPED_ITEM -> BuiltInRegistries.ITEM.keySet().asSequence()
			EspTargetKind.BLOCK -> BuiltInRegistries.BLOCK.keySet().asSequence()
			EspTargetKind.DISPLAY -> (BuiltInRegistries.BLOCK.keySet().asSequence() + BuiltInRegistries.ITEM.keySet().asSequence()).distinct()
			else -> emptySequence()
		}
		ids.sortedWith(compareBy<Identifier>({ it.namespace != "minecraft" }, { it.path })).map(Identifier::toString).toList()
	}

	private fun filterLabel(kind: EspTargetKind): String = when (kind) {
		EspTargetKind.NAME -> "Name text"
		EspTargetKind.SKIN -> "Texture"
		EspTargetKind.LOOKS_LIKE -> "Look"
		else -> "ID"
	}

	private fun filterHint(kind: EspTargetKind): String = when (kind) {
		EspTargetKind.NAME -> "Text to look for, e.g. Goblin"
		EspTargetKind.MOB -> "Empty = every mob, or e.g. zombie"
		EspTargetKind.DROPPED_ITEM -> "Item ID, e.g. paper"
		EspTargetKind.BLOCK -> "Block ID, e.g. polished_diorite"
		EspTargetKind.DISPLAY -> "Block or item ID, e.g. player_head"
		EspTargetKind.SKIN -> "Texture ID or textures.minecraft.net URL"
		EspTargetKind.LOOKS_LIKE -> "e.g. armor_stand;hand=stick"
		else -> ""
	}

	private fun matchModeLabel(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "Contains"
		EspNameMatchMode.EXACT -> "Exact"
		EspNameMatchMode.STARTS_WITH -> "Starts with"
	}

	private fun renderModeLabel(mode: EspRenderMode): String = when (mode) {
		EspRenderMode.BOX -> "Box"
		EspRenderMode.GLOW -> "Glow"
	}

	private fun islandName(island: IslandType): String = island.name.lowercase(Locale.ROOT)
		.split('_')
		.joinToString(" ") { part -> part.replaceFirstChar { it.titlecase(Locale.ROOT) } }

	private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

	// endregion

	private companion object {
		/** The key of the "Uncategorized" group row. */
		val UNCATEGORIZED = Any()
		const val UNCATEGORIZED_LABEL = "Uncategorized"
		const val DEFAULT_COLOR = 0x36C5F0
		const val MAX_FILTER_LENGTH = 128
		const val AROUND_CHECK_TICKS = 10
		const val FINDER_SCAN_TICKS = 10
		const val SAVE_DELAY_TICKS = 10
		/** No real count, so the next check writes the note again. */
		const val NOT_COUNTED = -1
		const val PAUSED_NOTE = "This category is off, so the rule is paused."
		val ISLANDS: List<IslandType> = EspRule.selectableIslands.toList()
		val FILTER_KINDS = listOf(EspTargetKind.NAME, EspTargetKind.MOB, EspTargetKind.DROPPED_ITEM, EspTargetKind.BLOCK, EspTargetKind.DISPLAY, EspTargetKind.SKIN, EspTargetKind.LOOKS_LIKE)
		val REGISTRY_KINDS = setOf(EspTargetKind.MOB, EspTargetKind.DROPPED_ITEM, EspTargetKind.BLOCK, EspTargetKind.DISPLAY)
		const val UNDO_STEPS = 50
		/** The steps of the editor that was open last. */
		private var lastHistory: UndoHistory<String>? = null
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenCustomEsp")
	}
}
