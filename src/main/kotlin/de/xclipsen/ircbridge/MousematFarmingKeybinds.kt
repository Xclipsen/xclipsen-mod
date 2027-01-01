package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.mixin.KeyMappingAccessor
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.OptionInstance
import net.minecraft.client.Options
import net.minecraft.client.ToggleKeyMapping
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.phys.AABB
import java.util.Locale

/** One remappable vanilla action of the Mousemat module's Farming Keybinds option. */
enum class FarmingKeySlot(
	val label: String,
	val defaultKey: String,
	val mapping: (Options) -> KeyMapping,
	/** Vanilla's toggle option for this action; such a mapping in toggle mode is left to vanilla. */
	val toggleOption: ((Options) -> OptionInstance<Boolean>)?,
	val get: (BridgeConfig) -> String?,
	val set: (BridgeConfig, String) -> Unit,
) {
	ATTACK("Attack", "key.keyboard.space", { it.keyAttack }, { it.toggleAttack() }, { it.mousematFarmingKeybindsAttackKey }, { c, v -> c.mousematFarmingKeybindsAttackKey = v }),
	USE_ITEM("Use Item", "key.mouse.right", { it.keyUse }, { it.toggleUse() }, { it.mousematFarmingKeybindsUseItemKey }, { c, v -> c.mousematFarmingKeybindsUseItemKey = v }),
	LEFT("Move Left", "key.keyboard.a", { it.keyLeft }, null, { it.mousematFarmingKeybindsLeftKey }, { c, v -> c.mousematFarmingKeybindsLeftKey = v }),
	RIGHT("Move Right", "key.keyboard.d", { it.keyRight }, null, { it.mousematFarmingKeybindsRightKey }, { c, v -> c.mousematFarmingKeybindsRightKey = v }),
	FORWARD("Move Forward", "key.keyboard.w", { it.keyUp }, null, { it.mousematFarmingKeybindsForwardKey }, { c, v -> c.mousematFarmingKeybindsForwardKey = v }),
	BACK("Move Back", "key.keyboard.s", { it.keyDown }, null, { it.mousematFarmingKeybindsBackKey }, { c, v -> c.mousematFarmingKeybindsBackKey = v }),
	JUMP("Jump", "key.mouse.left", { it.keyJump }, null, { it.mousematFarmingKeybindsJumpKey }, { c, v -> c.mousematFarmingKeybindsJumpKey = v }),
	SNEAK("Sneak", "key.keyboard.left.shift", { it.keyShift }, { it.toggleCrouch() }, { it.mousematFarmingKeybindsSneakKey }, { c, v -> c.mousematFarmingKeybindsSneakKey = v }),
}

/**
 * Garden farming keybinds in the style of SkyHanni's Garden Custom Keybinds, as an option of the Mousemat module.
 *
 * Unlike SkyHanni, held inputs are tracked from the key and mouse button events instead of polling GLFW, because the
 * Amethyst launcher on iPad reports polled mouse buttons as always released and polled keys unreliably.
 */
object MousematFarmingKeybinds {
	const val UNBOUND_KEY = "key.keyboard.unknown"

	private const val SQUEAKY_MOUSEMAT = "SQUEAKY_MOUSEMAT"
	private const val SUNS_GRASP = "SUNS_GRASP"
	private const val SIGN_SCREEN_GRACE_MS = 300L
	private const val MAX_PENDING_CLICKS = 32
	private const val MAX_SERVER_MESSAGE_LENGTH = 128
	/** Gloves slot of Hypixel's equipment menu, as read by SkyHanni's CurrentEquipmentApi. */
	private const val EQUIPMENT_GLOVES_SLOT = 37
	private const val EQUIPPED_PREFIX = "You equipped "
	private val EQUIPMENT_MENU_TITLES = listOf("Your Equipment and Stats", "Stats & Equipment")

	/** SkyHanni's CropType tool names; every tier and variant starts with one of them. */
	private val FARMING_TOOL_PREFIXES = listOf(
		"THEORETICAL_HOE_WHEAT",
		"THEORETICAL_HOE_CARROT",
		"THEORETICAL_HOE_POTATO",
		"THEORETICAL_HOE_WARTS",
		"THEORETICAL_HOE_CANE",
		"THEORETICAL_HOE_SUNFLOWER",
		"THEORETICAL_HOE_WILD_ROSE",
		"PUMPKIN_DICER",
		"MELON_DICER",
		"COCO_CHOPPER",
		"CACTUS_KNIFE",
		"FUNGI_CUTTER",
	)

	/** SkyHanni repo `constants/Garden.json` `extra_farming_tools`. */
	private val EXTRA_FARMING_TOOLS = setOf(
		"BASIC_GARDENING_HOE",
		"ADVANCED_GARDENING_HOE",
		"BASIC_GARDENING_AXE",
		"ADVANCED_GARDENING_AXE",
		"ROOKIE_HOE",
		"BINGHOE",
	)

	/** SkyHanni's GardenApi.barnArea. */
	private val BARN_AREA = AABB(35.5, 70.0, -4.5, -32.5, 100.0, -46.5)

	private val keyNamePattern = Regex("^key\\.(keyboard|mouse)\\.[a-z0-9._-]{1,48}$")
	private val slots = FarmingKeySlot.entries

	private val heldInputs = HashSet<InputConstants.Key>()
	private val slotMappings = arrayOfNulls<KeyMapping>(slots.size)
	private val slotOverrides = arrayOfNulls<InputConstants.Key>(slots.size)
	private val pendingClicks = IntArray(slots.size)
	private var suppressedMappings: Array<KeyMapping> = emptyArray()

	private var active = false
	private var lastWindowActive = true
	private var lastSignScreenAtMs = 0L
	private var onBarn = false
	private var heldItemId = ""
	private var cachedCustomData: CustomData? = null
	private var cachedItemId = ""
	private var lastContainerScreen: Screen? = null
	private var lastContainerIsEquipmentMenu = false

	/** Whether Sun's Grasp is worn, learned this session from the equipment menu or the equip message; null when unknown. */
	private var sunsGraspEquipped: Boolean? = null
	private var sunsGraspSource = "unknown"
	private var inactiveReason = "init"
	private var lastEvent = "none"

	fun normalizeConfig(config: BridgeConfig) {
		slots.forEach { slot -> slot.set(config, normalizeKeyName(slot.get(config), slot.defaultKey)) }
	}

	/** Returns the canonical key name, [UNBOUND_KEY] for an explicitly unbound action, or [fallback] for anything invalid. */
	fun normalizeKeyName(value: String?, fallback: String): String {
		val name = value.orEmpty().trim().lowercase(Locale.ROOT)
		if (name == UNBOUND_KEY) return UNBOUND_KEY
		if (!keyNamePattern.matches(name)) return fallback
		val key = runCatching { InputConstants.getKey(name) }.getOrNull() ?: return fallback
		return bindableKeyName(key) ?: fallback
	}

	/** The stored name for [key], or null when it can't be bound (Escape, scancodes, out-of-range codes). */
	fun bindableKeyName(key: InputConstants.Key): String? = when (key.type) {
		InputConstants.Type.KEYBOARD -> key.name.takeIf { key.value > InputConstants.UNKNOWN.value && key.value != InputConstants.KEY_ESCAPE }
		InputConstants.Type.MOUSE -> key.name.takeIf { key.value in InputConstants.MOUSE_BUTTON_LEFT..InputConstants.MOUSE_BUTTON_8 }
		else -> null
	}

	fun keyDisplayName(keyName: String): String {
		if (keyName == UNBOUND_KEY) return "None"
		return runCatching { InputConstants.getKey(keyName).displayName.string }.getOrDefault("None")
	}

	fun onKeyEvent(input: KeyEvent, action: Int) {
		onInput(InputConstants.getKey(input), action)
	}

	fun onMouseButton(button: Int, action: Int) {
		onInput(InputConstants.Type.MOUSE.getOrCreate(button), action)
	}

	private fun onInput(key: InputConstants.Key, action: Int) {
		when (action) {
			InputConstants.PRESS -> {
				heldInputs.add(key)
				if (!isActiveNow()) return
				for (index in slots.indices) {
					if (slotOverrides[index] == key && pendingClicks[index] < MAX_PENDING_CLICKS) pendingClicks[index]++
				}
			}
			// Repeats re-assert the held state but are no new press, like a vanilla click.
			InputConstants.REPEAT -> heldInputs.add(key)
			InputConstants.RELEASE -> heldInputs.remove(key)
		}
	}

	/** KeyMapping.isDown override: 1 or 0 while this mapping is remapped or suppressed, -1 to keep vanilla's value. */
	@JvmStatic
	fun overrideIsDown(mapping: KeyMapping): Int {
		if (!isActiveNow()) return -1
		for (index in slots.indices) {
			if (slotMappings[index] !== mapping) continue
			val override = slotOverrides[index] ?: return 0
			return if (override in heldInputs) 1 else 0
		}
		return if (isSuppressed(mapping)) 0 else -1
	}

	/** KeyMapping.consumeClick override: one click per press of the override input; -1 keeps vanilla's click counter. */
	@JvmStatic
	fun overrideConsumeClick(mapping: KeyMapping): Int {
		if (!isActiveNow()) return -1
		for (index in slots.indices) {
			if (slotMappings[index] !== mapping) continue
			drainVanillaClicks(mapping)
			if (pendingClicks[index] <= 0) return 0
			pendingClicks[index]--
			return 1
		}
		if (!isSuppressed(mapping)) return -1
		drainVanillaClicks(mapping)
		return 0
	}

	fun onTick(client: Minecraft) {
		val windowActive = client.isWindowActive
		// Releases that happen while the window is unfocused never arrive, so a focus loss drops every held input.
		if (lastWindowActive && !windowActive) clearHeldInputs("focus-lost")
		lastWindowActive = windowActive
		if (client.gui.screen() is AbstractSignEditScreen) lastSignScreenAtMs = System.currentTimeMillis()
		updateSunsGraspFromMenu(client)

		val shouldBeActive = evaluate(client)
		if (shouldBeActive != active) {
			if (shouldBeActive) activate(client) else deactivate()
		}
		if (active) drainRemappedClicks()
	}

	fun onConfigChanged(config: BridgeConfig) {
		// The next tick rebuilds the remap table from the new keys.
		if (active) deactivate()
		if (!config.mousematModuleEnabled || !config.mousematFarmingKeybindsEnabled) inactiveReason = "disabled"
	}

	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val text = ChatFormatting.stripFormatting(message.string).orEmpty()
			.filterNot(Char::isISOControl)
			.trim()
			.take(MAX_SERVER_MESSAGE_LENGTH)
		if (!text.startsWith(EQUIPPED_PREFIX) || !text.endsWith('!')) return
		// Only a Sun's Grasp equip is recognizable from chat; other gloves are learned from the equipment menu.
		if (text.contains("Sun's Grasp", ignoreCase = true)) {
			sunsGraspEquipped = true
			sunsGraspSource = "chat"
		}
	}

	fun onWorldChange() {
		reset("world-change")
	}

	fun onDisconnect() {
		reset("disconnect")
		sunsGraspEquipped = null
		sunsGraspSource = "unknown"
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val options = Minecraft.getInstance().options
		val bindings = slots.joinToString(", ") { slot ->
			val toggleMode = slot.toggleOption?.invoke(options)?.get() == true
			"${slot.name.lowercase(Locale.ROOT)}=${config?.let(slot.get) ?: "?"}${if (toggleMode) "(toggle,vanilla)" else ""}"
		}
		return "module=${config?.mousematModuleEnabled == true}, enabled=${config?.mousematFarmingKeybindsEnabled == true}, " +
			"active=$active, inactiveReason=$inactiveReason, garden=${LocationTracker.isOnGarden}, island=${LocationTracker.currentIsland}, " +
			"onBarn=$onBarn, excludeBarn=${config?.mousematFarmingKeybindsExcludeBarn == true}, heldItem=${heldItemId.ifEmpty { "none" }}, " +
			"includeMousemat=${config?.mousematFarmingKeybindsIncludeMousemat == true}, includeSunsGrasp=${config?.mousematFarmingKeybindsIncludeSunsGrasp == true}, " +
			"sunsGrasp=${sunsGraspEquipped ?: "unknown"}($sunsGraspSource), held=${heldInputs.joinToString("|") { it.name }.ifEmpty { "none" }}, " +
			"pendingClicks=${pendingClicks.joinToString("/")}, suppressed=${suppressedMappings.size}, lastEvent=$lastEvent, $bindings"
	}

	private fun isActiveNow(): Boolean = active && Minecraft.getInstance().gui.screen() == null

	private fun isSuppressed(mapping: KeyMapping): Boolean {
		for (suppressed in suppressedMappings) {
			if (suppressed === mapping) return true
		}
		return false
	}

	private fun evaluate(client: Minecraft): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val player = client.player
		heldItemId = if (player == null) "" else skyBlockId(player.mainHandItem)
		onBarn = player != null && LocationTracker.isOnGarden && BARN_AREA.contains(player.x, player.y, player.z)
		inactiveReason = when {
			config == null || !config.mousematModuleEnabled || !config.mousematFarmingKeybindsEnabled -> "disabled"
			player == null -> "no-player"
			!LocationTracker.isOnGarden -> "not-in-garden"
			client.gui.screen() != null -> "screen-open"
			System.currentTimeMillis() - lastSignScreenAtMs < SIGN_SCREEN_GRACE_MS -> "sign-grace"
			config.mousematFarmingKeybindsExcludeBarn && onBarn -> "barn"
			!isHoldingFarmingItem(config, player.mainHandItem) -> "no-farming-item"
			else -> ""
		}
		return inactiveReason.isEmpty()
	}

	private fun isHoldingFarmingItem(config: BridgeConfig, stack: ItemStack): Boolean {
		val id = heldItemId
		if (id.isNotEmpty() && (id in EXTRA_FARMING_TOOLS || FARMING_TOOL_PREFIXES.any(id::startsWith))) return true
		if (config.mousematFarmingKeybindsIncludeMousemat && id == SQUEAKY_MOUSEMAT) return true
		return config.mousematFarmingKeybindsIncludeSunsGrasp && stack.isEmpty && sunsGraspEquipped == true
	}

	private fun activate(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val options = client.options
		val overrideNames = HashSet<String>()
		slots.forEachIndexed { index, slot ->
			val mapping = slot.mapping(options)
			// Toggle-mode mappings (toggle attack/use/sneak) stay vanilla: their latched state can't follow a held override.
			if (mapping is ToggleKeyMapping && slot.toggleOption?.invoke(options)?.get() == true) {
				slotMappings[index] = null
				slotOverrides[index] = null
				return@forEachIndexed
			}
			val keyName = normalizeKeyName(slot.get(config), slot.defaultKey)
			val key = if (keyName == UNBOUND_KEY) null else runCatching { InputConstants.getKey(keyName) }.getOrNull()
			slotMappings[index] = mapping
			slotOverrides[index] = key
			if (key != null) overrideNames += key.name
		}
		// Like SkyHanni: a vanilla mapping bound to an input that now overrides another action must not fire, e.g. Jump on
		// Space. Not the eight themselves: one in toggle mode stays vanilla, and a suppressed toggle would latch on.
		val slotOwned = slots.map { it.mapping(options) }
		suppressedMappings = options.keyMappings
			.filter { mapping -> slotOwned.none { it === mapping } && mapping.saveString() in overrideNames }
			.toTypedArray()
		pendingClicks.fill(0)
		active = true
		lastEvent = "activated"
	}

	private fun deactivate() {
		// Clicks queued on the vanilla counters while remapped must not fire once vanilla takes over again.
		drainRemappedClicks()
		active = false
		pendingClicks.fill(0)
		slotMappings.fill(null)
		slotOverrides.fill(null)
		suppressedMappings = emptyArray()
		lastEvent = "deactivated:$inactiveReason"
	}

	private fun drainRemappedClicks() {
		slotMappings.forEach { it?.let(::drainVanillaClicks) }
		suppressedMappings.forEach(::drainVanillaClicks)
	}

	private fun drainVanillaClicks(mapping: KeyMapping) {
		(mapping as Any as KeyMappingAccessor).xclipsenSetClickCount(0)
	}

	private fun clearHeldInputs(reason: String) {
		heldInputs.clear()
		pendingClicks.fill(0)
		lastEvent = reason
	}

	private fun reset(reason: String) {
		if (active) deactivate()
		clearHeldInputs(reason)
		onBarn = false
		heldItemId = ""
		cachedCustomData = null
		cachedItemId = ""
		lastContainerScreen = null
		lastContainerIsEquipmentMenu = false
		lastSignScreenAtMs = 0L
		inactiveReason = reason
	}

	private fun updateSunsGraspFromMenu(client: Minecraft) {
		val screen = client.gui.screen() as? AbstractContainerScreen<*>
		if (screen == null) {
			lastContainerScreen = null
			return
		}
		if (screen !== lastContainerScreen) {
			lastContainerScreen = screen
			val title = screen.title.string
			lastContainerIsEquipmentMenu = EQUIPMENT_MENU_TITLES.any { title.contains(it) }
		}
		if (!lastContainerIsEquipmentMenu) return
		val slots = screen.menu.slots
		if (slots.size <= EQUIPMENT_GLOVES_SLOT) return
		val gloves = slots[EQUIPMENT_GLOVES_SLOT].item
		// An empty slot means the menu content has not arrived yet; an empty gloves slot shows a placeholder item.
		if (gloves.isEmpty) return
		sunsGraspEquipped = readSkyBlockId(gloves.get(DataComponents.CUSTOM_DATA)) == SUNS_GRASP
		sunsGraspSource = "menu"
	}

	private fun skyBlockId(stack: ItemStack): String {
		if (stack.isEmpty) return ""
		val data = stack.get(DataComponents.CUSTOM_DATA) ?: return ""
		if (data !== cachedCustomData) {
			cachedCustomData = data
			cachedItemId = readSkyBlockId(data)
		}
		return cachedItemId
	}

	private fun readSkyBlockId(data: CustomData?): String =
		data?.copyTag()?.getString("id")?.orElse("")?.trim().orEmpty()
}
