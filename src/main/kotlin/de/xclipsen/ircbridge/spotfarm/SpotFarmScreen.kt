package de.xclipsen.ircbridge.spotfarm

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.EspHypixelMobGroup
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenIcon
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaControls
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.IdentityHashMap
import java.util.Locale

/**
 * The Spot Farming editor on the Nebula sub-screen base, opened from the module's "Open editor" button. Two pages share
 * the window and are switched in the footer: Mob Rules (the rules, each with a checkbox that switches it; the selected
 * rule's form in tabs: rule, match, armor, weapon) and Spots (the spots with their boxes below them; the form of the
 * selected spot or box). New shows the page's add view: a blank rule, the presets and the Custom ESP import, or a new
 * spot on the island the player stands on.
 *
 * It edits the screen's working copy. Adding, deleting and importing rules, presets, and every spot and box action save
 * at once, as the `/xclipsen spotfarm` commands do; edits inside a rule or a spot (fields, switches, dropdowns, sliders)
 * save with the next such action, Ctrl+S, or on Done, Back, Escape and whenever the screen goes away. A save writes only
 * normalized copies of the Spot Farming rules, spots and selected spot onto a fresh copy of the live config; the edited
 * objects stay, so rows and forms keep pointing at them. Shown again after the freecam picker replaced it, it reloads
 * those lists when they changed meanwhile. Purely local: no packets.
 */
class SpotFarmScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
	initialSection: Section = Section.RULES,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.SPOT_FARMING, "Spot Farming", "Search (Ctrl+F)") {
	/** The two pages of the editor. */
	enum class Section { RULES, SPOTS }

	private enum class View { DETAILS, NEW }

	private var section = initialSection
	private var view = View.DETAILS
	private val items = IdentityHashMap<Any, XclipsenNebulaList.Item>()
	/** The spot of every box (box rows are keyed by the box object). */
	private val boxOwners = IdentityHashMap<SpotFarmBoxCorners, SpotFarmSpot>()
	/** Ids of the spots whose box rows are folded away. */
	private val collapsedSpots = HashSet<String>()
	private val knownTypes = HashMap<String, Boolean>()
	// Each page's selection by id, so it survives page switches and edits that replace the objects (presets, reloads).
	private var ruleId: String? = null
	private var spotId: String? = null
	/** The selected box row of the spot [spotId], or -1 for the spot's own row. */
	private var boxIndex = -1
	private var spotNameDraft = ""
	private var savedSnapshot = snapshotOf(workingCopy)
	/** The live config's Spot Farming lists at the last load or save; different on return means another screen changed them. */
	private var liveSnapshot = savedSnapshot
	private var reloadOnShow = false
	private var nameSetting: TextSetting? = null
	private var tickCounter = 0
	private var lastIsland: IslandType? = null
	private var lastRunning = false
	private var lastFarmedId: String? = null

	// Derived texts, refreshed on every change (never per frame).
	private var captionText = ""
	private var detailTitleText = ""
	private var ruleNote = ""
	private var ruleNoteError = false
	private var typeNote: String? = null
	private var overrideNote = ""
	private var spotSummary = ""
	private var farmedNote: String? = null
	private var boxHint = ""
	private var boxCorners = ""
	private var islandNote = ""
	private var islandNoteError = false

	private val deleteAction = FooterAction(
		"Delete",
		XclipsenIcon.TRASH,
		XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
		tooltip = "Delete the selected rule or spot, or remove the selected box.",
		confirmLabel = "Confirm",
		confirmPrompt = ::deletePrompt,
		enabled = ::canDelete,
		action = ::deleteSelection,
	)

	init {
		ruleId = workingCopy.spotFarmRules.firstOrNull()?.id
		spotId = initialSpot()?.id
		view = if (hasEntries()) View.DETAILS else View.NEW
		refreshList()
		if (list.selected == null) panel.setForm(viewForm())
		refreshDerived()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		deleteAction,
		FooterAction(
			"New",
			XclipsenIcon.PLUS,
			tooltip = "Add a mob rule (blank, a preset or from Custom ESP), or a spot on the island you are on.",
			selected = { view == View.NEW },
			action = { showView(if (view == View.NEW && hasEntries()) View.DETAILS else View.NEW) },
		),
		FooterAction(
			"Mob Rules",
			XclipsenIcon.FILTER,
			tooltip = "Which mobs the bot farms.",
			selected = { section == Section.RULES },
			action = { showSection(Section.RULES) },
		),
		FooterAction(
			"Spots",
			XclipsenIcon.PIN,
			tooltip = "Where the bot farms: named areas made of boxes.",
			selected = { section == Section.SPOTS },
			action = { showSection(Section.SPOTS) },
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Rule edits save when you close; Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	override fun listCaption(): String = captionText

	override fun emptyListText(): String = if (section == Section.RULES) "No mob rules yet" else "No spots yet"

	override fun emptyDetailText(): String = when {
		section == Section.RULES && workingCopy.spotFarmRules.isEmpty() -> "Press New to add, import or pick a preset."
		section == Section.RULES -> "Select a rule or add one."
		workingCopy.spotFarmSpots.isEmpty() -> "Press New to create a spot on this island."
		else -> "Select a spot or create one."
	}

	override fun detailTitle(): String = detailTitleText

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		when (val key = item?.key) {
			is SpotFarmMobRule -> ruleId = key.id
			is SpotFarmSpot -> {
				spotId = key.id
				boxIndex = -1
			}
			is SpotFarmBoxCorners -> boxOwners[key]?.let { spot -> selectBoxRow(spot, key) }
		}
		if (item != null) view = View.DETAILS
		panel.setForm(viewForm())
		changed()
	}

	/** A double-click folds a spot's boxes away or shows them. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		if (item.key is SpotFarmSpot && item.expanded != null) onListExpand(item)
	}

	override fun onListCheck(item: XclipsenNebulaList.Item) {
		val rule = item.key as? SpotFarmMobRule ?: return
		rule.enabled = !rule.enabled
		changed()
	}

	override fun onListExpand(item: XclipsenNebulaList.Item) {
		val spot = item.key as? SpotFarmSpot ?: return
		if (!collapsedSpots.add(spot.id)) collapsedSpots.remove(spot.id)
		structureChanged()
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		when (val key = item.key) {
			is SpotFarmMobRule -> {
				entries += XclipsenContextMenu.Action("Enabled", checked = key.enabled) { onListCheck(item) }
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", danger = true) { pressFooterAction(deleteAction) }
			}
			is SpotFarmSpot -> {
				val here = SpotFarmSpotEditor.onSpotIsland(key)
				entries += XclipsenContextMenu.Action("Set active", enabled = !isActiveAndSelected(key)) { activateSpot(key) }
				entries += XclipsenContextMenu.Action("Add box here", enabled = here && key.boxes.size < SpotFarmSpot.MAX_BOXES) { addBoxHere(key) }
				entries += XclipsenContextMenu.Action("Select area in freecam", enabled = here) { openFreecam(key, selectedBoxOf(key)) }
				if (item.expanded != null) entries += XclipsenContextMenu.Action(if (item.expanded == true) "Collapse" else "Expand") { onListExpand(item) }
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Delete", enabled = !farmedByBot(key), danger = true) { pressFooterAction(deleteAction) }
			}
			is SpotFarmBoxCorners -> {
				val spot = boxOwners[key] ?: return
				entries += XclipsenContextMenu.Action("Select area in freecam", enabled = SpotFarmSpotEditor.onSpotIsland(spot)) {
					openFreecam(spot, spot.boxes.indexOfFirst { it === key })
				}
				entries += XclipsenContextMenu.Separator
				entries += XclipsenContextMenu.Action("Remove", danger = true) { pressFooterAction(deleteAction) }
			}
			else -> return
		}
		openContextMenu(mouseX, mouseY, entries)
	}

	override fun onListSearchChanged() {
		structureChanged()
	}

	override fun onFormValueChanged() {
		changed()
	}

	override fun onDetailClosed() {
		if (view != View.DETAILS && hasEntries()) showView(View.DETAILS)
	}

	override fun handleKey(input: KeyEvent): Boolean {
		val key = input.key()
		if (key == InputConstants.KEY_S && input.hasControlDown()) {
			clearStatus()
			if (persist()) setStatus("Saved.", error = false)
			changed()
			return true
		}
		// Escape leaves the add view first, as in Custom ESP (the compact layer does that when it closes).
		if (key == InputConstants.KEY_ESCAPE && view == View.NEW && hasEntries() && !isCompact() && list.searchField?.isFocused != true) {
			showView(View.DETAILS)
			return true
		}
		return false
	}

	/** Island, bot and farmed spot change outside the screen; checked every second, the rows and notes follow. */
	override fun tick() {
		super.tick()
		if (++tickCounter % STATE_CHECK_TICKS != 0) return
		val farmedId = SpotFarmBot.runningSpot()?.id
		if (LocationTracker.currentIsland == lastIsland && SpotFarmBot.isRunning == lastRunning && farmedId == lastFarmedId) return
		// The panel re-checks which notes show and calls onFormValueChanged, which refreshes the rows and texts.
		panel.onValueChanged()
	}

	override fun save(closing: Boolean): Boolean = persist()

	/** Shown again (the freecam picker returns here) or resized: reloads the lists first when another screen saved them. */
	override fun repositionElements() {
		if (reloadOnShow) {
			reloadOnShow = false
			if (snapshotOf(mod.config()) != liveSnapshot) reloadFromLive()
		}
		super.repositionElements()
	}

	/** The base saves on the way out; a screen shown again later (after the freecam picker) checks the live lists. */
	override fun removed() {
		super.removed()
		reloadOnShow = true
	}

	// endregion

	// region Forms

	private fun viewForm(): SettingsForm? {
		nameSetting = null
		if (view == View.NEW) return if (section == Section.RULES) newRuleForm() else newSpotForm()
		return when (val key = list.selected?.key) {
			is SpotFarmMobRule -> ruleForm(key)
			is SpotFarmSpot -> spotForm(key)
			is SpotFarmBoxCorners -> boxOwners[key]?.let { boxForm(it, key) }
			else -> null
		}
	}

	private fun ruleForm(rule: SpotFarmMobRule): SettingsForm = settingsForm {
		group("Rule") {
			nameSetting = text(
				"Name",
				{ rule.label },
				{ _, value -> rule.label = EspRule.cleanText(value, SpotFarmMobRule.MAX_LABEL_LENGTH) },
				placeholder = "Rule name",
				maxLength = SpotFarmMobRule.MAX_LABEL_LENGTH,
			)
			toggle("Enabled", { rule.enabled }, { _, value -> rule.enabled = value }, description = "Off: the bot leaves these mobs alone.")
			note({ ruleNote }, { ruleNoteError })
			intSlider(
				"Priority",
				SpotFarmMobRule.MIN_PRIORITY,
				SpotFarmMobRule.MAX_PRIORITY,
				1,
				{ rule.priority.coerceIn(SpotFarmMobRule.MIN_PRIORITY, SpotFarmMobRule.MAX_PRIORITY) },
				{ _, value -> rule.priority = value },
				description = "When several mobs match, the higher priority wins over distance.",
			)
			note({ PRIORITY_NOTE })
		}
		group("Match") {
			text(
				"Mob name",
				{ rule.nameFilter },
				{ _, value -> rule.nameFilter = EspRule.cleanText(value, SpotFarmMobRule.MAX_FILTER_LENGTH) },
				placeholder = "e.g. Golden Ghoul",
				maxLength = SpotFarmMobRule.MAX_FILTER_LENGTH,
				description = "Matches the nametag above the mob; colors, level and health are ignored.",
			)
			dropdown(
				"Match",
				EspNameMatchMode.entries,
				::matchModeLabel,
				{ rule.matchMode() },
				{ _, value -> rule.nameMatchMode = value },
				description = "How the name filter compares with the mob's name, ignoring case.",
			)
			text(
				"Entity type",
				{ rule.entityTypeId },
				{ _, value -> rule.entityTypeId = EspRule.cleanText(value, SpotFarmMobRule.MAX_FILTER_LENGTH) },
				placeholder = "e.g. zombie",
				maxLength = SpotFarmMobRule.MAX_FILTER_LENGTH,
				description = "The Minecraft entity type. Empty matches every mob.",
			)
			note({ typeNote }, { true })
			dropdown(
				"Group",
				GROUP_OPTIONS,
				{ it?.displayName ?: "None" },
				{ rule.group() },
				{ _, value -> rule.hypixelMobGroup = value?.id.orEmpty() },
				description = "Hypixel mob group: matches its known mob names, as Custom ESP does.",
			)
		}
		group("Armor") {
			dropdown(
				"Armor",
				SpotFarmArmor.entries,
				SpotFarmArmor::label,
				{ rule.armorFilter() },
				{ _, value -> rule.armor = value },
				description = "The armor the mob must wear.",
			)
			intSlider(
				"Min pieces",
				1,
				MAX_ARMOR_PIECES,
				1,
				{ rule.minArmorPieces.coerceIn(1, MAX_ARMOR_PIECES) },
				{ _, value -> rule.minArmorPieces = value },
				description = "How many armor pieces must match.",
				enabledWhen = { rule.armorFilter() != SpotFarmArmor.ANY && rule.armorFilter() != SpotFarmArmor.NONE },
			)
			text(
				"Armor item ID",
				{ rule.armorItemFilter },
				{ _, value -> rule.armorItemFilter = EspRule.cleanText(value, SpotFarmMobRule.MAX_FILTER_LENGTH) },
				placeholder = "e.g. ghoul",
				maxLength = SpotFarmMobRule.MAX_FILTER_LENGTH,
				description = "Part of the armor item's ID.",
				visibleWhen = { rule.armorFilter() == SpotFarmArmor.ITEM_ID },
			)
		}
		group("Weapon") {
			toggle(
				"Weapon override",
				{ rule.weaponOverride },
				{ _, value -> rule.weaponOverride = value },
				description = "Use its own hotbar slot and click for this mob instead of the global weapon settings.",
			)
			intSlider(
				"Hotbar slot",
				1,
				HOTBAR_SLOTS,
				1,
				{ rule.weaponSlot.coerceIn(1, HOTBAR_SLOTS) },
				{ _, value -> rule.weaponSlot = value },
				format = { "Slot $it" },
				enabledWhen = { rule.weaponOverride },
			)
			dropdown(
				"Click",
				SpotFarmAttackMode.entries,
				SpotFarmAttackMode::label,
				{ rule.attack() },
				{ _, value -> rule.attackMode = value },
				description = "Left Click for melee weapons, Right Click for ability weapons such as staffs.",
				enabledWhen = { rule.weaponOverride },
			)
			note({ overrideNote })
		}
	}

	/** A blank rule, the presets and one button per Custom ESP rule that can be imported (Name, Mob and Hypixel Mob). */
	private fun newRuleForm(): SettingsForm {
		val candidates = mod.config().espRules.filter { SpotFarmMobRule.importable(it) }
		return settingsForm {
			group("New rule") {
				button(
					"Blank rule",
					description = "Add an empty mob rule, then give it a name, group, type or armor.",
					enabledWhen = { canAddRule() },
				) { addBlankRule() }
				caption("Presets")
				button("Graveyard Ghouls", description = "Preset: adds the Golden Ghoul and Crypt Ghoul rules.") {
					applyPreset(SpotFarmPresets.Preset.GRAVEYARD)
				}
				button(
					"Hub Crypt",
					description = "Preset: adds the Ghoul rules and the spot Hub Crypt with its crypt boxes, made the active Hub spot.",
				) { applyPreset(SpotFarmPresets.Preset.CRYPT) }
				caption("From Custom ESP")
				if (candidates.isEmpty()) note({ NO_IMPORT_NOTE })
				for (espRule in candidates) {
					val rule = SpotFarmMobRule.fromEspRule(espRule) ?: continue
					val added = workingCopy.spotFarmRules.any { SpotFarmPresets.equalRule(it, rule) }
					val name = EspRule.cleanText(espRule.name, SpotFarmMobRule.MAX_LABEL_LENGTH).ifBlank { "Unnamed rule" }
					button(
						"$name · ${espRule.kind().displayName}${if (added) " (added)" else ""}",
						description = "Copy this Custom ESP rule as a mob rule.",
						enabledWhen = { !added && canAddRule() },
					) { importRule(espRule) }
				}
			}
		}
	}

	private fun spotForm(spot: SpotFarmSpot): SettingsForm = settingsForm {
		group("Spot") {
			text(
				"Name",
				{ spot.name },
				{ _, value -> spot.name = EspRule.cleanText(value, SpotFarmSpot.MAX_NAME_LENGTH) },
				placeholder = "Spot name",
				maxLength = SpotFarmSpot.MAX_NAME_LENGTH,
				validate = { spotNameError(spot, it) },
			)
			note({ spotSummary })
			note({ farmedNote }, { true })
			button(
				"Set active",
				description = "The bot farms the active spot of the island it stands on; Auto Warp travels to this spot from elsewhere.",
				enabledWhen = { !isActiveAndSelected(spot) },
			) { activateSpot(spot) }
			caption("Boxes")
			button(
				"Add box here",
				description = "Add a one-block box at your position. Then set its corners with pos1 and pos2 or in freecam.",
				enabledWhen = { SpotFarmSpotEditor.onSpotIsland(spot) && spot.boxes.size < SpotFarmSpot.MAX_BOXES },
			) { addBoxHere(spot) }
			button(
				"Select area in freecam",
				description = "Pick both corners of the selected box in freecam (a new box when the spot has none).",
				enabledWhen = { SpotFarmSpotEditor.onSpotIsland(spot) },
			) { openFreecam(spot, selectedBoxOf(spot)) }
			note({ boxHint })
		}
	}

	private fun boxForm(spot: SpotFarmSpot, box: SpotFarmBoxCorners): SettingsForm = settingsForm {
		group("Box") {
			note({ boxCorners })
			note({ boxHint })
			button(
				"Select area in freecam",
				description = "Pick both corners of this box in freecam.",
				enabledWhen = { SpotFarmSpotEditor.onSpotIsland(spot) },
			) { openFreecam(spot, spot.boxes.indexOfFirst { it === box }) }
		}
	}

	/** The name of a new spot; it belongs to the island the player stands on and becomes the active spot there. */
	private fun newSpotForm(): SettingsForm = settingsForm {
		group("New spot") {
			note({ NEW_SPOT_NOTE })
			note({ islandNote }, { islandNoteError })
			text(
				"Name",
				{ spotNameDraft },
				{ _, value -> spotNameDraft = value },
				placeholder = "Spot name",
				maxLength = SpotFarmSpot.MAX_NAME_LENGTH,
				onSubmit = { createSpot() },
			)
			button(
				"Create spot",
				description = "Create a spot with this name on the island you are on. It becomes the active spot there.",
				enabledWhen = { workingCopy.spotFarmSpots.size < SpotFarmSpot.MAX_SPOTS },
			) { createSpot() }
		}
	}

	// endregion

	// region Views and edits

	/** Switches the detail pane; the add view also opens the compact layer. */
	private fun showView(next: View) {
		view = next
		panel.setForm(viewForm())
		if (next == View.NEW) openDetail()
		refreshDerived()
	}

	/** Switches the page: its rows, its remembered selection and the add view when it has no entries yet. */
	private fun showSection(next: Section) {
		if (next == section) return
		disarmFooterAction()
		section = next
		view = if (hasEntries()) View.DETAILS else View.NEW
		closeDetail()
		list.searchField?.value = ""
		refreshList()
		// A selection that changed already brought its form; an empty page shows its add view.
		if (list.selected == null) panel.setForm(viewForm())
		list.ensureSelectedVisible()
		refreshDerived()
	}

	private fun addBlankRule() {
		if (addRule(SpotFarmMobRule(), "added a mob rule: give it a name, group, type or armor")) nameSetting?.let(panel::focusTextLater)
	}

	private fun importRule(espRule: EspRule) {
		val rule = SpotFarmMobRule.fromEspRule(espRule) ?: return
		addRule(rule, "imported ${rule.label} from Custom ESP")
	}

	private fun addRule(rule: SpotFarmMobRule, message: String): Boolean {
		if (!canAddRule()) {
			setStatus("At most ${SpotFarmMobRule.MAX_RULES} mob rules.", error = true)
			return false
		}
		val added = edit {
			workingCopy.spotFarmRules.add(rule)
			ruleId = rule.id
			message
		}
		if (added) {
			list.ensureSelectedVisible()
			openDetail()
		}
		return added
	}

	private fun applyPreset(preset: SpotFarmPresets.Preset) {
		edit {
			val text = SpotFarmSpotEditor.applyPreset(workingCopy, preset)
			SpotFarmPresets.spot(preset)?.let { template ->
				workingCopy.spotFarmSpots.firstOrNull { it.island == template.island.name && it.name.equals(template.name, ignoreCase = true) }?.let {
					spotId = it.id
					boxIndex = -1
				}
			}
			if (workingCopy.spotFarmRules.none { it.id == ruleId }) ruleId = workingCopy.spotFarmRules.firstOrNull()?.id
			text
		}
	}

	private fun createSpot() {
		val island = LocationTracker.currentIsland
		if (!placeable(island)) {
			setStatus("Not on a known SkyBlock island: a new spot belongs to the island you stand on.", error = true)
			return
		}
		val created = edit {
			val spot = SpotFarmSpotEditor.newSpot(workingCopy, spotNameDraft, island)
			spotId = spot.id
			boxIndex = -1
			"created ${spot.name} on ${spot.islandName()}, now the active spot there"
		}
		if (created) {
			spotNameDraft = ""
			list.ensureSelectedVisible()
		}
	}

	private fun activateSpot(spot: SpotFarmSpot) {
		edit(structural = false) { SpotFarmSpotEditor.selectSpot(workingCopy, spot) }
	}

	/** A box row makes its box the spot's selected one (the box pos1, pos2 and freecam edit) and saves, as before. */
	private fun selectBoxRow(spot: SpotFarmSpot, box: SpotFarmBoxCorners) {
		val index = spot.boxes.indexOfFirst { it === box }
		spotId = spot.id
		boxIndex = index
		if (index >= 0 && index != spot.selectedBox) edit(structural = false) { SpotFarmSpotEditor.selectBox(spot, index) }
	}

	private fun addBoxHere(spot: SpotFarmSpot) {
		val pos = minecraft.player?.blockPosition()
		when {
			pos == null -> setStatus("Join a world first.", error = true)
			!SpotFarmSpotEditor.onSpotIsland(spot) -> setStatus("Go to ${spot.islandName()} to add a box at your position.", error = true)
			else -> {
				collapsedSpots.remove(spot.id)
				edit { SpotFarmSpotEditor.addBoxAt(spot, pos) }
			}
		}
	}

	/** Saves first, then hands box [index] of [spot] (a new box past the last one) to the freecam picker. */
	private fun openFreecam(spot: SpotFarmSpot, index: Int) {
		if (!SpotFarmSpotEditor.onSpotIsland(spot)) {
			setStatus("Go to ${spot.islandName()} to select its area in freecam.", error = true)
			return
		}
		if (SpotFarmBot.isRunning) {
			setStatus("Stop the farm bot before picking an area in freecam.", error = true)
			return
		}
		if (!persist()) return
		val id = spot.id
		val before = liveSnapshot
		// The picker closes this screen and shows it again before [done] runs; repositionElements has reloaded the lists.
		val opened = SpotFarmSpotEditor.openFreecam(this, spot, index.coerceAtLeast(0)) { text, failed ->
			if (!failed && liveSnapshot != before) revealSelectedBox(id)
			setStatus(sentence(text), error = failed)
			changed()
		}
		if (!opened) setStatus("The freecam picker did not open; the chat says why. /xclipsen spotfarm pos1 and pos2 still work.", error = true)
	}

	/** Selects the box the freecam picker set (now the spot's selected box) in the reloaded rows. */
	private fun revealSelectedBox(id: String) {
		val spot = workingCopy.spotFarmSpots.firstOrNull { it.id == id } ?: return
		if (spot.boxes.isEmpty()) return
		collapsedSpots.remove(id)
		spotId = id
		boxIndex = spot.selectedBox.coerceIn(0, spot.boxes.lastIndex)
		if (section != Section.SPOTS) return
		view = View.DETAILS
		refreshList()
		list.ensureSelectedVisible()
	}

	private fun deleteSelection() {
		when (val key = list.selected?.key) {
			is SpotFarmMobRule -> edit {
				val rules = workingCopy.spotFarmRules
				val index = rules.indexOf(key)
				if (index >= 0) rules.removeAt(index)
				ruleId = (rules.getOrNull(index) ?: rules.getOrNull(index - 1))?.id
				if (rules.isEmpty()) view = View.NEW
				"deleted ${ruleTitle(key)}"
			}
			is SpotFarmSpot -> {
				if (farmedByBot(key)) {
					setStatus("Stop the bot before deleting the spot it farms.", error = true)
					return
				}
				edit {
					val spots = workingCopy.spotFarmSpots
					val index = spots.indexOf(key)
					val text = SpotFarmSpotEditor.deleteSpot(workingCopy, key)
					spotId = (spots.getOrNull(index) ?: spots.getOrNull(index - 1))?.id
					boxIndex = -1
					if (spots.isEmpty()) view = View.NEW
					text
				}
			}
			is SpotFarmBoxCorners -> {
				val spot = boxOwners[key] ?: return
				val index = spot.boxes.indexOfFirst { it === key }
				edit {
					val text = SpotFarmSpotEditor.removeBox(spot, index)
					spotId = spot.id
					boxIndex = if (spot.boxes.isEmpty()) -1 else spot.selectedBox
					text
				}
			}
		}
	}

	private fun deletePrompt(): String = when (val key = list.selected?.key) {
		is SpotFarmMobRule -> "Press Confirm to delete ${ruleTitle(key)}."
		is SpotFarmSpot -> "Press Confirm to delete ${key.name} with its ${plural(key.boxes.size, "box", "boxes")}."
		is SpotFarmBoxCorners -> boxOwners[key]?.let { spot ->
			"Press Confirm to remove ${SpotFarmSpotEditor.boxName(spot, spot.boxes.indexOfFirst { it === key })} from ${spot.name}."
		} ?: "Press Confirm to remove the box."
		else -> "Press Confirm to delete."
	}

	/** Per frame: the add view has nothing to delete, and the spot the bot farms stays until the bot stops. */
	private fun canDelete(): Boolean {
		if (view != View.DETAILS) return false
		return when (val key = list.selected?.key) {
			is SpotFarmMobRule, is SpotFarmBoxCorners -> true
			is SpotFarmSpot -> !farmedByBot(key)
			else -> false
		}
	}

	// endregion

	// region Rows and derived state

	/** After any edit: the row texts and the derived texts. */
	private fun changed() {
		refreshItemTexts()
		refreshDerived()
	}

	/** After rows were added, removed, replaced or folded, or the search changed: the rows first. */
	private fun structureChanged() {
		refreshList()
		changed()
	}

	/**
	 * Rebuilds the page's rows (a spot's boxes below it unless folded away; every spot open while searching) and selects
	 * the remembered row again by id, since presets and reloads replace the objects.
	 */
	private fun refreshList() {
		val previous = list.selected
		val searching = list.query().isNotEmpty()
		val rows = ArrayList<XclipsenNebulaList.Item>()
		boxOwners.clear()
		if (section == Section.RULES) {
			for (rule in workingCopy.spotFarmRules) rows += itemFor(rule)
		} else {
			for (spot in workingCopy.spotFarmSpots) {
				rows += itemFor(spot)
				for (box in spot.boxes) boxOwners[box] = spot
				if (searching || spot.id !in collapsedSpots) for (box in spot.boxes) rows += itemFor(box)
			}
		}
		val live = IdentityHashMap<Any, Boolean>()
		for (row in rows) live[row.key] = true
		items.keys.retainAll { live.containsKey(it) }
		refreshItemTexts()
		list.setItems(rows)
		val wanted = rememberedItem() ?: rows.firstOrNull()
		when {
			wanted != null -> if (list.selected !== wanted) selectItem(wanted, open = false)
			previous == null -> Unit
			list.selected != null -> selectItem(null)
			else -> {
				// The selected row vanished with nothing left to select: clear its form and the compact layer.
				onListSelect(null)
				closeDetail()
			}
		}
	}

	/** The row of the page's remembered selection, or null when it is gone (a folded box falls back to its spot). */
	private fun rememberedItem(): XclipsenNebulaList.Item? = when (section) {
		Section.RULES -> workingCopy.spotFarmRules.firstOrNull { it.id == ruleId }?.let { items[it] }
		Section.SPOTS -> workingCopy.spotFarmSpots.firstOrNull { it.id == spotId }?.let { spot ->
			spot.boxes.getOrNull(boxIndex)?.let { items[it] } ?: items[spot]
		}
	}

	private fun refreshItemTexts() {
		val searching = list.query().isNotEmpty()
		val here = LocationTracker.currentIsland.name
		for ((key, item) in items) {
			when (key) {
				is SpotFarmMobRule -> {
					val problem = ruleProblem(key)
					item.title = ruleTitle(key)
					item.subtitle = problem ?: ruleSummary(key)
					item.subtitleError = problem != null
					item.marker = "prio ${key.priority}"
					item.markerColor = XclipsenUiTokens.NEBULA_TEXT_MUTED
					item.check = if (key.enabled) XclipsenNebulaControls.Check.ON else XclipsenNebulaControls.Check.OFF
					item.dimmed = !key.enabled
				}
				is SpotFarmSpot -> {
					item.title = key.name
					item.subtitle = "${key.islandName()}${if (key.island == here) " (here)" else ""} · ${plural(key.boxes.size, "box", "boxes")}"
					item.marker = if (key.active) ACTIVE_MARKER else ""
					item.expanded = if (key.boxes.isEmpty()) null else searching || key.id !in collapsedSpots
					item.keywords = key.island.lowercase(Locale.ROOT)
				}
				is SpotFarmBoxCorners -> {
					val spot = boxOwners[key] ?: continue
					val index = spot.boxes.indexOfFirst { it === key }
					item.depth = 1
					item.title = SpotFarmSpotEditor.boxName(spot, index).replaceFirstChar { it.uppercaseChar() }
					item.subtitle = key.box().describe()
					item.marker = if (index == spot.selectedBox) SELECTED_MARKER else ""
					item.keywords = spot.name.lowercase(Locale.ROOT)
				}
			}
		}
		list.invalidateText()
	}

	/** The caption, the subtitle, the compact layer's title and the notes of the shown form. */
	private fun refreshDerived() {
		val rules = workingCopy.spotFarmRules
		val spots = workingCopy.spotFarmSpots
		captionText = if (section == Section.RULES) "MOB RULES ${rules.size}/${SpotFarmMobRule.MAX_RULES}" else "SPOTS ${spots.size}/${SpotFarmSpot.MAX_SPOTS}"
		lastIsland = LocationTracker.currentIsland
		lastRunning = SpotFarmBot.isRunning
		lastFarmedId = SpotFarmBot.runningSpot()?.id
		setSubtitle("${plural(rules.size, "rule", "rules")} · ${plural(spots.size, "spot", "spots")}${if (lastRunning) " · bot running" else ""}")
		detailTitleText = when {
			view == View.NEW -> if (section == Section.RULES) "New rule" else "New spot"
			else -> list.selected?.title.orEmpty()
		}
		when (val key = list.selected?.key) {
			is SpotFarmMobRule -> {
				val problem = ruleProblem(key)
				ruleNote = problem ?: "Matches: ${ruleSummary(key)}"
				ruleNoteError = problem != null
				typeNote = if (knownType(key.entityTypeId)) null else UNKNOWN_TYPE
				overrideNote = if (key.weaponOverride) OVERRIDE_ON_NOTE else OVERRIDE_OFF_NOTE
			}
			is SpotFarmSpot -> {
				spotSummary = "${key.islandName()} · ${if (key.active) "active" else "not active"} · ${key.boxes.size}/${SpotFarmSpot.MAX_BOXES} boxes"
				farmedNote = if (farmedByBot(key)) FARMED_NOTE else null
				boxHint = boxHintFor(key)
			}
			is SpotFarmBoxCorners -> boxOwners[key]?.let { spot ->
				boxCorners = key.box().describe()
				boxHint = boxHintFor(spot)
			}
		}
		val island = LocationTracker.currentIsland
		islandNoteError = !placeable(island)
		islandNote = if (islandNoteError) "Not on a known SkyBlock island." else "You are on ${WaypointFeature.islandDisplayName(island)}."
	}

	private fun itemFor(key: Any): XclipsenNebulaList.Item = items.getOrPut(key) { XclipsenNebulaList.Item(key) }

	private fun hasEntries(): Boolean = if (section == Section.RULES) workingCopy.spotFarmRules.isNotEmpty() else workingCopy.spotFarmSpots.isNotEmpty()

	private fun canAddRule(): Boolean = workingCopy.spotFarmRules.size < SpotFarmMobRule.MAX_RULES

	private fun farmedByBot(spot: SpotFarmSpot): Boolean = SpotFarmBot.runningSpot()?.id == spot.id

	private fun isActiveAndSelected(spot: SpotFarmSpot): Boolean = spot.active && workingCopy.spotFarmSelectedSpotId == spot.id

	/** The box the spot's freecam button picks: the selected one, or a new one while the spot has none. */
	private fun selectedBoxOf(spot: SpotFarmSpot): Int = if (spot.boxes.isEmpty()) 0 else spot.selectedBox.coerceIn(0, spot.boxes.lastIndex)

	/** Whether a new spot can belong to [island]: a known SkyBlock island, or anything in the dev world. */
	private fun placeable(island: IslandType): Boolean = LocationTracker.isDevOverride || island !in UNPLACEABLE_ISLANDS

	/** The spot shown first: the active spot of the island the player is on, else the spot a start warps to, else the first. */
	private fun initialSpot(): SpotFarmSpot? {
		val spots = workingCopy.spotFarmSpots
		val island = LocationTracker.currentIsland.name
		return spots.firstOrNull { it.active && it.island == island }
			?: spots.firstOrNull { it.id == workingCopy.spotFarmSelectedSpotId }
			?: spots.firstOrNull()
	}

	// endregion

	// region Saving

	/** Runs [change] on the working copy and saves at once; its text, or the edit error, becomes the status. */
	private fun edit(structural: Boolean = true, change: () -> String): Boolean {
		val message = try {
			change()
		} catch (failure: SpotFarmSpotEditor.EditError) {
			setStatus(sentence(failure.message.orEmpty()), error = true)
			return false
		}
		// Rows were added, removed or replaced: rebuild them and select the remembered row again.
		if (structural) refreshList()
		if (persist()) setStatus(sentence(message), error = false)
		changed()
		return true
	}

	/**
	 * Saves when the lists changed: normalized copies of the working copy's rules and spots and its selected spot, written
	 * onto a fresh copy of the live config. False, with the reason in the status, when the file could not be written; the
	 * edits stay here.
	 */
	private fun persist(): Boolean {
		val snapshot = snapshotOf(workingCopy)
		if (snapshot == savedSnapshot) return true
		val candidate = mod.config().copy()
		candidate.spotFarmRules = SpotFarmMobRule.normalize(workingCopy.spotFarmRules)
		candidate.spotFarmSpots = SpotFarmSpot.normalize(workingCopy.spotFarmSpots)
		val selectedId = workingCopy.spotFarmSelectedSpotId.orEmpty()
		candidate.spotFarmSelectedSpotId = selectedId.takeIf { id -> candidate.spotFarmSpots.any { it.id == id } }.orEmpty()
		try {
			mod.saveAndApplyConfig(candidate)
		} catch (exception: IOException) {
			LOGGER.warn("Could not save the Spot Farming editor changes", exception)
			setStatus("Could not save the changes; they stay here. Ctrl+S tries again.", error = true)
			return false
		}
		savedSnapshot = snapshot
		liveSnapshot = snapshotOf(mod.config())
		notifyParentConfigChanged()
		return true
	}

	/** Takes the live lists again (another screen saved them), keeping the selection by id. */
	private fun reloadFromLive() {
		workingCopy = mod.config().copy()
		savedSnapshot = snapshotOf(workingCopy)
		liveSnapshot = savedSnapshot
		refreshList()
		if (list.selected == null) panel.setForm(viewForm())
		changed()
	}

	private fun snapshotOf(config: BridgeConfig): String =
		"${GSON.toJson(config.spotFarmRules)}|${GSON.toJson(config.spotFarmSpots)}|${config.spotFarmSelectedSpotId}"

	// endregion

	// region Texts

	private fun ruleTitle(rule: SpotFarmMobRule): String = rule.label.ifBlank { DEFAULT_RULE_LABEL }

	/** Why [rule] cannot match any mob, or null. */
	private fun ruleProblem(rule: SpotFarmMobRule): String? = when {
		!rule.hasFilter() -> "No filter yet: this rule matches nothing"
		rule.armorFilter() == SpotFarmArmor.ITEM_ID && rule.armorItemFilter.isBlank() -> "No armor item ID part yet: matches nothing"
		!knownType(rule.entityTypeId) -> UNKNOWN_TYPE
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

	/** Whether [raw] is blank (any mob) or names a registered entity type; cached, as rows and notes ask on every edit. */
	private fun knownType(raw: String): Boolean {
		val id = EspRule.normalizeRegistryText(EspRule.cleanText(raw, SpotFarmMobRule.MAX_FILTER_LENGTH))
		if (id.isEmpty()) return true
		return knownTypes.getOrPut(id) {
			if (knownTypes.size >= MAX_CACHED_TYPES) knownTypes.clear()
			Identifier.tryParse(id)?.let(BuiltInRegistries.ENTITY_TYPE::containsKey) == true
		}
	}

	/** Where the corners of [spot]'s boxes can be set, kept to one line. */
	private fun boxHintFor(spot: SpotFarmSpot): String = when {
		!SpotFarmSpotEditor.onSpotIsland(spot) -> "Go to ${spot.islandName()} to add boxes or pick them in freecam."
		!spot.active -> "Set it active to edit its boxes with pos1 and pos2."
		else -> "/xclipsen spotfarm pos1 and pos2 set the selected box."
	}

	private fun spotNameError(spot: SpotFarmSpot, raw: String): String? {
		val name = EspRule.cleanText(raw, SpotFarmSpot.MAX_NAME_LENGTH)
		val other = SpotFarmSpot.named(workingCopy.spotFarmSpots, name)
		return when {
			name.isBlank() -> "Enter a spot name."
			other != null && other !== spot -> "A spot named $name exists already."
			else -> null
		}
	}

	private fun matchModeLabel(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "Contains"
		EspNameMatchMode.EXACT -> "Exact"
		EspNameMatchMode.STARTS_WITH -> "Starts with"
	}

	private fun sentence(text: String): String {
		val capitalized = text.replaceFirstChar { it.uppercase(Locale.ROOT) }
		return if (capitalized.endsWith(".")) capitalized else "$capitalized."
	}

	private fun plural(count: Int, one: String, many: String): String = if (count == 1) "1 $one" else "$count $many"

	// endregion

	private companion object {
		const val STATE_CHECK_TICKS = 20
		const val MAX_CACHED_TYPES = 64
		const val MAX_ARMOR_PIECES = 4
		const val HOTBAR_SLOTS = 9
		const val DEFAULT_RULE_LABEL = "Mob"
		const val ACTIVE_MARKER = "ACTIVE"
		const val SELECTED_MARKER = "SELECTED"
		const val UNKNOWN_TYPE = "Unknown entity type: matches nothing"
		const val PRIORITY_NOTE = "The higher priority wins over distance."
		const val OVERRIDE_ON_NOTE = "This mob gets its own hotbar slot and click."
		const val OVERRIDE_OFF_NOTE = "Off: the global weapon slot and click apply."
		const val FARMED_NOTE = "The bot farms this spot: stop it to delete it."
		const val NEW_SPOT_NOTE = "A new spot belongs to the island you stand on."
		const val NO_IMPORT_NOTE = "No Name, Mob or Hypixel Mob rule with a filter."
		val GROUP_OPTIONS: List<EspHypixelMobGroup?> = listOf<EspHypixelMobGroup?>(null) + EspHypixelMobGroup.entries
		val UNPLACEABLE_ISLANDS = setOf(IslandType.NONE, IslandType.UNKNOWN, IslandType.ANY)
		val GSON = Gson()
		val LOGGER: Logger = LoggerFactory.getLogger("xclipsen_mod/spotfarm")
	}
}
