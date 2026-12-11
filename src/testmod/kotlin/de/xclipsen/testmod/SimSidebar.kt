package de.xclipsen.testmod

import net.minecraft.network.chat.Component
import net.minecraft.network.chat.numbers.BlankFormat
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.Objective
import net.minecraft.world.scores.ScoreHolder
import net.minecraft.world.scores.criteria.ObjectiveCriteria
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Hypixel's SkyBlock sidebar in the hub world, built the way Hypixel builds it (and the mod reads it): a `SIDEBAR`
 * objective whose lines are invisible score holders, each in its own team that carries the line's text as prefix.
 *
 * ```
 * SKYBLOCK
 * 12/08/26 mega7B
 *
 *  Late Winter 8th
 *  8:40pm ☽
 *  ⏣ Graveyard
 *
 * Purse: 1,250,180 (+20)
 * Bits: 0
 *
 * www.hypixel.net
 * ```
 *
 * The purse starts at [START_PURSE] and grows by the coins of every ghoul kill credited to a player
 * ([MobSimulation.onDeath]); `(+N)` follows it for [GAIN_TICKS] like on Hypixel. Slayer quests cost coins
 * ([spend]) and add their block (`Slayer Quest`, boss, progress) before the last line ([SlayerSimulation]). The board shows the first player's
 * purse (the dev world has one). Calendar and clock follow Hypixel's real-time SkyBlock calendar. Server thread,
 * except [purse] which any thread may read. Removed before the world is saved.
 */
object SimSidebar {
	private const val OBJECTIVE = "xclipsen_sidebar"
	private const val TEAM_PREFIX = "xclipsen_sb_"
	const val START_PURSE = 1_250_000L
	private const val GAIN_TICKS = 60
	private const val REFRESH_INTERVAL = 20

	/** SkyBlock's calendar: year 1 day 1 began at this Unix second; a day lasts 20 real minutes. */
	private const val SKYBLOCK_EPOCH = 1_560_275_700L
	private const val DAY_SECONDS = 1_200L
	private const val MONTH_DAYS = 31
	private val SEASONS = listOf(
		"Early Spring", "Spring", "Late Spring", "Early Summer", "Summer", "Late Summer",
		"Early Autumn", "Autumn", "Late Autumn", "Early Winter", "Winter", "Late Winter",
	)
	private val DATE = DateTimeFormatter.ofPattern("MM/dd/yy", Locale.ROOT)

	private class Gain(val coins: Long, val untilTick: Int)

	private val purses = ConcurrentHashMap<UUID, AtomicLong>()
	private val gains = HashMap<UUID, Gain>()
	private var objective: Objective? = null
	private var shown: List<String> = emptyList()

	/** Any thread: the purse of [playerId] this session. */
	fun purse(playerId: UUID): Long = purses[playerId]?.get() ?: START_PURSE

	/** Server thread: takes [coins] from the purse of [player] (a slayer quest's cost); no `(+N)` follows. */
	fun spend(player: ServerPlayer, coins: Long): Long {
		val purse = purses.computeIfAbsent(player.uuid) { AtomicLong(START_PURSE) }.addAndGet(-coins)
		refresh(player.level().server)
		return purse
	}

	/** Server thread: adds [coins] to the purse of [player] and returns the new purse. */
	fun addCoins(player: ServerPlayer, coins: Int): Long {
		val purse = purses.computeIfAbsent(player.uuid) { AtomicLong(START_PURSE) }.addAndGet(coins.toLong())
		val server = player.level().server
		val pending = gains[player.uuid]?.takeIf { it.untilTick > server.tickCount }?.coins ?: 0L
		gains[player.uuid] = Gain(pending + coins, server.tickCount + GAIN_TICKS)
		refresh(server)
		return purse
	}

	fun onServerStarted(server: MinecraftServer) {
		if (!TestWorld.isHub) return
		val scoreboard = server.scoreboard
		removeBoard(server)
		val created = scoreboard.addObjective(
			OBJECTIVE, ObjectiveCriteria.DUMMY, Component.literal("§e§lSKYBLOCK"), ObjectiveCriteria.RenderType.INTEGER, false, BlankFormat.INSTANCE,
		)
		scoreboard.setDisplayObjective(DisplaySlot.SIDEBAR, created)
		objective = created
		refresh(server)
	}

	fun tick(server: MinecraftServer) {
		if (objective != null && server.tickCount % REFRESH_INTERVAL == 0) refresh(server)
	}

	/** Before the final save, so neither the world nor a template made from it keeps the board. */
	fun onServerStopping(server: MinecraftServer) {
		if (objective != null) removeBoard(server)
	}

	fun onServerStopped() {
		objective = null
		shown = emptyList()
		purses.clear()
		gains.clear()
	}

	private fun refresh(server: MinecraftServer) {
		val board = objective ?: return
		val lines = lines(server)
		if (lines == shown) return
		val scoreboard = server.scoreboard
		// The slayer quest block comes and goes: a new line count renumbers every score and drops the extra lines.
		val resized = lines.size != shown.size
		for ((index, text) in lines.withIndex()) {
			val holder = holder(index)
			val team = scoreboard.getPlayerTeam(TEAM_PREFIX + index) ?: scoreboard.addPlayerTeam(TEAM_PREFIX + index).also {
				scoreboard.addPlayerToTeam(holder, it)
			}
			if (shown.getOrNull(index) != text) team.setPlayerPrefix(Component.literal(text))
			if (resized) scoreboard.getOrCreatePlayerScore(ScoreHolder.forNameOnly(holder), board).set(lines.size - index)
		}
		for (index in lines.size until shown.size) scoreboard.resetSinglePlayerScore(ScoreHolder.forNameOnly(holder(index)), board)
		shown = lines
	}

	private fun lines(server: MinecraftServer): List<String> {
		val player = server.playerList.players.firstOrNull()
		val purse = player?.let { purse(it.uuid) } ?: START_PURSE
		val gain = player?.let { gains[it.uuid] }?.takeIf { it.untilTick > server.tickCount }
		val (date, clock) = skyblockTime(System.currentTimeMillis() / 1000)
		return listOf(
			"§7${LocalDate.now().format(DATE)} §8${HideonleafSimulation.currentServer}",
			"",
			" $date",
			" $clock",
			" §7⏣ ${area(player)}",
			"",
			"Purse: §6${"%,d".format(Locale.ROOT, purse)}" + (gain?.let { " §e(+${"%,d".format(Locale.ROOT, it.coins)})" } ?: ""),
			"Bits: §b0",
			"",
		) + slayer(player) + "§ewww.hypixel.net"
	}

	/** The player's slayer quest block ([SlayerSimulation]) and a blank line after it, or nothing. */
	private fun slayer(player: ServerPlayer?): List<String> {
		val lines = player?.let { SlayerSimulation.sidebarLines(it.uuid) }.orEmpty()
		return if (lines.isEmpty()) lines else lines + ""
	}

	/** A rough Hypixel area name for the sidebar's location line. */
	private fun area(player: ServerPlayer?): String {
		if (player == null) return "§bVillage"
		val spawn = HubMap.SPAWN
		return when {
			HubMap.inGraveyard(player.x, player.z) -> "§cGraveyard"
			player.y >= 120 -> "§bMountain"
			Math.hypot(player.x - spawn.x, player.z - spawn.z) <= 90 -> "§bVillage"
			else -> "§2Wilderness"
		}
	}

	/** SkyBlock date and clock for a Unix second, e.g. `Late Winter 8th` and `§78:40pm §b☽`. */
	fun skyblockTime(unixSeconds: Long): Pair<String, String> {
		val elapsed = (unixSeconds - SKYBLOCK_EPOCH).coerceAtLeast(0)
		val dayIndex = elapsed / DAY_SECONDS
		val season = SEASONS[((dayIndex / MONTH_DAYS) % SEASONS.size).toInt()]
		val day = (dayIndex % MONTH_DAYS).toInt() + 1
		val minutes = ((elapsed % DAY_SECONDS) * 1440 / DAY_SECONDS).toInt() / 10 * 10
		val hour = minutes / 60
		val clock = "%d:%02d%s".format(Locale.ROOT, (hour + 11) % 12 + 1, minutes % 60, if (hour < 12) "am" else "pm")
		val icon = if (hour in 6..18) "§e☀" else "§b☽"
		return "$season $day${ordinal(day)}" to "§7$clock $icon"
	}

	private fun ordinal(day: Int): String = when {
		day % 100 in 11..13 -> "th"
		day % 10 == 1 -> "st"
		day % 10 == 2 -> "nd"
		day % 10 == 3 -> "rd"
		else -> "th"
	}

	/** Invisible, unique score holder names: a colour code and a reset, like Hypixel's. */
	private fun holder(index: Int): String = "§${"0123456789abcdef"[index % 16]}§r" + "§r".repeat(index / 16)

	private fun removeBoard(server: MinecraftServer) {
		val scoreboard = server.scoreboard
		scoreboard.getObjective(OBJECTIVE)?.let(scoreboard::removeObjective)
		for (team in scoreboard.playerTeams.toList()) {
			if (team.name.startsWith(TEAM_PREFIX)) scoreboard.removePlayerTeam(team)
		}
		objective = null
		shown = emptyList()
	}
}
