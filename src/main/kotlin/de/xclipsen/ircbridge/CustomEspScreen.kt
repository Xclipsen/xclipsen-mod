package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.SpawnEggItem
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.IdentityHashMap
import java.util.Locale

/**
 * The Custom ESP rule editor on the Nebula sub-screen base. The list shows the rules under their categories (an
 * "Uncategorized" group first while categories exist): a category row has a chevron and a checkbox that pauses all of
 * its rules, a rule row its target item, its colour and a checkbox that switches it. Rules are dragged between rows and
 * into other categories, categories dragged to reorder them; the arrow tools move the selection by one step. The detail
 * pane shows the selected rule's form in tabs (rule, target, islands, conditions, look, sound), a category's form, the
 * templates of a new rule, or the skins around the player.
 *
 * Every edit goes into working copies of the rules and categories, saved on Done, Back, Escape, Ctrl+S or when the
 * screen goes away; switched-on rules that are incomplete, and block rules past the limit, are switched off with a note.
 * The module switch lives in the module's ClickGUI row. The screen is local and sends no packets.
 */
class CustomEspScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.CUSTOM_ESP, "Custom ESP", "Search rules (Ctrl+F)", menuTab = XclipsenMenuTab.ESP) {
	private enum class View { DETAILS, TEMPLATES, SKINS }

	private val rules = mod.config().espRules.map(EspRule::copy).toMutableList()
	private val categories = mod.config().espCategories.map(EspCategory::copy).toMutableList()
	private var savedSnapshot = snapshot()
	private var view = if (rules.isEmpty() && categories.isEmpty()) View.TEMPLATES else View.DETAILS
	private var uncategorizedCollapsed = false
	private val items = IdentityHashMap<Any, XclipsenNebulaList.Item>()
	private val iconCache = HashMap<String, ItemStack>()
	private val registryIds = HashMap<EspTargetKind, List<String>>()
	private var skinSamples: List<EspSkins.Sample> = emptyList()
	/** Set by a pick that rewrites a text field's value (kind, ID list); the fields are recreated after the change. */
	private var reloadFields = false

	// Derived texts and states, refreshed on every change (never per frame).
	private var caption = ""
	private var detailTitle = ""
	private var canMoveUp = false
	private var canMoveDown = false
	private var validationNote: String? = null
	private var pausedNote: String? = null
	private var islandNote = ""
	private var noteIsland: IslandType? = null
	private var countNote = ""
	private var templateNote: String? = null
	private var nameSetting: TextSetting? = null
	private var tickCounter = 0

	private val deleteAction = FooterAction(
		"Delete",
		XclipsenIcon.TRASH,
		XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
		tooltip = "Delete the selected rule, or the selected category (its rules are kept).",
		confirmLabel = "Confirm",
		confirmPrompt = ::deletePrompt,
		enabled = { selectedRule() != null || selectedCategory() != null },
		action = ::deleteSelection,
	)

	init {
		refreshList()
		rules.firstOrNull()?.let { selectItem(itemFor(it), open = false) }
		if (list.selected == null) panel.setForm(viewForm())
		refreshDerived()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		deleteAction,
		FooterAction(
			"Duplicate",
			tooltip = "Duplicate the selected rule.",
			enabled = { selectedRule() != null && rules.size < EspRule.MAX_RULES },
			action = ::duplicateRule,
		),
		FooterAction(
			"New",
			XclipsenIcon.PLUS,
			tooltip = "Add a rule from a template, or a category.",
			enabled = { rules.size < EspRule.MAX_RULES || categories.size < EspCategory.MAX_CATEGORIES },
			selected = { view == View.TEMPLATES },
			action = { showView(if (view == View.TEMPLATES && hasEntries()) View.DETAILS else View.TEMPLATES) },
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Changes save automatically when you close. Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	override fun listTools(): List<ListTool> = listOf(
		ListTool(XclipsenIcon.CHEVRON_UP, "Move the selection up. When several rules match, the higher rule wins.", { canMoveUp }) { moveSelected(-1) },
		ListTool(XclipsenIcon.CHEVRON_DOWN, "Move the selection down. Rows can also be dragged.", { canMoveDown }) { moveSelected(1) },
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = "No rules yet"

	override fun emptyDetailText(): String = if (rules.isEmpty()) "Press New to add a rule." else "Select a rule or a category."

	override fun detailTitle(): String = detailTitle

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		if (item != null || view == View.SKINS) view = View.DETAILS
		panel.setForm(viewForm())
		refreshDerived()
	}

	/** A double-click collapses or expands a group row. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		if (item.key !is EspRule) onListExpand(item)
	}

	override fun onListCheck(item: XclipsenNebulaList.Item) {
		when (val key = item.key) {
			is EspRule -> key.enabled = !key.enabled
			is EspCategory -> key.enabled = !key.enabled
			else -> return
		}
		changed()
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
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		val canAddRule = rules.size < EspRule.MAX_RULES
		when (val key = item.key) {
			is EspRule -> {
				entries += XclipsenContextMenu.Action("Enabled", checked = key.enabled) { onListCheck(item) }
				entries += XclipsenContextMenu.Action("Duplicate", enabled = canAddRule, run = ::duplicateRule)
				entries += XclipsenContextMenu.Action("Move into a new category", enabled = categories.size < EspCategory.MAX_CATEGORIES) { createCategory(key) }
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", danger = true) { pressFooterAction(deleteAction) }
			}
			is EspCategory -> {
				entries += XclipsenContextMenu.Action("Enabled", checked = key.enabled) { onListCheck(item) }
				entries += XclipsenContextMenu.Action("Rename") {
					openDetail()
					nameSetting?.let(panel::focusTextLater)
				}
				entries += XclipsenContextMenu.Action("New rule here", enabled = canAddRule) { showView(View.TEMPLATES) }
				entries += XclipsenContextMenu.Action(if (key.collapsed) "Expand" else "Collapse") { onListExpand(item) }
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", danger = true) { pressFooterAction(deleteAction) }
			}
			else -> {
				entries += XclipsenContextMenu.Action("New rule here", enabled = canAddRule) { showView(View.TEMPLATES) }
				entries += XclipsenContextMenu.Action(if (uncategorizedCollapsed) "Expand" else "Collapse") { onListExpand(item) }
			}
		}
		openContextMenu(mouseX, mouseY, entries)
	}

	/**
	 * A dropped rule joins the group of the row above the drop (a group row: at its start), before the rule below when that
	 * one is in the same group; a dropped category goes before the category row below, or after the group above.
	 */
	override fun onListMove(item: XclipsenNebulaList.Item, slot: Int) {
		val rows = list.visibleItems()
		val above = rows.getOrNull(slot - 1)?.key
		val below = rows.getOrNull(slot)?.key
		when (val key = item.key) {
			is EspRule -> {
				val target = when (above) {
					is EspRule -> categoryOf(above)
					is EspCategory -> above
					else -> null
				}
				val before = if (above == null) {
					rules.firstOrNull { it !== key && categoryOf(it) == null }
				} else {
					(below as? EspRule)?.takeIf { it !== key && categoryOf(it) === target }
				}
				val from = categoryOf(key)
				moveRuleTo(key, target, before)
				if (target == null) uncategorizedCollapsed = false else target.collapsed = false
				if (from !== target) setStatus("Moved ${key.name} to ${target?.name ?: UNCATEGORIZED_LABEL}.", error = false)
			}
			is EspCategory -> {
				val position = when {
					below is EspCategory -> categories.indexOf(below)
					above is EspCategory -> categories.indexOf(above) + 1
					above is EspRule -> categoryOf(above)?.let { categories.indexOf(it) + 1 } ?: 0
					else -> 0
				}
				moveCategoryTo(key, position)
			}
			else -> return
		}
		structureChanged()
	}

	override fun onListSearchChanged() {
		structureChanged()
	}

	override fun onFormValueChanged() {
		if (reloadFields) {
			reloadFields = false
			panel.reload()
		}
		changed()
	}

	override fun onDetailClosed() {
		if (view != View.DETAILS && hasEntries()) showView(View.DETAILS)
	}

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		if (key == InputConstants.KEY_S && input.hasControlDown()) {
			clearStatus()
			if (persist(closing = false) && !statusIsPrompt()) setStatus("Saved.", error = false)
			return true
		}
		// Escape leaves the templates or the skins first, as the former sheets did (the compact layer does that on close).
		if (key == InputConstants.KEY_ESCAPE && view != View.DETAILS && hasEntries() && !isCompact() && list.searchField?.isFocused != true) {
			showView(View.DETAILS)
			return true
		}
		return false
	}

	override fun tick() {
		super.tick()
		if (++tickCounter % ISLAND_CHECK_TICKS == 0 && LocationTracker.currentIsland != noteIsland) refreshIslandNote()
	}

	override fun save(closing: Boolean): Boolean = persist(closing)

	// endregion

	// region Forms

	private fun viewForm(): SettingsForm? = when (view) {
		View.DETAILS -> selectionForm()
		View.TEMPLATES -> templatesForm()
		View.SKINS -> selectedRule()?.let { skinsForm() }
	}

	private fun selectionForm(): SettingsForm? {
		nameSetting = null
		return when (val key = list.selected?.key) {
			is EspRule -> ruleForm(key)
			is EspCategory -> categoryForm(key)
			UNCATEGORIZED -> uncategorizedForm()
			else -> null
		}
	}

	private fun ruleForm(rule: EspRule): SettingsForm = settingsForm {
		group("Rule") {
			nameSetting = text(
				"Name",
				{ rule.name },
				{ _, value -> rule.name = EspRule.cleanText(value, EspRule.MAX_NAME_LENGTH) },
				placeholder = "Rule name",
				maxLength = EspRule.MAX_NAME_LENGTH,
			)
			toggle("Enabled", { rule.enabled }, { _, value -> rule.enabled = value })
			note({ pausedNote }, { true })
			dropdown(
				"Category",
				listOf<EspCategory?>(null) + categories,
				{ it?.name ?: "None" },
				{ categoryOf(rule) },
				{ _, value ->
					moveRuleTo(rule, value, null)
					if (value == null) uncategorizedCollapsed = false else value.collapsed = false
					refreshList()
				},
				description = "Put this rule into a category. Dragging it in the list works too.",
				visibleWhen = { categories.isNotEmpty() },
			)
			button(
				"Move into a new category",
				description = "Create a category and put this rule into it.",
				enabledWhen = { categories.size < EspCategory.MAX_CATEGORIES },
			) { createCategory(rule) }
			note({ validationNote }, { true })
		}
		group("Target") {
			dropdown(
				"Kind",
				EspTargetKind.selectable,
				EspTargetKind::displayName,
				{ rule.kind() },
				{ _, value -> selectKind(rule, value) },
				description = "What the rule looks for.",
			)
			dropdown(
				"Mob group",
				EspHypixelMobGroup.entries,
				EspHypixelMobGroup::displayName,
				{ EspHypixelMobGroup.fromId(rule.filterValue) ?: EspHypixelMobGroup.GOBLIN },
				{ _, value -> rule.filterValue = value.id },
				description = "Hypixel mobs matched by their names, including disguised ones.",
				visibleWhen = { rule.kind() == EspTargetKind.HYPIXEL_MOB },
			)
			for (kind in FILTER_KINDS) {
				text(
					filterLabel(kind),
					{ rule.filterValue },
					{ _, value -> rule.filterValue = EspRule.normalizeFilter(rule.kind(), value) },
					placeholder = filterHint(kind),
					maxLength = if (kind == EspTargetKind.LOOKS_LIKE) EspLook.MAX_TEXT_LENGTH else MAX_FILTER_LENGTH,
					visibleWhen = { rule.kind() == kind },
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
				visibleWhen = { rule.kind() in REGISTRY_KINDS },
			)
			button(
				"Pick a skin nearby",
				description = "Shows the NPC and mob skins around you.",
				visibleWhen = { rule.kind() == EspTargetKind.SKIN },
			) { showView(View.SKINS) }
			dropdown(
				"Match",
				EspNameMatchMode.entries,
				::matchModeLabel,
				{ rule.matchMode() },
				{ _, value -> rule.nameMatchMode = value },
				visibleWhen = { rule.kind() == EspTargetKind.NAME },
			)
			toggle("Case sensitive", { rule.caseSensitive }, { _, value -> rule.caseSensitive = value }, visibleWhen = { rule.kind() == EspTargetKind.NAME })
			toggle(
				"Nametags above",
				{ rule.associateNearbyLabels },
				{ _, value -> rule.associateNearbyLabels = value },
				description = "Also match the floating nametag that belongs to an entity.",
				visibleWhen = { rule.kind() == EspTargetKind.NAME },
			)
			note({ if (rule.kind() == EspTargetKind.PLAYER) PLAYER_NOTE else null })
			note({ validationNote }, { true })
		}
		group("Islands") {
			note({ ISLANDS_NOTE })
			note({ islandNote })
			searchList<IslandType?>(
				"Add island",
				{ ISLANDS },
				{ it?.let(::islandName) ?: "Type a name" },
				{ island, query -> island != null && islandMatches(island, query) },
				{ null },
				{ _, value ->
					if (value != null && value.name !in rule.islands) {
						rule.islands += value.name
						setStatus("Added ${islandName(value)} to ${rule.name}.", error = false)
					}
				},
				searchHint = "Type an island name",
			)
			button("All islands", description = "Clear the selection so the rule works everywhere.", enabledWhen = { rule.islands.isNotEmpty() }) {
				rule.islands.clear()
				panel.onValueChanged()
			}
			for (island in ISLANDS) {
				toggle(
					islandName(island),
					{ island.name in rule.islands },
					{ _, value -> if (!value) rule.islands.remove(island.name) else if (island.name !in rule.islands) rule.islands += island.name },
				)
			}
		}
		group("When") {
			note({ COMMISSIONS_NOTE })
			note({ COMMISSIONS_NONE_NOTE })
			for (commission in (EspRule.selectableCommissions + rule.commissions).distinct()) {
				toggle(
					commission,
					{ commission in rule.commissions },
					{ _, value -> if (!value) rule.commissions.remove(commission) else if (commission !in rule.commissions) rule.commissions += commission },
				)
			}
			caption("Events and zone")
			toggle("Only during Goblin Raid", { rule.goblinRaidRequired }, { _, value -> rule.goblinRaidRequired = value })
			toggle("Only during Raffle", { rule.raffleRequired }, { _, value -> rule.raffleRequired = value })
			toggle(
				"Zone of active commission",
				{ rule.zoneSpecific },
				{ _, value -> rule.zoneSpecific = value },
				description = "Only while you stand in the Dwarven Mines zone named by an unfinished commission.",
			)
			button("Clear conditions", enabledWhen = { hasConditions(rule) }) {
				rule.commissions.clear()
				rule.goblinRaidRequired = false
				rule.raffleRequired = false
				rule.zoneSpecific = false
				panel.onValueChanged()
			}
		}
		group("Look") {
			dropdown(
				"Style",
				EspRenderMode.entries,
				::renderModeLabel,
				{ rule.mode() },
				{ _, value -> rule.renderMode = value },
				description = "Box draws an X-ray box; Glow uses Minecraft's outline and works on entities only.",
				enabledWhen = { rule.kind() != EspTargetKind.BLOCK },
			)
			color("Color", { rule.colorHex }, { _, value -> rule.colorHex = value })
			toggle("Fill", { rule.fillEnabled }, { _, value -> rule.fillEnabled = value }, description = "Shade the inside of boxes.", enabledWhen = { rule.mode() == EspRenderMode.BOX })
			toggle("Tracer", { rule.tracerEnabled }, { _, value -> rule.tracerEnabled = value }, description = "Draw a line from your crosshair to each target.")
			toggle("Label", { rule.labelEnabled }, { _, value -> rule.labelEnabled = value }, description = "Show the target name above it.")
			for (block in listOf(false, true)) {
				val maxDistance = if (block) EspRule.BLOCK_MAX_DISTANCE else EspRule.ENTITY_MAX_DISTANCE
				val maxResults = if (block) EspRule.BLOCK_MAX_RESULTS else EspRule.ENTITY_MAX_RESULTS
				val visible: (BridgeConfig) -> Boolean = { (rule.kind() == EspTargetKind.BLOCK) == block }
				intSlider("Range", 1, maxDistance, 1, { rule.maxDistance }, { _, value -> rule.maxDistance = value }, format = { "${it}m" }, visibleWhen = visible)
				intSlider("Max targets", 1, maxResults, 1, { rule.maxResults }, { _, value -> rule.maxResults = value }, visibleWhen = visible)
			}
		}
		group("Sound") {
			toggle("Sound on new target", { rule.soundEnabled }, { _, value -> rule.soundEnabled = value })
			sound(
				"Sound",
				{ rule.soundId },
				{ _, value -> rule.soundId = value },
				{ rule.soundVolume },
				{ _, value -> rule.soundVolume = value },
				{ rule.soundPitch },
				{ _, value -> rule.soundPitch = value },
				enabledWhen = { rule.soundEnabled },
			)
			button("Test", description = "Play the selected sound.", enabledWhen = { rule.soundEnabled }) {
				XclipsenSoundPickerRenderer.preview(rule.soundId, rule.soundVolume, rule.soundPitch)
			}
		}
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
			button("New rule here", enabledWhen = { rules.size < EspRule.MAX_RULES }) { showView(View.TEMPLATES) }
			caption("Organize")
			note({ "Drag rules onto this category to move them in." })
			note({ "Drag the category row to reorder it." })
			note({ "Delete keeps its rules and moves them out." })
		}
	}

	private fun uncategorizedForm(): SettingsForm = settingsForm {
		group(UNCATEGORIZED_LABEL) {
			note({ countNote })
			button("All rules on", enabledWhen = { rules.any { categoryOf(it) == null && !it.enabled } }) { setCategoryRules(null, true) }
			button("All rules off", enabledWhen = { rules.any { categoryOf(it) == null && it.enabled } }) { setCategoryRules(null, false) }
			button("New rule here", enabledWhen = { rules.size < EspRule.MAX_RULES }) { showView(View.TEMPLATES) }
			note({ "Rules without a category." })
			note({ "Drag one onto a category to move it." })
		}
	}

	private fun templatesForm(): SettingsForm = settingsForm {
		group("New rule") {
			note({ "Pick a starting point. You can change it later." })
			note({ templateNote })
			for (template in EspRuleTemplate.entries) {
				button(template.displayName, description = template.description, enabledWhen = { rules.size < EspRule.MAX_RULES }) { addRule(template.create()) }
			}
		}
		group("New category") {
			note({ "Group rules and switch them on or off together." })
			button(
				"Category",
				description = "Create an empty category, then drag rules onto it.",
				enabledWhen = { categories.size < EspCategory.MAX_CATEGORIES },
			) { createCategory(null) }
		}
	}

	private fun skinsForm(): SettingsForm = settingsForm {
		group("Skins nearby") {
			note({ "Click a skin to use it for the selected rule." })
			for (group in EspSkins.Group.entries) {
				caption(group.displayName)
				val samples = skinSamples.filter { it.group == group }
				if (samples.isEmpty()) note({ "None in sight." })
				for (sample in samples) {
					button(
						"${sample.label} · ${String.format(Locale.ROOT, "%.0f", sample.distance)}m",
						description = "Texture ${sample.texture.take(SKIN_TOOLTIP_CHARS)}...",
					) { pickSkin(sample) }
				}
			}
			button("Refresh", description = "Look again for skins around you.") { refreshSkins() }
			button("Back to the rule") { showView(View.DETAILS) }
		}
	}

	// endregion

	// region Views and edits

	/** Switches the detail pane; the templates and the skins also open the compact layer. */
	private fun showView(next: View) {
		if (next == View.SKINS && selectedRule() == null) return
		view = next
		if (next == View.SKINS) skinSamples = EspSkins.nearbySkins()
		if (next == View.TEMPLATES) templateNote = contextCategory()?.let { "The rule goes into ${it.name}." }
		panel.setForm(viewForm())
		if (next != View.DETAILS) openDetail()
		refreshDerived()
	}

	private fun refreshSkins() {
		skinSamples = EspSkins.nearbySkins()
		panel.setForm(skinsForm(), keepState = true)
	}

	/** Uses a nearby skin for the selected rule; a still default rule name takes the skin's label. */
	private fun pickSkin(sample: EspSkins.Sample) {
		val rule = selectedRule() ?: return
		rule.filterValue = sample.texture
		if (rule.name == "New ${EspTargetKind.SKIN.displayName} Rule" || rule.name.isBlank()) rule.name = EspRule.cleanText(sample.label, EspRule.MAX_NAME_LENGTH)
		showView(View.DETAILS)
		changed()
		setStatus("Using the skin of ${sample.label}.", error = false)
	}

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
		if (rule.name == "New ${previous.displayName} Rule") rule.name = "New ${kind.displayName} Rule"
		reloadFields = true
	}

	private fun addRule(rule: EspRule) {
		if (rules.size >= EspRule.MAX_RULES) {
			setStatus("Maximum of ${EspRule.MAX_RULES} rules reached.", error = true)
			return
		}
		val category = contextCategory()
		if (category != null) {
			rule.category = category.name
			category.collapsed = false
		} else {
			uncategorizedCollapsed = false
		}
		rules += rule
		regroup()
		view = View.DETAILS
		refreshList()
		selectItem(itemFor(rule), open = true)
		list.ensureSelectedVisible()
		nameSetting?.let(panel::focusTextLater)
		changed()
		setStatus("Added ${rule.name}.", error = false)
	}

	private fun duplicateRule() {
		val rule = selectedRule() ?: return
		if (rules.size >= EspRule.MAX_RULES) return
		val copy = EspRule.duplicate(rule)
		rules.add(rules.indexOf(rule) + 1, copy)
		refreshList()
		selectItem(itemFor(copy), open = false)
		list.ensureSelectedVisible()
		changed()
	}

	private fun deleteSelection() {
		val category = selectedCategory()
		if (category != null) {
			val members = rules.filter { categoryOf(it) === category }
			members.forEach { it.category = "" }
			categories.remove(category)
			uncategorizedCollapsed = false
			regroup()
			if (!hasEntries()) view = View.TEMPLATES
			refreshList()
			selectItem((members.firstOrNull() ?: rules.firstOrNull())?.let(::itemFor), open = false)
			changed()
			setStatus("Deleted ${category.name}. Its ${plural(members.size, "rule")} kept.", error = false)
			return
		}
		val rule = selectedRule() ?: return
		val rows = list.visibleItems()
		val index = rows.indexOfFirst { it.key === rule }
		val neighbour = (rows.drop(index + 1) + rows.take(index.coerceAtLeast(0)).asReversed()).firstOrNull { it.key is EspRule }
		rules.remove(rule)
		if (!hasEntries()) view = View.TEMPLATES
		selectItem(neighbour, open = false)
		refreshList()
		changed()
		setStatus("Deleted ${rule.name}.", error = false)
	}

	private fun deletePrompt(): String = when (val key = list.selected?.key) {
		is EspCategory -> "Press Confirm to delete ${key.name}. Its ${plural(rules.count { categoryOf(it) === key }, "rule")} stay."
		is EspRule -> "Press Confirm to delete ${key.name.ifBlank { "this rule" }}."
		else -> "Press Confirm to delete."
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
		view = View.DETAILS
		refreshList()
		selectItem(itemFor(category), open = true)
		list.ensureSelectedVisible()
		nameSetting?.let(panel::focusTextLater)
		changed()
		setStatus(if (assign != null) "Moved ${assign.name} into $name. Name the category." else "Added $name. Name it, then drag rules onto it.", error = false)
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

	/** Keeps [rules] in list order so the higher rule still wins exactly as the list shows it. */
	private fun regroup() {
		val ordered = EspCategory.ordered(rules, categories)
		rules.clear()
		rules += ordered
	}

	/** Moves [rule] into [category] right before [before], or to the end of that category without one. */
	private fun moveRuleTo(rule: EspRule, category: EspCategory?, before: EspRule?) {
		if (before === rule) return
		rules.remove(rule)
		rule.category = category?.name.orEmpty()
		rules.add(before?.let(rules::indexOf)?.takeIf { it >= 0 } ?: rules.size, rule)
		regroup()
	}

	private fun moveCategoryTo(category: EspCategory, position: Int) {
		val from = categories.indexOf(category)
		if (from < 0) return
		val target = (if (position > from) position - 1 else position).coerceIn(0, categories.lastIndex)
		if (target == from) return
		categories.add(target, categories.removeAt(from))
		regroup()
	}

	/** One step up or down: a rule within its group and across its edge into the neighbouring one; a category among them. */
	private fun moveSelected(direction: Int) {
		val category = selectedCategory()
		if (category != null) {
			val index = categories.indexOf(category)
			if (index < 0 || index + direction !in categories.indices) return
			categories.add(index + direction, categories.removeAt(index))
			regroup()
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
			val target = categoryOf(rule)
			if (target == null) uncategorizedCollapsed = false else target.collapsed = false
		}
		structureChanged()
		list.ensureSelectedVisible()
	}

	// endregion

	// region Rows and derived state

	/** After any edit: the row texts, the notes and the caption. */
	private fun changed() {
		refreshItemTexts()
		refreshDerived()
	}

	/** After rules or categories were added, removed, moved or collapsed, or the search changed: the rows first. */
	private fun structureChanged() {
		refreshList()
		changed()
	}

	/** Rebuilds the rows; every group is open while searching. A rule that vanished into a collapsed group selects the group. */
	private fun refreshList() {
		val previous = list.selected
		val searching = list.query().isNotEmpty()
		val headers = categories.isNotEmpty()
		val rows = ArrayList<XclipsenNebulaList.Item>()
		fun section(category: EspCategory?) {
			if (headers) rows += itemFor(category ?: UNCATEGORIZED)
			val collapsed = headers && !searching && (category?.collapsed ?: uncategorizedCollapsed)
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
		val searching = list.query().isNotEmpty()
		val headers = categories.isNotEmpty()
		for ((key, item) in items) {
			when (key) {
				is EspRule -> {
					val category = categoryOf(key)
					val invalid = key.validationError()
					item.depth = if (headers) 1 else 0
					item.title = key.name.ifBlank { "Unnamed rule" }
					item.subtitle = invalid ?: ruleSubtitle(key)
					item.subtitleError = invalid != null
					item.itemIcon = ruleIcon(key)
					item.check = check(key.enabled)
					item.swatch = ClientColor.parseRgb(key.colorHex) ?: DEFAULT_COLOR
					item.dimmed = !key.enabled || category?.enabled == false
					item.freeDrag = true
					item.keywords = category?.name?.lowercase(Locale.ROOT).orEmpty()
				}
				is EspCategory -> {
					val members = rules.count { categoryOf(it) === key }
					val on = rules.count { categoryOf(it) === key && it.enabled }
					item.title = key.name
					item.subtitle = if (key.enabled) "${plural(members, "rule")} · $on on" else "Paused · ${plural(members, "rule")}"
					item.expanded = searching || !key.collapsed
					item.check = check(key.enabled)
					item.dimmed = !key.enabled
					item.freeDrag = !searching
				}
				else -> {
					item.title = UNCATEGORIZED_LABEL
					item.subtitle = plural(rules.count { categoryOf(it) == null }, "rule")
					item.expanded = searching || !uncategorizedCollapsed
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
		detailTitle = when (view) {
			View.TEMPLATES -> "New rule"
			View.SKINS -> "Skins nearby"
			View.DETAILS -> list.selected?.title.orEmpty()
		}
		validationNote = rule?.validationError()
		pausedNote = if (rule != null && categoryOf(rule)?.enabled == false) PAUSED_NOTE else null
		val key = list.selected?.key
		if (key is EspCategory || key === UNCATEGORIZED) {
			val group = key as? EspCategory
			val members = rules.filter { categoryOf(it) === group }
			countNote = "${plural(members.size, "rule")} · ${members.count(EspRule::enabled)} switched on"
		}
		if (noteIsland == null) refreshIslandNote()
		canMoveUp = canMove(-1)
		canMoveDown = canMove(1)
	}

	private fun refreshIslandNote() {
		noteIsland = LocationTracker.currentIsland
		islandNote = "You are on: ${islandName(LocationTracker.currentIsland)}"
	}

	private fun canMove(direction: Int): Boolean {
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

	private fun categoryOf(rule: EspRule): EspCategory? = EspCategory.find(categories, rule.category)

	/** The category a new rule lands in: the selected category, or the one of the selected rule. */
	private fun contextCategory(): EspCategory? = selectedCategory() ?: selectedRule()?.let(::categoryOf)

	private fun hasEntries(): Boolean = rules.isNotEmpty() || categories.isNotEmpty()

	private fun hasConditions(rule: EspRule): Boolean = rule.commissions.isNotEmpty() || rule.goblinRaidRequired || rule.raffleRequired || rule.zoneSpecific

	// endregion

	// region Saving

	private fun snapshot(): String = "${SNAPSHOT_GSON.toJson(rules)}|${SNAPSHOT_GSON.toJson(categories)}"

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
		notifyParentConfigChanged()
		if (notes.isNotEmpty()) {
			if (closing) {
				notes.forEach { minecraft.player?.sendSystemMessage(Component.literal("Custom ESP: $it").withStyle(ChatFormatting.YELLOW)) }
			} else {
				setStatus(notes.joinToString(" · "), error = true)
			}
		}
		if (!closing) changed()
		return true
	}

	// endregion

	// region Texts and icons

	private fun ruleSubtitle(rule: EspRule): String {
		val target = when (rule.kind()) {
			EspTargetKind.HYPIXEL_MOB -> EspHypixelMobGroup.fromId(rule.filterValue)?.displayName ?: "?"
			EspTargetKind.NAME -> "\"${rule.filterValue}\""
			EspTargetKind.PLAYER -> "all"
			EspTargetKind.SKIN -> rule.filterValue.take(SKIN_SUBTITLE_CHARS).ifBlank { "?" }
			EspTargetKind.LOOKS_LIKE -> EspLook.parse(rule.filterValue)?.summary() ?: "?"
			EspTargetKind.MOB -> rule.filterValue.removePrefix("minecraft:").ifBlank { "all" }
			else -> rule.filterValue.removePrefix("minecraft:").ifBlank { "?" }
		}
		return "${rule.kind().displayName} · $target"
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

	/** [needle] is trimmed and lower case; it matches the name or the initials (e.g. `dm` for Dwarven Mines). */
	private fun islandMatches(island: IslandType, needle: String): Boolean {
		if (needle.isEmpty()) return true
		val name = islandName(island).lowercase(Locale.ROOT)
		val initials = name.split(' ').joinToString("") { it.take(1) }
		return name.contains(needle) || initials.startsWith(needle.replace(" ", ""))
	}

	private fun cachedIcon(key: String, create: () -> ItemStack): ItemStack {
		iconCache[key]?.let { return it }
		if (iconCache.size >= MAX_CACHED_ICONS) iconCache.clear()
		return create().also { iconCache[key] = it }
	}

	/** Null outside a world: item stacks need the components a world binds (e.g. on the title screen through Mod Menu). */
	private fun ruleIcon(rule: EspRule): ItemStack? {
		if (Minecraft.getInstance().level == null) return null
		return cachedIcon("${rule.kind().name}|${rule.filterValue}") { resolveIcon(rule.kind(), rule.filterValue) }
	}

	private fun resolveIcon(kind: EspTargetKind, filter: String): ItemStack {
		if (kind == EspTargetKind.SKIN) return if (EspSkins.isTextureId(filter)) EspSkins.headStack(filter) else ItemStack(kindItem(kind))
		if (kind == EspTargetKind.LOOKS_LIKE) return EspLook.parse(filter)?.let { EspLooks.icon(it) } ?: ItemStack(kindItem(kind))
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
		EspTargetKind.LOOKS_LIKE -> Items.SPYGLASS
		else -> Items.ITEM_FRAME
	}

	private fun groupItem(group: EspHypixelMobGroup): Item = when (group) {
		EspHypixelMobGroup.GOBLIN -> Items.GOLD_NUGGET
		EspHypixelMobGroup.PESTS -> Items.SILVERFISH_SPAWN_EGG
	}

	private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

	// endregion

	private companion object {
		/** The key of the "Uncategorized" group row. */
		val UNCATEGORIZED = Any()
		const val UNCATEGORIZED_LABEL = "Uncategorized"
		const val DEFAULT_COLOR = 0x36C5F0
		const val MAX_FILTER_LENGTH = 128
		const val MAX_CACHED_ICONS = 256
		const val SKIN_SUBTITLE_CHARS = 10
		const val SKIN_TOOLTIP_CHARS = 16
		const val ISLAND_CHECK_TICKS = 20
		const val PAUSED_NOTE = "This category is off, so the rule is paused."
		const val PLAYER_NOTE = "Every player entity nearby, including NPCs."
		const val ISLANDS_NOTE = "Nothing selected = every island."
		const val COMMISSIONS_NOTE = "Active while a selected commission is unfinished."
		const val COMMISSIONS_NONE_NOTE = "Nothing selected = always."
		val ISLANDS: List<IslandType> = EspRule.selectableIslands.toList()
		val FILTER_KINDS = listOf(EspTargetKind.NAME, EspTargetKind.MOB, EspTargetKind.DROPPED_ITEM, EspTargetKind.BLOCK, EspTargetKind.DISPLAY, EspTargetKind.SKIN, EspTargetKind.LOOKS_LIKE)
		val REGISTRY_KINDS = setOf(EspTargetKind.MOB, EspTargetKind.DROPPED_ITEM, EspTargetKind.BLOCK, EspTargetKind.DISPLAY)
		val SNAPSHOT_GSON = Gson()
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenCustomEsp")
	}
}
