package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.effects.EffectSets
import de.xclipsen.ircbridge.settings.KeybindSetting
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
import java.util.Locale
import java.util.UUID

/**
 * The Profiles screen on the Nebula sub-screen base: the profile list on the left, the selected profile's form on the
 * right with the tabs General (name, active), Commands (command keybinds), Loadouts, Actions and Islands (auto-activation).
 * Every edit goes into a working copy of the profiles that is persisted on Done, Back, Escape, Ctrl+S or when the screen
 * goes away. The screen is purely local; only the runtime [ProfilesFeature] sends commands or clicks slots during gameplay.
 */
class ProfilesScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
) : XclipsenNebulaSubScreen(parent, mod, ConfigSection.PROFILES, "Profiles", menuTab = XclipsenMenuTab.PROFILES) {
	/** The ids of the sound and particle sets, Default (blank) first, and their names. */
	private val effectSets: Map<String, String> = linkedMapOf("" to EffectSets.DEFAULT_NAME) + mod.config().effectSets.associate { it.id to it.name }
	private val profiles = mod.config().activityProfiles.map(ActivityProfile::copy).toMutableList()
	private var activeId = mod.config().activeActivityProfileId.takeIf { id -> profiles.any { it.id == id } }.orEmpty()
	private var savedSnapshot = snapshot()

	private val items = IdentityHashMap<ActivityProfile, XclipsenNebulaList.Item>()
	private var caption = ""

	// Derived on every change (never per frame); the form's notes read these cached strings.
	private var blockingError: String? = null
	private val nameIssues = IdentityHashMap<ActivityProfile, String>()
	private val commandNotes = IdentityHashMap<ProfileCommandBinding, String>()
	private val commandErrors = IdentityHashMap<ProfileCommandBinding, Boolean>()
	private val loadoutNotes = arrayOfNulls<String>(ProfilesFeature.LOADOUT_SLOT_COUNT + 1)
	private val actionNotes = arrayOfNulls<String>(ProfileAction.entries.size)
	private var commandsSummary = ""
	private var islandHere = ""
	private var islandConflict: String? = null
	private val keyLabelCache = HashMap<String, String>()
	private val conflictCache = HashMap<String, List<String>>()

	// Settings of the current form that the screen addresses directly.
	private var nameSetting: TextSetting? = null
	private val commandKeys = IdentityHashMap<ProfileCommandBinding, KeybindSetting>()
	private val commandTexts = IdentityHashMap<ProfileCommandBinding, TextSetting>()

	init {
		refreshList()
		val initial = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()
		selectItem(initial?.let(::itemFor), open = false)
		refreshDerived()
	}

	// region Base hooks

	override fun footerActions(): List<FooterAction> = listOf(
		FooterAction(
			"Delete",
			XclipsenIcon.TRASH,
			XclipsenNebulaChrome.ButtonStyle.DESTRUCTIVE,
			tooltip = "Delete the selected profile and all of its keybinds.",
			confirmLabel = "Confirm",
			confirmPrompt = { "Press Confirm to delete ${selectedProfile()?.let(::displayName).orEmpty()} and all of its keybinds." },
			enabled = { selectedProfile() != null },
			action = ::deleteProfile,
		),
		FooterAction(
			"Duplicate",
			tooltip = "Duplicate the selected profile with all of its keybinds.",
			enabled = { selectedProfile() != null && profiles.size < ProfilesFeature.MAX_PROFILES },
			action = ::copyProfile,
		),
		FooterAction(
			"New",
			XclipsenIcon.PLUS,
			tooltip = "Create a new profile.",
			enabled = { profiles.size < ProfilesFeature.MAX_PROFILES },
			action = ::createProfile,
		),
		FooterAction(
			"Done",
			style = XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			tooltip = "Changes save automatically when you close. Ctrl+S saves right away.",
			action = ::onClose,
		),
	)

	override fun listTools(): List<ListTool> = listOf(
		ListTool(XclipsenIcon.CHEVRON_UP, "Move the selected profile up. Higher profiles win shared islands.", { selectedIndex() > 0 }) { moveProfile(-1) },
		ListTool(XclipsenIcon.CHEVRON_DOWN, "Move the selected profile down.", { selectedIndex() in 0 until profiles.lastIndex }) { moveProfile(1) },
	)

	override fun listCaption(): String = caption

	override fun emptyListText(): String = "No profiles yet"

	override fun emptyDetailText(): String = "No profiles yet. Press New to create one."

	override fun onListSelect(item: XclipsenNebulaList.Item?) {
		val profile = item?.key as? ActivityProfile
		panel.setForm(profile?.let(::buildForm))
		refreshDerived()
	}

	/** A double-click makes the profile the active one. */
	override fun onListActivate(item: XclipsenNebulaList.Item) {
		val profile = item.key as? ActivityProfile ?: return
		setActive(profile, true)
		refreshDerived()
	}

	override fun onFormValueChanged() {
		refreshDerived()
	}

	override fun handleKey(input: KeyEvent): Boolean {
		if (input.key() != InputConstants.KEY_S || !input.hasControlDown()) return false
		clearStatus()
		if (persist(closing = false)) setStatus("Saved.", error = false)
		return true
	}

	override fun save(closing: Boolean): Boolean = persist(closing)

	// endregion

	// region Form

	/** The form of [profile]; built again when a command keybind is added or removed. */
	private fun buildForm(profile: ActivityProfile): SettingsForm {
		commandKeys.clear()
		commandTexts.clear()
		return settingsForm {
			group("General") {
				nameSetting = text(
					"Name",
					{ profile.name },
					{ _, value -> profile.name = ProfilesFeature.normalizeProfileName(value) },
					placeholder = "Profile name",
					maxLength = ProfilesFeature.MAX_PROFILE_NAME_LENGTH * 2,
				)
				note({ nameIssues[profile] }, { true })
				toggle("Active", { profile.id == activeId }, { _, on -> setActive(profile, on) }, description = ACTIVE_DESCRIPTION)
				dropdown(
					"Sounds and particles",
					effectSets.keys.toList(),
					{ id -> effectSets[id] ?: EffectSets.DEFAULT_NAME },
					{ profile.effectSetId },
					{ _, id -> profile.effectSetId = id },
					description = "The set of levels while this profile is active. Make sets in the Sound Manager or the Particle Manager.",
				)
			}
			group("Commands") {
				note({ commandsSummary })
				note({ COMMANDS_NOTE })
				profile.commandBindings.forEachIndexed { index, binding ->
					caption("Keybind ${index + 1}")
					commandKeys[binding] = keybind(
						"Key",
						{ binding.key },
						{ _, value -> binding.key = value },
						::keyLabel,
						::keyFromInput,
						unboundValue = "",
						description = KEY_TOOLTIP,
						acceptsMouse = false,
						rejectMessage = KEY_REJECTED,
						onAssigned = { _, keyName -> afterCommandKey(binding, keyName) },
					)
					commandTexts[binding] = text(
						"Command",
						{ binding.command },
						{ _, value -> binding.command = value },
						placeholder = "/warp hub",
						maxLength = ProfilesFeature.MAX_COMMAND_LENGTH + 1,
					)
					note({ commandNotes[binding] }, { commandErrors[binding] == true })
					button("Remove keybind ${index + 1}", danger = true, description = "Remove this command keybind.") { removeCommandBinding(binding) }
				}
				button(
					"Add command keybind",
					description = "Add a command keybind, then press the key you want to use.",
					enabledWhen = { profile.commandBindings.size < ProfilesFeature.MAX_COMMAND_BINDINGS },
				) { addCommandBinding() }
			}
			group("Loadouts") {
				note({ LOADOUTS_NOTE })
				for (slot in 1..ProfilesFeature.LOADOUT_SLOT_COUNT) {
					keybind(
						"Loadout $slot",
						{ loadoutKey(profile, slot) },
						{ _, value -> assignLoadoutKey(profile, slot, value) },
						::keyLabel,
						::keyFromInput,
						unboundValue = "",
						description = KEY_TOOLTIP,
						acceptsMouse = false,
						rejectMessage = KEY_REJECTED,
					)
					note({ loadoutNotes[slot] })
				}
			}
			group("Actions") {
				note({ ACTIONS_NOTE })
				for (action in ProfileAction.entries) {
					keybind(
						action.displayName,
						{ actionKey(profile, action) },
						{ _, value -> assignActionKey(profile, action, value) },
						::keyLabel,
						::keyFromInput,
						unboundValue = "",
						description = KEY_TOOLTIP,
						acceptsMouse = false,
						rejectMessage = KEY_REJECTED,
					)
					note({ actionNotes[action.ordinal] })
				}
			}
			group("Islands") {
				note({ islandHere })
				note({ ISLANDS_RETURN_NOTE })
				note({ islandConflict })
				for (island in ProfilesFeature.selectableIslands()) {
					toggle(WaypointFeature.islandDisplayName(island), { island.name in profile.autoIslands }, { _, _ -> toggleAutoIsland(profile, island) })
				}
			}
		}
	}

	/** Builds the form of the selection again, keeping the tab and scroll position. */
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
		commandTexts[binding]?.let(panel::focusTextLater)
	}

	// endregion

	// region Derived state

	/** Recomputes list rows, notes, subtitle and the skipped-on-save note after any change. */
	private fun refreshDerived() {
		blockingError = null
		nameIssues.clear()
		for (profile in profiles) {
			val nameIssue = nameIssue(profile)
			if (nameIssue != null) nameIssues[profile] = nameIssue
			val issue = nameIssue ?: profile.commandBindings.withIndex().firstNotNullOfOrNull { (bindingIndex, binding) ->
				commandIssue(binding)?.let { "Command keybind ${bindingIndex + 1}: $it" }
			}
			if (issue != null && blockingError == null) blockingError = "${displayName(profile)} · $issue"
			val item = itemFor(profile)
			item.title = displayName(profile)
			item.marker = if (profile.id == activeId) ACTIVE_MARKER else ""
			item.subtitleError = issue != null
			item.subtitle = if (issue != null) "Needs attention" else keySummary(profile)
		}
		list.invalidateText()
		caption = "PROFILES  ${profiles.size}/${ProfilesFeature.MAX_PROFILES}"
		val active = profiles.firstOrNull { it.id == activeId }
		setSubtitle(
			buildString {
				append(if (active != null) "Active: ${displayName(active)}" else "No active profile")
				if (!mod.config().profilesModuleEnabled) append(" · Profiles module is off")
			},
		)
		setIdleStatus(blockingError?.let { "Skipped when saving: $it" }.orEmpty(), error = true)
		refreshNotes()
	}

	private fun refreshNotes() {
		commandNotes.clear()
		commandErrors.clear()
		loadoutNotes.fill(null)
		actionNotes.fill(null)
		val profile = selectedProfile() ?: return
		val count = profile.commandBindings.size
		commandsSummary = when (count) {
			0 -> "No command keybinds yet."
			else -> "$count/${ProfilesFeature.MAX_COMMAND_BINDINGS} keybinds."
		}
		for (binding in profile.commandBindings) {
			val issue = commandIssue(binding)
			if (issue != null) {
				commandNotes[binding] = issue
				commandErrors[binding] = true
			} else {
				commandHint(profile, binding)?.let { commandNotes[binding] = it }
			}
		}
		for (slot in 1..ProfilesFeature.LOADOUT_SLOT_COUNT) loadoutNotes[slot] = loadoutHint(profile, slot)
		for (action in ProfileAction.entries) actionNotes[action.ordinal] = actionHint(profile, action)
		islandHere = "Becomes active when you arrive on a selected island. You are on: ${currentIslandName()}"
		islandConflict = islandConflictHint(profile)
	}

	private fun keySummary(profile: ActivityProfile): String {
		val keys = profile.commandBindings.count { it.key.isNotBlank() } + profile.loadoutBindings.size + profile.actionBindings.size
		return when (keys) {
			0 -> "No keys"
			1 -> "1 key"
			else -> "$keys keys"
		}
	}

	private fun nameIssue(profile: ActivityProfile): String? {
		if (profile.name.isBlank()) return "Enter a profile name."
		val lower = profile.name.lowercase(Locale.ROOT)
		if (profiles.any { it !== profile && it.name.lowercase(Locale.ROOT) == lower }) return "Another profile already uses this name."
		return null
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
		val key = loadoutKey(profile, slot)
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
		val key = actionKey(profile, action)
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

	/** Names the islands of [profile] that an earlier profile already claims; the earlier one wins there. */
	private fun islandConflictHint(profile: ActivityProfile): String? {
		val index = profiles.indexOf(profile)
		val conflicts = profile.autoIslands.mapNotNull { island ->
			profiles.take(index).firstOrNull { island in it.autoIslands }?.let { owner -> islandName(island) to displayName(owner) }
		}
		if (conflicts.isEmpty()) return null
		val (island, owner) = conflicts.first()
		val extra = if (conflicts.size > 1) " +${conflicts.size - 1}" else ""
		return "$island$extra is also on $owner, which is higher in the list and wins"
	}

	private fun currentIslandName(): String = LocationTracker.currentIsland
		.takeUnless { it == IslandType.NONE || it == IslandType.UNKNOWN }
		?.let(WaypointFeature::islandDisplayName)
		?: "unknown"

	private fun islandName(raw: String): String =
		IslandType.entries.firstOrNull { it.name == raw }?.let(WaypointFeature::islandDisplayName) ?: raw

	// endregion

	// region Edits

	private fun refreshList() {
		items.keys.retainAll(profiles.toSet())
		list.setItems(profiles.map(::itemFor))
	}

	private fun itemFor(profile: ActivityProfile): XclipsenNebulaList.Item = items.getOrPut(profile) {
		XclipsenNebulaList.Item(profile).also { it.tooltip = ROW_TOOLTIP }
	}

	private fun setActive(profile: ActivityProfile, on: Boolean) {
		activeId = when {
			on -> profile.id
			activeId == profile.id -> ""
			else -> activeId
		}
		setStatus(if (on) "${displayName(profile)} will be the active profile." else "No profile will be active.", error = false)
	}

	private fun toggleAutoIsland(profile: ActivityProfile, island: IslandType) {
		if (!profile.autoIslands.remove(island.name)) {
			profile.autoIslands += island.name
			val order = ProfilesFeature.selectableIslands().map(IslandType::name)
			profile.autoIslands.sortBy(order::indexOf)
		}
		clearStatus()
	}

	private fun createProfile() {
		if (profiles.size >= ProfilesFeature.MAX_PROFILES) {
			setStatus("The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached.", error = true)
			return
		}
		val profile = ActivityProfile().also {
			it.id = UUID.randomUUID().toString()
			it.name = nextProfileName()
		}
		profiles += profile
		if (activeId.isEmpty()) activeId = profile.id
		refreshList()
		selectItem(itemFor(profile))
		nameSetting?.let(panel::focusTextLater)
		setStatus("Created ${profile.name}. Type a name, then add keybinds.", error = false)
		refreshDerived()
	}

	private fun copyProfile() {
		val source = selectedProfile() ?: return
		if (profiles.size >= ProfilesFeature.MAX_PROFILES) {
			setStatus("The maximum of ${ProfilesFeature.MAX_PROFILES} profiles has been reached.", error = true)
			return
		}
		// Islands stay with the original; a copy claiming the same islands would never win them.
		val copy = source.copy().also {
			it.id = UUID.randomUUID().toString()
			it.name = copyName(source.name)
			it.autoIslands = mutableListOf()
		}
		profiles.add(selectedIndex() + 1, copy)
		refreshList()
		selectItem(itemFor(copy))
		setStatus("Copied ${displayName(source)} as ${copy.name}${if (source.autoIslands.isEmpty()) "" else " without its islands"}.", error = false)
		refreshDerived()
	}

	private fun deleteProfile() {
		val profile = selectedProfile() ?: return
		val index = selectedIndex()
		profiles.removeAt(index)
		if (activeId == profile.id) activeId = ""
		refreshList()
		val next = profiles.getOrNull(index.coerceAtMost(profiles.lastIndex))
		selectItem(next?.let(::itemFor), open = false)
		setStatus("Deleted ${displayName(profile)}.", error = false)
		refreshDerived()
	}

	private fun moveProfile(offset: Int) {
		val index = selectedIndex()
		val target = index + offset
		if (index !in profiles.indices || target !in profiles.indices) return
		profiles.add(target, profiles.removeAt(index))
		refreshList()
		list.ensureSelectedVisible()
		clearStatus()
		refreshDerived()
	}

	private fun addCommandBinding() {
		val profile = selectedProfile() ?: return
		if (profile.commandBindings.size >= ProfilesFeature.MAX_COMMAND_BINDINGS) {
			setStatus("The maximum of ${ProfilesFeature.MAX_COMMAND_BINDINGS} command keybinds has been reached.", error = true)
			return
		}
		val binding = ProfileCommandBinding()
		profile.commandBindings += binding
		rebuildForm()
		refreshDerived()
		commandKeys[binding]?.let(panel::startCapture)
	}

	private fun removeCommandBinding(binding: ProfileCommandBinding) {
		val profile = selectedProfile() ?: return
		profile.commandBindings.removeIf { it === binding }
		rebuildForm()
		setStatus("Keybind removed.", error = false)
		refreshDerived()
	}

	private fun assignLoadoutKey(profile: ActivityProfile, slot: Int, key: String) {
		profile.loadoutBindings.removeIf { it.loadoutSlot == slot }
		if (key.isBlank()) return
		profile.loadoutBindings += ProfileLoadoutBinding().also {
			it.loadoutSlot = slot
			it.key = key
		}
		profile.loadoutBindings.sortBy(ProfileLoadoutBinding::loadoutSlot)
	}

	private fun assignActionKey(profile: ActivityProfile, action: ProfileAction, key: String) {
		profile.actionBindings.removeIf { it.action == action.name }
		if (key.isBlank()) return
		profile.actionBindings += ProfileActionBinding().also {
			it.action = action.name
			it.key = key
		}
		profile.actionBindings.sortBy { ProfileAction.from(it.action)?.ordinal ?: 0 }
	}

	// endregion

	// region Persistence

	/**
	 * Saves the working copy unless it is unchanged. Incomplete parts (blank or duplicate names, half-filled or invalid
	 * command rows) do not block the save; normalization fixes or drops them, and the note goes to chat when closing.
	 */
	private fun persist(closing: Boolean): Boolean {
		if (snapshot() == savedSnapshot) return true
		refreshDerived()
		val skipped = blockingError
		val config = mod.config().copy()
		config.activityProfiles = profiles.map(::toSavedProfile).toMutableList()
		config.activeActivityProfileId = activeId
		ProfilesFeature.normalizeConfig(config)
		try {
			mod.saveAndApplyConfig(config)
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save profiles", exception)
			setStatus("Failed to save profiles.", error = true)
			return false
		}
		savedSnapshot = snapshot()
		notifyParentConfigChanged()
		if (skipped != null) {
			if (closing) {
				minecraft.player?.sendSystemMessage(Component.literal("Profiles: saved, but skipped $skipped").withStyle(ChatFormatting.YELLOW))
			} else {
				setStatus("Saved, but skipped $skipped", error = true)
			}
		}
		return true
	}

	private fun toSavedProfile(profile: ActivityProfile): ActivityProfile = ActivityProfile().also { saved ->
		saved.id = profile.id
		saved.name = ProfilesFeature.normalizeProfileName(profile.name)
		saved.commandBindings = profile.commandBindings
			.filterNot(::isEmptyBinding)
			.map { binding ->
				ProfileCommandBinding().also {
					it.key = binding.key
					it.command = ProfilesFeature.normalizeCommand(binding.command).orEmpty()
				}
			}
			.toMutableList()
		saved.loadoutBindings = profile.loadoutBindings.map(ProfileLoadoutBinding::copy).toMutableList()
		saved.actionBindings = profile.actionBindings.map(ProfileActionBinding::copy).toMutableList()
		saved.autoIslands = profile.autoIslands.toMutableList()
		saved.effectSetId = profile.effectSetId
	}

	private fun snapshot(): String = buildString {
		append(activeId.takeIf { id -> profiles.any { it.id == id } }.orEmpty()).append('\n')
		for (profile in profiles) {
			append(profile.id).append(SEPARATOR).append(profile.name).append(SEPARATOR).append(profile.effectSetId).append(SEPARATOR)
			for (binding in profile.commandBindings) {
				if (isEmptyBinding(binding)) continue
				append(binding.key).append('=').append(ProfilesFeature.normalizeCommand(binding.command) ?: binding.command.trim()).append(SEPARATOR)
			}
			append('\n')
			for (binding in profile.loadoutBindings.sortedBy(ProfileLoadoutBinding::loadoutSlot)) {
				append(binding.loadoutSlot).append('=').append(binding.key).append(SEPARATOR)
			}
			append('\n')
			for (binding in profile.actionBindings) {
				append(binding.action).append('=').append(binding.key).append(SEPARATOR)
			}
			append('\n')
			profile.autoIslands.forEach { append(it).append(SEPARATOR) }
			append('\n')
		}
	}

	private fun isEmptyBinding(binding: ProfileCommandBinding): Boolean = binding.key.isBlank() && binding.command.isBlank()

	// endregion

	// region Small helpers

	private fun selectedProfile(): ActivityProfile? = list.selected?.key as? ActivityProfile

	private fun selectedIndex(): Int = selectedProfile()?.let { selected -> profiles.indexOfFirst { it === selected } } ?: -1

	private fun loadoutKey(profile: ActivityProfile, slot: Int): String =
		profile.loadoutBindings.firstOrNull { it.loadoutSlot == slot }?.key.orEmpty()

	private fun actionKey(profile: ActivityProfile, action: ProfileAction): String =
		profile.actionBindings.firstOrNull { it.action == action.name }?.key.orEmpty()

	private fun displayName(profile: ActivityProfile): String = profile.name.ifBlank { "Unnamed profile" }

	private fun nameTaken(name: String): Boolean {
		val lower = name.lowercase(Locale.ROOT)
		return profiles.any { it.name.lowercase(Locale.ROOT) == lower }
	}

	private fun nextProfileName(): String {
		var number = profiles.size + 1
		while (nameTaken("Profile $number")) number++
		return "Profile $number"
	}

	private fun copyName(source: String): String {
		val base = source.ifBlank { "Profile" }
		var number = 1
		while (true) {
			val suffix = if (number == 1) " Copy" else " Copy $number"
			val candidate = ProfilesFeature.normalizeProfileName(takeCodePoints(base, ProfilesFeature.MAX_PROFILE_NAME_LENGTH - suffix.length).trimEnd() + suffix)
			if (!nameTaken(candidate)) return candidate
			number++
		}
	}

	private fun takeCodePoints(value: String, maximum: Int): String {
		if (value.codePointCount(0, value.length) <= maximum) return value
		return value.substring(0, value.offsetByCodePoints(0, maximum.coerceAtLeast(0)))
	}

	// endregion

	private companion object {
		val LOGGER: Logger = LoggerFactory.getLogger("XclipsenProfilesScreen")
		val ROW_TOOLTIP: Component = Component.literal("Double-click to make this profile active.")
		const val SEPARATOR = '\u0000'
		const val ACTIVE_MARKER = "ACTIVE"
		const val UNBOUND_LABEL = "Click to bind"
		const val ACTIVE_DESCRIPTION = "Only one profile is active at a time. Its keybinds work on Hypixel SkyBlock while the Profiles module is " +
			"enabled. Double-click a profile in the list to activate it."
		const val KEY_TOOLTIP = "Click, then press a key. Right-click or Backspace clears it."
		const val KEY_REJECTED = "Use a regular keyboard key. Enter and Tab are reserved; Esc cancels."
		const val COMMANDS_NOTE = "Sends the command when you press the key with no menu open."
		const val LOADOUTS_NOTE = "Equips the loadout while page 1 of the Loadouts menu is open."
		const val ACTIONS_NOTE = "Runs the mod action when you press the key with no menu open."
		const val ISLANDS_RETURN_NOTE = "On an island without a profile, the one you had before comes back."
	}
}
