package de.xclipsen.ircbridge.effects

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenIcon
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.settings.SettingGroupBuilder
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException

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
 * Edits go into a working copy of the levels, saved on Done, Back, Escape, Ctrl+S or when the screen goes away.
 * Subclasses call [start] once they are initialised.
 */
abstract class EffectLevelsScreen internal constructor(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
	section: ConfigSection,
	private val index: EffectIndex,
) : XclipsenNebulaSubScreen(parent, mod, section, section.label, "Search ${index.noun} (Ctrl+F)") {
	protected enum class View { ALL, RECENT, CHANGED }

	private data class GroupKey(val group: String)

	private data class EntryKey(val id: String)

	/** The working copy. */
	internal val levels = mod.config().effectLevels.copy()
	private var savedSnapshot = snapshot()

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

	// region Subclass hooks

	/** The part of [levels] this screen edits. */
	internal abstract fun map(): LevelMap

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

	/** Rows right below the entry's slider, e.g. a Play button. */
	internal open fun SettingGroupBuilder.entryActions(id: String) {}

	/** Rows below the group's slider. */
	internal open fun SettingGroupBuilder.entryDetails(id: String) {}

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
		showView(if (recentFirst && recent.isNotEmpty()) View.RECENT else View.ALL)
	}

	// region Levels

	private val maps: List<LevelMap> by lazy { listOf(map()) }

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
			"Reset all",
			style = XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Set all ${index.noun} back to 100%.",
			confirmLabel = "Confirm",
			confirmPrompt = { "Press Confirm to set all ${index.noun} back to 100%." },
			enabled = { !map().isEmpty() || otherChanged.isNotEmpty() },
			action = {
				clearLevels()
				rebuildForm()
				changed()
				if (view == View.CHANGED) showView(View.CHANGED)
				setStatus("All ${index.noun} are back at 100%.", error = false)
			},
		),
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
			tooltip = "Changes save automatically when you close. Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = when (view) {
		View.ALL -> "No ${index.noun} found"
		View.RECENT -> "Nothing noticed yet"
		View.CHANGED -> "Nothing changed yet"
	}

	override fun emptyDetailText(): String = "Select an entry on the left."

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		panel.setForm(formOf(item?.key))
		refreshNotes()
	}

	override fun onListActivate(item: XclipsenNebulaList.Item) {
		when (val key = item.key) {
			is GroupKey -> onListExpand(item)
			is EntryKey -> activateEntry(key.id)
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
				entries += XclipsenContextMenu.Action("Set to 0%", enabled = groupPercent(key.group) != 0) { edit { setGroup(key.group, 0) } }
				entries += XclipsenContextMenu.Action("Reset", enabled = key.group in map().groups) { edit { map().groups.remove(key.group) } }
				if (item.expanded != null) {
					entries += XclipsenContextMenu.Action(if (item.expanded == true) "Collapse" else "Expand") { onListExpand(item) }
				}
			}
			is EntryKey -> {
				entries += entryMenu(key.id)
				entries += XclipsenContextMenu.Action("Set to 0%", enabled = entryPercent(key.id) != 0) { edit { setEntry(key.id, 0) } }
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

	override fun onFormValueChanged() = changed()

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() != InputConstants.KEY_S || !input.hasControlDown()) return false
		clearStatus()
		if (persist()) setStatus("Saved.", error = false)
		return true
	}

	override fun save(closing: Boolean): Boolean = persist()

	// endregion

	// region Form

	private fun formOf(key: Any?): SettingsForm? = when (key) {
		is GroupKey -> settingsForm {
			group {
				groupSlider(key.group)
				note({ groupNote })
				button("Reset", description = "Back to 100% for the group.", enabledWhen = { key.group in map().groups }) {
					edit { map().groups.remove(key.group) }
				}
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
				entryActions(key.id)
				button("Reset", description = "Remove everything set for this entry, so it follows its group.", enabledWhen = { isChanged(key.id) }) {
					edit { resetEntry(key.id) }
				}
				caption("Group")
				groupSlider(group)
				entryDetails(key.id)
			}
		}
		else -> null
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
		changed()
	}

	private fun resetEntry(id: String) {
		map().entries.remove(id)
		clearOther(id)
	}

	// endregion

	// region List

	private fun showView(next: View) {
		view = next
		refreshList()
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
		}
		rows.forEach(::describe)
		list.setItems(rows)
		if (previous != null && list.selected == null) {
			// Its group was collapsed, or the view does not have it: the detail pane must not keep its form.
			val group = (previous.key as? EntryKey)?.let { items[GroupKey(index.groupOf(it.id))] }?.takeIf { it in rows }
			(group ?: list.firstVisible())?.let { selectItem(it, open = false) } ?: onListSelect(null)
		}
		caption = when (view) {
			View.ALL -> "ALL ${index.noun.uppercase()}  ${groups.values.sumOf { it.size }}"
			View.RECENT -> "RECENT  ${rows.size}"
			View.CHANGED -> "CHANGED  ${rows.size}"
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
			is GroupKey -> {
				percent = groupPercent(key.group)
				own = true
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
		item.marker = if (percent == EffectLevels.NORMAL && !(own && item.key is EntryKey)) "" else percentText(percent)
		item.markerColor = if (own) 0 else XclipsenUiTokens.NEBULA_TEXT_MUTED
	}

	private fun changed() {
		otherChanged = otherChangedIds().toSet()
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
					0 -> null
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
		config.effectLevels = levels.copy()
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

	private fun snapshot(): String = GSON.toJson(levels)

	// endregion

	internal companion object {
		private val LOGGER: Logger = LoggerFactory.getLogger("XclipsenEffectLevels")
		private val GSON = Gson()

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
