package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.mixin.KeyMappingAccessor
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.HitResult

/**
 * Genuine client inputs for automated hotbar swaps and use clicks: requests are delivered as key presses through the
 * KeyMapping consumeClick override on the next tick, so vanilla sends its own packets (nothing is spoofed). At most one
 * slot change per tick and never in the tick of a use click, which together with [HotbarSwapGuard] rules out 0-tick
 * swaps. While [active], the real use/attack keys are ignored (unless [playerHands]), so are the hotbar keys (unless
 * [playerHotbar]), and [sneak] drives the sneak key (unless [playerMovement] leaves it to the player); inactive, every
 * override returns -1 (vanilla). Movement keys (walk, jump, sprint) are never
 * overridden here.
 *
 * A use click is queued in one tick and consumed in the next one's key handling, after vanilla's fresh crosshair pick,
 * whose result the click then uses. A click queued with a guard ([clickUse]) checks that fresh result again when it is
 * consumed and is dropped (no packet, [lastDroppedUseClickTick]) when the guard objects. Attack (left) clicks
 * ([clickAttack]) work the same way through the bound attack key. A held attack key ([holdAttack], the Auto Miner) lets
 * vanilla's own `continueDestroyBlock` dig the block under the crosshair while its guard accepts that block.
 */
internal object AutomationInput {
	var active = false
		private set
	/** Held sneak while active. The Hideonleaf bot drives sneak through its own movement inputs instead. */
	var sneak = false
	/**
	 * While active, the player's own held attack and sneak keys pass through instead of reading as released (the use key
	 * stays blocked so it cannot fire an extra click). Reset by [activate]; set it right after.
	 */
	var keepHeldKeys = false
	/**
	 * While active, the player moves themselves: their own sneak key passes through like every movement key (walk, jump,
	 * sprint), while use and attack stay with the bot. The Auto Miner sets it; the Hideonleaf bot and the etherwarp
	 * assist drive sneak themselves and leave it off. Reset by [activate]; set it right after.
	 */
	var playerMovement = false

	/** The player holds their own sneak key: its real state under every override (a bot's held sneak included). */
	fun playerSneaking(): Boolean = (Minecraft.getInstance().options.keyShift as KeyMappingAccessor).xclipsenRawDown()
	/**
	 * While active, the player's own hotbar keys pass through while no swap of the bot is pending, so they can take
	 * another item (the Auto Miner hands over then). Reset by [activate]; set it right after.
	 */
	var playerHotbar = false
	/**
	 * While active, the player's own use and attack keys pass through while the bot has nothing queued or held (the Auto
	 * Miner while it waits for ore, so the AOTV works). Reset by [activate].
	 */
	var playerHands = false
	private var pendingUseClicks = 0
	/** Guard of the pending use click ([clickUse]), or null. */
	private var pendingUseGuard: ((HitResult?) -> String?)? = null
	private var pendingHotbarSlot = -1
	private var hotbarRequestTick = -1L
	private var useClickTick = -1L
	private var droppedUseClickTick = -1L
	/** Tick of the last [holdUse] renewal, or -1. */
	private var holdUseTick = -1L
	private var holdUseGuard: ((HitResult?) -> String?)? = null
	/** Hotbar slot held when the hold was last renewed: a slot change (also the scroll wheel) keeps the key up. */
	private var holdUseSlot = -1
	private var heldUseTick = -1L
	private var pendingAttackClicks = 0
	/** Guard of the pending attack click ([clickAttack]), or null. */
	private var pendingAttackGuard: ((HitResult?) -> String?)? = null
	private var attackClickTick = -1L
	private var droppedAttackClickTick = -1L
	/** Tick of the last [holdAttack] renewal, or -1. */
	private var holdAttackTick = -1L
	private var holdAttackGuard: ((HitResult?) -> String?)? = null

	/** [HotbarSwapGuard] tick in which the held use key last made vanilla use the held item ([onStartUseItem]), or -1. */
	val lastHeldUseTick: Long
		get() = heldUseTick

	/** [HotbarSwapGuard] tick of the last queued use click, or -1. */
	val lastUseClickTick: Long
		get() = useClickTick

	/**
	 * [HotbarSwapGuard] tick the last dropped use click was queued in ([clickUse] with a guard that objected to the
	 * crosshair when the click was consumed), or -1. The caller compares it with the tick of its own click.
	 */
	val lastDroppedUseClickTick: Long
		get() = droppedUseClickTick

	/**
	 * [HotbarSwapGuard] tick of the last hotbar swap requested through [selectHotbar], or -1; with [hasPendingHotbarSwap]
	 * it tells a held-slot change of the bot from one by the player or the server (`BotFailsafe`'s held-slot guard).
	 */
	val lastHotbarRequestTick: Long
		get() = hotbarRequestTick

	/** A swap requested through [selectHotbar] waits for its key press. */
	val hasPendingHotbarSwap: Boolean
		get() = pendingHotbarSlot >= 0

	/** [HotbarSwapGuard] tick of the last queued attack click ([clickAttack]), or -1. */
	val lastAttackClickTick: Long
		get() = attackClickTick

	/** [HotbarSwapGuard] tick the last dropped attack click was queued in ([clickAttack]), or -1. */
	val lastDroppedAttackClickTick: Long
		get() = droppedAttackClickTick

	fun activate() {
		pendingUseClicks = 0
		pendingUseGuard = null
		pendingAttackClicks = 0
		pendingAttackGuard = null
		droppedAttackClickTick = -1L
		releaseUse()
		releaseAttack()
		droppedUseClickTick = -1L
		pendingHotbarSlot = -1
		sneak = false
		keepHeldKeys = false
		playerMovement = false
		playerHotbar = false
		playerHands = false
		active = true
	}

	fun deactivate() {
		// A click queued this tick already sits in the real key's click count: once inactive, vanilla would consume it
		// next tick without the guard (e.g. right after a failsafe stop), so it goes with the bot.
		if (pendingUseClicks > 0) drain(Minecraft.getInstance().options.keyUse)
		if (pendingAttackClicks > 0) drain(Minecraft.getInstance().options.keyAttack)
		pendingUseClicks = 0
		pendingUseGuard = null
		pendingAttackClicks = 0
		pendingAttackGuard = null
		releaseUse()
		releaseAttack()
		pendingHotbarSlot = -1
		sneak = false
		keepHeldKeys = false
		playerMovement = false
		playerHotbar = false
		playerHands = false
		active = false
	}

	/**
	 * Queues one use-key click through the bound use key; consumed by vanilla's keybind handling next tick. [guard], when
	 * given, sees the crosshair result the click would use at that point (vanilla's fresh pick of the next tick) and
	 * returns why the click must not happen there (a player or NPC that would get the interact instead), or null to let
	 * it through. A click it objects to is dropped and never sent ([lastDroppedUseClickTick]).
	 */
	fun clickUse(client: Minecraft, guard: ((HitResult?) -> String?)? = null): Boolean {
		if (!active || !canClickThisTick()) return false
		pendingUseClicks = 1
		pendingUseGuard = guard
		useClickTick = HotbarSwapGuard.currentTick()
		val key = KeyMappingHelper.getBoundKeyOf(client.options.keyUse)
		if (key != InputConstants.UNKNOWN) KeyMapping.click(key)
		return true
	}

	/**
	 * Queues one attack-key (left) click through the bound attack key, like [clickUse]: consumed by vanilla's keybind
	 * handling next tick, where vanilla attacks the entity under the fresh crosshair (or swings, or starts breaking a
	 * block). [guard] is required and sees that fresh crosshair: a click it objects to is dropped and never sent
	 * ([lastDroppedAttackClickTick]). The attack key itself is only reported held during a [holdAttack].
	 */
	fun clickAttack(client: Minecraft, guard: (HitResult?) -> String?): Boolean {
		if (!active || !canClickThisTick()) return false
		pendingAttackClicks = 1
		pendingAttackGuard = guard
		attackClickTick = HotbarSwapGuard.currentTick()
		val key = KeyMappingHelper.getBoundKeyOf(client.options.keyAttack)
		if (key != InputConstants.UNKNOWN) KeyMapping.click(key)
		return true
	}

	/**
	 * Holds the use key down for the next tick's key handling, where vanilla uses the held item as soon as its use delay
	 * allows and again every 4 ticks while the key stays down. Renew it every tick: a hold not renewed lapses after one
	 * tick by itself, and [releaseUse] ends it at once. [guard] sees the fresh crosshair every time vanilla reads the key
	 * and keeps it up while it objects. Like a click, a hold needs a held slot that is stable and sent; a hold request
	 * then blocks hotbar swaps and use clicks until it is released. False when it cannot be held this tick.
	 */
	fun holdUse(guard: (HitResult?) -> String?): Boolean {
		if (!active) return false
		val tick = HotbarSwapGuard.currentTick()
		if (pendingHotbarSlot >= 0 || pendingUseClicks > 0 || tick - hotbarRequestTick < 2 || tick - HotbarSwapGuard.lastSlotPacketTick() < 1) {
			return false
		}
		holdUseTick = tick
		holdUseGuard = guard
		holdUseSlot = (Minecraft.getInstance() as Minecraft?)?.player?.inventory?.selectedSlot ?: -1
		return true
	}

	fun releaseUse() {
		holdUseTick = -1L
		holdUseGuard = null
		holdUseSlot = -1
	}

	/**
	 * Holds the attack key down for the next tick's key handling, where vanilla's `continueAttack` digs the block under
	 * the fresh crosshair (`continueDestroyBlock`: it starts a dig on a new block and continues the current one; the
	 * server decides when the block breaks). Renew it every tick: a hold not renewed lapses after one tick by itself, and
	 * [releaseAttack] ends it at once. [guard] sees the fresh crosshair every time vanilla reads the key and keeps it up
	 * while it objects (another block than the one to mine, an entity, the air); a key that reads up makes vanilla abort
	 * its dig. It never clicks: a dig vanilla already counts as running on the same block is not started again (see
	 * [clickAttack] for that). False while inactive.
	 */
	fun holdAttack(guard: (HitResult?) -> String?): Boolean {
		if (!active) return false
		holdAttackTick = HotbarSwapGuard.currentTick()
		holdAttackGuard = guard
		return true
	}

	fun releaseAttack() {
		holdAttackTick = -1L
		holdAttackGuard = null
	}

	/** A [holdAttack] renewed this tick or the one before. */
	val isHoldingAttack: Boolean
		get() = holdAttackTick >= 0 && HotbarSwapGuard.currentTick() - holdAttackTick <= 1

	/** isDown of the attack key while active: down only during a [holdAttack] whose guard accepts the fresh crosshair. */
	fun attackKeyDown(): Boolean {
		if (!active || !isHoldingAttack) return false
		val blocked = holdAttackGuard?.invoke(Minecraft.getInstance().hitResult) ?: return true
		AutomationDebug.throttled("attackHoldBlocked") { "ATTACK hold kept up: $blocked" }
		return false
	}

	/** `Minecraft.startUseItem` head: a use while the key is held came from the hold ([lastHeldUseTick]). */
	fun onStartUseItem() {
		if (active && isHoldingUse) heldUseTick = HotbarSwapGuard.currentTick()
	}

	/** A [holdUse] renewed this tick or the one before. */
	val isHoldingUse: Boolean
		get() = holdUseTick >= 0 && HotbarSwapGuard.currentTick() - holdUseTick <= 1

	/** isDown of the use key while active: down only during a [holdUse] whose guard accepts the fresh crosshair. */
	fun useKeyDown(): Boolean {
		if (!active || !isHoldingUse) return false
		// Never in a tick a slot packet went out, nor once the held slot changed (e.g. by the scroll wheel): no swap and
		// use in one tick, and the hold never uses an item it was not renewed for.
		val slot = Minecraft.getInstance().player?.inventory?.selectedSlot ?: return false
		if (slot != holdUseSlot || HotbarSwapGuard.lastSlotPacketTick() == HotbarSwapGuard.currentTick()) return false
		val blocked = holdUseGuard?.invoke(Minecraft.getInstance().hitResult) ?: return true
		AutomationDebug.throttled("useHoldBlocked") { "USE hold kept up: $blocked" }
		return false
	}

	/**
	 * Presses hotbar key [slot] once; true when the slot is already held. At most one slot change per tick and never
	 * in a tick with a use click. A held use key ([holdUse]) is released first and the swap waits a tick, so the held
	 * key can never use the newly selected item.
	 */
	fun selectHotbar(player: LocalPlayer, slot: Int): Boolean {
		if (player.inventory.selectedSlot == slot) return true
		if (!active) return false
		if (isHoldingUse) {
			releaseUse()
			return false
		}
		val tick = HotbarSwapGuard.currentTick()
		if (hotbarRequestTick == tick || useClickTick == tick || attackClickTick == tick || pendingUseClicks > 0 || pendingAttackClicks > 0 ||
			pendingHotbarSlot >= 0
		) {
			return false
		}
		pendingHotbarSlot = slot
		hotbarRequestTick = tick
		AutomationDebug.log { "HOTBAR swap requested ${player.inventory.selectedSlot + 1} -> ${slot + 1}" }
		return false
	}

	/** A use or attack click may be queued once the held slot has been stable and sent for at least one full tick. */
	fun canClickThisTick(): Boolean {
		val tick = HotbarSwapGuard.currentTick()
		return pendingHotbarSlot < 0 && pendingUseClicks == 0 && pendingAttackClicks == 0 && !isHoldingUse &&
			tick - hotbarRequestTick >= 2 && tick - HotbarSwapGuard.lastSlotPacketTick() >= 1
	}

	fun hasPendingClick(): Boolean = pendingUseClicks > 0

	fun hasPendingAttack(): Boolean = pendingAttackClicks > 0

	fun overrideIsDown(mapping: KeyMapping): Int {
		if (!active) return -1
		val options = Minecraft.getInstance().options
		return when {
			mapping === options.keyShift -> if (sneak) 1 else if (keepHeldKeys || playerMovement) -1 else 0
			mapping === options.keyUse -> if (useKeyDown()) 1 else if (playerHands) -1 else 0
			mapping === options.keyAttack -> if (attackKeyDown()) 1 else if (keepHeldKeys || playerHands) -1 else 0
			else -> -1
		}
	}

	fun overrideConsumeClick(mapping: KeyMapping): Int {
		if (!active) return -1
		val options = Minecraft.getInstance().options
		if (mapping === options.keyUse) {
			if (playerHands && pendingUseClicks <= 0) return -1
			drain(mapping)
			if (pendingUseClicks <= 0) return 0
			pendingUseClicks--
			val guard = pendingUseGuard
			pendingUseGuard = null
			// The crosshair was picked again at the start of this tick, after the click was decided on: check it again.
			val blocked = guard?.invoke(Minecraft.getInstance().hitResult)
			if (blocked != null) {
				droppedUseClickTick = useClickTick
				AutomationDebug.throttled("useClickDropped") { "USE click of tick $useClickTick dropped when consumed: $blocked" }
				return 0
			}
			return 1
		}
		if (mapping === options.keyAttack) {
			if ((keepHeldKeys || playerHands) && pendingAttackClicks <= 0) return -1
			drain(mapping)
			if (pendingAttackClicks <= 0) return 0
			pendingAttackClicks--
			val guard = pendingAttackGuard
			pendingAttackGuard = null
			val blocked = guard?.invoke(Minecraft.getInstance().hitResult)
			if (blocked != null) {
				droppedAttackClickTick = attackClickTick
				AutomationDebug.throttled("attackClickDropped") { "ATTACK click of tick $attackClickTick dropped when consumed: $blocked" }
				return 0
			}
			return 1
		}
		val hotbar = options.keyHotbarSlots
		for (index in hotbar.indices) {
			if (hotbar[index] !== mapping) continue
			// Never in the tick of a queued bot click: vanilla handles hotbar keys first, the click would take the new item.
			if (playerHotbar && pendingHotbarSlot < 0 && pendingUseClicks <= 0 && pendingAttackClicks <= 0) return -1
			drain(mapping)
			if (pendingHotbarSlot != index) return 0
			pendingHotbarSlot = -1
			return 1
		}
		return -1
	}

	private fun drain(mapping: KeyMapping) {
		(mapping as KeyMappingAccessor).xclipsenSetClickCount(0)
	}
}
