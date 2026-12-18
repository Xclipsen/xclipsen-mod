package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.damagesource.DamageTypes
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemAttributeModifiers
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import java.util.EnumMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Crypt Ghouls and Golden Ghouls in the Graveyard crypts of the hub world, the way Hypixel shows them. Server thread.
 *
 * - Spots: [HubMap.CRYPT_GHOUL_SPOTS] and [HubMap.GOLDEN_GHOUL_SPOTS], checked against the terrain at server start
 *   (logged with why each was chosen); at most one mob per spot, [SimSettings.CRYPT_GHOUL_CAP] and
 *   [SimSettings.GOLDEN_GHOUL_CAP] per kind. A dead Crypt Ghoul's spot spawns again after its delay; Golden Ghouls roll
 *   [SimSettings.GOLDEN_GHOUL_CHANCE] after each delay (the first one spawns with the server start).
 * - Each mob is a persistent zombie without a name, in its kind's armor (no armor value) with its sword. The name is on
 *   a separate invisible marker armor stand spawned right after it (entity id + 1), moved onto it every tick
 *   [LABEL_GAP] above its head, showing the health scaled to Hypixel's numbers; it goes with the mob's death.
 * - Health: the real max health is the kind's hits times the farm sword's damage ([SkyblockItems.FARM_WEAPON_DAMAGE]),
 *   so a Crypt Ghoul dies after a few full sword hits; vanilla's half-second hurt cooldown stays.
 * - Only players (and `/kill`, the void) hurt the ghouls; their attacks hurt players only with [SimSettings.MOB_DAMAGE].
 * - Kills credited to a player add coins to the sidebar purse ([SimSidebar]).
 * - The crypt chunks are force-loaded while the server runs, so mobs and respawns keep going wherever the player is.
 */
object MobSimulation {
	const val MOB_TAG = "xclipsen_mobsim"
	const val NAMETAG_TAG = "xclipsen_mobsim_nametag"

	/** Height of the nametag stand's feet above the mob's head; the mod's label association expects about 0.35. */
	private const val LABEL_GAP = 0.35
	private const val SPAWN_CHECK_INTERVAL = 20
	private const val LEASH_CHECK_INTERVAL = 20
	private const val STATUS_INTERVAL = 600
	/** A mob this many leash radii from its spot (or this far below it) is put back instead of walking back. */
	private const val LEASH_TELEPORT_FACTOR = 3
	private const val LEASH_TELEPORT_DROP = 12
	/** Chunks within this many blocks of a spot are force-loaded. */
	private const val FORCE_LOAD_MARGIN = 24
	/** At most this many SPAWN/DEATH lines per second; the rest is counted and reported once. */
	private const val LOG_LINES_PER_SECOND = 12
	private const val LOG = "MobSim"

	/** Mob-type glyph for [SimSettings.MOB_TYPE_ICON] (Hypixel's icons are private-use characters of its font). */
	private const val MOB_TYPE_ICON = ""

	enum class Kind(
		val label: String,
		val level: Int,
		/** The nametag has an (empty) mob-type slot between level and name, i.e. two spaces: `[Lv30]  Crypt Ghoul`. */
		val typeSlot: Boolean,
		val armor: List<Item>,
		val weapon: Item,
	) {
		CRYPT_GHOUL(
			"Crypt Ghoul", 30, true,
			listOf(Items.CHAINMAIL_HELMET, Items.CHAINMAIL_CHESTPLATE, Items.CHAINMAIL_LEGGINGS, Items.CHAINMAIL_BOOTS), Items.IRON_SWORD,
		),
		GOLDEN_GHOUL(
			"Golden Ghoul", 60, false,
			listOf(Items.GOLDEN_HELMET, Items.GOLDEN_CHESTPLATE, Items.GOLDEN_LEGGINGS, Items.GOLDEN_BOOTS), Items.GOLDEN_SWORD,
		),
		;

		val hits: Int get() = if (this == CRYPT_GHOUL) SimSettings.CRYPT_GHOUL_HITS.value else SimSettings.GOLDEN_GHOUL_HITS.value
		val displayHealth: Int get() = if (this == CRYPT_GHOUL) SimSettings.CRYPT_GHOUL_HEALTH.value else SimSettings.GOLDEN_GHOUL_HEALTH.value
		val cap: Int get() = if (this == CRYPT_GHOUL) SimSettings.CRYPT_GHOUL_CAP.value else SimSettings.GOLDEN_GHOUL_CAP.value
		val respawnDelay: Int get() = if (this == CRYPT_GHOUL) SimSettings.CRYPT_GHOUL_RESPAWN_DELAY.value else SimSettings.GOLDEN_GHOUL_RESPAWN_DELAY.value
		val coins: Int get() = if (this == CRYPT_GHOUL) SimSettings.CRYPT_GHOUL_COINS.value else SimSettings.GOLDEN_GHOUL_COINS.value
	}

	private val ARMOR_SLOTS = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

	private class Spot(val index: Int, val kind: Kind, val point: HubMap.Point, val cell: BlockPos) {
		/** Server tick from which a Crypt Ghoul spot may spawn again. */
		var readyTick = 0
	}

	private class ActiveMob(
		val spot: Spot, val mobId: UUID, val nametagId: UUID, val entityId: Int, val spawnTick: Int,
		val realMax: Float, val displayMax: Int,
	) {
		var hits = 0
		var shownHealth = -1
		var lastPos: Vec3 = Vec3.atBottomCenterOf(spot.cell)
	}

	private val entities = SimEntities(LOG, MOB_TAG, NAMETAG_TAG)
	private var spots: List<Spot> = emptyList()
	private val active = LinkedHashMap<UUID, ActiveMob>()
	private val forcedChunks = mutableListOf<Long>()
	private var random = Random(TestWorld.SEED)
	private var started = false
	private var goldenNextRoll = 0
	private var firstGolden = true
	private var logWindowTick = 0
	private var logLinesInWindow = 0
	private var suppressedLines = 0

	/** Kills per kind and kills credited to a player this session; read by the AutoTest scenarios from the client thread. */
	private val kills = EnumMap<Kind, AtomicInteger>(Kind::class.java).apply { Kind.entries.forEach { put(it, AtomicInteger()) } }
	private val creditedKills = AtomicInteger()

	/** Living ghouls per kind as of the last spawn check, for other threads. */
	@Volatile
	private var aliveSnapshot = IntArray(Kind.entries.size)

	fun kills(kind: Kind): Int = kills.getValue(kind).get()

	/** Any thread: living ghouls of [kind], at most a second old. */
	fun alive(kind: Kind): Int = aliveSnapshot[kind.ordinal]

	fun creditedKills(): Int = creditedKills.get()

	// ── Lifecycle ───────────────────────────────────────────────────────

	fun onServerStarted(server: MinecraftServer) {
		if (!TestWorld.isHub) return
		val level = server.overworld()
		random = Random(TestWorld.SEED)
		spots = resolveSpots(level)
		forceLoad(level)
		started = true
		LOGGER.info("[{}] {} spots ({} Crypt Ghoul, {} Golden Ghoul), {} chunks force-loaded", LOG, spots.size,
			spots.count { it.kind == Kind.CRYPT_GHOUL }, spots.count { it.kind == Kind.GOLDEN_GHOUL }, forcedChunks.size)
	}

	/** Before the final save: the world (and a template made from it) keeps no ghouls, nametags or forced chunks. */
	fun onServerStopping(server: MinecraftServer) {
		if (!started) return
		val level = server.overworld()
		clearAll(level, "server stopping", log = false)
		for (packed in forcedChunks) level.setChunkForced(ChunkPos.getX(packed), ChunkPos.getZ(packed), false)
		forcedChunks.clear()
	}

	fun onServerStopped() {
		spots = emptyList()
		active.clear()
		forcedChunks.clear()
		entities.clear()
		started = false
		goldenNextRoll = 0
		firstGolden = true
		logWindowTick = 0
		logLinesInWindow = 0
		suppressedLines = 0
		kills.values.forEach { it.set(0) }
		creditedKills.set(0)
		aliveSnapshot = IntArray(Kind.entries.size)
	}

	fun onEntityLoad(entity: Entity) {
		if (TestWorld.isHub) entities.onLoad(entity)
	}

	/** Settings changed: mobs off clears them, a new leash applies to the living ones. */
	fun applySettings(server: MinecraftServer) {
		if (!started) return
		val level = server.overworld()
		if (!SimSettings.MOBS.value) {
			if (active.isNotEmpty()) clearAll(level, "mobs switched off", log = true)
			return
		}
		for (mob in active.values) (level.getEntity(mob.mobId) as? Zombie)?.setHomeTo(mob.spot.cell, SimSettings.MOB_LEASH.value)
	}

	// ── Tick ────────────────────────────────────────────────────────────

	fun tick(server: MinecraftServer) {
		if (!started) return
		val level = server.overworld()
		val now = server.tickCount
		entities.discardStale(level)
		if (now - logWindowTick >= 20) {
			if (suppressedLines > 0) LOGGER.info("[{}] {} SPAWN/DEATH lines suppressed", LOG, suppressedLines)
			logWindowTick = now
			logLinesInWindow = 0
			suppressedLines = 0
		}
		tickMobs(level, now)
		if (now % SPAWN_CHECK_INTERVAL == 0) {
			checkVanished(level, now)
			if (SimSettings.MOBS.value) spawnDue(level, now)
			aliveSnapshot = IntArray(Kind.entries.size) { index -> active.values.count { it.spot.kind.ordinal == index } }
		}
		if (now % STATUS_INTERVAL == 0) LOGGER.info("[{}] STATUS {}", LOG, statusSummary(server))
	}

	/** Nametags follow their mob and show its health; leash and aggression. */
	private fun tickMobs(level: ServerLevel, now: Int) {
		val aggressive = SimSettings.MOBS_AGGRESSIVE.value
		val leash = SimSettings.MOB_LEASH.value
		val leashCheck = now % LEASH_CHECK_INTERVAL == 0
		for (mob in active.values) {
			val zombie = level.getEntity(mob.mobId) as? Zombie ?: continue
			if (zombie.isDeadOrDying) continue
			mob.lastPos = zombie.position()
			val stand = level.getEntity(mob.nametagId) as? ArmorStand
			if (stand != null) {
				stand.setPos(zombie.x, zombie.boundingBox.maxY + LABEL_GAP, zombie.z)
				val shown = shownHealth(zombie, mob)
				if (shown != mob.shownHealth) {
					mob.shownHealth = shown
					stand.customName = nametag(mob.spot.kind, shown, mob.displayMax)
				}
			}
			if (!aggressive && zombie.target != null) zombie.target = null
			if (leashCheck) keepNearSpot(zombie, mob, leash)
		}
	}

	/**
	 * Ghouls stay on their spot: one that chased a player far away (or fell) is put back, one without a target that
	 * strayed beyond the leash or out of the farm template ([HubMap.CRYPT_BOXES]) walks back.
	 */
	private fun keepNearSpot(zombie: Zombie, mob: ActiveMob, leash: Int) {
		val home = Vec3.atBottomCenterOf(mob.spot.cell)
		val distance = zombie.position().distanceTo(home)
		if (distance > leash * LEASH_TELEPORT_FACTOR || zombie.y < home.y - LEASH_TELEPORT_DROP) {
			zombie.navigation.stop()
			zombie.target = null
			zombie.teleportTo(home.x, home.y, home.z)
			zombie.resetFallDistance()
			LOGGER.info("[{}] {} {} put back to its spot from {} blocks away", LOG, mob.spot.kind.label, mob.spot.point.name, "%.1f".format(distance))
			return
		}
		if (zombie.target != null || !zombie.navigation.isDone) return
		if (distance > leash + 2 || !HubMap.inCryptTemplate(zombie.blockPosition())) zombie.navigation.moveTo(home.x, home.y, home.z, 1.0)
	}

	/** A mob whose chunk is loaded but whose entity is gone (discarded, converted) frees its spot like a death. */
	private fun checkVanished(level: ServerLevel, now: Int) {
		val vanished = active.values.filter { mob ->
			level.getEntity(mob.mobId) == null && level.isPositionEntityTicking(BlockPos.containing(mob.lastPos))
		}
		for (mob in vanished) {
			active.remove(mob.mobId)
			entities.untrack(mob.mobId)
			entities.discard(level, mob.nametagId)
			freeSpot(mob.spot, now)
			LOGGER.info("[{}] VANISH {} {} id={} after {} ticks", LOG, mob.spot.kind.label, mob.spot.point.name, mob.entityId, now - mob.spawnTick)
		}
	}

	private fun spawnDue(level: ServerLevel, now: Int) {
		val occupied = active.values.mapTo(HashSet()) { it.spot.index }
		// Crypt Ghouls: free, ready spots up to the cap, in random order.
		var crypt = active.values.count { it.spot.kind == Kind.CRYPT_GHOUL }
		val cryptCap = Kind.CRYPT_GHOUL.cap
		if (crypt < cryptCap) {
			val free = spots.filter { it.kind == Kind.CRYPT_GHOUL && it.index !in occupied && now >= it.readyTick }.shuffled(random)
			for (spot in free) {
				if (crypt >= cryptCap) break
				if (spawn(level, spot, now) != null) crypt++
			}
		}
		// Golden Ghouls: one roll per delay while below the cap.
		val golden = active.values.count { it.spot.kind == Kind.GOLDEN_GHOUL }
		if (golden < Kind.GOLDEN_GHOUL.cap && now >= goldenNextRoll) {
			val free = spots.filter { it.kind == Kind.GOLDEN_GHOUL && it.index !in occupied }
			if (free.isNotEmpty() && (firstGolden || random.nextDouble() < SimSettings.GOLDEN_GHOUL_CHANCE.value)) {
				if (spawn(level, free[random.nextInt(free.size)], now) != null) firstGolden = false
			} else {
				goldenNextRoll = now + Kind.GOLDEN_GHOUL.respawnDelay
			}
		}
	}

	private fun freeSpot(spot: Spot, now: Int) {
		if (spot.kind == Kind.CRYPT_GHOUL) {
			spot.readyTick = now + spot.kind.respawnDelay
		} else {
			goldenNextRoll = maxOf(goldenNextRoll, now + spot.kind.respawnDelay)
		}
	}

	// ── Spots ───────────────────────────────────────────────────────────

	/** Checks every spot against the terrain; a spot that is not standable moves to the nearest standable cell nearby. */
	private fun resolveSpots(level: ServerLevel): List<Spot> {
		val result = mutableListOf<Spot>()
		val candidates = HubMap.CRYPT_GHOUL_SPOTS.map { Kind.CRYPT_GHOUL to it } + HubMap.GOLDEN_GHOUL_SPOTS.map { Kind.GOLDEN_GHOUL to it }
		for ((kind, point) in candidates) {
			val wanted = point.cell
			val cell = if (TestWorld.isStandable(level, wanted)) wanted else TestWorld.findStandable(level, wanted, 3, 3)
			if (cell == null) {
				LOGGER.warn("[{}] spot {} {} at {}: not standable in this terrain and nothing nearby; skipped", LOG, kind.label, point.name, wanted.toShortString())
				continue
			}
			val moved = if (cell != wanted) " (moved from ${wanted.toShortString()}: the terrain differs)" else ""
			if (!HubMap.inCryptTemplate(cell)) LOGGER.warn("[{}] spot {} at {} lies outside the farm template boxes", LOG, point.name, cell.toShortString())
			LOGGER.info("[{}] spot #{} {} {} at {}: {}{}", LOG, result.size, kind.label, point.name, cell.toShortString(), point.note, moved)
			result += Spot(result.size, kind, point, cell)
		}
		return result
	}

	private fun forceLoad(level: ServerLevel) {
		if (spots.isEmpty()) return
		val minX = (spots.minOf { it.cell.x } - FORCE_LOAD_MARGIN) shr 4
		val maxX = (spots.maxOf { it.cell.x } + FORCE_LOAD_MARGIN) shr 4
		val minZ = (spots.minOf { it.cell.z } - FORCE_LOAD_MARGIN) shr 4
		val maxZ = (spots.maxOf { it.cell.z } + FORCE_LOAD_MARGIN) shr 4
		for (x in minX..maxX) {
			for (z in minZ..maxZ) {
				level.setChunkForced(x, z, true)
				forcedChunks += ChunkPos.pack(x, z)
			}
		}
	}

	// ── Mobs ────────────────────────────────────────────────────────────

	private fun spawn(level: ServerLevel, spot: Spot, now: Int): ActiveMob? {
		val kind = spot.kind
		val cell = spot.cell
		level.getChunk(cell.x shr 4, cell.z shr 4)
		val zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND) ?: return null
		zombie.snapTo(cell.x + 0.5, cell.y.toDouble(), cell.z + 0.5, random.nextFloat() * 360f, 0f)
		zombie.setPersistenceRequired()
		zombie.addTag(MOB_TAG)
		for ((slot, item) in ARMOR_SLOTS.zip(kind.armor)) zombie.setItemSlot(slot, gear(item))
		zombie.setItemSlot(EquipmentSlot.MAINHAND, gear(kind.weapon))
		for (slot in EquipmentSlot.entries) zombie.setDropChance(slot, 0f)
		val realMax = (kind.hits * SkyblockItems.FARM_WEAPON_DAMAGE).toFloat()
		zombie.getAttribute(Attributes.MAX_HEALTH)?.baseValue = realMax.toDouble()
		zombie.getAttribute(Attributes.ARMOR)?.baseValue = 0.0
		zombie.getAttribute(Attributes.SPAWN_REINFORCEMENTS_CHANCE)?.baseValue = 0.0
		zombie.health = realMax
		zombie.setHomeTo(cell, SimSettings.MOB_LEASH.value)
		entities.track(zombie.uuid)
		if (!level.addFreshEntity(zombie)) {
			entities.untrack(zombie.uuid)
			LOGGER.warn("[{}] Could not spawn a {} at {}", LOG, kind.label, cell.toShortString())
			return null
		}

		val displayMax = kind.displayHealth
		val stand = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND)
		if (stand == null) {
			entities.discard(level, zombie.uuid)
			return null
		}
		stand.snapTo(zombie.x, zombie.boundingBox.maxY + LABEL_GAP, zombie.z, 0f, 0f)
		stand.isInvisible = true
		stand.setNoGravity(true)
		stand.setPermanentlyInvulnerable(true)
		stand.setSilent(true)
		// Marker: no hitbox, so the name can never be hit or block a click (ArmorStand.setMarker is private).
		val flags = stand.entityData.get(ArmorStand.DATA_CLIENT_FLAGS).toInt()
		stand.entityData.set(ArmorStand.DATA_CLIENT_FLAGS, (flags or ArmorStand.CLIENT_FLAG_MARKER).toByte())
		stand.customName = nametag(kind, displayMax, displayMax)
		stand.isCustomNameVisible = true
		stand.addTag(NAMETAG_TAG)
		entities.track(stand.uuid)
		if (!level.addFreshEntity(stand)) {
			entities.untrack(stand.uuid)
			entities.discard(level, zombie.uuid)
			LOGGER.warn("[{}] Could not spawn the nametag of a {} at {}", LOG, kind.label, cell.toShortString())
			return null
		}

		val mob = ActiveMob(spot, zombie.uuid, stand.uuid, zombie.id, now, realMax, displayMax)
		mob.shownHealth = displayMax
		active[zombie.uuid] = mob
		logEvent(
			"SPAWN {} {} id={} at {} health {}/{} shown {}",
			kind.label, spot.point.name, zombie.id, fmt(zombie.position()), "%.0f".format(realMax), "%.0f".format(realMax), grouped(displayMax),
		)
		return mob
	}

	/** Armor and weapons of the ghouls: look only (no armor value), never break or drop. */
	private fun gear(item: Item): ItemStack = ItemStack(item).apply {
		set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
		set(DataComponents.UNBREAKABLE, net.minecraft.util.Unit.INSTANCE)
	}

	private fun shownHealth(zombie: LivingEntity, mob: ActiveMob): Int {
		if (zombie.health >= mob.realMax) return mob.displayMax
		return kotlin.math.ceil(zombie.health / mob.realMax * mob.displayMax).toInt().coerceIn(0, mob.displayMax)
	}

	/**
	 * Hypixel's nametag, e.g. `§8[§7Lv30§8]  §cCrypt Ghoul §a2,000§f/§a2,000§c❤`; without codes `[Lv30]  Crypt Ghoul
	 * 2,000/2,000❤` (the empty mob-type slot leaves two spaces) or `[Lv60] Golden Ghoul 45,000/45,000❤`.
	 */
	fun nametagText(kind: Kind, health: Int, max: Int): String {
		val slot = when {
			SimSettings.MOB_TYPE_ICON.value -> " §2$MOB_TYPE_ICON "
			kind.typeSlot -> "  "
			else -> " "
		}
		val ratio = if (max > 0) health.toDouble() / max else 0.0
		val color = when {
			ratio > 0.5 -> "§a"
			ratio > 0.25 -> "§e"
			else -> "§c"
		}
		return "§8[§7Lv${kind.level}§8]$slot§c${kind.label} $color${health(health)}§f/§a${health(max)}§c❤"
	}

	private fun nametag(kind: Kind, health: Int, max: Int): Component = Component.literal(nametagText(kind, health, max))

	private fun health(value: Int): String = if (SimSettings.SHORT_HEALTH.value) short(value) else grouped(value)

	/** 950, 1.3k, 45k, 1.2M: the short form of some Hypixel nametags. */
	private fun short(value: Int): String = when {
		value < 1_000 -> value.toString()
		value < 10_000 -> trimmed(value / 1_000.0) + "k"
		value < 1_000_000 -> "${value / 1_000}k"
		value < 10_000_000 -> trimmed(value / 1_000_000.0) + "M"
		else -> "${value / 1_000_000}M"
	}

	private fun trimmed(value: Double): String = "%.1f".format(Locale.ROOT, value).removeSuffix(".0")

	private fun grouped(value: Int): String = "%,d".format(Locale.ROOT, value)

	private fun grouped(value: Long): String = "%,d".format(Locale.ROOT, value)

	// ── Damage and death ────────────────────────────────────────────────

	/**
	 * Part of the sim's `ALLOW_DAMAGE`: ghouls only take damage from players, `/kill` and the void (no fall, drowning or
	 * cramming deaths), and hurt players only with [SimSettings.MOB_DAMAGE].
	 */
	fun allowDamage(entity: Entity, source: DamageSource): Boolean {
		if (!TestWorld.isHub) return true
		if (MOB_TAG in entity.entityTags()) {
			return source.entity is ServerPlayer || source.`is`(DamageTypes.GENERIC_KILL) || source.`is`(DamageTypes.FELL_OUT_OF_WORLD)
		}
		if (entity is ServerPlayer && source.entity?.let { MOB_TAG in it.entityTags() } == true) return SimSettings.MOB_DAMAGE.value
		return true
	}

	/** True while a Cleave hit goes out ([onAllowedDamage]): its own hits cleave nothing. */
	private var cleaving = false

	/**
	 * After the sim's `ALLOW_DAMAGE` let a hit through: with [SimSettings.CLEAVE_RADIUS] a player's hit on a Crypt Ghoul
	 * (one its hurt cooldown lets in) hits every other Crypt Ghoul within the radius with the same damage, like Hypixel's
	 * Cleave (its share of the damage is simplified to the full hit). Golden Ghouls are neither cleaved nor cleave.
	 */
	fun onAllowedDamage(entity: Entity, source: DamageSource, amount: Float) {
		val radius = SimSettings.CLEAVE_RADIUS.value
		if (!started || cleaving || radius <= 0.0 || source.entity !is ServerPlayer) return
		val hit = active[entity.uuid] ?: return
		if (hit.spot.kind != Kind.CRYPT_GHOUL || (entity as? LivingEntity)?.let { it.invulnerableTime > 10 } == true) return
		val level = entity.level() as? ServerLevel ?: return
		val neighbours = active.values.mapNotNull { mob ->
			if (mob === hit || mob.spot.kind != Kind.CRYPT_GHOUL) return@mapNotNull null
			(level.getEntity(mob.mobId) as? LivingEntity)?.takeIf { it.isAlive && it.distanceTo(entity) <= radius }
		}
		if (neighbours.isEmpty()) return
		cleaving = true
		try {
			neighbours.forEach { it.hurtServer(level, source, amount) }
		} finally {
			cleaving = false
		}
		logEvent("CLEAVE {} id={} hit {} neighbour(s) within {} blocks", hit.spot.kind.label, hit.entityId, neighbours.size, radius)
	}

	/** `ServerLivingEntityEvents.AFTER_DAMAGE` (not called for the killing hit). */
	fun onDamaged(entity: LivingEntity, source: DamageSource) {
		if (!started) return
		val mob = active[entity.uuid] ?: return
		if (source.entity is ServerPlayer) mob.hits++
	}

	/** `ServerLivingEntityEvents.AFTER_DEATH`: the nametag goes, the spot frees, a player's kill pays coins. */
	fun onDeath(entity: LivingEntity, source: DamageSource) {
		if (!started) return
		val mob = active.remove(entity.uuid) ?: return
		val level = entity.level() as? ServerLevel ?: return
		val now = level.server.tickCount
		entities.discard(level, mob.nametagId)
		entities.untrack(mob.mobId)
		freeSpot(mob.spot, now)
		val kind = mob.spot.kind
		kills.getValue(kind).incrementAndGet()
		val killer = source.entity as? ServerPlayer ?: entity.getLastHurtByPlayer() as? ServerPlayer
		val hits = mob.hits + if (source.entity is ServerPlayer) 1 else 0
		var reward = ""
		if (killer != null) {
			creditedKills.incrementAndGet()
			val coins = kind.coins
			val purse = SimSidebar.addCoins(killer, coins)
			reward = ", +$coins coins, purse ${grouped(purse)}"
			SlayerSimulation.onCreditedKill(killer)
		}
		logEvent(
			"DEATH {} {} id={} at {} after {} ticks, {} hits, killer {}{}",
			kind.label, mob.spot.point.name, mob.entityId, fmt(entity.position()), now - mob.spawnTick, hits,
			killer?.plainTextName ?: "none", reward,
		)
	}

	private fun clearAll(level: ServerLevel, reason: String, log: Boolean) {
		val now = level.server.tickCount
		for (mob in active.values) {
			entities.discard(level, mob.mobId)
			entities.discard(level, mob.nametagId)
			freeSpot(mob.spot, now)
		}
		if (log && active.isNotEmpty()) LOGGER.info("[{}] Cleared {} ghouls ({})", LOG, active.size, reason)
		active.clear()
	}

	// ── Commands ────────────────────────────────────────────────────────

	/** `/hlt mobs respawn`: every ghoul goes and the spots fill again right away (delays and the Golden roll skipped). */
	fun respawnAll(server: MinecraftServer): String {
		if (!started) return "§cNo hub mobs in this world."
		val level = server.overworld()
		clearAll(level, "/hlt mobs respawn", log = true)
		spots.forEach { it.readyTick = 0 }
		goldenNextRoll = 0
		firstGolden = true
		if (SimSettings.MOBS.value) spawnDue(level, server.tickCount)
		return "§aGhouls respawned: §f${active.size}§a alive."
	}

	/** `/hlt mobs clear`: every ghoul goes; spots refill after their delays (unless mobs are off). */
	fun clear(server: MinecraftServer): String {
		if (!started) return "§cNo hub mobs in this world."
		val count = active.size
		clearAll(server.overworld(), "/hlt mobs clear", log = true)
		return "§eRemoved $count ghouls; they come back after their respawn delays."
	}

	/** `/hlt mobs spawn <kind>`: one ghoul at the free spot of that kind nearest to [player], ignoring cap and delay. */
	fun spawnNearest(player: ServerPlayer, kind: Kind): String {
		if (!started) return "§cNo hub mobs in this world."
		val level = player.level() as ServerLevel
		val occupied = active.values.mapTo(HashSet()) { it.spot.index }
		val spot = spots.filter { it.kind == kind && it.index !in occupied }.minByOrNull { it.cell.distToCenterSqr(player.position()) }
			?: return "§eEvery ${kind.label} spot is taken."
		val mob = spawn(level, spot, level.server.tickCount) ?: return "§cCould not spawn the ${kind.label}."
		return "§a${kind.label} spawned at ${spot.point.name} ${spot.cell.toShortString()} (id ${mob.entityId})."
	}

	fun statusLines(server: MinecraftServer): List<String> {
		if (!started) return listOf("§7No hub mobs in this world.")
		val level = server.overworld()
		val now = server.tickCount
		val lines = mutableListOf("§6Hub mobs §7— ${statusSummary(server)}")
		for (mob in active.values) {
			val zombie = level.getEntity(mob.mobId) as? Zombie
			val where = zombie?.let { "${fmt(it.position())}, health ${"%.0f".format(it.health)}/${"%.0f".format(mob.realMax)}, target ${it.target?.name?.string ?: "-"}" } ?: "unloaded"
			lines += "§7 ${mob.spot.kind.label} §f${mob.spot.point.name}§7 id ${mob.entityId}: $where, ${(now - mob.spawnTick) / 20} s old"
		}
		val waiting = spots.filter { it.kind == Kind.CRYPT_GHOUL && it.readyTick > now }.joinToString { "${it.point.name} ${(it.readyTick - now) / 20} s" }
		if (waiting.isNotEmpty()) lines += "§7Crypt spots waiting: $waiting"
		lines += "§7Next Golden Ghoul roll: ${if (goldenNextRoll > now) "in ${(goldenNextRoll - now) / 20} s" else "due"}"
		return lines
	}

	private fun statusSummary(server: MinecraftServer): String {
		val crypt = active.values.count { it.spot.kind == Kind.CRYPT_GHOUL }
		val golden = active.values.count { it.spot.kind == Kind.GOLDEN_GHOUL }
		val purse = server.playerList.players.firstOrNull()?.let { grouped(SimSidebar.purse(it.uuid)) } ?: "-"
		return "alive Crypt Ghoul $crypt/${Kind.CRYPT_GHOUL.cap} Golden Ghoul $golden/${Kind.GOLDEN_GHOUL.cap}, " +
			"kills Crypt Ghoul ${kills(Kind.CRYPT_GHOUL)} Golden Ghoul ${kills(Kind.GOLDEN_GHOUL)}, credited ${creditedKills()}, purse $purse"
	}

	// ── Logging ─────────────────────────────────────────────────────────

	private fun logEvent(format: String, vararg args: Any?) {
		if (logLinesInWindow >= LOG_LINES_PER_SECOND) {
			suppressedLines++
			return
		}
		logLinesInWindow++
		LOGGER.info("[$LOG] $format", *args)
	}

	private fun fmt(vec: Vec3): String = "(%.2f, %.2f, %.2f)".format(Locale.ROOT, vec.x, vec.y, vec.z)

	private val LOGGER = TestWorld.LOGGER
}
