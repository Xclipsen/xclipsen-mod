package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.effects.EffectSets
import de.xclipsen.ircbridge.settings.KeybindSetting
import de.xclipsen.ircbridge.settings.KeyTextSetting
import de.xclipsen.ircbridge.settings.SettingsForm
import de.xclipsen.ircbridge.settings.TextSetting
import de.xclipsen.ircbridge.settings.settingsForm
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.IdentityHashMap

/**
 * The Profiles screen: the profile list on the left and everything about the selected one on one page: what makes it
 * active (islands, macros), the loadout keys as chips and its other keys as rows. Chips and command keys can be dragged
 * onto another profile. Every edit is saved shortly after it was made and can be undone ([EditSteps]); what is not
 * finished, e.g. a key without a command, stays in the screen and is left out of the config. The screen is purely local;
 * only the runtime [ProfilesFeature] sends commands or clicks slots during gameplay.
 */
class ProfilesScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.PROFILES, "Profiles", menuTab = XclipsenMenuTab.PROFILES) {
	/** The ids of the sound and particle sets, Default (blank) first, and their names. */
	private val effectSets: Map<String, String> = linkedMapOf("" to EffectSets.DEFAULT_NAME) + mod.config().effectSets.associate { it.id to it.name }
	private val edits = ProfileEdits(mod.config())
	private val profiles: List<ActivityProfile> get() = edits.profiles
	private val steps = EditSteps(edits::state, lastHistory) { persist(closing = false) }.also { lastHistory = it.history }
	private var savedState = edits.state()
	/** The active profile in the config when it was last read or written; an island or a macro may change it meanwhile. */
	private var configActiveId = mod.config().activeActivityProfileId
	private var tickCounter = 0

	private val items = IdentityHashMap<ActivityProfile, XclipsenNebulaList.Item>()
	private var caption = ""

	// Derived on every change (never per frame); the form's notes read these cached strings.
	private var blockingError: String? = null
	private val nameIssues = IdentityHashMap<ActivityProfile, String>()
	private val commandNotes = IdentityHashMap<ProfileCommandBinding, String>()
	private val commandErrors = IdentityHashMap<ProfileCommandBinding, Boolean>()
	private var loadoutNote: String? = null
	private val actionNotes = arrayOfNulls<String>(ProfileAction.entries.size)
	private val keyLabelCache = HashMap<String, String>()
	private val conflictCache = HashMap<String, List<String>>()

	// Settings of the current form that the screen addresses directly.
	private var nameSetting: TextSetting? = null
	private val commandRows = IdentityHashMap<ProfileCommandBinding, KeyTextSetting>()

	init {
		refreshList()
		val initial = profiles.firstOrNull { it.id == edits.activeId } ?: profiles.firstOrNull()
		selectItem(initial?.let(::itemFor), open = false)
		refreshDerived()
	}

	override fun openEntry(key: String) {
		profiles.firstOrNull { it.id == key }?.let { selectItem(itemFor(it), open = true) }
		list.ensureSelectedVisible()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Undo",
			tooltip = "Take back the last change (Ctrl+Z). Ctrl+Y brings it back.",
			enabled = { steps.canUndo },
			action = { onUndo(redo = false) },
		),
		FooterAction(
			"Delete",
			XclipsenIcon.TRASH,
			XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Delete the selected profile with its keys (Delete key). Ctrl+Z brings it back.",
			enabled = { selectedProfile() != null },
			action = ::deleteProfile,
		),
		FooterAction(
			"Duplicate",
			tooltip = "Duplicate the selected profile with its keys. Islands and macros stay with the original.",
			enabled = { selectedProfile() != null && canAdd() },
			action = ::duplicateProfile,
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Changes apply on their own. Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	override fun listTools(): List<ListTool> = listOf(
		ListTool(XclipsenIcon.PLUS, "Create a new profile.", ::canAdd, label = "Profile", action = ::createProfile),
		ListTool(XclipsenIcon.CHEVRON_UP, "Move the selected profile up. Rows can also be dragged.", { edits.indexOf(selectedProfile()) > 0 }) { moveProfile(-1) },
		ListTool(XclipsenIcon.CHEVRON_DOWN, "Move the selected profile down. Rows can also be dragged.", { edits.indexOf(selectedProfile()) in 0 until profiles.lastIndex }) {
			moveProfile(1)
		},
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = "No profiles yet"

	override fun emptyDetailText(): String = "No profiles yet. Press Profile above the list to create one."

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		panel.setForm((item?.key as? ActivityProfile)?.let(::buildForm))
		refreshDerived()
	}

	/** A double-click makes the profile the active one. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		val profile = item.key as? ActivityProfile ?: return
		setActive(profile, true)
		changed()
	}

	override fun onListReorder(item: XclipsenNebulaList.Item, toIndex: Int) {
		edits.move(item.key as? ActivityProfile ?: return, toIndex)
		structureChanged()
	}

	override fun onListDelete(): Boolean {
		deleteProfile()
		return true
	}

	override fun onListContextMenu(item: XclipsenNebulaList.Item, mouseX: Int, mouseY: Int) {
		val profile = item.key as? ActivityProfile ?: return
		openContextMenu(
			mouseX, mouseY,
			listOf(
				XclipsenContextMenu.Action("Active", checked = profile.id == edits.activeId) {
					setActive(profile, profile.id != edits.activeId)
					changed()
				},
				XclipsenContextMenu.Action("Rename") {
					openDetail()
					nameSetting?.let(panel::focusTextLater)
				},
				XclipsenContextMenu.Action("Duplicate", enabled = canAdd(), run = ::duplicateProfile),
				XclipsenContextMenu.Separator,
				XclipsenContextMenu.Action("Delete", danger = true, run = ::deleteProfile),
			),
		)
	}

	/** An island, macro or key of the selected profile was dragged onto another one. */
	override fun onChipDrop(option: Any, to: XclipsenNebulaList.Item, copy: Boolean) {
		val from = selectedProfile() ?: return
		val target = to.key as? ActivityProfile ?: return
		if (from === target) return
		val verb = if (copy) "Copied" else "Moved"
		val message = when (option) {
			is IslandType -> {
				setIsland(target, option, true)
				"${displayName(target)} becomes active on ${WaypointFeature.islandDisplayName(option)} now."
			}
			is LauncherMacro -> {
				edits.setMacro(target, option.setup, true)
				"${option.label} starts with ${displayName(target)} now."
			}
			is LoadoutSlot -> {
				edits.giveLoadoutKey(option.number, from, target, copy)
				"$verb the key of loadout ${option.number} to ${displayName(target)}."
			}
			is ProfileCommandBinding -> {
				if (!edits.giveCommand(option, from, target, copy)) {
					setStatus("${displayName(target)} has no room for another command.", error = true)
					return
				}
				"$verb the command to ${displayName(target)}."
			}
			else -> return
		}
		rebuildForm()
		changed()
		setStatus(message, error = false)
	}

	override fun onFormValueChanged() {
		changed(EditSteps.LONG_DELAY_TICKS)
	}

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() != InputConstants.KEY_S || !input.hasControlDown()) return false
		clearStatus()
		if (save(closing = false)) setStatus("Saved.", error = false)
		return true
	}

	override fun tick() {
		super.tick()
		steps.tick()
		if (++tickCounter % ACTIVE_CHECK_TICKS == 0) followActive()
	}

	override fun save(closing: Boolean): Boolean {
		steps.record()
		return persist(closing)
	}

	override fun onUndo(redo: Boolean): Boolean {
		val state = steps.step(redo)
		if (state == null) {
			setStatus(if (redo) "Nothing to redo." else "Nothing to undo.", error = false)
			return true
		}
		val open = isDetailOpen()
		val before = profiles.map(ActivityProfile::id)
		val selected = selectedProfile()?.id
		edits.restore(state)
		refreshList()
		// A profile that came back is what the undo is about; otherwise the selection stays.
		val next = profiles.firstOrNull { it.id !in before } ?: profiles.firstOrNull { it.id == selected } ?: profiles.firstOrNull()
		list.select(null)
		selectItem(next?.let(::itemFor), open = open)
		refreshDerived()
		persist(closing = false)
		setStatus(if (redo) "Redone." else "Undone. Ctrl+Y brings it back.", error = false)
		return true
	}

	// endregion

	// region Form

	/** The form of [profile]; built again when a command key is added, removed or dragged away. */
	private fun buildForm(profile: ActivityProfile): SettingsForm {
		commandRows.clear()
		return settingsForm {
			group("") {
				nameSetting = text(
					"Name",
					{ profile.name },
					{ _, value -> profile.name = ProfilesFeature.normalizeProfileName(value) },
					placeholder = "Profile name",
					maxLength = ProfilesFeature.MAX_PROFILE_NAME_LENGTH * 2,
				)
				note({ nameIssues[profile] }, { true })
				toggle("Active", { profile.id == edits.activeId }, { _, on -> setActive(profile, on) }, description = ACTIVE_DESCRIPTION)
				dropdown(
					"Sounds and particles",
					effectSets.keys.toList(),
					{ id -> effectSets[id] ?: EffectSets.DEFAULT_NAME },
					{ profile.effectSetId },
					{ _, id -> profile.effectSetId = id },
					description = "The set of levels while this profile is active. Make sets on the Effects tab.",
				)
			}
			group("Becomes active by itself") {
				chipList(
					"Islands",
					{ ISLANDS },
					WaypointFeature::islandDisplayName,
					{ _, island -> island.name in profile.autoIslands },
					{ _, island, on -> setIsland(profile, island, on) },
					noneLabel = NONE,
					quickLabel = "This island",
					quickOption = { LocationTracker.currentIsland },
					searchHint = "Search islands...",
					entryNote = { island -> edits.islandOwner(island.name)?.takeIf { it !== profile }?.let(::displayName) },
					draggable = true,
					description = "Arriving there makes this profile active. On an island without a profile, the one you had before comes back.",
				)
				chipList(
					"Macros",
					{ MacroLauncher.macros },
					LauncherMacro::label,
					{ _, macro -> edits.macroOwner(macro.setup) === profile },
					{ _, macro, on -> edits.setMacro(profile, macro.setup, on) },
					noneLabel = NONE,
					searchHint = "Search macros...",
					entryNote = { macro -> edits.macroOwner(macro.setup)?.takeIf { it !== profile }?.let(::displayName) },
					draggable = true,
					description = "Starting one of them makes this profile active; it stays active after the stop.",
				)
			}
			group("Loadout keys") {
				keyChips(
					LOADOUTS,
					{ it.number.toString() },
					draggable = true,
					description = "Equips the loadout while page 1 of the Loadouts menu is open. Click a number, then press the key. Right-click clears it.",
				) { slot ->
					keySetting(
						"Loadout ${slot.number}", { ProfileEdits.loadoutKey(profile, slot.number) }, { edits.setLoadoutKey(profile, slot.number, it) },
					)
				}
				note({ loadoutNote })
			}
			group("Keys with no menu open") {
				for (action in ProfileAction.entries) {
					keybind(
						action.displayName,
						{ ProfileEdits.actionKey(profile, action) },
						{ _, value -> edits.setActionKey(profile, action, value) },
						::keyLabel,
						::keyFromInput,
						unboundValue = "",
						description = KEY_TOOLTIP,
						acceptsMouse = false,
						rejectMessage = KEY_REJECTED,
					)
					note({ actionNotes[action.ordinal] })
				}
				for (binding in profile.commandBindings) {
					commandRows[binding] = keyText(
						keySetting("Command key", { binding.key }, { binding.key = it }) { afterCommandKey(binding, it) },
						{ binding.command },
						{ _, value -> binding.command = value },
						placeholder = "/warp hub",
						maxLength = ProfilesFeature.MAX_COMMAND_LENGTH + 1,
						dragOption = binding,
					) { removeCommand(profile, binding) }
					note({ commandNotes[binding] }, { commandErrors[binding] == true })
				}
				addChip(
					"Command",
					description = "A key that sends a command, such as /warp hub. Press the key first, then type the command.",
					enabledWhen = { profile.commandBindings.size < ProfilesFeature.MAX_COMMAND_BINDINGS },
				) { addCommand(profile) }
			}
		}
	}

	private fun keySetting(label: String, get: () -> String, set: (String) -> Unit, onAssigned: ((String) -> Unit)? = null) = KeybindSetting(
		label,
		{ get() },
		{ _, value -> set(value) },
		{ if (it.isBlank()) "Set key" else keyLabel(it) },
		::keyFromInput,
		unboundValue = "",
		acceptsMouse = false,
		rejectMessage = KEY_REJECTED,
		onAssigned = onAssigned?.let { assigned -> { _, key -> assigned(key) } },
	)

	/** Builds the form of the selection again, keeping the scroll position. */
	private fun rebuildForm() {
		val profile = selectedProfile() ?: return
		panel.setForm(buildForm(profile), keepState = true)
	}

	private fun keyFromInput(key: InputConstants.Key): String? = ProfilesFeature.normalizeKeyName(key.name)

	private fun keyLabel(keyName: String): String {
		if (keyName.isBlank()) return UNBOUND_LABEL
		return keyLabelCache.getOrPut(keyName) { ProfilesFeature.keyDisplayName(keyName) }
	}

	/** After binding a command key: a row without a command gets the cursor in its command field (one tick later). */
	private fun afterCommandKey(binding: ProfileCommandBinding, keyName: String) {
		if (binding.command.isNotBlank()) return
		setStatus("Bound ${keyLabel(keyName)}. Now type the command to send.", error = false)
		commandRows[binding]?.let(panel::focusTextLater)
	}

	// endregion

	// region Derived state

	/** Recomputes list rows, notes, subtitle and what is not saved yet, after any change. */
	private fun refreshDerived() {
		blockingError = null
		nameIssues.clear()
		for (profile in profiles) {
			val nameIssue = nameIssue(profile)
			if (nameIssue != null) nameIssues[profile] = nameIssue
			val issue = nameIssue ?: profile.commandBindings.firstNotNullOfOrNull(::commandIssue)
			if (issue != null && blockingError == null) blockingError = "${displayName(profile)} · $issue"
			val item = itemFor(profile)
			item.title = displayName(profile)
			item.marker = if (profile.id == edits.activeId) ACTIVE_MARKER else ""
			item.subtitleError = issue != null
			item.subtitle = if (issue != null) "Needs attention" else summary(profile)
		}
		list.invalidateText()
		caption = "PROFILES  ${profiles.size}/${ProfilesFeature.MAX_PROFILES}"
		val active = profiles.firstOrNull { it.id == edits.activeId }
		setSubtitle(
			buildString {
				append(if (active != null) "Active: ${displayName(active)}" else "No active profile")
				if (!mod.config().profilesModuleEnabled) append(" · Profiles module is off")
			},
		)
		setIdleStatus(blockingError?.let { "Not saved yet: $it" }.orEmpty(), error = true)
		refreshNotes()
	}

	private fun refreshNotes() {
		commandNotes.clear()
		commandErrors.clear()
		loadoutNote = null
		actionNotes.fill(null)
		val profile = selectedProfile() ?: return
		for (binding in profile.commandBindings) {
			val issue = commandIssue(binding)
			if (issue != null) {
				commandNotes[binding] = issue
				commandErrors[binding] = true
			} else {
				commandHint(profile, binding)?.let { commandNotes[binding] = it }
			}
		}
		val loadoutHints = profile.loadoutBindings.mapNotNull { binding -> loadoutHint(profile, binding.loadoutSlot)?.let { "${binding.loadoutSlot}: $it" } }
		loadoutNote = loadoutHints.firstOrNull()?.let { if (loadoutHints.size > 1) "$it · and ${loadoutHints.size - 1} more" else it }
		for (action in ProfileAction.entries) actionNotes[action.ordinal] = actionHint(profile, action)
	}

	/** The list row's second line: where the profile becomes active and how many keys it has. */
	private fun summary(profile: ActivityProfile): String {
		val keys = profile.commandBindings.count { it.key.isNotBlank() } + profile.loadoutBindings.size + profile.actionBindings.size
		val keyText = when (keys) {
			0 -> "No keys"
			1 -> "1 key"
			else -> "$keys keys"
		}
		val islands = profile.autoIslands
		if (islands.isEmpty()) return keyText
		val first = ISLANDS.firstOrNull { it.name == islands.first() }?.let(WaypointFeature::islandDisplayName) ?: islands.first()
		return "$keyText · $first${if (islands.size > 1) " +${islands.size - 1}" else ""}"
	}

	private fun nameIssue(profile: ActivityProfile): String? = when {
		profile.name.isBlank() -> "Enter a profile name."
		edits.nameTaken(profile.name, except = profile) -> "Another profile already uses this name."
		else -> null
	}

	/** Blocking problems of one command row; rows with neither key nor command are ignored and dropped on save. */
	private fun commandIssue(binding: ProfileCommandBinding): String? {
		val hasKey = binding.key.isNotBlank()
		val hasCommand = binding.command.isNotBlank()
		return when {
			!hasKey && !hasCommand -> null
			!hasKey -> "Choose a key for this command."
			!hasCommand -> "Enter the command to send."
			ProfilesFeature.normalizeCommand(binding.command) == null -> "Use one server command without ;, &&, ||, control characters, or /xclipsen."
			else -> null
		}
	}

	/** Non-blocking notes: shared keys and duplicate commands are allowed, so they only get a muted hint. */
	private fun commandHint(profile: ActivityProfile, binding: ProfileCommandBinding): String? {
		val key = binding.key
		if (key.isBlank()) return null
		val hints = ArrayList<String>(3)
		val shared = profile.commandBindings.count { it !== binding && it.key == key }
		if (shared > 0) hints += "Shared with $shared other keybind${if (shared == 1) "" else "s"} (runs in list order)"
		profile.loadoutBindings.firstOrNull { it.key == key }?.let { hints += "Also on Loadout ${it.loadoutSlot}" }
		profile.actionBindings.firstOrNull { it.key == key }?.let { other ->
			ProfileAction.from(other.action)?.let { hints += "Also on ${it.displayName}" }
		}
		conflictHint(key)?.let { hints += it }
		return hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
	}

	private fun loadoutHint(profile: ActivityProfile, slot: Int): String? {
		val key = ProfileEdits.loadoutKey(profile, slot)
		if (key.isBlank()) return null
		val hints = ArrayList<String>(3)
		val others = profile.loadoutBindings.filter { it.loadoutSlot != slot && it.key == key }.map(ProfileLoadoutBinding::loadoutSlot)
		if (others.isNotEmpty()) {
			hints += "Also on Loadout ${others.first()}${if (others.size > 1) " +${others.size - 1}" else ""} (lower slot wins)"
		}
		if (profile.commandBindings.any { it.key == key }) hints += "Also a command key"
		profile.actionBindings.firstOrNull { it.key == key }?.let { other ->
			ProfileAction.from(other.action)?.let { hints += "Also on ${it.displayName}" }
		}
		conflictHint(key)?.let { hints += it }
		return hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
	}

	private fun actionHint(profile: ActivityProfile, action: ProfileAction): String? {
		val key = ProfileEdits.actionKey(profile, action)
		if (key.isBlank()) return null
		val hints = ArrayList<String>(3)
		if (profile.commandBindings.any { it.key == key }) hints += "Also a command key (both run)"
		profile.loadoutBindings.firstOrNull { it.key == key }
			?.let { hints += "Also on Loadout ${it.loadoutSlot} (the loadout wins while the Loadouts menu is expected or open)" }
		profile.actionBindings.firstOrNull { it.key == key && it.action != action.name }
			?.let { other -> ProfileAction.from(other.action)?.let { hints += "Also on ${it.displayName}" } }
		conflictHint(key)?.let { hints += it }
		return hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
	}

	private fun conflictHint(key: String): String? {
		val conflicts = conflictCache.getOrPut(key) { ProfilesFeature.conflictingMappings(key) }
		if (conflicts.isEmpty()) return null
		val extra = if (conflicts.size > 2) " +${conflicts.size - 2}" else ""
		return "Also bound to ${conflicts.take(2).joinToString()}$extra"
	}

	// endregion

	// region Edits

	/** After any edit: the texts first; it is saved and can be undone after [delay] ticks. */
	private fun changed(delay: Int = 1) {
		steps.changed(delay)
		refreshDerived()
	}

	/** After profiles were added, removed or moved: the rows first. */
	private fun structureChanged() {
		refreshList()
		list.ensureSelectedVisible()
		clearStatus()
		changed()
	}

	private fun refreshList() {
		items.keys.retainAll(profiles.toSet())
		list.setItems(profiles.map(::itemFor))
	}

	private fun itemFor(profile: ActivityProfile): XclipsenNebulaList.Item = items.getOrPut(profile) {
		XclipsenNebulaList.Item(profile).also {
			it.tooltip = ROW_TOOLTIP
			it.dragScope = ROW_SCOPE
		}
	}

	private fun setActive(profile: ActivityProfile, on: Boolean) {
		edits.setActive(profile, on)
		setStatus(if (on) "${displayName(profile)} is the active profile now." else "No profile is active now.", error = false)
	}

	private fun setIsland(profile: ActivityProfile, island: IslandType, on: Boolean) =
		edits.setIsland(profile, island.name, on, ISLANDS.map(IslandType::name))

	/** Takes over an active profile that an island or a macro has changed while the screen is open. */
	private fun followActive() {
		val id = mod.config().activeActivityProfileId
		if (id == configActiveId) return
		val untouched = edits.activeId == configActiveId
		configActiveId = id
		if (!untouched) return
		edits.follow(id)
		// Undo must not switch back what the player did not do, so every step has it.
		steps.history.rewrite { ProfileEdits.withActive(it, id) }
		savedState = ProfileEdits.withActive(savedState, id)
		refreshDerived()
	}

	private fun canAdd(): Boolean = profiles.size < ProfilesFeature.MAX_PROFILES

	private fun createProfile() {
		val profile = edits.create()
		refreshList()
		selectItem(itemFor(profile))
		structureChanged()
		nameSetting?.let(panel::focusTextLater)
		setStatus("Created ${profile.name}. Type a name, then add keys.", error = false)
	}

	private fun duplicateProfile() {
		val source = selectedProfile()?.takeIf { canAdd() } ?: return
		val copy = edits.duplicate(source)
		refreshList()
		selectItem(itemFor(copy))
		structureChanged()
		setStatus("Copied ${displayName(source)} as ${copy.name}.", error = false)
	}

	private fun deleteProfile() {
		val profile = selectedProfile() ?: return
		val index = edits.indexOf(profile)
		edits.delete(profile)
		refreshList()
		selectItem(profiles.getOrNull(index.coerceAtMost(profiles.lastIndex))?.let(::itemFor), open = false)
		structureChanged()
		setStatus("Deleted ${displayName(profile)}. Ctrl+Z brings it back.", error = false)
	}

	private fun moveProfile(offset: Int) {
		val profile = selectedProfile() ?: return
		edits.move(profile, edits.indexOf(profile) + offset)
		structureChanged()
	}

	private fun addCommand(profile: ActivityProfile) {
		val binding = ProfileCommandBinding()
		profile.commandBindings += binding
		rebuildForm()
		changed()
		commandRows[binding]?.let { panel.startCapture(it.key) }
	}

	private fun removeCommand(profile: ActivityProfile, binding: ProfileCommandBinding) {
		profile.commandBindings.removeIf { it === binding }
		rebuildForm()
		changed()
		setStatus("Removed the command key. Ctrl+Z brings it back.", error = false)
	}

	// endregion

	// region Persistence

	/** Saves the working copy unless it is unchanged; parts that are not finished are left out until they are. */
	private fun persist(closing: Boolean): Boolean {
		followActive()
		val state = edits.state()
		if (state != savedState) {
			val config = mod.config().copy()
			edits.writeTo(config)
			try {
				mod.saveAndApplyConfig(config)
			} catch (exception: IOException) {
				LOGGER.warn("Failed to save profiles", exception)
				setStatus("Failed to save profiles.", error = true)
				return false
			}
			savedState = state
			configActiveId = config.activeActivityProfileId
			notifyParentConfigChanged()
		}
		if (closing) {
			blockingError?.let {
				minecraft.player?.sendSystemMessage(Component.literal("Profiles: saved, but left out $it").withStyle(ChatFormatting.YELLOW))
			}
		}
		return true
	}

	// endregion

	private fun selectedProfile(): ActivityProfile? = list.selected?.key as? ActivityProfile

	private fun displayName(profile: ActivityProfile): String = profile.name.ifBlank { "Unnamed profile" }

	/** A loadout of page 1, as what a dragged chip carries. */
	private class LoadoutSlot(val number: Int)

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenProfilesScreen")
		val ROW_TOOLTIP: Component = Component.literal("Double-click to make this profile active.")
		val ROW_SCOPE = Any()
		val ISLANDS: List<IslandType> = ProfilesFeature.selectableIslands()
		val LOADOUTS: List<LoadoutSlot> = (1..ProfilesFeature.LOADOUT_SLOT_COUNT).map(::LoadoutSlot)
		const val ACTIVE_CHECK_TICKS = 20
		const val ACTIVE_MARKER = "ACTIVE"
		const val NONE = "None"
		const val UNBOUND_LABEL = "Click to bind"
		const val ACTIVE_DESCRIPTION = "Only one profile is active at a time. Its keys work on Hypixel SkyBlock while the Profiles module is on. " +
			"A double-click in the list activates a profile, too."
		const val KEY_TOOLTIP = "Click, then press a key. Right-click or Backspace clears it."
		const val KEY_REJECTED = "Use a regular keyboard key. Enter and Tab are reserved; Esc cancels."

		/** The undo steps of this session, kept after closing the screen. */
		var lastHistory: UndoHistory<String>? = null
	}
}
