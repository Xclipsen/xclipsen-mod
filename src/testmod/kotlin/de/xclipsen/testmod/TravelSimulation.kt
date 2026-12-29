package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.ServerGamePacketListenerImpl
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * What happens to a travelling player on Hypixel and not in vanilla (the travel settings of [SimSettings], all off by
 * default): warps that do nothing, position packets that come late, lag backs, a push, slow server ticks. In the travel
 * worlds ([TestWorld.travels]) it is also the whole server: kit, landing, mana and input latency. [TravelTrips] starts
 * and ends the trips; the lag back and the push at a distance count from the start of one. Server thread only, except
 * [events].
 */
object TravelSimulation {
	/** The lobby the client is told; written on the server thread. */
	var serverName = "travel1A"
	/** The tab list's area the client is told, "" for none. */
	var area = ""
	private const val LOCATION_INTERVAL = 20
	/** A longer step in one tick is a teleport, not walking. */
	private const val WALK_STEP = 3.0
	private const val MOVING_STEP = 0.1
	private const val TRAIL_BLOCKS = 12.0
	private const val SAME_PLACE = 1.0
	private const val PUSH_UP = 0.1
	private const val DEEP = 64
	private val AWAY = Vec3(500.5, 100.0, 500.5)
	private const val AWAY_TICKS = 5
	private const val UNKNOWN_TICKS = 15

	/** What it did in the trip, one line each ("LAGBACK from ..."), for its log; the client takes them. */
	val events = ConcurrentLinkedQueue<String>()
	/** One of the [events], not for the log: a warp's position packet is on its way. */
	const val WARP = "WARP"

	private class Held(val connection: ServerGamePacketListenerImpl, val packet: ClientboundPlayerPositionPacket, val due: Int)
	private class Step(val at: Vec3, val walked: Double)

	private val held = ArrayDeque<Held>()
	private var releasing = false
	private var lastTickNanos = 0L

	/** To another server, of this island or another one: when the player leaves this one and where they arrive; until [unknownUntil] the client is told no island. */
	private class Move(val place: SimIslands.Place, val to: Vec3, val leaves: Int) {
		var left = false
	}

	private var move: Move? = null
	private var unknownUntil = 0
	private var servers = 1

	private var inTrip = false
	private var walked = 0.0
	private val trail = ArrayDeque<Step>()
	private var refusalsLeft = 0
	private var lagBacksLeft = 0
	private var lagBackPlace: Vec3? = null
	private var nextLagBack = 0
	private var pushed = false

	/** One stream each, so a warp more or less does not move the lag backs. */
	private var warpRandom = Random(1)
	private var lagBackRandom = Random(2)
	private var delayRandom = Random(3)
	private var edgeRandom = Random(4)

	/** 0 until [bound]: the random part of a delay. */
	fun jitter(bound: Int): Int = delayRandom.nextInt(bound)

	// ── Trips ───────────────────────────────────────────────────────────

	/** Full mana and health, no fire left from the trip before, all counts at zero and every random draw from [seed]. */
	fun beginTrip(player: ServerPlayer, seed: Long) {
		warpRandom = Random(seed)
		lagBackRandom = Random(seed + 1)
		delayRandom = Random(seed + 2)
		edgeRandom = Random(seed + 4)
		InputLatency.reset(seed + 3)
		AotvSimulation.setMana(player, SimSettings.MAX_MANA.value)
		player.health = player.maxHealth
		player.clearFire()
		walked = 0.0
		trail.clear()
		refusalsLeft = SimSettings.WARP_REFUSE_NEXT.value
		lagBacksLeft = SimSettings.LAG_BACK_TIMES.value
		lagBackPlace = null
		nextLagBack = player.level().server.tickCount + lagBackPause()
		pushed = false
		inTrip = true
		events.clear()
	}

	fun endTrip() {
		inTrip = false
	}

	fun reset() {
		endTrip()
		held.clear()
		events.clear()
		trail.clear()
		move = null
		unknownUntil = 0
		lastTickNanos = 0L
		SimIslands.reset()
	}

	// ── Warps ───────────────────────────────────────────────────────────

	/** Why this warp click does nothing (silently, no mana), null when it works. */
	fun refusal(player: ServerPlayer): String? {
		val reason = when {
			noWarpsAt(player.x, player.z) -> "no warps in this area"
			refusalsLeft > 0 -> {
				refusalsLeft--
				"one of the next clicks"
			}
			refusingSpot(floor(player.x).toInt(), floor(player.z).toInt(), SimSettings.TRAVEL_SEED.value, SimSettings.WARP_REFUSE_SPOTS.value) -> "from this place"
			SimSettings.WARP_REFUSE_CHANCE.value > 0.0 && warpRandom.nextDouble() < SimSettings.WARP_REFUSE_CHANCE.value -> "by chance"
			else -> null
		}
		if (reason != null) note("REFUSED $reason")
		return reason
	}

	/** Whether this etherwarp, whose line touches a block edge, goes into the block there ([SimSettings.WARP_EDGE_MISS]). */
	fun missesAtEdge(): Boolean {
		val miss = edgeRandom.nextDouble() < SimSettings.WARP_EDGE_MISS.value
		note(if (miss) "EDGE missed" else "EDGE passed")
		TestWorld.LOGGER.info("[HideonleafSim] etherwarp line along a block edge: {}", if (miss) "into the block" else "past it")
		return miss
	}

	/** The player is being teleported by their warp. */
	fun onWarp(player: ServerPlayer) {
		note(WARP)
		SimFairySouls.onWarp(player, command = false)
	}

	private fun note(event: String) {
		if (inTrip) events += event
	}

	private fun noWarpsAt(x: Double, z: Double): Boolean {
		val radius = SimSettings.NO_WARP_RADIUS.value
		if (radius == 0) return false
		val dx = x - SimSettings.NO_WARP_X.value
		val dz = z - SimSettings.NO_WARP_Z.value
		return dx * dx + dz * dz <= radius.toDouble() * radius
	}

	/** Whether warps never work from this 3x3 place: a fixed [share] of all places, drawn with [seed]. */
	fun refusingSpot(x: Int, z: Int, seed: Int, share: Double): Boolean {
		if (share <= 0.0) return false
		val place = BlockPos.asLong(Math.floorDiv(x, 3), 0, Math.floorDiv(z, 3))
		return Random(place * 31 + seed).nextDouble() < share
	}

	// ── Another server ──────────────────────────────────────────────────

	/** Whether the player is on the way from one server to the next. */
	val isBetweenServers: Boolean get() = move?.left == true

	/** The player goes to [to] on the island [place], there or with [SimSettings.WARP_NEW_SERVER] to another server, [delay] ticks from now. */
	internal fun moveTo(player: ServerPlayer, to: Vec3, delay: Int = 0, place: SimIslands.Place? = SimIslands.here) {
		if (place == null || place === SimIslands.here && !SimSettings.WARP_NEW_SERVER.value) return AotvSimulation.teleport(player, to)
		val server = player.level().server
		move = Move(place, to, server.tickCount + delay)
		if (delay == 0) changeServer(server)
	}

	/** An exit to another island of the run, from which the player comes out beside the one that leads back. */
	private fun takePortal(player: ServerPlayer) {
		val place = SimIslands.behindPortal(player) ?: return
		TestWorld.LOGGER.info("[TravelSim] PORTAL at {} to {}", text(player.position()), place.island.name)
		SimFairySouls.onPortal()
		moveTo(player, SimIslands.besidePortal(place), 0, place)
	}

	private fun changeServer(server: MinecraftServer) {
		val move = move ?: return
		val player = server.playerList.players.firstOrNull() ?: return
		if (!move.left && server.tickCount >= move.leaves) {
			// The client makes a new world only for another dimension: out for a moment and back in. Far out in the End there is nothing.
			place(player, server.getLevel(Level.END) ?: return, AWAY)
			move.left = true
			serverName = "travel${++servers}A"
			LocationBridge.publish(null)
			held.clear()
			unknownUntil = server.tickCount + AWAY_TICKS + UNKNOWN_TICKS
			TestWorld.LOGGER.info("[TravelSim] {} is sent to {} on {}", player.plainTextName, serverName, move.place.island.name)
		} else if (move.left && server.tickCount >= move.leaves + AWAY_TICKS) {
			this.move = null
			SimIslands.arrive(move.place)
			place(player, move.place.level, move.to)
			SimFairySouls.sendProfileId(player)
		}
	}

	private fun place(player: ServerPlayer, level: ServerLevel, at: Vec3) {
		player.teleportTo(level, at.x, at.y, at.z, emptySet(), player.yRot, player.xRot, false)
		player.resetFallDistance()
	}

	// ── Position packets ────────────────────────────────────────────────

	/** From the packet mixin: true when [packet] waits for [SimSettings.POSITION_DELAY] and must not go out yet. */
	fun holds(connection: ServerGamePacketListenerImpl, packet: ClientboundPlayerPositionPacket): Boolean {
		val delay = SimSettings.POSITION_DELAY.value
		if (releasing || !TestWorld.active || (delay == 0 && held.isEmpty())) return false
		held.addLast(Held(connection, packet, connection.player.level().server.tickCount + delay))
		return true
	}

	private fun releasePositions(now: Int) {
		releasing = true
		try {
			while (held.isNotEmpty() && held.first().due <= now) held.removeFirst().let { it.connection.send(it.packet) }
		} finally {
			releasing = false
		}
	}

	// ── Server ticks ────────────────────────────────────────────────────

	fun onPlayerJoin(player: ServerPlayer) {
		if (!TestWorld.travels) return
		SimPlayers.onJoin(player)
		SimIslands.onJoin(player)
		AotvSimulation.teleport(player, TestWorld.landing)
		TestWorld.LOGGER.info("[TravelSim] {} joined {} on {}", player.plainTextName, TestWorld.world, serverName)
	}

	fun tick(server: MinecraftServer) {
		if (!TestWorld.active) return
		val now = server.tickCount
		if (TestWorld.travels) {
			InputLatency.tick(server)
			AotvSimulation.tick(server)
			changeServer(server)
			if (move == null) server.playerList.players.firstOrNull()?.let(::takePortal)
			if (now % LOCATION_INTERVAL == 0 && now >= unknownUntil) SimIslands.here?.let { LocationBridge.publish(LocationBridge.Location(it.island.type, serverName, area)) }
		}
		if (inTrip) server.playerList.players.firstOrNull()?.let { disturb(it, now) }
		releasePositions(now)
		slowDown(server)
	}

	/** Never lets the player die in a trip: the driver ends it ("DIED"). Among the Fairy Souls they respawn. */
	fun allowDeath(player: ServerPlayer): Boolean {
		if (!TestWorld.travels) return true
		player.health = player.maxHealth
		note("DIED at ${text(player.position())}")
		MobSimulation.onDeath()
		SimFairySouls.onDeath(player)
		return false
	}

	private fun disturb(player: ServerPlayer, now: Int) {
		val at = player.position()
		val last = trail.lastOrNull()
		val step = if (last == null) 0.0 else sqrt((at.x - last.at.x) * (at.x - last.at.x) + (at.z - last.at.z) * (at.z - last.at.z))
		if (step > WALK_STEP) trail.clear() else walked += step
		if (step > 0.0 || last == null) trail.addLast(Step(at, walked))
		while (trail.size > 1 && walked - trail.first().walked > TRAIL_BLOCKS) trail.removeFirst()
		val moving = step in MOVING_STEP..WALK_STEP
		if (lagBackDue(at, now, moving)) lagBack(player, at)
		if (!pushed && moving && SimSettings.PUSH_SPEED.value > 0.0 && walked >= SimSettings.PUSH_AFTER.value) push(player, at, last!!.at)
	}

	private fun lagBackPause(): Int = SimSettings.LAG_BACK_EVERY.value.let { if (it == 0) 0 else (it * (0.5 + lagBackRandom.nextDouble())).toInt() }

	private fun lagBackDue(at: Vec3, now: Int, moving: Boolean): Boolean {
		if (SimSettings.LAG_BACK_BLOCKS.value <= 0.0 || !moving) return false
		if (SimSettings.LAG_BACK_EVERY.value > 0 && now >= nextLagBack) {
			nextLagBack = now + lagBackPause()
			return true
		}
		if (lagBacksLeft <= 0) return false
		val place = lagBackPlace
		val there = if (place == null) walked >= SimSettings.LAG_BACK_AFTER.value else at.distanceToSqr(place) <= SAME_PLACE * SAME_PLACE
		if (!there) return false
		if (place == null) lagBackPlace = at
		lagBacksLeft--
		return true
	}

	/** Back along the player's own way, standing still, as vanilla's own correction does it. */
	private fun lagBack(player: ServerPlayer, at: Vec3) {
		val back = SimSettings.LAG_BACK_BLOCKS.value
		val to = (trail.lastOrNull { walked - it.walked >= back } ?: trail.first()).at
		note("LAGBACK from ${text(at)} to ${text(to)}")
		AotvSimulation.teleport(player, to)
		trail.clear()
	}

	/** One push across the way, to the side where the ground is lower. */
	private fun push(player: ServerPlayer, at: Vec3, before: Vec3) {
		pushed = true
		val way = Vec3(at.x - before.x, 0.0, at.z - before.z)
		val left = Vec3(way.z, 0.0, -way.x).normalize()
		val level = player.level()
		val side = if (floorBelow(level, at.add(left.scale(2.0))) <= floorBelow(level, at.subtract(left.scale(2.0)))) left else left.scale(-1.0)
		player.connection.send(ClientboundSetEntityMotionPacket(player.id, way.add(side.scale(SimSettings.PUSH_SPEED.value)).add(0.0, PUSH_UP, 0.0)))
		note("PUSHED at ${text(at)} towards ${text(side)}")
	}

	private fun floorBelow(level: ServerLevel, at: Vec3): Int {
		val pos = BlockPos.containing(at).mutable()
		val lowest = maxOf(level.minY, pos.y - DEEP)
		while (pos.y > lowest && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) pos.move(0, -1, 0)
		return pos.y
	}

	/** The server's next tick starts late; the client keeps its 20 per second, as with a slow Hypixel server. */
	private fun slowDown(server: MinecraftServer) {
		val length = 1_000_000_000L / SimSettings.SERVER_TPS.value
		if (!SimClock.running && SimSettings.SERVER_TPS.value < 20 && lastTickNanos != 0L) {
			val wait = lastTickNanos + length - System.nanoTime()
			if (wait > 0) Thread.sleep(wait / 1_000_000L, (wait % 1_000_000L).toInt())
		}
		lastTickNanos = System.nanoTime()
		SimClock.onServerTickEnd(server, length)
	}

	private fun text(at: Vec3): String = "%.1f,%.1f,%.1f".format(java.util.Locale.ROOT, at.x, at.y, at.z)
}
