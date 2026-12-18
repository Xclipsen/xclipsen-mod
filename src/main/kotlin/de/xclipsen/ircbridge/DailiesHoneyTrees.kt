package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.scores.DisplaySlot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Plans Honey Tree lathering for Starlyn contests. A critter needs the Pot of Honeycomb's attract time (15 minutes
 * with a Jumbo pot, 12 with the Beekeeper buff) before it arrives, and its points only count while the contest runs,
 * so lathering is worth it only while the contest has more time left than that and the goal bracket is not reached.
 * Contest, bracket and points come from the sidebar ("Miria's Contest 12m25s", "UNCOMMON with 907",
 * "Rare requires +93", from 1,000 points on abbreviated as "EPIC with 3.8k"); trees and their countdowns come from
 * the "Tree Protection Order" holograms.
 * Trips are bundled: a tree still waiting for an older critter holds the others back, so all critters arrive
 * together; trees lathered a moment ago on the same trip do not.
 * Honeyhives are tracked the same way per hive and location ("Honeyhive" with "Refill in: 48m 34s" below).
 * Contests run every SkyBlock day for 20 minutes, back to back, so once one was seen every later end is known and
 * [nextTrip] can tell when the bundled trip is due and which contest its critters count for.
 */
object DailiesHoneyTrees {
	enum class Bracket(val label: String, val color: ChatFormatting) {
		NONE("No bracket", ChatFormatting.GRAY),
		COMMON("Common", ChatFormatting.WHITE),
		UNCOMMON("Uncommon", ChatFormatting.GREEN),
		RARE("Rare", ChatFormatting.BLUE),
		EPIC("Epic", ChatFormatting.DARK_PURPLE),
		LEGENDARY("Legendary", ChatFormatting.GOLD),
		;

		companion object {
			val goals: List<Bracket> = entries.filter { it != NONE }

			/** Hidden brackets above Legendary count as Legendary, which already meets every goal. */
			fun parse(value: String): Bracket =
				entries.firstOrNull { it.name == value.uppercase(Locale.ROOT) } ?: if (value.isBlank()) NONE else LEGENDARY
		}
	}

	enum class Advice { NO_CONTEST, GOAL_REACHED, LATHER_NOW, WAITING, TOO_LATE }

	/** [seen] is false for a contest only estimated from the schedule, whose bracket was never read from the sidebar. */
	data class Contest(val host: String, val endsAt: Long, val bracket: Bracket, val points: Int, val nextBracket: String, val nextNeed: Int, val seen: Boolean = true)

	/**
	 * When every critter has arrived, the contest the kills count for, whether the trip waits for the next contest
	 * because this one reached the goal, and whether it waits for a contest to start.
	 */
	data class Trip(val at: Long, val contestEndsAt: Long?, val waitsForNextContest: Boolean, val waitsForStart: Boolean)

	/**
	 * A tree or hive hologram; [readyAt] is when its critter arrives or the hive has refilled, now or earlier when free.
	 * [freeReads] counts the reads in a row that showed the title without a countdown; [latheredAt] is when its running
	 * countdown replaced a free title, 0 when that was not watched.
	 */
	private data class Spot(val x: Int, val y: Int, val z: Int, var readyAt: Long, var seenAt: Long, var freeReads: Int = 0, var latheredAt: Long = 0L, var freeSince: Long = 0L)

	/** Position of a hologram armor stand. */
	internal data class Hologram(val x: Double, val y: Double, val z: Double)

	/** Time left at arrival so the critter can still be found and killed before the contest ends. */
	private const val KILL_MARGIN_MS = 60_000L
	/**
	 * Critters arriving this close together still make one trip: a tree lathered this much earlier on the same trip
	 * does not hold back the trees that are still free. Longer than the lathering window of a contest with a 12m pot
	 * (about 6.5 minutes), so the deadline, not this spread, ends a trip.
	 */
	private const val TRIP_SPREAD_MS = 8L * 60_000L
	/**
	 * A countdown must be missing for this many reads in a row before its title counts as free, so a countdown hologram
	 * that loads a read after its title neither frees a waiting tree nor passes for a fresh lather.
	 */
	private const val FREE_CONFIRM_READS = 2
	/** A contest whose start was watched shows nearly a full contest; less is a late or lagging read. */
	private const val MIN_WATCHED_START_MS = 10L * 60_000L
	/**
	 * A free tree counts as one still to lather on a running trip while it is in range or was during the last few
	 * minutes (the walk or warp to the next tree), or while its last critter arrived within [ROTATION_MS]; a tree passed
	 * free long ago and never lathered does not.
	 */
	private const val NEARBY_MS = 3L * 60_000L
	private const val ROTATION_MS = 60L * 60_000L
	/** The attract time is learned only from a countdown that appears this close to the "You lathered" message. */
	private const val LATHER_MESSAGE_WINDOW_MS = 5_000L
	/** A lathered tree is within the player's reach; protected trees stand dozens of blocks apart. */
	private const val LATHER_REACH = 16.0
	private const val SCAN_RADIUS = 96.0
	private const val CONTEST_STALE_MS = 5_000L
	/** Honey Trees grow on Torrhus Canyon, so their critters count for Miria's contest. */
	private const val HONEY_HOST = "Miria"
	/** One SkyBlock day: a new contest starts every 20 minutes. */
	private const val CONTEST_PERIOD_MS = 20L * 60_000L
	/** The next contest starts about half a minute after the last one ended, until the real pause was watched. */
	private const val DEFAULT_CONTEST_LENGTH_MS = CONTEST_PERIOD_MS - 30_000L
	/** Sidebar reads closer than this count as watching the contest change without a break. */
	private const val READ_GAP_MS = 3_000L
	/** A countdown that appears within this time after the spot was seen free started right then. */
	private const val START_WINDOW_MS = 3_000L
	private const val SPOT_STALE_MS = 2L * 60L * 60_000L
	private const val MAX_SPOTS = 48
	private const val COUNTDOWN_MATCH_DISTANCE = 1.5
	private const val TREE_TITLE = "Tree Protection Order"
	private const val TREE_COUNTDOWN = "Critter in:"
	private const val HIVE_TITLE = "Honeyhive"
	private const val HIVE_COUNTDOWN = "Refill in:"

	private val contestPattern = Regex("""^(Agatha|Miria)'s Contest (?:(\d{1,2})m)?\s?(\d{1,2})s$""")
	private val bracketPattern = Regex("""^([A-Z]{4,12}) with ([\d,.]{1,9}[kKmM]?)$""")
	private val nextPattern = Regex("""^([A-Za-z]{4,12}) requires \+([\d,.]{1,9}[kKmM]?)$""")

	/** Last sidebar reading of Miria's contest; kept until it ends, also on other islands and across world changes. */
	private var contest: Contest? = null
	private var contestSeenAt = 0L
	/** Contest end modulo [CONTEST_PERIOD_MS] from the sidebar; the schedule is the same on every server. */
	private var contestPhaseMs: Long? = null
	private var phaseFromHoneyHost = false
	/** How long a contest runs; the rest of the period is the pause before the next one starts. */
	private var contestLengthMs = DEFAULT_CONTEST_LENGTH_MS
	private var lastSidebarReadAt = 0L
	/** Contest host of the last sidebar read, null when it showed no contest. */
	private var lastSidebarHost: String? = null
	private val trees = LinkedHashMap<String, Spot>()
	private val hives = LinkedHashMap<String, Spot>()
	/**
	 * Titles seen for the first time, kept apart until a countdown or a second free read shows their state, so a
	 * countdown that loads a read after its title never makes a waiting tree count as free.
	 */
	private val newTrees = HashMap<String, Spot>()
	private val newHives = HashMap<String, Spot>()

	/** Countdown of a tree seen free a moment before, i.e. the pot's attract time; consumed by [takeLearnedAttractMs]. */
	private var learnedAttractMs: Long? = null
	/** Last "You lathered the Helix Tree with Honeycomb!" chat message. */
	private var latherMessageAt = 0L
	/** Tree whose countdown just replaced its free title, with that countdown, until the lather message confirms it. */
	private var startedSpot: Spot? = null
	private var startedAttractMs = 0L
	private var startedReadAt = 0L
	/** First read of the free run that ended with the start. */
	private var startedFreeSince = 0L

	fun takeLearnedAttractMs(): Long? = learnedAttractMs.also { learnedAttractMs = null }

	/** The player lathered a tree; the countdown that replaces its free title is the pot's attract time. */
	fun onLathered(now: Long) {
		latherMessageAt = now
		confirmLather()
	}

	/**
	 * Only a lather the chat confirmed counts, whichever of message and countdown comes first: a countdown that loads
	 * late after its title passes for a fresh one otherwise, and its time left would replace the attract time.
	 */
	private fun confirmLather() {
		val spot = startedSpot ?: return
		if (abs(startedReadAt - latherMessageAt) > LATHER_MESSAGE_WINDOW_MS) return
		// The lathered tree was in view and free before the message; one that only came into range after it is
		// another tree whose countdown loaded late.
		if (startedFreeSince > latherMessageAt) return
		// One message confirms one tree.
		startedSpot = null
		latherMessageAt = 0L
		spot.latheredAt = startedReadAt
		learnedAttractMs = startedAttractMs
	}

	/** Once per second while on Galatea or Torrhus Canyon. */
	fun update(client: Minecraft, now: Long, trackTrees: Boolean, trackHives: Boolean) {
		if (trackTrees) readContest(client, now)
		readSpots(client, now, trackTrees, trackHives)
	}

	/** When each known tree's critter arrives (now or earlier when the tree is free), keyed by position. */
	fun treeReadyTimes(): Map<String, Long> = trees.mapValues { it.value.readyAt }

	/** When each known Honeyhive has refilled, keyed by position. */
	fun hiveReadyTimes(): Map<String, Long> = hives.mapValues { it.value.readyAt }

	fun knownHives(): Int = hives.size

	/** The remembered contest and spots stay: points only change on Torrhus, where the sidebar is read again. */
	fun onWorldChange() {
		learnedAttractMs = null
		latherMessageAt = 0L
		startedSpot = null
	}

	/** Forgets every contest, schedule and spot; for unit tests. */
	internal fun reset() {
		contest = null
		contestSeenAt = 0L
		contestPhaseMs = null
		phaseFromHoneyHost = false
		contestLengthMs = DEFAULT_CONTEST_LENGTH_MS
		lastSidebarReadAt = 0L
		lastSidebarHost = null
		trees.clear()
		hives.clear()
		newTrees.clear()
		newHives.clear()
		learnedAttractMs = null
		latherMessageAt = 0L
		startedSpot = null
	}

	fun goal(config: BridgeConfig): Bracket = Bracket.parse(config.dailiesHoneyGoal).takeIf { it != Bracket.NONE } ?: Bracket.UNCOMMON

	/** Last critter that is still on its way: the bundled trip is worth it once all have arrived. */
	fun lastCritterInMs(now: Long): Long? = trees.values.asSequence().map { it.readyAt - now }.filter { it > 0L }.maxOrNull()

	fun advice(config: BridgeConfig, attractMs: Long, now: Long): Advice {
		val current = activeContest(now) ?: return Advice.NO_CONTEST
		if (current.bracket >= goal(config)) return Advice.GOAL_REACHED
		val remaining = current.endsAt - now
		// Bundled: one trip for every tree, so a tree still waiting for an older critter holds the others back. A tree
		// lathered a moment ago on this trip does not, so the trees still free around the player keep their deadline.
		// A tree whose lather was not watched is dated back from the attract time.
		val pending = trees.values.filter { it.readyAt > now }
		// A critter arriving after a fresh lather would (a longer pot) cannot make this trip any later, so it never holds back.
		val heldBack = pending.any {
			it.readyAt < now + attractMs && (it.latheredAt.takeIf { at -> at > 0L } ?: (it.readyAt - attractMs)) < now - TRIP_SPREAD_MS
		}
		val anyFree = pending.isEmpty() ||
			trees.values.any { it.readyAt <= now && (now - it.seenAt <= NEARBY_MS || (it.readyAt > 0L && now - it.readyAt <= ROTATION_MS)) }
		if (anyFree && !heldBack && remaining >= attractMs + KILL_MARGIN_MS) return Advice.LATHER_NOW
		if (pending.any { it.readyAt <= current.endsAt }) return Advice.WAITING
		return Advice.TOO_LATE
	}

	/** Latest moment to lather so the critter still lands in this contest, or null without a contest. */
	fun latherDeadlineMs(attractMs: Long, now: Long): Long? =
		activeContest(now)?.let { it.endsAt - attractMs - KILL_MARGIN_MS - now }

	/**
	 * End of the contest running at [time], or of the next one during the pause before it, estimated from the last
	 * contest seen; null before one was seen.
	 */
	fun contestEndAfter(time: Long): Long? = contestPhaseMs?.let { phase ->
		time + Math.floorMod(phase - time, CONTEST_PERIOD_MS).let { if (it == 0L) CONTEST_PERIOD_MS else it }
	}

	/** Start of the next contest while none runs, or null while one runs or before one was seen. */
	fun nextContestStart(now: Long): Long? =
		if (activeContest(now) != null) null else contestEndAfter(now)?.let { it - contestLengthMs }

	/**
	 * Next bundled trip: once the last critter has arrived, kill them all and lather every tree again. When the
	 * running contest already reached the goal, the trip waits for the next contest so the kills count there.
	 */
	fun nextTrip(config: BridgeConfig, now: Long): Trip? {
		if (trees.isEmpty()) return null
		var at = maxOf(now, trees.values.maxOf { it.readyAt })
		val goalDone = activeContest(now)?.takeIf { it.bracket >= goal(config) && at < it.endsAt }
		if (goalDone != null) at = goalDone.endsAt
		// Too close to the end there is no time to kill every critter, so the trip moves to the next contest.
		val end = contestEndAfter(at)?.let { if (it - at < KILL_MARGIN_MS) it + CONTEST_PERIOD_MS else it }
		// Kills in the pause between two contests count for nothing.
		val start = end?.let { it - contestLengthMs }
		val waitsForStart = start != null && at < start
		if (start != null && waitsForStart) at = start
		return Trip(at, end, goalDone != null, waitsForStart)
	}

	/**
	 * Miria's running contest: the remembered sidebar reading until it ends, then the next one from the schedule
	 * once it has started, without points. Null in the pause between two contests and before one was seen.
	 */
	fun activeContest(now: Long): Contest? =
		contest?.takeIf { it.endsAt > now }
			?: contestEndAfter(now)?.takeIf { now >= it - contestLengthMs }?.let { Contest(HONEY_HOST, it, Bracket.NONE, 0, "", 0, seen = false) }

	/** Whether the contest is in the sidebar right now rather than remembered. */
	private fun contestVisible(now: Long): Boolean = now - contestSeenAt <= CONTEST_STALE_MS

	/** Short HUD value, or null while lathering is not worth it. */
	fun hudValue(config: BridgeConfig, attractMs: Long, now: Long): Pair<String, ChatFormatting>? = when (advice(config, attractMs, now)) {
		Advice.LATHER_NOW -> "lather now (${DurationText.format(latherDeadlineMs(attractMs, now) ?: 0L)} left)" to ChatFormatting.GREEN
		Advice.WAITING -> lastCritterInMs(now)?.let { "critters in ${DurationText.format(it)}" to ChatFormatting.AQUA }
		else -> null
	}

	fun loreLines(config: BridgeConfig, attractMs: Long, now: Long): List<Component> = buildList {
		val goal = goal(config)
		val current = activeContest(now)
		add(DailiesLore.pair("Goal: ", goal.label, goal.color, " bracket"))
		val upcoming = nextContestStart(now)
		if (current == null) {
			add(
				if (upcoming != null) DailiesLore.pair("Next contest: ", "starts in ${DurationText.format(upcoming - now)}", ChatFormatting.AQUA, " (${DailiesLore.clock(upcoming)})")
				else DailiesLore.pair("Contest: ", "not seen yet", ChatFormatting.GRAY, " (check the sidebar on Torrhus)"),
			)
		} else {
			val source = when {
				!current.seen -> " (estimated, not in the sidebar yet)"
				contestVisible(now) -> ""
				else -> " (remembered)"
			}
			add(DailiesLore.pair("${current.host}'s Contest: ", DurationText.format(current.endsAt - now), ChatFormatting.AQUA, " left until ${DailiesLore.clock(current.endsAt)}$source"))
			add(DailiesLore.pair("Bracket: ", current.bracket.label, current.bracket.color, " with ${formatNumber(current.points)}"))
			if (current.nextNeed > 0 && current.bracket < goal) {
				add(DailiesLore.pair("Next: ", current.nextBracket, ChatFormatting.WHITE, " needs +${formatNumber(current.nextNeed)}"))
			}
		}
		add(
			when (advice(config, attractMs, now)) {
				Advice.NO_CONTEST -> DailiesLore.pair("Advice: ", if (upcoming != null) "wait for the contest to start" else "visit Torrhus once to read the contest", ChatFormatting.GRAY)
				Advice.GOAL_REACHED -> DailiesLore.pair("Advice: ", "goal reached, save your pots", ChatFormatting.GREEN)
				Advice.LATHER_NOW -> DailiesLore.pair(
					"Advice: ",
					if (trees.values.any { it.readyAt > now }) "lather the other trees now" else "lather all trees now",
					ChatFormatting.GREEN,
					" (${DurationText.format(latherDeadlineMs(attractMs, now) ?: 0L)} left)",
				)
				Advice.WAITING -> DailiesLore.pair("Advice: ", "critters are on their way", ChatFormatting.AQUA)
				Advice.TOO_LATE -> DailiesLore.pair("Advice: ", if (trees.values.any { it.readyAt > now }) "wait for every tree" else "too late for this contest", ChatFormatting.RED)
			},
		)
		nextTrip(config, now)?.let { trip ->
			val left = trip.at - now
			add(
				if (left <= 0L) DailiesLore.pair("Next trip: ", "now", ChatFormatting.GREEN, " (every critter is waiting)")
				else DailiesLore.pair("Next trip: ", "in ${DurationText.format(left)}", ChatFormatting.AQUA, " (${DailiesLore.clock(trip.at)}${if (trip.waitsForStart) ", contest start" else ""})"),
			)
			trip.contestEndsAt?.let { end ->
				add(DailiesLore.pair("Counts for: ", "contest until ${DailiesLore.clock(end)}", ChatFormatting.WHITE, if (trip.waitsForNextContest) " (goal reached in this one)" else ""))
			}
		}
		if (trees.isNotEmpty()) {
			val contestEnd = current?.endsAt ?: contestEndAfter(now)
			add(DailiesLore.blank())
			trees.values.sortedWith(compareBy({ it.x }, { it.z })).forEachIndexed { index, tree ->
				val remaining = tree.readyAt - now
				val (value, color) = when {
					remaining <= 0L -> "ready to lather" to ChatFormatting.GREEN
					contestEnd == null || tree.readyAt <= contestEnd -> "critter in ${DurationText.format(remaining)}" to ChatFormatting.AQUA
					else -> "critter in ${DurationText.format(remaining)}, next contest" to ChatFormatting.GOLD
				}
				add(
					DailiesLore.styled("Tree ${index + 1} ", ChatFormatting.GRAY)
						.append(DailiesLore.styled("(${tree.x}, ${tree.z})", ChatFormatting.DARK_GRAY))
						.append(DailiesLore.styled(": ", ChatFormatting.GRAY))
						.append(DailiesLore.styled(value, color)),
				)
			}
		}
	}

	fun statusLine(config: BridgeConfig, attractMs: Long): String {
		val now = System.currentTimeMillis()
		val current = activeContest(now)
		val source = when {
			current == null -> "none"
			!current.seen -> "estimated"
			contestVisible(now) -> "sidebar"
			else -> "remembered"
		}
		return "contest=${current?.host ?: "none"} ($source), left=${current?.let { DurationText.format(it.endsAt - now) } ?: "-"}, " +
			"bracket=${current?.bracket ?: "-"}, points=${current?.points ?: 0}, goal=${goal(config)}, trees=${trees.size}, " +
			"pending=${trees.values.count { it.readyAt > now }}, hives=${hives.size}, refilling=${hives.values.count { it.readyAt > now }}, " +
			"advice=${advice(config, attractMs, now)}, phase=${contestPhaseMs?.let { DurationText.format(it) } ?: "unknown"}${if (phaseFromHoneyHost) "" else " (other host)"}, " +
			"contestLength=${DurationText.format(contestLengthMs)}, nextStart=${nextContestStart(now)?.let { DurationText.format(it - now) } ?: "-"}, " +
			"trip=${nextTrip(config, now)?.let { "${DurationText.format(it.at - now)}${if (it.waitsForNextContest) " (next contest)" else ""}" } ?: "-"}"
	}

	private fun readContest(client: Minecraft, now: Long) {
		val scoreboard = client.level?.scoreboard ?: return
		val objective = scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR) ?: return
		val lines = scoreboard.listPlayerScores(objective).mapNotNull { entry ->
			scoreboard.getPlayersTeam(entry.owner)?.let { team -> plain(team.playerPrefix.string + team.playerSuffix.string) }
		}
		readContestLines(lines, now)
	}

	/** One sidebar reading as plain lines. */
	internal fun readContestLines(lines: List<String>, now: Long) {
		var host: String? = null
		var remainingMs = 0L
		var bracket: Bracket? = null
		var points = 0
		var nextBracket = ""
		var nextNeed = 0
		for (line in lines) {
			contestPattern.matchEntire(line)?.let { match ->
				host = match.groupValues[1]
				remainingMs = ((match.groupValues[2].toLongOrNull() ?: 0L) * 60L + match.groupValues[3].toLong()) * 1_000L
			}
			bracketPattern.matchEntire(line)?.let { match ->
				bracket = Bracket.parse(match.groupValues[1])
				points = parsePoints(match.groupValues[2]) ?: 0
			}
			nextPattern.matchEntire(line)?.let { match ->
				nextBracket = match.groupValues[1].lowercase(Locale.ROOT).replaceFirstChar(Char::titlecase)
				nextNeed = parsePoints(match.groupValues[2]) ?: 0
			}
		}
		val readBefore = lastSidebarReadAt
		val hostBefore = lastSidebarHost
		lastSidebarReadAt = now
		lastSidebarHost = host
		val name = host ?: return
		// "0s" is the contest that just ended; reading it as a new end would shift the schedule through the pause.
		if (remainingMs <= 0L || remainingMs > CONTEST_PERIOD_MS) return
		val endsAt = now + remainingMs
		if (name != HONEY_HOST) {
			// Agatha's contest only stands in for the schedule until Miria's was seen.
			if (!phaseFromHoneyHost) contestPhaseMs = Math.floorMod(endsAt, CONTEST_PERIOD_MS)
			return
		}
		// The sidebar counts in whole seconds; keep the earlier estimate unless it really moved.
		val previous = contest
		val stableEnd = if (previous != null && previous.host == name && abs(previous.endsAt - endsAt) < 2_000L) previous.endsAt else endsAt
		val roundedRemaining = (remainingMs + 999L) / 1_000L * 1_000L
		// A contest that appears while the sidebar was watched through the end of the last one has just started. The
		// read before must have been Miria's or none (not Agatha's on Galatea), and a lagging or late read is no start.
		val watchedStart = previous != null && stableEnd != previous.endsAt && previous.endsAt <= now &&
			contestSeenAt >= previous.endsAt - READ_GAP_MS && now - readBefore <= READ_GAP_MS &&
			(hostBefore == null || hostBefore == HONEY_HOST) && roundedRemaining >= MIN_WATCHED_START_MS
		if (watchedStart || roundedRemaining > contestLengthMs) contestLengthMs = roundedRemaining.coerceIn(60_000L, CONTEST_PERIOD_MS)
		// A read without the bracket line keeps the bracket this contest showed before; a missing line is no drop. Two
		// reads of one contest differ by seconds at most, two contests by a whole period.
		val kept = previous?.takeIf { bracket == null && it.host == name && abs(it.endsAt - stableEnd) < CONTEST_PERIOD_MS / 2 }
			?.copy(endsAt = stableEnd)
		contest = kept ?: Contest(name, stableEnd, bracket ?: Bracket.NONE, points, nextBracket, nextNeed)
		contestSeenAt = now
		contestPhaseMs = Math.floorMod(stableEnd, CONTEST_PERIOD_MS)
		phaseFromHoneyHost = true
	}

	/** Sidebar points: "907", "1,234", or from 1,000 on abbreviated as "3.8k" or "1.2m". */
	internal fun parsePoints(text: String): Int? {
		val value = text.replace(",", "")
		val factor = when (value.lastOrNull()?.lowercaseChar()) {
			'k' -> 1_000.0
			'm' -> 1_000_000.0
			else -> 1.0
		}
		val number = if (factor == 1.0) value else value.dropLast(1)
		return number.toDoubleOrNull()?.takeIf { it >= 0.0 }?.let { (it * factor).roundToInt() }
	}

	private fun readSpots(client: Minecraft, now: Long, trackTrees: Boolean, trackHives: Boolean) {
		val player = client.player ?: return
		val level = client.level ?: return
		val treeTitles = ArrayList<Hologram>()
		val hiveTitles = ArrayList<Hologram>()
		val treeCountdowns = ArrayList<Pair<Hologram, Long>>()
		val hiveCountdowns = ArrayList<Pair<Hologram, Long>>()
		for (stand in level.getEntitiesOfClass(ArmorStand::class.java, player.boundingBox.inflate(SCAN_RADIUS))) {
			val text = plain(stand.customName?.string ?: continue)
			val hologram = Hologram(stand.x, stand.y, stand.z)
			when {
				trackTrees && text.contains(TREE_TITLE) -> treeTitles += hologram
				trackTrees && text.contains(TREE_COUNTDOWN) -> DurationText.parse(text.substringAfter(TREE_COUNTDOWN))?.let { treeCountdowns += hologram to it }
				trackHives && text.contains(HIVE_COUNTDOWN) -> DurationText.parse(text.substringAfter(HIVE_COUNTDOWN))?.let { hiveCountdowns += hologram to it }
				trackHives && text == HIVE_TITLE -> hiveTitles += hologram
			}
		}
		if (trackTrees) readTrees(treeTitles, treeCountdowns, now, Hologram(player.x, player.y, player.z))
		if (trackHives) updateSpots(hives, newHives, hiveTitles, hiveCountdowns, now) { _, _ -> }
	}

	/** One read of the tree holograms in range of the [player]. */
	internal fun readTrees(titles: List<Hologram>, countdowns: List<Pair<Hologram, Long>>, now: Long, player: Hologram) {
		if (startedSpot != null && now - startedReadAt > LATHER_MESSAGE_WINDOW_MS) startedSpot = null
		updateSpots(trees, newTrees, titles, countdowns, now) { spot, attractMs ->
			// Only the tree the player stands at can be the one just lathered, not one that comes into range meanwhile.
			if (abs(spot.x + 0.5 - player.x) > LATHER_REACH || abs(spot.z + 0.5 - player.z) > LATHER_REACH) return@updateSpots
			startedSpot = spot
			startedAttractMs = attractMs
			startedReadAt = now
			startedFreeSince = spot.freeSince
			confirmLather()
		}
	}

	/**
	 * Pairs every title hologram with the countdown just below it; a title without a countdown is free or refilled.
	 * A title seen for the first time waits in [candidates] until its state is known.
	 */
	private fun updateSpots(
		spots: LinkedHashMap<String, Spot>,
		candidates: HashMap<String, Spot>,
		titles: List<Hologram>,
		countdowns: List<Pair<Hologram, Long>>,
		now: Long,
		onStarted: (Spot, Long) -> Unit,
	) {
		for (title in titles) {
			val x = floor(title.x).toInt()
			val y = floor(title.y).toInt()
			val z = floor(title.z).toInt()
			val key = "$x,$y,$z"
			val known = spots[key]
			val spot = known ?: candidates.getOrPut(key) { Spot(x, y, z, 0L, now) }
			// Free reads only count in a row: a spot back in range after a gap starts counting again.
			if (now - spot.seenAt > START_WINDOW_MS) spot.freeReads = 0
			// A countdown that replaces the free title of the read before, on a tree that was free or is new, may be a
			// fresh lather; [onStarted] decides, since a countdown that loads a read after its title looks the same. A
			// tree first seen with a running countdown never started now, nor one waiting whose countdown missed a read.
			val wasFreeJustNow = spot.freeReads >= 1 && now - spot.seenAt <= START_WINDOW_MS && (known == null || spot.readyAt <= now)
			spot.seenAt = now
			val countdown = countdowns.firstOrNull { (stand, _) ->
				abs(stand.x - title.x) <= COUNTDOWN_MATCH_DISTANCE && abs(stand.z - title.z) <= COUNTDOWN_MATCH_DISTANCE && stand.y <= title.y
			}?.second
			if (countdown != null) {
				// A countdown after a free or expired state is a new lather, dated only once the message confirms it.
				if (wasFreeJustNow || spot.readyAt <= now) spot.latheredAt = 0L
				if (wasFreeJustNow) onStarted(spot, countdown + START_WINDOW_MS / 2)
				spot.readyAt = now + countdown
				spot.freeReads = 0
			} else {
				if (spot.freeReads++ == 0) spot.freeSince = now
				if (spot.freeReads >= FREE_CONFIRM_READS) {
					spot.readyAt = minOf(spot.readyAt, now)
					spot.latheredAt = 0L
				}
			}
			if (known == null && (countdown != null || spot.freeReads >= FREE_CONFIRM_READS)) {
				candidates.remove(key)
				if (spots.size >= MAX_SPOTS) spots.remove(spots.keys.first())
				spots[key] = spot
			}
		}
		spots.values.removeIf { now - it.seenAt > SPOT_STALE_MS && it.readyAt < now }
		candidates.values.removeIf { now - it.seenAt > START_WINDOW_MS }
	}

	private fun formatNumber(value: Int): String = String.format(Locale.ROOT, "%,d", value)

	private fun plain(raw: String): String =
		ChatFormatting.stripFormatting(raw).orEmpty().filterNot { it.isISOControl() || it in ''..'' || it.isSurrogate() }.trim()
}
