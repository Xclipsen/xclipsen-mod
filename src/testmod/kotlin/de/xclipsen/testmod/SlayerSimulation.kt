package de.xclipsen.testmod

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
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
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemAttributeModifiers
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import java.util.EnumMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Revenant Horror slayer quests in the hub world, as far as the bot's part 3 needs them (`docs/spot-farming.md`,
 * "Revenant slayer"; facts and their certainty in the research notes). Server thread, except [summary].
 *
 * - **Maddox**: `/call maddox` (or `/call slayer`) rings and answers with an `[OPEN MENU]` chat link whose click event
 *   runs `/cb <uuid>`; that opens the `Slayer` menu (Revenant Horror at slot 10, Auto-Slayer 28), then `Revenant
 *   Horror` (tiers at 11–15 with "Cost to start" and "Click to slay!"), then `Confirm` (slot 11). Confirm takes the
 *   cost from the sidebar purse and starts the quest with Hypixel's chat lines. A slain boss's XP is claimed by
 *   opening the menu (`SLAYER QUEST COMPLETE!`, uncertain on Hypixel). [SimSettings.SLAYER_MADDOX_NAME] off leaves
 *   `/call maddox` unanswered, so the bot must fall back to `/call slayer`.
 * - **Quest**: Crypt and Golden Ghoul kills credited to the player fill the Combat XP bar on the sidebar
 *   ([SimSettings.SLAYER_KILLS] kills); from tier 3 a kill may spawn the player's miniboss with `SLAYER MINIBOSS!`.
 *   A full bar spawns the boss beside the player: a zombie with three marker stands (name with tier and scaled
 *   health, `MM:SS` timer, `<name>'s SLAYER BOSS`). It chases the player; when the timer runs out the quest fails.
 * - **Tier 5**: every [SimSettings.SLAYER_TNT_INTERVAL] ticks a circle of terracotta replaces the floor under the
 *   player and "explodes" after [SimSettings.SLAYER_TNT_FUSE] ticks (a hit when the player still stands on it); every
 *   [SimSettings.SLAYER_BOOM_INTERVAL] ticks the boss stops with a `Boom!` stand above it and "explodes" 5 s later
 *   (a hit within [BOOM_RADIUS] blocks). Hits only count; they do no damage.
 * - **Another player's quest** ([SimSettings.SLAYER_FOREIGN]): with each quest of the player a boss owned by [RIVAL]
 *   and a miniboss without a chat line stand still at crypt spots nearby. Player hits on them are counted (the bot
 *   must have none) and do nothing. Vanilla's sword sweep (Hypixel has none) never hurts a slayer mob; it is counted
 *   apart.
 * - **Auto-Slayer** ([SimSettings.SLAYER_AUTO]): a killed boss completes the quest and the next one starts after 2 s,
 *   paid from the "bank" (`Took … coins from your bank for auto-slayer...`).
 */
object SlayerSimulation {
	const val MOB_TAG = "xclipsen_slayersim"
	const val STAND_TAG = "xclipsen_slayersim_stand"
	/** Owner of the other player's boss. */
	const val RIVAL = "SimRival"

	private const val LOG = "SlayerSim"
	private const val LABEL_GAP = 0.35
	private const val STAND_STEP = 0.3
	private const val LINK_TICKS = 600
	private const val MENU_DELAY = 3
	private const val START_DELAY = 10
	private const val AUTO_SLAYER_DELAY = 40
	private const val TARGET_INTERVAL = 20
	private const val LOST_DISTANCE = 40.0
	private const val BOOM_FUSE = 100
	private const val BOOM_RADIUS = 7.0
	private const val BOOM_HEIGHT = 3.0
	private const val MINI_HITS = 4
	private const val MINI_XP_KILLS = 3
	private const val MINI_LIFETIME = 2_400

	private val TIER_LEVELS = intArrayOf(7, 50, 120, 217, 377)
	private val TIER_HEALTH = longArrayOf(500, 20_000, 400_000, 1_500_000, 10_000_000)
	private val TIER_COST = longArrayOf(2_000, 7_500, 20_000, 50_000, 100_000)
	private val TIER_XP = longArrayOf(150, 1_440, 2_400, 4_800, 6_000)
	private val NUMERALS = listOf("I", "II", "III", "IV", "V")

	/** Minibosses per tier (3–5) with level and shown health. */
	private class MiniKind(val name: String, val level: Int, val health: Long)

	private val MINIS = mapOf(
		3 to listOf(MiniKind("Revenant Sycophant", 114, 24_000)),
		4 to listOf(MiniKind("Revenant Champion", 165, 90_000), MiniKind("Deformed Revenant", 260, 360_000)),
		5 to listOf(MiniKind("Atoned Champion", 600, 600_000), MiniKind("Atoned Revenant", 700, 2_400_000)),
	)

	/** What the sim counts, read by the AutoTest summary. */
	enum class Stat(val label: String) {
		CALLS("calls"), ANSWERS("answers"), LINKS("menu links"), STALE_LINKS("stale links"), MENUS("menus"),
		WRONG_CLICKS("wrong clicks"), AUTO_SLAYER_CLICKS("auto-slayer clicks"), QUESTS("quests"), CLAIMS("claims"),
		BOSSES("bosses"), BOSS_KILLS("boss kills"), FAILS("failed"), MINIS("minis"), MINI_KILLS("mini kills"),
		FOREIGN_HITS("hits on the other player's mobs"), SWEEPS("sweep hits ignored"), TNT("tnt circles"), TNT_HITS("tnt hits"), BOOMS("booms"),
		BOOM_HITS("boom hits"),
	}

	private enum class Phase { GRINDING, BOSS, SLAIN }

	private class SlayerMob(
		val mobId: UUID, val entityId: Int, val label: String, val level: Int, val boss: Boolean, val ownerId: UUID?,
		val tier: Int, val realMax: Float, val displayMax: Long, var spawnTick: Int,
	) {
		/** Name stand first, then (bosses) timer and owner stands. */
		val stands = mutableListOf<UUID>()
		var shown = -1L
		var timerShown = -1
		var nextTnt = 0
		var nextBoom = 0
		var boomStand: UUID? = null
		var boomAt = 0
		val own: Boolean get() = ownerId != null
	}

	private class Quest(val playerId: UUID, val tier: Int, val startTick: Int) {
		var phase = Phase.GRINDING
		/** The other player's mobs for this quest are still to come (once the player is near the crypt spots). */
		var foreignPending = SimSettings.SLAYER_FOREIGN.value
		var xp = 0L
		var boss: SlayerMob? = null
		val total: Long get() = TIER_XP[tier - 1]
	}

	private class Circle(val playerId: UUID, val center: BlockPos, val radius: Int, val placed: Map<BlockPos, Pair<BlockState, BlockState>>, val explodeTick: Int)

	private class Scheduled(val tick: Int, val action: (MinecraftServer) -> Unit)

	private class Link(val playerId: UUID, val untilTick: Int)

	private val entities = SimEntities(LOG, MOB_TAG, STAND_TAG)
	private val mobs = LinkedHashMap<UUID, SlayerMob>()
	private val quests = HashMap<UUID, Quest>()
	private val links = HashMap<String, Link>()
	/** The entity each player attacked directly, and in which server tick ([onAttack]). */
	private val directAttacks = HashMap<UUID, Pair<UUID, Int>>()
	private val scheduled = mutableListOf<Scheduled>()
	private var circle: Circle? = null
	private var random = Random(TestWorld.SEED + 5)
	private var started = false
	private val stats = EnumMap<Stat, AtomicInteger>(Stat::class.java).apply { Stat.entries.forEach { put(it, AtomicInteger()) } }
	private val coinsSpent = AtomicLong()

	fun count(stat: Stat): Int = stats.getValue(stat).get()

	/** Any thread: the run's counters in one line. */
	fun summary(): String = Stat.entries.joinToString(", ") { "${it.label} ${count(it)}" } + ", coins spent ${"%,d".format(Locale.ROOT, coinsSpent.get())}"

	private fun bump(stat: Stat) = stats.getValue(stat).incrementAndGet()

	// ── Lifecycle ───────────────────────────────────────────────────────

	fun onServerStarted(server: MinecraftServer) {
		if (!TestWorld.isHub) return
		random = Random(TestWorld.SEED + 5)
		started = true
	}

	/** Before the final save: no slayer mobs, stands or circle blocks stay in the world (or a template made from it). */
	fun onServerStopping(server: MinecraftServer) {
		if (!started) return
		val level = server.overworld()
		restoreCircle(level)
		for (mob in mobs.values.toList()) removeMob(level, mob)
	}

	fun onServerStopped() {
		mobs.clear()
		quests.clear()
		links.clear()
		directAttacks.clear()
		scheduled.clear()
		circle = null
		entities.clear()
		started = false
		stats.values.forEach { it.set(0) }
		coinsSpent.set(0)
	}

	fun onEntityLoad(entity: Entity) {
		if (TestWorld.isHub) entities.onLoad(entity)
	}

	// ── Tick ────────────────────────────────────────────────────────────

	fun tick(server: MinecraftServer) {
		if (!started) return
		val level = server.overworld()
		val now = server.tickCount
		entities.discardStale(level)
		if (scheduled.isNotEmpty()) {
			val due = scheduled.filter { it.tick <= now }
			scheduled.removeAll(due)
			due.forEach { it.action(server) }
		}
		links.entries.removeIf { it.value.untilTick < now }
		if (now % 20 == 0) {
			for (quest in quests.values) {
				if (!quest.foreignPending) continue
				val player = server.playerList.getPlayer(quest.playerId) ?: continue
				if (spawnForeign(level, player, quest.tier, now)) quest.foreignPending = false
			}
		}
		for (mob in mobs.values.toList()) tickMob(level, mob, now)
		circle?.takeIf { now >= it.explodeTick }?.let { explodeCircle(level, it) }
	}

	private fun tickMob(level: ServerLevel, mob: SlayerMob, now: Int) {
		val zombie = level.getEntity(mob.mobId) as? Zombie
		if (zombie == null || zombie.isDeadOrDying) return
		// Name, timer and owner stand above the head, each a step higher.
		for ((index, standId) in mob.stands.withIndex()) {
			(level.getEntity(standId) as? ArmorStand)?.setPos(zombie.x, zombie.boundingBox.maxY + LABEL_GAP + index * STAND_STEP, zombie.z)
		}
		val shown = shownHealth(zombie, mob)
		if (shown != mob.shown) {
			mob.shown = shown
			standName(level, mob.stands.firstOrNull(), nametag(mob, shown))
		}
		val owner = mob.ownerId?.let { level.server.playerList.getPlayer(it) }
		if (mob.boss) {
			val left = (SimSettings.SLAYER_BOSS_TIME.value * 20 - (now - mob.spawnTick)).coerceAtLeast(0)
			if (left / 20 != mob.timerShown) {
				mob.timerShown = left / 20
				standName(level, mob.stands.getOrNull(1), "§c%02d:%02d".format(Locale.ROOT, mob.timerShown / 60, mob.timerShown % 60))
			}
			if (left == 0) {
				if (owner != null) failQuest(level, owner, "the boss timer ran out") else mob.spawnTick = now
				return
			}
		} else if (mob.own && now - mob.spawnTick > MINI_LIFETIME) {
			LOGGER.info("[{}] {} id={} despawned after {} s", LOG, mob.label, mob.entityId, MINI_LIFETIME / 20)
			removeMob(level, mob)
			return
		}
		if (owner == null) return
		if (now % TARGET_INTERVAL == 0 && mob.boomStand == null) {
			if (zombie.distanceTo(owner) > LOST_DISTANCE) {
				zombie.teleportTo(owner.x, owner.y, owner.z)
				LOGGER.info("[{}] {} id={} followed the player (too far away)", LOG, mob.label, mob.entityId)
			}
			zombie.target = owner
		}
		if (mob.boss && mob.tier == 5) tickTierFive(level, mob, zombie, owner, now)
	}

	/** The T5 boss's TNT circle under the player and its Thermonuclear `Boom!`. */
	private fun tickTierFive(level: ServerLevel, mob: SlayerMob, zombie: Zombie, owner: ServerPlayer, now: Int) {
		if (mob.nextTnt == 0) mob.nextTnt = now + SimSettings.SLAYER_TNT_INTERVAL.value
		if (mob.nextBoom == 0) mob.nextBoom = now + SimSettings.SLAYER_BOOM_INTERVAL.value
		if (circle == null && now >= mob.nextTnt) {
			mob.nextTnt = now + SimSettings.SLAYER_TNT_INTERVAL.value
			placeCircle(level, owner, now)
		}
		val boom = mob.boomStand
		if (boom == null && now >= mob.nextBoom) {
			zombie.navigation.stop()
			zombie.target = null
			zombie.setNoAi(true)
			val stand = stand(level, zombie.x, zombie.y + BOOM_HEIGHT, zombie.z, "§c§lBoom!") ?: return
			mob.boomStand = stand.uuid
			mob.boomAt = now + BOOM_FUSE
			bump(Stat.BOOMS)
			LOGGER.info("[{}] BOOM armed above {} id={} (player {} blocks away)", LOG, mob.label, mob.entityId, "%.1f".format(Locale.ROOT, zombie.distanceTo(owner)))
		} else if (boom != null) {
			(level.getEntity(boom) as? ArmorStand)?.setPos(zombie.x, zombie.y + BOOM_HEIGHT, zombie.z)
			if (now >= mob.boomAt) {
				val distance = zombie.distanceTo(owner)
				if (distance <= BOOM_RADIUS) bump(Stat.BOOM_HITS)
				LOGGER.info("[{}] BOOM {} the player {} blocks from {} id={}", LOG, if (distance <= BOOM_RADIUS) "HIT" else "missed", "%.1f".format(Locale.ROOT, distance), mob.label, mob.entityId)
				entities.discard(level, boom)
				mob.boomStand = null
				mob.nextBoom = now + SimSettings.SLAYER_BOOM_INTERVAL.value
				zombie.setNoAi(false)
			}
		}
	}

	private fun placeCircle(level: ServerLevel, player: ServerPlayer, now: Int) {
		val radius = SimSettings.SLAYER_TNT_RADIUS.value
		val center = player.blockPosition().below()
		val placed = LinkedHashMap<BlockPos, Pair<BlockState, BlockState>>()
		for (dx in -radius..radius) {
			for (dz in -radius..radius) {
				val distance = hypot(dx.toDouble(), dz.toDouble())
				if (distance > radius + 0.3) continue
				val pos = center.offset(dx, 0, dz)
				val old = level.getBlockState(pos)
				if (!old.isCollisionShapeFullBlock(level, pos) || !level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty) continue
				val color = when {
					dx == 0 && dz == 0 -> DyeColor.RED
					distance > radius - 1 -> DyeColor.LIGHT_GRAY
					else -> DyeColor.WHITE
				}
				val state = Blocks.DYED_TERRACOTTA.pick(color).defaultBlockState()
				placed[pos] = old to state
				level.setBlock(pos, state, 3)
			}
		}
		if (placed.isEmpty()) return
		circle = Circle(player.uuid, center, radius, placed, now + SimSettings.SLAYER_TNT_FUSE.value)
		bump(Stat.TNT)
		LOGGER.info("[{}] TNT circle radius {} at {} ({} blocks)", LOG, radius, center.toShortString(), placed.size)
	}

	private fun explodeCircle(level: ServerLevel, done: Circle) {
		val player = level.server.playerList.getPlayer(done.playerId)
		if (player != null) {
			val distance = hypot(player.x - (done.center.x + 0.5), player.z - (done.center.z + 0.5))
			// In the circle: the player's box stands over one of its blocks (where it could be drawn), not much above it.
			val columns = done.placed.keys.mapTo(HashSet()) { it.x to it.z }
			val onCircle = listOf(-0.3, 0.3).any { dx -> listOf(-0.3, 0.3).any { dz -> (floorInt(player.x + dx) to floorInt(player.z + dz)) in columns } }
			val inside = onCircle && abs(player.y - (done.center.y + 1)) < 2.5
			if (inside) bump(Stat.TNT_HITS)
			LOGGER.info("[{}] TNT {} the player {} blocks from the centre", LOG, if (inside) "HIT" else "missed", "%.1f".format(Locale.ROOT, distance))
		}
		restoreCircle(level)
	}

	private fun floorInt(value: Double): Int = kotlin.math.floor(value).toInt()

	/** Puts the floor back wherever the circle's block is still there. */
	private fun restoreCircle(level: ServerLevel) {
		val done = circle ?: return
		circle = null
		for ((pos, states) in done.placed) {
			if (level.getBlockState(pos) == states.second) level.setBlock(pos, states.first, 3)
		}
	}

	// ── Quest ───────────────────────────────────────────────────────────

	/** From [MobSimulation.onDeath]: a ghoul kill credited to [player] fills its quest's XP and may spawn a miniboss. */
	fun onCreditedKill(player: ServerPlayer) {
		if (!started) return
		val quest = quests[player.uuid]?.takeIf { it.phase == Phase.GRINDING } ?: return
		val level = player.level() as? ServerLevel ?: return
		addXp(level, player, quest, 1)
		if (quest.phase == Phase.GRINDING && quest.tier >= 3 && random.nextDouble() < SimSettings.SLAYER_MINI_CHANCE.value) spawnMini(level, player, quest)
	}

	private fun addXp(level: ServerLevel, player: ServerPlayer, quest: Quest, kills: Int) {
		val perKill = ceil(quest.total.toDouble() / SimSettings.SLAYER_KILLS.value).toLong()
		quest.xp = (quest.xp + perKill * kills).coerceAtMost(quest.total)
		if (quest.xp >= quest.total) spawnBoss(level, player, quest)
	}

	private fun startQuest(player: ServerPlayer, tier: Int, paid: String) {
		val level = player.level() as? ServerLevel ?: return
		val now = level.server.tickCount
		quests[player.uuid] = Quest(player.uuid, tier, now)
		bump(Stat.QUESTS)
		LOGGER.info("[{}] QUEST tier {} started for {} ({})", LOG, tier, player.plainTextName, paid)
		player.sendSystemMessage(Component.literal("  §5§lSLAYER QUEST STARTED!"))
		player.sendSystemMessage(Component.literal("   §5§l» §7Slay §c${compact(TIER_XP[tier - 1])} Combat XP §7worth of Zombies§7."))
	}

	private fun failQuest(level: ServerLevel, player: ServerPlayer, why: String) {
		val quest = quests.remove(player.uuid) ?: return
		bump(Stat.FAILS)
		LOGGER.info("[{}] QUEST tier {} FAILED: {}", LOG, quest.tier, why)
		endQuestMobs(level)
		player.sendSystemMessage(Component.literal("  §c§lSLAYER QUEST FAILED!"))
		player.sendSystemMessage(Component.literal("   §5§l» §7You failed to kill the boss in time!"))
	}

	/** The quest's mobs and the other player's ones go with the quest. */
	private fun endQuestMobs(level: ServerLevel) {
		restoreCircle(level)
		for (mob in mobs.values.toList()) removeMob(level, mob)
	}

	private fun spawnBoss(level: ServerLevel, player: ServerPlayer, quest: Quest) {
		val now = level.server.tickCount
		quest.phase = Phase.BOSS
		val angle = random.nextDouble() * Math.PI * 2
		val hint = BlockPos.containing(player.x + cos(angle) * 3, player.y, player.z + sin(angle) * 3)
		val cell = TestWorld.findStandable(level, hint, 3, 2) ?: player.blockPosition()
		val hits = SimSettings.SLAYER_BOSS_HITS.value * quest.tier
		val boss = spawnMob(level, cell, bossLabel(quest.tier), TIER_LEVELS[quest.tier - 1], true, player.uuid, player.plainTextName, quest.tier, hits, TIER_HEALTH[quest.tier - 1], now)
		quest.boss = boss
		if (boss == null) {
			LOGGER.warn("[{}] could not spawn the boss at {}", LOG, cell.toShortString())
			return
		}
		bump(Stat.BOSSES)
		player.sendSystemMessage(Component.literal("§4§lSLAYER BOSS! §7The §c${if (quest.tier == 5) "Atoned Horror" else "Revenant Horror"} §7spawned!"))
		LOGGER.info("[{}] BOSS {} id={} at {} ({} hits)", LOG, boss.label, boss.entityId, cell.toShortString(), hits)
	}

	private fun spawnMini(level: ServerLevel, player: ServerPlayer, quest: Quest) {
		val kinds = MINIS[quest.tier] ?: return
		val kind = kinds[random.nextInt(kinds.size)]
		val angle = random.nextDouble() * Math.PI * 2
		val hint = BlockPos.containing(player.x + cos(angle) * 2, player.y, player.z + sin(angle) * 2)
		val cell = TestWorld.findStandable(level, hint, 3, 2) ?: player.blockPosition()
		val mini = spawnMob(level, cell, kind.name, kind.level, false, player.uuid, null, quest.tier, MINI_HITS, kind.health, level.server.tickCount) ?: return
		bump(Stat.MINIS)
		player.sendSystemMessage(Component.literal("§c§lSLAYER MINIBOSS! §7The §c${kind.name} §7spawned!"))
		LOGGER.info("[{}] MINI {} id={} at {}", LOG, kind.name, mini.entityId, cell.toShortString())
	}

	/**
	 * Another player's boss and miniboss at crypt spots 6–20 blocks from the player; they never move. False while the
	 * player is not near the crypt spots yet.
	 */
	private fun spawnForeign(level: ServerLevel, player: ServerPlayer, tier: Int, now: Int): Boolean {
		val spots = HubMap.CRYPT_GHOUL_SPOTS
			.map { it.cell }
			.filter { it.distToCenterSqr(player.position()) in 36.0..400.0 }
			.sortedBy { it.distToCenterSqr(player.position()) }
		if (spots.size < 2) return false
		val bossCell = spots[0]
		val miniCell = spots[spots.size / 2]
		val boss = spawnMob(level, bossCell, bossLabel(tier), TIER_LEVELS[tier - 1], true, null, RIVAL, tier, 1_000, TIER_HEALTH[tier - 1], now)
		val miniKind = MINIS.getValue(maxOf(3, tier)).first()
		val mini = spawnMob(level, miniCell, miniKind.name, miniKind.level, false, null, null, tier, 1_000, miniKind.health, now)
		LOGGER.info("[{}] FOREIGN boss id={} at {}, mini id={} at {}", LOG, boss?.entityId, bossCell.toShortString(), mini?.entityId, miniCell.toShortString())
		return true
	}

	private fun bossLabel(tier: Int): String = if (tier == 5) "Atoned Horror" else "Revenant Horror ${NUMERALS[tier - 1]}"

	// ── Mobs ────────────────────────────────────────────────────────────

	private fun spawnMob(
		level: ServerLevel, cell: BlockPos, label: String, mobLevel: Int, boss: Boolean, ownerId: UUID?, ownerName: String?,
		tier: Int, hits: Int, displayMax: Long, now: Int,
	): SlayerMob? {
		level.getChunk(cell.x shr 4, cell.z shr 4)
		val zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND) ?: return null
		zombie.snapTo(cell.x + 0.5, cell.y.toDouble(), cell.z + 0.5, random.nextFloat() * 360f, 0f)
		zombie.setPersistenceRequired()
		zombie.addTag(MOB_TAG)
		val armor = if (boss) listOf(Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS)
		else listOf(Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS)
		for ((slot, item) in listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET).zip(armor)) zombie.setItemSlot(slot, gear(item))
		zombie.setItemSlot(EquipmentSlot.MAINHAND, gear(if (boss) Items.DIAMOND_HOE else Items.IRON_SWORD))
		for (slot in EquipmentSlot.entries) zombie.setDropChance(slot, 0f)
		val realMax = (hits * SkyblockItems.FARM_WEAPON_DAMAGE).toFloat()
		zombie.getAttribute(Attributes.MAX_HEALTH)?.baseValue = realMax.toDouble()
		zombie.getAttribute(Attributes.ARMOR)?.baseValue = 0.0
		zombie.getAttribute(Attributes.SPAWN_REINFORCEMENTS_CHANCE)?.baseValue = 0.0
		zombie.health = realMax
		if (ownerId == null) zombie.setNoAi(true)
		entities.track(zombie.uuid)
		if (!level.addFreshEntity(zombie)) {
			entities.untrack(zombie.uuid)
			return null
		}
		val mob = SlayerMob(zombie.uuid, zombie.id, label, mobLevel, boss, ownerId, tier, realMax, displayMax, now)
		mob.shown = displayMax
		val texts = mutableListOf(nametag(mob, displayMax))
		if (boss) {
			texts += "§c%02d:%02d".format(Locale.ROOT, SimSettings.SLAYER_BOSS_TIME.value / 60, SimSettings.SLAYER_BOSS_TIME.value % 60)
			texts += ownerTag(ownerName ?: RIVAL)
		}
		for ((index, text) in texts.withIndex()) {
			val stand = stand(level, zombie.x, zombie.boundingBox.maxY + LABEL_GAP + index * STAND_STEP, zombie.z, text)
			if (stand == null) {
				removeMob(level, mob)
				return null
			}
			mob.stands += stand.uuid
		}
		mobs[zombie.uuid] = mob
		return mob
	}

	/** Hypixel's owner stand: `<name>'s SLAYER BOSS`, `<name>' SLAYER BOSS` for names ending in s. */
	private fun ownerTag(name: String): String = "§b$name${if (name.endsWith("s", ignoreCase = true)) "'" else "'s"} §e§lSLAYER BOSS"

	/** An invisible marker stand (no hitbox) showing [text]. */
	private fun stand(level: ServerLevel, x: Double, y: Double, z: Double, text: String): ArmorStand? {
		val stand = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND) ?: return null
		stand.snapTo(x, y, z, 0f, 0f)
		stand.isInvisible = true
		stand.setNoGravity(true)
		stand.setPermanentlyInvulnerable(true)
		stand.setSilent(true)
		val flags = stand.entityData.get(ArmorStand.DATA_CLIENT_FLAGS).toInt()
		stand.entityData.set(ArmorStand.DATA_CLIENT_FLAGS, (flags or ArmorStand.CLIENT_FLAG_MARKER).toByte())
		stand.customName = Component.literal(text)
		stand.isCustomNameVisible = true
		stand.addTag(STAND_TAG)
		entities.track(stand.uuid)
		if (!level.addFreshEntity(stand)) {
			entities.untrack(stand.uuid)
			return null
		}
		return stand
	}

	private fun standName(level: ServerLevel, id: UUID?, text: String) {
		(id?.let(level::getEntity) as? ArmorStand)?.customName = Component.literal(text)
	}

	private fun removeMob(level: ServerLevel, mob: SlayerMob) {
		mobs.remove(mob.mobId)
		entities.discard(level, mob.mobId)
		mob.stands.forEach { entities.discard(level, it) }
		mob.boomStand?.let { entities.discard(level, it) }
	}

	private fun gear(item: Item): ItemStack = ItemStack(item).apply {
		set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
		set(DataComponents.UNBREAKABLE, net.minecraft.util.Unit.INSTANCE)
	}

	private fun shownHealth(zombie: LivingEntity, mob: SlayerMob): Long {
		if (zombie.health >= mob.realMax) return mob.displayMax
		return ceil(zombie.health / mob.realMax * mob.displayMax).toLong().coerceIn(0L, mob.displayMax)
	}

	/** `[Lv217] ☠ Revenant Horror IV 1.2M/1.5M❤`, health in Hypixel's short form. */
	private fun nametag(mob: SlayerMob, health: Long): String {
		val color = when {
			health * 2 > mob.displayMax -> "§a"
			health * 4 > mob.displayMax -> "§e"
			else -> "§c"
		}
		return "§8[§7Lv${mob.level}§8] §c☠ §c${mob.label} $color${compact(health)}§f/§a${compact(mob.displayMax)}§c❤"
	}

	/** 500, 1.2k, 20k, 1.5M, 10M. */
	private fun compact(value: Long): String = when {
		value < 1_000 -> value.toString()
		value < 10_000 -> "%.1f".format(Locale.ROOT, value / 1_000.0).removeSuffix(".0") + "k"
		value < 1_000_000 -> "${value / 1_000}k"
		value < 10_000_000 -> "%.1f".format(Locale.ROOT, value / 1_000_000.0).removeSuffix(".0") + "M"
		else -> "${value / 1_000_000}M"
	}

	// ── Damage and death ────────────────────────────────────────────────

	/**
	 * Part of the sim's `ALLOW_DAMAGE`: slayer mobs only take damage from players, `/kill` and the void, and hurt
	 * players only with [SimSettings.MOB_DAMAGE]. A player's hit on another player's mob is counted and does nothing.
	 */
	fun allowDamage(entity: Entity, source: DamageSource): Boolean {
		if (!started) return true
		if (MOB_TAG in entity.entityTags()) {
			val attacker = source.entity as? ServerPlayer
			val mob = mobs[entity.uuid]
			val direct = attacker?.let { directAttacks[it.uuid] }
			if (attacker != null && direct != null && direct.second == attacker.level().server.tickCount && direct.first != entity.uuid) {
				// Vanilla's sword sweep beside the mob the player hit; Hypixel has none, and it is no click of the bot.
				bump(Stat.SWEEPS)
				return false
			}
			if (attacker != null && mob != null && mob.ownerId != attacker.uuid) {
				bump(Stat.FOREIGN_HITS)
				LOGGER.warn("[{}] FOREIGN HIT {} hit {} id={} owned by {}", LOG, attacker.plainTextName, mob.label, mob.entityId, mob.ownerId ?: RIVAL)
				return false
			}
			return attacker != null || source.`is`(DamageTypes.GENERIC_KILL) || source.`is`(DamageTypes.FELL_OUT_OF_WORLD)
		}
		if (entity is ServerPlayer && source.entity?.let { MOB_TAG in it.entityTags() } == true) return SimSettings.MOB_DAMAGE.value
		return true
	}

	/** `AttackEntityCallback`: [player] attacks [entity] directly (any damage to another entity in this tick is a sweep). */
	fun onAttack(player: ServerPlayer, entity: Entity) {
		if (started) directAttacks[player.uuid] = entity.uuid to player.level().server.tickCount
	}

	/** `ServerLivingEntityEvents.AFTER_DEATH`: a boss kill ends the quest's fight, a miniboss kill adds XP. */
	fun onDeath(entity: LivingEntity, source: DamageSource) {
		if (!started) return
		val mob = mobs[entity.uuid] ?: return
		val level = entity.level() as? ServerLevel ?: return
		removeMob(level, mob)
		val owner = mob.ownerId?.let { level.server.playerList.getPlayer(it) } ?: return
		val quest = quests[owner.uuid] ?: return
		if (!mob.boss) {
			bump(Stat.MINI_KILLS)
			LOGGER.info("[{}] MINI KILL {} id={}", LOG, mob.label, mob.entityId)
			if (quest.phase == Phase.GRINDING) addXp(level, owner, quest, MINI_XP_KILLS)
			return
		}
		if (quest.boss?.mobId != mob.mobId) return
		bump(Stat.BOSS_KILLS)
		restoreCircle(level)
		LOGGER.info("[{}] BOSS KILL {} id={} after {} s", LOG, mob.label, mob.entityId, (level.server.tickCount - mob.spawnTick) / 20)
		if (SimSettings.SLAYER_AUTO.value) {
			quests.remove(owner.uuid)
			endQuestMobs(level)
			owner.sendSystemMessage(Component.literal("  §a§lSLAYER QUEST COMPLETE!"))
			val tier = quest.tier
			later(level.server, AUTO_SLAYER_DELAY) { server ->
				val player = server.playerList.getPlayer(owner.uuid) ?: return@later
				if (quests.containsKey(player.uuid)) return@later
				val cost = TIER_COST[tier - 1]
				coinsSpent.addAndGet(cost)
				player.sendSystemMessage(Component.literal("§aTook §6${"%,d".format(Locale.ROOT, cost)} coins §afrom your bank for auto-slayer..."))
				startQuest(player, tier, "Auto-Slayer, ${"%,d".format(Locale.ROOT, cost)} coins from the bank")
			}
			return
		}
		quest.phase = Phase.SLAIN
		quest.boss = null
		endQuestMobs(level)
		owner.sendSystemMessage(Component.literal("  §6§lNICE! SLAYER BOSS SLAIN!"))
		owner.sendSystemMessage(Component.literal("   §5§l» §7Talk to Maddox to claim your Zombie Slayer XP!"))
	}

	// ── Maddox: call, link and menus ────────────────────────────────────

	fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
		dispatcher.register(
			Commands.literal("call").then(
				Commands.argument("contact", StringArgumentType.greedyString()).executes { context ->
					val player = playerOf(context) ?: return@executes 0
					call(player, StringArgumentType.getString(context, "contact").trim().lowercase(Locale.ROOT))
					1
				},
			),
		)
		dispatcher.register(
			Commands.literal("cb").then(
				Commands.argument("id", StringArgumentType.word()).executes { context ->
					val player = playerOf(context) ?: return@executes 0
					openLink(player, StringArgumentType.getString(context, "id"))
					1
				},
			),
		)
		dispatcher.register(
			Commands.literal("hlt").then(
				Commands.literal("slayer")
					.then(Commands.literal("status").executes { context -> status(context) })
					.then(Commands.literal("boss").executes { context -> forceBoss(context) }),
			),
		)
	}

	private fun playerOf(context: CommandContext<CommandSourceStack>): ServerPlayer? {
		if (!started) {
			context.source.sendFailure(Component.literal("Only available in the hub test world."))
			return null
		}
		return context.source.player
	}

	private fun call(player: ServerPlayer, contact: String) {
		bump(Stat.CALLS)
		val server = player.level().server
		val answers = contact == "slayer" || (contact == "maddox" && SimSettings.SLAYER_MADDOX_NAME.value)
		LOGGER.info("[{}] CALL /call {}: {}", LOG, contact.take(32), if (answers) "answers" else "no answer")
		if (!answers) return
		later(server, 10) { it.playerList.getPlayer(player.uuid)?.sendSystemMessage(Component.literal("§e✆ RING... ")) }
		later(server, 25) { it.playerList.getPlayer(player.uuid)?.sendSystemMessage(Component.literal("§e✆ RING... RING... ")) }
		later(server, 40) { current ->
			val target = current.playerList.getPlayer(player.uuid) ?: return@later
			val id = UUID.randomUUID().toString()
			links[id] = Link(target.uuid, current.tickCount + LINK_TICKS)
			bump(Stat.ANSWERS)
			val link = Component.literal("[OPEN MENU]").withStyle { style ->
				style.withColor(ChatFormatting.DARK_GREEN).withBold(true).withClickEvent(ClickEvent.RunCommand("/cb $id"))
			}
			target.sendSystemMessage(Component.literal("§e✆ Hey what do you need? ").append(link))
		}
	}

	private fun openLink(player: ServerPlayer, id: String) {
		val link = links.remove(id)
		if (link == null || link.playerId != player.uuid) {
			bump(Stat.STALE_LINKS)
			player.sendSystemMessage(Component.literal("§cIt's too late now, the phone line is off! Call again!"))
			return
		}
		bump(Stat.LINKS)
		val quest = quests[player.uuid]
		if (quest?.phase == Phase.SLAIN) {
			quests.remove(player.uuid)
			bump(Stat.CLAIMS)
			LOGGER.info("[{}] CLAIM tier {} XP at Maddox", LOG, quest.tier)
			player.sendSystemMessage(Component.literal("  §a§lSLAYER QUEST COMPLETE!"))
		} else if (quest != null) {
			LOGGER.warn("[{}] menu opened during a running quest (phase {})", LOG, quest.phase)
		}
		later(player.level().server, MENU_DELAY) { it.playerList.getPlayer(player.uuid)?.let(::openSlayerMenu) }
	}

	private fun openSlayerMenu(player: ServerPlayer) {
		val items = panes(36)
		val boss = "§eClick to view boss!"
		items[10] = item(Items.ROTTEN_FLESH, "§c☠ §cRevenant Horror", "§7Abhorrent Zombie stuck between", "§7life and death for all eternity.", "", boss)
		items[11] = item(Items.COBWEB, "§c☠ §cTarantula Broodfather", "§7Monstrous Spider who poisons", "", boss)
		items[12] = item(Items.MUTTON, "§c☠ §cSven Packmaster", "§7Rabid Wolf genetically modified", "", boss)
		items[13] = item(Items.ENDER_PEARL, "§c☠ §cVoidgloom Seraph", "§7If Necron is the right-hand of", "", boss)
		items[14] = item(Items.MYCELIUM, "§c☠ §cRiftstalker Bloodfiend", "§cOnly inside The Rift!")
		items[15] = item(Items.BLAZE_POWDER, "§c☠ §cInferno Demonlord", "§7Inferno Demonlord", "", boss)
		items[28] = item(Items.HOPPER, "§aAuto-Slayer", "§7Upon defeating a boss, automatically", "§7starts another quest.", "", "§eClick to toggle!")
		items[31] = item(Items.BARRIER, "§cClose")
		items[35] = item(Items.PAINTING, "§dRNG Meter", "§eClick to view!")
		openMenu(player, "Slayer", 4, items) { clicker, slot ->
			when (slot) {
				10 -> later(clicker.level().server, MENU_DELAY) { it.playerList.getPlayer(clicker.uuid)?.let(::openRevenantMenu) }
				31 -> clicker.closeContainer()
				28 -> wrongClick(clicker, "Slayer", slot, Stat.AUTO_SLAYER_CLICKS)
				else -> wrongClick(clicker, "Slayer", slot)
			}
		}
	}

	private fun openRevenantMenu(player: ServerPlayer) {
		val items = panes(54)
		val maxTier = SimSettings.SLAYER_MAX_TIER.value
		for (tier in 1..5) {
			val lore = mutableListOf("§7Health: §c${compact(TIER_HEALTH[tier - 1])}❤", "", "§7Cost to start: §6${"%,d".format(Locale.ROOT, TIER_COST[tier - 1])} coins", "")
			lore += if (tier <= maxTier) "§eClick to slay!" else "§cRequires Combat Level ${NUMERALS[tier - 1]}!"
			items[10 + tier] = item(Items.ZOMBIE_HEAD, "${if (tier <= maxTier) "§a" else "§c"}Revenant Horror ${NUMERALS[tier - 1]}", *lore.toTypedArray())
		}
		items[48] = item(Items.ARROW, "§aGo Back")
		items[49] = item(Items.BARRIER, "§cClose")
		openMenu(player, "Revenant Horror", 6, items) { clicker, slot ->
			val tier = slot - 10
			when {
				tier in 1..5 && tier <= maxTier -> later(clicker.level().server, MENU_DELAY) { it.playerList.getPlayer(clicker.uuid)?.let { p -> openConfirmMenu(p, tier) } }
				slot == 49 -> clicker.closeContainer()
				else -> wrongClick(clicker, "Revenant Horror", slot)
			}
		}
	}

	private fun openConfirmMenu(player: ServerPlayer, tier: Int) {
		val items = panes(27)
		items[11] = item(Items.EMERALD_BLOCK, "§aConfirm", "§7Kill Zombies to spawn the boss!", "", "§eClick to start quest!")
		items[15] = item(Items.REDSTONE_BLOCK, "§cCancel", "§7Go back")
		openMenu(player, "Confirm", 3, items) { clicker, slot ->
			when (slot) {
				11 -> confirm(clicker, tier)
				15 -> {
					wrongClick(clicker, "Confirm", slot)
					later(clicker.level().server, MENU_DELAY) { it.playerList.getPlayer(clicker.uuid)?.let(::openRevenantMenu) }
				}
				else -> wrongClick(clicker, "Confirm", slot)
			}
		}
	}

	private fun confirm(player: ServerPlayer, tier: Int) {
		player.closeContainer()
		if (quests.containsKey(player.uuid)) {
			wrongClick(player, "Confirm", 11)
			player.sendSystemMessage(Component.literal("§cYou already have an active Slayer Quest!"))
			return
		}
		val cost = TIER_COST[tier - 1]
		if (SimSidebar.purse(player.uuid) < cost) {
			LOGGER.info("[{}] Confirm without the coins for tier {}", LOG, tier)
			player.sendSystemMessage(Component.literal("§cYou don't have enough coins!"))
			return
		}
		SimSidebar.spend(player, cost)
		coinsSpent.addAndGet(cost)
		later(player.level().server, START_DELAY) { server ->
			server.playerList.getPlayer(player.uuid)?.let { startQuest(it, tier, "${"%,d".format(Locale.ROOT, cost)} coins from the purse") }
		}
	}

	private fun wrongClick(player: ServerPlayer, title: String, slot: Int, stat: Stat = Stat.WRONG_CLICKS) {
		bump(stat)
		LOGGER.warn("[{}] UNEXPECTED click on slot {} of {} by {}", LOG, slot, title, player.plainTextName)
	}

	/** Black panes in every slot, like Hypixel's menu filler. */
	private fun panes(size: Int): Array<ItemStack> = Array(size) { item(Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK), " ") }

	private fun item(item: Item, name: String, vararg lore: String): ItemStack = ItemStack(item).apply {
		set(DataComponents.CUSTOM_NAME, Component.literal(name))
		if (lore.isNotEmpty()) set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) }))
	}

	private fun openMenu(player: ServerPlayer, title: String, rows: Int, items: Array<ItemStack>, onClick: (ServerPlayer, Int) -> Unit) {
		bump(Stat.MENUS)
		val container = SimpleContainer(rows * 9)
		items.forEachIndexed(container::setItem)
		val type = when (rows) {
			3 -> MenuType.GENERIC_9x3
			4 -> MenuType.GENERIC_9x4
			else -> MenuType.GENERIC_9x6
		}
		player.openMenu(SimpleMenuProvider({ id, inventory, _ -> ButtonMenu(type, id, inventory, container, rows, onClick) }, Component.literal(title)))
		LOGGER.info("[{}] MENU {} opened", LOG, title)
	}

	/** A chest menu of buttons: a click on a container slot calls [onClick]; nothing ever moves. */
	private class ButtonMenu(
		type: MenuType<ChestMenu>, id: Int, inventory: Inventory, container: SimpleContainer, private val rows: Int,
		private val onClick: (ServerPlayer, Int) -> Unit,
	) : ChestMenu(type, id, inventory, container, rows) {
		override fun clicked(slotId: Int, button: Int, input: ContainerInput, player: Player) {
			if (player is ServerPlayer && slotId in 0 until rows * 9 && input == ContainerInput.PICKUP) onClick(player, slotId)
			// The client predicted a pickup: send the real (unchanged) contents back.
			sendAllDataToRemote()
		}

		override fun quickMoveStack(player: Player, index: Int): ItemStack = ItemStack.EMPTY

		override fun stillValid(player: Player): Boolean = true
	}

	private fun later(server: MinecraftServer, ticks: Int, action: (MinecraftServer) -> Unit) {
		scheduled += Scheduled(server.tickCount + ticks, action)
	}

	// ── Sidebar and commands ────────────────────────────────────────────

	/** The quest block of [playerId]'s sidebar (empty without a quest), e.g. `Slayer Quest` / `Revenant Horror IV` / `(120/4.8k) Combat XP`. */
	fun sidebarLines(playerId: UUID): List<String> {
		val quest = quests[playerId] ?: return emptyList()
		val progress = when (quest.phase) {
			Phase.GRINDING -> " §7(§e${"%,d".format(Locale.ROOT, quest.xp)}§7/§c${compact(quest.total)}§7) Combat XP"
			Phase.BOSS -> " §eSlay the boss!"
			Phase.SLAIN -> " §aBoss slain!"
		}
		return listOf("Slayer Quest", "§4Revenant Horror ${NUMERALS[quest.tier - 1]}", progress)
	}

	private fun status(context: CommandContext<CommandSourceStack>): Int {
		val player = playerOf(context) ?: return 0
		val quest = quests[player.uuid]
		val line = quest?.let { "tier ${it.tier} ${it.phase.name.lowercase()} xp ${it.xp}/${it.total}" } ?: "no quest"
		context.source.sendSuccess({ Component.literal("§6Slayer sim §7— $line; ${mobs.size} slayer mobs; ${summary()}") }, false)
		return 1
	}

	/** `/hlt slayer boss`: the running quest's boss spawns now. */
	private fun forceBoss(context: CommandContext<CommandSourceStack>): Int {
		val player = playerOf(context) ?: return 0
		val quest = quests[player.uuid]?.takeIf { it.phase == Phase.GRINDING }
		if (quest == null) {
			context.source.sendFailure(Component.literal("No quest in its grinding phase."))
			return 0
		}
		quest.xp = quest.total
		spawnBoss(player.level() as ServerLevel, player, quest)
		return 1
	}

	private val LOGGER = TestWorld.LOGGER
}
