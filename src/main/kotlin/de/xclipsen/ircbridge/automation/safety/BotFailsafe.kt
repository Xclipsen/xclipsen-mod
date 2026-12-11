package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.ActionBarStats
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.tags.DamageTypeTags
import net.minecraft.util.Mth
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.item.ItemStack
import org.slf4j.Logger
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Failsafes of a bot that need their own per-tick bookkeeping: an unexpected teleport (a position jump without a recent
 * bot AOTV click or a move the bot announced, [allowTeleports]), a forced camera turn (optional), the hotbar (the AOTV's
 * slot, the watched slots, the weapon's item check), low health, repeated damage the bot does not expect, and chat
 * lines ([onChat]). One instance per bot, configured with [Options]. [check] returns a stop reason; the bot then stops
 * through its normal stop path as a [BotStopCause.FAILSAFE]. Observes only: nothing here sends, cancels or changes
 * packets. The last trigger of every guard (including the ones the bot checks itself, see [record]) is kept for the
 * bot's failsafe status command ([statusLine]).
 *
 * Traces go to [trace] (`FAILSAFE …` lines); every stop is also logged to [logger] as `<logName> failsafe <guard>: …`.
 */
internal class BotFailsafe(
	/** How the stop log line names the bot: "Hideonleaf" logs "Hideonleaf failsafe teleport: …". */
	private val logName: String,
	private val logger: Logger,
	private val trace: AutomationDebug.Sink,
	/** The guards until [start] passes others (the status line shows them before the first run). */
	options: Options = Options(),
) {
	/** Damage the bot expects from its own fight; it never counts towards the foreign-damage guard. */
	interface ExpectedDamage {
		/** How traces and the stop reason name the bot's own damage dealer ("the Hideonleaf"). */
		val label: String

		/** At [start]: the bookkeeping of a new run. */
		fun reset(player: LocalPlayer) {}

		/** Every checked tick, before a new hit is judged (e.g. note a projectile close by). */
		fun observe(player: LocalPlayer, tick: Long) {}

		/** Whether the new hit [source] at [tick] belongs to the bot's own fight. */
		fun isExpected(player: LocalPlayer, source: DamageSource, tick: Long): Boolean
	}

	/** A chat line that warns once per run, or stops the bot. */
	class ChatTrigger(
		/** Guard name in the status line and the trace ("inventory"). */
		val guard: String,
		/** Text a chat line contains (case-insensitive) to trigger. */
		val text: String,
		/** True stops the bot ([ChatResult.stops]); false only warns, once per run. */
		val stops: Boolean,
		/** The stop reason, or the warning the bot announces. */
		val message: String,
		/** How the status line names the guard ("inventory-full warning"). */
		val statusName: String,
		/** How the trace names the line that triggered it ("full-inventory message"). */
		val traceName: String,
	) {
		companion object {
			/** Hypixel's full-inventory notice ("Your inventory is full!"), warning or stopping with [message]. */
			fun inventoryFull(stops: Boolean, message: String): ChatTrigger = ChatTrigger(
				"inventory", INVENTORY_FULL_TEXT, stops, message,
				if (stops) "inventory-full stop" else "inventory-full warning", "full-inventory message",
			)

			private const val INVENTORY_FULL_TEXT = "inventory is full"
		}
	}

	/** What [onChat] found: a stop reason ([stops]) or a warning to announce. */
	class ChatResult(val stops: Boolean, val message: String)

	/** What a bot guards; read on every check. Pass it to [start]. */
	class Options(
		/** The AOTV must stay in the hotbar, in the slot it had at the start (the Hideonleaf bot needs it for every move). */
		val requireAotv: Boolean = false,
		/** Hotbar slots (0..8) whose item must not change during a run. */
		val watchedSlots: IntArray = IntArray(0),
		/** Whether a watched slot that was empty at the start is watched too: an item landing in it is then a change. */
		val watchEmptySlots: Boolean = true,
		/** The weapon's hotbar slot (0..8) for [weaponProblem], or -1. */
		val weaponSlot: Int = -1,
		/** Why the item in [weaponSlot] cannot serve, or null when it can; the reason reads after "hotbar slot N". */
		val weaponProblem: ((ItemStack) -> String?)? = null,
		/** Health share below which [LOW_HEALTH_TICKS] ticks in a row stop the bot; 0 switches the guard off. */
		val lowHealthFraction: Double = DEFAULT_LOW_HEALTH_FRACTION,
		/** The bot's own damage; null switches the foreign-damage guard off. */
		val damage: ExpectedDamage? = null,
		/**
		 * A camera turn of more than this many degrees (yaw plus pitch) within one tick while the bot does not turn the
		 * camera ([HumanRotation.isActive]) stops the bot: the server turned the player. 0 switches the guard off; it needs
		 * a bot that locks the mouse while it runs ([DEFAULT_FORCED_ROTATION_DEGREES] suits one).
		 */
		val forcedRotationDegrees: Float = 0.0f,
		val chatTriggers: List<ChatTrigger> = emptyList(),
	)

	var options = options
		private set

	// Unexpected teleport.
	private var lastX = Double.NaN
	private var lastY = Double.NaN
	private var lastZ = Double.NaN
	/** Position jumps up to this tick are the bot's own moves ([allowTeleports]). */
	private var allowedUntilTick = Long.MIN_VALUE / 2

	// Forced rotation.
	private var lastYaw = Float.NaN
	private var lastPitch = Float.NaN

	// Hotbar layout snapshot from the start.
	private var aotvSlot = -1
	/** Item ids of [Options.watchedSlots] at the start ("" for an empty slot). */
	private var slotItems = emptyArray<String>()
	private var hotbarCheckCountdown = 0

	// Health and damage.
	private var lowHealthTicks = 0
	private var lastDamage: DamageSource? = null
	private val foreignHits = ArrayDeque<Long>()

	// Chat triggers that fired in this run.
	private var chatFired = BooleanArray(options.chatTriggers.size)

	// Diagnostics.
	private var lastTrigger = "none"
	private var lastTriggerMs = 0L
	private var triggers = 0

	/** Takes [options], snapshots the hotbar layout and clears all counters; call on start (after the item checks passed). */
	fun start(player: LocalPlayer, options: Options = this.options) {
		this.options = options
		aotvSlot = AotvItems.findAotv(player)?.slot ?: -1
		slotItems = Array(options.watchedSlots.size) { itemId(player, options.watchedSlots[it]) }
		hotbarCheckCountdown = HOTBAR_CHECK_INTERVAL_TICKS
		lowHealthTicks = 0
		lastDamage = player.lastDamageSource
		foreignHits.clear()
		options.damage?.reset(player)
		chatFired = BooleanArray(options.chatTriggers.size)
		allowedUntilTick = Long.MIN_VALUE / 2
		resetPosition()
	}

	/** Forgets the last position and rotation: the next tick's jump or turn is not checked (world changes, hops, warmup). */
	fun resetPosition() {
		lastX = Double.NaN
		lastY = Double.NaN
		lastZ = Double.NaN
		lastYaw = Float.NaN
		lastPitch = Float.NaN
	}

	/**
	 * The bot moves the player itself (its own trip, a warp, a lobby hop): position jumps within the next [ticks] ticks
	 * are its own. Call it every tick while such a move runs; the window then covers the move's late server confirmation.
	 * Bot AOTV clicks ([AutomationInput.lastAotvClickTick]) count without it.
	 */
	fun allowTeleports(ticks: Long = BOT_TELEPORT_WINDOW_TICKS) {
		allowedUntilTick = maxOf(allowedUntilTick, HotbarSwapGuard.currentTick() + ticks)
	}

	/**
	 * Per tick while running. [moveGuards] is false while the bot changes worlds or in its first tick after an arrival
	 * (warps and arrival moves are expected): it rests the teleport and forced-rotation guards. Returns a stop reason or
	 * null.
	 */
	fun check(player: LocalPlayer, moveGuards: Boolean): String? {
		val tick = HotbarSwapGuard.currentTick()
		teleportProblem(player, tick, moveGuards)?.let { return it }
		rotationProblem(player, moveGuards)?.let { return it }
		hotbarProblem(player)?.let { return it }
		healthProblem(player)?.let { return it }
		return damageProblem(player, tick)
	}

	private fun teleportProblem(player: LocalPlayer, tick: Long, active: Boolean): String? {
		val previousX = lastX
		val previousY = lastY
		val previousZ = lastZ
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		if (!active || previousX.isNaN()) return null
		val dx = player.x - previousX
		val dy = player.y - previousY
		val dz = player.z - previousZ
		val jump = sqrt(dx * dx + dy * dy + dz * dz)
		if (jump <= UNEXPECTED_TELEPORT_DISTANCE) return null
		val sinceClick = tick - AutomationInput.lastAotvClickTick
		if (AutomationInput.lastAotvClickTick >= 0 && sinceClick <= BOT_TELEPORT_WINDOW_TICKS) return null
		if (tick <= allowedUntilTick) return null
		return trigger(
			"teleport",
			"moved ${AutomationDebug.d2(jump)} blocks in one tick without a bot teleport " +
				"(last bot AOTV click ${if (AutomationInput.lastAotvClickTick < 0) "never" else "${sinceClick}t ago"}) " +
				"from ${AutomationDebug.xyz(previousX, previousY, previousZ)} to ${AutomationDebug.xyz(player.x, player.y, player.z)}",
			"unexpected teleport (${AutomationDebug.d2(jump)} blocks) not caused by the bot",
		)
	}

	/** A camera jump while the bot's camera rests: the server turned the player (an anti-macro check). */
	private fun rotationProblem(player: LocalPlayer, active: Boolean): String? {
		val previousYaw = lastYaw
		val previousPitch = lastPitch
		lastYaw = player.yRot
		lastPitch = player.xRot
		val limit = options.forcedRotationDegrees
		if (limit <= 0.0f || !active || previousYaw.isNaN() || HumanRotation.isActive) return null
		val turned = abs(Mth.wrapDegrees(player.yRot - previousYaw)) + abs(player.xRot - previousPitch)
		if (turned <= limit) return null
		return trigger(
			"rotation",
			"camera turned ${AutomationDebug.a1(turned)}° in one tick while the bot did not turn it " +
				"(from ${AutomationDebug.rot(previousYaw, previousPitch)} to ${AutomationDebug.rot(player.yRot, player.xRot)})",
			String.format(Locale.ROOT, "the camera was turned by %.0f° without the bot", turned),
		)
	}

	private fun hotbarProblem(player: LocalPlayer): String? {
		if (--hotbarCheckCountdown > 0) return null
		hotbarCheckCountdown = HOTBAR_CHECK_INTERVAL_TICKS
		if (options.requireAotv) {
			val aotv = AotvItems.findAotv(player)
			if (aotv == null) {
				return trigger("hotbar", "no AOTV in the hotbar (was slot ${aotvSlot + 1})", "no Aspect of the Void in the hotbar")
			}
			if (aotvSlot >= 0 && aotv.slot != aotvSlot) {
				return trigger(
					"hotbar", "AOTV moved from slot ${aotvSlot + 1} to ${aotv.slot + 1}",
					"hotbar layout changed: the Aspect of the Void moved from slot ${aotvSlot + 1} to ${aotv.slot + 1}",
				)
			}
		}
		val watched = options.watchedSlots
		for (index in watched.indices) {
			val slot = watched[index]
			val was = slotItems[index]
			if (was.isEmpty() && !options.watchEmptySlots) continue
			val now = itemId(player, slot)
			if (now != was) {
				return trigger(
					"hotbar", "slot ${slot + 1} changed from ${was.ifEmpty { "empty" }} to ${now.ifEmpty { "empty" }}",
					"hotbar layout changed: slot ${slot + 1} now holds ${now.ifEmpty { "nothing" }} (was ${was.ifEmpty { "empty" }})",
				)
			}
		}
		val weaponSlot = options.weaponSlot
		val problem = if (weaponSlot >= 0) options.weaponProblem?.invoke(player.inventory.getItem(weaponSlot)) else null
		if (problem != null) {
			return trigger("hotbar", "slot ${weaponSlot + 1} $problem", "hotbar slot ${weaponSlot + 1} $problem")
		}
		return null
	}

	/** Health share from the action bar (exact SkyBlock health), else the vanilla health bar Hypixel scales to it. */
	private fun healthFraction(player: LocalPlayer): Double {
		val fromActionBar = ActionBarStats.healthFraction()
		if (fromActionBar >= 0.0) return fromActionBar
		val max = player.maxHealth
		return if (max > 0.0f) (player.health / max).toDouble() else 1.0
	}

	private fun healthProblem(player: LocalPlayer): String? {
		val limit = options.lowHealthFraction
		if (limit <= 0.0) return null
		val fraction = healthFraction(player)
		lowHealthTicks = if (fraction < limit) lowHealthTicks + 1 else 0
		if (lowHealthTicks < LOW_HEALTH_TICKS) return null
		val percent = (fraction * 100.0).toInt()
		return trigger(
			"health", "health at $percent % for ${lowHealthTicks}t (action bar ${ActionBarStats.health}/${ActionBarStats.maxHealth}, vanilla ${player.health}/${player.maxHealth})",
			"health is low ($percent %)",
		)
	}

	/**
	 * Counts hits the bot does not expect ([Options.damage]): [FOREIGN_HITS_LIMIT] of them within [FOREIGN_HIT_WINDOW_MS]
	 * stop the bot. Fall damage is the bot's own fall handling and is not counted.
	 */
	private fun damageProblem(player: LocalPlayer, tick: Long): String? {
		val rule = options.damage ?: return null
		rule.observe(player, tick)
		val source = player.lastDamageSource
		if (source == null || source === lastDamage) return null
		lastDamage = source
		val expected = rule.isExpected(player, source, tick)
		val fall = source.`is`(DamageTypeTags.IS_FALL)
		val type = source.typeHolder().unwrapKey().map { it.identifier().path }.orElse("unknown")
		val now = System.currentTimeMillis()
		if (expected || fall) {
			log { "FAILSAFE damage $type ${if (fall) "(fall, not counted)" else "(from ${rule.label})"} health=${percentText(player)}" }
			return null
		}
		foreignHits.addLast(now)
		while (foreignHits.isNotEmpty() && now - foreignHits.first() > FOREIGN_HIT_WINDOW_MS) foreignHits.removeFirst()
		val direct = source.directEntity
		val cause = source.entity
		val who = (cause ?: direct)?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path } ?: "no entity"
		log { "FAILSAFE damage $type from $who not from ${rule.label} (${foreignHits.size}/$FOREIGN_HITS_LIMIT in ${FOREIGN_HIT_WINDOW_MS / 1000} s) health=${percentText(player)}" }
		if (foreignHits.size < FOREIGN_HITS_LIMIT) return null
		foreignHits.clear()
		return trigger(
			"damage", "$FOREIGN_HITS_LIMIT hits within ${FOREIGN_HIT_WINDOW_MS / 1000} s not from ${rule.label} (last: $type from $who)",
			"taking damage from something other than ${rule.label} ($type from $who)",
		)
	}

	/** Chat check: the first trigger whose text the line contains, or null. A warning fires once per run. */
	fun onChat(text: String): ChatResult? {
		val chatTriggers = options.chatTriggers
		for (index in chatTriggers.indices) {
			val chatTrigger = chatTriggers[index]
			if (chatFired.getOrElse(index) { true } || !text.contains(chatTrigger.text, ignoreCase = true)) continue
			chatFired[index] = true
			val detail = "${chatTrigger.traceName}: $text"
			if (chatTrigger.stops) return ChatResult(true, trigger(chatTrigger.guard, detail, chatTrigger.message))
			record(chatTrigger.guard, detail, "warned")
			return ChatResult(false, chatTrigger.message)
		}
		return null
	}

	private fun trigger(guard: String, detail: String, reason: String): String {
		record(guard, detail, "stop")
		return reason
	}

	/** Records a guard trigger (also from guards the bot checks itself) for the status line and the debug trace. */
	fun record(guard: String, detail: String, action: String) {
		triggers++
		lastTrigger = "$guard: $detail -> $action"
		lastTriggerMs = System.currentTimeMillis()
		log { "FAILSAFE $guard triggered ($action): $detail" }
		if (action == "stop") logger.info("{} failsafe {}: {}", logName, guard, detail)
	}

	private inline fun log(message: () -> String) {
		if (trace.enabled) trace.write(message())
	}

	private fun itemId(player: LocalPlayer, slot: Int): String {
		val stack = player.inventory.getItem(slot)
		if (stack.isEmpty) return ""
		val id = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("").orEmpty()
		return id.ifEmpty { BuiltInRegistries.ITEM.getKey(stack.item).toString() }
	}

	private fun percentText(player: LocalPlayer): String = "${(healthFraction(player) * 100.0).toInt()}%"

	/**
	 * The guards for the bot's failsafe status command: each with whether it is armed, then [extra] (the bot's own state,
	 * e.g. spot cooldowns), the guards the bot checks itself ([botGuards]) and the last trigger. [hopping]: the bot is
	 * changing worlds, which rests the position, rotation, health and damage guards.
	 */
	fun statusLine(running: Boolean, hopping: Boolean, botGuards: List<String>, extra: String = ""): String {
		val armed = running && !hopping
		val guards = ArrayList<String>()
		guards += String.format(
			Locale.ROOT, "teleport>%.0f blocks without a bot AOTV click in %dt=%s",
			UNEXPECTED_TELEPORT_DISTANCE, BOT_TELEPORT_WINDOW_TICKS, onOff(armed && !lastX.isNaN()),
		)
		if (options.forcedRotationDegrees > 0.0f) {
			guards += String.format(Locale.ROOT, "rotation>%.0f° without the bot=%s", options.forcedRotationDegrees, onOff(armed && !lastYaw.isNaN()))
		}
		val slots = ArrayList<String>()
		if (options.requireAotv) slots += "aotv slot ${aotvSlot + 1}"
		for (index in options.watchedSlots.indices) {
			slots += "slot ${options.watchedSlots[index] + 1} '${slotItems.getOrElse(index) { "" }.ifEmpty { "empty" }}'"
		}
		if (slots.isNotEmpty() || options.weaponProblem != null) guards += "hotbar(${slots.joinToString(", ")})=${onOff(running)}"
		if (options.lowHealthFraction > 0.0) {
			guards += "health<${(options.lowHealthFraction * 100).toInt()}% for ${LOW_HEALTH_TICKS}t=${onOff(armed)}"
		}
		if (options.damage != null) guards += "foreign damage ${FOREIGN_HITS_LIMIT}x in ${FOREIGN_HIT_WINDOW_MS / 1000} s=${onOff(armed)}"
		for (index in options.chatTriggers.indices) {
			val chatTrigger = options.chatTriggers[index]
			val fired = chatFired.getOrElse(index) { false }
			guards += "${chatTrigger.statusName}=${if (fired) (if (chatTrigger.stops) "fired" else "sent") else onOff(running)}"
		}
		if (extra.isNotEmpty()) guards += extra
		val ago = if (lastTriggerMs == 0L) "" else " (${(System.currentTimeMillis() - lastTriggerMs) / 1000} s ago)"
		return "running=$running, guards: ${guards.joinToString(", ")}; bot guards: ${botGuards.joinToString(", ")}; " +
			"triggers=$triggers, last=$lastTrigger$ago"
	}

	private fun onOff(on: Boolean): String = if (on) "on" else "off"

	companion object {
		/** One-tick position jump that counts as a teleport (terminal falling speed is about 3.9 blocks per tick). */
		const val UNEXPECTED_TELEPORT_DISTANCE = 6.0
		/** A jump this many ticks after a bot AOTV click is the bot's own teleport (or its late server confirmation); other clicks do not count. */
		const val BOT_TELEPORT_WINDOW_TICKS = 40L
		const val HOTBAR_CHECK_INTERVAL_TICKS = 10
		const val DEFAULT_LOW_HEALTH_FRACTION = 0.35
		const val LOW_HEALTH_TICKS = 10
		const val FOREIGN_HITS_LIMIT = 3
		const val FOREIGN_HIT_WINDOW_MS = 10_000L
		/** A forced-rotation limit for a bot that locks the mouse while it runs (the farm bot's). */
		const val DEFAULT_FORCED_ROTATION_DEGREES = 25.0f
	}
}
