package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.ServerTickTracker
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.ItemStack
import java.util.Locale

/** What the client knows about the player's body and warp item right now, for `/xclipsen dev path` ([PathMeasure]). */
internal object PathStatus {
	/** `key=value, key=value` as [de.xclipsen.ircbridge.DevStatusFormatter] shows it. */
	fun line(client: Minecraft, player: LocalPlayer): String {
		val body = WalkPhysics.read(player)
		val boost = jumpBoost(player)
		val block = player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block
		val sidebar = LocationTracker.sidebarLines(client)
		val zone = sidebar.firstNotNullOfOrNull(LocationTracker::zoneFromSidebarLine)
		val mana = AotvMana.currentMana()
		return listOf(
			"speed" to Math.round(speedStat(player)),
			"speedAttribute" to number(player.getAttributeValue(Attributes.MOVEMENT_SPEED), 4),
			"sprint" to onOff(player.isSprinting),
			"sneak" to onOff(player.isShiftKeyDown),
			"ground" to onOff(player.onGround()),
			"step" to number(body.stepHeight, 2),
			"gravity" to number(body.gravity, 4),
			"jump" to number(body.jumpStrength, 3),
			"jumpBoost" to boost,
			"jumpHeight" to number(WalkPhysics.jumpApex(body.jumpStrength + JUMP_BOOST_PER_LEVEL * boost, body.gravity), 2),
			"safeFall" to number(body.safeFallDistance, 1),
			"fallDamage" to number(body.fallDamageMultiplier, 2),
			"featherFalling" to featherFalling(player),
			"sneakSpeed" to number(player.getAttributeValue(Attributes.SNEAKING_SPEED), 2),
			"otherAttributes" to otherAttributes(player),
			"block" to BuiltInRegistries.BLOCK.getKey(block).path,
			"friction" to number(block.friction.toDouble(), 3),
			"blockSpeed" to number(block.speedFactor.toDouble(), 2),
			"blockJump" to number(block.jumpFactor.toDouble(), 2),
			"effects" to effects(player),
			"aotv" to aotv(player),
			"mana" to if (mana >= 0) "$mana/${AotvMana.maxMana}" else "?",
			// Hypixel puts a fixed 1 ms into the player list, which is no ping.
			"ping" to (player.connection.getPlayerInfo(player.uuid)?.latency?.takeIf { it > 1 }?.let { "${it}ms" } ?: "?"),
			"tps" to (ServerTickTracker.tps()?.let { number(it, 1) } ?: "?"),
			"island" to LocationTracker.currentIsland,
			"area" to LocationTracker.currentArea.ifEmpty { "?" },
			"zone" to (zone ?: "?"),
			"cold" to (sidebar.firstNotNullOfOrNull(LocationTracker::coldFromSidebarLine) ?: "-"),
			"warp" to PathValues.warpAllowed(LocationTracker.isOnHypixelSkyBlock, LocationTracker.currentIsland, zone),
		).joinToString(", ") { (key, value) -> "$key=$value" }
	}

	private fun number(value: Double, decimals: Int): String = TraceFormat.fixed(StringBuilder(), value, decimals).toString()

	private fun onOff(value: Boolean): String = if (value) "on" else "off"

	/** SkyBlock Speed of the player: Hypixel sends it as a thousandth in the attribute, vanilla adds the sprint bonus. */
	fun speedStat(player: LocalPlayer): Double {
		val sprint = player.getAttribute(Attributes.MOVEMENT_SPEED)?.getModifier(SPRINTING)?.amount() ?: 0.0
		return PathValues.speedStat(player.getAttributeValue(Attributes.MOVEMENT_SPEED), sprint)
	}

	/** Jump Boost level, 0 without the effect (no attribute contains it). */
	fun jumpBoost(player: LocalPlayer): Int = player.getEffect(MobEffects.JUMP_BOOST)?.let { it.amplifier + 1 } ?: 0

	private fun effects(player: LocalPlayer): String = MOVEMENT_EFFECTS.mapNotNull { (name, effect) ->
		player.getEffect(effect)?.let { "$name ${it.amplifier + 1}${if (it.isInfiniteDuration) "" else " (${it.duration / 20}s)"}" }
	}.joinToString(" + ").ifEmpty { "none" }

	/** The other attributes that change how a body moves, only those off their default. */
	private fun otherAttributes(player: LocalPlayer): String = OTHER_ATTRIBUTES.mapNotNull { attribute ->
		val value = player.getAttribute(attribute)?.value ?: return@mapNotNull null
		if (value == attribute.value().defaultValue) null else "${attribute.registeredName.substringAfter(':')} ${number(value, 3)}"
	}.joinToString(" + ").ifEmpty { "none" }

	/** Feather Falling of the boots from the item data: whether an attribute shows it is what the status is for. */
	private fun featherFalling(player: LocalPlayer): String =
		player.getItemBySlot(EquipmentSlot.FEET).get(DataComponents.CUSTOM_DATA)?.copyTag()
			?.getCompoundOrEmpty("enchantments")?.getIntOr("feather_falling", 0)?.toString() ?: "?"

	private fun aotv(player: LocalPlayer): String {
		val found = AotvItems.findAotv(player) ?: return "none"
		val stack = player.inventory.getItem(found.slot)
		val (etherCost, instantCost) = AotvItems.loreManaCosts(stack)
		val ether = if (found.etherwarp) "etherwarp ${found.etherwarpRange.toInt()} blocks for ${etherCost ?: "?"} mana" else "no etherwarp"
		return "${itemId(stack)} in slot ${found.slot + 1} with ${found.tuned} tuners + $ether + " +
			"instant ${found.transmissionRange.toInt()} blocks for ${instantCost ?: "?"} mana"
	}

	/** SkyBlock id, else the item id, in lower case; `none` for an empty hand. */
	fun itemId(stack: ItemStack): String {
		if (stack.isEmpty) return "none"
		val skyBlock = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("").orEmpty()
		return skyBlock.filter { it.isLetterOrDigit() || it in "_:-" }.take(48).ifEmpty { BuiltInRegistries.ITEM.getKey(stack.item).path }.lowercase(Locale.ROOT)
	}

	private val SPRINTING = Identifier.withDefaultNamespace("sprinting")
	private val MOVEMENT_EFFECTS = listOf(
		"Speed" to MobEffects.SPEED, "Slowness" to MobEffects.SLOWNESS, "Jump Boost" to MobEffects.JUMP_BOOST,
		"Slow Falling" to MobEffects.SLOW_FALLING, "Levitation" to MobEffects.LEVITATION, "Dolphin's Grace" to MobEffects.DOLPHINS_GRACE,
		"Weaving" to MobEffects.WEAVING,
	)
	private val OTHER_ATTRIBUTES = listOf(
		Attributes.MOVEMENT_EFFICIENCY, Attributes.WATER_MOVEMENT_EFFICIENCY, Attributes.FRICTION_MODIFIER, Attributes.AIR_DRAG_MODIFIER,
		Attributes.BOUNCINESS, Attributes.SCALE, Attributes.KNOCKBACK_RESISTANCE,
	)
	private const val JUMP_BOOST_PER_LEVEL = 0.1
}

/** The parts of [PathStatus] that are only arithmetic and names (unit-tested). */
internal object PathValues {
	fun speedStat(attribute: Double, sprintBonus: Double): Double = attribute / (1.0 + sprintBonus) * 1000.0

	/** Whether AOTV warps work here, as far as anyone wrote it down; only a click tells for sure. */
	fun warpAllowed(onSkyBlock: Boolean, island: IslandType, zone: String?): String = when {
		!onSkyBlock -> "?"
		island == IslandType.MINESHAFT -> "no (Glacite Mineshaft)"
		zone != null && zone.contains("Jungle Temple", ignoreCase = true) -> "no (Jungle Temple)"
		else -> "no ban known"
	}
}

/**
 * The second look of `/xclipsen dev path status`: the chat has to close before the player can sneak, so the step height
 * while sneaking (Autostep has a mode for it) is read [LOOK_TICKS] into the next sneak within [WAIT_TICKS]. Pure.
 */
internal class SneakLook {
	private var until = NEVER
	private var standing = Double.NaN
	private var sneakTicks = 0
	private var step = 0.0
	private var changedAfter = -1

	val waiting: Boolean
		get() = until != NEVER

	/** [standingStep]: the step height now, null when the player already sneaks. */
	fun arm(tick: Long, standingStep: Double?) {
		until = tick + WAIT_TICKS
		standing = standingStep ?: Double.NaN
		sneakTicks = 0
	}

	fun cancel() {
		until = NEVER
	}

	/** Every tick while [waiting]: the finished look, else null. */
	fun tick(tick: Long, sneaking: Boolean, stepHeight: Double): String? {
		if (!waiting) return null
		if (!sneaking) {
			sneakTicks = 0
			if (tick > until) cancel()
			return null
		}
		if (sneakTicks++ == 0) {
			step = stepHeight
			changedAfter = -1
		} else if (stepHeight != step) {
			step = stepHeight
			changedAfter = sneakTicks - 1
		}
		if (sneakTicks < LOOK_TICKS) return null
		cancel()
		return String.format(
			Locale.ROOT, "step=%.2f, standing=%s, changedAfter=%s", step,
			if (standing.isNaN()) "?" else String.format(Locale.ROOT, "%.2f", standing), if (changedAfter < 0) "-" else "${changedAfter}t",
		)
	}

	companion object {
		const val WAIT_TICKS = 600
		const val LOOK_TICKS = 20
		private const val NEVER = Long.MIN_VALUE
	}
}
