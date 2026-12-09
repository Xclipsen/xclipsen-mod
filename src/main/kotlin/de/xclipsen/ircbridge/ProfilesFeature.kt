package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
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

	fun normalizeConfig(config: BridgeConfig) {
		val seenIds = hashSetOf<String>()
		val seenNames = hashSetOf<String>()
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

			val autoIslands = (profile.autoIslands ?: mutableListOf()).filterNotNull().toSet()
			normalizedProfiles += ActivityProfile().also {
				it.id = id
				it.name = name
				it.commandBindings = normalizedCommands
				it.loadoutBindings = normalizedLoadouts.sortedBy(ProfileLoadoutBinding::loadoutSlot).toMutableList()
				it.actionBindings = normalizedActions.sortedBy { binding -> ProfileAction.from(binding.action)?.ordinal ?: 0 }.toMutableList()
				it.autoIslands = selectableIslands().map(IslandType::name).filterTo(mutableListOf()) { island -> island in autoIslands }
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
		if (screen == null && isAwaitingLoadoutsMenu()) {
			val queued = profile.loadoutBindings.firstOrNull { it.key == keyName }
			if (queued != null) {
				queueLoadout(queued.loadoutSlot)
				return true
			}
		}
		if (screen == null) {
			val actions = profile.actionBindings.filter { it.key == keyName }.mapNotNull { ProfileAction.from(it.action) }
			actions.forEach { runAction(client, it) }
			val commands = profile.commandBindings.asSequence()
				.take(MAX_COMMAND_BINDINGS)
				.filter { it.key == keyName }
				.mapNotNull { normalizeCommand(it.command) }
				.toList()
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
		endLoadoutsMenuWaitOnClose(client)
		processQueuedLoadout(client, config)
		processIslandAutoSwap(client, config)
	}

	/**
	 * Shizo's SwapCloseGuard, called for every incoming open-screen packet on the network thread: while armed, a reopened
	 * equipment, armor, or loadout menu is dropped and the server is told it was closed, so both sides agree nothing is open.
	 */
	fun shouldSuppressOpenScreen(packet: ClientboundOpenScreenPacket): Boolean {
		if (!isReopenGuardArmed()) return false
		val title = packet.title.string
		if (!title.contains(EQUIPMENT_MENU_TITLE) && !swapMenuTitlePattern.containsMatchIn(title)) return false
		Minecraft.getInstance().connection?.send(ServerboundContainerClosePacket(packet.containerId))
		clearScreenNextTick = true
		lastAutoCloseState = "suppressed-reopen:${packet.containerId}"
		return true
	}

	fun resetRuntimeState() {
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

	/** The profile that claims [island]; when several do, the first one in the list wins. */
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
			"autoSwapState=$lastAutoSwapState, " +
			"returnTo=${if (config.activityProfileAutoId.isEmpty()) "none" else config.activityProfiles.firstOrNull { it.id == config.activityProfileReturnId }?.name ?: "no profile"}"
	}

	private sealed interface LoadoutTarget {
		data object NotLoadoutMenu : LoadoutTarget
		data class Ready(val menuIndex: Int) : LoadoutTarget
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
		val lore = slot.item.get(DataComponents.LORE)?.lines().orEmpty()
		if (lore.none { normalizeVisibleText(it.string) == EQUIP_LORE }) {
			return LoadoutTarget.Blocked("not-configured-$loadoutSlot", "Loadout slot $loadoutSlot is not configured or cannot be equipped.", retryable = true)
		}
		if (normalizeVisibleText(slot.item.hoverName.string).isBlank()) {
			return LoadoutTarget.Blocked("missing-name-$loadoutSlot", "Profiles blocked this keybind because the loadout name was missing.", retryable = true)
		}
		return LoadoutTarget.Ready(menuIndex)
	}

	private fun clickLoadout(client: Minecraft, screen: AbstractContainerScreen<*>, loadoutSlot: Int, menuIndex: Int, config: BridgeConfig) {
		val player = client.player ?: return
		val gameMode = client.gameMode
		if (gameMode == null) {
			feedback("no-game-mode", "Loadout slot $loadoutSlot could not be clicked.")
			return
		}
		loadoutsMenuExpectedUntilMs = 0L
		gameMode.handleContainerInput(screen.menu.containerId, menuIndex, 0, ContainerInput.PICKUP, player)
		lastAutoCloseState = "clicked:$loadoutSlot"
		if (config.profilesAutoCloseLoadoutMenu) {
			// Like Shizo's Loadout Keybinds: close right after the click, then arm the reopen guard.
			player.closeContainer()
			// Vanilla sets missTime to 10000 every tick a screen is open, so a farming key held through the swap (e.g. a
			// SkyHanni garden keybind or Mousemat Farming Keybinds, whose held keys are event-tracked through the menu)
			// would not break blocks again until released; clearing it resumes the held key.
			client.missTime = 0
			lastAutoCloseState = "closed-after-click:$loadoutSlot"
			if (config.profilesPreventLoadoutReopen) armReopenGuard()
		}
	}

	/** The wait ends once the menu was open and is closed again (e.g. after a click by hand), so the keys reach the hotbar right away. */
	private fun endLoadoutsMenuWaitOnClose(client: Minecraft) {
		if (loadoutsMenuExpectedUntilMs == 0L) return
		if (isLoadoutsMenuOpen(client)) loadoutsMenuSeen = true else if (loadoutsMenuSeen) clearLoadoutQueue()
	}

	private fun processQueuedLoadout(client: Minecraft, config: BridgeConfig?) {
		val loadoutSlot = queuedLoadoutSlot
		if (loadoutSlot == 0) return
		if (config == null || !config.profilesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) {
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
	 * Activates the profile assigned to the island the player just arrived on and remembers the profile picked before,
	 * so an island no profile claims switches back to it, however many assigned islands were visited in between.
	 * Picking a profile by hand during such a detour makes that profile the new one to return to.
	 */
	private fun processIslandAutoSwap(client: Minecraft, config: BridgeConfig?) {
		if (config == null || !config.profilesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) return
		val island = LocationTracker.currentIsland
		if (island == IslandType.NONE || island == IslandType.UNKNOWN || island == lastAutoSwapIsland) return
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
		try {
			XclipsenIrcBridgeClient.instance?.saveCurrentConfig()
		} catch (exception: IOException) {
			logger.warn("Failed to save the island profile swap.", exception)
		}
	}

	private fun isLoadoutsCommand(command: String): Boolean =
		command.trim().lowercase(Locale.ROOT).let { it == "loadouts" || it == "loadout" }

	private fun expectLoadoutsMenu() {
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

	private fun feedback(key: String, message: String) {
		val now = System.currentTimeMillis()
		if (lastFeedbackKey == key && now - lastFeedbackAt < FEEDBACK_THROTTLE_MS) return
		lastFeedbackKey = key
		lastFeedbackAt = now
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.RED))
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

	private fun takeCodePoints(value: String, maximum: Int): String {
		if (value.codePointCount(0, value.length) <= maximum) return value
		return value.substring(0, value.offsetByCodePoints(0, maximum.coerceAtLeast(0)))
	}

	private fun isValidUuid(value: String): Boolean = runCatching { UUID.fromString(value) }.isSuccess


	private const val EQUIP_LORE = "Left-click to equip!"
	private const val EQUIPPED_PREFIX = "You equipped "
	/** Shizo's SwapCloseGuard suppresses reopened swap menus for eight client ticks after arming. */
	private const val REOPEN_GUARD_TICKS = 8L
	private const val EQUIPMENT_MENU_TITLE = "Your Equipment and Stats"
	private const val LOADOUT_QUEUE_WINDOW_MS = 3_000L
	private const val QUEUED_CLICK_DELAY_TICKS = 2
	/** Vanilla adds 20 per chat message or command, kicks above 200, and forgets 1 per tick; stay well below it. */
	private const val COMMAND_SPAM_COST = 20
	private const val COMMAND_SPAM_LIMIT = 140
	private const val FEEDBACK_THROTTLE_MS = 1_500L
	private const val MAX_DIAGNOSTIC_MESSAGE_LENGTH = 96
}
