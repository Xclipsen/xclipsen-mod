package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import org.slf4j.LoggerFactory
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * What is known of the islands from before, for the ways beyond the loaded world ([IslandMap]). While something travels on an island that is the
 * same in every lobby ([use]), its files are read ([IslandFiles]), the backend is asked for a newer map once a day, and what was loaded and is
 * otherwise is kept. On all other islands, and without any file, only what was loaded since the island was entered is known. Only listens: nothing is
 * asked of the game's server. Files and network have a thread of their own.
 */
internal object IslandMemory {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/travel")

	/** Built the same in every lobby, and for every player. The backend has the same list. */
	val LASTING = setOf(
		IslandType.HUB, IslandType.WINTER, IslandType.THE_FARMING_ISLANDS, IslandType.GOLD_MINES, IslandType.DEEP_CAVERNS, IslandType.DWARVEN_MINES, IslandType.BACKWATER_BAYOU,
		IslandType.LOTUS_ATOLL, IslandType.THE_PARK, IslandType.GALATEA, IslandType.TORRHUS_CANYON, IslandType.SPIDER_DEN, IslandType.THE_END, IslandType.CRIMSON_ISLE,
		IslandType.DUNGEON_HUB, IslandType.THE_RIFT, IslandType.SAFARI,
	)

	/** The island the player is on, with its files as they are by now (the memory's thread). */
	private class Session(val island: String, val map: IslandMap) {
		var ticks = 0

		@Volatile
		var ofBackend = emptyList<IslandMap.Known>()

		@Volatile
		var seen = emptyList<IslandMap.Known>()

		@Volatile
		var isRead = false

		/** It is another island after all. */
		@Volatile
		var isOver = false
	}

	private val files by lazy { IslandFiles(FabricLoader.getInstance().configDir.resolve("Xclipsen/islands"), BridgeConfigManager.MOD_BACKEND_BASE_URL) }
	private val executor = ThreadPoolExecutor(
		1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(QUEUE),
		{ runnable -> Thread(runnable, "xclipsen-island-memory").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } },
	).apply { allowCoreThreadTimeOut(true) }

	/** Client thread. */
	private var session: Session? = null

	/** Client thread, every tick while something travels. */
	fun use(player: LocalPlayer) {
		val island = if (LocationTracker.isOnHypixelSkyBlock) LocationTracker.currentIsland.takeIf { it in LASTING }?.modeIdentifier else null
		val session = session?.takeIf { it.map === StandCache.island } ?: open(player, island) ?: return
		if (session.island != island) {
			// It was still told of the lobby before when it began here.
			this.session = null
			session.isOver = true
			execute { session.map.forget() }
		} else if (++session.ticks % SAVE_TICKS == 0) {
			save(session)
			execute { renew(session) }
		}
	}

	private fun open(player: LocalPlayer, island: String?): Session? {
		// Right after a change of lobbies the client may still be told of the one before.
		if (island == null || player.tickCount < SURE_TICKS || Minecraft.getInstance().hasSingleplayerServer()) return null
		val session = Session(island, StandCache.island)
		session.map.lacksMap = true
		val isTaken = execute {
			val remembered = files.read(island)
			session.ofBackend = remembered.ofBackend
			session.seen = remembered.seen
			// What was seen here counts for more than what everybody has.
			if (!session.isOver) {
				session.map.lacksMap = remembered.ofBackend.isEmpty()
				session.map.recall(remembered.seen + remembered.ofBackend)
			}
			session.isRead = true
			renew(session)
		}
		if (!isTaken) return null
		this.session = session
		return session
	}

	/** The memory's thread: a newer map of the backend, if it is time to ask for one. */
	private fun renew(session: Session) {
		val newer = files.renew(session.island) ?: return
		session.ofBackend = newer
		session.seen = emptyList()
		if (!session.isOver) {
			session.map.lacksMap = false
			session.map.recall(newer, again = true)
		}
	}

	private fun save(session: Session) {
		if (session.isRead) execute { session.seen = files.save(session.island, session.map.learned(), session.ofBackend, session.seen) }
	}

	/** Client thread: the world is gone. What was learned is kept. */
	fun close() {
		session?.let(::save)
		session = null
	}

	/** The client stops. */
	fun shutdown() {
		close()
		executor.shutdown()
		try {
			if (!executor.awaitTermination(CLOSE_MILLIS, TimeUnit.MILLISECONDS)) executor.shutdownNow()
		} catch (_: InterruptedException) {
			executor.shutdownNow()
			Thread.currentThread().interrupt()
		}
		files.shutdown()
	}

	private fun execute(work: () -> Unit): Boolean =
		try {
			executor.execute {
				try {
					work()
				} catch (error: Exception) {
					LOGGER.warn("Something about the map of the island went wrong", error)
				}
			}
			true
		} catch (_: RejectedExecutionException) {
			false
		}

	/** For `/xclipsen dev path status`. */
	fun statusText(): String {
		val known = StandCache.island.size
		val session = session ?: return "$known chunks since the island was entered"
		return if (!session.isRead) "${session.island}: being read" else "${session.island}: $known chunks, ${session.ofBackend.size} from the backend, ${session.seen.size} otherwise"
	}

	private const val SURE_TICKS = 40
	private const val SAVE_TICKS = 1_200
	private const val QUEUE = 8
	private const val CLOSE_MILLIS = 1_000L
}
