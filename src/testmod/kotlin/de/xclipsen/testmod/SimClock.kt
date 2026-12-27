package de.xclipsen.testmod

import de.xclipsen.testmod.mixin.ConnectionChannelAccessor
import de.xclipsen.testmod.mixin.MinecraftServerTickTimeAccessor
import io.netty.channel.Channel
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.util.TimeSource
import net.minecraft.util.Util
import org.slf4j.LoggerFactory
import java.util.concurrent.locks.LockSupport

/**
 * Game time for the trips and the mining runs: it goes on by one frame when the client has done one, not with the wall clock, so client and
 * server tick as fast as the machine can and a slow or busy machine changes nothing but how long the run takes. Three frames
 * make a tick (60 fps). The server's tick always falls between two client ticks: before it every packet of the client has
 * reached the server, after it every packet of the server the client.
 *
 * Minecraft asks it through [Util.getNanos] and the mod's own clocks through `SimClockMixin`. Outside them it is the
 * wall clock. `XCLIPSEN_TRIP_REALTIME=1` keeps the wall clock (20 ticks per second) for them too.
 */
object SimClock {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/clock")

	private const val TICK = 50_000_000L
	private const val FRAMES = 3
	/** The client's tick falls this far before a frame, so that float rounding in vanilla's timer never moves it to another one. */
	private const val TICK_BEFORE_FRAME = TICK / FRAMES / 2
	/** The server's tick this long after the client's: before the last of its frames. */
	private const val SERVER_AFTER_CLIENT = TICK * 2 / 3
	private const val WAIT = 200_000L
	private const val PLANNER_THREAD = "xclipsen-travel-planner"
	/** A best time of a trip may keep the server busy for a while. */
	private const val STUCK = 180_000_000_000L

	private val wanted = System.getenv("XCLIPSEN_TRIP_REALTIME") != "1"

	/** Trips or a mining run are on game time; client thread writes, every thread reads. */
	@Volatile
	var running = false
		private set
	@Volatile
	private var now = 0L
	/** Wall clock to this clock while not [running]. */
	@Volatile
	private var offset = 0L
	/** Unix time at this clock's zero; 0 until [install]. */
	@Volatile
	private var epoch = 0L

	private var start = 0L
	private var frame = 0L
	private var aligned = false

	/** When the server's next tick is due, once it has finished the one before; written on the server thread. */
	@Volatile
	private var nextServerTick = Long.MIN_VALUE
	@Volatile
	private var clientThread: Thread? = null

	/** The view whose chunks were all there; and server ticks that waited for chunks as long as they would have at 20 per second. */
	private var loadedView: ChunkTrackingView? = null
	private var serverTickEnd = 0L
	private var chunkWaits = 0
	private var chunkWaitNanos = 0L
	private var serverTicks = 0L
	private var beganAt = 0L

	private var planner: Thread? = null
	private var frameSince = 0L

	@JvmStatic
	fun nanos(): Long = if (running) now else System.nanoTime() + offset

	/** What `System.currentTimeMillis` would say, and what it says as long as the clock is not installed. */
	@JvmStatic
	fun millis(): Long {
		val epoch = epoch
		return if (epoch == 0L) System.currentTimeMillis() else epoch + nanos() / 1_000_000L
	}

	/** Once, before the world opens: the threads that start later see it from their first tick on. */
	fun install() {
		if (!wanted || epoch != 0L) return
		offset = Util.getNanos() - System.nanoTime()
		epoch = System.currentTimeMillis() - nanos() / 1_000_000L
		Util.setTimeSource(TimeSource.NanoTimeSource(::nanos))
	}

	/** Client thread, in a tick. */
	fun begin() {
		if (!wanted || running) return
		clientThread = Thread.currentThread()
		now = nanos()
		start = now
		frame = 0
		aligned = false
		loadedView = null
		chunkWaits = 0
		chunkWaitNanos = 0
		serverTicks = 0
		beganAt = System.nanoTime()
		running = true
	}

	/** Back to the wall clock, which goes on from here. */
	fun end() {
		if (!running) return
		val seconds = (System.nanoTime() - beganAt) / 1.0E9
		offset = now - System.nanoTime()
		running = false
		LOGGER.info("[Trips] CLOCK {} server ticks in {} s ({} per second), {} of them after waiting for chunks, {} s in all", serverTicks, seconds.toInt(), (serverTicks / seconds).toInt(), chunkWaits, chunkWaitNanos / 1_000_000_000L)
	}

	/** Client thread, instead of each frame: time goes on by one frame and the server does the tick that is due by then. */
	fun frame(client: Minecraft) {
		val server = client.singleplayerServer
		val there = client.connection?.getConnection()
		val here = server?.getConnection()?.connections?.firstOrNull()
		if (server == null || there == null || here == null || !server.isRunning) return end()
		if (!awaitServer(server)) return end()
		awaitPlanner()
		if (!aligned && frame > 0) align(client, server)
		val until = start + ++frame * TICK / FRAMES
		while (nextServerTick <= until) {
			deliver(there, here)
			awaitChunks(server)
			now = maxOf(now, nextServerTick)
			LockSupport.unpark(server.runningThread)
			if (!awaitServer(server)) return end()
			serverTicks++
			serverTickEnd = System.nanoTime()
			deliver(here, there)
		}
		now = until
	}

	/** Searches the walker runs on a thread of its own take their real time: while one runs, a frame lasts as long as on the wall clock. */
	private fun awaitPlanner() {
		if (planner?.isAlive != true) {
			val threads = arrayOfNulls<Thread>(Thread.activeCount() * 2)
			planner = threads.take(Thread.enumerate(threads)).firstOrNull { it?.name == PLANNER_THREAD }
		}
		while (planner?.state == Thread.State.RUNNABLE && System.nanoTime() - frameSince < TICK / FRAMES) LockSupport.parkNanos(this, WAIT)
		frameSince = System.nanoTime()
	}

	/** Server thread, at the very end of a tick of [length] nanoseconds. */
	fun onServerTickEnd(server: MinecraftServer, length: Long) {
		val timer = server as MinecraftServerTickTimeAccessor
		if (running) timer.xclipsenSimSetNextTickTime(timer.xclipsenSimNextTickTime() + length - TICK)
		nextServerTick = timer.xclipsenSimNextTickTime()
		LockSupport.unpark(clientThread)
	}

	/** One frame after [begin] vanilla's timer has seen this clock: from here on its ticks and the server's keep their places. */
	private fun align(client: Minecraft, server: MinecraftServer) {
		val sinceTick = (client.deltaTracker.getGameTimeDeltaPartialTick(true) * TICK).toLong()
		val clientTick = now + TICK - sinceTick
		start = clientTick + TICK_BEFORE_FRAME
		frame = -1
		// The server waits for [now] to move, which publishes this.
		(server as MinecraftServerTickTimeAccessor).xclipsenSimSetNextTickTime(clientTick + SERVER_AFTER_CLIENT)
		nextServerTick = clientTick + SERVER_AFTER_CLIENT
		aligned = true
	}

	/** Until the server has finished every tick due by [now]; false when it does not. */
	private fun awaitServer(server: MinecraftServer): Boolean {
		if (nextServerTick > now) return true
		val began = System.nanoTime()
		while (nextServerTick <= now) {
			if (!server.isRunning || System.nanoTime() - began > STUCK) {
				LOGGER.error("[Trips] the server does not finish its tick; the trips go on in real time")
				return false
			}
			LockSupport.parkNanos(this, WAIT)
		}
		return true
	}

	/** Everything [from] has sent has reached [to] and waits there for its thread. */
	private fun deliver(from: Connection, to: Connection) {
		for (connection in listOf(from, to)) channel(connection).eventLoop().submit { }.syncUninterruptibly()
	}

	private fun channel(connection: Connection): Channel = (connection as ConnectionChannelAccessor).xclipsenSimChannel()

	/** Chunks load on other threads in real time: a tick waits for those in view, but no longer than it would last on the wall clock. */
	private fun awaitChunks(server: MinecraftServer) {
		if (System.nanoTime() - serverTickEnd >= TICK || !chunksMissing(server)) return
		chunkWaits++
		val began = System.nanoTime()
		while (System.nanoTime() - serverTickEnd < TICK && chunksMissing(server)) {
			// The light of a new chunk goes on only when the server looks, and it would sleep until its next tick.
			LockSupport.unpark(server.runningThread)
			LockSupport.parkNanos(this, WAIT)
		}
		chunkWaitNanos += System.nanoTime() - began
	}

	private fun chunksMissing(server: MinecraftServer): Boolean {
		val player = server.playerList.players.firstOrNull() ?: return false
		val view = player.chunkTrackingView
		// After a teleport the server asks for the chunks there only when the client has answered, some ticks later.
		if (view === loadedView || (view as? ChunkTrackingView.Positioned)?.center != player.lastSectionPos.chunk()) return false
		val chunks = player.level().chunkSource.chunkMap
		var missing = false
		view.forEach { pos -> if (!missing && chunks.getChunkToSend(pos.pack()) == null) missing = true }
		if (!missing) loadedView = view
		return missing
	}
}
