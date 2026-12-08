package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.HitResult

/**
 * The bot's genuine client inputs: KeyMapping isDown overrides for movement. Use clicks and hotbar keys go through the
 * shared [AutomationInput], which the bot activates while it runs. Every override returns -1 (vanilla) otherwise.
 */
internal object HideonleafInput {
	var active = false
		private set
	var forward = false
	var back = false
	var left = false
	var right = false
	var jump = false
	var sneak = false
	var sprint = false

	/**
	 * [de.xclipsen.ircbridge.HotbarSwapGuard] tick of the last queued AOTV click ([clickAotv]), or -1. Bullet returns
	 * are use clicks too but never teleport, so they do not count for the unexpected-teleport guard. A click dropped
	 * when it was consumed ([lastDroppedClickTick]) never went out and does not count either.
	 */
	var lastAotvClickTick = -1L
		get() = if (field >= 0 && field == AutomationInput.lastDroppedUseClickTick) previousAotvClickTick else field
		private set
	private var previousAotvClickTick = -1L

	fun activate() {
		releaseMovement()
		AutomationInput.activate()
		lastAotvClickTick = -1L
		previousAotvClickTick = -1L
		active = true
	}

	fun deactivate() {
		releaseMovement()
		AutomationInput.deactivate()
		active = false
	}

	fun releaseMovement() {
		forward = false
		back = false
		left = false
		right = false
		jump = false
		sneak = false
		sprint = false
	}

	/**
	 * Queues one use-key click through the bound use key; consumed by vanilla's keybind handling next tick, and dropped
	 * there when [guard] objects to the fresh crosshair ([AutomationInput.clickUse], [lastDroppedClickTick]). The guard is
	 * required: no bot click may skip the check for a player or NPC under the crosshair.
	 */
	fun clickUse(client: Minecraft, guard: (HitResult?) -> String?): Boolean = AutomationInput.clickUse(client, guard)

	/**
	 * Queues one attack-key (left) click, consumed by vanilla next tick and dropped there when [guard] objects to the
	 * fresh crosshair ([AutomationInput.clickAttack]). Bullets are returned with these: Hypixel no longer takes a right
	 * click for that.
	 */
	fun clickAttack(client: Minecraft, guard: (HitResult?) -> String?): Boolean = AutomationInput.clickAttack(client, guard)

	/** Tick the last dropped attack click was queued in ([AutomationInput.lastDroppedAttackClickTick]), or -1. */
	val lastDroppedAttackTick: Long
		get() = AutomationInput.lastDroppedAttackClickTick

	fun hasPendingAttack(): Boolean = AutomationInput.hasPendingAttack()

	/** [clickUse] with the AOTV held (etherwarp or instant transmission): also marks [lastAotvClickTick]. */
	fun clickAotv(client: Minecraft, guard: (HitResult?) -> String?): Boolean {
		if (!AutomationInput.clickUse(client, guard)) return false
		previousAotvClickTick = lastAotvClickTick
		lastAotvClickTick = AutomationInput.lastUseClickTick
		return true
	}

	/** Tick the last dropped use click was queued in ([AutomationInput.lastDroppedUseClickTick]), or -1. */
	val lastDroppedClickTick: Long
		get() = AutomationInput.lastDroppedUseClickTick

	/** Presses hotbar key [slot] once. At most one slot change per tick and never in a tick with a use click. */
	fun selectHotbar(player: LocalPlayer, slot: Int): Boolean = AutomationInput.selectHotbar(player, slot)

	/** A use click may be queued once the held slot has been stable and sent for at least one full tick. */
	fun canClickThisTick(): Boolean = AutomationInput.canClickThisTick()

	fun hasPendingClick(): Boolean = AutomationInput.hasPendingClick()

	/**
	 * Holds the use key for the next tick ([AutomationInput.holdUse]); renew it every tick. The guard is required, as for
	 * [clickUse]: it also has to refuse the AOTV.
	 */
	fun holdUse(guard: (HitResult?) -> String?): Boolean = AutomationInput.holdUse(guard)

	fun releaseUse() = AutomationInput.releaseUse()

	val isHoldingUse: Boolean
		get() = AutomationInput.isHoldingUse

	/** Tick in which the held use key last made vanilla use the held item ([AutomationInput.lastHeldUseTick]), or -1. */
	val lastHeldUseTick: Long
		get() = AutomationInput.lastHeldUseTick

	fun overrideIsDown(mapping: KeyMapping): Int {
		if (!active) return -1
		val options = Minecraft.getInstance().options
		return when {
			mapping === options.keyUp -> forward.toOverride()
			mapping === options.keyDown -> back.toOverride()
			mapping === options.keyLeft -> left.toOverride()
			mapping === options.keyRight -> right.toOverride()
			mapping === options.keyJump -> jump.toOverride()
			mapping === options.keyShift -> sneak.toOverride()
			mapping === options.keySprint -> sprint.toOverride()
			mapping === options.keyUse -> AutomationInput.useKeyDown().toOverride()
			mapping === options.keyAttack -> 0
			else -> -1
		}
	}

	private fun Boolean.toOverride(): Int = if (this) 1 else 0
}
