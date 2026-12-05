package de.xclipsen.testmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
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
import kotlin.random.Random

/**
 * Server-side Hideonleaf simulation: spawn points, lobbies (fake server names), the shulker fight with its
 * hand-moved bullets, and the delayed `/warp` lobby hops. Everything runs on the server thread.
 */
object HideonleafSimulation {
	const val SHULKER_TAG = "xclipsen_hideonleaf"
	const val BULLET_TAG = "xclipsen_hideonleaf_bullet"

	private val GALATEA_SERVERS = listOf("mini11A", "mini22B", "mini33C", "mini44D")
	private val HUB_SERVERS = listOf("mega7B", "mega12C")

	private const val SPAWNS_FILE = "xclipsen_hideonleaf_spawns.json"

	/** Shulker cells seen on Hypixel Galatea with `/xclipsen dev hideonleaf scan` (2026-12-05); the ground is the block below. */
	private val HYPIXEL_SHULKER_CELLS = listOf(
		BlockPos(-532, 121, 41), BlockPos(-542, 114, -32), BlockPos(-542, 122, -12), BlockPos(-549, 116, -33),
		BlockPos(-578, 126, 24), BlockPos(-582, 117, -46), BlockPos(-590, 122, -51), BlockPos(-596, 112, -39),
		BlockPos(-601, 113, 14), BlockPos(-634, 115, 53), BlockPos(-660, 97, 62), BlockPos(-677, 120, 64),
		BlockPos(-698, 102, 31), BlockPos(-562, 121, -3), BlockPos(-563, 108, 18), BlockPos(-592, 95, 39),
		BlockPos(-594, 119, -47), BlockPos(-596, 113, 23),
	)
	private const val SPAWN_COUNT = 24
	private const val SPAWN_MIN_SPACING = 32
	private const val SPAWN_MAX_ATTEMPTS = 4000
	private const val MIN_STORED_SPAWNS = 8
	private const val SPAWN_SCAN_TOP_Y = 200
	private const val SPAWN_SCAN_BOTTOM_Y = 20
	private const val LOOK_SPAWN_RANGE = 32.0
	private const val MIN_ACTIVE_SHULKERS = 3
	private const val MAX_ACTIVE_SHULKERS = 6

	private const val HITS_TO_WIN = 3
	private const val BULLET_DELAY_TICKS = 30
	/** Measured on Hypixel: the first bullet leaves about 50 ticks after the 10-tick opening. */
	private const val FIRST_BULLET_DELAY_TICKS = 60
	/** Hypixel opens a Hideonleaf to peek 50 (half open); the client animates it at 0.05 per tick. */
	private const val OPEN_PEEK = 50
	/** A bullet that is this much farther from the shulker than the player has flown past them. */
	private const val PASS_MARGIN = 3.0
	/** Measured on Hypixel: about 0.20 blocks per tick both ways. */
	private const val BULLET_SPEED = 0.2
	private const val DEFLECTED_SPEED = 0.2
	private const val BULLET_LIFETIME_TICKS = 200
	/** A click while the bullet is still this close to the shulker sends it straight through the shell. */
	private const val TOO_EARLY_DISTANCE = 1.5
	private const val RETURN_HIT_DISTANCE = 0.8
	private const val STRAY_OVERSHOOT = 4.0
	private const val LEVITATION_TICKS = 60
	private const val FIGHT_RESET_DISTANCE = 24.0
	private const val MISS_CLOSE_DISTANCE = 10.0
	private const val TRACE_INTERVAL_TICKS = 5
	private const val TRIGGER_CHECK_INTERVAL = 10
	private const val TRIGGER_TOUCH_MARGIN = 0.05
	/** A jump out of the shell peaks 1.25 above its top. */
	private const val TRIGGER_ABOVE_MARGIN = 1.3
	private const val DESPAWN_DELAY_TICKS = 20
	private const val WARP_HUB_DELAY_TICKS = 20
	private const val WARP_GALATEA_DELAY_TICKS = 40

	private val LOGGER = TestWorld.LOGGER
	private val GSON = GsonBuilder().setPrettyPrinting().create()

	private val setRawPeekAmount: Method? = runCatching {
		Shulker::class.java.getDeclaredMethod("setRawPeekAmount", Int::class.javaPrimitiveType).apply { isAccessible = true }
	}.onFailure { LOGGER.warn("[HideonleafSim] Shulker.setRawPeekAmount not accessible; shulkers will stay closed", it) }.getOrNull()

	enum class WarpTarget { HUB, GALATEA }

	private class ActiveShulker(val spawnIndex: Int, val ground: BlockPos, val entityId: UUID) {
		val center: Vec3 get() = Vec3.atCenterOf(ground.above())
	}

	private class Lobby(val serverName: String, val shulkers: MutableList<ActiveShulker>)

	private class Bullet(val entityId: UUID, var position: Vec3, val direction: Vec3, var launchTick: Int) {
		var deflected = false
		var hitPlayer = false
	}

	private class Fight(val shulker: ActiveShulker, val playerId: UUID, val armedTick: Int) {
		var opened = false
		var hits = 0
		var bulletsFired = 0
		var nextBulletTick = armedTick + FIRST_BULLET_DELAY_TICKS
		var bullet: Bullet? = null
	}

	/** A bullet deflected too early: it flies through the shulker and vanishes, it no longer affects the fight. */
	private class StrayBullet(val entityId: UUID, var position: Vec3, val direction: Vec3, var remaining: Double)

	private class PendingWarp(val playerId: UUID, val dueTick: Int, val target: WarpTarget)

	private class PendingDespawn(val entityId: UUID, val dueTick: Int)

	private var spawns: List<BlockPos> = emptyList()
	private var spawnGeneration = 0
	private var lobby: Lobby? = null
	private var fight: Fight? = null
	private var serverName = ""
	private var island: LocationBridge.Island = LocationBridge.Island.GALATEA
	private var lobbyCounter = 0
	private var random = Random(TestWorld.SEED)
	private val strayBullets = mutableListOf<StrayBullet>()
	private val pendingWarps = mutableListOf<PendingWarp>()
	private val pendingDespawns = mutableListOf<PendingDespawn>()

	/** UUIDs of tagged entities this session spawned; anything else tagged that loads is a leftover. */
	private val knownEntities = HashSet<UUID>()
	private val staleEntities = mutableListOf<UUID>()

	// ── Lifecycle ───────────────────────────────────────────────────────

	fun onServerStarted(server: MinecraftServer) {
		if (!TestWorld.active) return
		random = Random(TestWorld.SEED)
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
		knownEntities.clear()
		staleEntities.clear()
	}

	fun onPlayerJoin(player: ServerPlayer) {
		if (!TestWorld.active) return
		val server = player.level().server
		if (lobby == null || island != LocationBridge.Island.GALATEA) startNewLobby(server, "player join")
		SkyblockItems.giveKit(player)
		AotvSimulation.setMana(player, AotvSimulation.MAX_MANA)
		AotvSimulation.teleport(player, TestWorld.galateaLanding)
		LocationBridge.publish(LocationBridge.Island.GALATEA, serverName)
		LOGGER.info("[HideonleafSim] {} joined Galatea on {}", player.plainTextName, serverName)
	}

	/** Leftover Hideonleaf entities from earlier sessions/lobbies are discarded on the next tick. */
	fun onEntityLoad(entity: Entity) {
		if (!TestWorld.active || entity.uuid in knownEntities) return
		val tags = entity.entityTags()
		if (SHULKER_TAG in tags || BULLET_TAG in tags) staleEntities.add(entity.uuid)
	}

	fun tick(server: MinecraftServer) {
		if (!TestWorld.active) return
		val level = server.overworld()
		val now = server.tickCount
		discardStaleEntities(level)
		processWarps(server, now)
		AotvSimulation.tick(server)
		if (fight == null) checkFightTriggers(server, level, now)
		fight?.let { tickFight(server, level, it, now) }
		tickStrayBullets(level)
		processDespawns(level, now)
	}

	// ── Spawn points ────────────────────────────────────────────────────

	fun regenerateSpawns(server: MinecraftServer) {
		loadOrGenerateSpawns(server, regenerate = true)
		startNewLobby(server, "spawns regenerated")
		LocationBridge.publish(island, serverName)
	}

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
		serverName = GALATEA_SERVERS[random.nextInt(GALATEA_SERVERS.size)]
		island = LocationBridge.Island.GALATEA
		val count = minOf(spawns.size, random.nextInt(MIN_ACTIVE_SHULKERS, MAX_ACTIVE_SHULKERS + 1))
		val picks = spawns.indices.shuffled(random).take(count)
		val shulkers = picks.mapNotNull { index -> spawnShulker(level, index, spawns[index]) }.toMutableList()
		lobby = Lobby(serverName, shulkers)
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
	}

	fun requestWarp(player: ServerPlayer, target: WarpTarget) {
		val now = player.level().server.tickCount
		val delay = if (target == WarpTarget.HUB) WARP_HUB_DELAY_TICKS else WARP_GALATEA_DELAY_TICKS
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
					AotvSimulation.teleport(player, TestWorld.galateaLanding)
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
		knownEntities.add(shulker.uuid)
		if (!level.addFreshEntity(shulker)) {
			knownEntities.remove(shulker.uuid)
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

	/** Volume of the fully opened shell; opening while the player is inside it would push the player up. */
	private fun openShellBox(shulker: Shulker): AABB = Shulker.getProgressAabb(1f, Direction.UP, 1f, shulker.position())

	// ── Fight ───────────────────────────────────────────────────────────

	/**
	 * Measured on Hypixel: standing inside the shell never opens it. Once the player is on or above its top (the
	 * jump out of it, even mid-air) the shell opens at the next check, and checks run only every
	 * [TRIGGER_CHECK_INTERVAL] ticks, so the delay after the jump varies (5–11 ticks recorded).
	 */
	private fun checkFightTriggers(server: MinecraftServer, level: ServerLevel, now: Int) {
		val current = lobby ?: return
		if (now % TRIGGER_CHECK_INTERVAL != 0) return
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
		if (player.position().distanceTo(center) > FIGHT_RESET_DISTANCE) {
			resetFight(level, shulker, "player moved more than ${FIGHT_RESET_DISTANCE.toInt()} blocks away")
			return
		}

		if (!current.opened) {
			setPeek(shulker, OPEN_PEEK)
			current.opened = true
			LOGGER.info("[HideonleafSim] Hideonleaf #{} opened", current.shulker.spawnIndex)
		}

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

		if (now - bullet.launchTick >= BULLET_LIFETIME_TICKS) {
			entity.discard()
			current.bullet = null
			resolveMiss(level, current, now, "bullet expired after $BULLET_LIFETIME_TICKS ticks")
			return
		}

		if (bullet.deflected) {
			val toCenter = center.subtract(bullet.position)
			val distance = toCenter.length()
			if (distance > RETURN_HIT_DISTANCE) {
				bullet.position = bullet.position.add(toCenter.normalize().scale(minOf(DEFLECTED_SPEED, distance)))
				placeBullet(entity, bullet.position)
			}
			if (bullet.position.distanceTo(center) <= RETURN_HIT_DISTANCE) {
				registerHit(level, player, entity, current, now)
			}
			return
		}

		bullet.position = bullet.position.add(bullet.direction.scale(BULLET_SPEED))
		placeBullet(entity, bullet.position)
		if ((now - bullet.launchTick) % TRACE_INTERVAL_TICKS == 0) {
			LOGGER.info(
				"[HideonleafSim] Bullet #{} at {}: {} blocks from the eyes, {} from the shulker, player feet {}",
				current.bulletsFired, fmt(bullet.position), "%.2f".format(bullet.position.distanceTo(player.eyePosition)),
				"%.2f".format(bullet.position.distanceTo(center)), fmt(player.position()),
			)
		}
		// Like Hypixel: a hit only levitates (unless a Cow Helmet is worn); the bullet keeps flying and can still be
		// clicked back until it has passed the player.
		if (!bullet.hitPlayer && bulletHitsPlayer(entity, player)) {
			bullet.hitPlayer = true
			val protected = SkyblockItems.hasCowHelmet(player)
			if (!protected) player.addEffect(MobEffectInstance(MobEffects.LEVITATION, LEVITATION_TICKS))
			LOGGER.info(
				"[HideonleafSim] Bullet #{} hit the player at feet {} ({})",
				current.bulletsFired, fmt(player.position()), if (protected) "Cow Helmet, no levitation" else "levitation",
			)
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
		knownEntities.add(entity.uuid)
		if (!level.addFreshEntity(entity)) {
			knownEntities.remove(entity.uuid)
			current.nextBulletTick = now + BULLET_DELAY_TICKS
			LOGGER.warn("[HideonleafSim] Could not spawn a bullet; retrying in {} ticks", BULLET_DELAY_TICKS)
			return
		}
		current.bulletsFired++
		current.bullet = Bullet(entity.uuid, start, direction, now)
		LOGGER.info(
			"[HideonleafSim] Bullet #{} launched from {} toward {} (hits {}/{})",
			current.bulletsFired, fmt(start), fmt(target), current.hits, HITS_TO_WIN,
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
		current.nextBulletTick = now + BULLET_DELAY_TICKS
		LOGGER.info("[HideonleafSim] Bullet #{} missed: {} (hits {}/{})", current.bulletsFired, reason, current.hits, HITS_TO_WIN)
		val player = level.server.playerList.getPlayer(current.playerId)
		if (player == null || player.position().distanceTo(current.shulker.center) > MISS_CLOSE_DISTANCE) {
			resetFight(level, level.getEntity(current.shulker.entityId) as? Shulker, "missed while more than ${MISS_CLOSE_DISTANCE.toInt()} blocks away")
		}
	}

	/**
	 * The deflected bullet reached the shulker. Below [HITS_TO_WIN] the rally goes on: the shulker throws the same
	 * bullet straight back toward the player's current eye position.
	 */
	private fun registerHit(level: ServerLevel, player: ServerPlayer, entity: Entity, current: Fight, now: Int) {
		current.hits++
		LOGGER.info("[HideonleafSim] Bullet #{} returned to the Hideonleaf: hit {}/{}", current.bulletsFired, current.hits, HITS_TO_WIN)
		if (current.hits < HITS_TO_WIN) {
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
		knownEntities.remove(entity.uuid)
		current.bullet = null
		player.sendSystemMessage(Component.literal("§7Hideonleaf lost the fight..."))
		player.sendSystemMessage(Component.literal("§aYou caught §fx3 §aHideonleaf Shards!"))
		lobby?.shulkers?.remove(current.shulker)
		pendingDespawns.add(PendingDespawn(current.shulker.entityId, now + DESPAWN_DELAY_TICKS))
		fight = null
		LOGGER.info(
			"[HideonleafSim] Fight won by {}: Hideonleaf #{} caught after {} bullets; despawning in {} ticks",
			player.plainTextName, current.shulker.spawnIndex, current.bulletsFired, DESPAWN_DELAY_TICKS,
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

	/** Right-click on a bullet (server side). Returns true when the entity is a Hideonleaf bullet. */
	fun onBulletInteract(player: ServerPlayer, entity: Entity): Boolean {
		if (BULLET_TAG !in entity.entityTags()) return false
		val current = fight ?: return true
		val bullet = current.bullet ?: return true
		if (bullet.entityId != entity.uuid || bullet.deflected) return true
		val now = player.level().server.tickCount
		val center = current.shulker.center
		val distance = bullet.position.distanceTo(center)
		val held = SkyblockItems.skyblockId(player.mainHandItem).ifEmpty { player.mainHandItem.item.toString() }
		if (distance < TOO_EARLY_DISTANCE) {
			val toCenter = center.subtract(bullet.position)
			val direction = if (toCenter.lengthSqr() < 1.0E-6) bullet.direction.reverse() else toCenter.normalize()
			strayBullets.add(StrayBullet(bullet.entityId, bullet.position, direction, distance + STRAY_OVERSHOOT))
			current.bullet = null
			LOGGER.info(
				"[HideonleafSim] {} right-clicked bullet #{} too early ({} < {} blocks from the shulker, held {})",
				player.plainTextName, current.bulletsFired, "%.2f".format(distance), TOO_EARLY_DISTANCE, held,
			)
			resolveMiss(player.level() as ServerLevel, current, now, "deflected too early, flew through the shulker")
		} else {
			bullet.deflected = true
			bullet.launchTick = now
			LOGGER.info(
				"[HideonleafSim] {} deflected bullet #{} at {} blocks from the shulker, {} from the eyes (held {}, feet {})",
				player.plainTextName, current.bulletsFired, "%.2f".format(distance),
				"%.2f".format(bullet.position.distanceTo(player.eyePosition)), held, fmt(player.position()),
			)
		}
		return true
	}

	private fun tickStrayBullets(level: ServerLevel) {
		if (strayBullets.isEmpty()) return
		val iterator = strayBullets.iterator()
		while (iterator.hasNext()) {
			val stray = iterator.next()
			val entity = level.getEntity(stray.entityId)
			if (entity == null || stray.remaining <= 0.0) {
				entity?.discard()
				knownEntities.remove(stray.entityId)
				iterator.remove()
				continue
			}
			stray.position = stray.position.add(stray.direction.scale(DEFLECTED_SPEED))
			stray.remaining -= DEFLECTED_SPEED
			placeBullet(entity, stray.position)
		}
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

	private fun discardStaleEntities(level: ServerLevel) {
		if (staleEntities.isEmpty()) return
		for (id in staleEntities) {
			level.getEntity(id)?.let {
				it.discard()
				LOGGER.info("[HideonleafSim] Discarded leftover {} at {}", it.type.toShortString(), it.blockPosition().toShortString())
			}
		}
		staleEntities.clear()
	}

	/** Discards a loaded entity; an unloaded one becomes unknown and is discarded when it loads again. */
	private fun discardEntity(level: ServerLevel, id: UUID) {
		level.getEntity(id)?.discard()
		knownEntities.remove(id)
	}

	// ── Status ──────────────────────────────────────────────────────────

	fun statusLines(server: MinecraftServer): List<String> {
		val level = server.overworld()
		val lines = mutableListOf<String>()
		lines += "§6Hideonleaf sim §7— island §f$island§7, server §f${serverName.ifEmpty { "-" }}§7, lobby #$lobbyCounter, spawns ${spawns.size} (gen $spawnGeneration)"
		val current = lobby
		if (current == null) {
			lines += "§7No Galatea lobby active."
		} else {
			lines += "§7Active Hideonleafs: §f${current.shulkers.size}"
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
			"§7Fight: §f#${active.shulker.spawnIndex}§7, hits §f${active.hits}/$HITS_TO_WIN§7, opened ${active.opened}, $bulletState"
		}
		return lines
	}

	private fun fmt(vec: Vec3): String = "(%.2f, %.2f, %.2f)".format(vec.x, vec.y, vec.z)
}
