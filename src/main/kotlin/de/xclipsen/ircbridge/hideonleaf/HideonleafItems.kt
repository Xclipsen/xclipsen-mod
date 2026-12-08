package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AotvItems
import net.minecraft.ChatFormatting
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.CrossbowItem
import net.minecraft.world.item.ItemStack

/** Aspect of the Void detection in the hotbar and action-bar mana parsing. */
internal object HideonleafItems {
	class Aotv(val slot: Int, val etherwarp: Boolean, val tuned: Int, val etherwarpManaCost: Int, val transmissionManaCost: Int) {
		val etherwarpRange: Double
			get() = AotvItems.ETHERWARP_BASE_RANGE + tuned
		val transmissionRange: Double
			get() = TRANSMISSION_BASE_RANGE + tuned
	}

	var mana = -1
		private set
	var maxMana = -1
		private set
	private var manaAtMs = 0L

	/** Mana from the last action bar, or -1 when unknown or older than a few seconds. */
	fun currentMana(): Int = if (mana >= 0 && System.currentTimeMillis() - manaAtMs <= MANA_STALE_MS) mana else -1

	var health = -1
		private set
	var maxHealth = -1
		private set
	private var healthAtMs = 0L

	/** Health / maximum from the last action bar (absorption can exceed 1), or -1 when unknown or stale. */
	fun healthFraction(): Double =
		if (health >= 0 && maxHealth > 0 && System.currentTimeMillis() - healthAtMs <= MANA_STALE_MS) health.toDouble() / maxHealth else -1.0

	fun onActionBar(message: Component) {
		HEALTH_PATTERN.find(message.string)?.let { found ->
			val value = found.groupValues[1].replace(",", "").toIntOrNull()
			val max = found.groupValues[2].replace(",", "").toIntOrNull()
			if (value != null && max != null) {
				health = value
				maxHealth = max
				healthAtMs = System.currentTimeMillis()
			}
		}
		val match = MANA_PATTERN.find(message.string) ?: return
		val value = match.groupValues[1].replace(",", "").toIntOrNull() ?: return
		mana = value
		maxMana = match.groupValues[2].replace(",", "").toIntOrNull() ?: -1
		manaAtMs = System.currentTimeMillis()
		observeRegen(value, manaAtMs)
		observeCost(value)
	}

	// Regeneration, learned from rising action-bar mana (the bar repeats values between regen pulses: only changes count).
	private var regenPerTick = -1.0
	private var regenLastMana = -1
	private var regenLastMs = 0L

	/** Mana regenerated per client tick: learned from the action bar, else Hypixel's base 2 % of the maximum per second. */
	fun manaRegenPerTick(): Double = when {
		regenPerTick > 0.0 -> regenPerTick
		maxMana > 0 -> maxMana * DEFAULT_REGEN_FRACTION_PER_SECOND / 20.0
		else -> 1.0
	}

	private fun observeRegen(value: Int, now: Long) {
		if (value == regenLastMana) return
		val elapsed = now - regenLastMs
		// A capped value (full mana) or a drop (a teleport) says nothing about the regen rate.
		if (regenLastMana >= 0 && value > regenLastMana && (maxMana <= 0 || value < maxMana) && elapsed in REGEN_MIN_SAMPLE_MS..REGEN_MAX_SAMPLE_MS) {
			val sample = ((value - regenLastMana) * 50.0 / elapsed).coerceIn(REGEN_MIN_PER_TICK, REGEN_MAX_PER_TICK)
			regenPerTick = if (regenPerTick < 0.0) sample else regenPerTick + (sample - regenPerTick) * REGEN_SMOOTHING
		}
		regenLastMana = value
		regenLastMs = now
	}

	// Real costs, learned from the mana drop after confirmed teleports (lore may show unreduced costs).
	private val etherwarpObservations = ArrayDeque<Int>()
	private val transmissionObservations = ArrayDeque<Int>()
	private var pendingEtherwarp = false
	private var pendingManaBefore = -1
	private var pendingSinceMs = 0L

	/** Call right after a teleport click with the mana shown before it; the next action-bar drop is learned. */
	fun beginCostObservation(etherwarp: Boolean) {
		pendingManaBefore = currentMana()
		pendingEtherwarp = etherwarp
		pendingSinceMs = System.currentTimeMillis()
	}

	private fun observeCost(value: Int) {
		if (pendingManaBefore < 0) return
		if (System.currentTimeMillis() - pendingSinceMs > COST_OBSERVATION_WINDOW_MS) {
			pendingManaBefore = -1
			return
		}
		if (value >= pendingManaBefore) return
		val drop = pendingManaBefore - value
		pendingManaBefore = -1
		if (drop !in MIN_OBSERVED_COST..MAX_OBSERVED_COST) return
		val observations = if (pendingEtherwarp) etherwarpObservations else transmissionObservations
		observations.addLast(drop)
		while (observations.size > MAX_OBSERVATIONS) observations.removeFirst()
	}

	/**
	 * The (upper) median of the recent drops, capped at the maximum mana. Not the largest: two clicks within one
	 * action-bar update learn a double cost, and a cost above the maximum would make the mana wait never end. A regen
	 * pulse between click and action bar only makes a single drop look smaller, which the median absorbs as well.
	 */
	private fun learnedCost(etherwarp: Boolean): Int? {
		val observations = if (etherwarp) etherwarpObservations else transmissionObservations
		if (observations.isEmpty()) return null
		val median = observations.sorted()[observations.size / 2]
		return if (maxMana > 0) median.coerceAtMost(maxMana) else median
	}

	/** Whether [stack] is an Aspect of the Void / End (its use click teleports). */
	fun isAotv(stack: ItemStack): Boolean = AotvItems.isAotv(stack)

	/**
	 * Why [stack] cannot return bullets from the fight slot, or null when it can. Bullets are returned with left clicks,
	 * so anything goes (an empty hand too) except the AOTV, a bow (a shortbow shoots on a left click) and an item with a
	 * left-click ability (every click would fire it). Right-click abilities no longer matter.
	 */
	fun fightItemProblem(stack: ItemStack): String? {
		val item = stack.item
		return when {
			isAotv(stack) -> "holds the Aspect of the Void (the bot never clicks bullets with it)"
			item is BowItem || item is CrossbowItem -> "holds a bow (a left click may shoot it)"
			hasLeftClickAbility(stack) -> "holds an item with a left-click ability (every bullet click would fire it)"
			else -> null
		}
	}

	/** SkyBlock ability lore ("Ability: ... LEFT CLICK"), or a shortbow ("Shortbow: Instantly shoots!"). */
	private fun hasLeftClickAbility(stack: ItemStack): Boolean {
		val lines = stack.get(DataComponents.LORE)?.lines() ?: return false
		return lines.any {
			val text = ChatFormatting.stripFormatting(it.string).orEmpty()
			text.contains(LEFT_CLICK_ABILITY) || text.startsWith(SHORTBOW)
		}
	}

	/** The hotbar AOTV, preferring one with Etherwarp merged. */
	fun findAotv(player: LocalPlayer): Aotv? {
		var best: Aotv? = null
		for (slot in 0 until 9) {
			val stack = player.inventory.getItem(slot)
			if (!isAotv(stack)) continue
			val etherwarp = AotvItems.hasEtherwarp(stack)
			val tuned = AotvItems.tunedTransmission(stack)
			val costs = loreManaCosts(stack)
			val candidate = Aotv(
				slot,
				etherwarp,
				tuned,
				learnedCost(true) ?: costs[0] ?: DEFAULT_ETHERWARP_MANA,
				learnedCost(false) ?: costs[1] ?: DEFAULT_TRANSMISSION_MANA,
			)
			if (best == null || (candidate.etherwarp && !best.etherwarp)) best = candidate
		}
		return best
	}

	/** [etherwarp cost, instant transmission cost] from "Mana Cost: N" lines below each ability header. */
	private fun loreManaCosts(stack: ItemStack): Array<Int?> {
		val costs = arrayOfNulls<Int>(2)
		val lines = stack.get(DataComponents.LORE)?.lines() ?: return costs
		var section = -1
		for (line in lines) {
			val text = line.string
			when {
				text.contains("Ether Transmission", ignoreCase = true) -> section = 0
				text.contains("Instant Transmission", ignoreCase = true) -> section = 1
			}
			val cost = MANA_COST_PATTERN.find(text)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: continue
			if (section >= 0 && costs[section] == null) costs[section] = cost
		}
		return costs
	}

	private val MANA_PATTERN = Regex("([\\d,]+)/([\\d,]+)✎")
	private val HEALTH_PATTERN = Regex("([\\d,]+)/([\\d,]+)❤")
	private val MANA_COST_PATTERN = Regex("Mana Cost: ([\\d,]+)")
	private const val LEFT_CLICK_ABILITY = "LEFT CLICK"
	private const val SHORTBOW = "Shortbow:"
	private const val MANA_STALE_MS = 4_000L
	private const val TRANSMISSION_BASE_RANGE = 8.0
	// Measured on Hypixel with mana-cost reductions; lore or learned drops take precedence.
	private const val DEFAULT_ETHERWARP_MANA = 81
	private const val DEFAULT_TRANSMISSION_MANA = 21
	private const val COST_OBSERVATION_WINDOW_MS = 1_500L
	private const val MIN_OBSERVED_COST = 5
	private const val MAX_OBSERVED_COST = 400
	private const val MAX_OBSERVATIONS = 5
	private const val DEFAULT_REGEN_FRACTION_PER_SECOND = 0.02
	private const val REGEN_MIN_SAMPLE_MS = 300L
	private const val REGEN_MAX_SAMPLE_MS = 3_000L
	private const val REGEN_MIN_PER_TICK = 0.05
	private const val REGEN_MAX_PER_TICK = 50.0
	private const val REGEN_SMOOTHING = 0.3
}
