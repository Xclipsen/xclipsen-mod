package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.EntityLabels
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.MobNametag
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs

/**
 * The Revenant bosses and minibosses around the player, rescanned every [SCAN_INTERVAL_TICKS] while the Spot Farming
 * bot runs (never per frame): one entity query of [SCAN_RADIUS] around the player, labels paired with
 * [EntityLabels.associate], the owner stand of a boss also found directly ([OWNER_STAND_XZ], up to [OWNER_STAND_ABOVE]
 * above; the stand order of Hypixel's stack is not known for sure), attributed by [RevenantAttribution]. Also the T5
 * boss's Thermonuclear countdown (a `Boom!` stand above it) and the TNT circle's blocks ([TntMarks], from client block
 * updates while an own T5 boss lives).
 */
internal class RevenantTracker {
	val attribution = RevenantAttribution()
	/** Entities of the last scan by id (only the bosses and minis). */
	private val entities = HashMap<Int, LivingEntity>()
	private var lastScanTick = Long.MIN_VALUE / 2
	/** When the last `Boom!` stand above the own boss was seen, and where the boss stood then. */
	var blastSeenMs = 0L
		private set
	var blastX = 0.0
		private set
	var blastZ = 0.0
		private set
	var scans = 0L
		private set

	/** The own boss's entity of the last scan, or null. */
	fun ownBossEntity(): LivingEntity? = attribution.last.ownBoss?.let { entities[it.id] }

	fun entity(id: Int): LivingEntity? = entities[id]

	/** Whether a Thermonuclear blast may still come down ([BLAST_MS] after its stand was last seen). */
	fun blastPending(nowMs: Long): Boolean = blastSeenMs > 0L && nowMs - blastSeenMs <= BLAST_MS

	fun tick(level: ClientLevel, player: LocalPlayer, playerName: String, questActive: Boolean, tick: Long, nowMs: Long) {
		if (tick - lastScanTick < SCAN_INTERVAL_TICKS) return
		lastScanTick = tick
		scans++
		val found = level.getEntities(player, player.boundingBox.inflate(SCAN_RADIUS, SCAN_HEIGHT, SCAN_RADIUS)) { it.isAlive }
		val labels = EntityLabels.associate(found)
		val stands = found.filter { it is ArmorStand || it is Display.TextDisplay }
		val mobs = ArrayList<RevenantAttribution.Mob>()
		entities.clear()
		for (entity in found) {
			if (entity !is LivingEntity || entity is ArmorStand || entity is Player || !entity.isAlive) continue
			val texts = ArrayList<String>(4)
			EntityLabels.names(entity).filterTo(texts, String::isNotBlank)
			labels[entity.id]?.forEach { texts += it.text }
			val tag = texts.firstNotNullOfOrNull { text -> MobNametag.parse(text)?.takeIf { RevenantNames.bossTier(it.name) != null || RevenantNames.isMiniboss(it.name) } }
				?: continue
			if (RevenantNames.bossTier(tag.name) != null) {
				// The owner stand may sit outside the label pairing's gap: the stands right above the boss count too.
				for (stand in stands) if (isAbove(stand, entity)) EntityLabels.names(stand).filterTo(texts, String::isNotBlank)
			}
			entities[entity.id] = entity
			mobs += RevenantAttribution.Mob(entity.id, entity.uuid, entity.x, entity.y, entity.z, tag.name, tag.health, tag.maxHealth, texts.distinct())
		}
		val result = attribution.update(mobs, playerName, player.x, player.y, player.z, questActive, tick, nowMs)
		val boss = result.ownBoss
		TntMarks.armed = boss != null && result.ownBossTier == SlayerTiers.MAX
		if (boss != null) {
			TntMarks.centerX = boss.x
			TntMarks.centerZ = boss.z
			for (stand in stands) {
				if (EspRule.cleanText(stand.customName?.string, 16) != BOOM_TEXT) continue
				if (abs(stand.x - boss.x) <= BOOM_XZ && abs(stand.z - boss.z) <= BOOM_XZ && stand.y - boss.y in BOOM_BELOW..BOOM_ABOVE) {
					blastSeenMs = nowMs
					blastX = boss.x
					blastZ = boss.z
				}
			}
		}
		TntMarks.prune(nowMs)
	}

	/** Hypixel's `SLAYER MINIBOSS!` line. */
	fun onMinibossChat(nowMs: Long) = attribution.onMinibossChat(nowMs)

	fun reset() {
		attribution.reset()
		entities.clear()
		lastScanTick = Long.MIN_VALUE / 2
		blastSeenMs = 0L
		TntMarks.clear()
	}

	private fun isAbove(stand: Entity, mob: LivingEntity): Boolean =
		abs(stand.x - mob.x) <= OWNER_STAND_XZ && abs(stand.z - mob.z) <= OWNER_STAND_XZ && stand.y - mob.y in 0.0..OWNER_STAND_ABOVE

	/**
	 * The blocks of the T5 boss's TNT circle and the Thermonuclear ring: placed (a client block update to one of
	 * [MARK_BLOCKS]) within [MARK_RADIUS] of the own T5 boss while it lives, dropped when the block changes again or after
	 * [MARK_TTL_MS]. Terrain of the same blocks never counts: only changes do. Client thread only; at most [MAX_MARKS].
	 */
	object TntMarks {
		@Volatile
		var armed = false
		var centerX = 0.0
		var centerZ = 0.0
		private val marks = Long2LongOpenHashMap()

		/** From the level chunk mixin, for every client block change. */
		fun onBlockStateChanged(pos: BlockPos, newState: BlockState) {
			if (!armed && marks.isEmpty()) return
			val key = pos.asLong()
			if (newState.block !in MARK_BLOCKS) {
				marks.remove(key)
				return
			}
			if (!armed || abs(pos.x + 0.5 - centerX) > MARK_RADIUS || abs(pos.z + 0.5 - centerZ) > MARK_RADIUS || marks.size >= MAX_MARKS) return
			marks.put(key, System.currentTimeMillis())
		}

		/** Whether a mark lies in column ([x], [z]) at feet level [feetY] or the block below it. */
		fun marked(x: Int, z: Int, feetY: Int): Boolean {
			if (marks.isEmpty()) return false
			return marks.containsKey(BlockPos.asLong(x, feetY, z)) || marks.containsKey(BlockPos.asLong(x, feetY - 1, z))
		}

		val size: Int get() = marks.size

		fun prune(nowMs: Long) {
			if (marks.isEmpty()) return
			val iterator = marks.long2LongEntrySet().iterator()
			while (iterator.hasNext()) if (nowMs - iterator.next().longValue > MARK_TTL_MS) iterator.remove()
		}

		fun clear() {
			armed = false
			marks.clear()
		}

		private val MARK_BLOCKS: Set<Block> = setOf(
			Blocks.QUARTZ_SLAB, Blocks.QUARTZ_STAIRS, Blocks.ACACIA_STAIRS, Blocks.ACACIA_SLAB,
			Blocks.DYED_TERRACOTTA.pick(DyeColor.WHITE), Blocks.DYED_TERRACOTTA.pick(DyeColor.LIGHT_GRAY), Blocks.DYED_TERRACOTTA.pick(DyeColor.RED), Blocks.BEDROCK,
		)
		private const val MARK_RADIUS = 24.0
		private const val MARK_TTL_MS = 6_000L
		private const val MAX_MARKS = 512
	}

	companion object {
		const val SCAN_INTERVAL_TICKS = 4L
		/** Around the player: the boss is chased up to 64 blocks from the spot, never beyond what is loaded and close. */
		const val SCAN_RADIUS = 32.0
		const val SCAN_HEIGHT = 16.0
		const val OWNER_STAND_XZ = 1.0
		const val OWNER_STAND_ABOVE = 3.5
		const val BOOM_TEXT = "Boom!"
		const val BOOM_XZ = 1.6
		const val BOOM_BELOW = 1.5
		const val BOOM_ABOVE = 4.5
		/** Lightning follows the stand after about 5 s. */
		const val BLAST_MS = 6_500L
	}
}
