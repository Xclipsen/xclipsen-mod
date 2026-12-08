package de.xclipsen.ircbridge.automation

import net.minecraft.network.chat.Component

/**
 * Health and mana from the SkyBlock action bar, plus what the bots learn from it: the mana regeneration per tick and
 * the real teleport costs (the mana drop after a confirmed click; the lore may show unreduced costs). Client thread;
 * fed with every action-bar message whether or not a bot runs, so the values are fresh when one starts.
 */
internal object ActionBarStats {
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
	fun learnedCost(etherwarp: Boolean): Int? {
		val observations = if (etherwarp) etherwarpObservations else transmissionObservations
		if (observations.isEmpty()) return null
		val median = observations.sorted()[observations.size / 2]
		return if (maxMana > 0) median.coerceAtMost(maxMana) else median
	}

	private val MANA_PATTERN = Regex("([\\d,]+)/([\\d,]+)✎")
	private val HEALTH_PATTERN = Regex("([\\d,]+)/([\\d,]+)❤")
	private const val MANA_STALE_MS = 4_000L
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
