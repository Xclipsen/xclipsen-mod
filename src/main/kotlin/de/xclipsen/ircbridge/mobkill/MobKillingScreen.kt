package de.xclipsen.ircbridge.mobkill

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.EspNameMatchMode
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenIcon
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaControls
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.IdentityHashMap
import java.util.Locale

/**
 * The list of mobs Mob Killing goes for, on the Nebula sub-screen base: each with a checkbox, and the form of the selected one. New
 * shows the add view: a field for a name, the mobs around the player (looked up when the view opens, and by its button) and the
 * templates. It edits the screen's working copy; adding and deleting save at once, edits of an entry on Ctrl+S or when the screen goes.
 * Purely local: no packets.
 */
internal class MobKillingScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.MOB_KILLING, "Mob List", "Search (Ctrl+F)") {
	private val items = IdentityHashMap<MobKillingRule, XclipsenNebulaList.Item>()
	private val knownTypes = HashMap<String, Boolean>()
	private val scanner = MobScanner()
	private var adding = false
	private var selectedId: String? = null
	private var nameDraft = ""
	private var suggestions: List<MobSuggestion> = emptyList()
	private var savedSnapshot = snapshot()
	/** A template with the Revenant slayer was added: saved with the list. */
	private var turnsSlayerOn = false

	// Derived texts, refreshed on every change (never per frame).
	private var captionText = ""
	private var ruleNote = ""
	private var ruleNoteError = false

	private val rules: MutableList<MobKillingRule> get() = workingCopy.mobKillingRules
	private val selected: MobKillingRule? get() = list.selected?.key as? MobKillingRule

	private val deleteAction = FooterAction(
		"Delete",
		XclipsenIcon.TRASH,
		XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
		tooltip = "Delete the selected mob from the list.",
		confirmLabel = "Confirm",
		confirmPrompt = { "Press Confirm to delete ${selected?.label() ?: "it"}." },
		enabled = { !adding && selected != null },
		action = ::deleteSelected,
	)

	init {
		selectedId = rules.firstOrNull()?.id
		refreshList()
		if (rules.isEmpty()) showAdd(true) else refreshTexts()
	}

	// ── Base hooks ────────────────────────────────────────────────────

	override fun init() {
		super.init()
		// The compact layout is only known from here on.
		if (adding) openDetail()
	}

	override fun footerActions(): List<FooterAction> = listOf(
		deleteAction,
		FooterAction(
			"New",
			XclipsenIcon.PLUS,
			tooltip = "Add a mob: by its name, from the ones around you, or a template.",
			selected = { adding },
			action = { showAdd(!adding || rules.isEmpty()) },
		),
		FooterAction("Done", style = XclipsenNebulaChrome.ButtonStyle.PRIMARY, tooltip = "Edits save when you close; Ctrl+S saves right away.", action = ::onClose),
	)

	override fun listCaption(): String = captionText

	override fun emptyListText(): String = "No mobs yet"

	override fun emptyDetailText(): String = "Press New to add a mob."

	override fun detailTitle(): String = if (adding) "New mob" else selected?.label().orEmpty()

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		(item?.key as? MobKillingRule)?.let {
			selectedId = it.id
			adding = false
		}
		panel.setForm(viewForm())
		refreshTexts()
	}

	override fun onListCheck(item: XclipsenNebulaList.Item) {
		val rule = item.key as? MobKillingRule ?: return
		rule.enabled = !rule.enabled
		refreshTexts()
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		val rule = item.key as? MobKillingRule ?: return
		openContextMenu(
			mouseX, mouseY,
			listOf(
				XclipsenContextMenu.Action("Enabled", checked = rule.enabled) { onListCheck(item) },
				XclipsenContextMenu.Separator,
				XclipsenContextMenu.Action("Delete", danger = true) { pressFooterAction(deleteAction) },
			),
		)
	}

	override fun onListSearchChanged() = refreshList()

	override fun onFormValueChanged() = refreshTexts()

	override fun onDetailClosed() {
		if (adding && rules.isNotEmpty()) showAdd(false)
	}

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() == InputConstants.KEY_S && input.hasControlDown()) {
			if (persist()) setStatus("Saved.", error = false)
			return true
		}
		// Escape leaves the add view first (the compact layer does that when it closes).
		if (input.key() == InputConstants.KEY_ESCAPE && adding && rules.isNotEmpty() && !isCompact() && list.searchField?.isFocused != true) {
			showAdd(false)
			return true
		}
		return false
	}

	override fun save(closing: Boolean): Boolean = persist()

	// ── Forms ─────────────────────────────────────────────────────────

	private fun viewForm(): SettingsForm? = if (adding) addForm() else selected?.let(::ruleForm)

	private fun ruleForm(rule: MobKillingRule): SettingsForm = settingsForm {
		group("Mob") {
			text(
				"Name",
				{ rule.name },
				{ _, value -> rule.name = EspRule.cleanText(value, MobKillingRule.MAX_TEXT_LENGTH) },
				placeholder = "e.g. Thrall",
				maxLength = MobKillingRule.MAX_TEXT_LENGTH,
				description = "The name above the mob, without its level and health. Empty takes any name.",
			)
			note({ ruleNote }, { ruleNoteError })
			dropdown(
				"Name Match",
				EspNameMatchMode.entries,
				::matchLabel,
				{ rule.matchMode() },
				{ _, value -> rule.nameMatchMode = value },
				description = "How the name must fit; upper and lower case count the same.",
			)
			intSlider(
				"Priority", MobKillingRule.MIN_PRIORITY, MobKillingRule.MAX_PRIORITY, 1,
				{ rule.priority }, { _, value -> rule.priority = value },
				description = "The highest is killed first, even when another mob is nearer. Mobs that attack you always come first.",
			)
			intSlider(
				"Weapon", 0, HOTBAR_SLOTS, 1,
				{ rule.weaponSlot }, { _, value -> rule.weaponSlot = value },
				{ if (it == 0) "Module's" else "Slot $it" },
				description = "The hotbar slot of the weapon for this mob.",
			)
		}
		group("More Filters") {
			text(
				"Type",
				{ rule.entityTypeId },
				{ _, value -> rule.entityTypeId = EspRule.cleanText(value, MobKillingRule.MAX_TEXT_LENGTH) },
				placeholder = "e.g. zombie",
				maxLength = MobKillingRule.MAX_TEXT_LENGTH,
				description = "The Minecraft mob, for mobs that carry no name. Empty takes any.",
			)
			dropdown(
				"Armor",
				MobArmor.entries,
				MobArmor::label,
				{ rule.armorFilter() },
				{ _, value -> rule.armor = value },
				description = "What the mob must wear.",
			)
			text(
				"Armor Item ID",
				{ rule.armorItemFilter },
				{ _, value -> rule.armorItemFilter = EspRule.cleanText(value, MobKillingRule.MAX_TEXT_LENGTH) },
				placeholder = "e.g. golden_helmet",
				maxLength = MobKillingRule.MAX_TEXT_LENGTH,
				description = "A part of the item id of its armor.",
				visibleWhen = { rule.armorFilter() == MobArmor.ITEM_ID },
			)
		}
	}

	private fun addForm(): SettingsForm = settingsForm {
		group("New mob") {
			text(
				"Name",
				{ nameDraft },
				{ _, value -> nameDraft = value },
				placeholder = "e.g. Thrall",
				maxLength = MobKillingRule.MAX_TEXT_LENGTH,
				description = "The name above the mob, without its level and health.",
				onSubmit = { addNamed() },
			)
			button("Add", description = "Add the mob with this name.", enabledWhen = { nameDraft.isNotBlank() && hasRoom() }) { addNamed() }
			caption("Around you")
			if (suggestions.isEmpty()) note({ "No mobs around you." })
			for (suggestion in suggestions) {
				button(
					"${suggestion.label} · ${suggestion.count}x, ${suggestion.distance.toInt()} blocks",
					description = "Add this mob to the list.",
					enabledWhen = { hasRoom() && rules.none(suggestion.rule::sameMobs) },
				) { add(suggestion.rule.copy()) }
			}
			button("Refresh This List", description = "Look for the mobs around you once more.") {
				lookAround()
				panel.setForm(viewForm())
			}
			caption("Templates")
			for (template in MobTemplate.entries) {
				button(template.label, description = "Adds the mobs of this template that the list lacks" + if (template.withSlayer) ", and turns the Revenant Slayer on." else ".", enabledWhen = { hasRoom() }) { addTemplate(template) }
			}
		}
	}

	// ── Edits ─────────────────────────────────────────────────────────

	private fun showAdd(show: Boolean) {
		adding = show
		if (show) lookAround()
		panel.setForm(viewForm())
		if (show) openDetail()
		refreshTexts()
	}

	private fun lookAround() {
		val level = minecraft.level
		val player = minecraft.player
		suggestions = if (level == null || player == null) {
			emptyList()
		} else {
			scanner.scan(level, player, emptyList())
			MobSuggestion.of(scanner.mobs.map { it.facts to it.entity.distanceTo(player).toDouble() })
		}
	}

	private fun hasRoom(): Boolean = rules.size < MobKillingRule.MAX_RULES

	private fun addNamed() {
		val name = EspRule.cleanText(nameDraft, MobKillingRule.MAX_TEXT_LENGTH)
		if (name.isBlank()) return
		if (add(MobKillingRule.named(name))) nameDraft = ""
	}

	/** Adds [rule] and shows it. */
	private fun add(rule: MobKillingRule): Boolean {
		val problem = when {
			!hasRoom() -> "The list is full: at most ${MobKillingRule.MAX_RULES} mobs."
			rules.any(rule::sameMobs) -> "${rule.label()} is in the list already."
			else -> null
		}
		if (problem != null) {
			setStatus(problem, error = true)
			return false
		}
		rules += rule
		added(rule, "Added ${rule.label()}.")
		return true
	}

	private fun addTemplate(template: MobTemplate) {
		val count = template.addTo(rules)
		turnsSlayerOn = template.withSlayer && !mod.config().mobKillingSlayerEnabled
		if (count == 0 && !turnsSlayerOn) return setStatus("The list has all of ${template.label} already.", error = false)
		added(rules.last(), listOfNotNull("Added $count of ${template.label}.".takeIf { count > 0 }, "The Revenant Slayer is on: see the module's Slayer tab.".takeIf { turnsSlayerOn }).joinToString(" "))
	}

	private fun added(rule: MobKillingRule, message: String) {
		adding = false
		selectedId = rule.id
		refreshList()
		panel.setForm(viewForm())
		list.ensureSelectedVisible()
		if (persist()) setStatus(message, error = false)
	}

	private fun deleteSelected() {
		val rule = selected ?: return
		val index = rules.indexOf(rule)
		rules.removeAll { it === rule }
		selectedId = (rules.getOrNull(index) ?: rules.lastOrNull())?.id
		refreshList()
		if (rules.isEmpty()) showAdd(true)
		if (persist()) setStatus("Deleted ${rule.label()}.", error = false)
	}

	// ── Rows and texts ────────────────────────────────────────────────

	private fun refreshList() {
		items.keys.retainAll { key -> rules.any { it === key } }
		refreshTexts()
		list.setItems(rules.map { items.getValue(it) })
		val wanted = rules.firstOrNull { it.id == selectedId }?.let(items::get)
		if (wanted != null && list.selected !== wanted) {
			val wasAdding = adding
			selectItem(wanted, open = false)
			adding = wasAdding
		}
		if (rules.isEmpty()) onListSelect(null)
	}

	private fun refreshTexts() {
		for (rule in rules) {
			val item = items.getOrPut(rule) { XclipsenNebulaList.Item(rule) }
			val problem = problemOf(rule)
			item.title = rule.label()
			item.subtitle = problem ?: summaryOf(rule)
			item.subtitleError = problem != null
			item.marker = "prio ${rule.priority}"
			item.markerColor = XclipsenUiTokens.NEBULA_TEXT_MUTED
			item.check = if (rule.enabled) XclipsenNebulaControls.Check.ON else XclipsenNebulaControls.Check.OFF
			item.dimmed = !rule.enabled
		}
		list.invalidateText()
		captionText = "MOBS ${rules.size}/${MobKillingRule.MAX_RULES}"
		setSubtitle("${rules.count { it.enabled }} of ${rules.size} on${if (MobKillingBot.isRunning) " · changes count from the next start" else ""}")
		val rule = selected
		val problem = rule?.let(::problemOf)
		ruleNote = problem ?: rule?.let { "Fits: ${summaryOf(it)}" }.orEmpty()
		ruleNoteError = problem != null
	}

	/** Why [rule] fits no mob, or null. */
	private fun problemOf(rule: MobKillingRule): String? = when {
		!rule.hasFilter() -> "Names no mob yet: give it a name or a type"
		rule.armorFilter() == MobArmor.ITEM_ID && rule.armorItemFilter.isBlank() -> "Needs a part of the armor's item id"
		!isKnownType(rule.entityTypeId) -> "Unknown type: fits no mob"
		else -> null
	}

	private fun summaryOf(rule: MobKillingRule): String = buildList {
		if (rule.name.isNotBlank()) add("name ${matchVerb(rule.matchMode())} \"${rule.name}\"")
		if (rule.entityTypeId.isNotBlank()) add(rule.entityTypeId.removePrefix("minecraft:"))
		when (val armor = rule.armorFilter()) {
			MobArmor.ANY -> Unit
			MobArmor.NONE -> add("no armor")
			MobArmor.ITEM_ID -> add("armor \"${rule.armorItemFilter}\"")
			else -> add("${armor.label.lowercase(Locale.ROOT)} armor")
		}
		if (rule.weaponSlot > 0) add("slot ${rule.weaponSlot}")
	}.joinToString(" · ")

	private fun matchVerb(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "contains"
		EspNameMatchMode.EXACT -> "is"
		EspNameMatchMode.STARTS_WITH -> "starts with"
	}

	private fun matchLabel(mode: EspNameMatchMode): String = when (mode) {
		EspNameMatchMode.CONTAINS -> "Contains"
		EspNameMatchMode.EXACT -> "Exact"
		EspNameMatchMode.STARTS_WITH -> "Starts with"
	}

	private fun isKnownType(raw: String): Boolean {
		val id = EspRule.normalizeRegistryText(raw)
		return id.isEmpty() || knownTypes.getOrPut(id) { Identifier.tryParse(id)?.let(BuiltInRegistries.ENTITY_TYPE::containsKey) == true }
	}

	// ── Saving ────────────────────────────────────────────────────────

	private fun snapshot(): String = GSON.toJson(rules)

	/** Writes cleaned copies of the list onto the live config; false, with the reason in the status, when that failed. */
	private fun persist(): Boolean {
		val snapshot = snapshot()
		if (snapshot == savedSnapshot && !turnsSlayerOn) return true
		val candidate = mod.config().copy()
		candidate.mobKillingRules = MobKillingRule.normalize(rules)
		if (turnsSlayerOn) candidate.mobKillingSlayerEnabled = true
		try {
			mod.saveAndApplyConfig(candidate)
		} catch (exception: IOException) {
			LOGGER.warn("Could not save the mob list", exception)
			setStatus("Could not save the list; the changes stay here. Ctrl+S tries again.", error = true)
			return false
		}
		savedSnapshot = snapshot
		turnsSlayerOn = false
		notifyParentConfigChanged()
		return true
	}

	private companion object {
		const val HOTBAR_SLOTS = 9
		val GSON = Gson()
		val LOGGER = LoggerFactory.getLogger("xclipsen_mod/mobkilling")
	}
}
