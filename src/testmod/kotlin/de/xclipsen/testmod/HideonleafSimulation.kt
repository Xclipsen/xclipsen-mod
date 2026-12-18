package de.xclipsen.testmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.BlockTags
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.projectile.ShulkerBullet
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.io.IOException
import java.lang.reflect.Method
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.math.acos
import kotlin.random.Random

/**
 * Server-side Hideonleaf simulation: spawn points, lobbies (fake server names), the shulker fight with its
 * hand-moved bullets, and the delayed `/warp` lobby hops. Everything runs on the server thread.
 *
 * It also owns the fake server session of both test worlds (island, server name, `/warp hub`, joins); in the Hub
 * world ([TestWorld.isHub]) there is no Galatea, so no spawn points or lobbies exist and the session stays on the hub.
 */
object HideonleafSimulation {
	const val SHULKER_TAG = "xclipsen_hideonleaf"
	const val BULLET_TAG = "xclipsen_hideonleaf_bullet"

	private val HUB_SERVERS = listOf("mega7B", "mega12C")
	private const val SERVER_LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"

	private const val SPAWNS_FILE = "xclipsen_hideonleaf_spawns.json"
	private const val SHARD_MESSAGE = "§aYou caught §fx3 §aHideonleaf Shards!"

	/** Shulker cells seen on Hypixel Galatea with `/xclipsen dev hideonleaf scan` (2026-12-05); the ground is the block below. */
	private val HYPIXEL_SHULKER_CELLS = listOf(
		BlockPos(-532, 121, 41), BlockPos(-542, 114, -32), BlockPos(-542, 122, -12), BlockPos(-549, 116, -33),
		BlockPos(-578, 126, 24), BlockPos(-582, 117, -46), BlockPos(-590, 122, -51), BlockPos(-596, 112, -39),
		BlockPos(-601, 113, 14), BlockPos(-634, 115, 53), BlockPos(-660, 97, 62), BlockPos(-677, 120, 64),
		BlockPos(-698, 102, 31), BlockPos(-562, 121, -3), BlockPos(-563, 108, 18), BlockPos(-592, 95, 39),
		BlockPos(-594, 119, -47), BlockPos(-596, 113, 23), BlockPos(-536, 122, 70), BlockPos(-559, 124, 79),
		BlockPos(-592, 95, 91), BlockPos(-618, 96, 96), BlockPos(-666, 88, 49), BlockPos(-670, 114, -76),
		BlockPos(-707, 117, 64), BlockPos(-712, 119, 83), BlockPos(-741, 114, -42), BlockPos(-762, 119, -15),
		BlockPos(-688, 95, 57), BlockPos(-676, 131, -78), BlockPos(-672, 115, -73), BlockPos(-609, 113, -36),
		BlockPos(-603, 99, 20), BlockPos(-550, 118, -3), BlockPos(-745, 119, -13), BlockPos(-592, 95, 83),
		BlockPos(-591, 113, 38), BlockPos(-582, 97, 57),
	)
	// Only measured spawn points; random columns fill in just where the imported terrain differs.
	private val SPAWN_COUNT get() = HYPIXEL_SHULKER_CELLS.size
	private const val SPAWN_MIN_SPACING = 32
	private const val SPAWN_MAX_ATTEMPTS = 4000
	private const val MIN_STORED_SPAWNS = 8
	private const val SPAWN_SCAN_TOP_Y = 200
	private const val SPAWN_SCAN_BOTTOM_Y = 20
	private const val LOOK_SPAWN_RANGE = 32.0

	// The measured fight model (bullet speeds, delays, distances, hits to win, trigger interval, peek) lives in
	// SimSettings with its Hypixel defaults; only fixed geometry stays here.
	/** A bullet that is this much farther from the shulker than the player has flown past them. */
	private const val PASS_MARGIN = 3.0
	private const val STRAY_OVERSHOOT = 4.0
	private const val TRIGGER_TOUCH_MARGIN = 0.05
	/** A jump out of the shell peaks 1.25 above its top. */
	private const val TRIGGER_ABOVE_MARGIN = 1.3
	/** How often lobby shulkers are checked for having vanished (killed, discarded) while their chunk is loaded. */
	private const val VANISH_CHECK_INTERVAL = 20
	private const val DEBUG_DRAW_INTERVAL = 5
	private const val DEBUG_DRAW_RANGE = 32.0
	private const val TP_MIN_DISTANCE = 2
	private const val TP_MAX_DISTANCE = 4

	private const val COLOR_BULLET_OUT = 0xFF5555
	private const val COLOR_BULLET_BACK = 0x55FF55
	private const val COLOR_BULLET_STRAY = 0xAAAAAA
	private const val COLOR_TRIGGER_IDLE = 0xFFFF55
	private const val COLOR_TRIGGER_OCCUPIED = 0x55FF55
	private const val COLOR_TRIGGER_ARMED = 0xFF5555

	private val LOGGER = TestWorld.LOGGER
	private val GSON = GsonBuilder().setPrettyPrinting().create()

	private val setRawPeekAmount: Method? = runCatching {
		Shulker::class.java.getDeclaredMethod("setRawPeekAmount", Int::class.javaPrimitiveType).apply { isAccessible = true }
	}.onFailure { LOGGER.warn("[HideonleafSim] Shulker.setRawPeekAmount not accessible; shulkers will stay closed", it) }.getOrNull()

	enum class WarpTarget { HUB, GALATEA }

	private class ActiveShulker(val spawnIndex: Int, val ground: BlockPos, val entityId: UUID) {
		val center: Vec3 get() = Vec3.atCenterOf(ground.above())
	}

	/** [target] is the Hideonleaf count rolled for the lobby; `/hlt respawn` refills up to it. */
	private class Lobby(val id: Int, val serverName: String, val target: Int, val shulkers: MutableList<ActiveShulker>)

	private class Bullet(val entityId: UUID, var position: Vec3, val direction: Vec3, var launchTick: Int) {
		var deflected = false
		/** Flight direction after the click (the player's look); null flies straight back to the shulker. */
		var returnDirection: Vec3? = null
		var returnStart: Vec3 = Vec3.ZERO
		var hitPlayer = false
	}

	private class Fight(val shulker: ActiveShulker, val playerId: UUID, val armedTick: Int) {
		var opened = false
		/** Server tick the shell opens: the measured round trip after arming ([SimSettings.OPEN_DELAY]). */
		val openTick = armedTick + SimSettings.OPEN_DELAY.value
		/** Next server tick the open pin may correct the player; count of pins this fight. */
		var pinTick = openTick + SimSettings.OPEN_PIN_DELAY.value
		var pins = 0
		var hits = 0
		var bulletsFired = 0
		var nextBulletTick = openTick + SimSettings.FIRST_BULLET_DELAY.value
		var bullet: Bullet? = null
	}

	/** An auto-respawn for lobby [lobbyId]; [avoidSpawn] is the spawn point that was just emptied. */
	private class PendingRespawn(val lobbyId: Int, val dueTick: Int, val avoidSpawn: Int)

	/** A bullet deflected too early: it flies through the shulker and vanishes, it no longer affects the fight. */
	private class StrayBullet(val entityId: UUID, var position: Vec3, val direction: Vec3, var remaining: Double)

	private class PendingWarp(val playerId: UUID, val dueTick: Int, val target: WarpTarget)

	/** A caught Hideonleaf still visible until [dueTick]; its [spawnIndex] in lobby [lobbyId] stays taken until then. */
	private class PendingDespawn(val entityId: UUID, val dueTick: Int, val lobbyId: Int, val spawnIndex: Int)

	/** A chat line to [playerId] at [dueTick] (the shard line after a win, see [SimSettings.SHARD_MESSAGE_DELAY]). */
	private class PendingMessage(val playerId: UUID, val dueTick: Int, val text: String)

	private var spawns: List<BlockPos> = emptyList()
	private var spawnGeneration = 0
	private var lobby: Lobby? = null
	private var fight: Fight? = null
	private var serverName = ""
	private var island: LocationBridge.Island = LocationBridge.Island.GALATEA

	/** The server id of the current session or lobby (hub sidebar, see [SimSidebar]). */
	val currentServer: String get() = serverName
	private var lobbyCounter = 0
	private var random = Random(TestWorld.SEED)
	private val strayBullets = mutableListOf<StrayBullet>()
	private val pendingWarps = mutableListOf<PendingWarp>()
	private val pendingDespawns = mutableListOf<PendingDespawn>()
	private val pendingMessages = mutableListOf<PendingMessage>()
	private val pendingRespawns = mutableListOf<PendingRespawn>()

	/** Galatea server names handed out this session, in order; fresh names never repeat one of them. */
	private val visitedServers = LinkedHashSet<String>()

	/** Tagged entities this session spawned; anything else tagged that loads is a leftover. */
	private val entities = SimEntities("HideonleafSim", SHULKER_TAG, BULLET_TAG)

	// ── Lifecycle ───────────────────────────────────────────────────────

	fun onServerStarted(server: MinecraftServer) {
		if (!TestWorld.active) return
		random = Random(TestWorld.SEED)
		if (TestWorld.isHub) {
			island = LocationBridge.Island.HUB
			serverName = HUB_SERVERS[random.nextInt(HUB_SERVERS.size)]
			LOGGER.info("[HubSim] Hub session on {}", serverName)
			return
		}
		loadOrGenerateSpawns(server, regenerate = false)
		startNewLobby(server, "server start")
	}

	fun onServerStopped() {
		spawns = emptyList()
		spawnGeneration = 0
		lobby = null
		fight = null
		serverName = ""
		island = LocationBridge.Island.GALATEA
		lobbyCounter = 0
		strayBullets.clear()
		pendingWarps.clear()
		pendingDespawns.clear()
		pendingMessages.clear()
		pendingRespawns.clear()
		visitedServers.clear()
		entities.clear()
	}

	fun onPlayerJoin(player: ServerPlayer) {
		if (!TestWorld.active) return
		if (TestWorld.isHub) {
			SimPlayers.onJoin(player)
			AotvSimulation.teleport(player, TestWorld.landing)
			LocationBridge.publish(LocationBridge.Island.HUB, serverName)
			LOGGER.info("[HubSim] {} joined the hub on {}", player.plainTextName, serverName)
			return
		}
		val server = player.level().server
		if (lobby == null || island != LocationBridge.Island.GALATEA) startNewLobby(server, "player join")
		SimPlayers.onJoin(player)
		AotvSimulation.teleport(player, TestWorld.landing)
		LocationBridge.publish(LocationBridge.Island.GALATEA, serverName)
		LOGGER.info("[HideonleafSim] {} joined Galatea on {}", player.plainTextName, serverName)
	}

	/** Leftover Hideonleaf entities from earlier sessions/lobbies are discarded on the next tick. */
	fun onEntityLoad(entity: Entity) {
		if (!TestWorld.active) return
		entities.onLoad(entity)
	}

	fun tick(server: MinecraftServer) {
		if (!TestWorld.active) return
		val level = server.overworld()
		val now = server.tickCount
		entities.discardStale(level)
		processWarps(server, now)
		// Delayed inputs act like packets: before the fight moves the bullet this tick.
		InputLatency.tick(server)
		AotvSimulation.tick(server)
		SimPlayers.tick(server)
		if (fight == null) checkFightTriggers(server, level, now)
		fight?.let { tickFight(server, level, it, now) }
		tickStrayBullets(level)
		processDespawns(level, now)
		processMessages(server, now)
		checkVanishedShulkers(level, now)
		processRespawns(level, now)
		topUpAllSpawns(level, now)
		if (SimSettings.TRIGGER_DEBUG.value && now % DEBUG_DRAW_INTERVAL == 0) drawTriggerDebug(server, level)
	}

	// ── Spawn points ────────────────────────────────────────────────────

	fun regenerateSpawns(server: MinecraftServer) {
		loadOrGenerateSpawns(server, regenerate = true)
		startNewLobby(server, "spawns regenerated")
		LocationBridge.publish(island, serverName)
	}

	/** Server thread: the ground blocks of the current spawn points (terrain dump, see [TerrainDump]). */
	fun spawnGrounds(): List<BlockPos> = spawns

	private fun spawnsFile(server: MinecraftServer): Path = TestWorld.worldRoot(server).resolve(SPAWNS_FILE)

	private fun loadOrGenerateSpawns(server: MinecraftServer, regenerate: Boolean) {
		val file = spawnsFile(server)
		if (!regenerate && Files.isRegularFile(file)) {
			try {
				val json = JsonParser.parseString(Files.readString(file)).asJsonObject
				spawnGeneration = json.get("generation")?.asInt ?: 0
				spawns = json.getAsJsonArray("spawns").map { element ->
					val xyz = element.asJsonArray
					BlockPos(xyz[0].asInt, xyz[1].asInt, xyz[2].asInt)
				}
				if (spawns.size >= MIN_STORED_SPAWNS) {
					LOGGER.info("[HideonleafSim] Loaded {} Hideonleaf spawn points from {}", spawns.size, file)
					return
				}
			} catch (exception: Exception) {
				LOGGER.warn("[HideonleafSim] Could not read {}; regenerating spawn points", file, exception)
			}
		}

		if (regenerate) spawnGeneration++
		spawns = generateSpawns(server.overworld(), spawnGeneration)
		LOGGER.info("[HideonleafSim] Generated {} Hideonleaf spawn points (generation {})", spawns.size, spawnGeneration)
		spawns.forEachIndexed { index, pos -> LOGGER.info("[HideonleafSim]   spawn #{} ground {}", index, pos.toShortString()) }
		try {
			val json = JsonObject()
			json.addProperty("generation", spawnGeneration)
			json.add("spawns", JsonArray().apply {
				spawns.forEach { pos -> add(JsonArray().apply { add(pos.x); add(pos.y); add(pos.z) }) }
			})
			Files.writeString(file, GSON.toJson(json))
		} catch (exception: IOException) {
			LOGGER.error("[HideonleafSim] Failed to save spawn points to {}", file, exception)
		}
	}

	/** Seeded random columns inside Galatea; the ground block S gets the shulker in the cell above it. */
	private fun generateSpawns(level: ServerLevel, generation: Int): List<BlockPos> {
		val rng = Random(TestWorld.SEED * 31 + generation)
		val result = mutableListOf<BlockPos>()
		val minSpacingSq = SPAWN_MIN_SPACING * SPAWN_MIN_SPACING
		// Real spawn points come first; random columns only fill up the rest.
		for (cell in HYPIXEL_SHULKER_CELLS) {
			val ground = cell.below()
			if (!level.getBlockState(cell).isAir || level.getBlockState(ground).isAir) {
				LOGGER.warn("[HideonleafSim] Skipping measured spawn {}: the imported terrain differs there", cell.toShortString())
				continue
			}
			result.add(ground)
		}
		var attempts = 0
		while (result.size < SPAWN_COUNT && attempts < SPAWN_MAX_ATTEMPTS) {
			attempts++
			val x = rng.nextInt(TestWorld.GALATEA_MIN_X, TestWorld.GALATEA_MAX_X + 1)
			val z = rng.nextInt(TestWorld.GALATEA_MIN_Z, TestWorld.GALATEA_MAX_Z + 1)
			val ground = findSpawnGround(level, x, z) ?: continue
			if (result.any { it.distSqr(ground) < minSpacingSq }) continue
			result.add(ground)
		}
		if (result.size < SPAWN_COUNT) {
			LOGGER.warn("[HideonleafSim] Only found {} spawn points after {} attempts", result.size, attempts)
		}
		return result
	}

	/**
	 * Scans the column top-down (the imported Bobby heightmaps are unreliable) and returns the first
	 * sturdy, non-leaf, dry block with three air blocks above it, so spawns also land under canopies.
	 */
	private fun findSpawnGround(level: ServerLevel, x: Int, z: Int): BlockPos? {
		level.getChunk(x shr 4, z shr 4)
		val cursor = BlockPos.MutableBlockPos(x, SPAWN_SCAN_TOP_Y, z)
		var airAbove = 0
		while (cursor.y > SPAWN_SCAN_BOTTOM_Y) {
			val state = level.getBlockState(cursor)
			if (state.isAir) {
				airAbove++
			} else {
				if (airAbove >= 3 && isValidSpawnGround(level, cursor.immutable())) return cursor.immutable()
				airAbove = 0
			}
			cursor.move(Direction.DOWN)
		}
		return null
	}

	private fun isValidSpawnGround(level: ServerLevel, ground: BlockPos): Boolean {
		val state = level.getBlockState(ground)
		if (state.isAir || state.`is`(BlockTags.LEAVES) || !state.fluidState.isEmpty) return false
		if (!state.isFaceSturdy(level, ground, Direction.UP)) return false
		return (1..2).all { level.getBlockState(ground.above(it)).isAir }
	}

	/** `/hlt spawn`: adds a Hideonleaf on the block the player looks at (or stands on) to the current lobby. */
	fun spawnAtLook(player: ServerPlayer): String {
		val level = player.level() as ServerLevel
		val current = lobby ?: return "§cNo Galatea lobby active (use /warp galatea)."
		val eye = player.eyePosition
		val hit = level.clip(ClipContext(eye, eye.add(player.lookAngle.scale(LOOK_SPAWN_RANGE)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
		val ground = if (hit.type == HitResult.Type.BLOCK) hit.blockPos else player.blockPosition().below()
		if (!isValidSpawnGround(level, ground)) return "§cNeed a sturdy block with two free blocks above (${ground.toShortString()})."
		if (current.shulkers.any { it.ground == ground }) return "§eThere is already a Hideonleaf on ${ground.toShortString()}."
		val active = spawnShulker(level, -1, ground) ?: return "§cCould not spawn the Hideonleaf."
		current.shulkers.add(active)
		LOGGER.info("[HideonleafSim] Spawned Hideonleaf by command at {}", ground.above().toShortString())
		return "§aHideonleaf spawned at ${ground.above().toShortString()}."
	}

	// ── Lobbies & warps ─────────────────────────────────────────────────

	fun startNewLobby(server: MinecraftServer, reason: String) {
		val level = server.overworld()
		clearLobby(level)
		lobbyCounter++
		serverName = nextGalateaServer()
		island = LocationBridge.Island.GALATEA
		val (low, high) = activeRange()
		val allSpawns = SimSettings.ALL_SPAWNS.value
		val picks = if (allSpawns) {
			spawns.indices.filter { allSpawnsRoll(it) }
		} else {
			spawns.indices.shuffled(random).take(minOf(spawns.size, random.nextInt(low, high + 1)))
		}
		val count = if (allSpawns) spawns.size else picks.size
		val shulkers = picks.mapNotNull { index -> spawnShulker(level, index, spawns[index]) }.toMutableList()
		val newLobby = Lobby(lobbyCounter, serverName, count, shulkers)
		lobby = newLobby
		if (allSpawns) {
			// Empty spots roll again later, so the lobby slowly changes instead of staying fixed.
			val delay = SimSettings.ALL_SPAWNS_RESPAWN_DELAY.value
			val now = server.tickCount
			spawns.indices.filter { it !in picks }.forEach { pendingRespawns.add(PendingRespawn(newLobby.id, now + delay + random.nextInt(delay / 2 + 1), it)) }
		}
		LOGGER.info("[HideonleafSim] Lobby #{} on {} ({}): {} Hideonleafs", lobbyCounter, serverName, reason, shulkers.size)
		shulkers.forEach { LOGGER.info("[HideonleafSim]   Hideonleaf spawn #{} at {}", it.spawnIndex, it.ground.above().toShortString()) }
	}

	private fun clearLobby(level: ServerLevel) {
		fight?.let { active ->
			active.bullet?.let { discardEntity(level, it.entityId) }
			fight = null
		}
		strayBullets.forEach { discardEntity(level, it.entityId) }
		strayBullets.clear()
		lobby?.shulkers?.forEach { discardEntity(level, it.entityId) }
		lobby = null
		pendingRespawns.clear()
	}

	/**
	 * A Hypixel-like Galatea server name: `mini` + 2–3 digits + 1–2 letters, never one already handed out this
	 * session, so a bot that remembers visited servers can hop indefinitely. With [SimSettings.REVISIT_CHANCE] it
	 * lands on an earlier server instead (not the current one), to exercise the "already visited" path.
	 */
	private fun nextGalateaServer(): String {
		val earlier = visitedServers.filter { it != serverName }
		if (earlier.isNotEmpty() && random.nextDouble() < SimSettings.REVISIT_CHANCE.value) {
			val name = earlier[random.nextInt(earlier.size)]
			LOGGER.info("[HideonleafSim] Revisiting already visited server {}", name)
			return name
		}
		while (true) {
			val digits = random.nextInt(10, 1000)
			val letters = (1..random.nextInt(1, 3)).map { SERVER_LETTERS[random.nextInt(SERVER_LETTERS.length)] }.joinToString("")
			val name = "mini$digits$letters"
			if (visitedServers.add(name)) return name
		}
	}

	/** [SimSettings.MIN_ACTIVE]..[SimSettings.MAX_ACTIVE], swapped if crossed. */
	private fun activeRange(): Pair<Int, Int> {
		val min = SimSettings.MIN_ACTIVE.value
		val max = SimSettings.MAX_ACTIVE.value
		return minOf(min, max) to maxOf(min, max)
	}

	fun requestWarp(player: ServerPlayer, target: WarpTarget) {
		val now = player.level().server.tickCount
		val delay = if (target == WarpTarget.HUB) SimSettings.WARP_HUB_DELAY.value else SimSettings.WARP_GALATEA_DELAY.value
		pendingWarps.removeIf { it.playerId == player.uuid }
		pendingWarps.add(PendingWarp(player.uuid, now + delay, target))
		player.sendSystemMessage(Component.literal("§7Warping..."))
		LOGGER.info("[HideonleafSim] {} requested /warp {} (in {} ticks)", player.plainTextName, target, delay)
	}

	private fun processWarps(server: MinecraftServer, now: Int) {
		if (pendingWarps.isEmpty()) return
		val due = pendingWarps.filter { now >= it.dueTick }
		pendingWarps.removeAll(due)
		for (warp in due) {
			val player = server.playerList.getPlayer(warp.playerId) ?: continue
			when (warp.target) {
				WarpTarget.GALATEA -> {
					startNewLobby(server, "/warp galatea")
					player.sendSystemMessage(Component.literal("§7Sending to server $serverName..."))
					AotvSimulation.teleport(player, TestWorld.landing)
					LocationBridge.publish(LocationBridge.Island.GALATEA, serverName)
				}
				WarpTarget.HUB -> {
					val level = server.overworld()
					clearLobby(level)
					serverName = HUB_SERVERS[random.nextInt(HUB_SERVERS.size)]
					island = LocationBridge.Island.HUB
					player.sendSystemMessage(Component.literal("§7Sending to server $serverName..."))
					AotvSimulation.teleport(player, TestWorld.hubLanding(level))
					LocationBridge.publish(LocationBridge.Island.HUB, serverName)
					LOGGER.info("[HideonleafSim] {} warped to the hub on {}", player.plainTextName, serverName)
				}
			}
		}
	}

	/** `/hlt lobby`: reshuffles shulkers and server name without moving the player. */
	fun newLobbyInPlace(server: MinecraftServer) {
		startNewLobby(server, "/hlt lobby")
		LocationBridge.publish(LocationBridge.Island.GALATEA, serverName)
	}

	// ── Respawn ─────────────────────────────────────────────────────────

	/** Queues an auto-respawn for an emptied spawn point when [SimSettings.AUTO_RESPAWN] is on. */
	private fun scheduleRespawn(current: Lobby, emptiedSpawn: Int, now: Int) {
		if (!SimSettings.AUTO_RESPAWN.value && !SimSettings.ALL_SPAWNS.value) return
		// With allSpawns the old entity must be gone (despawnDelay) before its spot is refilled.
		val delay = if (SimSettings.ALL_SPAWNS.value) maxOf(SimSettings.ALL_SPAWNS_RESPAWN_DELAY.value, SimSettings.DESPAWN_DELAY.value + 1) else SimSettings.RESPAWN_DELAY.value
		pendingRespawns.add(PendingRespawn(current.id, now + delay, emptiedSpawn))
		LOGGER.info("[HideonleafSim] Auto-respawn of a Hideonleaf in {} ticks", delay)
	}

	private fun processRespawns(level: ServerLevel, now: Int) {
		if (pendingRespawns.isEmpty()) return
		val current = lobby
		val rerolls = mutableListOf<PendingRespawn>()
		pendingRespawns.removeIf { respawn ->
			if (current == null || respawn.lobbyId != current.id) return@removeIf true
			if (now < respawn.dueTick) return@removeIf false
			if (SimSettings.ALL_SPAWNS.value && !spawnAllowed(respawn.avoidSpawn)) return@removeIf true
			if (SimSettings.ALL_SPAWNS.value && !allSpawnsRoll(respawn.avoidSpawn)) {
				rerolls.add(PendingRespawn(current.id, now + SimSettings.ALL_SPAWNS_RESPAWN_DELAY.value, respawn.avoidSpawn))
				return@removeIf true
			}
			val spawned = if (SimSettings.ALL_SPAWNS.value) spawnAtPoint(level, current, respawn.avoidSpawn) else spawnAtFreePoint(level, current, respawn.avoidSpawn)
			if (spawned == null) {
				LOGGER.info("[HideonleafSim] Auto-respawn skipped: no free spawn point")
			} else {
				LOGGER.info("[HideonleafSim] Auto-respawned Hideonleaf #{} at {}", spawned.spawnIndex, spawned.ground.above().toShortString())
			}
			true
		}
		pendingRespawns.addAll(rerolls)
	}

	/** Spawns a Hideonleaf exactly at spawn point [index] if it is free (allSpawns mode). */
	private fun spawnAtPoint(level: ServerLevel, current: Lobby, index: Int): ActiveShulker? {
		if (index !in spawns.indices || current.shulkers.any { it.spawnIndex == index }) return null
		val active = spawnShulker(level, index, spawns[index]) ?: return null
		current.shulkers.add(active)
		return active
	}

	/**
	 * allSpawns switched on mid-lobby: every empty spawn point not already waiting for its respawn rolls
	 * allSpawnsChance; a miss waits for the respawn delay and rolls again.
	 * Checked once a second, so caught Hideonleafs still wait for their respawn delay.
	 */
	private fun topUpAllSpawns(level: ServerLevel, now: Int) {
		if (!SimSettings.ALL_SPAWNS.value || now % 20 != 0 || island != LocationBridge.Island.GALATEA) return
		val current = lobby ?: return
		if (current.shulkers.size >= spawns.size) return
		var spawned = 0
		for (index in spawns.indices) {
			if (current.shulkers.any { it.spawnIndex == index }) continue
			if (pendingRespawns.any { it.lobbyId == current.id && it.avoidSpawn == index }) continue
			// Same rule as scheduleRespawn: the caught entity must be gone before its spot is refilled.
			if (despawnPending(current, index) || !spawnAllowed(index)) continue
			if (!allSpawnsRoll(index)) {
				pendingRespawns.add(PendingRespawn(current.id, now + SimSettings.ALL_SPAWNS_RESPAWN_DELAY.value, index))
				continue
			}
			if (spawnAtPoint(level, current, index) != null) spawned++
		}
		if (spawned > 0) LOGGER.info("[HideonleafSim] allSpawns: filled {} empty spawn points, {} active", spawned, current.shulkers.size)
	}

	/** allSpawns: whether spawn point [index] may hold a Hideonleaf at all ([SimSettings.ONLY_SPAWN]). */
	private fun spawnAllowed(index: Int): Boolean = SimSettings.ONLY_SPAWN.value < 0 || index == SimSettings.ONLY_SPAWN.value

	/** allSpawns roll for spawn point [index]: the single test spot always fills, otherwise allSpawnsChance. */
	private fun allSpawnsRoll(index: Int): Boolean =
		spawnAllowed(index) && (SimSettings.ONLY_SPAWN.value >= 0 || random.nextDouble() < SimSettings.ALL_SPAWNS_CHANCE.value)

	/** Whether the caught Hideonleaf of spawn point [index] in [current] is still waiting for its despawn. */
	private fun despawnPending(current: Lobby, index: Int): Boolean =
		pendingDespawns.any { it.lobbyId == current.id && it.spawnIndex == index }

	/**
	 * Spawns a Hideonleaf at a random unoccupied spawn point, preferring one other than [avoidSpawn]; with
	 * [skipPendingDespawns] a spot whose caught entity has not despawned yet counts as occupied.
	 */
	private fun spawnAtFreePoint(level: ServerLevel, current: Lobby, avoidSpawn: Int, skipPendingDespawns: Boolean = false): ActiveShulker? {
		val occupied = current.shulkers.mapTo(HashSet()) { it.spawnIndex }
		val free = spawns.indices.filter { it !in occupied && !(skipPendingDespawns && despawnPending(current, it)) }
		val preferred = free.filter { it != avoidSpawn }.ifEmpty { free }
		for (index in preferred.shuffled(random)) {
			val active = spawnShulker(level, index, spawns[index]) ?: continue
			current.shulkers.add(active)
			return active
		}
		return null
	}

	/**
	 * A lobby Hideonleaf whose chunk has its entities loaded but whose entity is gone (killed, discarded by hand)
	 * leaves the lobby and, with auto-respawn, comes back elsewhere.
	 */
	private fun checkVanishedShulkers(level: ServerLevel, now: Int) {
		if (now % VANISH_CHECK_INTERVAL != 0) return
		val current = lobby ?: return
		val vanished = current.shulkers.filter { active ->
			level.isPositionEntityTicking(active.ground.above()) && level.getEntity(active.entityId) == null &&
				pendingDespawns.none { it.entityId == active.entityId }
		}
		for (active in vanished) {
			current.shulkers.remove(active)
			entities.untrack(active.entityId)
			LOGGER.info("[HideonleafSim] Hideonleaf #{} at {} vanished", active.spawnIndex, active.ground.above().toShortString())
			scheduleRespawn(current, active.spawnIndex, now)
		}
	}

	/** `/hlt respawn`: refills the lobby to its rolled count (clamped to min/max active) right away. */
	fun refillLobby(server: MinecraftServer): String {
		val level = server.overworld()
		val current = lobby ?: return "§cNo Galatea lobby active (use /warp galatea)."
		pendingRespawns.clear()
		val (low, high) = activeRange()
		val goal = if (SimSettings.ALL_SPAWNS.value) spawns.size else minOf(spawns.size, current.target.coerceIn(low, high))
		var spawned = 0
		// With allSpawns the old entity must be gone before its spot is refilled (as in scheduleRespawn); topUpAllSpawns
		// fills those spots once they have despawned.
		while (current.shulkers.size < goal) {
			spawnAtFreePoint(level, current, -1, skipPendingDespawns = SimSettings.ALL_SPAWNS.value) ?: break
			spawned++
		}
		LOGGER.info("[HideonleafSim] /hlt respawn: {} Hideonleafs spawned, {} active", spawned, current.shulkers.size)
		return "§aRespawned $spawned Hideonleaf${if (spawned == 1) "" else "s"}; ${current.shulkers.size} active (goal $goal)."
	}

	/** `/hlt respawn nearest`: (re)spawns the Hideonleaf at the spawn point nearest to [player]. */
	fun respawnNearest(player: ServerPlayer): String {
		val level = player.level() as ServerLevel
		val current = lobby ?: return "§cNo Galatea lobby active (use /warp galatea)."
		val index = spawns.indices.minByOrNull { spawns[it].distToCenterSqr(player.position()) } ?: return "§cNo spawn points."
		val ground = spawns[index]
		current.shulkers.firstOrNull { it.spawnIndex == index || it.ground == ground }?.let { old ->
			if (fight?.shulker === old) resetFight(level, level.getEntity(old.entityId) as? Shulker, "Hideonleaf respawned by command")
			discardEntity(level, old.entityId)
			current.shulkers.remove(old)
		}
		val active = spawnShulker(level, index, ground) ?: return "§cCould not spawn the Hideonleaf."
		current.shulkers.add(active)
		val distance = Math.sqrt(ground.above().distToCenterSqr(player.position()))
		LOGGER.info("[HideonleafSim] Respawned Hideonleaf #{} at {} by command", index, ground.above().toShortString())
		return "§aHideonleaf #$index respawned at ${ground.above().toShortString()} (${"%.1f".format(distance)} blocks away)."
	}

	/** `/hlt tp nearest`: puts [player] on a standable block 2–4 blocks from the nearest Hideonleaf, facing it. */
	fun teleportNearest(player: ServerPlayer): String {
		val level = player.level() as ServerLevel
		val current = lobby ?: return "§cNo Galatea lobby active (use /warp galatea)."
		val target = current.shulkers.minByOrNull { it.center.distanceToSqr(player.position()) } ?: return "§cNo Hideonleafs in this lobby."
		val cell = target.ground.above()
		level.getChunk(cell.x shr 4, cell.z shr 4)
		var best: BlockPos? = null
		var bestScore = Double.MAX_VALUE
		for (dx in -TP_MAX_DISTANCE..TP_MAX_DISTANCE) {
			for (dz in -TP_MAX_DISTANCE..TP_MAX_DISTANCE) {
				val ring = maxOf(Math.abs(dx), Math.abs(dz))
				if (ring < TP_MIN_DISTANCE) continue
				for (dy in -2..2) {
					val feet = cell.offset(dx, dy, dz)
					if (!TestWorld.isStandable(level, feet)) continue
					// Prefer about three blocks away and level with the shell.
					val score = Math.abs(ring - 3) * 2.0 + Math.abs(dy)
					if (score < bestScore) {
						bestScore = score
						best = feet
					}
				}
			}
		}
		val feet = best?.let(Vec3::atBottomCenterOf) ?: Vec3(cell.x + 0.5, cell.y + 1.0, cell.z + 0.5)
		val eye = feet.add(0.0, player.eyeHeight.toDouble(), 0.0)
		val look = target.center.subtract(eye)
		val yaw = (Math.toDegrees(Math.atan2(-look.x, look.z))).toFloat()
		val pitch = (Math.toDegrees(-Math.atan2(look.y, Math.hypot(look.x, look.z)))).toFloat()
		player.teleportTo(level, feet.x, feet.y, feet.z, emptySet(), yaw, pitch, false)
		player.resetFallDistance()
		LOGGER.info("[HideonleafSim] {} teleported to {} next to Hideonleaf #{}", player.plainTextName, fmt(feet), target.spawnIndex)
		val where = if (best == null) " §e(on top: no free spot nearby)" else ""
		return "§aTeleported next to Hideonleaf #${target.spawnIndex} at ${cell.toShortString()}.$where"
	}

	// ── Shulkers ────────────────────────────────────────────────────────

	private fun spawnShulker(level: ServerLevel, spawnIndex: Int, ground: BlockPos): ActiveShulker? {
		val cell = ground.above()
		level.getChunk(cell.x shr 4, cell.z shr 4)
		val shulker = EntityTypes.SHULKER.create(level, EntitySpawnReason.COMMAND) ?: return null
		shulker.snapTo(cell.x + 0.5, cell.y.toDouble(), cell.z + 0.5, 0f, 0f)
		shulker.setNoAi(true)
		shulker.setPermanentlyInvulnerable(true)
		shulker.setPersistenceRequired()
		shulker.setSilent(true)
		shulker.addTag(SHULKER_TAG)
		entities.track(shulker.uuid)
		if (!level.addFreshEntity(shulker)) {
			entities.untrack(shulker.uuid)
			LOGGER.warn("[HideonleafSim] Could not spawn Hideonleaf at {}", cell.toShortString())
			return null
		}
		return ActiveShulker(spawnIndex, ground, shulker.uuid)
	}

	private fun setPeek(shulker: Shulker, amount: Int) {
		try {
			setRawPeekAmount?.invoke(shulker, amount)
		} catch (exception: ReflectiveOperationException) {
			LOGGER.warn("[HideonleafSim] Failed to set shulker peek", exception)
		}
	}

	/**
	 * The measured Hypixel open pin ([SimSettings.OPEN_PIN_INTERVAL]): a player whose feet are in the open shell's
	 * footprint, between a block below the closed top and just above the open top, is corrected back to the closed
	 * shell top (rotation kept) like the real server's position packets.
	 */
	private fun applyOpenPin(player: ServerPlayer, shulker: Shulker, current: Fight, now: Int) {
		val interval = SimSettings.OPEN_PIN_INTERVAL.value
		if (interval <= 0 || now < current.pinTick) return
		val closed = shulker.boundingBox.let { AABB(it.minX, it.minY, it.minZ, it.maxX, it.minY + 1.0, it.maxZ) }
		val open = openShellBox(shulker)
		val feet = player.position()
		val inFootprint = feet.x >= closed.minX && feet.x <= closed.maxX && feet.z >= closed.minZ && feet.z <= closed.maxZ
		if (!inFootprint || feet.y < closed.maxY - 1.5 || feet.y > open.maxY + 0.3) return
		current.pinTick = now + interval + random.nextInt(2)
		val destination = Vec3(feet.x, closed.maxY, feet.z)
		AotvSimulation.teleport(player, destination)
		current.pins++
		if (current.pins <= 3 || current.pins % 10 == 0) {
			LOGGER.info("[HideonleafSim] Open pin #{}: {} from {} back to the closed shell top {}", current.pins, player.plainTextName, fmt(feet), fmt(destination))
		}
	}

	/** Volume of the fully opened shell; opening while the player is inside it would push the player up. */
	private fun openShellBox(shulker: Shulker): AABB = Shulker.getProgressAabb(1f, Direction.UP, 1f, shulker.position())

	// ── Fight ───────────────────────────────────────────────────────────

	/**
	 * Measured on Hypixel: standing inside the shell never opens it. Once the player is on or above its top (the
	 * jump out of it, even mid-air) the shell opens at the next check, and checks run only every
	 * [SimSettings.TRIGGER_INTERVAL] ticks, so the delay after the jump varies; the shell then opens
	 * [SimSettings.OPEN_DELAY] ticks after arming (the round trip the client sees on Hypixel).
	 */
	private fun checkFightTriggers(server: MinecraftServer, level: ServerLevel, now: Int) {
		val current = lobby ?: return
		if (now % SimSettings.TRIGGER_INTERVAL.value != 0) return
		for (player in server.playerList.players) {
			if (player.isSpectator || player.level() != level) continue
			for (active in current.shulkers) {
				val shulker = level.getEntity(active.entityId) as? Shulker ?: continue
				if (!standsOn(player, shulker)) continue
				fight = Fight(active, player.uuid, now)
				LOGGER.info(
					"[HideonleafSim] Fight armed: {} on top of Hideonleaf spawn #{} at {} (feet {}, onGround {}) on {}",
					player.plainTextName, active.spawnIndex, active.ground.above().toShortString(), fmt(player.position()),
					player.onGround(), current.serverName,
				)
				if (SimSettings.TRIGGER_DEBUG.value) {
					player.sendSystemMessage(Component.literal(
						"§8[sim] §7Fight armed at #${active.spawnIndex} (tick $now, opens in ${SimSettings.OPEN_DELAY.value}, first bullet in ${SimSettings.OPEN_DELAY.value + SimSettings.FIRST_BULLET_DELAY.value} ticks)",
					))
				}
				return
			}
		}
	}

	/** Feet inside the shell's footprint and on or up to a jump above its closed top; inside the shell does not count. */
	private fun standsOn(player: ServerPlayer, shulker: Shulker): Boolean {
		val feet = player.position()
		val box = shulker.boundingBox
		return feet.x >= box.minX && feet.x <= box.maxX && feet.z >= box.minZ && feet.z <= box.maxZ &&
			feet.y >= box.maxY - TRIGGER_TOUCH_MARGIN && feet.y <= box.maxY + TRIGGER_ABOVE_MARGIN
	}

	private fun tickFight(server: MinecraftServer, level: ServerLevel, current: Fight, now: Int) {
		val player = server.playerList.getPlayer(current.playerId)
		val shulker = level.getEntity(current.shulker.entityId) as? Shulker
		if (player == null || shulker == null || player.level() != level) {
			resetFight(level, shulker, "player or Hideonleaf no longer present")
			return
		}
		val center = current.shulker.center
		val resetDistance = SimSettings.FIGHT_RESET_DISTANCE.value
		if (player.position().distanceTo(center) > resetDistance) {
			resetFight(level, shulker, "player moved more than $resetDistance blocks away")
			return
		}

		if (!current.opened) {
			if (now < current.openTick) return
			setPeek(shulker, SimSettings.OPEN_PEEK.value)
			current.opened = true
			LOGGER.info("[HideonleafSim] Hideonleaf #{} opened", current.shulker.spawnIndex)
		}
		applyOpenPin(player, shulker, current, now)

		val bullet = current.bullet
		if (bullet == null) {
			if (now >= current.nextBulletTick) launchBullet(level, shulker, player, current, now)
			return
		}
		val entity = level.getEntity(bullet.entityId)
		if (entity == null) {
			current.bullet = null
			resolveMiss(level, current, now, "bullet entity vanished")
			return
		}

		val lifetime = SimSettings.BULLET_LIFETIME.value
		if (now - bullet.launchTick >= lifetime) {
			entity.discard()
			current.bullet = null
			resolveMiss(level, current, now, "bullet expired after $lifetime ticks")
			return
		}

		if (bullet.deflected) {
			val hitDistance = SimSettings.RETURN_HIT_DISTANCE.value
			val returnDirection = bullet.returnDirection
			if (returnDirection != null) {
				// Optional model (deflectAlongLook): the bullet flies off along the look at the click.
				bullet.position = bullet.position.add(returnDirection.scale(SimSettings.RETURN_SPEED.value))
				placeBullet(entity, bullet.position)
				debugParticle(level, bullet.position, COLOR_BULLET_BACK)
				if (bullet.position.distanceTo(center) <= hitDistance) {
					registerHit(level, player, entity, current, now)
				} else if (bullet.position.distanceTo(bullet.returnStart) > bullet.returnStart.distanceTo(center) + PASS_MARGIN) {
					entity.discard()
					current.bullet = null
					resolveMiss(level, current, now, "deflected off target (look ${"%.1f".format(Math.toDegrees(acos(returnDirection.dot(center.subtract(bullet.returnStart).normalize()).coerceIn(-1.0, 1.0))))}° from the shulker)")
				}
				return
			}
			val toCenter = center.subtract(bullet.position)
			val distance = toCenter.length()
			if (distance > hitDistance) {
				bullet.position = bullet.position.add(toCenter.normalize().scale(minOf(SimSettings.RETURN_SPEED.value, distance)))
				placeBullet(entity, bullet.position)
				debugParticle(level, bullet.position, COLOR_BULLET_BACK)
			}
			if (bullet.position.distanceTo(center) <= hitDistance) {
				registerHit(level, player, entity, current, now)
			}
			return
		}

		bullet.position = bullet.position.add(bullet.direction.scale(SimSettings.BULLET_SPEED.value))
		placeBullet(entity, bullet.position)
		debugParticle(level, bullet.position, COLOR_BULLET_OUT)
		if (SimSettings.VERBOSE_LOG.value && (now - bullet.launchTick) % SimSettings.TRACE_INTERVAL.value == 0) {
			LOGGER.info(
				"[HideonleafSim] Bullet #{} at {}: {} blocks from the eyes, {} from the shulker, player feet {}",
				current.bulletsFired, fmt(bullet.position), "%.2f".format(bullet.position.distanceTo(player.eyePosition)),
				"%.2f".format(bullet.position.distanceTo(center)), fmt(player.position()),
			)
		}
		// Like Hypixel: a hit does a little damage and levitates (unless a Cow Helmet is worn); the bullet keeps flying
		// and can still be clicked back until it has passed the player.
		if (!bullet.hitPlayer && bulletHitsPlayer(entity, player)) {
			bullet.hitPlayer = true
			val damage = SimSettings.BULLET_DAMAGE.value.toFloat()
			// Hypixel bullets do not knock back: a damage source without an entity applies no knockback at all.
			if (damage > 0.0f) player.hurtServer(level, level.damageSources().generic(), damage)
			val effect = when {
				!SimSettings.LEVITATION_ON_HIT.value -> "levitation off in the sim settings"
				SkyblockItems.hasCowHelmet(player) -> "Cow Helmet, no levitation"
				else -> {
					player.addEffect(MobEffectInstance(MobEffects.LEVITATION, SimSettings.LEVITATION_TICKS.value))
					"levitation"
				}
			}
			LOGGER.info("[HideonleafSim] Bullet #{} hit the player at feet {} ({}, {} damage, health {})", current.bulletsFired, fmt(player.position()), effect, damage, player.health)
		}
		if (bullet.position.distanceTo(center) > player.eyePosition.distanceTo(center) + PASS_MARGIN) {
			entity.discard()
			current.bullet = null
			resolveMiss(level, current, now, "bullet flew past the player")
		}
	}

	private fun launchBullet(level: ServerLevel, shulker: Shulker, player: ServerPlayer, current: Fight, now: Int) {
		val start = current.shulker.center
		val target = player.eyePosition
		val offset = target.subtract(start)
		val direction = if (offset.lengthSqr() < 1.0E-6) Vec3(0.0, 1.0, 0.0) else offset.normalize()

		val entity = ShulkerBullet(EntityTypes.SHULKER_BULLET, level)
		entity.setOwner(shulker)
		entity.setNoGravity(true)
		entity.setDeltaMovement(Vec3.ZERO)
		entity.snapTo(start.x, start.y - entity.bbHeight / 2.0, start.z, 0f, 0f)
		entity.addTag(BULLET_TAG)
		entities.track(entity.uuid)
		if (!level.addFreshEntity(entity)) {
			entities.untrack(entity.uuid)
			current.nextBulletTick = now + SimSettings.NEXT_BULLET_DELAY.value
			LOGGER.warn("[HideonleafSim] Could not spawn a bullet; retrying in {} ticks", SimSettings.NEXT_BULLET_DELAY.value)
			return
		}
		current.bulletsFired++
		current.bullet = Bullet(entity.uuid, start, direction, now)
		LOGGER.info(
			"[HideonleafSim] Bullet #{} launched from {} toward {} (hits {}/{})",
			current.bulletsFired, fmt(start), fmt(target), current.hits, SimSettings.HITS_TO_WIN.value,
		)
	}

	/** Bullets are positioned by their box center; the entity position is the bottom center. */
	private fun placeBullet(entity: Entity, center: Vec3) {
		entity.setDeltaMovement(Vec3.ZERO)
		entity.setPos(center.x, center.y - entity.bbHeight / 2.0, center.z)
	}

	/** Hypixel lets the bullet reach the player: it only hits once its center is inside the player's box. */
	private fun bulletHitsPlayer(bullet: Entity, player: ServerPlayer): Boolean =
		player.boundingBox.contains(bullet.boundingBox.center)

	/** A missed bullet doesn't count; if the player is too far away by then the Hideonleaf closes again. */
	private fun resolveMiss(level: ServerLevel, current: Fight, now: Int, reason: String) {
		current.nextBulletTick = now + SimSettings.NEXT_BULLET_DELAY.value
		LOGGER.info("[HideonleafSim] Bullet #{} missed: {} (hits {}/{})", current.bulletsFired, reason, current.hits, SimSettings.HITS_TO_WIN.value)
		val player = level.server.playerList.getPlayer(current.playerId)
		val closeDistance = SimSettings.MISS_CLOSE_DISTANCE.value
		if (player == null || player.position().distanceTo(current.shulker.center) > closeDistance) {
			resetFight(level, level.getEntity(current.shulker.entityId) as? Shulker, "missed while more than $closeDistance blocks away")
		}
	}

	/**
	 * The deflected bullet reached the shulker. Below [SimSettings.HITS_TO_WIN] the rally goes on: the shulker throws
	 * the same bullet straight back toward the player's current eye position.
	 */
	private fun registerHit(level: ServerLevel, player: ServerPlayer, entity: Entity, current: Fight, now: Int) {
		current.hits++
		val hitsToWin = SimSettings.HITS_TO_WIN.value
		LOGGER.info("[HideonleafSim] Bullet #{} returned to the Hideonleaf: hit {}/{}", current.bulletsFired, current.hits, hitsToWin)
		if (current.hits < hitsToWin) {
			val start = current.shulker.center
			val target = player.eyePosition
			val offset = target.subtract(start)
			val direction = if (offset.lengthSqr() < 1.0E-6) Vec3(0.0, 1.0, 0.0) else offset.normalize()
			current.bullet = Bullet(entity.uuid, start, direction, now)
			placeBullet(entity, start)
			player.sendSystemMessage(Component.literal("§7Hideonleaf throws the bullet back!"))
			LOGGER.info("[HideonleafSim] Hideonleaf throws bullet #{} back toward {}", current.bulletsFired, fmt(target))
			return
		}
		entity.discard()
		entities.untrack(entity.uuid)
		current.bullet = null
		player.sendSystemMessage(Component.literal("§7Hideonleaf lost the fight..."))
		// Own random source: the seeded lobby random keeps its sequence (same lobbies as before for a seed).
		val shardDelay = Random.Default.nextInt(SimSettings.SHARD_MESSAGE_DELAY.value + 1)
		if (shardDelay == 0) {
			player.sendSystemMessage(Component.literal(SHARD_MESSAGE))
		} else {
			pendingMessages.add(PendingMessage(player.uuid, now + shardDelay, SHARD_MESSAGE))
			LOGGER.info("[HideonleafSim] Shard line for Hideonleaf #{} in {} ticks", current.shulker.spawnIndex, shardDelay)
		}
		val despawnDelay = SimSettings.DESPAWN_DELAY.value
		lobby?.let { activeLobby ->
			activeLobby.shulkers.remove(current.shulker)
			scheduleRespawn(activeLobby, current.shulker.spawnIndex, now)
		}
		pendingDespawns.add(PendingDespawn(current.shulker.entityId, now + despawnDelay, lobby?.id ?: -1, current.shulker.spawnIndex))
		fight = null
		LOGGER.info(
			"[HideonleafSim] Fight won by {}: Hideonleaf #{} caught after {} bullets; despawning in {} ticks",
			player.plainTextName, current.shulker.spawnIndex, current.bulletsFired, despawnDelay,
		)
		strayBullets.removeIf { stray -> discardEntity(level, stray.entityId); true }
	}

	/** Disarms the fight without a result; the shulker closes and can be triggered again. */
	private fun resetFight(level: ServerLevel, shulker: Shulker?, reason: String) {
		val current = fight ?: return
		current.bullet?.let { discardEntity(level, it.entityId) }
		if (shulker != null) setPeek(shulker, 0)
		fight = null
		LOGGER.info("[HideonleafSim] Fight at Hideonleaf #{} reset: {}", current.shulker.spawnIndex, reason)
	}

	/**
	 * Right-click on a bullet (server side). Returns true when the entity is a Hideonleaf bullet. With
	 * [SimSettings.INPUT_LATENCY] the click is judged when it "arrives", against where the bullet is by then.
	 */
	fun onBulletInteract(player: ServerPlayer, entity: Entity): Boolean {
		if (BULLET_TAG !in entity.entityTags()) return false
		val entityId = entity.uuid
		val held = SkyblockItems.skyblockId(player.mainHandItem).ifEmpty { player.mainHandItem.item.toString() }
		InputLatency.submit(player, "bullet click") { target, delay -> applyBulletClick(target, entityId, held, delay) }
		return true
	}

	/**
	 * Like Hypixel: a left click on the bullet (a right click only with rightClickDeflects; never the AOTV) deflects the incoming bullet while it is within
	 * [SimSettings.CLICK_RANGE] of the eyes and the player looks within [SimSettings.CLICK_CONE] of the shulker.
	 * Returns true when the click was taken as a deflect.
	 */
	fun onUseClick(player: ServerPlayer): Boolean {
		val current = fight ?: return false
		if (current.playerId != player.uuid) return false
		val bullet = current.bullet ?: return false
		if (bullet.deflected) return false
		val eye = player.eyePosition
		if (bullet.position.distanceTo(eye) > SimSettings.CLICK_RANGE.value) return false
		val toShulker = current.shulker.center.subtract(eye)
		if (toShulker.lengthSqr() > 1.0E-6) {
			val cos = (player.lookAngle.dot(toShulker.normalize())).coerceIn(-1.0, 1.0)
			if (Math.toDegrees(kotlin.math.acos(cos)) > SimSettings.CLICK_CONE.value) return false
		}
		val entityId = bullet.entityId
		val held = SkyblockItems.skyblockId(player.mainHandItem).ifEmpty { player.mainHandItem.item.toString() }
		InputLatency.submit(player, "bullet click") { target, delay -> applyBulletClick(target, entityId, held, delay) }
		return true
	}

	/** The server sees the click only when it arrives: reach and look are checked again against the bullet then. */
	private fun clickReaches(player: ServerPlayer, current: Fight, bullet: Bullet): Boolean {
		val eye = player.eyePosition
		if (bullet.position.distanceTo(eye) > SimSettings.CLICK_RANGE.value) return false
		val toShulker = current.shulker.center.subtract(eye)
		if (toShulker.lengthSqr() <= 1.0E-6) return true
		val cos = (player.lookAngle.dot(toShulker.normalize())).coerceIn(-1.0, 1.0)
		return Math.toDegrees(kotlin.math.acos(cos)) <= SimSettings.CLICK_CONE.value
	}

	private fun applyBulletClick(player: ServerPlayer, entityId: UUID, held: String, delay: Int) {
		val current = fight ?: return
		val bullet = current.bullet ?: return
		if (bullet.entityId != entityId || bullet.deflected) return
		if (delay > 0 && !clickReaches(player, current, bullet)) {
			LOGGER.info(
				"[HideonleafSim] {} click on bullet #{} arrived after {} ticks out of reach ({} blocks from the eyes, {} from the shulker): ignored",
				player.plainTextName, current.bulletsFired, delay, "%.2f".format(bullet.position.distanceTo(player.eyePosition)),
				"%.2f".format(bullet.position.distanceTo(current.shulker.center)),
			)
			return
		}
		val now = player.level().server.tickCount
		val center = current.shulker.center
		val distance = bullet.position.distanceTo(center)
		val tooEarly = SimSettings.TOO_EARLY_DISTANCE.value
		val lag = if (delay > 0) ", latency $delay ticks" else ""
		if (distance < tooEarly) {
			val toCenter = center.subtract(bullet.position)
			val direction = if (toCenter.lengthSqr() < 1.0E-6) bullet.direction.reverse() else toCenter.normalize()
			strayBullets.add(StrayBullet(bullet.entityId, bullet.position, direction, distance + STRAY_OVERSHOOT))
			current.bullet = null
			LOGGER.info(
				"[HideonleafSim] {} clicked bullet #{} too early ({} < {} blocks from the shulker, held {}{})",
				player.plainTextName, current.bulletsFired, "%.2f".format(distance), tooEarly, held, lag,
			)
			resolveMiss(player.level() as ServerLevel, current, now, "deflected too early, flew through the shulker")
		} else {
			bullet.deflected = true
			bullet.launchTick = now
			bullet.returnStart = bullet.position
			if (SimSettings.DEFLECT_ALONG_LOOK.value) bullet.returnDirection = player.lookAngle.normalize()
			val lookOff = Math.toDegrees(acos(player.lookAngle.normalize().dot(center.subtract(bullet.position).normalize()).coerceIn(-1.0, 1.0)))
			LOGGER.info(
				"[HideonleafSim] {} deflected bullet #{} at {} blocks from the shulker, {} from the eyes, look {}° off the shulker (held {}, feet {}{})",
				player.plainTextName, current.bulletsFired, "%.2f".format(distance),
				"%.2f".format(bullet.position.distanceTo(player.eyePosition)), "%.1f".format(lookOff), held, fmt(player.position()), lag,
			)
		}
	}

	private fun tickStrayBullets(level: ServerLevel) {
		if (strayBullets.isEmpty()) return
		val iterator = strayBullets.iterator()
		while (iterator.hasNext()) {
			val stray = iterator.next()
			val entity = level.getEntity(stray.entityId)
			if (entity == null || stray.remaining <= 0.0) {
				entity?.discard()
				entities.untrack(stray.entityId)
				iterator.remove()
				continue
			}
			val speed = SimSettings.RETURN_SPEED.value
			stray.position = stray.position.add(stray.direction.scale(speed))
			stray.remaining -= speed
			placeBullet(entity, stray.position)
			debugParticle(level, stray.position, COLOR_BULLET_STRAY)
		}
	}

	// ── Debug visuals ───────────────────────────────────────────────────

	/** One dust particle at a bullet's center when [SimSettings.BULLET_PARTICLES] is on. */
	private fun debugParticle(level: ServerLevel, center: Vec3, color: Int) {
		if (!SimSettings.BULLET_PARTICLES.value) return
		level.sendParticles(DustParticleOptions(color, 0.8f), center.x, center.y, center.z, 1, 0.0, 0.0, 0.0, 0.0)
	}

	/**
	 * Outlines the stand-on-top trigger zone of every Hideonleaf near a player: yellow idle, green while a player is
	 * in it (the next check arms the fight), red for the armed fight.
	 */
	private fun drawTriggerDebug(server: MinecraftServer, level: ServerLevel) {
		val current = lobby ?: return
		val players = server.playerList.players.filter { it.level() == level && !it.isSpectator }
		for (active in current.shulkers) {
			if (players.none { it.position().distanceTo(active.center) <= DEBUG_DRAW_RANGE }) continue
			val shulker = level.getEntity(active.entityId) as? Shulker ?: continue
			val box = shulker.boundingBox
			val zone = AABB(box.minX, box.maxY - TRIGGER_TOUCH_MARGIN, box.minZ, box.maxX, box.maxY + TRIGGER_ABOVE_MARGIN, box.maxZ)
			val color = when {
				fight?.shulker === active -> COLOR_TRIGGER_ARMED
				players.any { standsOn(it, shulker) } -> COLOR_TRIGGER_OCCUPIED
				else -> COLOR_TRIGGER_IDLE
			}
			outline(level, zone, color)
		}
	}

	private fun outline(level: ServerLevel, box: AABB, color: Int) {
		val particle = DustParticleOptions(color, 0.6f)
		val xs = doubleArrayOf(box.minX, box.maxX)
		val ys = doubleArrayOf(box.minY, box.maxY)
		val zs = doubleArrayOf(box.minZ, box.maxZ)
		fun edge(from: Vec3, to: Vec3) {
			val steps = maxOf(1, (from.distanceTo(to) / 0.25).toInt())
			for (i in 0..steps) {
				val point = from.lerp(to, i / steps.toDouble())
				level.sendParticles(particle, point.x, point.y, point.z, 1, 0.0, 0.0, 0.0, 0.0)
			}
		}
		for (y in ys) for (z in zs) edge(Vec3(box.minX, y, z), Vec3(box.maxX, y, z))
		for (x in xs) for (z in zs) edge(Vec3(x, box.minY, z), Vec3(x, box.maxY, z))
		for (x in xs) for (y in ys) edge(Vec3(x, y, box.minZ), Vec3(x, y, box.maxZ))
	}

	// ── Entity bookkeeping ──────────────────────────────────────────────

	private fun processDespawns(level: ServerLevel, now: Int) {
		if (pendingDespawns.isEmpty()) return
		pendingDespawns.removeIf { despawn ->
			if (now < despawn.dueTick) return@removeIf false
			discardEntity(level, despawn.entityId)
			true
		}
	}

	/** Sends due delayed chat lines; Hypixel delivers them wherever the player is by then (also after a warp). */
	private fun processMessages(server: MinecraftServer, now: Int) {
		if (pendingMessages.isEmpty()) return
		pendingMessages.removeIf { message ->
			if (now < message.dueTick) return@removeIf false
			server.playerList.getPlayer(message.playerId)?.sendSystemMessage(Component.literal(message.text))
			true
		}
	}

	/** Discards a loaded entity; an unloaded one becomes unknown and is discarded when it loads again. */
	private fun discardEntity(level: ServerLevel, id: UUID) = entities.discard(level, id)

	// ── Status ──────────────────────────────────────────────────────────

	fun statusLines(server: MinecraftServer): List<String> {
		val level = server.overworld()
		val lines = mutableListOf<String>()
		lines += "§6Hideonleaf sim §7— island §f$island§7, server §f${serverName.ifEmpty { "-" }}§7, lobby #$lobbyCounter, spawns ${spawns.size} (gen $spawnGeneration)"
		val current = lobby
		if (current == null) {
			lines += "§7No Galatea lobby active."
		} else {
			lines += "§7Active Hideonleafs: §f${current.shulkers.size}§7 (rolled ${current.target})"
			for (active in current.shulkers) {
				val entity = level.getEntity(active.entityId)
				val where = when {
					entity == null -> " (unloaded)"
					entity.blockPosition() != active.ground.above() -> " (moved to ${entity.blockPosition().toShortString()})"
					else -> ""
				}
				lines += "§7 #${active.spawnIndex} §f${active.ground.above().toShortString()}§7$where"
			}
		}
		val active = fight
		lines += if (active == null) {
			"§7Fight: none"
		} else {
			val bullet = active.bullet
			val bulletState = when {
				bullet == null -> "next bullet in ${maxOf(0, active.nextBulletTick - server.tickCount)} ticks"
				bullet.deflected -> "bullet #${active.bulletsFired} deflected"
				else -> "bullet #${active.bulletsFired} incoming"
			}
			"§7Fight: §f#${active.shulker.spawnIndex}§7, hits §f${active.hits}/${SimSettings.HITS_TO_WIN.value}§7, opened ${active.opened}, $bulletState"
		}
		val preset = SimSettings.matchingPreset()?.name ?: "custom (${SimSettings.changedSettings().size} changed)"
		lines += "§7Settings: §f$preset§7, pending respawns ${pendingRespawns.size}, delayed inputs ${InputLatency.pendingCount()}"
		return lines
	}

	private fun fmt(vec: Vec3): String = "(%.2f, %.2f, %.2f)".format(vec.x, vec.y, vec.z)
}
