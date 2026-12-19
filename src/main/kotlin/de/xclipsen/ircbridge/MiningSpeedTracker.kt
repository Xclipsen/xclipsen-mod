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
 * 3. the value last read from the SkyBlock Stats menu.
 * For the last two, Mining Speed Boost is added from its chat messages and the held tool's lore.
 */
object MiningSpeedTracker {
	private var tabSpeed: Double? = null
	private var tabSpeedAtMs = 0L
	private var tick = 0L
	private var boostUntilMs = 0L
	private var boostMultiplier = 1.0
	private var tabSpeedBeforeBoost: Double? = null
	/** One measured break: when, the speed it implies, the ore family, and whether Mining Speed Boost was running. */
	private class Sample(val atMs: Long, val speed: Double, val family: String?, val boosted: Boolean)

	private val measured = ArrayDeque<Sample>()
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
	 * server's update. Hypixel breaks after round(30 × strength / speed) ticks (at least four), so a break slower than the
	 * soft cap tells the speed back; faster breaks only bound it and are skipped.
	 */
	fun onPlayerBreak(strength: Int, family: String?, attackTicks: Long, pingMs: Int) {
		// Without a ping the round trip cannot be taken out, and every sample would read too slow.
		if (pingMs <= 0) return
		// The round trip and, on average, half a client tick of phase come on top of the server's mining time.
		val serverTicks = attackTicks - pingMs.toDouble() / MS_PER_TICK - TICK_PHASE
		if (serverTicks <= MIN_INFORMATIVE_TICKS || serverTicks > MAX_INFORMATIVE_TICKS) return
		val speed = 30.0 * strength / serverTicks
		if (speed !in 1.0..MAX_SPEED) return
		measured.addLast(Sample(System.currentTimeMillis(), speed, family, isBoosted()))
		while (measured.size > MEASURED_SAMPLES) measured.removeFirst()
	}

	/** The median of the recent measured breaks, or null without enough fresh ones. */
	/**
	 * The median of recent breaks made with the same Mining Speed Boost state as now, preferring the same ore family
	 * (Strong Arm and Professional only apply to some ores); null without enough of them.
	 */
	private fun measuredSpeed(family: String?): Double? {
		val now = System.currentTimeMillis()
		val boosted = isBoosted()
		val fresh = measured.filter { now - it.atMs <= MEASURED_FRESH_MS && it.boosted == boosted }
		val sameFamily = fresh.filter { it.family == family }
		val chosen = (if (sameFamily.size >= MIN_MEASURED_SAMPLES) sameFamily else fresh).map { it.speed }.sorted()
		return if (chosen.size >= MIN_MEASURED_SAMPLES) chosen[chosen.size / 2] else null
	}

	internal fun isBoosted(): Boolean = System.currentTimeMillis() < boostUntilMs

	/** Which source [effectiveSpeed] takes right now: `measured`, `tab`, `menu` or `none`, plus `+boost` while boosted. */
	fun speedSource(menuSpeed: Double?, family: String? = null): String {
		val source = when {
			measuredSpeed(family) != null -> "measured"
			tabSpeed != null && isTabFresh() -> "tab"
			menuSpeed != null -> "menu"
			else -> "none"
		}
		return if (isBoosted()) "$source+boost" else source
	}

	/**
	 * The measured speed when there are enough fresh breaks; otherwise the live tab value when fresh, else [menuSpeed],
	 * multiplied by an active Mining Speed Boost unless the tab value already jumped by most of the boost.
	 */
	fun effectiveSpeed(menuSpeed: Double?, family: String? = null): Double? {
		measuredSpeed(family)?.let { return it }
		val fromTab = tabSpeed?.takeIf { isTabFresh() }
		val base = fromTab ?: menuSpeed ?: return null
		if (System.currentTimeMillis() >= boostUntilMs) return base
		val before = tabSpeedBeforeBoost
		val tabAlreadyBoosted = fromTab != null && before != null && fromTab >= before * (1.0 + (boostMultiplier - 1.0) * TAB_BOOST_SHARE)
		return if (tabAlreadyBoosted) base else base * boostMultiplier
	}

	fun statusLine(menuSpeed: Double?): String =
		"speed=${effectiveSpeed(menuSpeed)?.toInt() ?: "unknown"}, measuredSpeed=${measuredSpeed(null)?.toInt() ?: "none"} (${measured.size} breaks), tabSpeed=${tabSpeed?.takeIf { isTabFresh() }?.toInt() ?: "none"}, " +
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
	/** Four ticks is the soft cap: such breaks only show the speed is at least that high. */
	private const val MIN_INFORMATIVE_TICKS = 4.5
	private const val MAX_INFORMATIVE_TICKS = 200.0
	private const val MEASURED_SAMPLES = 7
	private const val MIN_MEASURED_SAMPLES = 3
	/** Flowstate fades after a pause, so only breaks from the last few seconds describe the current speed. */
	private const val MEASURED_FRESH_MS = 8_000L
}
