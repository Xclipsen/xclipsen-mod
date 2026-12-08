package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.ShulkerTracerRenderer
import de.xclipsen.ircbridge.automation.ActionBarStats
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.tags.DamageTypeTags
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.projectile.ShulkerBullet
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * Failsafes of the Hideonleaf bot that need their own per-tick bookkeeping: an unexpected teleport (a position jump
 * without a recent bot click), the hotbar layout (AOTV slot, fight slot item), low health and repeated damage from
 * something other than the Hideonleaf. [check] returns a stop reason; the bot then stops through its normal stop path.
 * Observes only: nothing here sends, cancels or changes packets. The last trigger of every guard (including the ones
 * the bot checks itself, see [record]) is kept for `/xclipsen dev hideonleaf failsafe status`.
 */
internal object HideonleafFailsafe {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")

	// Unexpected teleport.
	private var lastX = Double.NaN
	private var lastY = Double.NaN
	private var lastZ = Double.NaN

	// Hotbar layout snapshot from the start.
	private var aotvSlot = -1
	private var fightSlotItem = ""
	private var hotbarCheckCountdown = 0

	// Health and damage.
	private var lowHealthTicks = 0
	private var lastDamage: DamageSource? = null
	private val foreignHits = ArrayDeque<Long>()
	private var bulletNearTick = Long.MIN_VALUE / 2
	private var levitationTick = Long.MIN_VALUE / 2
	private var hadLevitation = false
	private var inventoryFullWarned = false

	// Diagnostics.
	private var lastTrigger = "none"
	private var lastTriggerMs = 0L
	private var triggers = 0

	/** Snapshots the hotbar layout and clears all counters; call on start (after the item checks passed). */
	fun start(player: LocalPlayer, fightSlot: Int) {
		aotvSlot = AotvItems.findAotv(player)?.slot ?: -1
		fightSlotItem = itemId(player, fightSlot)
		hotbarCheckCountdown = HOTBAR_CHECK_INTERVAL_TICKS
		lowHealthTicks = 0
		lastDamage = player.lastDamageSource
		foreignHits.clear()
		hadLevitation = player.hasEffect(MobEffects.LEVITATION)
		inventoryFullWarned = false
		resetPosition()
	}

	/** Forgets the last position: the next tick's jump is not checked (world changes, hops, warmup). */
	fun resetPosition() {
		lastX = Double.NaN
		lastY = Double.NaN
		lastZ = Double.NaN
	}

	/**
	 * Per tick while running. [teleportGuard] is false while hopping or in the first warmup tick (warps and arrival moves are
	 * expected). Returns a stop reason or null.
	 */
	fun check(player: LocalPlayer, fightSlot: Int, teleportGuard: Boolean): String? {
		val tick = HideonleafDebug.tick
		teleportProblem(player, tick, teleportGuard)?.let { return it }
		hotbarProblem(player, fightSlot)?.let { return it }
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
		return trigger(
			"teleport",
			"moved ${HideonleafDebug.d2(jump)} blocks in one tick without a bot teleport " +
				"(last bot AOTV click ${if (AutomationInput.lastAotvClickTick < 0) "never" else "${sinceClick}t ago"}) " +
				"from ${HideonleafDebug.xyz(previousX, previousY, previousZ)} to ${HideonleafDebug.xyz(player.x, player.y, player.z)}",
			"unexpected teleport (${HideonleafDebug.d2(jump)} blocks) not caused by the bot",
		)
	}

	private fun hotbarProblem(player: LocalPlayer, fightSlot: Int): String? {
		if (--hotbarCheckCountdown > 0) return null
		hotbarCheckCountdown = HOTBAR_CHECK_INTERVAL_TICKS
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
		val fightItem = itemId(player, fightSlot)
		if (fightItem != fightSlotItem) {
			return trigger(
				"hotbar", "slot ${fightSlot + 1} changed from ${fightSlotItem.ifEmpty { "empty" }} to ${fightItem.ifEmpty { "empty" }}",
				"hotbar layout changed: slot ${fightSlot + 1} now holds ${fightItem.ifEmpty { "nothing" }} (was ${fightSlotItem.ifEmpty { "empty" }})",
			)
		}
		val fightProblem = HideonleafItems.fightItemProblem(player.inventory.getItem(fightSlot))
		if (fightProblem != null) {
			return trigger("hotbar", "slot ${fightSlot + 1} $fightProblem", "hotbar slot ${fightSlot + 1} $fightProblem")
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
		val fraction = healthFraction(player)
		lowHealthTicks = if (fraction < LOW_HEALTH_FRACTION) lowHealthTicks + 1 else 0
		if (lowHealthTicks < LOW_HEALTH_TICKS) return null
		val percent = (fraction * 100.0).toInt()
		return trigger(
			"health", "health at $percent % for ${lowHealthTicks}t (action bar ${ActionBarStats.health}/${ActionBarStats.maxHealth}, vanilla ${player.health}/${player.maxHealth})",
			"health is low ($percent %)",
		)
	}

	/**
	 * Counts hits that are not from the Hideonleaf: a new damage event is the shulker's when its source entity is a
	 * shulker or bullet, a bullet was within [SHULKER_HIT_BULLET_RADIUS] in the last [SHULKER_HIT_GRACE_TICKS] ticks,
	 * or levitation just started (Hypixel and the sim send bullet hits as generic damage). Fall damage is the fall
	 * guard's business and is not counted.
	 */
	private fun damageProblem(player: LocalPlayer, tick: Long): String? {
		val center = player.boundingBox.center
		for (bullet in ShulkerTracerRenderer.bullets()) {
			if (!bullet.isRemoved && bullet.boundingBox.center.distanceTo(center) <= SHULKER_HIT_BULLET_RADIUS) {
				bulletNearTick = tick
				break
			}
		}
		val levitating = player.hasEffect(MobEffects.LEVITATION)
		if (levitating && !hadLevitation) levitationTick = tick
		hadLevitation = levitating

		val source = player.lastDamageSource
		if (source == null || source === lastDamage) return null
		lastDamage = source
		val direct = source.directEntity
		val cause = source.entity
		val fromShulker = direct is ShulkerBullet || direct is Shulker || cause is Shulker || cause is ShulkerBullet ||
			tick - bulletNearTick <= SHULKER_HIT_GRACE_TICKS || tick - levitationTick <= SHULKER_HIT_GRACE_TICKS
		val fall = source.`is`(DamageTypeTags.IS_FALL)
		val type = source.typeHolder().unwrapKey().map { it.identifier().path }.orElse("unknown")
		val now = System.currentTimeMillis()
		if (fromShulker || fall) {
			HideonleafDebug.log { "FAILSAFE damage $type ${if (fall) "(fall, not counted)" else "(from the Hideonleaf)"} health=${percentText(player)}" }
			return null
		}
		foreignHits.addLast(now)
		while (foreignHits.isNotEmpty() && now - foreignHits.first() > FOREIGN_HIT_WINDOW_MS) foreignHits.removeFirst()
		val who = (cause ?: direct)?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).path } ?: "no entity"
		HideonleafDebug.log { "FAILSAFE damage $type from $who not from the Hideonleaf (${foreignHits.size}/$FOREIGN_HITS_LIMIT in ${FOREIGN_HIT_WINDOW_MS / 1000} s) health=${percentText(player)}" }
		if (foreignHits.size < FOREIGN_HITS_LIMIT) return null
		foreignHits.clear()
		return trigger(
			"damage", "${FOREIGN_HITS_LIMIT} hits within ${FOREIGN_HIT_WINDOW_MS / 1000} s not from the Hideonleaf (last: $type from $who)",
			"taking damage from something other than the Hideonleaf ($type from $who)",
		)
	}

	/** Chat check: Hypixel's full-inventory notice. Shards are not inventory drops, so this only warns once per run. */
	fun onChat(text: String): String? {
		if (inventoryFullWarned || !text.contains(INVENTORY_FULL_TEXT, ignoreCase = true)) return null
		inventoryFullWarned = true
		record("inventory", "full-inventory message: $text", "warned")
		return "your inventory is full; item drops may be lost (the bot keeps running)"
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
		HideonleafDebug.log { "FAILSAFE $guard triggered ($action): $detail" }
		if (action == "stop") LOGGER.info("Hideonleaf failsafe {}: {}", guard, detail)
	}

	private fun itemId(player: LocalPlayer, slot: Int): String {
		val stack = player.inventory.getItem(slot)
		if (stack.isEmpty) return ""
		val id = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("").orEmpty()
		return id.ifEmpty { BuiltInRegistries.ITEM.getKey(stack.item).toString() }
	}

	private fun percentText(player: LocalPlayer): String = "${(healthFraction(player) * 100.0).toInt()}%"

	/** Guard list for the status command: name, whether it is new, whether it is currently armed. */
	fun statusLine(running: Boolean, hopping: Boolean, existing: List<String>): String {
		val armed = running && !hopping
		val ago = if (lastTriggerMs == 0L) "" else " (${(System.currentTimeMillis() - lastTriggerMs) / 1000} s ago)"
		return String.format(
			Locale.ROOT,
			"running=%s, guards: teleport>%.0f blocks without a bot AOTV click in %dt=%s, hotbar(aotv slot %d, slot 1 '%s')=%s, " +
				"health<%d%% for %dt=%s, foreign damage %dx in %d s=%s, inventory-full warning=%s, %s; " +
				"bot guards: %s; triggers=%d, last=%s%s",
			running, UNEXPECTED_TELEPORT_DISTANCE, BOT_TELEPORT_WINDOW_TICKS, onOff(armed && !lastX.isNaN()), aotvSlot + 1,
			fightSlotItem.ifEmpty { "empty" }, onOff(running), (LOW_HEALTH_FRACTION * 100).toInt(), LOW_HEALTH_TICKS, onOff(armed),
			FOREIGN_HITS_LIMIT, FOREIGN_HIT_WINDOW_MS / 1000, onOff(armed), if (inventoryFullWarned) "sent" else onOff(running),
			HideonleafTargets.spotStatus(System.currentTimeMillis()), existing.joinToString(", "), triggers, lastTrigger, ago,
		)
	}

	private fun onOff(on: Boolean): String = if (on) "on" else "off"

	private fun sqrt(value: Double): Double = kotlin.math.sqrt(value)

	/** One-tick position jump that counts as a teleport (terminal falling speed is about 3.9 blocks per tick). */
	private const val UNEXPECTED_TELEPORT_DISTANCE = 6.0
	/** A jump this many ticks after a bot AOTV click is the bot's own teleport (or its late server confirmation); bullet clicks do not count. */
	private const val BOT_TELEPORT_WINDOW_TICKS = 40L
	private const val HOTBAR_CHECK_INTERVAL_TICKS = 10
	private const val LOW_HEALTH_FRACTION = 0.35
	private const val LOW_HEALTH_TICKS = 10
	private const val FOREIGN_HITS_LIMIT = 3
	private const val FOREIGN_HIT_WINDOW_MS = 10_000L
	private const val SHULKER_HIT_BULLET_RADIUS = 5.0
	private const val SHULKER_HIT_GRACE_TICKS = 8L
	private const val INVENTORY_FULL_TEXT = "inventory is full"
}
