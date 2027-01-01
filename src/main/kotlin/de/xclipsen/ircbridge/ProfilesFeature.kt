package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.effects.ParticleManagerFeature
import de.xclipsen.ircbridge.effects.SoundManagerFeature
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale
import java.util.UUID

object ProfilesFeature {
	const val MAX_PROFILES = 32
	const val MAX_PROFILE_NAME_LENGTH = 32
	const val MAX_COMMAND_BINDINGS = 32
	const val MAX_COMMAND_LENGTH = 256
	const val LOADOUT_SLOT_COUNT = 12

	private val loadoutTitlePattern = Regex("^\\((\\d{1,2})/(\\d{1,2})\\) Loadouts$")
	private val swapMenuTitlePattern = Regex("\\((\\d+)/(\\d+)\\) (Armor Sets|Equipment Sets|Loadouts)")
	private val keyNamePattern = Regex("^key\\.keyboard\\.[a-z0-9._-]{1,48}$")
	private val whitespacePattern = Regex("\\s+")
	private val loadoutMenuIndices = intArrayOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43)
	private val reservedKeyCodes = setOf(
		InputConstants.KEY_ESCAPE,
		InputConstants.KEY_BACKSPACE,
		InputConstants.KEY_DELETE,
		InputConstants.KEY_RETURN,
		InputConstants.KEY_TAB,
	)

	private val logger = LoggerFactory.getLogger(ProfilesFeature::class.java)

	/** Mirrors the server's chat/command spam counter so simultaneous keybind commands never risk a spam kick. */
	private var commandSpamScore = 0

	// Shizo's SwapCloseGuard state; the open-screen check runs on the network thread.
	@Volatile
	private var clientTick = 0L
	@Volatile
	private var suppressReopenUntilClientTick = -1L
	@Volatile
	private var clearScreenNextTick = false
	/** Until this client tick, the next Loadouts menu is dropped once: the one a cancelled macro swap asked for. */
	@Volatile
	private var dropRequestedMenuUntilClientTick = -1L
	/** Whether the player had a server menu open at the last client tick; read by the open-screen check on the network thread. */
	@Volatile
	private var containerScreenOpen = false

	// Loadout keys pressed after the /loadouts keybind but before the menu is ready are held here instead of the hotbar.
	private var loadoutsMenuExpectedUntilMs = 0L
	private var loadoutsMenuSeen = false
	private var queuedLoadoutSlot = 0
	private var queuedLoadoutReadyTicks = 0
	private var lastFeedbackKey = ""
	private var lastFeedbackAt = 0L
	@Volatile
	private var lastAutoCloseState = "idle"
	private var lastConfirmationSource = "none"
	private var lastConfirmationText = "none"
	// The island the auto-swap last reacted to; cleared on world change so every arrival on an island counts.
	private var lastAutoSwapIsland = IslandType.NONE
	private var lastAutoSwapState = "idle"
	// A macro's loadout swap before its start; see equipLoadoutForMacro.
	private var macroLoadout: MacroLoadoutRequest? = null
	private var lastMacroLoadoutState = "idle"
	/** The first lore lines of the slot a macro's swap gave up on, for `/xclipsen dev profiles status`. */
	private var lastMacroLoadoutLore = "none"

	fun normalizeConfig(config: BridgeConfig) {
		val seenIds = hashSetOf<String>()
		val seenNames = hashSetOf<String>()
		val claimedIslands = hashSetOf<String>()
		val normalizedProfiles = mutableListOf<ActivityProfile>()
		for (rawProfile in (config.activityProfiles ?: mutableListOf()).take(MAX_PROFILES)) {
			val profile = rawProfile ?: continue
			var id = profile.id.trim()
			if (!isValidUuid(id) || !seenIds.add(id.lowercase(Locale.ROOT))) {
				do {
					id = UUID.randomUUID().toString()
				} while (!seenIds.add(id))
			}

			var name = normalizeProfileName(profile.name)
			if (name.isBlank()) name = "Profile"
			name = uniqueProfileName(name, seenNames)
			seenNames += name.lowercase(Locale.ROOT)

			// Duplicate commands and shared keys are allowed; bindings on one key run in list order.
			val normalizedCommands = mutableListOf<ProfileCommandBinding>()
			for (rawBinding in (profile.commandBindings ?: mutableListOf()).take(MAX_COMMAND_BINDINGS)) {
				val binding = rawBinding ?: continue
				val key = normalizeKeyName(binding.key) ?: continue
				val command = normalizeCommand(binding.command) ?: continue
				normalizedCommands += ProfileCommandBinding().also {
					it.key = key
					it.command = command
				}
			}

			// One binding per slot; a key may be shared, and the lowest slot wins at runtime because bindings are sorted by slot.
			val loadoutSlots = hashSetOf<Int>()
			val normalizedLoadouts = mutableListOf<ProfileLoadoutBinding>()
			for (rawBinding in (profile.loadoutBindings ?: mutableListOf())) {
				val binding = rawBinding ?: continue
				val key = normalizeKeyName(binding.key) ?: continue
				if (binding.loadoutSlot !in 1..LOADOUT_SLOT_COUNT) continue
				if (!loadoutSlots.add(binding.loadoutSlot)) continue
				normalizedLoadouts += ProfileLoadoutBinding().also {
					it.loadoutSlot = binding.loadoutSlot
					it.key = key
				}
			}

			// One binding per action; a key may be shared with commands or loadouts.
			val seenActions = hashSetOf<ProfileAction>()
			val normalizedActions = mutableListOf<ProfileActionBinding>()
			for (rawBinding in (profile.actionBindings ?: mutableListOf())) {
				val binding = rawBinding ?: continue
				val key = normalizeKeyName(binding.key) ?: continue
				val action = ProfileAction.from(binding.action) ?: continue
				if (!seenActions.add(action)) continue
				normalizedActions += ProfileActionBinding().also {
					it.action = action.name
					it.key = key
				}
			}

			// An island belongs to one profile; the first one in the list always won it.
			val autoIslands = (profile.autoIslands ?: mutableListOf()).filterNotNull().toSet()
			// A profile whose sound and particle set was deleted goes back to Default.
			val effectSetId = profile.effectSetId.orEmpty().takeIf { set -> config.effectSets.any { it.id == set } }.orEmpty()
			normalizedProfiles += ActivityProfile().also {
				it.effectSetId = effectSetId
				it.id = id
				it.name = name
				it.commandBindings = normalizedCommands
				it.loadoutBindings = normalizedLoadouts.sortedBy(ProfileLoadoutBinding::loadoutSlot).toMutableList()
				it.actionBindings = normalizedActions.sortedBy { binding -> ProfileAction.from(binding.action)?.ordinal ?: 0 }.toMutableList()
				it.autoIslands = selectableIslands().map(IslandType::name).filterTo(mutableListOf()) { island -> island in autoIslands && claimedIslands.add(island) }
			}
		}
		config.activityProfiles = normalizedProfiles
		config.activeActivityProfileId = config.activeActivityProfileId
			.takeIf { activeId -> normalizedProfiles.any { it.id == activeId } }
			.orEmpty()
		// A deleted profile ends the island detour: keep whatever is active instead of returning to nothing.
		val returnId = config.activityProfileReturnId.orEmpty()
		val autoId = config.activityProfileAutoId.orEmpty()
		val detourValid = autoId.isNotEmpty() && normalizedProfiles.any { it.id == autoId } &&
			(returnId.isEmpty() || normalizedProfiles.any { it.id == returnId })
		config.activityProfileReturnId = if (detourValid) returnId else ""
		config.activityProfileAutoId = if (detourValid) autoId else ""
	}

	fun onConfigChanged(config: BridgeConfig) {
		clearLoadoutQueue()
		lastAutoCloseState = "config-changed"
	}

	fun onKeyPress(input: KeyEvent): Boolean {
		val client = Minecraft.getInstance()
		val mod = XclipsenIrcBridgeClient.instance ?: return false
		val config = mod.config()
		if (!config.profilesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) return false
		val profile = activeProfile(config) ?: return false
		val keyName = InputConstants.getKey(input).name
		if (normalizeKeyName(keyName) == null) return false

		val screen = client.gui.screen()
		// While a macro's swap waits for its menu, a loadout key does nothing (not even switch the hotbar slot), unless it
		// is also a Minecraft key mapping (e.g. the macro's own toggle, which cancels the start).
		if (screen == null && macroLoadout?.phase == MacroLoadoutPhase.WAIT_FOR_MENU && profile.loadoutBindings.any { it.key == keyName }) {
			val otherMapping = client.options.keyMappings.any { it.saveString() == keyName && !it.name.startsWith(HOTBAR_MAPPING_PREFIX) }
			if (!otherMapping) return true
		}
		if (screen == null && macroLoadout == null && isAwaitingLoadoutsMenu()) {
			val queued = profile.loadoutBindings.firstOrNull { it.key == keyName }
			if (queued != null) {
				queueLoadout(queued.loadoutSlot)
				return true
			}
		}
		if (screen == null) {
			val commands = profile.commandBindings.asSequence()
				.take(MAX_COMMAND_BINDINGS)
				.filter { it.key == keyName }
				.mapNotNull { normalizeCommand(it.command) }
				.toList()
			// The macro's swap has its own /loadouts on the way: such a key does nothing at all meanwhile.
			if (macroLoadout != null && commands.any(::isLoadoutsCommand)) {
				feedback("macro-swap-running", "Profiles skipped this keybind while a macro equips its loadout.")
				return true
			}
			val actions = profile.actionBindings.filter { it.key == keyName }.mapNotNull { ProfileAction.from(it.action) }
			actions.forEach { runAction(client, it) }
			if (commands.isEmpty() || client.player?.connection == null) return actions.isNotEmpty()
			val cost = commands.size * COMMAND_SPAM_COST
			if (commandSpamScore + cost > COMMAND_SPAM_LIMIT) {
				feedback("commands-throttled", "Profiles skipped this keybind so Hypixel does not kick you for command spam. Wait a moment.")
				return true
			}
			commandSpamScore += cost
			if (commands.any(::isLoadoutsCommand)) expectLoadoutsMenu()
			// All commands of one press go out together, in list order.
			val connection = client.player?.connection ?: return true
			commands.forEach(connection::sendCommand)
			return true
		}

		val loadoutScreen = screen as? AbstractContainerScreen<*> ?: return false
		val binding = profile.loadoutBindings.firstOrNull { it.key == keyName } ?: return false
		// A macro's swap owns the Loadouts menu it opened: the key does nothing there instead of clicking another slot.
		if (macroLoadout != null && isLoadoutsMenuOpen(client)) return true
		return handleLoadoutBinding(client, loadoutScreen, binding.loadoutSlot, config)
	}

	private fun runAction(client: Minecraft, action: ProfileAction) {
		when (action) {
			ProfileAction.ETHERWARP_WAYPOINT -> EtherwarpWaypointAssist.trigger(client)
		}
	}

	/** Records the last "You equipped ...!" confirmation for diagnostics; closing no longer waits for it. */
	fun onIncomingGameMessage(message: Component, overlay: Boolean, source: String = "game") {
		if (overlay) return
		val normalized = normalizeVisibleText(message.string)
		if (!normalized.startsWith(EQUIPPED_PREFIX, ignoreCase = true) || !normalized.endsWith('!')) return
		lastConfirmationSource = source
		lastConfirmationText = takeCodePoints(normalized, MAX_DIAGNOSTIC_MESSAGE_LENGTH)
		// Only a line naming the loadout a macro just clicked confirms that click (the slot name may carry a prefix the line
		// leaves out, or the other way round); another one is kept for the failure message.
		val request = macroLoadout?.takeIf { it.phase == MacroLoadoutPhase.WAIT_FOR_CONFIRMATION } ?: return
		val equipped = normalized.substring(EQUIPPED_PREFIX.length, normalized.length - 1).trim()
		if (LoadoutLore.namesMatch(equipped, request.loadoutName)) request.confirmed = true else request.otherEquipped = equipped
	}

	/** A /loadouts the player or a keybind sends is wanted: an earlier cancelled swap must not drop its menu. */
	fun onOutgoingCommand(command: String) {
		if (isLoadoutsCommand(command)) dropRequestedMenuUntilClientTick = -1L
	}

	fun onStartClientTick() {
		clientTick++
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (commandSpamScore > 0) commandSpamScore--
		if (clearScreenNextTick) {
			clearScreenNextTick = false
			// Shizo clears whatever screen is open one tick after dropping a reopened swap menu.
			if (client.gui.screen() != null) client.gui.setScreen(null)
		}
		// The menu a cancelled swap asked for can get past the drop on the network thread when it was already queued for the
		// client at the cancel: with no server menu open the tick before, it is closed here instead.
		if (clientTick <= dropRequestedMenuUntilClientTick && !containerScreenOpen && isLoadoutsMenuOpen(client)) {
			dropRequestedMenuUntilClientTick = -1L
			closeLoadoutsMenu(client)
			lastAutoCloseState = "closed-cancelled-request"
		}
		// The own inventory is no server menu: a late Loadouts menu dropped over it leaves nothing out of step.
		containerScreenOpen = client.gui.screen().let { it is AbstractContainerScreen<*> && it !is InventoryScreen }
		endLoadoutsMenuWaitOnClose(client)
		processQueuedLoadout(client, config)
		processMacroLoadout(client)
		processIslandAutoSwap(client, config)
	}

	/**
	 * Shizo's SwapCloseGuard, called for every incoming open-screen packet on the network thread: while armed, a reopened
	 * equipment, armor, or loadout menu is dropped and the server is told it was closed, so both sides agree nothing is open.
	 */
	fun shouldSuppressOpenScreen(packet: ClientboundOpenScreenPacket): Boolean {
		val title = packet.title.string
		if (clientTick <= dropRequestedMenuUntilClientTick && !containerScreenOpen && loadoutTitlePattern.matches(normalizeVisibleText(title))) {
			dropRequestedMenuUntilClientTick = -1L
			// The menu never opens on the client, so the screen the player has open stays.
			Minecraft.getInstance().connection?.send(ServerboundContainerClosePacket(packet.containerId))
			lastAutoCloseState = "dropped-cancelled-request:${packet.containerId}"
			return true
		}
		if (!isReopenGuardArmed()) return false
		if (!title.contains(EQUIPMENT_MENU_TITLE) && !swapMenuTitlePattern.containsMatchIn(title)) return false
		Minecraft.getInstance().connection?.send(ServerboundContainerClosePacket(packet.containerId))
		clearScreenNextTick = true
		lastAutoCloseState = "suppressed-reopen:${packet.containerId}"
		return true
	}

	/** [reason] ends a macro's loadout swap that is still waiting. */
	fun resetRuntimeState(reason: String = "the world changed") {
		finishMacroLoadout(reason)
		dropRequestedMenuUntilClientTick = -1L
		suppressReopenUntilClientTick = -1L
		clearScreenNextTick = false
		clearLoadoutQueue()
		lastFeedbackKey = ""
		lastFeedbackAt = 0L
		lastAutoCloseState = "reset"
		lastConfirmationSource = "none"
		lastConfirmationText = "none"
		lastAutoSwapIsland = IslandType.NONE
		lastAutoSwapState = "reset"
	}

	fun activeProfile(config: BridgeConfig = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()): ActivityProfile? =
		config.activityProfiles.firstOrNull { it.id == config.activeActivityProfileId }

	fun selectableIslands(): List<IslandType> = WaypointFeature.selectableIslands()

	/** The profile that becomes active on [island]. */
	fun autoProfileFor(config: BridgeConfig, island: IslandType): ActivityProfile? =
		config.activityProfiles.firstOrNull { island.name in it.autoIslands }

	fun normalizeProfileName(value: String?): String = takeCodePoints(
		normalizeVisibleText(value.orEmpty()),
		MAX_PROFILE_NAME_LENGTH,
	)

	fun normalizeCommand(value: String?): String? {
		val raw = value.orEmpty().trim().removePrefix("/").trim()
		if (raw.isBlank() || raw.length > MAX_COMMAND_LENGTH || raw.any(Char::isISOControl)) return null
		if (raw.startsWith('/')) return null
		if (';' in raw || "&&" in raw || "||" in raw) return null
		if (raw.substringBefore(' ').equals("xclipsen", ignoreCase = true)) return null
		return raw
	}

	fun normalizeKeyName(value: String?): String? {
		val name = value.orEmpty().trim().lowercase(Locale.ROOT)
		if (!keyNamePattern.matches(name)) return null
		val key = runCatching { InputConstants.getKey(name) }.getOrNull() ?: return null
		if (key == InputConstants.UNKNOWN || key.type != InputConstants.Type.KEYBOARD || key.value in reservedKeyCodes) return null
		return key.name
	}

	fun keyName(input: KeyEvent): String? = normalizeKeyName(InputConstants.getKey(input).name)

	fun keyDisplayName(keyName: String): String = runCatching {
		InputConstants.getKey(keyName).displayName.string
	}.getOrDefault("Unbound")

	fun conflictingMappings(keyName: String): List<String> {
		val client = Minecraft.getInstance()
		return client.options.keyMappings
			.filter { it.saveString() == keyName }
			.map { Component.translatable(it.name).string }
			.distinct()
			.sorted()
	}

	fun statusLine(config: BridgeConfig = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()): String {
		val active = activeProfile(config)
		return "enabled=${config.profilesModuleEnabled}, skyblock=${LocationTracker.isOnHypixelSkyBlock}, " +
			"active=${active?.name ?: "none"}, profiles=${config.activityProfiles.size}, " +
			"commands=${active?.commandBindings?.size ?: 0}, loadouts=${active?.loadoutBindings?.size ?: 0}, actions=${active?.actionBindings?.size ?: 0}, " +
			"commandSpamScore=$commandSpamScore/$COMMAND_SPAM_LIMIT, " +
			"hud=${config.profilesHudEnabled}, autoClose=${config.profilesAutoCloseLoadoutMenu}, preventReopen=${config.profilesPreventLoadoutReopen}, " +
			"reopenGuard=${if (suppressReopenUntilClientTick >= clientTick) suppressReopenUntilClientTick - clientTick else 0}t, " +
			"queuedLoadout=$queuedLoadoutSlot, awaitingLoadouts=${isAwaitingLoadoutsMenu()}, " +
			"autoCloseState=$lastAutoCloseState, lastConfirmation=$lastConfirmationSource:$lastConfirmationText, " +
			"island=${LocationTracker.currentIsland}, autoProfile=${autoProfileFor(config, LocationTracker.currentIsland)?.name ?: "none"}, " +
			"autoSwapState=$lastAutoSwapState, macroLoadout=${macroLoadout?.let { "${it.phase}:${it.slot}" } ?: lastMacroLoadoutState}, " +
			"macroLoadoutLore=$lastMacroLoadoutLore, " +
			"returnTo=${if (config.activityProfileAutoId.isEmpty()) "none" else config.activityProfiles.firstOrNull { it.id == config.activityProfileReturnId }?.name ?: "no profile"}"
	}

	private sealed interface LoadoutTarget {
		data object NotLoadoutMenu : LoadoutTarget
		data class Ready(val menuIndex: Int) : LoadoutTarget
		/** The slot offers no equip click because it is the loadout already worn. */
		data object AlreadyEquipped : LoadoutTarget
		/** [retryable] failures can clear up once Hypixel has sent the menu content. */
		data class Blocked(val key: String, val message: String, val retryable: Boolean = false) : LoadoutTarget
	}

	private fun handleLoadoutBinding(
		client: Minecraft,
		screen: AbstractContainerScreen<*>,
		loadoutSlot: Int,
		config: BridgeConfig,
	): Boolean {
		return when (val target = resolveLoadoutTarget(client, screen, loadoutSlot)) {
			LoadoutTarget.NotLoadoutMenu -> false
			LoadoutTarget.AlreadyEquipped -> {
				feedback("equipped-$loadoutSlot", "Loadout slot $loadoutSlot is already equipped.", ChatFormatting.GRAY)
				if (config.profilesAutoCloseLoadoutMenu) closeLoadoutsMenu(client)
				true
			}
			is LoadoutTarget.Blocked -> {
				// A key pressed right after the menu opened waits for the content instead of failing.
				if (target.retryable && isAwaitingLoadoutsMenu()) queueLoadout(loadoutSlot) else feedback(target.key, target.message)
				true
			}
			is LoadoutTarget.Ready -> {
				clickLoadout(client, screen, loadoutSlot, target.menuIndex, config)
				true
			}
		}
	}

	/** Every safety check before a loadout click; used by direct key presses and by queued presses alike. */
	private fun resolveLoadoutTarget(client: Minecraft, screen: AbstractContainerScreen<*>, loadoutSlot: Int): LoadoutTarget {
		val titleMatch = loadoutTitlePattern.matchEntire(normalizeVisibleText(screen.title.string)) ?: return LoadoutTarget.NotLoadoutMenu
		val page = titleMatch.groupValues[1].toIntOrNull() ?: return LoadoutTarget.NotLoadoutMenu
		val totalPages = titleMatch.groupValues[2].toIntOrNull() ?: return LoadoutTarget.NotLoadoutMenu
		if (page !in 1..totalPages || totalPages !in 1..12) return LoadoutTarget.NotLoadoutMenu
		if (page != 1) return LoadoutTarget.Blocked("page", "Profiles loadout keybinds currently work on Loadouts page 1 only.")

		val player = client.player ?: return LoadoutTarget.Blocked("no-player", "Loadout slot $loadoutSlot could not be clicked.")
		val menu = screen.menu
		if (!isSafePageOneLoadoutScreen(client, screen)) {
			return LoadoutTarget.Blocked("invalid-menu", "Profiles blocked this keybind because the Loadouts menu did not match the safe layout.")
		}

		val menuIndex = loadoutMenuIndices.getOrNull(loadoutSlot - 1)
			?: return LoadoutTarget.Blocked("invalid-binding", "This loadout binding is invalid. Reconfigure it in Profiles.")
		val slot = menu.slots.getOrNull(menuIndex)
		val slotOffset = loadoutSlot - 1
		val expectedX = 98 + (slotOffset % 3) * 18
		val expectedY = 36 + (slotOffset / 3) * 18
		if (slot == null || slot.container === player.inventory || slot.containerSlot != menuIndex || slot.x != expectedX || slot.y != expectedY) {
			return LoadoutTarget.Blocked("missing-slot-$loadoutSlot", "Loadout slot $loadoutSlot is not available.")
		}
		if (slot.item.isEmpty) {
			return LoadoutTarget.Blocked("missing-slot-$loadoutSlot", "Loadout slot $loadoutSlot is not available.", retryable = true)
		}
		val lore = slot.item.get(DataComponents.LORE)?.lines().orEmpty().map { normalizeVisibleText(it.string) }
		val kind = LoadoutLore.of(lore)
		// The worn loadout has no equip line; its lore says it is equipped instead.
		if (kind == LoadoutLore.WORN) return LoadoutTarget.AlreadyEquipped
		if (kind != LoadoutLore.EQUIPPABLE) {
			return LoadoutTarget.Blocked("not-configured-$loadoutSlot", "Loadout slot $loadoutSlot is not configured or cannot be equipped.", retryable = true)
		}
		if (normalizeVisibleText(slot.item.hoverName.string).isBlank()) {
			return LoadoutTarget.Blocked("missing-name-$loadoutSlot", "Profiles blocked this keybind because the loadout name was missing.", retryable = true)
		}
		return LoadoutTarget.Ready(menuIndex)
	}

	/** One left click on the validated slot; [close] closes the menu right after it. False when there was nothing to click with. */
	private fun clickLoadout(
		client: Minecraft,
		screen: AbstractContainerScreen<*>,
		loadoutSlot: Int,
		menuIndex: Int,
		config: BridgeConfig,
		close: Boolean = config.profilesAutoCloseLoadoutMenu,
	): Boolean {
		val player = client.player ?: return false
		val gameMode = client.gameMode
		if (gameMode == null) {
			feedback("no-game-mode", "Loadout slot $loadoutSlot could not be clicked.")
			return false
		}
		loadoutsMenuExpectedUntilMs = 0L
		gameMode.handleContainerInput(screen.menu.containerId, menuIndex, 0, ContainerInput.PICKUP, player)
		lastAutoCloseState = "clicked:$loadoutSlot"
		if (close) {
			// Like Shizo's Loadout Keybinds: close right after the click, then arm the reopen guard.
			closeLoadoutsMenu(client)
			lastAutoCloseState = "closed-after-click:$loadoutSlot"
			if (config.profilesPreventLoadoutReopen) armReopenGuard()
		}
		return true
	}

	private fun closeLoadoutsMenu(client: Minecraft) {
		client.player?.closeContainer()
		// Vanilla sets missTime to 10000 every tick a screen is open, so a farming key held through the swap (e.g. a
		// SkyHanni garden keybind or Mousemat Farming Keybinds, whose held keys are event-tracked through the menu)
		// would not break blocks again until released; clearing it resumes the held key.
		client.missTime = 0
	}

	/** The wait ends once the menu was open and is closed again (e.g. after a click by hand), so the keys reach the hotbar right away. */
	private fun endLoadoutsMenuWaitOnClose(client: Minecraft) {
		if (loadoutsMenuExpectedUntilMs == 0L) return
		if (isLoadoutsMenuOpen(client)) loadoutsMenuSeen = true else if (loadoutsMenuSeen) clearLoadoutQueue()
	}

	private fun processQueuedLoadout(client: Minecraft, config: BridgeConfig?) {
		val loadoutSlot = queuedLoadoutSlot
		if (loadoutSlot == 0) return
		// A macro's swap owns the Loadouts menu.
		if (config == null || !config.profilesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock || macroLoadout != null) {
			clearLoadoutQueue()
			return
		}
		if (System.currentTimeMillis() > loadoutsMenuExpectedUntilMs) {
			clearLoadoutQueue()
			feedback("queue-expired", "The Loadouts menu did not open in time, so the queued loadout key was dropped.")
			return
		}
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return
		when (val target = resolveLoadoutTarget(client, screen, loadoutSlot)) {
			LoadoutTarget.NotLoadoutMenu -> Unit
			LoadoutTarget.AlreadyEquipped -> {
				clearLoadoutQueue()
				feedback("equipped-$loadoutSlot", "Loadout slot $loadoutSlot is already equipped.", ChatFormatting.GRAY)
				if (config.profilesAutoCloseLoadoutMenu) closeLoadoutsMenu(client)
			}
			is LoadoutTarget.Blocked -> if (!target.retryable) {
				clearLoadoutQueue()
				feedback(target.key, target.message)
			}
			is LoadoutTarget.Ready -> {
				// Wait a couple of ticks after the content is ready (Shizo's default delay is 2) so the click is never instant.
				queuedLoadoutReadyTicks++
				if (queuedLoadoutReadyTicks < QUEUED_CLICK_DELAY_TICKS) return
				clearLoadoutQueue()
				clickLoadout(client, screen, loadoutSlot, target.menuIndex, config)
			}
		}
	}

	/**
	 * A macro's "Profile on Start": [profileId] becomes the active profile as if picked by hand, which also ends an island
	 * detour, and chat says so. Returns the profile (also when it was active already), or null when no profile has that id
	 * or the Profiles module is off (its profiles do nothing then).
	 */
	fun activateProfileForMacro(config: BridgeConfig, profileId: String): ActivityProfile? {
		if (!config.profilesModuleEnabled) return null
		val profile = config.activityProfiles.firstOrNull { it.id == profileId } ?: return null
		if (config.activeActivityProfileId == profile.id) {
			// Active through an island detour: it is the macro's pick now, so leaving the island does not swap back.
			if (config.activityProfileAutoId.isNotEmpty()) {
				endDetour(config)
				saveSwap()
			}
			return profile
		}
		config.activeActivityProfileId = profile.id
		endDetour(config)
		clearLoadoutQueue()
		saveSwap()
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("Profiles: ").withStyle(ChatFormatting.GRAY)
				.append(Component.literal(profile.name).withStyle(ChatFormatting.AQUA))
				.append(Component.literal(" is now active.").withStyle(ChatFormatting.GRAY)),
		)
		return profile
	}

	/**
	 * A macro's "Loadout on Start": once no screen is open, sends `/loadouts` (within the command spam budget), clicks
	 * page-one [loadoutSlot] through the same checks as a loadout key, closes the menu and waits for Hypixel's "You
	 * equipped" line and a few ticks for the hotbar. [onDone] runs once on the client tick: null when the loadout is on
	 * (also when it was worn already, which the menu shows), else the reason, a sentence. A screen that is no menu (chat,
	 * pause menu, Macro Launcher, ClickGUI) pauses the wait; after the click, any open screen does; 10 s in all end it.
	 * A new request ends a running one with a failure.
	 */
	fun equipLoadoutForMacro(loadoutSlot: Int, onDone: (String?) -> Unit) {
		finishMacroLoadout("another start replaced it")
		if (loadoutSlot !in 1..LOADOUT_SLOT_COUNT) {
			onDone("Loadout slot $loadoutSlot does not exist.")
			return
		}
		clearLoadoutQueue()
		macroLoadout = MacroLoadoutRequest(loadoutSlot, onDone)
	}

	/**
	 * Drops the macro's loadout swap without calling its callback (the player cancelled the start). True when the loadout
	 * click had already gone out, so the loadout changes anyway.
	 */
	fun cancelMacroLoadout(): Boolean {
		val request = macroLoadout ?: return false
		macroLoadout = null
		lastMacroLoadoutState = "cancelled:${request.slot}"
		val menuArrived = request.menuSeen || isLoadoutsMenuOpen(Minecraft.getInstance())
		closeRequestedMenu(request)
		// After the click, Hypixel may still reopen the menu, as during the swap.
		if (request.clicked) armReopenGuard()
		// The menu the cancelled swap asked for may still come; a menu the player opens from another menu or with their own
		// /loadouts is never dropped.
		if (request.commandSent && request.phase == MacroLoadoutPhase.WAIT_FOR_MENU && !menuArrived) {
			dropRequestedMenuUntilClientTick = clientTick + MACRO_STEP_TIMEOUT_TICKS
		}
		return request.clicked
	}

	/** After /loadouts went out for [request]: closes its menu if it is open. */
	private fun closeRequestedMenu(request: MacroLoadoutRequest) {
		if (!request.commandSent) return
		val client = Minecraft.getInstance()
		if (isLoadoutsMenuOpen(client)) closeLoadoutsMenu(client)
	}

	private enum class MacroLoadoutPhase { WAIT_FOR_NO_SCREEN, WAIT_FOR_MENU, WAIT_FOR_CONFIRMATION, SETTLE }

	private class MacroLoadoutRequest(val slot: Int, val onDone: (String?) -> Unit) {
		var phase = MacroLoadoutPhase.WAIT_FOR_NO_SCREEN
			private set
		var phaseTicks = 0
		/** All ticks since the request, paused or not: the start must not happen long after the player asked for it. */
		var totalTicks = 0
		var readyTicks = 0
		var commandSent = false
		var menuSeen = false
		/** The loadout click went out (not set when the menu showed the loadout as worn). */
		var clicked = false
		var confirmed = false
		/** The item ids of hotbar and armour right before the click; changed ids confirm a swap whose chat line did not come. */
		var gearBefore: List<String> = emptyList()
		/** The clicked slot's name, which Hypixel's "You equipped <name>!" line repeats. */
		var loadoutName = ""
		/** The name of an equip line during the wait that did not name the clicked loadout. */
		var otherEquipped = ""
		/** The last retryable problem of the slot, reported if the menu content never becomes clickable. */
		var problem: String? = null

		fun enter(next: MacroLoadoutPhase) {
			phase = next
			phaseTicks = 0
		}
	}

	private fun processMacroLoadout(client: Minecraft) {
		val request = macroLoadout ?: return
		val player = client.player
		if (player == null || !LocationTracker.isOnHypixelSkyBlock) return finishMacroLoadout("you are not on SkyBlock")
		val screen = client.gui.screen()
		// Before /loadouts a screen that is no menu (chat, pause menu, Macro Launcher, ClickGUI) only pauses the swap (a menu
		// counts against its time); once the loadout is on, any screen does, as the macro starts only with none open. The
		// whole swap still ends after MACRO_SWAP_DEADLINE_TICKS.
		val counts = when (request.phase) {
			MacroLoadoutPhase.WAIT_FOR_NO_SCREEN -> screen == null || screen is AbstractContainerScreen<*>
			MacroLoadoutPhase.SETTLE -> screen == null || isSwapMenuOpen(client)
			else -> true
		}
		if (counts) request.phaseTicks++
		if (++request.totalTicks > MACRO_SWAP_DEADLINE_TICKS) {
			return finishMacroLoadout(if (screen != null) "a screen stayed open too long; start it again" else "it took too long; start it again")
		}
		when (request.phase) {
			MacroLoadoutPhase.WAIT_FOR_NO_SCREEN -> {
				if (request.phaseTicks > MACRO_STEP_TIMEOUT_TICKS) {
					return finishMacroLoadout(if (screen != null) "close the open menu first" else "too many commands were sent just now")
				}
				// The player has the Loadouts menu open already: use its page 1, the only one the click is checked on.
				if (isLoadoutsMenuOpen(client)) {
					if (currentRecognizedLoadoutScreen(client) == null) return finishMacroLoadout("go back to Loadouts page 1 or close the menu first")
					return request.enter(MacroLoadoutPhase.WAIT_FOR_MENU)
				}
				if (screen != null || commandSpamScore + COMMAND_SPAM_COST > COMMAND_SPAM_LIMIT) return
				commandSpamScore += COMMAND_SPAM_COST
				// A reopen guard still armed from a loadout key, or the drop of an earlier cancelled swap, would drop this menu.
				suppressReopenUntilClientTick = -1L
				dropRequestedMenuUntilClientTick = -1L
				request.commandSent = true
				player.connection.sendCommand(LOADOUTS_COMMAND)
				request.enter(MacroLoadoutPhase.WAIT_FOR_MENU)
			}
			MacroLoadoutPhase.WAIT_FOR_MENU -> {
				if (request.phaseTicks > MACRO_STEP_TIMEOUT_TICKS) {
					return finishMacroLoadout(request.problem ?: "the Loadouts menu did not open in time")
				}
				val container = screen as? AbstractContainerScreen<*>
				if (container == null) {
					if (request.menuSeen) finishMacroLoadout("the Loadouts menu was closed before the loadout was equipped")
					return
				}
				when (val target = resolveLoadoutTarget(client, container, request.slot)) {
					LoadoutTarget.NotLoadoutMenu -> Unit
					LoadoutTarget.AlreadyEquipped -> {
						request.menuSeen = true
						closeLoadoutsMenu(client)
						request.confirmed = true
						request.enter(MacroLoadoutPhase.SETTLE)
					}
					is LoadoutTarget.Blocked -> {
						request.menuSeen = true
						val notEquippable = target.key.startsWith("not-configured")
						if (notEquippable) rememberLore(container, request.slot)
						if (!target.retryable) return finishMacroLoadout(macroBlockMessage(target, request.slot))
						request.problem = if (notEquippable) "Loadout slot ${request.slot} can't be equipped: it is not set up, or you already wear it" else macroBlockMessage(target, request.slot)
						request.readyTicks = 0
					}
					is LoadoutTarget.Ready -> {
						request.menuSeen = true
						// The same short wait as a queued loadout key, so the click never lands on the frame the content arrived.
						request.readyTicks++
						if (request.readyTicks < QUEUED_CLICK_DELAY_TICKS) return
						val config = XclipsenIrcBridgeClient.instance?.config() ?: return finishMacroLoadout("the config is unavailable")
						request.loadoutName = container.menu.slots.getOrNull(target.menuIndex)?.item?.hoverName?.string?.let(::normalizeVisibleText).orEmpty()
						request.gearBefore = gearIds(player)
						if (!clickLoadout(client, container, request.slot, target.menuIndex, config, close = true)) {
							return finishMacroLoadout("Loadout slot ${request.slot} could not be clicked.")
						}
						request.clicked = true
						// Shizo's reopen guard after the click, whatever Prevent Reopen is set to: an open screen would stop
						// the macro; a menu reopened later is closed in SETTLE, and the guard is armed again at the start.
						armReopenGuard()
						request.enter(MacroLoadoutPhase.WAIT_FOR_CONFIRMATION)
					}
				}
			}
			MacroLoadoutPhase.WAIT_FOR_CONFIRMATION -> {
				val timedOut = request.phaseTicks > MACRO_STEP_TIMEOUT_TICKS
				when {
					request.confirmed -> request.enter(MacroLoadoutPhase.SETTLE)
					// Wait for a line or the timeout before reading the gear.
					request.otherEquipped.isEmpty() && !timedOut -> Unit
					// Other gear in the hotbar or armour (by item id, not lore or count) shows the swap: after a line that names
					// the loadout differently than its slot does, or without a line. One changed slot can be a picked-up or
					// used-up item; a swap changes more.
					changedGearSlots(player, request.gearBefore) >= MIN_CHANGED_GEAR_SLOTS -> request.enter(MacroLoadoutPhase.SETTLE)
					!timedOut -> Unit
					request.otherEquipped.isNotEmpty() ->
						finishMacroLoadout("Hypixel confirmed \"${request.otherEquipped}\", not the clicked \"${request.loadoutName}\"")
					else -> finishMacroLoadout("Hypixel did not confirm the loadout swap")
				}
			}
			MacroLoadoutPhase.SETTLE -> {
				// Hypixel may reopen the Loadouts menu, or the equipment menu behind it, once the reopen guard has run out.
				if (isSwapMenuOpen(client)) closeLoadoutsMenu(client)
				// The macro checks its hotbar on start: after a click, wait (a little) for the new hotbar to arrive.
				val gearArrived = !request.clicked || request.phaseTicks >= MACRO_GEAR_WAIT_TICKS ||
					changedGearSlots(player, request.gearBefore) >= MIN_CHANGED_GEAR_SLOTS
				if (screen == null && request.phaseTicks >= MACRO_SETTLE_TICKS && gearArrived) finishMacroLoadout(null)
			}
		}
	}

	/** The SkyBlock ids (else item ids) of the hotbar and the armour, which a loadout swap replaces; read twice per swap. */
	private fun gearIds(player: LocalPlayer): List<String> =
		((0 until HOTBAR_SIZE).map { player.inventory.getItem(it) } + ARMOR_SLOTS.map { player.getItemBySlot(it) }).map(::itemId)

	private fun changedGearSlots(player: LocalPlayer, before: List<String>): Int =
		gearIds(player).withIndex().count { (index, id) -> before.getOrNull(index) != id }

	private fun itemId(stack: ItemStack): String {
		if (stack.isEmpty) return ""
		return SkyBlockItemIds.of(stack).ifEmpty { BuiltInRegistries.ITEM.getKey(stack.item).toString() }
	}

	/** A blocked click in the words of a macro start: the loadout-key messages talk about keybinds. */
	private fun macroBlockMessage(target: LoadoutTarget.Blocked, loadoutSlot: Int): String = when {
		target.key == "page" -> "the Loadouts menu did not open on page 1"
		target.key == "invalid-menu" -> "the Loadouts menu did not match the safe layout"
		target.key == "invalid-binding" -> "Loadout slot $loadoutSlot does not exist"
		target.key.startsWith("missing-name") -> "Loadout slot $loadoutSlot has no name in the menu"
		else -> target.message
	}

	/** Keeps the start of the slot's lore, so a worn loadout Hypixel marks differently can be recognised later. */
	private fun rememberLore(screen: AbstractContainerScreen<*>, loadoutSlot: Int) {
		val item = loadoutMenuIndices.getOrNull(loadoutSlot - 1)?.let { screen.menu.slots.getOrNull(it)?.item } ?: return
		val lines = item.get(DataComponents.LORE)?.lines().orEmpty().take(MAX_DIAGNOSTIC_LORE_LINES).map { normalizeVisibleText(it.string) }
		lastMacroLoadoutLore = takeCodePoints(lines.joinToString(" | "), MAX_DIAGNOSTIC_MESSAGE_LENGTH * 2)
	}

	/** Ends the macro's loadout swap and reports [error] (null: equipped); a failure closes the Loadouts menu it opened. */
	private fun finishMacroLoadout(error: String?) {
		val request = macroLoadout ?: return
		macroLoadout = null
		lastMacroLoadoutState = if (error == null) "equipped:${request.slot}" else "failed:${request.slot}"
		if (error != null) closeRequestedMenu(request)
		if (error == null && request.clicked) armReopenGuard()
		request.onDone(error)
	}

	/**
	 * Activates the profile assigned to the island the player just arrived on and remembers the profile picked before,
	 * so an island no profile claims switches back to it, however many assigned islands were visited in between.
	 * Picking a profile by hand during such a detour makes that profile the new one to return to.
	 */
	private fun processIslandAutoSwap(client: Minecraft, config: BridgeConfig?) {
		if (config == null || !config.profilesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) return
		val island = LocationTracker.currentIsland
		if (island == IslandType.NONE || island == IslandType.UNKNOWN || island == lastAutoSwapIsland) return
		// A macro that picked its profile on start keeps it while it runs, through lobby hops and the trip to Galatea;
		// the arrival counts as handled, so the stop does not swap either ("Profile on Start" stays after the stop).
		if (MacroLauncher.holdsProfile()) {
			lastAutoSwapIsland = island
			lastAutoSwapState = "held-by-macro:$island"
			return
		}
		// The Profiles screen and the ClickGUI hold a working copy whose Save would undo the swap, so wait until they are closed.
		if (client.gui.screen() is ProfilesScreen || client.gui.screen() is XclipsenNebulaScreen) return
		lastAutoSwapIsland = island
		var changed = false
		if (config.activityProfileAutoId.isNotEmpty() && config.activityProfileAutoId != config.activeActivityProfileId) {
			endDetour(config)
			changed = true
		}
		val profile = autoProfileFor(config, island)
		val message: String
		val activated: ActivityProfile?
		when {
			profile != null && profile.id == config.activeActivityProfileId -> {
				lastAutoSwapState = "kept:$island"
				if (changed) saveSwap()
				return
			}
			profile != null -> {
				if (config.activityProfileAutoId.isEmpty()) config.activityProfileReturnId = config.activeActivityProfileId
				if (profile.id == config.activityProfileReturnId) endDetour(config) else config.activityProfileAutoId = profile.id
				config.activeActivityProfileId = profile.id
				activated = profile
				message = " is now active."
				lastAutoSwapState = "swapped:$island"
			}
			config.activityProfileAutoId.isNotEmpty() -> {
				activated = config.activityProfiles.firstOrNull { it.id == config.activityProfileReturnId }
				config.activeActivityProfileId = activated?.id.orEmpty()
				endDetour(config)
				message = " is active again."
				lastAutoSwapState = "returned:$island"
			}
			else -> {
				lastAutoSwapState = "kept:$island"
				if (changed) saveSwap()
				return
			}
		}
		clearLoadoutQueue()
		saveSwap()
		client.player?.sendSystemMessage(
			if (activated != null) {
				Component.literal("Profiles: ").withStyle(ChatFormatting.GRAY)
					.append(Component.literal(activated.name).withStyle(ChatFormatting.AQUA))
					.append(Component.literal(message).withStyle(ChatFormatting.GRAY))
			} else {
				Component.literal("Profiles: no profile is active again.").withStyle(ChatFormatting.GRAY)
			},
		)
	}

	private fun endDetour(config: BridgeConfig) {
		config.activityProfileReturnId = ""
		config.activityProfileAutoId = ""
	}

	private fun saveSwap() {
		XclipsenIrcBridgeClient.instance?.config()?.let { config ->
			// The profile's sound and particle set comes and goes with it.
			SoundManagerFeature.onConfigChanged(config)
			ParticleManagerFeature.onConfigChanged(config)
		}
		try {
			XclipsenIrcBridgeClient.instance?.saveCurrentConfig()
		} catch (exception: IOException) {
			logger.warn("Failed to save the island profile swap.", exception)
		}
	}

	private fun isLoadoutsCommand(command: String): Boolean =
		command.trim().lowercase(Locale.ROOT).let { it == "loadouts" || it == "loadout" }

	private fun expectLoadoutsMenu() {
		dropRequestedMenuUntilClientTick = -1L
		loadoutsMenuExpectedUntilMs = System.currentTimeMillis() + LOADOUT_QUEUE_WINDOW_MS
		loadoutsMenuSeen = false
		queuedLoadoutSlot = 0
		queuedLoadoutReadyTicks = 0
	}

	private fun isAwaitingLoadoutsMenu(): Boolean = System.currentTimeMillis() <= loadoutsMenuExpectedUntilMs

	/** The latest press wins; the click itself still goes through [resolveLoadoutTarget] once the menu is ready. */
	private fun queueLoadout(loadoutSlot: Int) {
		queuedLoadoutSlot = loadoutSlot
		queuedLoadoutReadyTicks = 0
		lastAutoCloseState = "queued:$loadoutSlot"
	}

	private fun clearLoadoutQueue() {
		loadoutsMenuExpectedUntilMs = 0L
		loadoutsMenuSeen = false
		queuedLoadoutSlot = 0
		queuedLoadoutReadyTicks = 0
	}

	private fun armReopenGuard() {
		suppressReopenUntilClientTick = clientTick + REOPEN_GUARD_TICKS
	}

	private fun isReopenGuardArmed(): Boolean {
		if (clientTick <= suppressReopenUntilClientTick) return true
		suppressReopenUntilClientTick = -1L
		return false
	}

	/** True while any page of Hypixel's Loadouts menu is open; other features use it to notice a loadout swap. */
	fun isLoadoutsMenuOpen(client: Minecraft): Boolean {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return false
		return loadoutTitlePattern.matches(normalizeVisibleText(screen.title.string))
	}

	/** The menus the reopen guard drops: the equipment menu and every page of Armor Sets, Equipment Sets and Loadouts. */
	private fun isSwapMenuOpen(client: Minecraft): Boolean {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return false
		val title = normalizeVisibleText(screen.title.string)
		return title.contains(EQUIPMENT_MENU_TITLE) || swapMenuTitlePattern.containsMatchIn(title)
	}

	private fun currentRecognizedLoadoutScreen(client: Minecraft): AbstractContainerScreen<*>? {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return null
		return screen.takeIf { isRecognizedPageOneLoadoutScreen(client, it) }
	}

	private fun isSafePageOneLoadoutScreen(client: Minecraft, screen: AbstractContainerScreen<*>): Boolean {
		if (!isRecognizedPageOneLoadoutScreen(client, screen)) return false
		val player = client.player ?: return false
		val menu = screen.menu
		if (!menu.carried.isEmpty) return false
		if ((0 until 54).any { menu.slots[it].container === player.inventory || menu.slots[it].containerSlot != it }) return false
		if ((54 until 90).any { menu.slots[it].container !== player.inventory }) return false
		return true
	}

	private fun isRecognizedPageOneLoadoutScreen(client: Minecraft, screen: AbstractContainerScreen<*>): Boolean {
		val titleMatch = loadoutTitlePattern.matchEntire(normalizeVisibleText(screen.title.string)) ?: return false
		val page = titleMatch.groupValues[1].toIntOrNull() ?: return false
		val totalPages = titleMatch.groupValues[2].toIntOrNull() ?: return false
		if (page != 1 || totalPages !in 1..12) return false
		val player = client.player ?: return false
		val menu = screen.menu
		val chestMenu = menu as? ChestMenu ?: return false
		return chestMenu.rowCount == 6 && player.containerMenu === menu && menu.slots.size == 90
	}

	private fun feedback(key: String, message: String, color: ChatFormatting = ChatFormatting.RED) {
		val now = System.currentTimeMillis()
		if (lastFeedbackKey == key && now - lastFeedbackAt < FEEDBACK_THROTTLE_MS) return
		lastFeedbackKey = key
		lastFeedbackAt = now
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal(message).withStyle(color))
	}

	private fun uniqueProfileName(base: String, seenNames: Set<String>): String {
		if (base.lowercase(Locale.ROOT) !in seenNames) return base
		var number = 2
		while (number <= MAX_PROFILES + 1) {
			val suffix = " $number"
			val candidate = takeCodePoints(base, MAX_PROFILE_NAME_LENGTH - suffix.length) + suffix
			if (candidate.lowercase(Locale.ROOT) !in seenNames) return candidate
			number++
		}
		return UUID.randomUUID().toString().take(MAX_PROFILE_NAME_LENGTH)
	}

	private fun normalizeVisibleText(value: String): String = ChatFormatting.stripFormatting(value).orEmpty()
		.replace('\r', ' ')
		.replace('\n', ' ')
		.filterNot(Char::isISOControl)
		.replace(whitespacePattern, " ")
		.trim()

	internal fun takeCodePoints(value: String, maximum: Int): String {
		if (value.codePointCount(0, value.length) <= maximum) return value
		return value.substring(0, value.offsetByCodePoints(0, maximum.coerceAtLeast(0)))
	}

	private fun isValidUuid(value: String): Boolean = runCatching { UUID.fromString(value) }.isSuccess


	private const val EQUIPPED_PREFIX = "You equipped "
	/** Shizo's SwapCloseGuard suppresses reopened swap menus for eight client ticks after arming. */
	private const val REOPEN_GUARD_TICKS = 8L
	private const val EQUIPMENT_MENU_TITLE = "Your Equipment and Stats"
	private const val LOADOUT_QUEUE_WINDOW_MS = 3_000L
	private const val QUEUED_CLICK_DELAY_TICKS = 2
	private const val LOADOUTS_COMMAND = "loadouts"
	/** Each step of a macro's loadout swap (menu open, confirmation, menu closed) may take this long, 3 s. */
	private const val MACRO_STEP_TIMEOUT_TICKS = 60
	/** Ticks after the confirmation before the macro starts, so the hotbar of the new loadout has arrived. */
	private const val MACRO_SETTLE_TICKS = 5
	private const val HOTBAR_SIZE = 9
	private const val HOTBAR_MAPPING_PREFIX = "key.hotbar."
	private const val MIN_CHANGED_GEAR_SLOTS = 2
	/** At most this long after the confirmation, a start waits for the new hotbar (loadouts may share one). */
	private const val MACRO_GEAR_WAIT_TICKS = 20
	private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
	/** A macro's whole swap, pauses included, ends after 10 s, so the macro never starts long after the player asked. */
	private const val MACRO_SWAP_DEADLINE_TICKS = 200
	/** Vanilla adds 20 per chat message or command, kicks above 200, and forgets 1 per tick; stay well below it. */
	private const val COMMAND_SPAM_COST = 20
	private const val COMMAND_SPAM_LIMIT = 140
	private const val FEEDBACK_THROTTLE_MS = 1_500L
	private const val MAX_DIAGNOSTIC_MESSAGE_LENGTH = 96
	private const val MAX_DIAGNOSTIC_LORE_LINES = 4
}
