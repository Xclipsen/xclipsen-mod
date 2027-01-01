package de.xclipsen.ircbridge.effects

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.EditSteps
import de.xclipsen.ircbridge.ProfilesFeature
import de.xclipsen.ircbridge.UndoHistory
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenIcon
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenMenuTab
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.settings.ChipAction
import de.xclipsen.ircbridge.settings.SettingGroupBuilder
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.SettingsFormBuilder
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.UUID

/** What an [EffectLevelsScreen] lists: the ids, how they are grouped and what they are called. */
internal interface EffectIndex {
	/** The plural for texts, e.g. "sounds". */
	val noun: String

	/** The label of an entry's slider, e.g. "Volume". */
	val levelLabel: String

	/** Every known id; read once per screen. */
	fun ids(): Collection<String>

	fun groupOf(id: String): String

	fun groupTitle(group: String): String

	/** What the group's row says before the number of its entries, e.g. "Entity"; null for nothing. */
	fun groupKind(group: String): String? = null

	/** The name inside its group. */
	fun title(id: String): String

	/** The name on its own, with its group. */
	fun fullTitle(id: String): String

	/** The second line of an entry's row. */
	fun detail(id: String): String = id.removePrefix("minecraft:")
}

/**
 * The editor for one kind of effect levels. The list shows every group with its entries, what the player just noticed
 * (Recent) or what has a level of its own (Changed); the footer switches between the three. The detail pane has the
 * entry's slider and its group's below it, so a whole group is one drag away from any of its entries.
 *
 * The levels edited are Default or a named set ([EffectSet]), picked in the list's Sets view behind the footer's first
 * button; the screen opens on the ones that apply right now. In a set, a slider shows Default's level until it is moved.
 *
 * Edits go into a working copy of the levels, which is saved shortly after each and can be undone ([EditSteps]); sounds
 * and particles share the steps. Subclasses call [start] once they are initialised.
 */
abstract class EffectLevelsScreen internal constructor(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
	section: ConfigSection,
	private val index: EffectIndex,
) : XclipsenNebulaSubScreen(parent, mod, section, section.label, "Search ${index.noun} (Ctrl+F)", menuTab = XclipsenMenuTab.EFFECTS) {
	protected enum class View { ALL, RECENT, CHANGED, SETS }

	private data class GroupKey(val group: String)

	private data class EntryKey(val id: String)

	/** A row of the Sets view; a blank id is Default. */
	private data class SetKey(val id: String)

	/** The working copies: Default, the named sets, and which of them is edited (null: Default). */
	internal var defaults = mod.config().effectLevels.copy()
		private set
	private var sets = mod.config().effectSets.map(EffectSet::copy).toMutableList()
	private var edited: EffectSet? = EffectSets.active(mod.config())?.let { active -> sets.firstOrNull { it.id == active.id } }
	private val profiles = mod.config().activityProfiles.map { it.id to it.name }
	/** The id of the set each profile uses, by the profile's id; profiles with Default are left out. */
	private var setOfProfile = mod.config().activityProfiles.filter { it.effectSetId.isNotEmpty() }.associateTo(HashMap()) { it.id to it.effectSetId }
	private val steps = EditSteps(::snapshot, lastHistory) { persist() }.also { lastHistory = it.history }
	private var savedSnapshot = snapshot()

	/** The levels being edited. */
	internal val levels: EffectLevels get() = edited?.levels ?: defaults
	internal val editsSet: Boolean get() = edited != null

	/** The names of the profiles that use the set, or null. */
	private fun usersOf(setId: String): String? = profiles.filter { setOfProfile[it.first] == setId }.joinToString { it.second }.ifEmpty { null }

	/** Entry ids per group, both sorted by title. */
	private var groups: Map<String, List<String>> = emptyMap()
	private val expanded = HashSet<String>()
	private val items = HashMap<Any, XclipsenNebulaList.Item>()
	private var view = View.ALL

	// Derived values, refreshed on every change (never per frame).
	private var otherChanged: Set<String> = emptySet()
	private var caption = ""
	private var levelNote: String? = null
	private var groupNote: String? = null
	private var nameSetting: TextSetting? = null
	private val setsAction = FooterAction(
		"",
		tooltip = "Default and your named sets. A profile can choose a set, so it applies while you play that activity.",
		selected = { view == View.SETS },
		action = { showView(if (view == View.SETS) View.ALL else View.SETS) },
	)

	// region Subclass hooks

	/** The part of [levels] this screen edits; called before the subclass is initialised. */
	internal abstract fun mapOf(levels: EffectLevels): LevelMap

	/** The ids the player noticed last, latest first, with the row's second line; read when Recent opens. */
	internal abstract fun recent(): List<Pair<String, String>>

	/** Ids with a level besides [map], e.g. a pitch range. */
	internal open fun otherChangedIds(): List<String> = emptyList()

	/** What the entry's row says before its id, e.g. "1 pitch range"; null for nothing. */
	internal open fun entryRemark(id: String): String? = null

	/** Clears every level this screen edits. */
	internal open fun clearLevels() {
		map().entries.clear()
		map().groups.clear()
	}

	/** Clears what belongs to one entry besides its level in [map]. */
	internal open fun clearOther(id: String) {}

	/** Buttons for the entry, before Mute and Reset, e.g. Play. */
	internal open fun entryActions(id: String): List<ChipAction> = emptyList()

	/** More groups of rows for the entry, below its level. */
	internal open fun SettingsFormBuilder.entryDetails(id: String) {}

	/** Refreshes the texts the subclass's rows show. */
	internal open fun refreshEntryTexts(id: String?) {}

	/** A double-click on an entry. */
	internal open fun activateEntry(id: String) {}

	/** Extra menu actions of an entry, above Reset. */
	internal open fun entryMenu(id: String): List<XclipsenContextMenu.Entry> = emptyList()

	// endregion

	/** Fills the list; [recentFirst] opens Recent when there is something in it. */
	protected fun start(recentFirst: Boolean) {
		val recent = recent()
		val known = index.ids() + map().entries.keys + otherChangedIds() + recent.map { it.first }
		groups = known.toSet()
			.groupBy(index::groupOf)
			.toList()
			.sortedWith(compareBy({ index.groupTitle(it.first) }, { it.first }))
			.associate { (group, ids) -> group to ids.sortedBy(index::title) }
		refreshSetLabel()
		showView(if (recentFirst && recent.isNotEmpty()) View.RECENT else View.ALL)
	}

	// region Levels

	/** What applies, for [LevelRules]: the edited levels, below a set Default's. */
	private var maps: List<LevelMap> = layers()

	private fun layers(): List<LevelMap> = listOfNotNull(edited?.levels, defaults).map(::mapOf)

	internal fun map(): LevelMap = maps.first()

	/** Whether the edited levels say anything about the entry, themselves or through its group. */
	internal fun hasLevel(id: String): Boolean = hasOwn(id) || index.groupOf(id) in map().groups

	internal fun entryPercent(id: String, group: String = index.groupOf(id)): Int = LevelRules.entry(maps, id, group)

	private fun groupPercent(group: String): Int = LevelRules.group(maps, group)

	private fun setEntry(id: String, percent: Int) = LevelRules.setEntry(maps, id, index.groupOf(id), percent)

	private fun setGroup(group: String, percent: Int) = LevelRules.setGroup(maps, group, percent)

	private fun hasOwn(id: String): Boolean = id in map().entries

	private fun isChanged(id: String): Boolean = hasOwn(id) || id in otherChanged

	// endregion

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Undo",
			tooltip = "Take back the last change (Ctrl+Z). Ctrl+Y brings it back.",
			enabled = { steps.canUndo },
			action = { onUndo(redo = false) },
		),
		FooterAction(
			"Reset all",
			style = XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Remove every level of these ${index.noun}: in Default they go back to 100%, in a set to Default. Ctrl+Z brings them back.",
			visible = { view != View.SETS },
			enabled = { !map().isEmpty() || otherChanged.isNotEmpty() },
			action = {
				edit { clearLevels() }
				if (view == View.CHANGED) showView(View.CHANGED)
				setStatus("All ${index.noun} are back at ${resetTarget()}. Ctrl+Z undoes it.", error = false)
			},
		),
		setsAction,
		FooterAction(
			"Recent",
			tooltip = "Only the ${index.noun} you just noticed, the latest first.",
			selected = { view == View.RECENT },
			action = { showView(if (view == View.RECENT) View.ALL else View.RECENT) },
		),
		FooterAction(
			"Changed",
			tooltip = "Only the ${index.noun} and groups with a level of their own.",
			selected = { view == View.CHANGED },
			action = { showView(if (view == View.CHANGED) View.ALL else View.CHANGED) },
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Changes apply on their own. Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	private fun resetTarget(): String = if (editsSet) EffectSets.DEFAULT_NAME else "100%"

	override fun listCaption(): String = caption

	override fun emptyListText(): String = when (view) {
		View.ALL -> "No ${index.noun} found"
		View.RECENT -> "Nothing noticed yet"
		View.CHANGED -> "Nothing changed yet"
		View.SETS -> "No sets found"
	}

	override fun emptyDetailText(): String = "Select an entry on the left."

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		(item?.key as? SetKey)?.let { key -> editSet(sets.firstOrNull { it.id == key.id }) }
		panel.setForm(formOf(item?.key))
		refreshNotes()
	}

	override fun onListActivate(item: XclipsenNebulaList.Item) {
		when (val key = item.key) {
			is GroupKey -> onListExpand(item)
			is EntryKey -> activateEntry(key.id)
			is SetKey -> showView(View.ALL)
		}
	}

	override fun onListExpand(item: XclipsenNebulaList.Item) {
		val group = (item.key as? GroupKey)?.group ?: return
		if (item.expanded == null) return
		if (!expanded.remove(group)) expanded += group
		refreshList()
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		val entries = ArrayList<XclipsenContextMenu.Entry>()
		when (val key = item.key) {
			is GroupKey -> {
				entries += XclipsenContextMenu.Action("Mute", enabled = map().groups[key.group] != 0) { edit { setGroup(key.group, 0) } }
				entries += XclipsenContextMenu.Action("Reset", enabled = key.group in map().groups) { edit { map().groups.remove(key.group) } }
				if (item.expanded != null) {
					entries += XclipsenContextMenu.Action(if (item.expanded == true) "Collapse" else "Expand") { onListExpand(item) }
				}
			}
			is EntryKey -> {
				entries += entryMenu(key.id)
				entries += XclipsenContextMenu.Action("Mute", enabled = entryPercent(key.id) != 0) { edit { setEntry(key.id, 0) } }
				entries += XclipsenContextMenu.Action("Reset", enabled = isChanged(key.id)) { edit { resetEntry(key.id) } }
			}
			else -> return
		}
		openContextMenu(mouseX, mouseY, entries)
	}

	override fun onListSearchChanged() {
		// What the search found stays selected in the full list.
		if (view == View.ALL && list.query().isEmpty()) (list.selected?.key as? EntryKey)?.let { expanded += index.groupOf(it.id) }
		refreshList()
	}

	override fun onFormValueChanged() = changed(EditSteps.LONG_DELAY_TICKS)

	override fun tick() {
		super.tick()
		steps.tick()
	}

	override fun onUndo(redo: Boolean): Boolean {
		val state = steps.step(redo)
		if (state == null) {
			setStatus(if (redo) "Nothing to redo." else "Nothing to undo.", error = false)
			return true
		}
		restore(state)
		persist()
		setStatus(if (redo) "Redone." else "Undone. Ctrl+Y brings it back.", error = false)
		return true
	}

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() != InputConstants.KEY_S || !input.hasControlDown()) return false
		clearStatus()
		if (save(closing = false)) setStatus("Saved.", error = false)
		return true
	}

	override fun save(closing: Boolean): Boolean {
		steps.record()
		return persist()
	}

	// endregion

	// region Form

	private fun formOf(key: Any?): SettingsForm? = when (key) {
		is GroupKey -> settingsForm {
			group {
				groupSlider(key.group)
				note({ groupNote })
				actions(
					ChipAction({ "Mute" }, isEnabled = { groupPercent(key.group) != 0 }) { edit { setGroup(key.group, 0) } },
					ChipAction({ "Reset" }, isEnabled = { key.group in map().groups }) { edit { map().groups.remove(key.group) } },
					description = "Mute sets the group to 0%, Reset back to ${resetTarget()}.",
				)
			}
		}
		is EntryKey -> settingsForm {
			val group = index.groupOf(key.id)
			group {
				intSlider(
					index.levelLabel, 0, EffectLevels.MAX, EffectLevels.STEP,
					{ entryPercent(key.id, group) }, { _, value -> setEntry(key.id, value) },
					::percentText,
				)
				note({ levelNote })
				groupSlider(group)
				actions(
					*entryActions(key.id).toTypedArray(),
					ChipAction({ "Mute" }, isEnabled = { entryPercent(key.id, group) != 0 }) { edit { setEntry(key.id, 0) } },
					ChipAction({ "Reset" }, isEnabled = { isChanged(key.id) }) { edit { resetEntry(key.id) } },
					description = "Mute sets this entry to 0%. Reset removes everything set for it, so it follows its group.",
				)
			}
			entryDetails(key.id)
		}
		is SetKey -> setForm()
		else -> null
	}

	/** The form of the edited set, or of Default. */
	private fun setForm(): SettingsForm = settingsForm {
		val set = edited
		group {
			if (set == null) {
				paragraph { "What applies without a set, and for everything a set leaves alone." }
			} else {
				nameSetting = text(
					"Name",
					{ set.name },
					{ _, value -> set.name = ProfilesFeature.normalizeProfileName(value) },
					placeholder = "Set name",
					maxLength = ProfilesFeature.MAX_PROFILE_NAME_LENGTH * 2,
				)
				chipList(
					"Profiles",
					{ profiles },
					{ it.second },
					{ _, profile -> setOfProfile[profile.first] == set.id },
					{ _, profile, on -> if (on) setOfProfile[profile.first] = set.id else setOfProfile.remove(profile.first, set.id) },
					noneLabel = "None",
					searchHint = "Search profiles...",
					entryNote = { profile -> sets.firstOrNull { it.id != set.id && it.id == setOfProfile[profile.first] }?.name },
					description = "The set applies while one of these profiles is active.",
				)
			}
			actions(
				ChipAction({ "Edit its ${index.noun}" }) {
					closeDetail()
					showView(View.ALL)
				},
				ChipAction({ "New set" }, adds = true, isEnabled = { sets.size < EffectSets.MAX_SETS }, run = ::createSet),
				*listOfNotNull(set?.let { ChipAction({ "Delete" }, danger = true) { deleteSet(it) } }).toTypedArray(),
				description = "A new set starts empty: everything follows Default until you move a slider. Ctrl+Z brings a deleted one back.",
			)
		}
	}

	private fun SettingGroupBuilder.groupSlider(group: String) = intSlider(
		"All ${index.groupTitle(group)} ${index.noun}", 0, EffectLevels.MAX, EffectLevels.STEP,
		{ groupPercent(group) }, { _, value -> setGroup(group, value) },
		::percentText,
		description = "Applies to every entry of the group without a level of its own.",
	)

	/** Builds the form of the selection again (its rows changed), keeping the scroll position. */
	internal fun rebuildForm() {
		panel.setForm(formOf(list.selected?.key), keepState = true)
	}

	/** Runs [change], then shows the form and the list with the new levels. */
	internal fun edit(change: () -> Unit) {
		change()
		rebuildForm()
		changed(1)
	}

	private fun resetEntry(id: String) {
		map().entries.remove(id)
		clearOther(id)
	}

	// endregion

	// region Sets

	/** Edits [set] from now on, or Default. */
	private fun editSet(set: EffectSet?) {
		if (set === edited) return
		edited = set
		maps = layers()
		otherChanged = otherChangedIds().toSet()
		refreshSetLabel()
	}

	private fun refreshSetLabel() {
		val name = edited?.name?.ifBlank { UNNAMED } ?: EffectSets.DEFAULT_NAME
		setsAction.label = "Set: ${if (name.length > SET_LABEL_LENGTH) name.take(SET_LABEL_LENGTH - 1).trimEnd() + "..." else name}"
	}

	private fun createSet() {
		val set = EffectSet().also {
			it.id = UUID.randomUUID().toString()
			it.name = EffectSets.freeName("Set ${sets.size + 1}", sets)
		}
		sets += set
		steps.changed()
		refreshList()
		selectItem(itemFor(SetKey(set.id)))
		nameSetting?.let(panel::focusTextLater)
		setStatus("Created ${set.name}. Type a name, then add the profiles it is for.", error = false)
	}

	private fun deleteSet(set: EffectSet) {
		sets.remove(set)
		setOfProfile.values.removeIf { it == set.id }
		steps.changed()
		editSet(null)
		refreshList()
		selectItem(itemFor(SetKey("")), open = false)
		setStatus("Deleted ${set.name.ifBlank { UNNAMED }}. Ctrl+Z brings it back.", error = false)
	}

	// endregion

	// region List

	private fun showView(next: View) {
		clearStatus()
		// A search for a sound or particle would hide the sets, and the other way round.
		val clearSearch = (next == View.SETS) != (view == View.SETS)
		view = next
		if (clearSearch) list.searchField?.value = ""
		refreshList()
		if (next == View.SETS) selectItem(itemFor(SetKey(edited?.id.orEmpty())), open = false)
		if (list.selected == null) selectItem(list.firstVisible(), open = false)
	}

	private fun refreshList() {
		val previous = list.selected
		otherChanged = otherChangedIds().toSet()
		val rows = ArrayList<XclipsenNebulaList.Item>()
		when (view) {
			View.ALL -> {
				val searching = list.query().isNotEmpty()
				for ((group, ids) in groups) {
					rows += itemFor(GroupKey(group)).also { it.expanded = searching || group in expanded }
					if (searching || group in expanded) ids.mapTo(rows) { id -> itemFor(EntryKey(id)).also { it.depth = 1 } }
				}
			}
			View.RECENT -> for ((id, detail) in recent()) {
				rows += itemFor(EntryKey(id)).also {
					it.depth = 0
					it.subtitle = detail
				}
			}
			View.CHANGED -> {
				map().groups.keys.sortedBy(index::groupTitle).mapTo(rows) { group -> itemFor(GroupKey(group)).also { it.expanded = null } }
				(map().entries.keys + otherChanged).sortedBy(index::fullTitle).mapTo(rows) { id -> itemFor(EntryKey(id)).also { it.depth = 0 } }
			}
			View.SETS -> {
				rows += itemFor(SetKey(""))
				sets.mapTo(rows) { itemFor(SetKey(it.id)) }
			}
		}
		rows.forEach(::describe)
		list.setItems(rows)
		if (previous != null && list.selected == null && view != View.SETS) {
			// Its group was collapsed, or the view does not have it: the detail pane must not keep its form.
			val group = (previous.key as? EntryKey)?.let { items[GroupKey(index.groupOf(it.id))] }?.takeIf { it in rows }
			(group ?: list.firstVisible())?.let { selectItem(it, open = false) } ?: onListSelect(null)
		}
		caption = when (view) {
			View.ALL -> "ALL ${index.noun.uppercase()}  ${groups.values.sumOf { it.size }}"
			View.RECENT -> "RECENT  ${rows.size}"
			View.CHANGED -> "CHANGED  ${rows.size}"
			View.SETS -> "SETS  ${sets.size}/${EffectSets.MAX_SETS}"
		}
	}

	private fun itemFor(key: Any): XclipsenNebulaList.Item = items.getOrPut(key) {
		XclipsenNebulaList.Item(key).also { if (key is EntryKey) it.keywords = "${index.fullTitle(key.id)} ${key.id}".lowercase() }
	}

	/** The row's texts; a level of its own shows in the accent colour, one from the group muted. */
	private fun describe(item: XclipsenNebulaList.Item) {
		val percent: Int
		val own: Boolean
		when (val key = item.key) {
			is SetKey -> {
				val set = sets.firstOrNull { it.id == key.id }
				item.title = if (set == null) EffectSets.DEFAULT_NAME else set.name.ifBlank { UNNAMED }
				item.subtitle = if (set == null) "applies without a set" else usersOf(set.id)?.let { "used by $it" } ?: "not used by a profile"
				return
			}
			is GroupKey -> {
				percent = groupPercent(key.group)
				own = key.group in map().groups
				val count = groups[key.group]?.size ?: 0
				item.title = index.groupTitle(key.group)
				val size = "$count ${if (count == 1) index.noun.removeSuffix("s") else index.noun}"
				item.subtitle = listOfNotNull(index.groupKind(key.group), size).joinToString(" · ")
			}
			is EntryKey -> {
				percent = entryPercent(key.id)
				own = hasOwn(key.id)
				item.title = if (item.depth == 0) index.fullTitle(key.id) else index.title(key.id)
				if (view != View.RECENT) item.subtitle = listOfNotNull(entryRemark(key.id), index.detail(key.id)).joinToString(" · ")
			}
			else -> return
		}
		item.marker = if (percent == EffectLevels.NORMAL && !own) "" else percentText(percent)
		item.markerColor = if (own) 0 else XclipsenUiTokens.NEBULA_TEXT_MUTED
	}

	private fun changed(delay: Int) {
		steps.changed(delay)
		otherChanged = otherChangedIds().toSet()
		refreshSetLabel()
		list.items.forEach(::describe)
		list.invalidateText()
		refreshNotes()
	}

	private fun refreshNotes() {
		val key = list.selected?.key
		levelNote = null
		groupNote = null
		when (key) {
			is GroupKey -> {
				val own = groups[key.group].orEmpty().count(::hasOwn)
				groupNote = when (own) {
					0 -> if (key.group !in map().groups && groupPercent(key.group) != EffectLevels.NORMAL) FROM_DEFAULT else null
					1 -> "1 entry has its own level and keeps it."
					else -> "$own entries have their own level and keep it."
				}
			}
			is EntryKey -> {
				val group = index.groupOf(key.id)
				val title = index.groupTitle(group)
				levelNote = when {
					hasOwn(key.id) && group in map().groups -> "Own level; it beats $title (${percentText(groupPercent(group))})."
					hasOwn(key.id) -> null
					group in map().groups -> "Follows $title."
					editsSet && entryPercent(key.id, group) != EffectLevels.NORMAL -> FROM_DEFAULT
					else -> null
				}
			}
		}
		refreshEntryTexts((key as? EntryKey)?.id)
	}

	// endregion

	// region Persistence

	private fun persist(): Boolean {
		val snapshot = snapshot()
		if (snapshot == savedSnapshot) return true
		val config = mod.config().copy()
		config.effectLevels = defaults.copy()
		config.effectSets = sets.map(EffectSet::copy).toMutableList()
		for (profile in config.activityProfiles) profile.effectSetId = setOfProfile[profile.id].orEmpty()
		try {
			mod.saveAndApplyConfig(config)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save the effect levels", exception)
			setStatus("Failed to save.", error = true)
			return false
		}
		savedSnapshot = snapshot
		notifyParentConfigChanged()
		return true
	}

	/** Everything this screen edits; the state of an undo step. */
	private class State(val defaults: EffectLevels, val sets: List<EffectSet>, val profiles: Map<String, String>)

	private fun snapshot(): String = GSON.toJson(State(defaults, sets, setOfProfile.toSortedMap()))

	private fun restore(json: String) {
		val state = GSON.fromJson(json, State::class.java)
		// A deleted set that comes back is what the undo is about.
		val back = state.sets.firstOrNull { set -> view == View.SETS && sets.none { it.id == set.id } }
		val setId = (back ?: edited)?.id
		defaults = state.defaults
		sets = state.sets.toMutableList()
		setOfProfile = HashMap(state.profiles)
		edited = sets.firstOrNull { it.id == setId }
		maps = layers()
		refreshSetLabel()
		refreshList()
		if (view == View.SETS) selectItem(itemFor(SetKey(edited?.id.orEmpty())), open = false)
		rebuildForm()
		list.items.forEach(::describe)
		list.invalidateText()
		refreshNotes()
	}

	// endregion

	internal companion object {
		private val LOGGER: Logger = LoggerFactory.getLogger("XclipsenEffectLevels")
		private val GSON = Gson()
		/** The undo steps go on when the sounds or the particles open again. */
		private var lastHistory: UndoHistory<String>? = null
		private const val UNNAMED = "Unnamed set"
		private const val FROM_DEFAULT = "From Default."
		private const val SET_LABEL_LENGTH = 14

		fun percentText(percent: Int): String = "$percent%"

		/** How long ago [millis] is, e.g. "now", "12s ago", "3m ago". */
		fun ageText(millis: Long): String {
			val seconds = (millis / 1000L).coerceAtLeast(0L)
			return when {
				seconds < 2 -> "now"
				seconds < 60 -> "${seconds}s ago"
				seconds < 3600 -> "${seconds / 60}m ago"
				else -> "${seconds / 3600}h ago"
			}
		}
	}
}
