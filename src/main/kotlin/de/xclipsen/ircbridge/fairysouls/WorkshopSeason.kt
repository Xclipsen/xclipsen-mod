package de.xclipsen.ircbridge.fairysouls

import java.time.Instant
import java.time.Month
import java.time.ZoneId

/** When Jerry's Workshop is open: in the SkyBlock month Late Winter, and all of December. Pure. */
internal object WorkshopSeason {
	fun isOpen(now: Long): Boolean =
		Math.floorMod(now - EPOCH_MS, YEAR_MS) >= LATE_WINTER_MS || Instant.ofEpochMilli(now).atZone(HYPIXEL).month == Month.DECEMBER

	/** Day 1 of year 1. A month has 31 days of 20 minutes, a year 12 months; Late Winter is the last one. */
	private const val EPOCH_MS = 1_559_829_300_000L
	private const val MONTH_MS = 31L * 20 * 60_000
	private const val YEAR_MS = 12 * MONTH_MS
	private const val LATE_WINTER_MS = 11 * MONTH_MS
	private val HYPIXEL = ZoneId.of("America/New_York")
}
