package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import org.lwjgl.glfw.GLFW
import java.util.Locale
import java.util.UUID

object ProfilesFeature {
	const val MAX_PROFILES = 32
	const val MAX_PROFILE_NAME_LENGTH = 32
	const val MAX_COMMAND_BINDINGS = 32
	const val MAX_COMMAND_LENGTH = 256
	const val LOADOUT_SLOT_COUNT = 12

	private val loadoutTitlePattern = Regex("^\\((\\d{1,2})/(\\d{1,2})\\) Loadouts$")
	private val keyNamePattern = Regex("^key\\.keyboard\\.[a-z0-9._-]{1,48}$")
	private val whitespacePattern = Regex("\\s+")
	private val loadoutMenuIndices = intArrayOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43)
	private val reservedKeyCodes = setOf(
		GLFW.GLFW_KEY_ESCAPE,
		GLFW.GLFW_KEY_BACKSPACE,
		GLFW.GLFW_KEY_DELETE,
		GLFW.GLFW_KEY_ENTER,
		GLFW.GLFW_KEY_TAB,
	)

	@Volatile
	private var pendingClose: PendingLoadoutClose? = null
	private var pendingCommands: PendingCommands? = null
	private var pendingNonce = 0L
	private var lastFeedbackKey = ""
	private var lastFeedbackAt = 0L
	private var lastAutoCloseState = "idle"
	private var lastConfirmationSource = "none"
	private var lastConfirmationText = "none"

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

			normalizedProfiles += ActivityProfile().also {
				it.id = id
				it.name = name
				it.commandBindings = normalizedCommands
				it.loadoutBindings = normalizedLoadouts.sortedBy(ProfileLoadoutBinding::loadoutSlot).toMutableList()
			}
		}
		config.activityProfiles = normalizedProfiles
		config.activeActivityProfileId = config.activeActivityProfileId
			.takeIf { activeId -> normalizedProfiles.any { it.id == activeId } }
			.orEmpty()
	}

	fun onConfigChanged(config: BridgeConfig) {
		pendingClose = null
		pendingCommands = null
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

		val screen = client.screen
		if (screen == null) {
			val commands = profile.commandBindings.asSequence()
				.take(MAX_COMMAND_BINDINGS)
				.filter { it.key == keyName }
				.mapNotNull { normalizeCommand(it.command) }
				.toList()
			if (commands.isEmpty() || client.player?.connection == null) return false
			if (pendingCommands != null) {
				feedback("commands-running", "A Profiles command sequence is still running.")
				return true
			}
			pendingClose = null
			pendingCommands = PendingCommands(
				commands = commands,
				activityProfileId = profile.id,
				minecraftProfileId = client.user.profileId,
				sessionGeneration = ClientSessionLifecycle.snapshot(),
				nextCommandAtNanos = System.nanoTime(),
			)
			sendNextCommand(client, config)
			return true
		}

		val loadoutScreen = screen as? AbstractContainerScreen<*> ?: return false
		val binding = profile.loadoutBindings.firstOrNull { it.key == keyName } ?: return false
		return handleLoadoutBinding(client, loadoutScreen, binding.loadoutSlot, config)
	}

	fun onIncomingGameMessage(message: Component, overlay: Boolean, source: String = "game") {
		if (overlay) return
		val normalized = normalizeVisibleText(message.string)
		if (!normalized.startsWith(EQUIPPED_PREFIX, ignoreCase = true) || !normalized.endsWith('!')) return
		lastConfirmationSource = source
		lastConfirmationText = takeCodePoints(normalized, MAX_DIAGNOSTIC_MESSAGE_LENGTH)
		val pending = pendingClose
		if (pending == null) {
			lastAutoCloseState = "confirmation-without-pending"
			return
		}
		if (System.currentTimeMillis() > pending.expiresAtMs) {
			pendingClose = null
			lastAutoCloseState = "expired"
			return
		}
		if (!normalized.equals("$EQUIPPED_PREFIX${pending.expectedName}!", ignoreCase = true)) {
			pendingClose = null
			lastAutoCloseState = "confirmation-mismatch"
			return
		}

		val client = Minecraft.getInstance()
		client.execute {
			val current = pendingClose
			val mod = XclipsenIrcBridgeClient.instance
			val config = mod?.config()
			if (current?.nonce != pending.nonce) return@execute
			pendingClose = null
			if (config == null || !config.profilesModuleEnabled || !config.profilesAutoCloseLoadoutMenu) {
				lastAutoCloseState = "disabled-before-close"
				return@execute
			}
			if (System.currentTimeMillis() > pending.expiresAtMs || !LocationTracker.isOnHypixelSkyBlock) {
				lastAutoCloseState = "expired-before-close"
				return@execute
			}
			if (!ClientSessionLifecycle.isCurrent(pending.sessionGeneration) || client.user.profileId != pending.minecraftProfileId) {
				lastAutoCloseState = "session-changed"
				return@execute
			}
			val screen = currentRecognizedLoadoutScreen(client)
			if (screen == null) {
				lastAutoCloseState = "screen-changed"
				return@execute
			}
			lastAutoCloseState = "closed"
			screen.onClose()
		}
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		sendNextCommand(client, config)
		val pending = pendingClose ?: return
		if (config == null || !config.profilesModuleEnabled || !config.profilesAutoCloseLoadoutMenu) {
			pendingClose = null
			lastAutoCloseState = "disabled"
			return
		}
		if (System.currentTimeMillis() > pending.expiresAtMs) {
			pendingClose = null
			lastAutoCloseState = "expired"
			return
		}
		if (client.user.profileId != pending.minecraftProfileId || !ClientSessionLifecycle.isCurrent(pending.sessionGeneration)) {
			pendingClose = null
			lastAutoCloseState = "session-changed"
			return
		}
		val screen = currentRecognizedLoadoutScreen(client)
		if (screen == null) {
			pendingClose = null
			lastAutoCloseState = "screen-changed"
			return
		}
		if (screen !== pending.screen || screen.menu !== pending.menu || screen.menu.containerId != pending.containerId) {
			pendingClose = pending.copy(screen = screen, menu = screen.menu, containerId = screen.menu.containerId)
			lastAutoCloseState = "menu-refreshed"
		}
	}

	fun resetRuntimeState() {
		pendingClose = null
		pendingCommands = null
		lastFeedbackKey = ""
		lastFeedbackAt = 0L
		lastAutoCloseState = "reset"
		lastConfirmationSource = "none"
		lastConfirmationText = "none"
	}

	fun activeProfile(config: BridgeConfig = XclipsenIrcBridgeClient.instance?.config() ?: BridgeConfig()): ActivityProfile? =
		config.activityProfiles.firstOrNull { it.id == config.activeActivityProfileId }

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
		if (key == InputConstants.UNKNOWN || key.type != InputConstants.Type.KEYSYM || key.value in reservedKeyCodes) return null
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
			"commands=${active?.commandBindings?.size ?: 0}, loadouts=${active?.loadoutBindings?.size ?: 0}, " +
			"pendingCommands=${pendingCommands?.let { it.commands.size - it.nextIndex } ?: 0}, " +
			"hud=${config.profilesHudEnabled}, autoClose=${config.profilesAutoCloseLoadoutMenu}, pendingClose=${pendingClose != null}, " +
			"autoCloseState=$lastAutoCloseState, lastConfirmation=$lastConfirmationSource:$lastConfirmationText"
	}

	private fun sendNextCommand(client: Minecraft, config: BridgeConfig?) {
		val pending = pendingCommands ?: return
		val connection = client.player?.connection
		if (
			config == null || !config.profilesModuleEnabled || !LocationTracker.isOnHypixelSkyBlock ||
			connection == null || client.level == null || config.activeActivityProfileId != pending.activityProfileId ||
			client.user.profileId != pending.minecraftProfileId || !ClientSessionLifecycle.isCurrent(pending.sessionGeneration)
		) {
			pendingCommands = null
			return
		}
		if (System.nanoTime() - pending.nextCommandAtNanos < 0L) return
		connection.sendCommand(pending.commands[pending.nextIndex])
		pending.nextIndex++
		if (pending.nextIndex >= pending.commands.size) {
			pendingCommands = null
		} else {
			// Start the next delay after sending; slow ticks must never cause a command burst.
			pending.nextCommandAtNanos = System.nanoTime() + COMMAND_INTERVAL_NANOS
		}
	}

	private fun handleLoadoutBinding(
		client: Minecraft,
		screen: AbstractContainerScreen<*>,
		loadoutSlot: Int,
		config: BridgeConfig,
	): Boolean {
		val titleMatch = loadoutTitlePattern.matchEntire(normalizeVisibleText(screen.title.string)) ?: return false
		pendingClose = null
		val page = titleMatch.groupValues[1].toIntOrNull() ?: return false
		val totalPages = titleMatch.groupValues[2].toIntOrNull() ?: return false
		if (page !in 1..totalPages || totalPages !in 1..12) return false
		if (page != 1) {
			feedback("page", "Profiles loadout keybinds currently work on Loadouts page 1 only.")
			return true
		}

		val player = client.player ?: return true
		val menu = screen.menu
		if (!isSafePageOneLoadoutScreen(client, screen)) {
			feedback("invalid-menu", "Profiles blocked this keybind because the Loadouts menu did not match the safe layout.")
			return true
		}

		val menuIndex = loadoutMenuIndices.getOrNull(loadoutSlot - 1)
		if (menuIndex == null) {
			feedback("invalid-binding", "This loadout binding is invalid. Reconfigure it in Profiles.")
			return true
		}
		val slot = menu.slots.getOrNull(menuIndex)
		val slotOffset = loadoutSlot - 1
		val expectedX = 98 + (slotOffset % 3) * 18
		val expectedY = 36 + (slotOffset / 3) * 18
		if (
			slot == null || slot.container === player.inventory || slot.containerSlot != menuIndex ||
			slot.x != expectedX || slot.y != expectedY || slot.item.isEmpty
		) {
			feedback("missing-slot-$loadoutSlot", "Loadout slot $loadoutSlot is not available.")
			return true
		}
		val lore = slot.item.get(DataComponents.LORE)?.lines().orEmpty()
		if (lore.none { normalizeVisibleText(it.string) == EQUIP_LORE }) {
			feedback("not-configured-$loadoutSlot", "Loadout slot $loadoutSlot is not configured or cannot be equipped.")
			return true
		}
		val expectedName = normalizeVisibleText(slot.item.hoverName.string)
		if (expectedName.isBlank()) {
			feedback("missing-name-$loadoutSlot", "Profiles blocked this keybind because the loadout name was missing.")
			return true
		}

		if (config.profilesAutoCloseLoadoutMenu) {
			pendingNonce++
			pendingClose = PendingLoadoutClose(
				expectedName = expectedName,
				screen = screen,
				menu = menu,
				containerId = menu.containerId,
				sessionGeneration = ClientSessionLifecycle.snapshot(),
				minecraftProfileId = client.user.profileId,
				expiresAtMs = System.currentTimeMillis() + AUTO_CLOSE_TIMEOUT_MS,
				nonce = pendingNonce,
			)
			lastAutoCloseState = "armed"
		}
		client.gameMode?.handleContainerInput(menu.containerId, menuIndex, 0, ContainerInput.PICKUP, player)
			?: run {
				pendingClose = null
				feedback("no-game-mode", "Loadout slot $loadoutSlot could not be clicked.")
			}
		return true
	}

	/** True while any page of Hypixel's Loadouts menu is open; other features use it to notice a loadout swap. */
	fun isLoadoutsMenuOpen(client: Minecraft): Boolean {
		val screen = client.screen as? AbstractContainerScreen<*> ?: return false
		return loadoutTitlePattern.matches(normalizeVisibleText(screen.title.string))
	}

	private fun currentRecognizedLoadoutScreen(client: Minecraft): AbstractContainerScreen<*>? {
		val screen = client.screen as? AbstractContainerScreen<*> ?: return null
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

	private data class PendingCommands(
		val commands: List<String>,
		val activityProfileId: String,
		val minecraftProfileId: UUID,
		val sessionGeneration: Long,
		var nextCommandAtNanos: Long,
		var nextIndex: Int = 0,
	)

	private data class PendingLoadoutClose(
		val expectedName: String,
		val screen: AbstractContainerScreen<*>,
		val menu: net.minecraft.world.inventory.AbstractContainerMenu,
		val containerId: Int,
		val sessionGeneration: Long,
		val minecraftProfileId: UUID,
		val expiresAtMs: Long,
		val nonce: Long,
	)

	private const val EQUIP_LORE = "Left-click to equip!"
	private const val EQUIPPED_PREFIX = "You equipped "
	private const val AUTO_CLOSE_TIMEOUT_MS = 3_000L
	private const val COMMAND_INTERVAL_NANOS = 200_000_000L
	private const val FEEDBACK_THROTTLE_MS = 1_500L
	private const val MAX_DIAGNOSTIC_MESSAGE_LENGTH = 96
}
