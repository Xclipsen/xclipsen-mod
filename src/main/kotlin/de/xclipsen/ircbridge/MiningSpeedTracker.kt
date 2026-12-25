package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component

/**
 * The player's current Mining Speed for mining-time estimates, from three sources in this order:
 * 1. measured: how long the player's own recent breaks took (minus ping), turned back into a speed. This includes
 *    everything that applies right now and no menu shows: Flowstate building up, Mining Speed Boost, Strong Arm,
 *    Professional, Precision Mining;
 * 2. the tab list's Stats widget when the player shows Mining Speed there (`/tab`);
 * 3. the player's own breaks earlier in this session, else the value last read from the SkyBlock Stats menu.
 * For the last two, Mining Speed Boost is added from its chat messages and the held tool's lore. Breaks too quick to
 * measure still show how high the speed is at least ([MeasuredMiningSpeed]).
 */
object MiningSpeedTracker {
	private var tabSpeed: Double? = null
	private var tabSpeedAtMs = 0L
	private var tick = 0L
	private var boostUntilMs = 0L
	private var boostMultiplier = 1.0
	private var tabSpeedBeforeBoost: Double? = null
	private val measured = MeasuredMiningSpeed()
	private var lastClientTick = -1L

	/** Mining Spread and the mining diagnostic both drive this; it runs once per client tick. */
	fun onTick(client: Minecraft) {
		val clientTick = HotbarSwapGuard.currentTick()
		if (clientTick == lastClientTick) return
		lastClientTick = clientTick
		if (++tick % TAB_SCAN_INTERVAL_TICKS != 0L) return
		val players = client.connection?.onlinePlayers ?: return
		for (entry in players) {
			val text = entry.tabListDisplayName?.string ?: continue
			val value = TAB_PATTERN.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: continue
			if (value in 1.0..MAX_SPEED) {
				tabSpeed = value
				tabSpeedAtMs = System.currentTimeMillis()
			}
			return
		}
	}

	/** "You used your Mining Speed Boost Pickaxe Ability!" starts the boost with the multiplier from the held tool. */
	fun onAbilityUsed(ability: String) {
		if (!ability.equals("Mining Speed Boost", ignoreCase = true)) return
		val lore = Minecraft.getInstance().player?.mainHandItem?.get(DataComponents.LORE)?.lines()?.joinToString(" ") { it.string }.orEmpty()
		val percent = BOOST_PERCENT.find(lore)?.groupValues?.get(1)?.toDoubleOrNull() ?: DEFAULT_BOOST_PERCENT
		val seconds = BOOST_SECONDS.find(lore)?.groupValues?.get(1)?.toLongOrNull() ?: DEFAULT_BOOST_SECONDS
		boostMultiplier = 1.0 + percent / 100.0
		boostUntilMs = System.currentTimeMillis() + seconds * 1000L
		tabSpeedBeforeBoost = tabSpeed?.takeIf { isTabFresh() }
	}

	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay || !message.string.contains(BOOST_EXPIRED)) return
		Minecraft.getInstance().execute { boostUntilMs = 0L }
	}

	/**
	 * Records one break of a block with [strength] that took [attackTicks] client ticks from the first hit to the
	 * server's update.
	 */
	fun onPlayerBreak(strength: Int, family: String?, attackTicks: Long, pingMs: Int) {
		// Without a ping the round trip cannot be taken out, and every sample would read too slow.
		if (pingMs <= 0) return
		// The round trip and, on average, half a client tick of phase come on top of the server's mining time.
		measured.add(System.currentTimeMillis(), strength, attackTicks - pingMs.toDouble() / MS_PER_TICK - TICK_PHASE, family, isBoosted())
	}

	/** The SkyBlock Stats menu shows another Mining Speed than before: what earlier breaks measured no longer applies. */
	fun onMenuSpeedChanged() = measured.forgetSession()

	private fun measuredSpeed(family: String?): Double? = measured.current(System.currentTimeMillis(), family, isBoosted())

	internal fun isBoosted(): Boolean = System.currentTimeMillis() < boostUntilMs

	/**
	 * Which source [effectiveSpeed] takes right now: `measured`, `tab`, `session`, `menu` or `none` (or `atLeast` when quick
	 * breaks show more than that source), plus `+boost` while boosted.
	 */
	fun speedSource(menuSpeed: Double?, family: String? = null): String {
		val estimate = if (measuredSpeed(family) == null) estimatedSpeed(menuSpeed) else null
		val source = when {
			measuredSpeed(family) != null -> "measured"
			(quickBound() ?: 0.0) > (estimate ?: 0.0) -> "atLeast"
			tabSpeed != null && isTabFresh() -> "tab"
			measured.session() != null -> "session"
			menuSpeed != null -> "menu"
			else -> "none"
		}
		return if (isBoosted()) "$source+boost" else source
	}

	/**
	 * The measured speed when there are enough fresh breaks; otherwise the live tab value when fresh, else what this
	 * session's breaks showed, else [menuSpeed], multiplied by an active Mining Speed Boost unless the tab value already
	 * jumped by most of the boost. Never less than what quick breaks just proved.
	 */
	fun effectiveSpeed(menuSpeed: Double?, family: String? = null): Double? {
		measuredSpeed(family)?.let { return it }
		val estimate = estimatedSpeed(menuSpeed)
		val bound = quickBound() ?: return estimate
		return maxOf(estimate ?: 0.0, bound)
	}

	private fun quickBound(): Double? = measured.atLeast(System.currentTimeMillis(), isBoosted())

	private fun estimatedSpeed(menuSpeed: Double?): Double? {
		val fromTab = tabSpeed?.takeIf { isTabFresh() }
		val base = fromTab ?: measured.session() ?: menuSpeed ?: return null
		if (System.currentTimeMillis() >= boostUntilMs) return base
		val before = tabSpeedBeforeBoost
		val tabAlreadyBoosted = fromTab != null && before != null && fromTab >= before * (1.0 + (boostMultiplier - 1.0) * TAB_BOOST_SHARE)
		return if (tabAlreadyBoosted) base else base * boostMultiplier
	}

	fun statusLine(menuSpeed: Double?): String =
		"speed=${effectiveSpeed(menuSpeed)?.toInt() ?: "unknown"}, measuredSpeed=${measuredSpeed(null)?.toInt() ?: "none"} (${measured.size} breaks), " +
			"sessionSpeed=${measured.session()?.toInt() ?: "none"}, atLeast=${quickBound()?.toInt() ?: "none"}, tabSpeed=${tabSpeed?.takeIf { isTabFresh() }?.toInt() ?: "none"}, " +
			"menuSpeed=${menuSpeed?.toInt() ?: "none"}, boost=${if (System.currentTimeMillis() < boostUntilMs) "x%.1f".format(boostMultiplier) else "off"}"

	fun reset() {
		tabSpeed = null
		measured.clear()
		boostUntilMs = 0L
		tabSpeedBeforeBoost = null
	}

	private fun isTabFresh(): Boolean = System.currentTimeMillis() - tabSpeedAtMs <= TAB_FRESH_MS

	// "Mining Speed: ⸕2,923" in the Stats widget; the icon is U+E015 now and U+2E15 in older text.
	private val TAB_PATTERN = Regex("""^\s*Mining Speed:\s*[⸕]?\s*([\d,]+(?:\.\d+)?)""")
	private val BOOST_PERCENT = Regex("""Grants \+(\d+)%\s*\S*\s*Mining Speed""")
	private val BOOST_SECONDS = Regex("""Mining Speed for\s+(\d+)s""")
	private const val BOOST_EXPIRED = "Your Mining Speed Boost has expired!"
	private const val DEFAULT_BOOST_PERCENT = 200.0
	private const val DEFAULT_BOOST_SECONDS = 15L
	/** The tab value counts as already boosted once it rose by at least this share of the boost. */
	private const val TAB_BOOST_SHARE = 0.5
	private const val TAB_SCAN_INTERVAL_TICKS = 20L
	private const val TAB_FRESH_MS = 10_000L
	private const val MAX_SPEED = 100_000.0
	private const val MS_PER_TICK = 50
	private const val TICK_PHASE = 0.5
}

/**
 * Mining Speed worked out from the player's own breaks: Hypixel breaks a block after round(30 × strength / speed) ticks,
 * at least four. The tab list understates the ping on Hypixel (it reads 1 ms), so a few ticks of lag stay in every
 * measured time: only breaks of at least [MIN_EXACT_TICKS] tell the speed back, quicker ones show what it is at least.
 * Pure, unit-tested.
 */
internal class MeasuredMiningSpeed {
	private class Sample(val atMs: Long, val speed: Double, val family: String?, val boosted: Boolean)

	private val exact = ArrayDeque<Sample>()
	private val quick = ArrayDeque<Sample>()
	private var sessionSpeed: Double? = null

	val size: Int get() = exact.size

	/** One break of a block with [strength] that took the server [serverTicks]; [boosted]: Mining Speed Boost was running. */
	fun add(atMs: Long, strength: Int, serverTicks: Double, family: String?, boosted: Boolean) {
		if (serverTicks > MAX_TICKS) return
		val speed = 30.0 * strength / serverTicks.coerceAtLeast(SOFT_CAP_TICKS)
		if (speed !in 1.0..MAX_SPEED) return
		val samples = if (serverTicks >= MIN_EXACT_TICKS) exact else quick
		samples.addLast(Sample(atMs, speed, family, boosted))
		while (samples.size > SAMPLES) samples.removeFirst()
		if (boosted) return
		if (samples === exact) {
			median(exact.filter { !it.boosted })?.let { sessionSpeed = it }
		} else {
			// Quick breaks that prove more than the session's value: it is from a slower tool or from before an upgrade.
			val least = median(quick.filter { !it.boosted && atMs - it.atMs <= FRESH_MS }) ?: return
			if (least > (sessionSpeed ?: return)) forgetSession()
		}
	}

	/** Drops what the slow breaks showed; the quick ones stay as the least the speed can be. */
	fun forgetSession() {
		exact.clear()
		sessionSpeed = null
	}

	/**
	 * The median of the breaks of the last seconds made with the same Mining Speed Boost state, preferring the same ore
	 * [family] (Strong Arm and Professional only apply to some ores); null without enough of them.
	 */
	fun current(nowMs: Long, family: String?, boosted: Boolean): Double? {
		val fresh = exact.filter { nowMs - it.atMs <= FRESH_MS && it.boosted == boosted }
		return median(fresh.filter { it.family == family }) ?: median(fresh)
	}

	/** What the last measured breaks without a boost showed, however long ago in this session; null before enough of them. */
	fun session(): Double? = sessionSpeed

	/** What the quick breaks of the last seconds show the speed is at least; null without enough of them. */
	fun atLeast(nowMs: Long, boosted: Boolean): Double? =
		median(quick.filter { nowMs - it.atMs <= FRESH_MS && it.boosted == boosted })

	fun clear() {
		exact.clear()
		quick.clear()
		sessionSpeed = null
	}

	private fun median(samples: List<Sample>): Double? =
		if (samples.size < MIN_SAMPLES) null else samples.map { it.speed }.sorted()[samples.size / 2]

	companion object {
		private const val SOFT_CAP_TICKS = 4.0
		/** A few ticks of unknown lag shift a break this long by less than a third. */
		const val MIN_EXACT_TICKS = 10.0
		private const val MAX_TICKS = 200.0
		private const val MAX_SPEED = 100_000.0
		private const val SAMPLES = 7
		private const val MIN_SAMPLES = 3
		/** Flowstate fades after a pause, so only breaks from the last few seconds describe the current speed. */
		const val FRESH_MS = 8_000L
	}
}
